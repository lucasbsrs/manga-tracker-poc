package br.com.mangatracker.sync.persistence;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import br.com.mangatracker.sync.SyncStore;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresSyncStore implements SyncStore {
    private final JdbcClient jdbc;
    private final ChapterHistory chapters;
    private final TrackingPolicy policy;

    PostgresSyncStore(JdbcClient jdbc, ChapterHistory chapters, TrackingPolicy policy) {
        this.jdbc = jdbc;
        this.chapters = chapters;
        this.policy = policy;
    }

    private static final String TARGETS = """
                SELECT m.id, m.provider, m.external_id, m.tracking_started_at,
                       GREATEST(m.tracking_started_at, (
                           SELECT max(CASE WHEN c.query_type = 'RECONCILE' THEN c.window_end ELSE c.completed_at END)
                           FROM sync_checkpoint c
                           WHERE c.manga_id = m.id AND c.query_type IN ('HISTORY', 'RECONCILE')
                       )) AS last_full_scan_at
                FROM manga m
                """;
    private static final RowMapper<Target> TARGET_MAPPER =
            (row, index) -> new Target(row.getLong("id"), row.getString("provider"),
                row.getString("external_id"), row.getObject("tracking_started_at", OffsetDateTime.class).toInstant(),
                row.getObject("last_full_scan_at", OffsetDateTime.class).toInstant());

    @Override
    public List<Target> dueTargets(Instant now) {
        return jdbc.sql("""
                WITH open_jobs AS (
                    SELECT manga_id AS id, requested_at AS due_at, 0 AS priority
                    FROM sync_run WHERE status IN ('PENDING', 'RUNNING') AND sync_type = 'INCREMENTAL'
                    ORDER BY requested_at, manga_id LIMIT :limit
                ), due AS (
                    SELECT m.id, COALESCE(m.next_sync_at, m.tracking_started_at) AS due_at, 1 AS priority
                    FROM manga m
                    WHERE m.tracking_enabled AND m.tracking_cadence <> 'ON_DEMAND'
                      AND COALESCE(m.next_sync_at, m.tracking_started_at) <= :now
                      AND NOT EXISTS (SELECT 1 FROM sync_run r WHERE r.manga_id = m.id
                                      AND r.status IN ('PENDING', 'RUNNING') AND r.sync_type = 'INCREMENTAL')
                    ORDER BY due_at, m.id LIMIT :limit
                ), selected AS (
                    SELECT * FROM open_jobs UNION ALL SELECT * FROM due
                    ORDER BY priority, due_at, id LIMIT :limit
                )
                """ + TARGETS + " JOIN selected s ON s.id = m.id ORDER BY s.priority, s.due_at, s.id")
                .param("limit", policy.batchSize()).param("now", utc(now)).query(TARGET_MAPPER).list();
    }

    @Override
    public Optional<Target> target(long mangaId) {
        return jdbc.sql(TARGETS + " WHERE m.id = :id").param("id", mangaId).query(TARGET_MAPPER).optional();
    }

    private static final String TRACKING_FIELDS = """
            tracking_enabled, tracking_cadence,
            CASE WHEN tracking_enabled AND tracking_cadence <> 'ON_DEMAND'
                 THEN COALESCE(next_sync_at, tracking_started_at) END AS due_at
            """;
    private static final RowMapper<Tracking> TRACKING_MAPPER = (row, index) -> {
        var due = row.getObject("due_at", OffsetDateTime.class);
        return new Tracking(row.getBoolean("tracking_enabled"), Cadence.valueOf(row.getString("tracking_cadence")),
                due == null ? null : due.toInstant());
    };

    @Override
    public Optional<Tracking> tracking(long mangaId) {
        return jdbc.sql("SELECT " + TRACKING_FIELDS + " FROM manga WHERE id = :id")
                .param("id", mangaId).query(TRACKING_MAPPER).optional();
    }

    @Override
    public Optional<Tracking> configureTracking(long mangaId, boolean enabled, Cadence cadence, Instant now) {
        return jdbc.sql("""
                UPDATE manga SET tracking_enabled = :enabled, tracking_cadence = :cadence,
                    next_sync_at = CASE
                        WHEN NOT :enabled OR :cadence = 'ON_DEMAND' THEN NULL
                        WHEN NOT tracking_enabled OR tracking_cadence <> :cadence THEN :now
                        ELSE next_sync_at END
                WHERE id = :id RETURNING
                """ + TRACKING_FIELDS).param("id", mangaId).param("enabled", enabled)
                .param("cadence", cadence.name()).param("now", utc(now)).query(TRACKING_MAPPER).optional();
    }

    @Override
    public QueueSnapshot queueSnapshot(Instant now) {
        return jdbc.sql("""
                WITH ready AS (
                    SELECT requested_at AS due_at FROM sync_run
                    WHERE status IN ('PENDING', 'RUNNING') AND sync_type = 'INCREMENTAL'
                    UNION ALL
                    SELECT COALESCE(m.next_sync_at, m.tracking_started_at)
                    FROM manga m
                    WHERE m.tracking_enabled AND m.tracking_cadence <> 'ON_DEMAND'
                      AND NOT EXISTS (SELECT 1 FROM sync_run r WHERE r.manga_id = m.id
                                      AND r.status IN ('PENDING', 'RUNNING') AND r.sync_type = 'INCREMENTAL')
                ), queue AS (
                    SELECT count(*) AS due_works, EXTRACT(epoch FROM :now - min(due_at)) AS oldest_due
                    FROM ready WHERE due_at <= :now
                ), freshness AS (
                    SELECT
                        min(COALESCE(p.confirmed_through, m.tracking_started_at)) AS published,
                        min(COALESCE(u.confirmed_through, m.tracking_started_at)) AS updated,
                        min(GREATEST(m.tracking_started_at, h.completed_at, r.completed_at)) AS reconciled
                    FROM manga m
                    LEFT JOIN sync_checkpoint p ON p.manga_id = m.id AND p.query_type = 'PUBLISHED'
                    LEFT JOIN sync_checkpoint u ON u.manga_id = m.id AND u.query_type = 'UPDATED'
                    LEFT JOIN sync_checkpoint h ON h.manga_id = m.id AND h.query_type = 'HISTORY'
                    LEFT JOIN sync_checkpoint r ON r.manga_id = m.id AND r.query_type = 'RECONCILE'
                    WHERE m.tracking_enabled AND m.tracking_cadence <> 'ON_DEMAND'
                )
                SELECT due_works, oldest_due,
                       EXTRACT(epoch FROM :now - published) AS published_age,
                       EXTRACT(epoch FROM :now - updated) AS updated_age,
                       EXTRACT(epoch FROM :now - reconciled) AS reconcile_age
                FROM queue CROSS JOIN freshness
                """).param("now", utc(now)).query((row, index) -> new QueueSnapshot(row.getLong("due_works"),
                        Math.max(0, row.getDouble("oldest_due")),
                        Math.max(0, row.getDouble("published_age")), Math.max(0, row.getDouble("updated_age")),
                        Math.max(0, row.getDouble("reconcile_age")))).single();
    }

    @Override
    public List<Run> runs(long mangaId, int limit, int offset) {
        return jdbc.sql(RUN_FIELDS + """
                WHERE manga_id = :id
                ORDER BY started_at DESC NULLS FIRST, id DESC LIMIT :limit OFFSET :offset
                """).param("id", mangaId).param("limit", limit).param("offset", offset)
                .query(PostgresSyncStore::mapRun).list();
    }

    private static final String RUN_FIELDS = """
                SELECT id, trigger_type, sync_type, status, requested_at, started_at, finished_at,
                       pages_processed, publications_inserted, publications_updated, result_code
                FROM sync_run
                """;

    @Override
    public Optional<Run> run(long mangaId, long runId) {
        return jdbc.sql(RUN_FIELDS + "WHERE manga_id = :manga AND id = :run")
                .param("manga", mangaId).param("run", runId).query(PostgresSyncStore::mapRun).optional();
    }

    private static Run mapRun(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        var started = row.getObject("started_at", OffsetDateTime.class);
        var finished = row.getObject("finished_at", OffsetDateTime.class);
        return new Run(row.getLong("id"), row.getString("trigger_type"), row.getString("sync_type"),
                row.getString("status"), row.getObject("requested_at", OffsetDateTime.class).toInstant(),
                started == null ? null : started.toInstant(), finished == null ? null : finished.toInstant(),
                started == null || finished == null ? null : Duration.between(started, finished).toMillis(),
                row.getInt("pages_processed"), row.getInt("publications_inserted"),
                row.getInt("publications_updated"), row.getString("result_code"));
    }

    @Override
    public Optional<Long> enqueue(long mangaId, Instant requestedAt) {
        return jdbc.sql("""
                INSERT INTO sync_run (manga_id, trigger_type, sync_type, status, requested_at)
                VALUES (:manga, 'MANUAL', 'INCREMENTAL', 'PENDING', :requested)
                ON CONFLICT (manga_id) WHERE status IN ('PENDING', 'RUNNING') DO NOTHING
                RETURNING id
                """).param("manga", mangaId).param("requested", utc(requestedAt)).query(Long.class).optional();
    }

    @Override
    @Transactional
    public long startRun(long mangaId, Trigger trigger, Instant requestedAt, Instant startedAt) {
        var pending = jdbc.sql("""
                UPDATE sync_run SET status = 'RUNNING', started_at = :now
                WHERE manga_id = :manga AND status = 'PENDING' AND sync_type = 'INCREMENTAL'
                RETURNING id
                """).param("manga", mangaId).param("now", utc(startedAt)).query(Long.class).optional();
        if (pending.isPresent()) {
            return pending.get();
        }
        return jdbc.sql("""
                WITH interrupted AS (
                    UPDATE sync_run SET status = 'FAILED', result_code = 'INTERRUPTED',
                                        finished_at = GREATEST(started_at, :now)
                    WHERE manga_id = :manga AND status = 'RUNNING' AND sync_type = 'INCREMENTAL'
                    RETURNING trigger_type, requested_at
                )
                INSERT INTO sync_run (manga_id, trigger_type, sync_type, status, requested_at, started_at)
                VALUES (:manga, COALESCE((SELECT trigger_type FROM interrupted), :trigger),
                        'INCREMENTAL', 'RUNNING', COALESCE((SELECT requested_at FROM interrupted), :requested), :now)
                RETURNING id
                """).param("manga", mangaId).param("trigger", trigger.name()).param("requested", utc(requestedAt))
                .param("now", utc(startedAt)).query(Long.class).single();
    }

    @Override
    @Transactional
    public Instant startScan(Target target, Scan scan, Instant cutoff, Duration overlap) {
        var confirmed = jdbc.sql("""
                SELECT confirmed_through FROM sync_checkpoint
                WHERE manga_id = :manga AND query_type = :query AND confirmed_through IS NOT NULL
                """).param("manga", target.id()).param("query", scan.name()).query(OffsetDateTime.class)
                .optional().map(OffsetDateTime::toInstant).orElse(target.trackingStartedAt());
        Instant start = scan == Scan.RECONCILE ? null : confirmed.minus(overlap);
        jdbc.sql("""
                INSERT INTO sync_checkpoint (manga_id, query_type, window_start, window_end, next_offset)
                VALUES (:manga, :query, :start, :cutoff, 0)
                ON CONFLICT (manga_id, query_type) DO UPDATE
                SET window_start = EXCLUDED.window_start, window_end = EXCLUDED.window_end, next_offset = 0
                """).param("manga", target.id()).param("query", scan.name()).param("start", utc(start))
                .param("cutoff", utc(cutoff)).update();
        return start;
    }

    @Override
    @Transactional
    public PageWrite commitPage(Target target, long runId, Scan scan, List<ChapterFeed.Publication> publications,
                                int nextOffset, Instant seenAt, Instant completedThrough) {
        var written = chapters.savePublications(target.id(), target.provider(), publications, seenAt,
                target.trackingStartedAt());
        jdbc.sql("""
                UPDATE sync_checkpoint SET next_offset = :offset,
                    confirmed_through = GREATEST(confirmed_through, :confirmed),
                    completed_at = CASE WHEN CAST(:confirmed AS timestamptz) IS NOT NULL THEN :seen ELSE completed_at END
                WHERE manga_id = :manga AND query_type = :query
                """).param("manga", target.id()).param("query", scan.name()).param("offset", nextOffset)
                .param("confirmed", utc(completedThrough)).param("seen", utc(seenAt)).update();
        jdbc.sql("""
                UPDATE sync_run SET pages_processed = pages_processed + 1,
                    publications_inserted = publications_inserted + :inserted,
                    publications_updated = publications_updated + :updated WHERE id = :run
                """).param("run", runId).param("inserted", written.inserted()).param("updated", written.updated()).update();
        return written;
    }

    @Override
    @Transactional
    public void finish(long runId, Outcome outcome, String code, Instant finishedAt) {
        jdbc.sql("""
                UPDATE sync_run SET status = :status, result_code = :code, finished_at = GREATEST(started_at, :now)
                WHERE id = :run
                """).param("run", runId).param("status", outcome.name()).param("code", code)
                .param("now", utc(finishedAt)).update();
        jdbc.sql("""
                UPDATE manga SET next_sync_at = CASE
                    WHEN NOT tracking_enabled OR tracking_cadence = 'ON_DEMAND' THEN NULL
                    ELSE :now + make_interval(secs => CASE
                        WHEN NOT :completed THEN :active
                        WHEN tracking_cadence = 'MONTHLY' THEN :monthly
                        WHEN tracking_cadence = 'HIATUS' THEN :hiatus
                        ELSE :active END)
                    END
                WHERE id = (SELECT manga_id FROM sync_run WHERE id = :run)
                """).param("run", runId).param("now", utc(finishedAt))
                .param("completed", outcome == Outcome.COMPLETED).param("active", policy.active().toSeconds())
                .param("monthly", policy.monthly().toSeconds()).param("hiatus", policy.hiatus().toSeconds())
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
