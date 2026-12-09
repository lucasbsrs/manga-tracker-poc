package br.com.mangatracker.library;

import br.com.mangatracker.identity.PersonalDataSection;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Library implements PersonalDataSection {
    public enum Status { READING, PLANNED, COMPLETED, PAUSED, DROPPED }

    private static final RowMapper<Entry> MAP_ENTRY = (row, index) -> new Entry(row.getLong("manga_id"),
            Status.valueOf(row.getString("status")), row.getObject("created_at", OffsetDateTime.class).toInstant(),
            row.getObject("updated_at", OffsetDateTime.class).toInstant());
    private final JdbcClient jdbc;
    private final HistoryJobs jobs;

    public Library(JdbcClient jdbc, HistoryJobs jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    @Transactional
    public Followed follow(long userId, long mangaId) {
        jdbc.sql("SELECT id FROM manga WHERE id = :id").param("id", mangaId)
                .query(Long.class).optional().orElseThrow(Missing::new);
        jdbc.sql("""
                INSERT INTO user_library (user_id, manga_id) VALUES (:user, :manga)
                ON CONFLICT (user_id, manga_id) DO NOTHING
                """).param("user", userId).param("manga", mangaId).update();
        jobs.enqueue(mangaId);
        return new Followed(mangaId, find(userId, mangaId).status(), jobs.status(mangaId));
    }

    public HistoryJobs.Job job(long userId, long mangaId) {
        requireFollowed(userId, mangaId);
        return jobs.status(mangaId);
    }

    @Transactional
    public HistoryJobs.Job retry(long userId, long mangaId) {
        lockFollowed(userId, mangaId);
        if (!jobs.retry(mangaId)) {
            throw new RetryUnavailable();
        }
        return jobs.status(mangaId);
    }

    public void requireFollowed(long userId, long mangaId) {
        find(userId, mangaId);
    }

    public void lockFollowed(long userId, long mangaId) {
        jdbc.sql("SELECT manga_id FROM user_library WHERE user_id = :user AND manga_id = :manga FOR UPDATE")
                .param("user", userId).param("manga", mangaId).query(Long.class)
                .optional().orElseThrow(Missing::new);
    }

    public Entry find(long userId, long mangaId) {
        return jdbc.sql("SELECT * FROM user_library WHERE user_id = :user AND manga_id = :manga")
                .param("user", userId).param("manga", mangaId).query(MAP_ENTRY).optional().orElseThrow(Missing::new);
    }

    public Page list(long userId, Status status, int page, int size) {
        var rows = jdbc.sql("""
                SELECT * FROM user_library WHERE user_id = :user AND (:status IS NULL OR status = :status)
                ORDER BY updated_at DESC, manga_id DESC LIMIT :limit OFFSET :offset
                """).param("user", userId).param("status", status == null ? null : status.name(), java.sql.Types.VARCHAR)
                .param("limit", size + 1).param("offset", (long) page * size).query(MAP_ENTRY).list();
        return new Page(rows.stream().limit(size).toList(), page, size, rows.size() > size);
    }

    public Entry update(long userId, long mangaId, Status status) {
        return jdbc.sql("""
                UPDATE user_library SET status = :status,
                    updated_at = CASE WHEN status = :status THEN updated_at ELSE CURRENT_TIMESTAMP END
                WHERE user_id = :user AND manga_id = :manga RETURNING *
                """).param("user", userId).param("manga", mangaId).param("status", status.name())
                .query(MAP_ENTRY).optional().orElseThrow(Missing::new);
    }

    public void unfollow(long userId, long mangaId) {
        if (jdbc.sql("DELETE FROM user_library WHERE user_id = :user AND manga_id = :manga")
                .param("user", userId).param("manga", mangaId).update() == 0) {
            throw new Missing();
        }
    }

    @Override
    public String name() {
        return "library";
    }

    @Override
    public List<Entry> exportFor(long userId) {
        return jdbc.sql("SELECT * FROM user_library WHERE user_id = :user ORDER BY manga_id")
                .param("user", userId).query(MAP_ENTRY).list();
    }

    public record Followed(long mangaId, Status status, HistoryJobs.Job historyJob) {}
    public record Entry(long mangaId, Status status, Instant createdAt, Instant updatedAt) {}
    public record Page(List<Entry> data, int page, int size, boolean hasMore) {}
    public static class Missing extends RuntimeException {}
    public static class RetryUnavailable extends RuntimeException {}
}
