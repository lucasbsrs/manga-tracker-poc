package br.com.mangatracker.catalog.mangadex;

import br.com.mangatracker.catalog.MangaSearch;
import br.com.mangatracker.catalog.MangaMetadataSource;
import br.com.mangatracker.chapter.ChapterFeed;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.ResourceAccessException;

@Component
class MangaDexSearch implements MangaSearch, MangaMetadataSource, ChapterFeed {
    private static final Logger log = LoggerFactory.getLogger(MangaDexSearch.class);
    private static final DateTimeFormatter SINCE_FORMAT = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final RestClient client;
    private final MangaDexRequestGate gate;

    MangaDexSearch(RestClient.Builder builder, MangaDexRequestGate gate, MeterRegistry metrics,
                   @Value("${mangadex.base-url}") String baseUrl,
                   @Value("${mangadex.user-agent}") String userAgent,
                   @Value("${mangadex.connect-timeout}") Duration connectTimeout,
                   @Value("${mangadex.read-timeout}") Duration readTimeout) {
        var factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        var requests = metrics.counter("tracker.provider.requests", "provider", "mangadex");
        this.client = builder.baseUrl(baseUrl)
                .requestFactory(factory)
                .requestInterceptor((request, body, execution) -> {
                    requests.increment();
                    return execution.execute(request, body);
                })
                .defaultHeader(HttpHeaders.USER_AGENT, userAgent)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
        this.gate = gate;
    }

    @Override
    public MangaSearch.Page search(String title, int limit, int offset) {
        gate.acquire();
        try {
            CollectionResponse response = client.get()
                    .uri(uri -> uri.path("/manga")
                            .queryParam("title", "{title}")
                            .queryParam("limit", limit)
                            .queryParam("offset", offset)
                            .build(title))
                    .exchange((request, upstream) -> read(upstream, CollectionResponse.class));
            return toPage(response, limit, offset);
        } catch (RestClientException ex) {
            throw new Unavailable("MangaDex request failed", ex);
        }
    }

    @Override
    public ChapterFeed.Page fetchChapters(String mangaExternalId, int limit, int offset) {
        return fetchFeed(mangaExternalId, limit, offset, "publishAt", null);
    }

    @Override
    public ChapterFeed.Page fetchChanges(String mangaExternalId, Change change, Instant since, int limit, int offset) {
        return fetchFeed(mangaExternalId, limit, offset, change == Change.PUBLISHED ? "publishAt" : "updatedAt", since);
    }

    private ChapterFeed.Page fetchFeed(String mangaExternalId, int limit, int offset, String field, Instant since) {
        gate.awaitPermit();
        try {
            var response = client.get()
                    .uri(uri -> {
                        uri.path("/manga/{id}/feed").queryParam("limit", limit).queryParam("offset", offset)
                                .queryParam("order[" + field + "]", "asc")
                                .queryParam("includeFuturePublishAt", 0)
                                .queryParam("includeFutureUpdates", 0);
                        if (since != null) {
                            uri.queryParam(field + "Since", SINCE_FORMAT.format(since));
                        }
                        return uri.build(mangaExternalId);
                    })
                    .exchange((request, upstream) -> read(upstream, FeedResponse.class));
            if (response == null || !"ok".equals(response.result) || !"collection".equals(response.response)
                    || response.data == null || response.limit == null || response.limit != limit
                    || response.offset == null || response.offset != offset || response.total == null
                    || response.total < response.data.size() || response.data.size() > limit) {
                throw new Unavailable("Invalid MangaDex chapter feed");
            }
            return new ChapterFeed.Page(response.data.stream().map(this::toPublication).toList(), response.total);
        } catch (ResourceAccessException ex) {
            throw new TransientFailure("MangaDex chapter feed connection failed", ex);
        } catch (RestClientException ex) {
            throw new Unavailable("MangaDex chapter feed request failed", ex);
        }
    }

    private Publication toPublication(FeedItem item) {
        if (item == null || !"chapter".equals(item.type) || item.attributes == null
                || item.attributes.translatedLanguage == null || item.attributes.translatedLanguage.isBlank()) {
            throw new Unavailable("Invalid MangaDex chapter publication");
        }
        var attributes = item.attributes;
        try {
            return new Publication(canonicalId(item.id), attributes.volume, attributes.chapter, attributes.title,
                    attributes.translatedLanguage.strip().toLowerCase(Locale.ROOT), attributes.publishAt,
                    attributes.updatedAt);
        } catch (IllegalArgumentException ex) {
            throw new Unavailable("Invalid MangaDex chapter identifier", ex);
        }
    }

    @Override
    public String provider() {
        return "mangadex";
    }

    @Override
    public String canonicalId(String externalId) {
        if (externalId == null || !externalId.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("MangaDex externalId must be a UUID");
        }
        return UUID.fromString(externalId).toString();
    }

    @Override
    public Optional<Metadata> find(String externalId) {
        gate.acquire();
        try {
            return client.get().uri("/manga/{id}", externalId).exchange((request, upstream) -> {
                if (upstream.getStatusCode().value() == 404) {
                    return Optional.empty();
                }
                var response = read(upstream, DetailResponse.class);
                if (response == null || !"ok".equals(response.result) || !"entity".equals(response.response)
                        || response.data == null || !externalId.equals(response.data.id)) {
                    throw new Unavailable("Invalid MangaDex detail");
                }
                var manga = toManga(response.data);
                var attributes = response.data.attributes;
                var alternateTitles = attributes.altTitles == null ? List.<String>of() : attributes.altTitles.stream()
                        .filter(Objects::nonNull).flatMap(title -> title.values().stream())
                        .filter(title -> title != null && !title.isBlank()).map(String::strip).distinct().toList();
                return Optional.of(new Metadata(manga.title(), attributes.originalLanguage, attributes.status, alternateTitles));
            });
        } catch (RestClientException ex) {
            throw new Unavailable("MangaDex request failed", ex);
        }
    }

    private <T> T read(ConvertibleClientHttpResponse upstream, Class<T> responseType) throws IOException {
        var status = upstream.getStatusCode();
        HttpHeaders headers = upstream.getHeaders();
        if (status.value() == 429) {
            Instant retryAt = gate.pause(headers);
            log.warn("MangaDex rate limit reached, requests suspended");
            throw new RateLimited(retryAt);
        } else if (status.value() == 403 || (status.is2xxSuccessful()
                && MediaType.TEXT_HTML.isCompatibleWith(headers.getContentType()))) {
            gate.block();
            log.warn("MangaDex access blocked, requests suspended until operator review");
            throw new ProviderBlocked("MangaDex access blocked");
        }
        if (status.value() == 503) {
            Instant retryAt = gate.pauseService(headers);
            if (retryAt != null) {
                throw new ServiceCooldown(retryAt);
            }
        }
        if (status.is5xxServerError()) {
            throw new TransientFailure("MangaDex responded with HTTP " + status.value(), null);
        }
        if (!status.is2xxSuccessful()) {
            throw new Unavailable("MangaDex responded with HTTP " + status.value());
        }
        return upstream.bodyTo(responseType);
    }

    private MangaSearch.Page toPage(CollectionResponse response, int limit, int offset) {
        if (response == null || !"ok".equals(response.result) || !"collection".equals(response.response)
                || response.data == null || response.limit == null || response.limit != limit
                || response.offset == null || response.offset != offset
                || response.total == null || response.total < response.data.size()
                || response.data.size() > limit) {
            throw new Unavailable("Invalid MangaDex collection");
        }
        return new MangaSearch.Page(provider(), response.data.stream().map(this::toManga).toList(),
                limit, offset, response.total);
    }

    private Manga toManga(MangaResponse item) {
        if (item == null || item.id == null || item.id.isBlank() || !"manga".equals(item.type)
                || item.attributes == null || item.attributes.title == null || item.attributes.title.isEmpty()
                || item.attributes.title.values().stream().anyMatch(title -> title == null || title.isBlank())) {
            throw new Unavailable("Invalid MangaDex manga metadata");
        }
        return new Manga(item.id, Map.copyOf(item.attributes.title));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CollectionResponse(String result, String response, List<MangaResponse> data,
                                      Integer limit, Integer offset, Integer total) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MangaResponse(String id, String type, Attributes attributes) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DetailResponse(String result, String response, MangaResponse data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Attributes(Map<String, String> title, String originalLanguage, String status,
                              List<Map<String, String>> altTitles) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FeedResponse(String result, String response, List<FeedItem> data,
                                Integer limit, Integer offset, Integer total) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FeedItem(String id, String type, FeedAttributes attributes) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FeedAttributes(String volume, String chapter, String title, String translatedLanguage,
                                  Instant publishAt, Instant updatedAt) {}
}
