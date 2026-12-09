package br.com.mangatracker.catalog.mangadex;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.catalog.mangadex.MangaDexProviderState.State;
import br.com.mangatracker.catalog.web.ProviderHttpFailure;
import br.com.mangatracker.chapter.ChapterFeed.RateLimited;
import br.com.mangatracker.chapter.ChapterFeed.ServiceCooldown;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MangaDexSearchTest {
    private static final String MANGA_PATH = "/manga";

    @RegisterExtension
    static WireMockExtension upstream = WireMockExtension.newInstance()
            .options(options().dynamicPort())
            .build();

    @Test
    void sendsEncodedTitleAndPaginationAndMapsLocalizedTitles() {
        String title = "ブルーロック + A&B";
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH))
                .withQueryParam("title", equalTo(title))
                .withQueryParam("limit", equalTo("5"))
                .withQueryParam("offset", equalTo("10"))
                .withHeader("User-Agent", equalTo("MangaTrackerPOC/0.1"))
                .willReturn(okJson("""
                        {"result":"ok","response":"collection","limit":5,"offset":10,"total":14,
                         "data":[{"id":"4141c5dc-c525-4df5-afd7-cc7d192a832f","type":"manga",
                                  "attributes":{"title":{"ja":"ブルーロック","ja-ro":"Blue Lock"},"year":2018}}]}
                        """)));

        var page = searchWithTimeout(Duration.ofSeconds(2)).search(title, 5, 10);

        assertThat(page.provider()).isEqualTo("mangadex");
        assertThat(page.limit()).isEqualTo(5);
        assertThat(page.offset()).isEqualTo(10);
        assertThat(page.total()).isEqualTo(14);
        assertThat(page.data()).singleElement().satisfies(manga -> {
            assertThat(manga.externalId()).isEqualTo("4141c5dc-c525-4df5-afd7-cc7d192a832f");
            assertThat(manga.title()).containsEntry("ja", "ブルーロック").containsEntry("ja-ro", "Blue Lock");
        });
    }

    @Test
    void returnsEmptyPage() {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(okJson("""
                {"result":"ok","response":"collection","limit":5,"offset":0,"total":0,"data":[]}
                """)));

        assertThat(searchWithTimeout(Duration.ofSeconds(2)).search("Blue Lock", 5, 0).data()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 500, 503})
    void translatesHttpErrorsWithoutRetrying(int status) {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(aResponse().withStatus(status)));

        assertThatThrownBy(() -> searchWithTimeout(Duration.ofSeconds(2)).search("Blue Lock", 5, 0))
                .isInstanceOf(Unavailable.class).hasMessageContaining("HTTP " + status);
        upstream.verify(1, getRequestedFor(urlPathEqualTo(MANGA_PATH)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void pausesAfterTooManyRequests(boolean validHeaders) {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(aResponse().withStatus(429)
                .withHeader("Retry-After", validHeaders ? "0" : "invalid")
                .withHeader("X-RateLimit-Retry-After",
                        validHeaders ? Long.toString(Instant.now().plusSeconds(600).getEpochSecond()) : "invalid")));
        var search = searchWithTimeout(Duration.ofSeconds(2));

        assertThatThrownBy(() -> search.search("Blue Lock", 5, 0))
                .isInstanceOfSatisfying(RateLimited.class, failure -> {
                    var response = ProviderHttpFailure.response(failure, "Provider unavailable");
                    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(Long.parseLong(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isPositive();
                });
        assertThatThrownBy(() -> search.search("Blue Lock", 5, 0))
                .isInstanceOf(Unavailable.class).hasMessageContaining("suspended");
        upstream.verify(1, getRequestedFor(urlPathEqualTo(MANGA_PATH)));
    }

    @Test
    void treatsServiceRetryAfterAs503AndPausesFeedAndSearch() {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(aResponse().withStatus(503)
                .withHeader(HttpHeaders.RETRY_AFTER, "30")));
        var search = searchWithTimeout(Duration.ofSeconds(2));

        assertThatThrownBy(() -> search.search("Blue Lock", 5, 0))
                .isInstanceOfSatisfying(ServiceCooldown.class, failure -> {
                    var response = ProviderHttpFailure.response(failure, "Provider unavailable");
                    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(Long.parseLong(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isPositive();
                });
        assertThatThrownBy(() -> search.fetchChapters("manga", 100, 0)).isInstanceOf(ServiceCooldown.class);
        upstream.verify(1, anyRequestedFor(anyUrl()));
    }

    @Test
    void searchWaitsBrieflyForTheSharedPermitAfterAFeedRequest() {
        upstream.stubFor(get(urlPathEqualTo("/manga/manga/feed")).willReturn(okJson("""
                {"result":"ok","response":"collection","limit":100,"offset":0,"total":0,"data":[]}
                """)));
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(okJson("""
                {"result":"ok","response":"collection","limit":5,"offset":0,"total":0,"data":[]}
                """)));
        var search = searchWithTimeout(Duration.ofSeconds(2));

        search.fetchChapters("manga", 100, 0);
        assertThat(search.search("Blue Lock", 5, 0).data()).isEmpty();
        upstream.verify(2, anyRequestedFor(anyUrl()));
    }

    @Test
    void suspendsRequestsAfterForbidden() {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(aResponse().withStatus(403)));
        var search = searchWithTimeout(Duration.ofSeconds(2));

        assertThatThrownBy(() -> search.search("Blue Lock", 5, 0)).hasMessageContaining("blocked");
        assertThatThrownBy(() -> search.search("Blue Lock", 5, 0)).hasMessageContaining("suspended");
        upstream.verify(1, getRequestedFor(urlPathEqualTo(MANGA_PATH)));
    }

    @Test
    void rejectsInvalidCollection() {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(okJson("""
                {"result":"ok","response":"collection","data":[]}
                """)));

        assertThatThrownBy(() -> searchWithTimeout(Duration.ofSeconds(2)).search("Blue Lock", 5, 0))
                .isInstanceOf(Unavailable.class).hasMessage("Invalid MangaDex collection");
    }

    @Test
    void timesOutOnSlowResponse() {
        upstream.stubFor(get(urlPathEqualTo(MANGA_PATH)).willReturn(okJson("{}").withFixedDelay(1_000)));

        assertThatThrownBy(() -> searchWithTimeout(Duration.ofMillis(150)).search("Blue Lock", 5, 0))
                .isInstanceOf(Unavailable.class).hasRootCauseInstanceOf(SocketTimeoutException.class);
    }

    private MangaDexSearch searchWithTimeout(Duration readTimeout) {
        var state = new AtomicReference<>(State.EMPTY);
        var store = mock(MangaDexProviderState.class);
        when(store.read()).thenAnswer(invocation -> state.get());
        doAnswer(invocation -> {
            state.updateAndGet(previous -> previous.merge(invocation.getArgument(0)));
            return null;
        }).when(store).save(any(State.class));
        return new MangaDexSearch(RestClient.builder(), new MangaDexRequestGate(Clock.systemUTC(), store),
                new SimpleMeterRegistry(), upstream.baseUrl(),
                "MangaTrackerPOC/0.1", Duration.ofSeconds(2), readTimeout);
    }
}
