package com.urlshortener;

import com.urlshortener.model.User;
import com.urlshortener.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class AuthIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Passw0rdOK";

    @Autowired
    UserRepository users;

    @Autowired
    JwtEncoder jwtEncoder; // the app's own encoder: same secret, so tokens it makes are valid

    // ---------- register ----------

    @Test
    void register_createsUser_andNeverReturnsPasswordHash() throws Exception {
        Resp r = post("/api/auth/register", credentials(uniqueEmail(), PASSWORD), null);
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body()).contains("\"role\":\"USER\"").doesNotContain("password");
    }

    @Test
    void register_duplicateEmail_isCaseInsensitive_andReturns409() throws Exception {
        String email = uniqueEmail();
        post("/api/auth/register", credentials(email, PASSWORD), null);
        Resp again = post("/api/auth/register", credentials(email.toUpperCase(), PASSWORD), null);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.body()).contains("EMAIL_ALREADY_EXISTS");
    }

    @Test
    void register_weakPassword_returns400WithFieldError() throws Exception {
        Resp r = post("/api/auth/register", credentials(uniqueEmail(), "short"), null);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body()).contains("VALIDATION_FAILED").contains("password");
    }

    @Test
    void register_invalidEmail_returns400() throws Exception {
        Resp r = post("/api/auth/register", credentials("not-an-email", PASSWORD), null);
        assertThat(r.status()).isEqualTo(400);
    }

    @Test
    void register_passwordOver72Bytes_returns400() throws Exception {
        // 40 emoji = 40 characters but 160 bytes
        String emojiPassword = "a1" + "😀".repeat(38);
        Resp r = post("/api/auth/register", credentials(uniqueEmail(), emojiPassword), null);
        assertThat(r.status()).isEqualTo(400);
    }

    // ---------- login ----------

    @Test
    void login_success_returnsBearerToken() throws Exception {
        String email = uniqueEmail();
        post("/api/auth/register", credentials(email, PASSWORD), null);
        Resp r = post("/api/auth/login", credentials(email, PASSWORD), null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).contains("\"accessToken\"").contains("\"tokenType\":\"Bearer\"")
                .contains("\"expiresIn\":604800"); // 7 days in seconds
    }

    @Test
    void login_wrongPassword_and_unknownEmail_returnTheSame401() throws Exception {
        String email = uniqueEmail();
        post("/api/auth/register", credentials(email, PASSWORD), null);

        Resp wrongPassword = post("/api/auth/login", credentials(email, "WrongPass1"), null);
        Resp unknownEmail = post("/api/auth/login", credentials(uniqueEmail(), PASSWORD), null);

        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(unknownEmail.status()).isEqualTo(401);
        assertThat(wrongPassword.body()).isEqualTo(unknownEmail.body()); // can't tell them apart
        assertThat(wrongPassword.body()).contains("INVALID_CREDENTIALS");
    }

    @Test
    void login_isCaseInsensitiveOnEmail() throws Exception {
        String email = uniqueEmail();
        post("/api/auth/register", credentials(email, PASSWORD), null);
        Resp r = post("/api/auth/login", credentials(email.toUpperCase(), PASSWORD), null);
        assertThat(r.status()).isEqualTo(200);
    }

    @Test
    void login_disabledUser_returns403_onlyWithCorrectPassword() throws Exception {
        String email = uniqueEmail();
        post("/api/auth/register", credentials(email, PASSWORD), null);
        User u = users.findByEmail(email).orElseThrow();
        u.setEnabled(false);
        users.save(u);

        assertThat(post("/api/auth/login", credentials(email, PASSWORD), null).status()).isEqualTo(403);
        // wrong password must NOT reveal that the account exists/is disabled
        assertThat(post("/api/auth/login", credentials(email, "WrongPass1"), null).status()).isEqualTo(401);
    }

    // ---------- /api/users/me ----------

    @Test
    void me_withValidToken_returnsProfile() throws Exception {
        String email = uniqueEmail();
        String token = registerAndLogin(email, PASSWORD);
        Resp r = get("/api/users/me", token);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).contains(email);
    }

    @Test
    void me_withoutToken_returns401Json() throws Exception {
        Resp r = get("/api/users/me", null);
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.body()).contains("UNAUTHORIZED");
    }

    @Test
    void me_withTamperedToken_returns401() throws Exception {
        String token = registerAndLogin(uniqueEmail(), PASSWORD);
        String tampered = token.substring(0, token.length() - 4) + "AAAA"; // corrupt the signature
        assertThat(get("/api/users/me", tampered).status()).isEqualTo(401);
    }

    @Test
    void me_withExpiredToken_returns401() throws Exception {
        String token = registerAndLogin(uniqueEmail(), PASSWORD);
        long id = Long.parseLong(subjectOf(token));
        String expired = signedToken(jwtEncoder, id, "USER", 0, Instant.now().minusSeconds(3600));
        assertThat(get("/api/users/me", expired).status()).isEqualTo(401);
    }

    @Test
    void me_withTokenSignedByWrongSecret_returns401() throws Exception {
        String token = registerAndLogin(uniqueEmail(), PASSWORD);
        long id = Long.parseLong(subjectOf(token));
        JwtEncoder attacker = new NimbusJwtEncoder(new ImmutableSecret<>(
                new SecretKeySpec("attacker-secret-attacker-secret-123456".getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        String forged = signedToken(attacker, id, "ADMIN", 0, Instant.now().plusSeconds(3600));
        assertThat(get("/api/users/me", forged).status()).isEqualTo(401);
    }

    @Test
    void me_afterUserIsBanned_returns401() throws Exception {
        String email = uniqueEmail();
        String token = registerAndLogin(email, PASSWORD);
        User u = users.findByEmail(email).orElseThrow();
        u.setEnabled(false);
        users.save(u);
        assertThat(get("/api/users/me", token).status()).isEqualTo(401);
    }

    @Test
    void me_afterTokenVersionBump_returns401() throws Exception {
        String email = uniqueEmail();
        String token = registerAndLogin(email, PASSWORD);
        User u = users.findByEmail(email).orElseThrow();
        u.setTokenVersion(u.getTokenVersion() + 1);
        users.save(u);
        assertThat(get("/api/users/me", token).status()).isEqualTo(401);
    }

    // ---------- roles ----------

    @Test
    void adminRoute_asUser_returns403_asAdmin_isAllowedThrough() throws Exception {
        String userToken = registerAndLogin(uniqueEmail(), PASSWORD);
        assertThat(get("/api/admin/users", userToken).status()).isEqualTo(403);
        assertThat(get("/api/admin/users", null).status()).isEqualTo(401);

        // The admin seeded at startup passes the role check. No admin controller exists yet,
        // so the request gets past security and ends in 404 (anything but 401/403 proves it).
        Resp login = post("/api/auth/login", credentials(ADMIN_EMAIL, ADMIN_PASSWORD), null);
        assertThat(login.status()).isEqualTo(200);
        assertThat(get("/api/admin/users", extractToken(login.body())).status()).isEqualTo(404);
    }

    @Test
    void publicRoutes_needNoToken() throws Exception {
        assertThat(get("/actuator/health", null).status()).isEqualTo(200);
    }

    // ---------- helpers ----------

    private static String subjectOf(String jwt) {
        String payload = new String(java.util.Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"sub\"\\s*:\\s*\"(\\d+)\"").matcher(payload);
        if (!m.find()) {
            throw new AssertionError("no sub in " + payload);
        }
        return m.group(1);
    }

    private static String signedToken(JwtEncoder encoder, long userId, String role, int ver, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("url-shortener")
                .issuedAt(expiresAt.minusSeconds(60))
                .expiresAt(expiresAt)
                .subject(String.valueOf(userId))
                .claim("role", role)
                .claim("ver", ver)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
