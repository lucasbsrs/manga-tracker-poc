package br.com.mangatracker.sync;

import br.com.mangatracker.sync.SyncStore.Cadence;
import br.com.mangatracker.sync.SyncStore.Outcome;
import br.com.mangatracker.sync.SyncStore.Tracking;
import br.com.mangatracker.sync.SyncStore.Trigger;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"tracker.sync.batch-size=2", "tracker.sync.interval=PT30M"})
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class TrackingScheduleTest {
    private static final String SCHEMA = "tracking_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2025-04-01T12:00:00Z");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final JdbcClient jdbc;
    private final SyncStore store;
    private final TestRestTemplate http;

    TrackingScheduleTest(JdbcClient jdbc, SyncStore store, TestRestTemplate http) {
        this.jdbc = jdbc;
        this.store = store;
        this.http = http;
    }

    @Test
    void selectsBoundedDueBatchesAndRetainsDataWhenTrackingIsDisabled() {
        long active = manga(Cadence.ACTIVE);
        long monthly = manga(Cadence.MONTHLY);
        long hiatus = manga(Cadence.HIATUS);
        long finished = manga(Cadence.ON_DEMAND);
        assertThat(store.dueTargets(NOW)).extracting(SyncStore.Target::id).containsExactly(active, monthly);
        finish(active);
        finish(monthly);
        assertThat(store.dueTargets(NOW)).extracting(SyncStore.Target::id).containsExactly(hiatus);
        finish(hiatus);
        assertThat(store.dueTargets(NOW)).isEmpty();
        assertThat(store.tracking(active)).contains(new Tracking(true, Cadence.ACTIVE, NOW.plus(Duration.ofMinutes(30))));
        assertThat(store.tracking(monthly)).contains(new Tracking(true, Cadence.MONTHLY, NOW.plus(Duration.ofHours(12))));
        assertThat(store.tracking(hiatus)).contains(new Tracking(true, Cadence.HIATUS, NOW.plus(Duration.ofDays(7))));

        assertThat(store.enqueue(finished, NOW)).isPresent();
        assertThat(store.dueTargets(NOW)).extracting(SyncStore.Target::id).containsExactly(finished);
        finish(finished);
        assertThat(store.tracking(finished)).contains(new Tracking(true, Cadence.ON_DEMAND, null));

        String path = "/api/mangas/" + active + "/tracking";
        http.put(path, Map.of("enabled", false, "cadence", "ACTIVE"));
        assertThat(http.getForObject(path, Tracking.class)).isEqualTo(new Tracking(false, Cadence.ACTIVE, null));
        assertThat(store.dueTargets(NOW.plus(Duration.ofMinutes(30)))).isEmpty();
        assertThat(store.runs(active, 10, 0)).hasSize(1);
        store.configureTracking(monthly, false, Cadence.MONTHLY, NOW);
        store.configureTracking(hiatus, false, Cadence.HIATUS, NOW);
        http.put(path, Map.of("enabled", true, "cadence", "ACTIVE"));
        var resumed = http.getForObject(path, Tracking.class);
        assertThat(resumed.nextSyncAt()).isNotNull();
        assertThat(store.dueTargets(resumed.nextSyncAt())).extracting(SyncStore.Target::id).containsExactly(active);
        assertThat(store.target(active)).isPresent();
        assertThat(store.runs(active, 10, 0)).hasSize(1);
    }

    private long manga(Cadence cadence) {
        return jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, tracking_started_at, tracking_cadence)
                VALUES ('mangadex', :external, '{"en":"test"}', :started, :cadence) RETURNING id
                """).param("external", UUID.randomUUID().toString())
                .param("started", NOW.atOffset(ZoneOffset.UTC)).param("cadence", cadence.name())
                .query(Long.class).single();
    }

    private void finish(long mangaId) {
        long run = store.startRun(mangaId, Trigger.SCHEDULED, NOW, NOW);
        store.finish(run, Outcome.COMPLETED, null, NOW);
    }
}
