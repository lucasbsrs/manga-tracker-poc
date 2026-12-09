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

    PostgresSyncStore(JdbcClient jdbc, ChapterHistory chapters) {
        this.jdbc = jdbc;
        this.chapters = chapters;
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
    public List<Target> targets() {
        return jdbc.sql(TARGETS + " ORDER BY m.id").query(TARGET_MAPPER).list();
    }

    @Override
    public Optional<Target> target(long mangaId) {
        return jdbc.sql(TARGETS + " WHERE m.id = :id").param("id", mangaId).query(TARGET_MAPPER).optional();
    }

    @Override
    public List<Run> runs(long mangaId, int limit, int offset) {
        return jdbc.sql("""
                SELECT id, trigger_type, sync_type, status, requested_at, started_at, finished_at,
                       pages_processed, publications_inserted, publications_updated, result_code
                FROM sync_run WHERE manga_id = :id
                ORDER BY started_at DESC NULLS FIRST, id DESC LIMIT :limit OFFSET :offset
                """).param("id", mangaId).param("limit", limit).param("offset", offset)
                .query((row, index) -> {
                    var started = row.getObject("started_at", OffsetDateTime.class);
                    var finished = row.getObject("finished_at", OffsetDateTime.class);
                    return new Run(row.getLong("id"), row.getString("trigger_type"), row.getString("sync_type"),
                            row.getString("status"), row.getObject("requested_at", OffsetDateTime.class).toInstant(),
                            started == null ? null : started.toInstant(), finished == null ? null : finished.toInstant(),
                            started == null || finished == null ? null : Duration.between(started, finished).toMillis(),
                            row.getInt("pages_processed"), row.getInt("publications_inserted"),
                            row.getInt("publications_updated"), row.getString("result_code"));
                }).list();
    }

    @Override
    @Transactional
    public long startRun(long mangaId, Trigger trigger, Instant requestedAt, Instant startedAt) {
        // The POC runs one scheduler instance. Under the per-manga lock, any older open run was interrupted.
        jdbc.sql("""
                UPDATE sync_run SET status = 'FAILED', result_code = 'INTERRUPTED',
                                    finished_at = GREATEST(started_at, :now)
                WHERE manga_id = :manga AND status = 'RUNNING' AND sync_type = 'INCREMENTAL'
                """).param("manga", mangaId).param("now", utc(startedAt)).update();
        return jdbc.sql("""
                INSERT INTO sync_run (manga_id, trigger_type, sync_type, status, requested_at, started_at)
                VALUES (:manga, :trigger, 'INCREMENTAL', 'RUNNING', :requested, :now) RETURNING id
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
    public void finish(long runId, Outcome outcome, String code, Instant finishedAt) {
        jdbc.sql("""
                UPDATE sync_run SET status = :status, result_code = :code, finished_at = GREATEST(started_at, :now)
                WHERE id = :run
                """).param("run", runId).param("status", outcome.name()).param("code", code)
                .param("now", utc(finishedAt)).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
