package br.com.mangatracker.catalog.persistence;

import br.com.mangatracker.catalog.MangaCatalog;
import br.com.mangatracker.catalog.MangaMetadataSource.Metadata;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresMangaCatalog implements MangaCatalog {
    private static final TypeReference<Map<String, String>> TITLES_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    PostgresMangaCatalog(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Manga> find(long id) {
        return jdbc.sql("SELECT * FROM manga WHERE id = :id")
                .param("id", id)
                .query(this::mapManga)
                .optional();
    }

    @Override
    public Optional<Manga> find(ExternalReference reference) {
        return jdbc.sql("SELECT * FROM manga WHERE provider = :provider AND external_id = :externalId")
                .param("provider", reference.provider())
                .param("externalId", reference.externalId())
                .query(this::mapManga)
                .optional();
    }

    @Override
    public ImportResult insert(ExternalReference reference, Metadata metadata, Instant trackingStartedAt) {
        var inserted = jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, original_language, status, tracking_started_at,
                                   tracking_cadence)
                VALUES (:provider, :externalId, CAST(:titles AS jsonb), :language, :status, :trackingStartedAt,
                        CASE lower(CAST(:status AS text))
                            WHEN 'completed' THEN 'ON_DEMAND' WHEN 'cancelled' THEN 'ON_DEMAND'
                            WHEN 'hiatus' THEN 'HIATUS' ELSE 'ACTIVE' END)
                ON CONFLICT (provider, external_id) DO NOTHING
                RETURNING *
                """)
                .param("provider", reference.provider())
                .param("externalId", reference.externalId())
                .param("titles", encodeTitles(metadata.title()))
                .param("language", metadata.originalLanguage())
                .param("status", metadata.status())
                .param("trackingStartedAt", trackingStartedAt.atOffset(ZoneOffset.UTC))
                .query(this::mapManga)
                .optional();
        // A separate statement sees the committed row that won a concurrent insert.
        return inserted.map(manga -> new ImportResult(manga, true))
                .orElseGet(() -> new ImportResult(find(reference).orElseThrow(), false));
    }

    private Manga mapManga(ResultSet row, int rowNumber) throws SQLException {
        var reference = new ExternalReference(row.getString("provider"), row.getString("external_id"));
        try {
            return new Manga(row.getLong("id"), reference, json.readValue(row.getString("titles"), TITLES_TYPE),
                    row.getString("original_language"), row.getString("status"),
                    row.getObject("tracking_started_at", OffsetDateTime.class).toInstant());
        } catch (JsonProcessingException ex) {
            throw new SQLException("Invalid stored manga titles", ex);
        }
    }

    private String encodeTitles(Map<String, String> titles) {
        try {
            return json.writeValueAsString(titles);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid manga titles", ex);
        }
    }
}
