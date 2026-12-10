package br.com.mangatracker.identity;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class BetaActivity implements PersonalDataSection {
    private static final Logger log = LoggerFactory.getLogger(BetaActivity.class);
    private final JdbcClient jdbc;
    private final Clock clock;
    private final boolean enabled;

    BetaActivity(JdbcClient jdbc, Clock clock, @Value("${tracker.beta.metrics-enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
    }

    boolean enabled() {
        return enabled;
    }

    void record(Accounts.Profile profile) {
        if (!enabled || !"USER".equals(profile.role())) return;
        try {
            jdbc.sql("""
                    INSERT INTO beta_weekly_activity (user_id, week_start)
                    SELECT id, :week FROM app_user WHERE id = :id AND enabled
                    ON CONFLICT DO NOTHING
                    """).param("id", profile.id()).param("week", week()).update();
        } catch (DataAccessException error) {
            log.warn("Could not record weekly beta activity");
        }
    }

    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT24H")
    void purgeExpiredWeeks() {
        jdbc.sql("DELETE FROM beta_weekly_activity WHERE week_start < :floor")
                .param("floor", week().minusWeeks(11)).update();
    }

    private LocalDate week() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC)).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    @Override
    public String name() {
        return "betaWeeks";
    }

    @Override
    public List<LocalDate> exportFor(long accountId) {
        return jdbc.sql("SELECT week_start FROM beta_weekly_activity WHERE user_id = :id ORDER BY week_start")
                .param("id", accountId).query(LocalDate.class).list();
    }
}
