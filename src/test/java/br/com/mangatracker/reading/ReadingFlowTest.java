package br.com.mangatracker.reading;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory;
import br.com.mangatracker.identity.SessionTestClient;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "tracker.history.initial-delay=PT1H", "tracker.sync.initial-delay=PT1H", "tracker.identity.login-per-minute=100"
})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ReadingFlowTest {
    private static final String SCHEMA = "reading_test_" + UUID.randomUUID().toString().replace("-", "");

    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
        properties.add("mangadex.base-url", upstream::baseUrl);
    }

    @Test
    void readsRemainAvailableDuringSlowProviderAndAcceptedRunTracksTheNewRelease() throws InterruptedException {
        SessionTestClient.account(jdbc, "sync-admin", "ADMIN");
        SessionTestClient.account(jdbc, "sync-reader", "USER");
        var admin = api.login("sync-admin");
        var reader = api.login("sync-reader");
        long work = manga("Slow controlled provider");
        follow(reader, work);
        long baseline = chapter(work, "1");
        publication(baseline, "pt-br");
        String external = jdbc.sql("UPDATE manga SET tracking_started_at = now() - interval '1 hour' "
                + "WHERE id = :id RETURNING external_id").param("id", work).query(String.class).single();
        jdbc.sql("UPDATE user_library SET created_at = now() - interval '1 hour' WHERE manga_id = :id")
                .param("id", work).update();
        String path = "/manga/" + external + "/feed";
        String published = Instant.now().minusSeconds(60).toString();
        String fresh = UUID.randomUUID().toString();
        upstream.stubFor(get(urlPathEqualTo(path)).atPriority(10)
                .willReturn(okJson("{\"result\":\"ok\",\"response\":\"collection\",\"data\":[],\"total\":0,\"offset\":0,\"limit\":100}")));
        upstream.stubFor(get(urlPathEqualTo(path)).withQueryParam("publishAtSince", matching(".+"))
                .willReturn(okJson("""
                        {"result":"ok","response":"collection","data":[{"id":"%s","type":"chapter",
                        "attributes":{"chapter":"2","translatedLanguage":"pt-br","publishAt":"%s","updatedAt":"%s"}}],
                        "limit":100,"offset":0,"total":1}
                        """.formatted(fresh, published, published)).withFixedDelay(3500)));

        String mangaPath = "/api/mangas/" + work;
        var accepted = api.request(HttpMethod.POST, mangaPath + "/sync", null, admin);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long runId = accepted.getBody().path("runId").asLong();
        String runPath = mangaPath + "/sync-runs/" + runId;
        assertThat(accepted.getHeaders().getLocation()).hasToString(runPath);
        assertThat(accepted.getBody().path("statusUrl").asText()).isEqualTo(runPath);
        assertThat(api.request(HttpMethod.GET, runPath, null, reader).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(api.request(HttpMethod.GET, "/api/mangas/" + (work + 1) + "/sync-runs/" + runId, null, admin)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        awaitStatus(runPath, admin, "RUNNING");

        long started = System.nanoTime();
        assertThat(api.request(HttpMethod.GET, mangaPath + "/chapters?language=pt-br", null, reader)
                .getBody().path("data")).hasSize(1);
        long chaptersMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
        started = System.nanoTime();
        assertThat(api.request(HttpMethod.GET, "/api/me/feed", null, reader).getBody().path("data")).isEmpty();
        long feedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertThat(api.request(HttpMethod.GET, runPath, null, admin).getBody().path("status").asText()).isEqualTo("RUNNING");
        System.out.printf("M1.7 durante atraso do provedor: chapters=%d ms feed=%d ms%n", chaptersMs, feedMs);

        awaitStatus(runPath, admin, "COMPLETED");
        var chapters = api.request(HttpMethod.GET, mangaPath + "/chapters", null, reader).getBody().path("data");
        assertThat(chapters).anySatisfy(chapter -> assertThat(chapter.at("/publications/0/externalId").asText()).isEqualTo(fresh));
        var feed = api.request(HttpMethod.GET, "/api/me/feed", null, reader).getBody().path("data");
        assertThat(feed).hasSize(1);
        assertThat(feed.get(0).path("number").asText()).isEqualTo("2");
    }

    private void awaitStatus(String path, HttpHeaders session, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        String status;
        do {
            status = api.request(HttpMethod.GET, path, null, session).getBody().path("status").asText();
            if (expected.equals(status)) return;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        assertThat(status).isEqualTo(expected);
    }

    private final SessionTestClient api;
    private final JdbcClient jdbc;
    private final ChapterHistory history;
    private final TransactionTemplate transaction;

    ReadingFlowTest(TestRestTemplate http, JdbcClient jdbc, ChapterHistory history, PlatformTransactionManager manager) {
        this.api = new SessionTestClient(http);
        this.jdbc = jdbc;
        this.history = history;
        this.transaction = new TransactionTemplate(manager);
    }

    @Test
    void marksByChapterIdAndKeepsBatchesAtomicAndOwnersIsolated() {
        SessionTestClient.account(jdbc, "mark-alice", "USER");
        SessionTestClient.account(jdbc, "mark-bob", "USER");
        var alice = api.login("mark-alice");
        var bob = api.login("mark-bob");
        long manga = manga("Reading");
        long fractional = chapter(manga, "1.5");
        long extra = chapter(manga, null);
        long unrelated = chapter(manga("Unrelated"), "2");
        follow(alice, manga);
        String base = "/api/me/library/" + manga + "/chapters";
        String mark = base + "/" + fractional + "/read";

        assertThat(api.request(HttpMethod.PUT, mark, null, bob).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(api.request(HttpMethod.PUT, mark, null, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(api.request(HttpMethod.PUT, mark, null, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        var invalid = Map.of("chapterIds", List.of(extra, unrelated), "read", true);
        assertThat(api.request(HttpMethod.PUT, base + "/read", invalid, alice).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, alice).getBody().at("/activity/reading")).hasSize(1);
        var oversized = Map.of("chapterIds", Collections.nCopies(101, extra), "read", true);
        assertThat(api.request(HttpMethod.PUT, base + "/read", oversized, alice).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var batch = Map.of("chapterIds", List.of(fractional, extra, extra), "read", true);
        assertThat(api.request(HttpMethod.PUT, base + "/read", batch, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, alice).getBody().at("/activity/reading")).hasSize(2);
        follow(bob, manga);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, bob).getBody().at("/activity/reading")).isEmpty();
        assertThat(api.request(HttpMethod.DELETE, mark, null, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(api.request(HttpMethod.DELETE, mark, null, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, alice).getBody()
                .at("/activity/reading/0/chapterId").asLong()).isEqualTo(extra);
    }

    @Test
    void calculatesPendingByLanguageAndKeepsTheReadingOfCorrectedChapterIds() {
        SessionTestClient.account(jdbc, "pending-reader", "USER");
        var reader = api.login("pending-reader");
        long manga = manga("Pending");
        long fractional = chapter(manga, "1.5");
        long extra = chapter(manga, null);
        long corrected = chapter(manga, "2");
        publication(fractional, "en");
        publication(extra, "en");
        follow(reader, manga);
        String path = "/api/me/library/" + manga;
        assertThat(api.request(HttpMethod.PUT, path + "/chapters/" + fractional + "/read", null, reader)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        var english = api.request(HttpMethod.GET, path + "/pending?language=en&size=1", null, reader).getBody();
        assertThat(english.path("knownChapters").asLong()).isEqualTo(2);
        assertThat(english.path("pendingChapters").asLong()).isEqualTo(1);
        assertThat(english.at("/data/0/chapterId").asLong()).isEqualTo(extra);
        assertThat(english.path("officialTotal").isNull()).isTrue();
        var beforeTranslation = api.request(HttpMethod.GET, path + "/pending", null, reader).getBody();
        assertThat(beforeTranslation.path("knownChapters").asLong()).isZero();
        long translated = publication(fractional, "pt-br");
        var translatedRead = api.request(HttpMethod.GET, path + "/pending", null, reader).getBody();
        assertThat(translatedRead.path("knownChapters").asLong()).isEqualTo(1);
        assertThat(translatedRead.path("readChapters").asLong()).isEqualTo(1);
        assertThat(translatedRead.path("pendingChapters").asLong()).isZero();
        jdbc.sql("UPDATE chapter_publication SET chapter_id = :chapter WHERE id = :id")
                .param("chapter", corrected).param("id", translated).update();
        var afterCorrection = api.request(HttpMethod.GET, path + "/pending", null, reader).getBody();
        assertThat(afterCorrection.at("/data/0/chapterId").asLong()).isEqualTo(corrected);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, reader).getBody()
                .at("/activity/reading/0/chapterId").asLong()).isEqualTo(fractional);
    }

    @Test
    void feedsOnlyObservedNewReleasesFromFollowedWorksAndDeduplicatesVersionsByLanguage() {
        long owner = SessionTestClient.account(jdbc, "feed-owner", "USER");
        SessionTestClient.account(jdbc, "feed-other", "USER");
        var session = api.login("feed-owner");
        var other = api.login("feed-other");
        long work = manga("Followed series");
        long fractional = chapter(work, "1.5");
        long extra = chapter(work, null);
        long historical = chapter(work, "3");
        long unrelated = chapter(manga("Unfollowed series"), "1");
        follow(session, work);
        jdbc.sql("UPDATE user_library SET created_at = '2025-03-01T00:00:00Z' WHERE user_id = :id")
                .param("id", owner).update();
        api.request(HttpMethod.PATCH, "/api/me/preferences", Map.of("languages", List.of("en", "pt-br")), session);
        long english = release(fractional, "en", "2025-03-02T00:00:00Z", true);
        release(fractional, "en", "2025-03-04T00:00:00Z", true);
        release(fractional, "pt-br", "2025-03-03T00:00:00Z", true);
        release(extra, "en", "2025-03-04T00:00:00Z", true);
        release(historical, "en", "2025-03-05T00:00:00Z", false);
        release(unrelated, "en", "2025-03-05T00:00:00Z", true);
        release(historical, "pt-br", "2025-02-28T23:00:00Z", true);
        api.request(HttpMethod.PUT, "/api/me/library/" + work + "/chapters/" + fractional + "/read", null, session);

        var first = api.request(HttpMethod.GET, "/api/me/feed?size=2", null, session).getBody();
        assertThat(first.path("hasMore").asBoolean()).isTrue();
        assertThat(first.at("/data/0/chapterId").asLong()).isEqualTo(extra);
        assertThat(first.at("/data/1/language").asText()).isEqualTo("pt-br");
        assertThat(first.at("/data/1/read").asBoolean()).isTrue();
        var second = api.request(HttpMethod.GET, "/api/me/feed?size=2&page=1", null, session).getBody();
        assertThat(second.path("data")).hasSize(1);
        assertThat(second.at("/data/0/publicationId").asLong()).isEqualTo(english);
        assertThat(api.request(HttpMethod.GET, "/api/me/feed?language=pt-br", null, session).getBody().path("data"))
                .hasSize(1);
        assertThat(api.request(HttpMethod.GET, "/api/me/feed", null, other).getBody().path("data")).isEmpty();
    }

    @Test
    void recordsTransactionalNotificationsOncePerChapterLanguageAndAccount() {
        SessionTestClient.account(jdbc, "notify-alice", "USER");
        SessionTestClient.account(jdbc, "notify-bob", "USER");
        var alice = api.login("notify-alice");
        var bob = api.login("notify-bob");
        long work = manga("Notifications series");
        follow(alice, work);
        follow(bob, work);
        jdbc.sql("UPDATE user_library SET created_at = '2025-03-01T00:00:00Z' WHERE manga_id = :id")
                .param("id", work).update();
        api.request(HttpMethod.PATCH, "/api/me/preferences", Map.of("languages", List.of("en", "pt-br")), alice);

        var start = Instant.parse("2025-03-01T00:00:00Z");
        var published = start.plusSeconds(60);
        var seen = published.plusSeconds(5);
        String inbox = "/api/me/notifications";
        history.savePublications(work, "mangadex", List.of(release("2", "pt-br", published)), seen, null);
        var rolledBack = release("3", "pt-br", published);
        transaction.executeWithoutResult(status -> {
            history.savePublications(work, "mangadex", List.of(rolledBack), seen, start);
            status.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT count(*) FROM chapter_publication WHERE external_id = :external")
                .param("external", rolledBack.externalId()).query(Long.class).single()).isZero();
        assertThat(api.request(HttpMethod.GET, inbox, null, alice).getBody().path("data")).isEmpty();

        var english = release("1", "en", published);
        history.savePublications(work, "mangadex", List.of(english, release("1.0", "en", published)), seen, start);
        history.savePublications(work, "mangadex", List.of(english), seen, start);
        var first = api.request(HttpMethod.GET, inbox, null, alice).getBody().path("data");
        assertThat(first).hasSize(1);
        assertThat(first.get(0).path("kind").asText()).isEqualTo("CHAPTER_RELEASED");
        long id = first.get(0).path("id").asLong();
        assertThat(api.request(HttpMethod.GET, inbox, null, bob).getBody().path("data")).isEmpty();
        assertThat(api.request(HttpMethod.PUT, inbox + "/" + id + "/read", null, bob).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThat(api.request(HttpMethod.PUT, inbox + "/" + id + "/read", null, alice).getStatusCode())
                    .isEqualTo(HttpStatus.NO_CONTENT);
        }
        assertThat(api.request(HttpMethod.GET, inbox + "?unreadOnly=true", null, alice).getBody().path("data")).isEmpty();
        history.savePublications(work, "mangadex", List.of(release("1", "pt-br", published)), seen, start);
        var page = api.request(HttpMethod.GET, inbox + "?size=1", null, alice).getBody();
        assertThat(page.path("hasMore").asBoolean()).isTrue();
        assertThat(page.at("/data/0/language").asText()).isEqualTo("pt-br");
        assertThat(api.request(HttpMethod.GET, inbox, null, bob).getBody().path("data")).hasSize(1);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, alice).getBody().at("/activity/notifications"))
                .hasSize(2);
    }

    private ChapterFeed.Publication release(String number, String language, Instant published) {
        return new ChapterFeed.Publication(UUID.randomUUID().toString(), null, number, null, language, published, published);
    }

    private long release(long chapterId, String language, String published, boolean detected) {
        var time = Instant.parse(published);
        return jdbc.sql("""
                INSERT INTO chapter_publication (provider, external_id, chapter_id, translated_language,
                                                 publish_at, first_seen_at, detection_delay_seconds)
                VALUES ('mangadex', :external, :chapter, :language, :published, :seen, :delay) RETURNING id
                """).param("external", UUID.randomUUID().toString()).param("chapter", chapterId).param("language", language)
                .param("published", time.atOffset(ZoneOffset.UTC)).param("seen", time.plusSeconds(5).atOffset(ZoneOffset.UTC))
                .param("delay", detected ? 5 : null, java.sql.Types.NUMERIC).query(Long.class).single();
    }

    private long publication(long chapterId, String language) {
        return jdbc.sql("""
                INSERT INTO chapter_publication (provider, external_id, chapter_id, translated_language, first_seen_at)
                VALUES ('mangadex', :external, :chapter, :language, CURRENT_TIMESTAMP) RETURNING id
                """).param("external", UUID.randomUUID().toString()).param("chapter", chapterId).param("language", language)
                .query(Long.class).single();
    }

    private long manga(String title) {
        return jdbc.sql("""
                INSERT INTO manga (provider, external_id, titles, tracking_started_at)
                VALUES ('mangadex', :external, jsonb_build_object('en', CAST(:title AS text)), CURRENT_TIMESTAMP)
                RETURNING id
                """).param("external", UUID.randomUUID().toString()).param("title", title).query(Long.class).single();
    }

    private long chapter(long mangaId, String number) {
        return jdbc.sql("""
                INSERT INTO chapter (manga_id, chapter_number, unnumbered_publication_external_id)
                VALUES (:manga, :number, :external) RETURNING id
                """).param("manga", mangaId).param("number", number, java.sql.Types.VARCHAR)
                .param("external", number == null ? UUID.randomUUID().toString() : null, java.sql.Types.VARCHAR)
                .query(Long.class).single();
    }

    private void follow(HttpHeaders session, long mangaId) {
        assertThat(api.request(HttpMethod.POST, "/api/me/library", Map.of("mangaId", mangaId), session).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
    }
}
