package br.com.mangatracker.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "tracker.sync.poll-interval=PT2S", "tracker.sync.initial-delay=PT4S"
})
@DirtiesContext
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ScheduledDetectionTest {
    private static final String SCHEMA = "detection_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant CUTOFF = Instant.parse("2025-04-01T12:00:00Z");
    private static final String EXTERNAL_ID = UUID.randomUUID().toString();
    private static final String FEED = "/manga/" + EXTERNAL_ID + "/feed";

    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final TestRestTemplate http;
    private final JdbcClient jdbc;

    ScheduledDetectionTest(TestRestTemplate http, JdbcClient jdbc) {
        this.http = http;
        this.jdbc = jdbc;
    }

    @Test
    void scheduledRunExposesDelayAndHistoryWithoutCountingReplaysOrHistoricalPublications() throws Exception {
        String historical = publication(UUID.randomUUID(), "1", "\"2025-04-01T10:30:00Z\"");
        UUID newId = UUID.randomUUID();
        String detected = publication(newId, "2", "\"2025-04-01T11:59:55Z\"");
        String invalid = publication(UUID.randomUUID(), "3", "null");
        upstream.stubFor(get(urlPathEqualTo(FEED)).withQueryParam("publishAtSince", absent())
                .withQueryParam("updatedAtSince", absent()).willReturn(page(1, historical)));
        upstream.stubFor(get(urlPathEqualTo(FEED)).withQueryParam("order[publishAt]", equalTo("asc"))
                .atPriority(10).willReturn(page(0, "")));
        upstream.stubFor(get(urlPathEqualTo(FEED)).withQueryParam("order[updatedAt]", equalTo("asc"))
                .willReturn(page(0, "")));

        long id = jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, tracking_started_at)
                VALUES ('mangadex', :external, '{"en":"Test"}', '2025-04-01T10:00:00Z') RETURNING id
                """).param("external", EXTERNAL_ID).query(Long.class).single();
        String manga = "/api/mangas/" + id;
        var history = http.postForEntity(manga + "/chapters/import", null, JsonNode.class);
        assertThat(history.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(history.getBody().path("status").asText()).isEqualTo("COMPLETED");
        assertThat(http.getForEntity("/actuator/metrics/tracker.sync.detection.delay", JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        upstream.stubFor(get(urlPathEqualTo(FEED)).withQueryParam("order[updatedAt]", equalTo("asc"))
                .atPriority(1).willReturn(page(2, detected + "," + invalid)));
        await(() -> jdbc.sql("""
                SELECT count(*) FROM sync_run WHERE status = 'COMPLETED' AND publications_inserted = 2
                """).query(Long.class).single() == 1);
        jdbc.sql("UPDATE manga SET next_sync_at = CAST('2025-04-01T12:00:00Z' AS timestamptz) WHERE id = :id")
                .param("id", id).update();
        await(() -> jdbc.sql("""
                SELECT count(*) FROM sync_run replay
                WHERE replay.status = 'COMPLETED' AND replay.publications_inserted = 0
                    AND replay.id > (SELECT min(id) FROM sync_run WHERE publications_inserted = 2)
                """).query(Long.class).single() > 0);

        var chapters = http.getForObject(manga + "/chapters?language=pt-br", JsonNode.class).path("data");
        assertThat(chapters).hasSize(3);
        assertThat(chapters.get(0).at("/publications/0/detectionDelaySeconds").isNull()).isTrue();
        var newPublication = chapters.get(1).at("/publications/0");
        assertThat(newPublication.path("externalId").asText()).isEqualTo(newId.toString());
        assertThat(newPublication.path("language").asText()).isEqualTo("pt-br");
        assertThat(newPublication.path("publishAt").asText()).isEqualTo("2025-04-01T11:59:55Z");
        assertThat(newPublication.path("firstSeenAt").asText()).isEqualTo("2025-04-01T12:00:00Z");
        assertThat(newPublication.path("detectionDelaySeconds").asDouble()).isEqualTo(5.0);
        assertThat(chapters.get(2).at("/publications/0/detectionDelaySeconds").isNull()).isTrue();
        assertMetric("tracker.sync.detection.delay", "COUNT", 1);
        assertMetric("tracker.sync.detection.delay", "TOTAL_TIME", 5);
        assertMetric("tracker.sync.detection.invalid", "COUNT", 1);

        var runs = http.getForObject(manga + "/sync-runs", JsonNode.class).path("data");
        assertThat(runs).anySatisfy(run -> {
            assertThat(run.path("trigger").asText()).isEqualTo("SCHEDULED");
            assertThat(run.path("status").asText()).isEqualTo("COMPLETED");
            assertThat(run.path("publicationsInserted").asInt()).isEqualTo(2);
            assertThat(run.path("pagesProcessed").asInt()).isEqualTo(2);
            assertThat(run.path("durationMillis").isNumber()).isTrue();
        });
        var page = http.getForObject(manga + "/sync-runs?limit=1&offset=1", JsonNode.class);
        assertThat(page.path("data")).hasSize(1);
        assertThat(page.path("offset").asInt()).isEqualTo(1);
        assertThat(http.getForEntity(manga + "/sync-runs?limit=101", JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity("/api/mangas/999/sync-runs", JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private void assertMetric(String metric, String statistic, double expected) {
        var measurements = http.getForObject("/actuator/metrics/" + metric, JsonNode.class).path("measurements");
        assertThat(measurements).anySatisfy(sample -> {
            assertThat(sample.path("statistic").asText()).isEqualTo(statistic);
            assertThat(sample.path("value").asDouble()).isEqualTo(expected);
        });
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int attempt = 0; attempt < 150; attempt++) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("scheduled run and replay completed").isTrue();
    }

    private static ResponseDefinitionBuilder page(int total, String items) {
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"result":"ok","response":"collection","limit":100,"offset":0,"total":%d,"data":[%s]}
                """.formatted(total, items));
    }

    private static String publication(UUID id, String number, String publishAt) {
        return """
                {"id":"%s","type":"chapter","attributes":{"chapter":"%s","translatedLanguage":"pt-br",
                "publishAt":%s,"updatedAt":"2025-04-01T11:59:55Z"}}
                """.formatted(id, number, publishAt);
    }

    @TestConfiguration
    static class DetectionClock {
        @Bean
        @Primary
        Clock detectionClock() {
            return Clock.fixed(CUTOFF, ZoneOffset.UTC);
        }
    }
}
