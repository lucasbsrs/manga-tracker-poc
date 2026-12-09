package br.com.mangatracker.identity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestConstructor;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"tracker.identity.login-per-minute=3", "tracker.identity.search-per-minute=3"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class IdentityTest {
    private final JdbcClient jdbc;
    private final TestRestTemplate http;

    IdentityTest(JdbcClient jdbc, TestRestTemplate http) {
        this.jdbc = jdbc;
        this.http = http;
    }

    @Test
    void enforcesCsrfAndInvitationExpiryAndRotatesAndInvalidatesSessions() {
        String expired = "A".repeat(43);
        String active = "B".repeat(43);
        seed(expired, "CURRENT_TIMESTAMP - interval '1 day'");
        seed(active, "CURRENT_TIMESTAMP + interval '1 day'");
        var credentials = Map.of("login", "MvpReader", "password", "Long example password");
        assertThat(http.getForEntity("/api/me", JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.postForEntity("/api/auth/login", credentials, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        var token = http.getForEntity("/api/auth/csrf", JsonNode.class);
        String original = cookie(token);
        assertThat(token.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Secure", "HttpOnly", "SameSite=Lax");
        var headers = authenticatedHeaders(original, token.getBody());
        assertThat(send("/api/auth/invite/accept", HttpMethod.POST,
                Map.of("login", "expired-reader", "password", credentials.get("password"), "token", expired), headers)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var acceptance = Map.of("login", credentials.get("login"), "password", credentials.get("password"), "token", active);
        assertThat(send("/api/auth/invite/accept", HttpMethod.POST, acceptance, headers).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(send("/api/auth/invite/accept", HttpMethod.POST, acceptance, headers).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(jdbc.sql("SELECT password_hash FROM app_user WHERE login = 'mvpreader'").query(String.class).single())
                .startsWith("$2a$").doesNotContain(credentials.get("password"));

        var login = send("/api/auth/login", HttpMethod.POST, credentials, headers);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String current = cookie(login);
        assertThat(current).isNotEqualTo(original);
        assertThat(send("/api/me", HttpMethod.GET, null, headers).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        headers.set(HttpHeaders.COOKIE, current);
        var profile = send("/api/me", HttpMethod.GET, null, headers);
        assertThat(profile.getBody().path("login").asText()).isEqualTo("mvpreader");
        assertThat(send("/api/auth/logout", HttpMethod.POST, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var refreshed = send("/api/auth/csrf", HttpMethod.GET, null, headers);
        headers = authenticatedHeaders(current, refreshed.getBody());
        assertThat(send("/api/admin/invitations", HttpMethod.POST, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send("/api/mangas/1/chapters/import", HttpMethod.POST, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send("/actuator/health", HttpMethod.GET, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThat(send("/api/providers/mangadex/manga", HttpMethod.GET, null, headers).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(send("/api/providers/mangadex/manga", HttpMethod.GET, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(send("/api/auth/logout", HttpMethod.POST, null, headers).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(send("/api/me", HttpMethod.GET, null, headers).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var anonymous = http.getForEntity("/api/auth/csrf", JsonNode.class);
        var anonymousHeaders = authenticatedHeaders(cookie(anonymous), anonymous.getBody());
        for (String loginName : new String[]{"missing-reader", "MvpReader"}) {
            var failure = send("/api/auth/login", HttpMethod.POST,
                    Map.of("login", loginName, "password", "Wrong example password"), anonymousHeaders);
            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(failure.getBody().path("error").asText()).isEqualTo("Unauthorized");
        }
        var limited = send("/api/auth/login", HttpMethod.POST, credentials, anonymousHeaders);
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
    }

    private void seed(String token, String expiry) {
        jdbc.sql("INSERT INTO invitation (token_hash, expires_at) VALUES "
                + "(encode(sha256(convert_to(:token, 'UTF8')), 'hex'), " + expiry + ")").param("token", token).update();
    }

    private ResponseEntity<JsonNode> send(String path, HttpMethod method, Object body, HttpHeaders headers) {
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static String cookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0];
    }

    private static HttpHeaders authenticatedHeaders(String cookie, JsonNode csrf) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, cookie);
        headers.set(csrf.path("headerName").asText(), csrf.path("token").asText());
        return headers;
    }
}
