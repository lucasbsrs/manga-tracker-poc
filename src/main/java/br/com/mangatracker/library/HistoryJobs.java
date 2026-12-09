package br.com.mangatracker.library;

import br.com.mangatracker.chapter.ChapterFeed.ProviderBlocked;
import br.com.mangatracker.chapter.ChapterFeed.ProviderCooldown;
import br.com.mangatracker.chapter.ChapterHistory;
import br.com.mangatracker.chapter.ChapterImportLock;
import br.com.mangatracker.chapter.ImportChapterHistory;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class HistoryJobs {
    private static final int MAX_ATTEMPTS = 3;
    private final JdbcClient jdbc;
    private final ChapterHistory history;
    private final ImportChapterHistory importer;
    private final ChapterImportLock lock;
    private final Clock clock;

    public HistoryJobs(JdbcClient jdbc, ChapterHistory history, ImportChapterHistory importer,
                       ChapterImportLock lock, Clock clock) {
        this.jdbc = jdbc;
        this.history = history;
        this.importer = importer;
        this.lock = lock;
        this.clock = clock;
    }

    void enqueue(long mangaId) {
        if (history.status(mangaId) == ChapterHistory.Status.COMPLETED) {
            return;
        }
        jdbc.sql("""
                INSERT INTO tracking_job (manga_id, state, next_attempt_at, updated_at)
                VALUES (:id, 'PENDING', :now, :now) ON CONFLICT (manga_id) DO NOTHING
                """).param("id", mangaId).param("now", utc(clock.instant())).update();
    }

    Job status(long mangaId) {
        return jdbc.sql("SELECT * FROM tracking_job WHERE manga_id = :id").param("id", mangaId)
                .query(MAP_JOB).optional()
                .orElseGet(() -> new Job(mangaId, history.status(mangaId).name(), 0, null, null));
    }

    boolean retry(long mangaId) {
        return jdbc.sql("""
                UPDATE tracking_job SET state = 'PENDING', attempts = 0,
                    next_attempt_at = :now, updated_at = :now, result_code = NULL
                WHERE manga_id = :id AND state IN ('FAILED', 'PARTIAL') AND next_attempt_at <= :now
                """).param("id", mangaId).param("now", utc(clock.instant())).update() == 1;
    }

    @Scheduled(fixedDelayString = "${tracker.history.poll-interval:PT15S}",
            initialDelayString = "${tracker.history.initial-delay:PT15S}", scheduler = "chapterSyncScheduler")
    public void tick() {
        if (!lock.acquire(ChapterImportLock.SCHEDULER_KEY)) {
            return;
        }
        try {
            claim().ifPresent(this::process);
        } finally {
            lock.release(ChapterImportLock.SCHEDULER_KEY);
        }
    }

    private Optional<Job> claim() {
        return jdbc.sql("""
                WITH selected AS (
                    SELECT manga_id FROM tracking_job j
                    WHERE (j.state = 'RUNNING' OR (j.state = 'PENDING' AND j.next_attempt_at <= :now))
                      AND EXISTS (SELECT 1 FROM user_library l WHERE l.manga_id = j.manga_id)
                    ORDER BY (j.state = 'RUNNING') DESC, next_attempt_at, manga_id LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE tracking_job j SET state = 'RUNNING', updated_at = :now,
                    attempts = attempts + CASE WHEN j.state = 'PENDING' THEN 1 ELSE 0 END
                FROM selected WHERE j.manga_id = selected.manga_id RETURNING j.*
                """).param("now", utc(clock.instant())).query(MAP_JOB).optional();
    }

    private void process(Job job) {
        try {
            var outcome = history.status(job.mangaId());
            if (outcome != ChapterHistory.Status.COMPLETED) {
                outcome = importer.execute(job.mangaId()).status();
            }
            update(job, outcome.name(), outcome == ChapterHistory.Status.PARTIAL ? "HISTORY_PARTIAL" : null,
                    clock.instant().plusSeconds(900), job.attempts());
        } catch (ProviderCooldown ex) {
            Instant minimum = clock.instant().plusSeconds(60);
            update(job, "PENDING", "PROVIDER_COOLDOWN", ex.retryAt().isAfter(minimum) ? ex.retryAt() : minimum,
                    Math.max(0, job.attempts() - 1));
        } catch (ImportChapterHistory.AlreadyRunning ex) {
            update(job, "PENDING", "CHAPTER_LOCKED", clock.instant().plusSeconds(60), Math.max(0, job.attempts() - 1));
        } catch (ProviderBlocked ex) {
            update(job, "FAILED", "PROVIDER_BLOCKED", clock.instant().plusSeconds(900), job.attempts());
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(HistoryJobs.class).warn("History job failed for manga {}", job.mangaId(), ex);
            boolean exhausted = job.attempts() >= MAX_ATTEMPTS;
            update(job, exhausted ? "FAILED" : "PENDING", "HISTORY_FAILED",
                    clock.instant().plusSeconds(exhausted ? 900 : 60L * job.attempts()), job.attempts());
        }
    }

    private void update(Job job, String state, String code, Instant next, int attempts) {
        jdbc.sql("""
                UPDATE tracking_job SET state = :state, result_code = :code, attempts = :attempts,
                    next_attempt_at = :next, updated_at = :now WHERE manga_id = :id AND state = 'RUNNING'
                """).param("id", job.mangaId()).param("state", state).param("code", code, java.sql.Types.VARCHAR)
                .param("next", utc(next)).param("now", utc(clock.instant())).param("attempts", attempts).update();
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static final RowMapper<Job> MAP_JOB = (row, index) -> {
        String state = row.getString("state");
        return new Job(row.getLong("manga_id"), state, row.getInt("attempts"),
                "COMPLETED".equals(state) || "RUNNING".equals(state)
                        ? null : row.getObject("next_attempt_at", OffsetDateTime.class).toInstant(),
                row.getString("result_code"));
    };

    public record Job(long mangaId, String status, int attempts, Instant nextAttemptAt, String resultCode) {}
}
