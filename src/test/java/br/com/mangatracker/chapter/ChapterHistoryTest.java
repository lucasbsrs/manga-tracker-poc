package br.com.mangatracker.chapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "debug=false")
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ChapterHistoryTest {
    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
    }

    private final TestRestTemplate http;
    private final JdbcClient jdbc;
    private final ChapterHistory history;

    ChapterHistoryTest(TestRestTemplate http, JdbcClient jdbc, ChapterHistory history) {
        this.http = http;
        this.jdbc = jdbc;
        this.history = history;
    }

    @Test
    void rollsBackTheWholePageWhenAPublicationViolatesAConstraint() {
        long manga = registerManga(UUID.randomUUID().toString());
        Instant now = Instant.now();
        history.start(manga, now);
        var valid = new ChapterFeed.Publication(UUID.randomUUID().toString(), null, "1", null, "en", now, now);
        var invalid = new ChapterFeed.Publication(UUID.randomUUID().toString(), null, "2", null, null, now, now);

        assertThatThrownBy(() -> history.savePage(manga, "mangadex", List.of(valid, invalid), 2,
                ChapterHistory.Status.COMPLETED, now)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(checkpointOffset(manga)).isZero();
        assertThat(history.status(manga)).isEqualTo(ChapterHistory.Status.RUNNING);
        assertThat(jdbc.sql("SELECT count(*) FROM chapter WHERE manga_id = :manga")
                .param("manga", manga).query(Long.class).single()).isZero();
    }

    @Test
    void importsMultiplePagesAndReplaysWithoutDuplicatingChaptersOrPublications() {
        String externalId = UUID.randomUUID().toString();
        long manga = registerManga(externalId);
        String base = "/api/mangas/" + manga + "/chapters";
        String english = publication("\"01\"", "\"010.50\"", "en");
        stubPage(externalId, 0, 6, english, publication("\"1.0\"", "\"10.5\"", "pt-br"));
        stubPage(externalId, 2, 6, english, publication("\"1\"", "\"10.500\"", "en"),
                publication("null", "null", "en"), publication("null", "\"  \"", "en"));

        assertThat(http.getForObject("/api/mangas/" + manga, JsonNode.class)
                .get("chapterHistoryStatus").asText()).isEqualTo("NOT_STARTED");
        var firstImport = http.postForEntity(base + "/import", null, JsonNode.class);
        assertThat(firstImport.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(firstImport.getBody().get("status").asText()).isEqualTo("PARTIAL");
        assertThat(firstImport.getBody().get("processedEntries").asInt()).isEqualTo(6);
        var details = http.getForObject("/api/mangas/" + manga, JsonNode.class);
        assertThat(details.at("/coverage/knownChapters").asLong()).isEqualTo(3);
        assertThat(details.at("/coverage/publications").asLong()).isEqualTo(5);
        assertThat(details.at("/coverage/officialTotal").isNull()).isTrue();
        assertThat(details.at("/coverage/languages/1/language").asText()).isEqualTo("pt-br");
        assertThat(details.at("/coverage/languages/1/knownChapters").asLong()).isEqualTo(1);
        assertThat(details.at("/cover/kind").asText()).isEqualTo("placeholder");
        assertThat(details.at("/cover/url").isNull()).isTrue();
        JsonNode firstPage = http.getForObject(base, JsonNode.class);
        var chapters = firstPage.get("data");
        assertThat(chapters).hasSize(3);
        var chapter = chapters.get(0);
        assertThat(chapter.get("number").asText()).isEqualTo("10.5");
        assertThat(chapter.get("volume").asText()).isEqualTo("1");
        assertThat(chapter.get("publications")).hasSize(3);
        assertThat(chapters.get(1).get("number").isNull()).isTrue();
        assertThat(chapters.get(2).get("number").isNull()).isTrue();
        assertThat(checkpointOffset(manga)).isEqualTo(6);
        assertThat(http.getForObject(base + "?limit=1&offset=1", JsonNode.class).get("data").get(0))
                .isEqualTo(chapters.get(1));
        var filtered = http.getForObject(base + "?language=PT-BR", JsonNode.class).get("data");
        assertThat(filtered).hasSize(1);
        assertThat(filtered.get(0).get("publications")).hasSize(1);
        assertThat(filtered.get(0).at("/publications/0/language").asText()).isEqualTo("pt-br");
        assertThat(http.getForObject(base + "/" + chapter.get("id").asLong(), JsonNode.class)).isEqualTo(chapter);

        assertThat(http.postForEntity(base + "/import", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(http.getForObject(base, JsonNode.class)).isEqualTo(firstPage);
        assertThat(jdbc.sql("SELECT count(*) FROM chapter WHERE manga_id = :manga")
                .param("manga", manga).query(Long.class).single()).isEqualTo(3L);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM chapter_publication p JOIN chapter c ON c.id = p.chapter_id
                WHERE c.manga_id = :manga
                """).param("manga", manga).query(Long.class).single()).isEqualTo(5L);
    }

    @Test
    void keepsAnOrphanedChapterIdWhenMetadataMovesItsPublication() {
        String externalId = UUID.randomUUID().toString();
        long manga = registerManga(externalId);
        String base = "/api/mangas/" + manga + "/chapters";
        String initial = publication("null", "\"1\"", "en");
        stubPage(externalId, 0, 1, initial);
        assertThat(http.postForEntity(base + "/import", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        var before = http.getForObject(base, JsonNode.class).at("/data/0");
        long oldId = before.path("id").asLong();

        stubPage(externalId, 0, 1, initial.replace("\"chapter\":\"1\"", "\"chapter\":\"2\"")
                .replace("\"updatedAt\":\"2025-01-01", "\"updatedAt\":\"2025-01-02"));
        assertThat(http.postForEntity(base + "/import", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        var after = http.getForObject(base, JsonNode.class).at("/data/0");
        assertThat(after.path("number").asText()).isEqualTo("2");
        assertThat(after.path("id").asLong()).isNotEqualTo(oldId);
        assertThat(after.at("/publications/0/id")).isEqualTo(before.at("/publications/0/id"));
        assertThat(after.at("/publications/0/firstSeenAt")).isEqualTo(before.at("/publications/0/firstSeenAt"));
        assertThat(http.getForEntity(base + "/" + oldId, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.sql("SELECT id FROM chapter WHERE id = :id")
                .param("id", oldId).query(Long.class).single()).isEqualTo(oldId);
    }

    @Test
    void preservesCommittedPageOnFailureAndReplaysFromTheBeginning() {
        String externalId = UUID.randomUUID().toString();
        long manga = registerManga(externalId);
        String base = "/api/mangas/" + manga + "/chapters";
        stubPage(externalId, 0, 2, publication("null", "\"Extra\"", "en"));
        upstream.stubFor(get(urlPathEqualTo("/manga/" + externalId + "/feed"))
                .withQueryParam("offset", equalTo("1")).willReturn(aResponse().withStatus(500)));

        assertThat(http.postForEntity(base + "/import", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(checkpointOffset(manga)).isEqualTo(1);
        assertThat(http.getForObject("/api/mangas/" + manga, JsonNode.class)
                .get("chapterHistoryStatus").asText()).isEqualTo("FAILED");
        var chapter = http.getForObject(base, JsonNode.class).get("data").get(0);
        assertThat(chapter.get("number").asText()).isEqualTo("Extra");

        stubPage(externalId, 1, 2, publication("null", "\"2\"", "en"));
        assertThat(http.postForEntity(base + "/import", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        var chapters = http.getForObject(base, JsonNode.class).get("data");
        assertThat(chapters).hasSize(2);
        assertThat(chapters.get(0)).isEqualTo(chapter);
    }

    private long registerManga(String externalId) {
        return jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, tracking_started_at)
                VALUES ('mangadex', :externalId, '{"en":"Test"}', now()) RETURNING id
                """).param("externalId", externalId).query(Long.class).single();
    }

    private int checkpointOffset(long manga) {
        return jdbc.sql("SELECT next_offset FROM sync_checkpoint WHERE manga_id = :manga AND query_type = 'HISTORY'")
                .param("manga", manga).query(Integer.class).single();
    }

    private void stubPage(String manga, int offset, int total, String... entries) {
        upstream.stubFor(get(urlPathEqualTo("/manga/" + manga + "/feed"))
                .withQueryParam("limit", equalTo("100")).withQueryParam("offset", equalTo(Integer.toString(offset)))
                .withQueryParam("order[publishAt]", equalTo("asc"))
                .withQueryParam("includeFuturePublishAt", equalTo("0"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"result":"ok","response":"collection","limit":100,"offset":%d,"total":%d,"data":[%s]}
                        """.formatted(offset, total, String.join(",", entries)))));
    }

    private String publication(String volume, String chapter, String language) {
        return """
                {"id":"%s","type":"chapter","attributes":{"volume":%s,"chapter":%s,"translatedLanguage":"%s",
                "publishAt":"2025-01-01T00:00:00Z","updatedAt":"2025-01-01T00:00:00Z"}}
                """.formatted(UUID.randomUUID(), volume, chapter, language);
    }
}
