package com.urlshortener;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Base class for tests that need the real app + a real PostgreSQL.
 * With Docker running, Testcontainers starts a throwaway postgres:16 container (shared by all
 * test classes). Without Docker, tests use a local PostgreSQL database "urlshortener_test".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

    protected static final String TEST_SECRET = "test-secret-test-secret-test-secret-1234567890";
    protected static final String ADMIN_EMAIL = "seeded-admin@test.com";
    protected static final String ADMIN_PASSWORD = "AdminPass123";

    /** True when a Docker daemon is reachable. If not, we use a local PostgreSQL instead. */
    private static final boolean DOCKER_AVAILABLE = DockerClientFactory.instance().isDockerAvailable();

    /** Holder class: the container is only created (and Docker only touched) if this is referenced. */
    private static final class Containers {
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

        static {
            POSTGRES.start();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        if (DOCKER_AVAILABLE) {
            registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
            registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        } else {
            // No Docker: use a local Postgres. Create it once with:
            //   createdb urlshortener_test -O app
            // Override with TEST_DB_URL / TEST_DB_USERNAME / TEST_DB_PASSWORD if yours differs.
            registry.add("spring.datasource.url",
                    () -> env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/urlshortener_test"));
            registry.add("spring.datasource.username", () -> env("TEST_DB_USERNAME", "app"));
            registry.add("spring.datasource.password", () -> env("TEST_DB_PASSWORD", "app"));
        }
        registry.add("app.auth.jwt-secret", () -> TEST_SECRET);
        registry.add("app.auth.admin-email", () -> ADMIN_EMAIL);
        registry.add("app.auth.admin-password", () -> ADMIN_PASSWORD);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    protected record Resp(int status, String body, HttpHeaders headers) {
        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }

    protected Resp post(String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return send(b.build());
    }

    protected Resp get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return send(b.build());
    }

    protected Resp delete(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).DELETE();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return send(b.build());
    }

    /** The JDK client does NOT follow redirects by default, so tests see the raw 302 + Location. */
    private Resp send(HttpRequest request) throws Exception {
        HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Resp(r.statusCode(), r.body(), r.headers());
    }

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@test.com";
    }

    protected static String credentials(String email, String password) {
        return String.format("{\"email\":\"%s\",\"password\":\"%s\"}", email, password);
    }

    protected static String extractToken(String loginResponseBody) {
        Matcher m = Pattern.compile("\"accessToken\"\\s*:\\s*\"([^\"]+)\"").matcher(loginResponseBody);
        if (!m.find()) {
            throw new AssertionError("no accessToken in: " + loginResponseBody);
        }
        return m.group(1);
    }

    /** Registers + logs in a fresh user and returns the access token. */
    protected String registerAndLogin(String email, String password) throws Exception {
        Resp reg = post("/api/auth/register", credentials(email, password), null);
        if (reg.status() != 201) {
            throw new AssertionError("register failed: " + reg);
        }
        Resp login = post("/api/auth/login", credentials(email, password), null);
        return extractToken(login.body());
    }
}
