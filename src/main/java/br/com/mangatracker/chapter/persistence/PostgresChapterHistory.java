package br.com.mangatracker.chapter.persistence;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory;
import br.com.mangatracker.chapter.ReleaseNotificationSink;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresChapterHistory implements ChapterHistory {
    private final JdbcClient jdbc;
    private final ReleaseNotificationSink notifications;

    PostgresChapterHistory(JdbcClient jdbc, ReleaseNotificationSink notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    @Override
    public Status status(long mangaId) {
        return jdbc.sql("""
                SELECT history_status FROM sync_checkpoint
                WHERE manga_id = :manga AND query_type = 'HISTORY' AND history_status IS NOT NULL
                """).param("manga", mangaId).query(String.class).optional()
                .map(Status::valueOf).orElse(Status.NOT_STARTED);
    }

    @Override
    public Coverage coverage(long mangaId) {
        var groups = jdbc.sql("""
                SELECT p.translated_language, count(DISTINCT c.id) AS chapters, count(*) AS publications
                FROM chapter c JOIN chapter_publication p ON p.chapter_id = c.id
                WHERE c.manga_id = :manga
                GROUP BY GROUPING SETS ((), (p.translated_language))
                ORDER BY p.translated_language NULLS FIRST
                """).param("manga", mangaId).query((row, index) -> new LanguageCoverage(
                        row.getString(1), row.getLong(2), row.getLong(3))).list();
        var total = groups.getFirst();
        return new Coverage(total.knownChapters(), total.publications(), null, groups.subList(1, groups.size()));
    }

    @Override
    public void start(long mangaId, Instant cutoff) {
        jdbc.sql("""
                INSERT INTO sync_checkpoint (manga_id, query_type, window_end, history_status)
                VALUES (:manga, 'HISTORY', :cutoff, 'RUNNING')
                ON CONFLICT (manga_id, query_type) DO UPDATE
                SET window_end = EXCLUDED.window_end, next_offset = 0,
                    completed_at = NULL, history_status = 'RUNNING'
                """).param("manga", mangaId).param("cutoff", utc(cutoff)).update();
    }

    @Override
    @Transactional
    public void savePage(long mangaId, String provider, List<ChapterFeed.Publication> publications,
                         int nextOffset, Status status, Instant seenAt) {
        savePublications(mangaId, provider, publications, seenAt, null);
        jdbc.sql("""
                UPDATE sync_checkpoint
                SET next_offset = :offset, history_status = :status, completed_at = :completed
                WHERE manga_id = :manga AND query_type = 'HISTORY'
                """).param("manga", mangaId).param("offset", nextOffset).param("status", status.name())
                .param("completed", status == Status.COMPLETED ? utc(seenAt) : null, Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
    }

    @Override
    @Transactional
    public PageWrite savePublications(long mangaId, String provider, List<ChapterFeed.Publication> publications,
                                      Instant seenAt, Instant trackingStartedAt) {
        int inserted = 0;
        int updated = 0;
        int invalidDelays = 0;
        var delays = new ArrayList<Double>();
        for (var publication : publications) {
            long chapterId = chapterId(mangaId, publication);
            Double delay = detectionDelay(publication.publishAt(), seenAt, trackingStartedAt);
            if (insertPublication(chapterId, provider, publication, seenAt, delay)) {
                inserted++;
                if (delay != null) {
                    delays.add(delay);
                    notifications.recordRelease(mangaId, chapterId, publication.language(), publication.publishAt(), seenAt);
                } else if (trackingStartedAt != null && (publication.publishAt() == null
                        || publication.publishAt().isAfter(seenAt))) {
                    invalidDelays++;
                }
            } else {
                updated += updatePublication(mangaId, chapterId, provider, publication);
            }
        }
        return new PageWrite(inserted, updated, invalidDelays, List.copyOf(delays));
    }

    private static Double detectionDelay(Instant publishedAt, Instant seenAt, Instant trackingStartedAt) {
        if (trackingStartedAt == null || publishedAt == null || publishedAt.isBefore(trackingStartedAt)
                || publishedAt.isAfter(seenAt)) {
            return null;
        }
        return Duration.between(publishedAt, seenAt).toMillis() / 1000.0;
    }

    @Override
    public void fail(long mangaId) {
        jdbc.sql("""
                UPDATE sync_checkpoint SET history_status = 'FAILED'
                WHERE manga_id = :manga AND query_type = 'HISTORY'
                """).param("manga", mangaId).update();
    }

    private long chapterId(long mangaId, ChapterFeed.Publication publication) {
        String volume = normalize(publication.volume());
        String number = normalize(publication.number());
        if (number == null) {
            return jdbc.sql("""
                    INSERT INTO chapter (manga_id, volume, unnumbered_publication_external_id)
                    VALUES (:manga, :volume, :publication)
                    ON CONFLICT (manga_id, unnumbered_publication_external_id) DO UPDATE
                    SET volume = EXCLUDED.volume
                    RETURNING id
                    """).param("manga", mangaId).param("volume", volume)
                    .param("publication", publication.externalId()).query(Long.class).single();
        }
        var inserted = jdbc.sql("""
                INSERT INTO chapter (manga_id, volume, chapter_number) VALUES (:manga, :volume, :number)
                ON CONFLICT (manga_id, volume, chapter_number) WHERE chapter_number IS NOT NULL DO NOTHING
                RETURNING id
                """).param("manga", mangaId).param("volume", volume).param("number", number)
                .query(Long.class).optional();
        return inserted.orElseGet(() -> jdbc.sql("""
                SELECT id FROM chapter
                WHERE manga_id = :manga AND volume IS NOT DISTINCT FROM :volume AND chapter_number = :number
                """).param("manga", mangaId).param("volume", volume, Types.VARCHAR).param("number", number)
                .query(Long.class).single());
    }

    static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (text.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")) {
            return new BigDecimal(text).stripTrailingZeros().toPlainString();
        }
        return text;
    }

    private boolean insertPublication(long chapterId, String provider, ChapterFeed.Publication publication,
                                      Instant seenAt, Double delay) {
        return jdbc.sql("""
                INSERT INTO chapter_publication
                    (provider, external_id, chapter_id, title, translated_language, publish_at, updated_at,
                     first_seen_at, detection_delay_seconds)
                VALUES (:provider, :externalId, :chapter, :title, :language, :published, :updated, :seen, :delay)
                ON CONFLICT (provider, external_id) DO NOTHING
                """).param("provider", provider).param("externalId", publication.externalId())
                .param("chapter", chapterId).param("title", publication.title())
                .param("language", publication.language()).param("published", utc(publication.publishAt()))
                .param("updated", utc(publication.updatedAt())).param("seen", utc(seenAt)).param("delay", delay)
                .update() == 1;
    }

    private int updatePublication(long mangaId, long chapterId, String provider, ChapterFeed.Publication publication) {
        return jdbc.sql("""
                UPDATE chapter_publication p
                SET chapter_id = :chapter, title = :title, translated_language = :language,
                    publish_at = :published, updated_at = :updated
                WHERE p.provider = :provider AND p.external_id = :externalId
                  AND (p.updated_at IS NULL OR :updated >= p.updated_at)
                  AND (p.chapter_id, p.title, p.translated_language, p.publish_at, p.updated_at)
                      IS DISTINCT FROM (CAST(:chapter AS bigint), CAST(:title AS text), CAST(:language AS text),
                                        CAST(:published AS timestamptz), CAST(:updated AS timestamptz))
                  AND EXISTS (SELECT 1 FROM chapter WHERE id = p.chapter_id AND manga_id = :manga)
                """).param("provider", provider).param("externalId", publication.externalId())
                .param("manga", mangaId).param("chapter", chapterId).param("title", publication.title())
                .param("language", publication.language()).param("published", utc(publication.publishAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("updated", utc(publication.updatedAt()), Types.TIMESTAMP_WITH_TIMEZONE).update();
    }

    @Override
    public List<Chapter> find(long mangaId, Long chapterId, String language, int limit, int offset) {
        return jdbc.sql("""
                WITH chapter_page AS (
                    SELECT c.id, c.volume, c.chapter_number
                    FROM chapter c
                    WHERE c.manga_id = :manga AND (:chapter IS NULL OR c.id = :chapter)
                      AND EXISTS (
                          SELECT 1 FROM chapter_publication p
                          WHERE p.chapter_id = c.id AND (:language IS NULL OR p.translated_language = :language)
                      )
                    ORDER BY c.id LIMIT :limit OFFSET :offset
                )
                SELECT c.id AS chapter_id, c.volume, c.chapter_number, p.id, p.provider, p.external_id,
                       p.title, p.translated_language, p.publish_at, p.updated_at, p.first_seen_at,
                       p.detection_delay_seconds
                FROM chapter_page c JOIN chapter_publication p ON p.chapter_id = c.id
                WHERE :language IS NULL OR p.translated_language = :language
                ORDER BY c.id, p.id
                """).param("manga", mangaId).param("chapter", chapterId, Types.BIGINT)
                .param("language", language, Types.VARCHAR).param("limit", limit).param("offset", offset)
                .query(this::mapChapters);
    }

    private List<Chapter> mapChapters(ResultSet rows) throws SQLException {
        var chapters = new LinkedHashMap<Long, Chapter>();
        while (rows.next()) {
            long id = rows.getLong("chapter_id");
            var chapter = chapters.get(id);
            if (chapter == null) {
                chapter = new Chapter(id, rows.getString("volume"), rows.getString("chapter_number"),
                        new ArrayList<>());
                chapters.put(id, chapter);
            }
            chapter.publications().add(new Publication(rows.getLong("id"), rows.getString("provider"),
                    rows.getString("external_id"), rows.getString("title"), rows.getString("translated_language"),
                    instant(rows, "publish_at"), instant(rows, "updated_at"), instant(rows, "first_seen_at"),
                    rows.getBigDecimal("detection_delay_seconds")));
        }
        return List.copyOf(chapters.values());
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var timestamp = row.getObject(column, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
