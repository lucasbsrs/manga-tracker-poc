package br.com.mangatracker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.ActiveProfiles("poc-verification")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MangaTrackerApplicationTest {

    private final TestRestTemplate http;
    private final JdbcTemplate jdbc;

    MangaTrackerApplicationTest(TestRestTemplate http, JdbcTemplate jdbc) {
        this.http = http;
        this.jdbc = jdbc;
    }

    @Test
    void reportsHealthyWithPostgres() {
        var response = http.getForEntity("/actuator/health", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void appliesInitialFlywayMigrations() {
        var versions = jdbc.queryForList("""
                SELECT version FROM flyway_schema_history
                WHERE success AND version IN ('1', '2')
                ORDER BY installed_rank
                """, String.class);

        assertThat(versions).containsExactly("1", "2");
    }
}
