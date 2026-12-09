package br.com.mangatracker.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tracker.sync.initial-delay=PT1H")
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class SynchronizationBudgetTest {
    private static final String SCHEMA = "budget_test_" + UUID.randomUUID().toString().replace("-", "");

    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final JdbcClient jdbc;
    private final ChapterSynchronization sync;
    private final TestRestTemplate http;

    SynchronizationBudgetTest(JdbcClient jdbc, ChapterSynchronization sync, TestRestTemplate http) {
        this.jdbc = jdbc;
        this.sync = sync;
        this.http = http;
    }

    @Test
    void measuresRealWorkerAgainstTheProviderBudgetWithBacklog() {
        var started = Instant.now().minusSeconds(120).atOffset(ZoneOffset.UTC);
        for (int index = 0; index < 22; index++) {
            jdbc.sql("""
                    INSERT INTO manga (provider, external_id, titles, tracking_started_at)
                    VALUES ('mangadex', :id, '{"en":"Fixture"}', :started)
                    """).param("id", UUID.randomUUID().toString()).param("started", started).update();
        }
        upstream.stubFor(get(urlPathMatching("/manga/[^/]+/feed")).willReturn(okJson("""
                {"result":"ok","response":"collection","limit":100,"offset":0,"total":0,"data":[]}
                """)));

        sync.tick();

        upstream.verify(40, getRequestedFor(urlPathMatching("/manga/[^/]+/feed")));
        double requests = metric("tracker.provider.requests?tag=provider:mangadex", "COUNT");
        double cycle = metric("tracker.sync.cycle.duration", "TOTAL_TIME");
        double heap = metric("jvm.memory.used?tag=area:heap", "VALUE");
        double due = metric("tracker.sync.queue.due", "VALUE");
        double lag = metric("tracker.sync.queue.oldest.seconds", "VALUE");
        double checkpointAge = metric("tracker.sync.checkpoint.age.seconds?tag=query:UPDATED", "VALUE");
        assertThat(requests).isEqualTo(40);
        assertThat(cycle).isBetween(19.5, 60.0);
        assertThat(heap).isPositive();
        assertThat(due).isEqualTo(2);
        assertThat(lag).isGreaterThanOrEqualTo(120);
        assertThat(checkpointAge).isGreaterThanOrEqualTo(120);
        System.out.printf("M1.6 baseline requests=%.0f cycleSeconds=%.3f heapBytes=%.0f due=%.0f lagSeconds=%.3f updatedAgeSeconds=%.3f%n",
                requests, cycle, heap, due, lag, checkpointAge);

        sync.tick();

        upstream.verify(44, getRequestedFor(urlPathMatching("/manga/[^/]+/feed")));
        assertThat(metric("tracker.sync.queue.due", "VALUE")).isZero();
        assertThat(metric("tracker.sync.queue.oldest.seconds", "VALUE")).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sync_run WHERE status = 'COMPLETED'")
                .query(Long.class).single()).isEqualTo(22L);
    }

    private double metric(String path, String statistic) {
        var body = http.getForObject("/actuator/metrics/" + path, JsonNode.class);
        for (var sample : body.path("measurements")) {
            if (statistic.equals(sample.path("statistic").asText())) {
                return sample.path("value").asDouble();
            }
        }
        throw new AssertionError("Missing measurement " + statistic + " for " + path + ": " + body);
    }
}
