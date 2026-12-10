package br.com.mangatracker.identity;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestConstructor;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"tracker.privacy.contact=privacidade@example.invalid", "tracker.beta.metrics-enabled=true"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class AccountDataTest {
    private final SessionTestClient api;
    private final JdbcClient jdbc;

    AccountDataTest(TestRestTemplate http, JdbcClient jdbc) {
        this.api = new SessionTestClient(http);
        this.jdbc = jdbc;
    }

    @Test
    void keepsDataPrivateAndAllowsExportRecoveryAndDeletion() {
        long alice = SessionTestClient.account(jdbc, "alice-data", "USER");
        SessionTestClient.account(jdbc, "bob-data", "USER");
        SessionTestClient.account(jdbc, "admin-data", "ADMIN");
        var aliceSession = api.login("alice-data");
        var otherAliceSession = api.login("alice-data");
        var bob = api.login("bob-data");
        var admin = api.login("admin-data");

        assertThat(api.request(HttpMethod.PATCH, "/api/me", Map.of("displayName", "Alice"), aliceSession)
                .getBody().path("displayName").asText()).isEqualTo("Alice");
        assertThat(api.request(HttpMethod.PATCH, "/api/me/preferences",
                Map.of("languages", List.of("EN", "pt-br", "en")), aliceSession).getBody().path("languages")).hasSize(2);
        var exported = api.request(HttpMethod.GET, "/api/me/data", null, aliceSession).getBody();
        assertThat(exported.at("/profile/login").asText()).isEqualTo("alice-data");
        assertThat(exported.at("/preferences/languages/0").asText()).isEqualTo("en");
        assertThat(exported.toString()).doesNotContain("password", "bob-data");
        assertThat(exported.at("/activity/betaWeeks")).hasSize(1);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, admin).getBody().at("/activity/betaWeeks")).isEmpty();
        assertThat(api.request(HttpMethod.GET, "/api/me/preferences", null, bob).getBody()
                .at("/languages/0").asText()).isEqualTo("pt-br");
        String recoveryPath = "/api/admin/users/" + alice + "/recovery";
        assertThat(api.request(HttpMethod.POST, recoveryPath, null, bob).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        var invite = api.request(HttpMethod.POST, recoveryPath, null, admin);
        assertThat(invite.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String replacement = "replacement password for Alice";
        var anonymous = api.csrf(null);
        var recovery = Map.of("token", invite.getBody().path("token").asText(), "password", replacement);
        assertThat(api.request(HttpMethod.POST, "/api/auth/recover", recovery, anonymous).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(api.request(HttpMethod.POST, "/api/auth/recover", recovery, anonymous).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        for (var oldSession : List.of(aliceSession, otherAliceSession)) {
            assertThat(api.request(HttpMethod.GET, "/api/me", null, oldSession).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        var current = api.login("alice-data", replacement);
        assertThat(api.request(HttpMethod.DELETE, "/api/me/data", Map.of("password", replacement), current)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(jdbc.sql("SELECT count(*) FROM user_preferences WHERE user_id = :id").param("id", alice)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM beta_weekly_activity WHERE user_id = :id").param("id", alice)
                .query(Long.class).single()).isZero();
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, current).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(api.request(HttpMethod.GET, "/api/me/data", null, bob).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(api.request(HttpMethod.GET, "/api/privacy", null, new org.springframework.http.HttpHeaders())
                .getBody().path("contact").asText()).isEqualTo("privacidade@example.invalid");
    }
}
