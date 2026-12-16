package com.dms.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dms.document.application.StorageService;
import com.dms.document.application.StorageSettings;
import com.dms.document.infrastructure.LocalStorageService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spring.servlet.multipart.max-file-size=2MB",
        "dms.storage.max-upload-size=2MB", "dms.storage.cleanup-interval=PT0.3S"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocumentFlowIT {
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired StorageSettings settings;
    @Autowired ObjectProvider<S3Client> s3;
    @Autowired List<StorageService> providers;
    @MockitoSpyBean LocalStorageService local;

    @BeforeAll
    void ensurePrivateTestBucket() {
        var service = s3.getIfAvailable();
        if (service == null) return;
        try {
            service.headBucket(request -> request.bucket(settings.s3Bucket()));
        } catch (S3Exception ex) {
            if (ex.statusCode() != 404) throw ex;
            service.createBucket(request -> request.bucket(settings.s3Bucket()));
        }
    }

    @BeforeEach
    void resetAuthRateLimits() {
        redis.delete(List.of("dms:auth:login:127.0.0.1", "dms:auth:register:127.0.0.1"));
    }

    @Test
    void streamsIntegrityAndPreservesOriginalNameThroughMoves() throws Exception {
        var owner = account();
        String org = organization(owner);
        String path = org + "/documents";
        String folder = folder(owner, org, null, "Quarterly");
        byte[] bytes = "Sprint 3 text fidelity\n".repeat(55_000).getBytes(StandardCharsets.UTF_8);
        var file = upload(owner, path, "figures.txt", "image/png", bytes, 201);
        String item = path + "/" + file.path("id").asString();
        assertThat(file.path("contentType").asString()).isEqualTo("text/plain");
        assertThat(file.path("sizeBytes").asLong()).isEqualTo(bytes.length);
        assertThat(file.path("sha256").asString()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        var object = located(file);
        assertThat(object.provider()).isEqualTo(settings.defaultProvider());
        assertThat(provider(object).exists(object.key())).isTrue();
        if (s3.getIfAvailable() != null && object.provider() == StorageService.Provider.S3) {
            var direct = HttpRequest.newBuilder(URI.create(settings.s3Endpoint() + "/" + settings.s3Bucket() + "/" + object.key())).GET().build();
            assertThat(client.send(direct, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        }
        var rename = jsonCall("PUT", item + "/name", owner, Map.of("name", "résumé.txt"), 200);
        assertThat(rename.path("originalFilename").asString()).isEqualTo("figures.txt");
        assertThat(rename.toString()).doesNotContain("storageKey", "storageProvider").doesNotContain(object.key().toString());
        jsonCall("PUT", item + "/folder", owner, Map.of("folderId", folder), 200);
        assertThat(jsonCall("GET", path, owner, null, 200).path("items").size()).isZero();
        assertThat(jsonCall("GET", path + "?q=SUM", owner, null, 200).path("items").size()).isEqualTo(1);
        assertThat(jsonCall("GET", path + "?folder=" + folder, owner, null, 200).path("items").size()).isEqualTo(1);
        jsonCall("DELETE", org + "/folders/" + folder, owner, null, 409);

        var content = send("GET", item + "/content", owner, null, null);
        assertThat(content.statusCode()).isEqualTo(200);
        assertThat(content.body()).isEqualTo(bytes);
        assertThat(content.headers().firstValue("Content-Disposition")).hasValueSatisfying(value ->
                assertThat(value).startsWith("attachment").contains("filename*="));
        assertThat(content.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(content.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        jsonCall("DELETE", item, owner, null, 204);
        jsonCall("GET", item + "/content", owner, null, 404);
        assertThat(provider(object).exists(object.key())).isTrue();
        jsonCall("DELETE", org + "/folders/" + folder, owner, null, 204);
    }

    @Test
    void folderMovesRejectCyclesAndPreserveOwnerScopedBreadcrumbs() throws Exception {
        var owner = account();
        String org = organization(owner);
        String parent = folder(owner, org, null, "Parent");
        String child = folder(owner, org, parent, "Child");
        String peer = folder(owner, org, null, "Peer");
        jsonCall("PUT", org + "/folders/" + parent + "/parent", owner, Map.of("folderId", child), 409);
        jsonCall("PUT", org + "/folders/" + parent + "/parent", owner, Map.of("folderId", parent), 409);
        jsonCall("DELETE", org + "/folders/" + parent, owner, null, 409);
        jsonCall("PUT", org + "/folders/" + child + "/name", owner, Map.of("name", "Renamed"), 200);
        jsonCall("PUT", org + "/folders/" + child + "/parent", owner, Map.of("folderId", peer), 200);
        var crumbs = jsonCall("GET", org + "/folders/breadcrumbs?folder=" + child, owner, null, 200);
        assertThat(crumbs.get(0).path("name").asString()).isEqualTo("Peer");
        assertThat(crumbs.get(1).path("name").asString()).isEqualTo("Renamed");
        jsonCall("PUT", org + "/folders/" + child + "/parent", owner, Collections.singletonMap("folderId", null), 200);
        assertThat(jsonCall("GET", org + "/folders?limit=1", owner, null, 200).path("nextOffset").asInt()).isEqualTo(1);
        jsonCall("DELETE", org + "/folders/" + parent, owner, null, 204);
        jsonCall("GET", org + "/folders/breadcrumbs?folder=" + parent, owner, null, 404);
    }

    @Test
    void deniesOtherOrganizationsAndEvenOwnersOfTheSameOrganization() throws Exception {
        var author = account();
        var orgOwner = account();
        var outsider = account();
        String org = organization(orgOwner);
        String token = jsonCall("POST", org + "/invitations", orgOwner, Map.of("email", author.email()), 201).path("token").asString();
        jsonCall("POST", "/api/v1/organizations/invitations/accept", author, Map.of("token", token), 200);
        String folder = folder(author, org, null, "private folder");
        var file = upload(author, org + "/documents?folder=" + folder, "private.txt", "text/plain",
                "secret contents".getBytes(StandardCharsets.UTF_8), 201);
        String id = file.path("id").asString();
        String item = org + "/documents/" + id;
        jsonCall("GET", item, orgOwner, null, 404);
        jsonCall("GET", item + "/content", orgOwner, null, 404);
        jsonCall("GET", item + "/content", outsider, null, 404);
        jsonCall("PUT", item + "/name", orgOwner, Map.of("name", "new.txt"), 404);
        jsonCall("DELETE", item, orgOwner, null, 404);
        jsonCall("GET", org + "/folders?folder=" + folder, orgOwner, null, 404);
        assertThat(jsonCall("GET", org + "/documents?q=private", orgOwner, null, 200).path("items").size()).isZero();
        String otherOrg = organization(author);
        jsonCall("GET", otherOrg + "/documents/" + id, author, null, 404);
        jsonCall("PUT", item + "/folder", author, Map.of("folderId", folder(author, otherOrg, null, "Other")), 404);
        jsonCall("DELETE", org + "/members/" + author.id(), orgOwner, null, 204);
        jsonCall("GET", item + "/content", author, null, 404);
    }

    @Test
    void rejectsInvalidFilenamesTypesAndSizeAndPaginatesSearch() throws Exception {
        var owner = account();
        String path = organization(owner) + "/documents";
        byte[] fake = "not a PNG".getBytes(StandardCharsets.UTF_8);
        upload(owner, path, "../escape.txt", "text/plain", fake, 400);
        upload(owner, path, "fake.png", "image/png", fake, 415);
        upload(owner, path, "script.html", "text/plain", fake, 415);
        upload(owner, path, "binary.txt", "text/plain", new byte[]{(byte) 0xff, 0}, 415);
        upload(owner, path, "empty.txt", "text/plain", new byte[0], 400);
        upload(owner, path, "large.txt", "text/plain", new byte[2 * 1024 * 1024 + 1], 413);
        assertThat(jsonCall("GET", path, owner, null, 200).path("items").size()).isZero();
        upload(owner, path, "alpha.txt", "text/plain", fake, 201);
        upload(owner, path, "beta.txt", "text/plain", fake, 201);
        var page = jsonCall("GET", path + "?q=.txt&sort=NAME&limit=1", owner, null, 200);
        assertThat(page.path("items").get(0).path("filename").asString()).isEqualTo("alpha.txt");
        int offset = page.path("nextOffset").asInt();
        var next = jsonCall("GET", path + "?q=.txt&sort=NAME&limit=1&offset=" + offset, owner, null, 200);
        assertThat(next.path("items").get(0).path("filename").asString()).isEqualTo("beta.txt");
    }

    @Test
    void missingAndFailedStorageDoesNotExposeFilesAndCleanupCanRetry() throws Exception {
        var owner = account();
        String org = organization(owner);
        String path = org + "/documents";
        byte[] bytes = "store failure".getBytes(StandardCharsets.UTF_8);
        if (settings.defaultProvider() == StorageService.Provider.LOCAL) {
            doAnswer(call -> {
                call.callRealMethod();
                throw new StorageService.Unavailable(new IOException("simulated failure after bytes landed"));
            }).when(local).store(any(UUID.class), any(Path.class), anyString());
            upload(owner, path, "orphan.txt", "text/plain", bytes, 503);
            assertThat(jsonCall("GET", path, owner, null, 200).path("items").size()).isZero();
            var key = jdbc.sql("""
                    SELECT storage_key FROM dms.documents WHERE organization_id = :org AND status = 'DELETING'
                    """).param("org", orgId(org)).query(UUID.class).single();
            assertThat(local.exists(key)).isTrue();
            doThrow(new StorageService.Unavailable(new IOException("simulated delete failure"))).doCallRealMethod()
                    .when(local).delete(key);
            forceCleanup(org);
            waitFor(() -> jdbc.sql("""
                    SELECT cleanup_after > CURRENT_TIMESTAMP + interval '1 minute'
                    FROM dms.documents WHERE organization_id = :org
                    """).param("org", orgId(org)).query(Boolean.class).single());
            assertThat(local.exists(key)).isTrue();
            forceCleanup(org);
            waitFor(() -> !local.exists(key));
        } else {
            var file = upload(owner, path, "missing.txt", "text/plain", bytes, 201);
            var object = located(file);
            provider(object).delete(object.key());
            jsonCall("GET", path + "/" + file.path("id").asString() + "/content", owner, null, 503);
            jsonCall("DELETE", path + "/" + file.path("id").asString(), owner, null, 204);
        }
    }

    @Test
    void persistedProviderControlsDownloadEvenWhenDifferentFromTheDefault() throws Exception {
        var owner = account();
        String org = organization(owner);
        String path = org + "/documents";
        byte[] bytes = "provider routing".getBytes(StandardCharsets.UTF_8);
        var file = upload(owner, path, "routing.txt", "text/plain", bytes, 201);
        var old = located(file);
        var alternate = providers.stream().filter(provider -> provider.provider() != old.provider()).findFirst();
        if (alternate.isEmpty()) {
            assertThat(provider(old).exists(old.key())).isTrue();
            return;
        }
        Path staging = Files.createTempFile("dms-routing-test-", ".txt");
        try {
            Files.write(staging, bytes);
            alternate.get().store(old.key(), staging, "text/plain");
            provider(old).delete(old.key());
            jdbc.sql("UPDATE dms.documents SET storage_provider = :provider WHERE organization_id = :org AND id = :id")
                    .param("provider", alternate.get().provider().name()).param("org", orgId(org))
                    .param("id", UUID.fromString(file.path("id").asString())).update();
        } finally {
            Files.deleteIfExists(staging);
        }
        String item = path + "/" + file.path("id").asString();
        assertThat(send("GET", item + "/content", owner, null, null).body()).isEqualTo(bytes);
        jsonCall("DELETE", item, owner, null, 204);
        assertThat(alternate.get().exists(old.key())).isTrue();
    }

    @Test
    void sharingHistoryReplayAndArchiveHonorTheDocumentBoundary() throws Exception {
        var owner = account();
        var reader = account();
        var outsider = account();
        String org = organization(owner);
        String token = jsonCall("POST", org+"/invitations",owner,Map.of("email",reader.email()),201).path("token").asString();
        jsonCall("POST","/api/v1/organizations/invitations/accept",reader,Map.of("token",token),200);
        String folder = folder(owner,org,null,"Private folder");
        byte[] first = "first".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second".getBytes(StandardCharsets.UTF_8);
        String document = upload(owner,org+"/documents?folder="+folder,"report.txt","text/plain",first,201).path("id").asString();
        String path = org+"/documents/"+document;
        String grant = path+"/grants/"+reader.id();
        String versions = path+"/versions";
        jsonCall("GET",versions,reader,null,404);
        jsonCall("PUT",path+"/grants/"+outsider.id(),owner,Map.of("permission","EDIT"),404);
        jsonCall("PUT",grant,owner,Map.of("permission","READ"),204);
        var visible = jsonCall("GET",org+"/documents?q=rep&limit=1",reader,null,200).path("items").get(0);
        assertThat(visible.path("folderId").isNull()).isTrue();
        assertThat(visible.path("permission").asString()).isEqualTo("READ");
        jsonCall("GET",versions,reader,null,200);
        upload(reader,versions,"update.txt","text/plain",second,404);
        jsonCall("PUT",grant,reader,Map.of("permission","EDIT"),404);
        jsonCall("PUT",path+"/name",reader,Map.of("name","x.txt"),404);
        jsonCall("DELETE",path,reader,null,404);
        jsonCall("PUT",grant,owner,Map.of("permission","EDIT"),204);
        UUID key = UUID.randomUUID();
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(() -> upload(reader,versions,"update.txt","text/plain",second,201,key));
            var b=pool.submit(() -> upload(reader,versions,"update.txt","text/plain",second,201,key));
            assertThat(a.get().path("id").asString()).isEqualTo(b.get().path("id").asString());
            var c=pool.submit(() -> upload(owner,versions,"third.txt","text/plain",first,201));
            var e=pool.submit(() -> upload(reader,versions,"fourth.txt","text/plain",second,201));
            assertThat(List.of(c.get().path("versionNumber").asInt(),e.get().path("versionNumber").asInt()))
                    .containsExactlyInAnyOrder(3,4);
        }
        upload(reader,versions,"update.txt","text/plain",first,409,key);
        var history=jsonCall("GET",versions+"?limit=2",reader,null,200);
        assertThat(history.path("items").get(0).path("versionNumber").asInt()).isEqualTo(4);
        assertThat(history.path("nextOffset").asInt()).isEqualTo(2);
        String original=versions+"/"+document+"/content";
        assertThat(send("GET",original,reader,null,null).body()).isEqualTo(first);
        jsonCall("DELETE",grant,owner,null,204);
        jsonCall("GET",original,reader,null,404);
        jsonCall("GET",versions,reader,null,404);
        assertThat(jsonCall("GET",org+"/documents?q=rep",reader,null,200).path("items").size()).isZero();
        jsonCall("PUT",grant,owner,Map.of("permission","READ"),204);
        jsonCall("DELETE",org+"/members/"+reader.id(),owner,null,204);
        jsonCall("GET",path,reader,null,404);
        jsonCall("DELETE",path,owner,null,204);
        jsonCall("GET",original,owner,null,404);
        jsonCall("GET",versions,owner,null,404);
        jsonCall("GET",path+"/grants",owner,null,404);
    }

    private void forceCleanup(String org) {
        jdbc.sql("UPDATE dms.documents SET cleanup_after = CURRENT_TIMESTAMP WHERE organization_id = :org")
                .param("org", orgId(org)).update();
    }

    private static void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 60 && !done.getAsBoolean(); i++) Thread.sleep(100);
        assertThat(done.getAsBoolean()).isTrue();
    }

    private StorageService provider(Located object) {
        return providers.stream().filter(provider -> provider.provider() == object.provider()).findFirst().orElseThrow();
    }

    private Located located(JsonNode file) {
        return jdbc.sql("SELECT storage_provider AS provider, storage_key AS key FROM dms.documents WHERE id = :id")
                .param("id", UUID.fromString(file.path("id").asString())).query(Located.class).single();
    }

    private Account account() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        var csrf = send("GET", "/api/v1/auth/csrf", null, null, null);
        var anon = new Account(null, email, null, csrf.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                json.readTree(csrf.body()).path("token").asString());
        var body = Map.of("email", email, "password", UUID.randomUUID().toString());
        jsonCall("POST", "/api/v1/auth/register", anon, body, 204);
        jdbc.sql("UPDATE dms.users SET email_verified_at=now() WHERE email=lower(:email)").param("email",email).update();
        String access = jsonCall("POST", "/api/v1/auth/login", anon, body, 200).path("accessToken").asString();
        var authorized = new Account(null, email, access, null, null);
        String id = jsonCall("GET", "/api/v1/auth/me", authorized, null, 200).path("id").asString();
        return new Account(id, email, access, null, null);
    }

    private String organization(Account account) throws Exception {
        return "/api/v1/organizations/" + jsonCall("POST", "/api/v1/organizations", account,
                Map.of("name", "Private files"), 201).path("id").asString();
    }

    private String folder(Account owner, String org, String parent, String name) throws Exception {
        var body = new java.util.HashMap<String, String>();
        body.put("name", name);
        body.put("parentId", parent);
        return jsonCall("POST", org + "/folders", owner, body, 201).path("id").asString();
    }

    private JsonNode upload(Account owner, String path, String filename, String mime, byte[] bytes, int status) throws Exception {
        return upload(owner,path,filename,mime,bytes,status,UUID.randomUUID());
    }

    private JsonNode upload(Account owner, String path, String filename, String mime, byte[] bytes, int status, UUID key) throws Exception {
        String boundary = UUID.randomUUID().toString();
        var body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename
                + "\"\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(bytes);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var result = send("POST", path, owner, body.toByteArray(), "multipart/form-data; boundary=" + boundary, key);
        assertThat(result.statusCode()).as("upload %s", filename).isEqualTo(status);
        return json.readTree(result.body());
    }

    private JsonNode jsonCall(String method, String path, Account account, Object body, int status) throws Exception {
        var response = send(method, path, account, body == null ? null : json.writeValueAsBytes(body), "application/json");
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(status);
        return response.body().length == 0 ? null : json.readTree(response.body());
    }

    private HttpResponse<byte[]> send(String method, String path, Account account, byte[] bytes, String contentType) throws Exception {
        return send(method,path,account,bytes,contentType,null);
    }

    private HttpResponse<byte[]> send(String method,String path,Account account,byte[] bytes,String contentType,UUID key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20));
        if (key!=null) request.header("Idempotency-Key",key.toString());
        if (account != null && account.access() != null) request.header("Authorization", "Bearer " + account.access());
        if (account != null && account.csrf() != null) request.header("X-CSRF-TOKEN", account.csrf()).header("Cookie", account.cookie());
        if (bytes != null) request.header("Content-Type", contentType);
        return client.send(request.method(method, bytes == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(bytes)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static UUID orgId(String path) { return UUID.fromString(path.substring(path.lastIndexOf('/') + 1)); }

    private record Account(String id, String email, String access, String cookie, String csrf) {
        @Override public String toString() { return "Account[redacted]"; }
    }

    private record Located(StorageService.Provider provider, UUID key) { }
}
