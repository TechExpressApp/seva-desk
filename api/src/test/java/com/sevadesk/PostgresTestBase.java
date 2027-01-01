package com.sevadesk;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * One real PostgreSQL (with pgvector) for all integration tests, started once per test run.
 * Flyway migrates as the owner; the app connects as the non-owner sevadesk_app role so row-level security applies.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class PostgresTestBase {

    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withInitScript("db/test-init.sql");

    /**
     * Without Docker: TEST_DB_URL=jdbc:postgresql://localhost:55432/sevadesk_ci mvn verify runs against an empty
     * local database instead (owner "sevadesk", app role "sevadesk_ci_app" with password app_test_password).
     */
    static final String LOCAL = System.getenv("TEST_DB_URL");
    static {
        if (LOCAL == null) DB.start();
    }

    @DynamicPropertySource
    static void dbProps(DynamicPropertyRegistry r) {
        if (LOCAL != null) {
            r.add("spring.datasource.url", () -> LOCAL);
            r.add("spring.datasource.username", () -> "sevadesk_ci_app");
            r.add("spring.datasource.password", () -> "app_test_password");
            // TEST_DB_OWNER: run migrations as another role, e.g. a non-superuser owner like production's
            r.add("spring.flyway.user", () -> System.getenv().getOrDefault("TEST_DB_OWNER", "sevadesk"));
            r.add("spring.flyway.password", () -> "");
            r.add("spring.flyway.placeholders.appRole", () -> "sevadesk_ci_app");
            return;
        }
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", () -> "sevadesk_app");
        r.add("spring.datasource.password", () -> "app_test_password");
        r.add("spring.flyway.user", DB::getUsername);
        r.add("spring.flyway.password", DB::getPassword);
    }

    @Autowired private DataSource dataSource;

    /**
     * Plain SQL as one temple sees it. The app's own connections only show the current temple's rows
     * (row-level security), so checks made outside a request must say which temple they are for.
     */
    protected JdbcTemplate templeSql(String slug) {
        UUID id = new JdbcTemplate(dataSource).queryForObject("select id from tenant where slug = ?", UUID.class, slug);
        return new JdbcTemplate(new DelegatingDataSource(dataSource) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection c = super.getConnection();
                try (var ps = c.prepareStatement("select set_config('app.tenant_id', ?, false)")) {
                    ps.setString(1, id.toString());
                    ps.execute();
                }
                return c;
            }
        });
    }

    protected JdbcTemplate somersetSql() {
        return templeSql("iskconsomerset");
    }

    /**
     * Today where the temple is, as the app sees it. Tests must not ask the computer: GitHub's runs on UTC, which is
     * already tomorrow (on New Year's Eve, next year) from the evening in New Jersey.
     */
    protected static LocalDate templeToday() {
        return LocalDate.now(ZoneId.of("America/New_York"));
    }

    protected static RequestPostProcessor host(String name) {
        return req -> {
            req.setServerName(name);
            return req;
        };
    }
}
