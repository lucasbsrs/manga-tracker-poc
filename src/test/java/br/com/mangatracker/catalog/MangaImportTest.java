package br.com.mangatracker.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MangaImportTest {
    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
    }

    private final TestRestTemplate http;
    private final JdbcClient jdbc;

    MangaImportTest(TestRestTemplate http, JdbcClient jdbc) {
        this.http = http;
        this.jdbc = jdbc;
    }

    @Test
    void concurrentImportsAndRetryReturnTheSameStoredManga() throws Exception {
        String externalId = UUID.randomUUID().toString();
        String path = "/manga/" + externalId;
        upstream.stubFor(get(path).willReturn(aResponse().withStatus(200).withFixedDelay(250)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"result":"ok","response":"entity","data":{"id":"%s","type":"manga",
                          "attributes":{"title":{"ja":"ブルーロック","en":"Blue Lock"},
                          "originalLanguage":"ja","status":"ongoing"}}}
                        """.formatted(externalId))));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> importManga("mangadex", externalId));
            var second = executor.submit(() -> importManga("mangadex", externalId.toUpperCase(Locale.ROOT)));
            var responses = java.util.List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));

            assertThat(responses).extracting(ResponseEntity::getStatusCode)
                    .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.OK);
            var created = responses.stream().filter(response -> response.getStatusCode() == HttpStatus.CREATED)
                    .findFirst().orElseThrow();
            var body = created.getBody();
            assertThat(body).isNotNull();
            assertThat(body.get("id").isIntegralNumber()).isTrue();
            assertThat(body.get("provider").asText()).isEqualTo("mangadex");
            assertThat(body.get("externalId").asText()).isEqualTo(externalId);
            assertThat(body.at("/title/ja").asText()).isEqualTo("ブルーロック");
            assertThat(body.get("originalLanguage").asText()).isEqualTo("ja");
            assertThat(body.get("status").asText()).isEqualTo("ongoing");
            assertThat(body.get("trackingStartedAt").asText()).isNotBlank();
            assertThat(responses).extracting(ResponseEntity::getBody).containsOnly(body);

            var location = created.getHeaders().getLocation();
            assertThat(location).hasToString("/api/mangas/" + body.get("id").asLong());
            assertThat(http.getForEntity(location.toString(), JsonNode.class).getBody()).isEqualTo(body);
            assertThat(importManga("mangadex", externalId).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(jdbc.sql("SELECT count(*) FROM manga WHERE provider = 'mangadex' AND external_id = :id")
                    .param("id", externalId).query(Long.class).single()).isEqualTo(1L);
            upstream.verify(1, getRequestedFor(urlEqualTo(path)));
        }
    }

    @Test
    void rejectsInvalidReferencesAndUnknownLocalIds() {
        assertThat(importManga("mangadex", "invalid").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(importManga("unknown", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/api/mangas/" + Long.MAX_VALUE, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<JsonNode> importManga(String provider, String externalId) {
        return http.postForEntity("/api/mangas", new Request(provider, externalId), JsonNode.class);
    }

    private record Request(String provider, String externalId) {}
}
