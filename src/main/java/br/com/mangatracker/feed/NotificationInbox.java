package br.com.mangatracker.feed;

import br.com.mangatracker.chapter.ReleaseNotificationSink;
import br.com.mangatracker.identity.PersonalDataSection;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class NotificationInbox implements ReleaseNotificationSink, PersonalDataSection {
    private static final String SELECT = """
            SELECT n.id, c.manga_id, n.chapter_id, n.language, n.kind, n.created_at, n.read_at
            FROM notification n JOIN chapter c ON c.id = n.chapter_id
            WHERE n.user_id = :account AND (NOT :unread OR n.read_at IS NULL)
            ORDER BY n.created_at DESC, n.id DESC
            """;

    private final JdbcClient jdbc;

    NotificationInbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void recordRelease(long mangaId, long chapterId, String language, Instant publishedAt, Instant observedAt) {
        jdbc.sql("""
                INSERT INTO notification (user_id, chapter_id, language, kind, created_at)
                SELECT l.user_id, :chapter, :language, 'CHAPTER_RELEASED', :observed
                FROM user_library l
                WHERE l.manga_id = :manga AND l.created_at <= :published
                  AND (EXISTS (SELECT 1 FROM user_preferences p WHERE p.user_id = l.user_id AND p.language = :language)
                       OR (:language = 'pt-br' AND NOT EXISTS (SELECT 1 FROM user_preferences p WHERE p.user_id = l.user_id)))
                ON CONFLICT (user_id, chapter_id, language, kind) DO NOTHING
                """).param("chapter", chapterId).param("language", language).param("manga", mangaId)
                .param("published", publishedAt.atOffset(ZoneOffset.UTC)).param("observed", observedAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    Page find(long accountId, boolean unread, int page, int size) {
        var rows = entries(jdbc.sql(SELECT + " LIMIT :limit OFFSET :offset")
                .param("limit", size + 1).param("offset", (long) page * size), accountId, unread);
        return new Page(rows.stream().limit(size).toList(), page, size, rows.size() > size);
    }

    boolean markRead(long accountId, long id) {
        return jdbc.sql("""
                UPDATE notification SET read_at = COALESCE(read_at, CURRENT_TIMESTAMP)
                WHERE user_id = :account AND id = :id
                """).param("account", accountId).param("id", id).update() == 1;
    }

    @Override
    public String name() {
        return "notifications";
    }

    @Override
    public List<Entry> exportFor(long accountId) {
        return entries(jdbc.sql(SELECT), accountId, false);
    }

    private List<Entry> entries(JdbcClient.StatementSpec statement, long accountId, boolean unread) {
        return statement.param("account", accountId).param("unread", unread).query((row, index) -> {
            var readAt = row.getObject("read_at", OffsetDateTime.class);
            return new Entry(row.getLong("id"), row.getLong("manga_id"), row.getLong("chapter_id"),
                    row.getString("language"), row.getString("kind"),
                    row.getObject("created_at", OffsetDateTime.class).toInstant(), readAt == null ? null : readAt.toInstant());
        }).list();
    }

    record Entry(long id, long mangaId, long chapterId, String language, String kind, Instant createdAt, Instant readAt) {}
    record Page(List<Entry> data, int page, int size, boolean hasMore) {}
}
