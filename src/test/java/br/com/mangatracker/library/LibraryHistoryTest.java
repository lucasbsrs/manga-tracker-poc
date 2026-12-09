package br.com.mangatracker.library;

import br.com.mangatracker.identity.SessionTestClient;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "tracker.history.initial-delay=PT1H")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class LibraryHistoryTest {
    private static final String SCHEMA = "library_test_" + UUID.randomUUID().toString().replace("-", "");
    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
        properties.add("spring.datasource.url",
                () -> "jdbc:postgresql://127.0.0.1:${POSTGRES_PORT:5432}/${POSTGRES_DB:manga_tracker}?currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
    }

    private final SessionTestClient api;
    private final JdbcClient jdbc;
    private final HistoryJobs jobs;

    LibraryHistoryTest(TestRestTemplate http, JdbcClient jdbc, HistoryJobs jobs) {
        this.api = new SessionTestClient(http);
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    @Test
    void twoFollowersShareOneDurableJobAndProviderFailureDoesNotRemoveTheirEntries() {
        SessionTestClient.account(jdbc, "job-alice", "USER");
        SessionTestClient.account(jdbc, "job-bob", "USER");
        var alice = api.login("job-alice");
        var bob = api.login("job-bob");
        String external = UUID.randomUUID().toString();
        String detail = "/manga/" + external;
        String feed = detail + "/feed";
        upstream.stubFor(get(urlEqualTo(detail)).willReturn(okJson("""
                {"result":"ok","response":"entity","data":{"id":"%s","type":"manga",
                 "attributes":{"title":{"en":"Asynchronous fixture"}}}}
                """.formatted(external))));
        upstream.stubFor(get(urlPathEqualTo(feed)).willReturn(aResponse().withStatus(503)));
        var input = Map.of("provider", "mangadex", "externalId", external);
        var first = api.request(HttpMethod.POST, "/api/me/library", input, alice);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long manga = first.getBody().path("mangaId").asLong();
        String path = "/api/me/library/" + manga + "/history-job";
        String entry = "/api/me/library/" + manga;
        assertThat(api.request(HttpMethod.GET, path, null, bob).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(api.request(HttpMethod.PATCH, entry, Map.of("status", "READING"), bob).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(api.request(HttpMethod.DELETE, entry, null, bob).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(api.request(HttpMethod.POST, "/api/me/library", input, bob).getBody().path("mangaId").asLong())
                .isEqualTo(manga);
        upstream.verify(1, getRequestedFor(urlEqualTo(detail)));
        upstream.verify(0, getRequestedFor(urlPathEqualTo(feed)));
        assertThat(api.request(HttpMethod.POST, path + "/retry", null, alice).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        jobs.tick();
        var afterFailure = api.request(HttpMethod.GET, path, null, alice).getBody();
        assertThat(afterFailure.path("status").asText()).isEqualTo("PENDING");
        assertThat(afterFailure.path("attempts").asInt()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM user_library WHERE manga_id = :manga").param("manga", manga)
                .query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("SELECT count(*) FROM tracking_job WHERE manga_id = :manga").param("manga", manga)
                .query(Long.class).single()).isEqualTo(1L);

        upstream.stubFor(get(urlPathEqualTo(feed)).atPriority(1).willReturn(okJson("""
                {"result":"ok","response":"collection","limit":100,"offset":0,"total":0,"data":[]}
                """)));
        jdbc.sql("UPDATE tracking_job SET next_attempt_at = CURRENT_TIMESTAMP WHERE manga_id = :id")
                .param("id", manga).update();
        jobs.tick();
        assertThat(api.request(HttpMethod.GET, path, null, bob).getBody().path("status").asText()).isEqualTo("COMPLETED");
        upstream.verify(2, getRequestedFor(urlPathEqualTo(feed)));

        for (String status : new String[]{"READING", "COMPLETED", "PAUSED", "DROPPED"}) {
            var updated = api.request(HttpMethod.PATCH, entry, Map.of("status", status), alice);
            assertThat(updated.getBody().path("status").asText()).isEqualTo(status);
        }
        assertThat(api.request(HttpMethod.GET, "/api/me/library?size=1&status=DROPPED", null, alice)
                .getBody().path("data")).hasSize(1);
        assertThat(api.request(HttpMethod.GET, "/api/me/library?size=1&page=1", null, alice)
                .getBody().path("data")).isEmpty();
        assertThat(api.request(HttpMethod.GET, entry, null, bob).getBody().path("status").asText()).isEqualTo("PLANNED");
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, alice).getBody()
                .at("/activity/library/0/status").asText()).isEqualTo("DROPPED");
        assertThat(api.request(HttpMethod.DELETE, entry, null, alice).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(trackingEnabled(manga)).isTrue();
        assertThat(api.request(HttpMethod.DELETE, entry, null, bob).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(trackingEnabled(manga)).isFalse();
        assertThat(api.request(HttpMethod.POST, "/api/me/library", Map.of("mangaId", manga), alice)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(trackingEnabled(manga)).isTrue();
        upstream.verify(2, getRequestedFor(urlPathEqualTo(feed)));
    }

    private boolean trackingEnabled(long mangaId) {
        return jdbc.sql("SELECT tracking_enabled FROM manga WHERE id = :id").param("id", mangaId)
                .query(Boolean.class).single();
    }
}
