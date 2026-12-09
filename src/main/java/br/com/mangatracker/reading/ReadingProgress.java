package br.com.mangatracker.reading;

import br.com.mangatracker.identity.PersonalDataSection;
import br.com.mangatracker.library.Library;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
class ReadingProgress implements PersonalDataSection {
    private static final String VISIBLE = """
            FROM chapter c LEFT JOIN user_chapter_read r ON r.chapter_id = c.id AND r.user_id = :user
            WHERE c.manga_id = :manga AND EXISTS (
                SELECT 1 FROM chapter_publication p WHERE p.chapter_id = c.id AND p.translated_language = :language
            )
            """;
    private final JdbcClient jdbc;
    private final Library library;

    ReadingProgress(JdbcClient jdbc, Library library) {
        this.jdbc = jdbc;
        this.library = library;
    }

    @Transactional
    public void mark(long userId, long mangaId, List<Long> requested, boolean read) {
        if (mangaId < 1 || requested == null || requested.isEmpty() || requested.size() > 100
                || requested.stream().anyMatch(id -> id == null || id < 1)) {
            throw new InvalidBatch();
        }
        var ids = new HashSet<>(requested);
        library.lockFollowed(userId, mangaId);
        long matching = jdbc.sql("SELECT count(*) FROM chapter WHERE manga_id = :manga AND id IN (:ids)")
                .param("manga", mangaId).param("ids", ids).query(Long.class).single();
        if (matching != ids.size()) {
            throw new Library.Missing();
        }
        if (read) {
            jdbc.sql("""
                    INSERT INTO user_chapter_read (user_id, chapter_id)
                    SELECT :user, id FROM chapter WHERE manga_id = :manga AND id IN (:ids)
                    ON CONFLICT (user_id, chapter_id) DO NOTHING
                    """).param("user", userId).param("manga", mangaId).param("ids", ids).update();
        } else {
            jdbc.sql("DELETE FROM user_chapter_read WHERE user_id = :user AND chapter_id IN (:ids)")
                    .param("user", userId).param("ids", ids).update();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Pending pending(long userId, long mangaId, String language, int page, int size) {
        library.requireFollowed(userId, mangaId);
        var counts = jdbc.sql("SELECT count(*) AS known, count(r.read_at) AS read_count " + VISIBLE)
                .param("user", userId).param("manga", mangaId).param("language", language)
                .query((row, index) -> new Counts(row.getLong("known"), row.getLong("read_count"))).single();
        var entries = jdbc.sql("SELECT c.id, c.volume, c.chapter_number " + VISIBLE + """
                  AND r.read_at IS NULL ORDER BY c.id LIMIT :limit OFFSET :offset
                """).param("user", userId).param("manga", mangaId).param("language", language)
                .param("limit", size).param("offset", (long) page * size)
                .query((row, index) -> new PendingChapter(row.getLong(1), row.getString(2), row.getString(3))).list();
        return new Pending(language, counts.known(), counts.read(), counts.known() - counts.read(), null, page, size, entries);
    }

    @Override
    public String name() {
        return "reading";
    }

    @Override
    public List<ReadChapter> exportFor(long userId) {
        return jdbc.sql("""
                SELECT c.manga_id, r.chapter_id, r.read_at
                FROM user_chapter_read r JOIN chapter c ON c.id = r.chapter_id
                WHERE r.user_id = :user ORDER BY r.chapter_id
                """).param("user", userId).query((row, index) -> new ReadChapter(row.getLong("manga_id"),
                        row.getLong("chapter_id"), row.getObject("read_at", OffsetDateTime.class).toInstant())).list();
    }

    record ReadChapter(long mangaId, long chapterId, Instant readAt) {}
    private record Counts(long known, long read) {}
    record PendingChapter(long chapterId, String volume, String number) {}
    record Pending(String language, long knownChapters, long readChapters, long pendingChapters, Long officialTotal,
                   int page, int size, List<PendingChapter> data) {}
    static class InvalidBatch extends RuntimeException {}
}
