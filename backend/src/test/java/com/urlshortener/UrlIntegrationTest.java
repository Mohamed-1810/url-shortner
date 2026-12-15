package com.urlshortener;

import com.urlshortener.model.User;
import com.urlshortener.repository.UserRepository;
import com.urlshortener.util.ShortCodeGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class UrlIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Passw0rdOK";

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserRepository users;

    @Value("${app.base-url}")
    String baseUrl;

    /** The real generator, but tests can override next() to force collisions. Reset after each test. */
    @MockitoSpyBean
    ShortCodeGenerator codeGenerator;

    // ---------- create ----------

    @Test
    void create_returns201_withShortUrlOnTheConfiguredBaseUrl() throws Exception {
        String token = newUser();
        Resp r = create(token, "https://example.com/some/long/path?q=1");
        assertThat(r.status()).isEqualTo(201);
        String code = field(r.body(), "shortCode");
        assertThat(code).matches("[0-9a-zA-Z]{7}");
        assertThat(field(r.body(), "shortUrl")).isEqualTo(baseUrl + "/" + code);
        assertThat(r.body()).contains("\"clickCount\":0");
    }

    @Test
    void create_sameLongUrlTwice_givesTwoDifferentCodes() throws Exception {
        String token = newUser();
        String a = field(create(token, "https://example.com/same").body(), "shortCode");
        String b = field(create(token, "https://example.com/same").body(), "shortCode");
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void create_whenTheRandomCodeIsTaken_retriesWithANewOne() throws Exception {
        String token = newUser();
        String taken = field(create(token, "https://example.com/first").body(), "shortCode");

        // Force a collision: the generator returns the already-used code first, then a fresh one.
        // A new random code each run: without Docker the test DB is kept between runs, so a fixed
        // value like "fresh01" would already be taken the second time.
        String fresh = new ShortCodeGenerator().next();
        clearInvocations(codeGenerator); // forget the call made by the setup create above
        doReturn(taken, fresh).when(codeGenerator).next();

        Resp r = create(token, "https://example.com/second");
        assertThat(r.status()).isEqualTo(201);
        assertThat(field(r.body(), "shortCode")).isEqualTo(fresh);
        verify(codeGenerator, times(2)).next();

        // The original link was not overwritten: it still points where it did.
        assertThat(get("/" + taken, null).header("Location")).isEqualTo("https://example.com/first");
    }

    @Test
    void create_whenEveryAttemptCollides_givesUpWith503_andInsertsNothing() throws Exception {
        String token = newUser();
        String taken = field(create(token, "https://example.com/first").body(), "shortCode");
        clearInvocations(codeGenerator);
        doReturn(taken).when(codeGenerator).next();
        Integer before = jdbc.queryForObject("SELECT count(*) FROM urls", Integer.class);

        Resp r = create(token, "https://example.com/never-saved");
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.body()).contains("SHORT_CODE_UNAVAILABLE");
        verify(codeGenerator, times(5)).next();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM urls", Integer.class)).isEqualTo(before);
    }

    @Test
    void create_withoutToken_returns401() throws Exception {
        assertThat(post("/api/urls", body("https://example.com"), null).status()).isEqualTo(401);
    }

    @Test
    void create_rejectsNonHttpSchemes_andBlank() throws Exception {
        String token = newUser();
        for (String bad : new String[]{"javascript:alert(1)", "ftp://example.com/x", "example.com", "https://", ""}) {
            Resp r = create(token, bad);
            assertThat(r.status()).as(bad).isEqualTo(400);
            assertThat(r.body()).as(bad).contains("VALIDATION_FAILED").contains("longUrl");
        }
    }

    @Test
    void create_rejectsExpiryInThePast() throws Exception {
        String token = newUser();
        Resp r = post("/api/urls",
                "{\"longUrl\":\"https://example.com\",\"expiresAt\":\"2020-01-01T00:00:00Z\"}", token);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body()).contains("expiresAt");
    }

    @Test
    void create_byBannedUserWithStillValidToken_returns401() throws Exception {
        String email = uniqueEmail();
        String token = registerAndLogin(email, PASSWORD);
        User u = users.findByEmail(email).orElseThrow();
        u.setEnabled(false);
        users.save(u);
        assertThat(create(token, "https://example.com").status()).isEqualTo(401);
    }

    // ---------- redirect ----------

    @Test
    void redirect_returns302ToLongUrl_withoutAnyToken() throws Exception {
        String code = field(create(newUser(), "https://example.com/target").body(), "shortCode");
        Resp r = get("/" + code, null);
        assertThat(r.status()).isEqualTo(302);
        assertThat(r.header("Location")).isEqualTo("https://example.com/target");
    }

    @Test
    void redirect_unknownCode_returns404() throws Exception {
        Resp r = get("/zzzzzzzzzzzz", null);
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.body()).contains("URL_NOT_FOUND");
    }

    @Test
    void redirect_expiredLink_returns410() throws Exception {
        String code = field(post("/api/urls",
                "{\"longUrl\":\"https://example.com\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}", newUser()).body(),
                "shortCode");
        // The API refuses past dates, so move the expiry back directly in the DB.
        jdbc.update("UPDATE urls SET expires_at = now() - interval '1 minute' WHERE short_code = ?", code);

        Resp r = get("/" + code, null);
        assertThat(r.status()).isEqualTo(410);
        assertThat(r.body()).contains("URL_EXPIRED");
    }

    @Test
    void redirect_countsEveryClick_evenWhenTheyArriveAtTheSameTime() throws Exception {
        String code = field(create(newUser(), "https://example.com").body(), "shortCode");
        int clicks = 50;

        // 50 redirects in parallel. With a read-modify-write increment some would be lost;
        // the single UPDATE ... SET click_count = click_count + 1 makes the DB serialize them.
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Resp>> results = new ArrayList<>();
            for (int i = 0; i < clicks; i++) {
                results.add(pool.submit(() -> get("/" + code, null)));
            }
            for (Future<Resp> f : results) {
                assertThat(f.get().status()).isEqualTo(302);
            }
        }
        Long count = jdbc.queryForObject("SELECT click_count FROM urls WHERE short_code = ?", Long.class, code);
        assertThat(count).isEqualTo(clicks);
    }

    // ---------- list ----------

    @Test
    void list_showsOnlyMyLinks_newestFirst_andPagesWithACursor() throws Exception {
        String me = newUser();
        String someoneElse = newUser();
        create(someoneElse, "https://example.com/not-mine");
        List<String> created = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            created.add(field(create(me, "https://example.com/" + i).body(), "shortCode"));
        }

        Resp page1 = get("/api/urls?size=2", me);
        Resp page2 = get("/api/urls?size=2&cursor=" + field(page1.body(), "nextCursor"), me);
        Resp page3 = get("/api/urls?size=2&cursor=" + field(page2.body(), "nextCursor"), me);

        List<String> seen = new ArrayList<>();
        seen.addAll(all(page1.body(), "shortCode"));
        seen.addAll(all(page2.body(), "shortCode"));
        seen.addAll(all(page3.body(), "shortCode"));
        assertThat(seen).containsExactlyElementsOf(created.reversed()); // newest first, none missing, none repeated
        assertThat(page3.body()).contains("\"nextCursor\":null");
        assertThat(page1.body()).doesNotContain("not-mine");
    }

    @Test
    void list_reflectsClickCount() throws Exception {
        String token = newUser();
        String code = field(create(token, "https://example.com").body(), "shortCode");
        get("/" + code, null);
        get("/" + code, null);
        assertThat(get("/api/urls", token).body()).contains("\"clickCount\":2");
    }

    @Test
    void list_badCursor_returns400() throws Exception {
        Resp r = get("/api/urls?cursor=abc", newUser());
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body()).contains("MALFORMED_REQUEST");
    }

    // ---------- delete ----------

    @Test
    void delete_ownLink_returns204_andTheLinkStopsWorking() throws Exception {
        String token = newUser();
        String code = field(create(token, "https://example.com").body(), "shortCode");
        assertThat(delete("/api/urls/" + code, token).status()).isEqualTo(204);
        assertThat(get("/" + code, null).status()).isEqualTo(404);
    }

    @Test
    void delete_someoneElsesLink_returns404_andTheLinkStillWorks() throws Exception {
        String code = field(create(newUser(), "https://example.com").body(), "shortCode");
        assertThat(delete("/api/urls/" + code, newUser()).status()).isEqualTo(404);
        assertThat(get("/" + code, null).status()).isEqualTo(302);
    }

    // ---------- helpers ----------

    private String newUser() throws Exception {
        return registerAndLogin(uniqueEmail(), PASSWORD);
    }

    private Resp create(String token, String longUrl) throws Exception {
        return post("/api/urls", body(longUrl), token);
    }

    private static String body(String longUrl) {
        return "{\"longUrl\":\"" + longUrl + "\"}";
    }

    /** First value of a JSON field (string or number). Tiny regex helper, fine for these flat bodies. */
    private static String field(String json, String name) {
        List<String> values = all(json, name);
        if (values.isEmpty()) {
            throw new AssertionError("no " + name + " in: " + json);
        }
        return values.getFirst();
    }

    private static List<String> all(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"?([^\",}]+)\"?").matcher(json);
        List<String> out = new ArrayList<>();
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }
}
