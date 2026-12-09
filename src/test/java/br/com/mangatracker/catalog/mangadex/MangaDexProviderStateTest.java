package br.com.mangatracker.catalog.mangadex;

import br.com.mangatracker.chapter.ChapterFeed.ProviderBlocked;
import br.com.mangatracker.chapter.ChapterFeed.RateLimitPaused;
import br.com.mangatracker.chapter.ChapterFeed.ServiceCooldown;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MangaDexProviderStateTest {
    private static final String SCHEMA = "provider_test_" + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final JdbcClient jdbc;

    MangaDexProviderStateTest(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    void reconstructedGateHonorsDurableDeadlinesAndBlock() {
        Instant now = Instant.parse("2025-04-01T12:00:00Z");
        var gate = gateAt(now);
        var rateLimit = new HttpHeaders();
        rateLimit.set(HttpHeaders.RETRY_AFTER, "60");
        rateLimit.set("X-RateLimit-Retry-After", Long.toString(now.plusSeconds(90).getEpochSecond()));
        assertThat(gate.pause(rateLimit)).isEqualTo(now.plusSeconds(90));

        var shorter = new HttpHeaders();
        shorter.set(HttpHeaders.RETRY_AFTER, "30");
        gateAt(now).pause(shorter);
        assertThatThrownBy(() -> gateAt(now.plusSeconds(89)).acquire())
                .isInstanceOfSatisfying(RateLimitPaused.class,
                        pause -> assertThat(pause.retryAt()).isEqualTo(now.plusSeconds(90)));

        var maintenance = new HttpHeaders();
        maintenance.set(HttpHeaders.RETRY_AFTER, "Tue, 01 Apr 2025 12:02:00 GMT");
        assertThat(gateAt(now).pauseService(maintenance)).isEqualTo(now.plusSeconds(120));
        assertThatThrownBy(() -> gateAt(now.plusSeconds(90)).awaitPermit())
                .isInstanceOf(ServiceCooldown.class);
        gateAt(now.plusSeconds(120)).acquire();

        gate.block();
        assertThatThrownBy(() -> gateAt(now.plusSeconds(121)).acquire()).isInstanceOf(ProviderBlocked.class);
    }

    private MangaDexRequestGate gateAt(Instant time) {
        return new MangaDexRequestGate(Clock.fixed(time, ZoneOffset.UTC), new MangaDexProviderState(jdbc));
    }
}
