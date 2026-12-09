package br.com.mangatracker.catalog;

import br.com.mangatracker.identity.SessionTestClient;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class CatalogSearchTest {
    @RegisterExtension
    static final WireMockExtension upstream = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry properties) {
        properties.add("mangadex.base-url", upstream::baseUrl);
    }

    private final SessionTestClient api;
    private final JdbcClient jdbc;

    CatalogSearchTest(TestRestTemplate http, JdbcClient jdbc) {
        this.api = new SessionTestClient(http);
        this.jdbc = jdbc;
    }

    @Test
    void searchesAlternateTitlesLocallyAndCachesOnlyExplicitExternalQueries() {
        SessionTestClient.account(jdbc, "search-admin", "ADMIN");
        var admin = api.login("search-admin");
        String id = UUID.randomUUID().toString();
        upstream.stubFor(get(urlPathEqualTo("/manga")).willReturn(okJson("""
                {"result":"ok","response":"collection","data":[{"id":"%s","type":"manga",
                 "attributes":{"title":{"en":"Unique fixture"}}}],"limit":20,"offset":0,"total":1}
                """.formatted(id))));
        upstream.stubFor(get(urlEqualTo("/manga/" + id)).willReturn(okJson("""
                {"result":"ok","response":"entity","data":{"id":"%s","type":"manga",
                 "attributes":{"title":{"en":"Unique fixture"},"altTitles":[{"en":"Hidden alias"}]}}}
                """.formatted(id))));

        assertThat(api.request(HttpMethod.GET, "/api/catalog/search?q=Unique", null, admin)
                .getBody().path("data")).isEmpty();
        upstream.verify(0, anyRequestedFor(anyUrl()));
        String external = "/api/catalog/search?q=Unique&source=external";
        for (int attempt = 0; attempt < 2; attempt++) {
            var results = api.request(HttpMethod.GET, external, null, admin).getBody();
            assertThat(results.at("/data/0/externalId").asText()).isEqualTo(id);
            assertThat(results.at("/data/0/id").isNull()).isTrue();
        }
        upstream.verify(1, getRequestedFor(urlPathEqualTo("/manga")));
        assertThat(jdbc.sql("SELECT count(*) FROM manga WHERE external_id = :id").param("id", id)
                .query(Long.class).single()).isZero();
        assertThat(api.request(HttpMethod.POST, "/api/mangas",
                Map.of("provider", "mangadex", "externalId", id), admin).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(api.request(HttpMethod.GET, "/api/catalog/search?q=hidden&size=1", null, admin)
                .getBody().at("/data/0/externalId").asText()).isEqualTo(id);
        assertThat(api.request(HttpMethod.GET, "/api/catalog/search?q=hidden&size=1&page=1", null, admin)
                .getBody().path("data")).isEmpty();
        upstream.verify(2, anyRequestedFor(anyUrl()));
    }
}
