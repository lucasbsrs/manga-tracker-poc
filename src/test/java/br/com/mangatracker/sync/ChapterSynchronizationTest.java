package br.com.mangatracker.sync;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "debug=false")
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ChapterSynchronizationTest {
    private static final String SCHEMA = "sync_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant TRACKING_START = Instant.parse("2025-04-01T10:00:00Z");

    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final ChapterSynchronization sync;
    private final JdbcClient jdbc;
    private final SyncClock clock;
    private final MeterRegistry metrics;
    private final ScheduledTaskHolder tasks;
    private final TestRestTemplate http;

    ChapterSynchronizationTest(ChapterSynchronization sync, JdbcClient jdbc, SyncClock clock,
                               MeterRegistry metrics, ScheduledTaskHolder tasks, TestRestTemplate http) {
        this.sync = sync;
        this.jdbc = jdbc;
        this.clock = clock;
        this.metrics = metrics;
        this.tasks = tasks;
        this.http = http;
    }

    @Test
    void replaysPartialPagesAndPersistsIndependentCheckpointsWithoutRetryingRateLimits() {
        assertThat(tasks.getScheduledTasks()).anySatisfy(task ->
                assertThat(task.getTask()).isInstanceOfSatisfying(FixedRateTask.class, schedule -> {
                    assertThat(schedule.getIntervalDuration()).isEqualTo(Duration.ofMinutes(1));
                    assertThat(schedule.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(15));
                }));
        String path = "/manga/" + registerManga() + "/feed";
        String since = "2025-04-01T09:00:00";
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        stubPage(path, "publishAt", since, 0, 2, publication(firstId, "1"));
        upstream.stubFor(query(path, "publishAt", since, 1).willReturn(aResponse().withStatus(503)));
        stubPage(path, "updatedAt", since, 0, 0, "");

        sync.tick();

        assertThat(latestRun()).isEqualTo("FAILED");
        assertThat(checkpoint("PUBLISHED").nextOffset()).isEqualTo(1);
        assertThat(checkpoint("PUBLISHED").confirmed()).isNull();
        assertThat(checkpoint("UPDATED").confirmed()).isEqualTo(clock.now);
        assertThat(publications()).isEqualTo(1L);
        Instant firstSeen = firstSeen(firstId);
        assertThat(metrics.get("tracker.sync.retries").counter().count()).isEqualTo(2);
        upstream.verify(3, getRequestedFor(urlPathEqualTo(path)).withQueryParam("offset", equalTo("1")));

        jdbc.sql("UPDATE sync_run SET status = 'RUNNING', finished_at = NULL, result_code = NULL").update();
        upstream.resetAll();
        clock.now = clock.now.plus(Duration.ofMinutes(15));
        stubPage(path, "publishAt", since, 0, 2, publication(firstId, "1"));
        stubPage(path, "publishAt", since, 1, 2, publication(secondId, "2"));
        stubPage(path, "updatedAt", "2025-04-01T11:00:00", 0, 0, "");
        sync.tick();

        assertThat(latestRun()).isEqualTo("COMPLETED");
        assertThat(jdbc.sql("SELECT result_code FROM sync_run ORDER BY id LIMIT 1").query(String.class).single())
                .isEqualTo("INTERRUPTED");
        assertThat(checkpoint("PUBLISHED").confirmed()).isEqualTo(clock.now);
        assertThat(checkpoint("UPDATED").confirmed()).isEqualTo(clock.now);
        assertThat(publications()).isEqualTo(2L);
        assertThat(firstSeen(firstId)).isEqualTo(firstSeen);
        assertThat(metrics.get("tracker.sync.publications.inserted").counter().count()).isEqualTo(2);
        assertThat(metrics.get("tracker.sync.detection.delay").timer().count()).isEqualTo(2);

        upstream.resetAll();
        Instant lastConfirmed = clock.now;
        clock.now = clock.now.plus(Duration.ofMinutes(15));
        stubPage(path, "publishAt", "2025-04-01T11:15:00", 0, 3, publication(firstId, "1"));
        stubPage(path, "publishAt", "2025-04-01T11:15:00", 1, 2, publication(firstId, "1"));
        stubPage(path, "updatedAt", "2025-04-01T11:15:00", 0, 0, "");
        sync.tick();
        assertThat(latestRun()).isEqualTo("PARTIAL");
        assertThat(jdbc.sql("SELECT result_code FROM sync_run ORDER BY id DESC LIMIT 1")
                .query(String.class).single()).isEqualTo("PROVIDER_FEED_CHANGED");
        assertThat(checkpoint("PUBLISHED").confirmed()).isEqualTo(lastConfirmed);
        assertThat(checkpoint("UPDATED").confirmed()).isEqualTo(clock.now);
        assertThat(publications()).isEqualTo(2L);

        upstream.resetAll();
        upstream.stubFor(query(path, "publishAt", "2025-04-01T11:15:00", 0)
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "900")));
        Instant lastUpdated = clock.now;
        clock.now = clock.now.plus(Duration.ofMinutes(15));
        sync.tick();
        assertThat(latestRun()).isEqualTo("DEFERRED");
        sync.tick();
        assertThat(latestRun()).isEqualTo("DEFERRED");
        assertThat(checkpoint("PUBLISHED").confirmed()).isEqualTo(lastConfirmed);
        assertThat(checkpoint("UPDATED").confirmed()).isEqualTo(lastUpdated);
        assertThat(metrics.get("tracker.sync.rate.limited").counter().count()).isEqualTo(1);
        var response = http.getForEntity("/api/providers/mangadex/manga?title=Blue%20Lock", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).matches("\\d+");
        assertThat(jdbc.sql("SELECT rate_limited_until FROM provider_state WHERE provider = 'mangadex'")
                .query(OffsetDateTime.class).single().toInstant()).isEqualTo(clock.now.plusSeconds(900));
        upstream.verify(1, getRequestedFor(urlPathEqualTo(path)));
        upstream.verify(0, getRequestedFor(urlPathEqualTo("/manga")));
    }

    private String registerManga() {
        String externalId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, tracking_started_at)
                VALUES ('mangadex', :externalId, '{"en":"Test"}', :started)
                """).param("externalId", externalId).param("started", TRACKING_START.atOffset(ZoneOffset.UTC)).update();
        return externalId;
    }

    private String latestRun() {
        return jdbc.sql("SELECT status FROM sync_run ORDER BY id DESC LIMIT 1").query(String.class).single();
    }

    private Checkpoint checkpoint(String query) {
        return jdbc.sql("SELECT confirmed_through, next_offset FROM sync_checkpoint WHERE query_type = :query")
                .param("query", query).query((row, index) -> {
                    var confirmed = row.getObject("confirmed_through", OffsetDateTime.class);
                    return new Checkpoint(confirmed == null ? null : confirmed.toInstant(), row.getInt("next_offset"));
                }).single();
    }

    private long publications() {
        return jdbc.sql("SELECT count(*) FROM chapter_publication").query(Long.class).single();
    }

    private Instant firstSeen(String externalId) {
        return jdbc.sql("SELECT first_seen_at FROM chapter_publication WHERE external_id = :externalId")
                .param("externalId", externalId).query(OffsetDateTime.class).single().toInstant();
    }

    private void stubPage(String path, String field, String since, int offset, int total, String item) {
        upstream.stubFor(query(path, field, since, offset)
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"result":"ok","response":"collection","limit":100,"offset":%d,"total":%d,"data":[%s]}
                        """.formatted(offset, total, item))));
    }

    private static MappingBuilder query(String path, String field, String since, int offset) {
        return get(urlPathEqualTo(path)).withQueryParam(field + "Since", equalTo(since))
                .withQueryParam("order[" + field + "]", equalTo("asc"))
                .withQueryParam("offset", equalTo(Integer.toString(offset)));
    }

    private String publication(String id, String number) {
        return """
                {"id":"%s","type":"chapter","attributes":{"chapter":"%s","translatedLanguage":"en",
                "publishAt":"2025-04-01T11:30:00Z","updatedAt":"2025-04-01T11:30:00Z"}}
                """.formatted(id, number);
    }

    private record Checkpoint(Instant confirmed, int nextOffset) {}

    @TestConfiguration
    static class TestClockConfiguration {
        @Bean
        @Primary
        SyncClock syncClock() {
            return new SyncClock();
        }
    }

    static class SyncClock extends Clock {
        private Instant now = Instant.parse("2025-04-01T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
