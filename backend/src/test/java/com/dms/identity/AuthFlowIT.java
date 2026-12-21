package com.dms.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "dms.auth.login-limit=5", "dms.auth.registration-limit=6"})
@Import(AuthFlowIT.TestClockConfiguration.class)
class AuthFlowIT {
    private static final String REFRESH_COOKIE = "__Host-dms-refresh";
    private static final String CSRF_COOKIE = "__Host-dms-csrf";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired TestClock clock;

    @BeforeEach
    void resetClockAndLimiter() {
        clock.advance(Duration.ZERO);
        redis.delete(List.of("dms:auth:login:127.0.0.1", "dms:auth:register:127.0.0.1"));
    }

    @Test
    void disabledAccountLosesLiveSessionAndRefreshAuthority() throws Exception {
        String email=newEmail(), password=newPassword();
        var csrf=csrf();
        register(email,password,csrf);
        var signedIn=login(email,password,csrf);
        var jwt=access(signedIn);
        assertThat(get("/me",jwt).statusCode()).isEqualTo(200);
        jdbc.sql("UPDATE dms.users SET enabled=false WHERE email=:email").param("email",email).update();
        assertThat(get("/me",jwt).statusCode()).isEqualTo(401);
        assertThat(post("/refresh",csrf,refreshCookie(signedIn),null).statusCode()).isEqualTo(401);
        assertThat(post("/login",csrf,null,credentials(email,password)).statusCode()).isEqualTo(401);
    }

    @Test
    void registrationLoginAndProtectedEndpoints() throws Exception {
        String email = newEmail();
        String password = newPassword();
        Csrf csrf = csrf();
        register(email, password, csrf);
        var login = login(email.toUpperCase(Locale.ROOT), password, csrf);
        assertAuthAudit(login, "LOGIN", "SUCCESS");
        String access = access(login);
        var me = get("/me", access);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(json.readTree(me.body()).path("email").asString()).isEqualTo(email);
        assertThat(me.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        assertThat(get("/session", access).statusCode()).isEqualTo(200);
        assertThat(get("/me", null).statusCode()).isEqualTo(401);
        assertThat(get("/session", null).statusCode()).isEqualTo(401);

        String hash = jdbc.sql("SELECT password_hash FROM dms.users WHERE email = :email")
                .param("email", email).query(String.class).single();
        assertThat(hash.startsWith("$2a$12$") && !hash.equals(password)).isTrue();
        String cookie = setCookie(login, REFRESH_COOKIE);
        assertThat(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Strict")
                && cookie.contains("Path=/") && !cookie.contains("Domain=")).isTrue();
        String value = cookiePair(cookie).substring(REFRESH_COOKIE.length() + 1);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.sql("SELECT count(*) FROM dms.refresh_tokens WHERE token_hash = :hash")
                .param("hash", digest).query(Long.class).single()).isEqualTo(1L);
        assertThat(login.body().contains(value)).isFalse();
        assertThat(jdbc.sql("SELECT has_schema_privilege(current_user, 'dms_migrations', 'USAGE')")
                .query(Boolean.class).single()).isFalse();
    }

    @Test
    void duplicateRegistrationIsIndistinguishableAndKeepsOriginalCredentials() throws Exception {
        String email = newEmail();
        String original = newPassword();
        String duplicate = newPassword();
        Csrf csrf = csrf();
        var first = register(email, original, csrf);
        var second = register(email.toUpperCase(Locale.ROOT), duplicate, csrf);
        assertThat(second.body()).isEqualTo(first.body()).isEmpty();
        assertThat(post("/login", csrf, null, credentials(email, duplicate)).statusCode()).isEqualTo(401);
        assertThat(login(email, original, csrf).statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT count(*) FROM dms.users WHERE email = :email")
                .param("email", email).query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void incorrectCredentialsAndUnknownAccountsHaveTheSameProblem() throws Exception {
        var csrf = csrf();
        String email = newEmail();
        register(email, newPassword(), csrf);
        var existing = post("/login", csrf, null, credentials(email, newPassword()));
        var unknown = post("/login", csrf, null, credentials(newEmail(), newPassword()));
        assertThat(existing.statusCode()).isEqualTo(401);
        assertThat(unknown.statusCode()).isEqualTo(401);
        assertAuthAudit(unknown, "LOGIN", "DENIED");
        assertThat(json.readTree(existing.body()).path("title"))
                .isEqualTo(json.readTree(unknown.body()).path("title"));
        assertThat(existing.headers().allValues("Set-Cookie")).isEmpty();
    }

    @Test
    void invalidAndExpiredAccessTokensAreRejected() throws Exception {
        var csrf = csrf();
        String email = newEmail(), password = newPassword();
        register(email, password, csrf);
        String access = access(login(email, password, csrf));
        int startOfSignature = access.lastIndexOf('.') + 1;
        String tampered = access.substring(0, startOfSignature) + (access.charAt(startOfSignature) == 'A' ? 'B' : 'A')
                + access.substring(startOfSignature + 1);
        assertThat(get("/me", tampered).statusCode()).isEqualTo(401);
        assertThat(get("/me", access).statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(16));
        assertThat(get("/me", access).statusCode()).isEqualTo(401);
    }

    @Test
    void refreshRotatesAndReplayRevokesOnlyTheAffectedSession() throws Exception {
        var csrf = csrf();
        String email = newEmail(), password = newPassword();
        register(email, password, csrf);
        var login = login(email, password, csrf);
        var otherSession = login(email, password, csrf);
        String original = refreshCookie(login);
        var rotated = post("/refresh", csrf, original, null);
        String replacement = refreshCookie(rotated);
        assertThat(!original.equals(replacement)).isTrue();
        assertThat(get("/me", access(rotated)).statusCode()).isEqualTo(200);

        var replay = post("/refresh", csrf, original, null);
        assertThat(replay.statusCode()).isEqualTo(401);
        assertThat(setCookie(replay, REFRESH_COOKIE).contains("Max-Age=0")).isTrue();
        assertThat(post("/refresh", csrf, replacement, null).statusCode()).isEqualTo(401);
        assertThat(get("/me", access(rotated)).statusCode()).isEqualTo(401);
        assertThat(get("/me", access(otherSession)).statusCode()).isEqualTo(200);
    }

    @Test
    void concurrentRefreshCommitsOneRotationAndThenRevokesTheSession() throws Exception {
        var csrf = csrf();
        String email = newEmail(), password = newPassword();
        register(email, password, csrf);
        String original = refreshCookie(login(email, password, csrf));
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return post("/refresh", csrf, original, null); });
            var second = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return post("/refresh", csrf, original, null); });
            var responses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(responses.stream().map(HttpResponse::statusCode).toList()).containsExactlyInAnyOrder(200, 401);
            var winner = responses.stream().filter(response -> response.statusCode() == 200).findFirst().orElseThrow();
            assertThat(get("/me", access(winner)).statusCode()).isEqualTo(401);
            assertThat(post("/refresh", csrf, refreshCookie(winner), null).statusCode()).isEqualTo(401);
        }
        assertThat(jdbc.sql("""
                SELECT s.revoke_reason FROM dms.auth_sessions s JOIN dms.users u ON u.id = s.user_id
                WHERE u.email = :email
                """).param("email", email).query(String.class).single()).isEqualTo("TOKEN_REUSE");
    }

    @Test
    void logoutRevokesRefreshAndExistingAccessAndIsIdempotent() throws Exception {
        var csrf = csrf();
        String email = newEmail(), password = newPassword();
        register(email, password, csrf);
        var login = login(email, password, csrf);
        String refresh = refreshCookie(login);
        var logout = post("/logout", csrf, refresh, null);
        assertThat(logout.statusCode()).isEqualTo(204);
        assertAuthAudit(logout, "SESSION_REVOKED_LOGOUT", "SUCCESS");
        assertThat(setCookie(logout, REFRESH_COOKIE).contains("Max-Age=0")).isTrue();
        assertThat(post("/logout", csrf, refresh, null).statusCode()).isEqualTo(204);
        assertThat(post("/refresh", csrf, refresh, null).statusCode()).isEqualTo(401);
        assertThat(get("/me", access(login)).statusCode()).isEqualTo(401);
    }

    @Test
    void csrfIsRequiredForEveryAuthenticationMutation() throws Exception {
        for (String path : List.of("/register", "/login", "/refresh", "/logout", "/verification/request", "/verification/confirm", "/password/request", "/password/reset")) {
            assertThat(post(path, null, null, null).statusCode()).isEqualTo(403);
        }
        var csrf = csrf();
        assertThat(post("/login", new Csrf(csrf.cookie(), "invalid"), null,
                credentials(newEmail(), newPassword())).statusCode()).isEqualTo(403);
    }

    @Test
    void rejectedLoginsAreThrottledByRedis() throws Exception {
        var csrf = csrf();
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(post("/login", csrf, null, credentials(newEmail(), newPassword())).statusCode()).isEqualTo(401);
        }
        var limited = post("/login", csrf, null, credentials(newEmail(), newPassword()));
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
    }

    @Test
    void excessivePasswordBytesAndMalformedJsonAreRejected() throws Exception {
        var csrf = csrf();
        assertThat(post("/register", csrf, null, credentials(newEmail(), "\u00e9".repeat(37))).statusCode()).isEqualTo(400);
        assertThat(post("/register", csrf, null, "{").statusCode()).isEqualTo(400);
    }

    @Test
    void linksRequireMatchingPurposeExpiryAndSingleConsumption() throws Exception {
        var csrf=csrf();
        String email=newEmail(), password=newPassword();
        assertThat(post("/register",csrf,null,credentials(email,password)).statusCode()).isEqualTo(204);
        assertThat(post("/login",csrf,null,credentials(email,password)).statusCode()).isEqualTo(401);
        String token=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(newPassword().getBytes(StandardCharsets.US_ASCII)));
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        jdbc.sql("""
                UPDATE dms.account_links SET token_hash=:hash, deliver_after=NULL, expires_at=now()-interval '1 minute'
                WHERE user_id=(SELECT id FROM dms.users WHERE email=:email) AND purpose='VERIFY'
                """).param("hash",hash).param("email",email).update();
        String body=json.writeValueAsString(Map.of("token",token,"password",password));
        assertThat(post("/verification/confirm",csrf,null,body).statusCode()).isEqualTo(400);
        jdbc.sql("UPDATE dms.account_links SET expires_at=now()+interval '1 minute' WHERE token_hash=:hash")
                .param("hash",hash).update();
        assertThat(post("/password/reset",csrf,null,body).statusCode()).isEqualTo(400);
        try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(() -> post("/verification/confirm",csrf,null,body).statusCode());
            var b=pool.submit(() -> post("/verification/confirm",csrf,null,body).statusCode());
            assertThat(List.of(a.get(),b.get())).containsExactlyInAnyOrder(204,400);
        }
        assertThat(login(email,password,csrf).statusCode()).isEqualTo(200);
        for (String address:List.of(email,newEmail())) {
            assertThat(post("/password/request",csrf,null,json.writeValueAsString(Map.of("email",address))).statusCode()).isEqualTo(204);
        }
    }

    private Csrf csrf() throws Exception {
        var response = get("/csrf", null);
        assertThat(response.statusCode()).isEqualTo(200);
        return new Csrf(cookiePair(setCookie(response, CSRF_COOKIE)), json.readTree(response.body()).path("token").asString());
    }

    private HttpResponse<String> register(String email, String password, Csrf csrf) throws Exception {
        var response = post("/register", csrf, null, credentials(email, password));
        jdbc.sql("UPDATE dms.users SET email_verified_at=now() WHERE email=lower(:email)").param("email",email).update();
        assertThat(response.statusCode()).isEqualTo(204);
        return response;
    }

    private HttpResponse<String> login(String email, String password, Csrf csrf) throws Exception {
        var response = post("/login", csrf, null, credentials(email, password));
        assertThat(response.statusCode()).isEqualTo(200);
        return response;
    }

    private String credentials(String email, String password) {
        return json.writeValueAsString(Map.of("email", email, "password", password));
    }

    private String access(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body()).path("accessToken").asString();
    }

    private HttpResponse<String> get(String path, String access) throws Exception {
        var request = request(path).GET();
        if (access != null) request.header("Authorization", "Bearer " + access);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Csrf csrf, String refresh, String body) throws Exception {
        var request = request(path);
        if (csrf != null) {
            request.header("X-CSRF-TOKEN", csrf.token());
            request.header("Cookie", csrf.cookie() + (refresh == null ? "" : "; " + refresh));
        }
        if (body != null) request.header("Content-Type", "application/json");
        return client.send(request.POST(body == null ? HttpRequest.BodyPublishers.noBody() :
                HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth" + path))
                .timeout(Duration.ofSeconds(12));
    }

    private static String refreshCookie(HttpResponse<?> response) {
        return cookiePair(setCookie(response, REFRESH_COOKIE));
    }

    private static String setCookie(HttpResponse<?> response, String name) {
        return response.headers().allValues("Set-Cookie").stream().filter(value -> value.startsWith(name + "="))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + name + " cookie"));
    }

    private static String cookiePair(String cookie) { return cookie.split(";", 2)[0]; }
    private void assertAuthAudit(HttpResponse<?> response, String action, String outcome) throws Exception {
        UUID request = UUID.fromString(response.headers().firstValue("X-Request-Id").orElseThrow());
        // Error responses may reach the client before the response filter finishes.
        for (int i = 0; i < 100; i++) {
            int count = jdbc.sql("""
                    SELECT count(*) FROM dms.organization_events
                    WHERE organization_id IS NULL AND request_id=:request AND action=:action
                    AND outcome=:outcome AND (actor_id IS NULL)=:anonymous
                    """).param("request",request).param("action",action).param("outcome",outcome)
                    .param("anonymous",outcome.equals("DENIED")).query(Integer.class).single();
            if (count == 1) return;
            Thread.sleep(20);
        }
        throw new AssertionError("Missing correlated " + action + " event");
    }

    private static String newEmail() { return UUID.randomUUID() + "@example.test"; }
    private static String newPassword() { return UUID.randomUUID().toString(); }

    private record Csrf(String cookie, String token) { }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfiguration {
        @Bean @Primary TestClock testClock() { return new TestClock(); }
    }

    static class TestClock extends Clock {
        private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
        void advance(Duration duration) { offset.set(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.offset(Clock.system(zone), offset.get()); }
        @Override public Instant instant() { return Instant.now().plus(offset.get()); }
    }
}
