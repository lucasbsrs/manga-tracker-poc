package br.com.mangatracker.feed;

import br.com.mangatracker.identity.Accounts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class PersonalFeed {
    private final JdbcClient jdbc;
    private final Accounts accounts;
    private final ObjectMapper json;

    PersonalFeed(JdbcClient jdbc, Accounts accounts, ObjectMapper json) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.json = json;
    }

    Page find(long accountId, String language, int page, int size) {
        var languages = language == null ? accounts.preferredLanguages(accountId) : List.of(language);
        var results = jdbc.sql("""
                WITH releases AS (
                    SELECT DISTINCT ON (c.id, p.translated_language)
                        m.id AS manga_id, m.titles, c.id AS chapter_id, c.volume, c.chapter_number,
                        p.id AS publication_id, p.translated_language, p.publish_at, r.read_at IS NOT NULL AS read
                    FROM user_library l JOIN manga m ON m.id = l.manga_id
                    JOIN chapter c ON c.manga_id = m.id
                    JOIN chapter_publication p ON p.chapter_id = c.id
                    LEFT JOIN user_chapter_read r ON r.user_id = l.user_id AND r.chapter_id = c.id
                    WHERE l.user_id = :account AND p.translated_language IN (:languages)
                      AND p.detection_delay_seconds IS NOT NULL AND p.publish_at IS NOT NULL
                      AND p.publish_at >= l.created_at AND p.first_seen_at >= l.created_at
                    ORDER BY c.id, p.translated_language, p.publish_at, p.id
                )
                SELECT * FROM releases ORDER BY publish_at DESC, chapter_id DESC, translated_language
                LIMIT :limit OFFSET :offset
                """).param("account", accountId).param("languages", languages).param("limit", size + 1)
                .param("offset", (long) page * size).query((row, index) -> new Release(
                        row.getLong("manga_id"), title(row.getString("titles")), row.getLong("chapter_id"),
                        row.getString("volume"), row.getString("chapter_number"), row.getLong("publication_id"),
                        row.getString("translated_language"), row.getObject("publish_at", OffsetDateTime.class).toInstant(),
                        row.getBoolean("read"))).list();
        return new Page(results.stream().limit(size).toList(), page, size, results.size() > size);
    }

    private JsonNode title(String value) throws SQLException {
        try {
            return json.readTree(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new SQLException("Invalid stored manga titles", ex);
        }
    }

    record Release(long mangaId, JsonNode title, long chapterId, String volume, String number, long publicationId,
                   String language, Instant publishedAt, boolean read) {}
    record Page(List<Release> data, int page, int size, boolean hasMore) {}
}
