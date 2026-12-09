package br.com.mangatracker.identity;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;

public final class SessionTestClient {
    public static final String PASSWORD = "test password for sessions";
    private final TestRestTemplate http;

    public SessionTestClient(TestRestTemplate http) {
        this.http = http;
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    public static long account(JdbcClient jdbc, String login, String role) {
        return jdbc.sql("INSERT INTO app_user (login, password_hash, role) VALUES (:login, :hash, :role) RETURNING id")
                .param("login", login).param("hash", new BCryptPasswordEncoder(4).encode(PASSWORD))
                .param("role", role).query(Long.class).single();
    }

    public HttpHeaders login(String login) {
        return login(login, PASSWORD);
    }

    public HttpHeaders login(String login, String password) {
        var response = request(HttpMethod.POST, "/api/auth/login",
                java.util.Map.of("login", login, "password", password), csrf(null));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return csrf(cookie(response));
    }

    public HttpHeaders csrf(String cookie) {
        var headers = new HttpHeaders();
        if (cookie != null) {
            headers.set(HttpHeaders.COOKIE, cookie);
        }
        var response = request(HttpMethod.GET, "/api/auth/csrf", null, headers);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        headers.set(HttpHeaders.COOKIE, cookie == null ? cookie(response) : cookie);
        headers.set(response.getBody().path("headerName").asText(), response.getBody().path("token").asText());
        return headers;
    }

    public ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, HttpHeaders headers) {
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static String cookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0];
    }
}
