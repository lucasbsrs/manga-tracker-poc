package br.com.mangatracker.catalog.mangadex;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class MangaDexProviderState {
    private final JdbcClient jdbc;

    MangaDexProviderState(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    State read() {
        return jdbc.sql("""
                SELECT rate_limited_until, unavailable_until, blocked
                FROM provider_state WHERE provider = 'mangadex'
                """).query((row, index) -> new State(instant(row.getObject(1, OffsetDateTime.class)),
                        instant(row.getObject(2, OffsetDateTime.class)), row.getBoolean(3)))
                .optional().orElse(State.EMPTY);
    }

    void save(State state) {
        jdbc.sql("""
                INSERT INTO provider_state (provider, rate_limited_until, unavailable_until, blocked)
                VALUES ('mangadex', :limited, :unavailable, :blocked)
                ON CONFLICT (provider) DO UPDATE SET
                    rate_limited_until = GREATEST(provider_state.rate_limited_until, EXCLUDED.rate_limited_until),
                    unavailable_until = GREATEST(provider_state.unavailable_until, EXCLUDED.unavailable_until),
                    blocked = provider_state.blocked OR EXCLUDED.blocked
                """).param("limited", utc(state.rateLimitedUntil()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("unavailable", utc(state.unavailableUntil()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("blocked", state.blocked()).update();
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    record State(Instant rateLimitedUntil, Instant unavailableUntil, boolean blocked) {
        static final State EMPTY = new State(null, null, false);

        State merge(State other) {
            return new State(latest(rateLimitedUntil, other.rateLimitedUntil),
                    latest(unavailableUntil, other.unavailableUntil), blocked || other.blocked);
        }

        private static Instant latest(Instant first, Instant second) {
            return first == null || (second != null && second.isAfter(first)) ? second : first;
        }
    }
}
