package br.com.mangatracker.sync;

import br.com.mangatracker.MangaTrackerApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

class SynchronizationRestartTest {
    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @TempDir Path logs;
    private final String schema = "restart_test_" + UUID.randomUUID().toString().replace("-", "");
    private final TestRestTemplate http = new TestRestTemplate();

    @Test
    void restartsAfterProcessDeathAndRecoversRunningAndQueuedJobs() throws Exception {
        String manga = UUID.randomUUID().toString();
        String queuedManga = UUID.randomUUID().toString();
        String publication = UUID.randomUUID().toString();
        detail(manga);
        detail(queuedManga);
        feed(manga, publication, true);
        feed(queuedManga, UUID.randomUUID().toString(), false);
        Process first = null;
        Process contender = null;
        Process replacement = null;
        try {
            int port = freePort();
            first = start(port, "PT1H", "first");
            awaitHealthy(port, first, "first");
            String title = register(port, manga);
            String queued = register(port, queuedManga);
            assertThat(http.postForEntity(title + "/sync", null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.ACCEPTED);
            await(() -> history(title).path(0).path("pagesProcessed").asInt() == 1);
            String firstSeen = http.getForObject(title + "/chapters", JsonNode.class)
                    .at("/data/0/publications/0/firstSeenAt").asText();
            assertThat(firstSeen).isNotBlank();
            assertThat(http.postForEntity(queued + "/sync", null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.ACCEPTED);
            assertThat(history(queued).path(0).path("status").asText()).isEqualTo("PENDING");

            int contenderPort = freePort();
            contender = start(contenderPort, "PT1H", "contender");
            awaitHealthy(contenderPort, contender, "contender");
            assertThat(http.postForEntity(root(contenderPort) + "/api/mangas/1/chapters/import", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            stop(contender);
            stop(first);

            upstream.resetMappings();
            feed(manga, publication, false);
            feed(queuedManga, UUID.randomUUID().toString(), false);
            replacement = start(port, "PT0S", "replacement");
            awaitHealthy(port, replacement, "replacement");
            await(() -> completed(title) && completed(queued));
            var recovered = history(title);
            assertThat(recovered.path(0).path("trigger").asText()).isEqualTo("MANUAL");
            assertThat(recovered.path(1).path("resultCode").asText()).isEqualTo("INTERRUPTED");
            assertThat(history(queued).path(0).path("trigger").asText()).isEqualTo("MANUAL");
            var chapters = http.getForObject(title + "/chapters", JsonNode.class);
            assertThat(chapters.path("data")).hasSize(1);
            assertThat(chapters.at("/data/0/publications/0/firstSeenAt").asText()).isEqualTo(firstSeen);
        } finally {
            stop(replacement);
            stop(contender);
            stop(first);
        }
    }

    private Process start(int port, String delay, String name) throws IOException {
        String database = System.getenv().getOrDefault("POSTGRES_DB", "manga_tracker");
        String dbPort = System.getenv().getOrDefault("POSTGRES_PORT", "5432");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return new ProcessBuilder(java, "-cp", System.getProperty("surefire.test.class.path"),
                MangaTrackerApplication.class.getName(),
                "--server.port=" + port, "--tracker.sync.initial-delay=" + delay,
                "--spring.profiles.active=poc-verification",
                "--spring.datasource.url=jdbc:postgresql://127.0.0.1:" + dbPort + "/" + database + "?currentSchema=" + schema,
                "--spring.flyway.schemas=" + schema, "--mangadex.base-url=" + upstream.baseUrl(),
                "--mangadex.read-timeout=40s")
                .redirectErrorStream(true).redirectOutput(logs.resolve(name + ".log").toFile()).start();
    }

    private void awaitHealthy(int port, Process process, String name) throws Exception {
        await(() -> {
            if (!process.isAlive()) {
                throw new AssertionError(Files.readString(logs.resolve(name + ".log")));
            }
            try {
                return http.getForEntity(root(port) + "/actuator/health", String.class).getStatusCode().is2xxSuccessful();
            } catch (org.springframework.web.client.ResourceAccessException ex) {
                return false;
            }
        });
    }

    private static void await(Check condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.ready()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Timed out waiting for synchronization state");
            }
            Thread.sleep(100);
        }
    }

    private String register(int port, String externalId) {
        var response = http.postForEntity(root(port) + "/api/mangas",
                java.util.Map.of("provider", "mangadex", "externalId", externalId), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return root(port) + "/api/mangas/" + response.getBody().path("id").asLong();
    }

    private JsonNode history(String title) {
        return http.getForObject(title + "/sync-runs", JsonNode.class).path("data");
    }

    private boolean completed(String title) {
        return "COMPLETED".equals(history(title).path(0).path("status").asText());
    }

    private void detail(String manga) {
        upstream.stubFor(get(urlEqualTo("/manga/" + manga)).willReturn(okJson("""
                {"result":"ok","response":"entity","data":{"id":"%s","type":"manga","attributes":{"title":{"en":"Test"}}}}
                """.formatted(manga))));
    }

    private void feed(String manga, String publication, boolean delayed) {
        String path = "/manga/" + manga + "/feed";
        String publishAt = java.time.Instant.now().minusSeconds(10).toString();
        upstream.stubFor(get(urlPathEqualTo(path)).withQueryParam("order[publishAt]", equalTo("asc"))
                .withQueryParam("offset", equalTo("0")).willReturn(okJson("""
                        {"result":"ok","response":"collection","limit":100,"offset":0,"total":%d,"data":[
                          {"id":"%s","type":"chapter","attributes":{"chapter":"1","translatedLanguage":"en",
                           "publishAt":"%s","updatedAt":"%s"}}]}
                        """.formatted(delayed ? 2 : 1, publication, publishAt, publishAt))));
        if (delayed) {
            upstream.stubFor(get(urlPathEqualTo(path)).withQueryParam("offset", equalTo("1"))
                    .willReturn(aResponse().withStatus(503).withFixedDelay(35_000)));
        }
        upstream.stubFor(get(urlPathEqualTo(path)).withQueryParam("order[updatedAt]", equalTo("asc"))
                .willReturn(okJson("""
                        {"result":"ok","response":"collection","limit":100,"offset":0,"total":0,"data":[]}
                        """)));
    }

    private static String root(int port) {
        return "http://127.0.0.1:" + port;
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void stop(Process process) throws InterruptedException {
        if (process != null && process.isAlive()) {
            process.destroyForcibly();
            assertThat(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @FunctionalInterface
    private interface Check {
        boolean ready() throws Exception;
    }
}
