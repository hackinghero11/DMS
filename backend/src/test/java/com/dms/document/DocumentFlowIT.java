package com.dms.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
        "dms.storage.max-upload-size=2MB", "dms.storage.cleanup-interval=PT0.3S", "dms.storage.maintenance-interval=PT0.25S"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocumentFlowIT {
    private final HttpClient client = HttpClient.newHttpClient();

    private static final String MANAGEMENT = UUID.randomUUID().toString();

    @org.springframework.test.context.DynamicPropertySource
    static void management(org.springframework.test.context.DynamicPropertyRegistry properties) {
        properties.add("DMS_MANAGEMENT_TOKEN", () -> MANAGEMENT);
    }

    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @MockitoSpyBean StringRedisTemplate redis;
    @MockitoSpyBean StorageSettings settings;
    @Autowired ObjectProvider<S3Client> s3;
    @Autowired List<StorageService> providers;
    @MockitoSpyBean LocalStorageService local;
    @MockitoSpyBean org.springframework.security.crypto.password.PasswordEncoder passwords;
    @MockitoSpyBean com.dms.document.application.UploadScanner scanner;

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
    void releaseRejectsInvalidSearchInputs() throws Exception {
        var owner=account();
        String docs=organization(owner)+"/documents";
        for (String param : List.of("tag=a%00b","q=a%00b","owner=a%00b","fileType=a%00b",
                "modifiedTo=%2B999999999-12-31","limit=101","offset=-1","sort=UNKNOWN")) {
            jsonCall("GET",docs+"?"+param,owner,null,400);
        }
    }

    @Test
    void releaseRevocationSurvivesConcurrentReadsAndDuplicateHistory() throws Exception {
        var owner=account();
        String org=organization(owner);
        var reader=join(owner,org);
        var outsider=account();
        String foreign=organization(outsider);
        String original=file(owner,org,null,"internal.txt");
        String independent=file(reader,org,null,"personal.txt");
        var version=upload(owner,original+"/versions","next.txt","text/plain","confidential".getBytes(),201);
        String history=original+"/versions/"+version.path("id").asString()+"/content";
        String grant=original+"/permissions/USER/"+reader.id();
        grant(owner,grant,204,"READ");
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var read=pool.submit(()->send("GET",history,reader,null,null));
            jsonCall("DELETE",grant,owner,null,204);
            assertThat(read.get().statusCode()).isIn(200,404);
        }
        jsonCall("GET",history,reader,null,404);
        jsonCall("GET",history.replace(org,foreign),outsider,null,404);
        jsonCall("GET",original,reader,null,404);
        assertThat(send("GET",independent+"/content",reader,null,null).body()).isEqualTo("confidential".getBytes());
        assertThat(jsonCall("GET",org+"/documents?q=internal&limit=1",reader,null,200).path("items").size()).isZero();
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
        var current = settings.defaultProvider();
        var alternate = providers.stream().filter(provider -> provider.provider() != current).findFirst();
        // Write using the other provider and switch back, without editing persisted metadata.
        if (alternate.isPresent()) doReturn(alternate.get().provider()).when(settings).defaultProvider();
        var file = upload(owner, path, "routing.txt", "text/plain", bytes, 201);
        doReturn(current).when(settings).defaultProvider();
        var old = located(file);
        assertThat(provider(old).exists(old.key())).isTrue();
        if (alternate.isPresent()) assertThat(old.provider()).isNotEqualTo(current);
        String item = path + "/" + file.path("id").asString();
        assertThat(send("GET", item + "/content", owner, null, null).body()).isEqualTo(bytes);
        jsonCall("DELETE", item, owner, null, 204);
        assertThat(provider(old).exists(old.key())).isTrue();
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

    private Account join(Account owner, String org) throws Exception {
        var member = account();
        String token = jsonCall("POST", org + "/invitations", owner, Map.of("email", member.email()), 201).path("token").asString();
        jsonCall("POST", "/api/v1/organizations/invitations/accept", member, Map.of("token", token), 200);
        return member;
    }

    private String file(Account owner, String org, String parent, String name) throws Exception {
        String path = org + "/documents";
        var item = upload(owner, path + (parent == null ? "" : "?folder=" + parent),
                name, "text/plain", "confidential".getBytes(StandardCharsets.UTF_8), 201);
        return path + "/" + item.path("id").asString();
    }

    private void grant(Account actor, String assignment, int status, String... permissions) throws Exception {
        jsonCall("PUT", assignment, actor, Map.of("permissions", permissions), status);
    }

    @Test
    void hiddenRowsCannotBeProbedByAdminsThroughPagingSearchVersionsOrMutations() throws Exception {
        var owner = account();
        String org = organization(owner);
        var admin = join(owner, org);
        jsonCall("PUT", org + "/members/" + admin.id() + "/role", owner, Map.of("role","ADMIN"), 204);
        String hidden = folder(owner, org, null, "A classified");
        String visible = folder(owner, org, hidden, "B public");
        String privateFolder = org + "/folders/" + hidden;
        String path = file(owner, org, hidden, "alpha.txt");
        String version = jsonCall("GET", path + "/versions", owner, null, 200).path("items").get(0).path("id").asString();
        String shared = file(owner, org, hidden, "omega.txt");
        grant(owner, shared + "/permissions/USER/" + admin.id(), 204, "READ");
        grant(owner, org + "/folders/" + visible + "/permissions/USER/" + admin.id(), 204, "READ");
        for (var probe : List.of(path, path + "/content", path + "/versions", path + "/versions/" + version,
                path + "/versions/" + version + "/content", path + "/permissions", shared + "/permissions",
                shared + "/versions/" + version + "/content", privateFolder, privateFolder + "/permissions",
                org + "/folders?folder=" + hidden, org + "/documents?folder=" + hidden,
                org + "/folders/breadcrumbs?folder=" + hidden)) {
            var denied = jsonCall("GET", probe, admin, null, 404);
            assertThat(denied.toString()).doesNotContain(hidden, "classified", "alpha.txt", version);
        }
        jsonCall("DELETE", privateFolder, admin, null, 404);
        jsonCall("PUT", privateFolder + "/name", admin, Map.of("name","new"), 404);
        jsonCall("PUT", privateFolder + "/parent", admin, Map.of("folderId",visible), 404);
        jsonCall("PUT", shared + "/name", admin, Map.of("name","new.txt"), 404);
        jsonCall("DELETE", shared, admin, null, 404);
        grant(admin, shared + "/permissions/USER/" + admin.id(), 404, "MANAGE_PERMISSIONS");
        grant(admin, privateFolder + "/permissions/ORGANIZATION/" + orgId(org), 404, "READ");
        for (var suffix : List.of("/folders?shared=true", "/documents?shared=true", "/documents?q=txt&sort=SIZE",
                "/documents?q=txt&sort=NEWEST", "/documents?q=txt&sort=NAME")) {
            var page = jsonCall("GET", org + suffix + "&limit=1", admin, null, 200);
            assertThat(page.path("items").size()).isOne();
            assertThat(page.path("nextOffset").isNull()).isTrue();
            assertThat(page.toString()).doesNotContain(hidden, "classified", "alpha.txt", "rights", "storageKey");
            assertThat(jsonCall("GET",org + suffix + "&offset=1",admin,null,200).path("items").size()).isZero();
        }
        assertThat(jsonCall("GET",org + "/documents?q=alpha",admin,null,200).path("items").size()).isZero();
        var crumbs = jsonCall("GET",org + "/folders/breadcrumbs?folder=" + visible,admin,null,200);
        assertThat(crumbs.size()).isOne();
        assertThat(crumbs.toString()).doesNotContain(hidden,"classified");
        assertThat(crumbs.get(0).path("parentId").isNull()).isTrue();
        assertThat(jsonCall("GET",shared,admin,null,200).path("folderId").isNull()).isTrue();
    }

    @Test
    void subtreeMovesRecalculateInheritedRightsAndPreserveOnlyDirectShares() throws Exception {
        var owner = account();
        String org = organization(owner);
        var writer = join(owner, org);
        String root = folder(owner, org, null, "Shared");
        String hidden = folder(owner, org, null, "Secret");
        String child = folder(owner, org, root, "Child");
        String nested = org + "/folders/" + child;
        String path = file(owner, org, child, "inherited.txt");
        String assignment = org + "/folders/" + root + "/permissions/USER/" + writer.id();
        grant(owner, assignment, 204, "WRITE","SHARE");
        var meta = jsonCall("GET",path,writer,null,200);
        assertThat(meta.path("permissions").toString()).contains("READ","WRITE").doesNotContain("SHARE");
        assertThat(meta.path("owned").asBoolean()).isFalse();
        jsonCall("GET",nested + "/permissions",writer,null,404);
        jsonCall("PUT",nested + "/name",writer,Map.of("name","Edited"),200);
        jsonCall("PUT",path + "/name",writer,Map.of("name","edited.txt"),200);
        jsonCall("PUT",path + "/folder",writer,Map.of("folderId",root),404);
        jsonCall("PUT",nested + "/parent",writer,Map.of("folderId",root),404);
        String personal = file(writer,org,null,"personal.txt");
        jsonCall("PUT",personal + "/folder",writer,Map.of("folderId",root),404);
        String added = file(writer,org,child,"new.txt");
        assertThat(jsonCall("GET",added,owner,null,200).path("owned").asBoolean()).isTrue();
        jsonCall("POST",org + "/folders",writer,Map.of("parentId",child,"name","Probe"),404);
        String empty = folder(owner,org,child,"Nested");
        jsonCall("DELETE",org + "/folders/" + empty,writer,null,404);
        grant(owner, assignment, 204, "WRITE","DELETE");
        jsonCall("DELETE",org + "/folders/" + empty,writer,null,204);
        jsonCall("DELETE",nested,writer,null,409);
        jsonCall("DELETE",added,writer,null,204);
        jsonCall("PUT",nested + "/parent",owner,Map.of("folderId",hidden),200);
        jsonCall("GET",path + "/content",writer,null,404);
        jsonCall("GET",nested,writer,null,404);
        grant(owner,path + "/permissions/USER/" + writer.id(),204,"READ");
        jsonCall("PUT",path + "/folder",owner,Map.of("folderId",root),200);
        jsonCall("PUT",path + "/name",writer,Map.of("name","moved.txt"),200);
        jsonCall("PUT",path + "/folder",owner,Map.of("folderId",hidden),200);
        jsonCall("PUT",path + "/name",writer,Map.of("name","denied.txt"),404);
        assertThat(jsonCall("GET",path,writer,null,200).path("folderId").isNull()).isTrue();
        jsonCall("DELETE",path + "/permissions/USER/" + writer.id(),owner,null,204);
        jsonCall("GET",path,writer,null,404);
    }

    @Test
    void groupAndTenantMembershipAreLiveAndNeverCrossOrganizations() throws Exception {
        var owner = account();
        String org = organization(owner);
        var member = join(owner, org);
        String second = organization(owner);
        String dep = org + "/departments/" + jsonCall("POST",org + "/departments",owner,Map.of("name","Finance"),201).path("id").asString();
        String team = dep + "/teams/" + jsonCall("POST",dep + "/teams",owner,Map.of("name","Risk"),201).path("id").asString();
        String root = folder(owner,org,null,"Reports");
        String path = file(owner,org,root,"report.txt");
        String acl = org + "/folders/" + root + "/permissions/";
        String other = file(owner,second,null,"other.txt");
        String otherAcl = other + "/permissions/";
        grant(owner,otherAcl + "TEAM/" + orgId(team),404,"READ");
        grant(owner,otherAcl + "DEPARTMENT/" + orgId(dep),404,"READ");
        grant(owner,otherAcl + "ORGANIZATION/" + orgId(org),404,"READ");
        grant(owner,otherAcl + "USER/" + member.id(),404,"READ");
        grant(owner,acl.replace(org,second) + "ORGANIZATION/" + orgId(second),404,"READ");
        jsonCall("GET",path.replace(org,second) + "/content",owner,null,404);
        grant(owner,acl + "TEAM/" + orgId(team),400,"SHARE");
        grant(owner,acl + "TEAM/" + orgId(team),204,"WRITE");
        grant(owner,acl + "DEPARTMENT/" + orgId(dep),204,"READ");
        jsonCall("GET",path,member,null,404);
        String assignment = "/members/" + member.id();
        jsonCall("PUT",dep + "/members/" + owner.id(),owner,Map.of("active",true),403);
        jsonCall("PUT",dep + assignment,owner,Map.of("active",true),204);
        jsonCall("GET",path,member,null,200);
        jsonCall("PUT",path + "/name",member,Map.of("name","fail.txt"),404);
        jsonCall("PUT",team + assignment,owner,Map.of("active",true),204);
        jsonCall("PUT",path + "/name",member,Map.of("name","ok.txt"),200);
        jsonCall("PUT",team + assignment,owner,Map.of("active",false),204);
        jsonCall("PUT",path + "/name",member,Map.of("name","fail.txt"),404);
        jsonCall("GET",path,member,null,200);
        jsonCall("PUT",team + assignment,owner,Map.of("active",true),204);
        jsonCall("PUT",dep + assignment,owner,Map.of("active",false),204);
        jsonCall("GET",path + "/content",member,null,404);
        grant(owner,acl + "ORGANIZATION/" + orgId(org),204,"READ");
        assertThat(send("GET",path + "/content",member,null,null).statusCode()).isEqualTo(200);
        jsonCall("GET",other,member,null,404);
        var events = jdbc.sql("""
                SELECT action FROM dms.organization_events WHERE organization_id=:org AND actor_id=:actor AND subject_id=:file
                """).param("org",orgId(org)).param("actor",UUID.fromString(member.id())).param("file",orgId(path))
                .query(String.class).list();
        assertThat(events).containsExactlyInAnyOrder("DOCUMENT_RENAMED","DOWNLOAD_AUTHORIZED");
        var grants = jsonCall("GET",org + "/folders/" + root + "/permissions",owner,null,200);
        assertThat(grants.path("items").size()).isEqualTo(3);
        assertThat(grants.toString()).contains("Finance","Risk","ORGANIZATION");
        jsonCall("DELETE",org + assignment,owner,null,204);
        jsonCall("GET",path,member,null,404);
    }

    @Test
    void delegatesCannotLaunderInheritedRightsOrReplaceAnotherGrant() throws Exception {
        var owner = account();
        String org = organization(owner);
        var delegate = join(owner,org);
        var reader = join(owner,org);
        var peer = join(owner,org);
        String root = folder(owner,org,null,"Shared");
        String path = file(owner,org,root,"memo.txt");
        String acl = path + "/permissions";
        String direct = acl + "/USER/" + delegate.id();
        String target = acl + "/USER/" + reader.id();
        String protectedGrant = acl + "/USER/" + peer.id();
        grant(owner,direct,204,"SHARE");
        grant(owner,protectedGrant,204,"READ");
        grant(delegate,target,404,"WRITE");
        grant(delegate,target,404,"SHARE");
        grant(delegate,target,204,"READ");
        grant(delegate,protectedGrant,404,"READ");
        jsonCall("DELETE",protectedGrant,delegate,null,404);
        grant(delegate,acl + "/ORGANIZATION/" + orgId(org),404,"READ");
        jsonCall("GET",path,reader,null,200);
        var grants = jsonCall("GET",acl,delegate,null,200);
        assertThat(grants.path("items").size()).isEqualTo(3);
        assertThat(grants.toString()).contains("\"editable\":true","\"editable\":false").doesNotContain("issuerId");
        grant(owner,direct,204,"MANAGE_PERMISSIONS","WRITE");
        jsonCall("GET",path,reader,null,404);
        grant(owner,org + "/folders/" + root + "/permissions/USER/" + delegate.id(),204,"DELETE");
        grant(delegate,target,404,"DELETE");
        grant(delegate,target,404,"MANAGE_PERMISSIONS");
        grant(delegate,target,204,"WRITE");
        jsonCall("PUT",path + "/name",reader,Map.of("name","authorized.txt"),200);
        grant(delegate,target,204,"READ");
        jsonCall("PUT",path + "/name",reader,Map.of("name","blocked.txt"),404);
        jsonCall("DELETE",org + "/members/" + delegate.id(),owner,null,204);
        jsonCall("GET",path + "/content",reader,null,404);
        jsonCall("GET",path,peer,null,200);
    }

    @Test
    void concurrentRevocationAndDelegationNeverLeaveOrphanAuthority() throws Exception {
        var owner = account();
        String org = organization(owner);
        var delegate = join(owner,org);
        var reader = join(owner,org);
        String path = file(owner,org,null,"race.txt");
        String direct = path + "/permissions/USER/" + delegate.id();
        String target = path + "/permissions/USER/" + reader.id();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 3; round++) {
                grant(owner,direct,204,"SHARE");
                var start = new java.util.concurrent.CyclicBarrier(2);
                var revoke = pool.submit(() -> {
                    start.await();
                    return send("DELETE",direct,owner,null,null).statusCode();
                });
                var issue = pool.submit(() -> {
                    start.await();
                    return send("PUT",target,delegate,json.writeValueAsBytes(Map.of("permissions",List.of("READ"))),
                            "application/json").statusCode();
                });
                assertThat(revoke.get()).isEqualTo(204);
                assertThat(issue.get()).isIn(204,404);
                jsonCall("GET",path + "/content",reader,null,404);
                assertThat(jsonCall("GET",path + "/permissions",owner,null,200).path("items").size()).isZero();
            }
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM dms.organization_events
                    WHERE organization_id=:org AND actor_id=:actor AND subject_id=:file AND action='DOCUMENT_GRANT_REVOKED'
                    """).param("org",orgId(org)).param("actor",UUID.fromString(owner.id())).param("file",orgId(path))
                    .query(Integer.class).single()).isEqualTo(3);
        }
    }

    @Test
    void governanceRestrictsSharingSearchAndDowngrades() throws Exception {
        var owner = account();
        String org = organization(owner);
        var peer = join(owner,org);
        var other = join(owner,org);
        String doc = file(owner,org,null,"plan.txt");
        String governance = doc+"/governance";
        String everyone = doc+"/permissions/ORGANIZATION/"+orgId(org);
        String user = doc+"/permissions/USER/"+peer.id();
        var restricted = Map.of("classification","RESTRICTED","tags",List.of("Finance","board","BOARD"));
        jsonCall("PUT",governance,owner,Map.of("classification","PUBLIC","tags",List.of()),200);
        jsonCall("GET",doc,peer,null,404);
        jsonCall("GET",doc,null,null,401);
        grant(owner,everyone,204,"READ");
        grant(owner,user,204,"WRITE");
        jsonCall("PUT",governance,peer,restricted,404);
        jsonCall("PUT",governance,owner,Map.of("classification","CONFIDENTIAL","tags",List.of("Finance")),200);
        jsonCall("GET",doc,peer,null,200);
        jsonCall("GET",doc,other,null,404);
        assertThat(jsonCall("GET",doc+"/permissions",owner,null,200).path("delegable").toString())
                .contains("READ","WRITE","DELETE").doesNotContain("SHARE","MANAGE_PERMISSIONS");
        grant(owner,everyone,409,"READ");
        grant(owner,user,409,"SHARE");
        String privateFolder = folder(owner,org,null,"Plans");
        jsonCall("PUT",doc+"/folder",owner,Map.of("folderId",privateFolder),409);
        var saved = jsonCall("PUT",governance,owner,restricted,200);
        assertThat(saved.path("tags").size()).isEqualTo(2);
        assertThat(jsonCall("GET",doc+"/permissions",owner,null,200).path("delegable").size()).isZero();
        jsonCall("GET",doc+"/content",peer,null,404);
        jsonCall("PUT",governance,peer,Map.of("classification","PUBLIC","tags",List.of()),404);
        grant(owner,user,409,"READ");
        String query = org+"/documents?q=plan&tag=Finance&owner="+owner.email()+"&classification=RESTRICTED"
                +"&fileType=text/plain&createdFrom=2020-01-01&modifiedTo=2100-01-01&limit=1";
        var matches = jsonCall("GET",query,owner,null,200);
        assertThat(matches.path("items").size()).isOne();
        assertThat(matches.toString()).doesNotContain("tagText","ownerEmail","storageKey");
        assertThat(jsonCall("GET",query.replace("Finance","unrelated"),owner,null,200).path("items").size()).isZero();
        var hidden = jsonCall("GET",query,peer,null,200);
        assertThat(hidden.path("items").size()).isZero();
        assertThat(hidden.path("nextOffset").isNull()).isTrue();
        jsonCall("GET",org+"/documents?modifiedFrom=2025-01-01&modifiedTo=2024-01-01",owner,null,400);
        jsonCall("PUT",governance,owner,Map.of("classification","PUBLIC","tags",List.of("<invalid>")),400);
        jsonCall("PUT",governance,owner,Map.of("classification","INTERNAL","tags",List.of()),200);
        jsonCall("GET",doc,peer,null,404);
        jsonCall("PUT",doc+"/folder",owner,Map.of("folderId",privateFolder),200);
        jsonCall("PUT",governance,owner,restricted,409);
    }

    @Test
    void auditIsAppendOnlyAndFiltersPrivateObjectsBeforePagingAndExport() throws Exception {
        var owner = account();
        String org = organization(owner);
        var author = join(owner,org);
        String secret = file(author,org,null,"secret.txt");
        String visible = file(owner,org,null,"visible.txt");
        String audit = org+"/audit";
        jsonCall("GET",audit,author,null,403);
        jsonCall("GET",audit+"?export=true",author,null,403);
        jsonCall("GET",audit,account(),null,404);
        jsonCall("PUT",org+"/members/"+author.id()+"/role",owner,Map.of("role","ADMIN"),204);
        jsonCall("GET",audit+"?export=true",author,null,403);
        assertThat(jsonCall("GET",audit+"?action=ROLE_CHANGED",owner,null,200).toString()).contains(author.id());
        var denied = send("GET",secret+"/content",owner,null,null);
        assertThat(denied.statusCode()).isEqualTo(404);
        assertThat(denied.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        String correlation = denied.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(json.readTree(denied.body()).path("requestId").asString()).isEqualTo(correlation);
        var page = jsonCall("GET",audit+"?action=DOCUMENT_UPLOADED&limit=1",owner,null,200);
        assertThat(page.path("items").size()).isOne();
        assertThat(page.path("nextOffset").isNull()).isTrue();
        assertThat(page.toString()).contains(orgId(visible).toString());
        var download = send("GET",audit+"?export=true",owner,null,null);
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).contains("attachment");
        assertThat(new String(download.body(),StandardCharsets.UTF_8)).contains(correlation,"DOWNLOAD_ATTEMPT")
                .doesNotContain(orgId(secret).toString(),"secret.txt","visible.txt",owner.access());
        assertThat(jsonCall("GET",audit+"?outcome=DENIED&actor="+owner.id(),owner,null,200).toString()).contains(correlation);
        assertThat(jdbc.sql("SELECT has_table_privilege(current_user,'dms.organization_events','UPDATE')").query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM dms.organization_events WHERE actor_id=:id AND action='LOGIN' AND request_id IS NOT NULL")
                .param("id",UUID.fromString(author.id())).query(Integer.class).single()).isOne();
    }

    @Test
    void throttleAndQuarantinePreventPublication() throws Exception {
        var owner = account();
        String org = organization(owner);
        doReturn(true).when(scanner).requireClean(any());
        String path = file(owner,org,null,"safe.txt");
        assertThat(jsonCall("GET",org+"/audit?action=DOCUMENT_SCAN_CLEAN",owner,null,200).path("items").size()).isOne();
        redis.opsForValue().set("dms:auth:download:"+owner.id(),"120",Duration.ofMinutes(1));
        jsonCall("GET",path+"/content",owner,null,429);
        doThrow(new com.dms.document.application.DocumentModels.Rejected(
                com.dms.document.application.DocumentModels.Failure.BLOCKED)).when(scanner).requireClean(any());
        upload(owner,org+"/documents","blocked.txt","text/plain","example".getBytes(),422);
        upload(owner,path+"/versions","blocked.txt","text/plain","example".getBytes(),422);
        assertThat(jsonCall("GET",org+"/documents?q=blocked",owner,null,200).path("items").size()).isZero();
        assertThat(jsonCall("GET",path+"/versions",owner,null,200).path("items").size()).isOne();
        redis.opsForValue().set("dms:auth:upload:"+owner.id(),"60",Duration.ofMinutes(1));
        upload(owner,org+"/documents","limited.txt","text/plain","example".getBytes(),429);
    }

    @Test
    void restoresImmutableRevisionsAndRecoversOnlyToPrivateRoot() throws Exception {
        var owner=account();
        String org=organization(owner);
        var member=join(owner,org);
        String folder=folder(owner,org,null,"Before");
        String path=file(owner,org,folder,"history.txt");
        String versions=path+"/versions";
        String id=orgId(path).toString();
        String trash=org+"/trash/"+id;
        String restore=versions+"/"+id+"/restore";
        String assignment=path+"/permissions/USER/"+member.id();
        grant(owner,assignment,204,"READ");
        var second=upload(owner,versions,"second.txt","text/plain","revision two".getBytes(),201);
        jsonCall("POST",restore,member,null,404);
        var third=jsonCall("POST",restore,owner,null,201);
        assertThat(third.path("versionNumber").asInt()).isEqualTo(3);
        assertThat(third.path("id").asString()).isNotEqualTo(id);
        assertThat(third.path("sha256").asString()).isEqualTo(
                jsonCall("GET",versions+"/"+id,owner,null,200).path("sha256").asString());
        assertThat(send("GET",path+"/content",member,null,null).body()).isEqualTo("confidential".getBytes());
        assertThat(send("GET",versions+"/"+second.path("id").asString()+"/content",member,null,null).body())
                .isEqualTo("revision two".getBytes());
        assertThat(jsonCall("GET",org+"/activity",member,null,200).toString()).contains("DOCUMENT_VERSION_RESTORED");
        jsonCall("DELETE",path,owner,null,204);
        jsonCall("DELETE",org+"/folders/"+folder,owner,null,204);
        assertThat(jsonCall("GET",org+"/trash",member,null,200).path("items").size()).isZero();
        assertThat(jsonCall("GET",org+"/trash",owner,null,200).toString()).contains("history.txt","purgeAt");
        assertThat(jsonCall("GET",org+"/documents?q=history",owner,null,200).path("items").size()).isZero();
        jsonCall("POST",trash+"/restore",member,null,404);
        jsonCall("GET",versions+"/"+id+"/content",owner,null,404);
        var recovered=jsonCall("POST",trash+"/restore",owner,null,200);
        assertThat(recovered.path("folderId").isNull()).isTrue();
        jsonCall("GET",path,member,null,404);
        assertThat(jsonCall("GET",org+"/activity?limit=1",member,null,200).path("items").size()).isZero();
        assertThat(jsonCall("GET",versions,owner,null,200).path("items").size()).isEqualTo(3);
        jsonCall("DELETE",path,owner,null,204);
        jsonCall("DELETE",trash,owner,null,400);
        assertThat(purge(member,trash)).isEqualTo(404);
        assertThat(purge(owner,trash)).isEqualTo(202);
        jsonCall("POST",trash+"/restore",owner,null,404);
        waitFor(()->jdbc.sql("SELECT count(*) FROM dms.documents WHERE organization_id=:org AND status='DELETED' AND filename='[deleted]'")
                .param("org",orgId(org)).query(Integer.class).single()==2);
    }

    @Test
    void reviewOldTrashConfirmationCannotPurgeNewArchive() throws Exception {
        var owner=account();
        String org=organization(owner);
        String doc=file(owner,org,null,"first.txt");
        String trash=org+"/trash/"+orgId(doc);
        jsonCall("DELETE",doc,owner,null,204);
        String first=jsonCall("GET",org+"/trash",owner,null,200).path("items").get(0).path("archivedAt").asString();
        jsonCall("POST",trash+"/restore",owner,null,200);
        upload(owner,doc+"/versions","next.txt","text/plain","new".getBytes(),201);
        jsonCall("DELETE",doc,owner,null,204);
        String second=jsonCall("GET",org+"/trash",owner,null,200).path("items").get(0).path("archivedAt").asString();
        assertThat(second).isNotEqualTo(first);
        var stale=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+trash+"/restore"))
                .header("Authorization","Bearer "+owner.access()).header("X-Archived-At",first)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        assertThat(client.send(stale,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
        assertThat(purge(owner,trash,first)).isEqualTo(404);
        assertThat(purge(owner,trash,second)).isEqualTo(202);
    }

    private int purge(Account actor, String path) throws Exception {
        return purge(actor,path,null);
    }

    private int purge(Account actor, String path, String archivedAt) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Authorization","Bearer "+actor.access()).header("X-Confirm-Purge",orgId(path).toString()).DELETE();
        if (archivedAt != null) request.header("X-Archived-At",archivedAt);
        return client.send(request.build(),HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void reviewRestoreRejectsDamagedOrMissingHistory() throws Exception {
        var owner=account();
        String org=organization(owner);
        String doc=file(owner,org,null,"history.txt");
        var original=jsonCall("GET",doc,owner,null,200);
        var object=located(original);
        String versions=doc+"/versions";
        String restore=versions+"/"+orgId(doc)+"/restore";
        upload(owner,versions,"good.txt","text/plain","good".getBytes(),201);
        var link=jsonCall("POST",doc+"/links",owner,Map.of("expiresAt",java.time.Instant.now().plusSeconds(600).toString()),201);

        // Simulate bit rot at the storage boundary without changing the recorded checksum.
        provider(object).delete(object.key());
        var damaged=Files.createTempFile("review-", ".txt");
        try {
            Files.write(damaged,new byte[original.path("sizeBytes").asInt()]);
            provider(object).store(object.key(),damaged,"text/plain");
            jsonCall("POST",restore,owner,null,503);
        } finally {
            Files.deleteIfExists(damaged);
            provider(object).delete(object.key());
        }
        jsonCall("POST",restore,owner,null,503);
        assertThat(jsonCall("GET",versions,owner,null,200).path("items").size()).isEqualTo(2);
        assertThat(send("GET",doc+"/content",owner,null,null).body()).isEqualTo("good".getBytes());
        jsonCall("POST","/api/v1/shares/inspect",owner,Map.of("token",link.path("token").asString()),200);
        assertThat(jsonCall("GET",org+"/activity",owner,null,200).toString()).doesNotContain("DOCUMENT_VERSION_RESTORED");
    }

    @Test
    void reviewRestoreChecksBudgetAndReauthorizesBeforePublication() throws Exception {
        var owner=account();
        String org=organization(owner);
        var writer=join(owner,org);
        String doc=file(owner,org,null,"before.txt");
        String restore=doc+"/versions/"+orgId(doc)+"/restore";
        String rights=doc+"/permissions/USER/"+writer.id();
        grant(owner,rights,204,"WRITE");
        redis.opsForValue().set("dms:auth:upload:"+owner.id(),"60",Duration.ofMinutes(1));
        jsonCall("POST",restore,owner,null,429);
        if (settings.defaultProvider() == StorageService.Provider.LOCAL) {
            var object=located(jsonCall("GET",doc,owner,null,200));
            doAnswer(call -> {
                jsonCall("DELETE",rights,owner,null,204);
                return call.callRealMethod();
            }).when(local).open(object.key());
        } else {
            jsonCall("DELETE",rights,owner,null,204);
        }
        jsonCall("POST",restore,writer,null,404);
        assertThat(jsonCall("GET",doc+"/versions",owner,null,200).path("items").size()).isOne();
    }

    @Test
    void reviewLegacyGrantCannotEraseRestrictions() throws Exception {
        var owner=account();
        String org=organization(owner);
        var reader=join(owner,org);
        String doc=file(owner,org,null,"policy.txt");
        String modern=doc+"/permissions/USER/"+reader.id();
        String legacy=doc+"/grants/"+reader.id();
        jsonCall("PUT",modern,owner,Map.of("permissions",List.of("READ"),"allowDownload",false),204);
        jsonCall("PUT",legacy,owner,Map.of("permission","READ"),409);
        jsonCall("GET",doc+"/content",reader,null,404);
        jsonCall("DELETE",legacy,owner,null,204);
        String future=java.time.Instant.now().plusSeconds(3600).toString();
        jsonCall("PUT",modern,owner,Map.of("permissions",List.of("READ"),"expiresAt",future),204);
        jsonCall("PUT",legacy,owner,Map.of("permission","EDIT"),409);
        assertThat(jsonCall("GET",doc+"/permissions",owner,null,200).path("items").get(0).path("expiresAt").isTextual()).isTrue();
        jsonCall("DELETE",legacy,owner,null,204);
        jsonCall("PUT",legacy,owner,Map.of("permission","READ"),204);
    }

    @Test
    void reviewNoLinkToConcurrentReplacement() throws Exception {
        var owner=account();
        String org=organization(owner);
        String doc=file(owner,org,null,"initial.txt");
        String initial=jsonCall("GET",doc,owner,null,200).path("modifiedAt").asString();
        String password=UUID.randomUUID().toString();
        doAnswer(call -> {
            upload(owner,doc+"/versions","other.txt","text/plain","replacement".getBytes(),201);
            return call.callRealMethod();
        }).when(passwords).encode(password);
        jsonCall("POST",doc+"/links",owner,Map.of("password",password,"allowDownload",true,
                "expiresAt",java.time.Instant.now().plusSeconds(600).toString()),409);
        assertThat(jsonCall("GET",doc+"/versions",owner,null,200).path("items").size()).isEqualTo(2);
        jsonCall("POST",doc+"/links",owner,Map.of("expectedModifiedAt",initial,
                "expiresAt",java.time.Instant.now().plusSeconds(600).toString()),409);
        assertThat(jsonCall("GET",doc+"/links",owner,null,200).path("items").size()).isZero();
    }

    @Test
    void reviewRuntimeCannotRewriteHistory() {
        assertThat(jdbc.sql("SELECT has_table_privilege(current_user,'dms.document_versions','UPDATE')")
                .query(Boolean.class).single()).isFalse();
    }

    @Test
    void unavailableVolumeRejectsNewWritesWithoutReservingBytes() throws Exception {
        var owner = account();
        String org = organization(owner);
        doReturn(StorageService.Provider.LOCAL).when(settings).defaultProvider();
        var unavailable = mock(Path.class);
        doReturn(mock(java.io.File.class)).when(unavailable).toFile();
        doReturn(unavailable).when(settings).localDirectory();
        assertThat(meters.get("folio.storage.usable.bytes").gauge().value()).isZero();
        upload(owner, org + "/documents", "full.txt", "text/plain", "data".getBytes(), 503);
        assertThat(jdbc.sql("SELECT count(*) FROM dms.documents WHERE organization_id=:id")
                .param("id", UUID.fromString(org.substring(org.lastIndexOf('/') + 1))).query(Long.class).single()).isZero();
    }

    @Test
    void sharedVersionIsChargedOnceToItsRootEvenWhenReplayedAtCapacity() throws Exception {
        var owner = account();
        String org = organization(owner);
        var editor = join(owner, org);
        String doc = file(owner, org, null, "original.txt");
        String grantPath = doc + "/permissions/USER/" + editor.id();
        grant(owner, grantPath, 204, "WRITE");
        jdbc.sql("UPDATE dms.organizations SET storage_quota_bytes=16 WHERE id=:org")
                .param("org", orgId(org)).update();
        UUID key = UUID.randomUUID();
        String versions = doc + "/versions";
        var first = upload(editor, versions, "edit.txt", "text/plain", "data".getBytes(), 201, key);
        var replay = upload(editor, versions, "edit.txt", "text/plain", "data".getBytes(), 201, key);
        assertThat(replay.path("id").asString()).isEqualTo(first.path("id").asString());
        upload(editor, versions, "edit.txt", "text/plain", "data".getBytes(), 507);
        assertThat(jsonCall("GET", org + "/storage", owner, null, 200).path("ownedBytes").asLong()).isEqualTo(16);
        assertThat(jsonCall("GET", org + "/storage", editor, null, 200).path("ownedBytes").asLong()).isZero();
        jsonCall("DELETE", grantPath, owner, null, 204);
        upload(editor, versions, "edit.txt", "text/plain", "data".getBytes(), 404, key);
        file(owner, organization(owner), null, "independent.txt");
    }

    @Test
    void concurrentReservationsCannotOverrunQuota() throws Exception {
        var owner=account();
        String org=organization(owner);
        jdbc.sql("UPDATE dms.organizations SET storage_quota_bytes=4 WHERE id=:org")
                .param("org",orgId(org)).update();
        var start=new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> sendFile=()->{
            start.await(5,TimeUnit.SECONDS);
            return postFile(owner,org+"/documents","test.txt","text/plain","data".getBytes(),UUID.randomUUID()).statusCode();
        };
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var one=pool.submit(sendFile);
            var two=pool.submit(sendFile);
            assertThat(List.of(one.get(),two.get())).containsExactlyInAnyOrder(201,507);
        }
    }

    @Test
    void quotaCountsArchivedVersionsOnceAndIsolatesPersonalTotals() throws Exception {
        var owner=account();
        String org=organization(owner);
        var peer=join(owner,org);
        jdbc.sql("UPDATE dms.organizations SET storage_quota_bytes=24 WHERE id=:org")
                .param("org",orgId(org)).update();
        String doc=file(owner,org,null,"budget.txt");
        upload(owner,doc+"/versions","second.txt","text/plain","confidential".getBytes(),201);
        jsonCall("POST",doc+"/versions/"+orgId(doc)+"/restore",owner,null,201);
        jsonCall("DELETE",doc,owner,null,204);
        assertThat(jsonCall("GET",org+"/storage",owner,null,200).path("ownedBytes").asLong()).isEqualTo(24);
        assertThat(jsonCall("GET",org+"/storage",peer,null,200).path("ownedBytes").asLong()).isZero();
        jsonCall("GET",org+"/storage",account(),null,404);
        upload(peer,org+"/documents","blocked.txt","text/plain","a".getBytes(),507);
        assertThat(purge(owner,org+"/trash/"+orgId(doc))).isEqualTo(202);
        waitFor(()->jdbc.sql("SELECT count(*) FROM dms.documents WHERE organization_id=:org AND status<>'DELETED'")
                .param("org",orgId(org)).query(Integer.class).single()==0);
        file(peer,org,null,"released.txt");
    }

    @Test
    void sprint7PhysicalIdentityCannotRewriteTwoPublishedPayloads() throws Exception {
        var owner=account();
        String org=organization(owner);
        var a=jsonCall("GET",file(owner,org,null,"one.txt"),owner,null,200);
        var b=jsonCall("GET",file(owner,org,null,"two.txt"),owner,null,200);
        waitFor(()->located(a).equals(located(b)));
        var common=located(a);
        assertThatThrownBy(()->jdbc.sql("""
                UPDATE dms.stored_content SET size_bytes=size_bytes+1
                WHERE organization_id=:org AND object_key=:key
                """).param("org",orgId(org)).param("key",common.key()).update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM dms.documents WHERE organization_id=:org AND size_bytes=12")
                .param("org",orgId(org)).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void sprint7RedisWaitDoesNotBlockMembershipRevocation() throws Exception {
        var owner=account();
        String org=organization(owner);
        var peer=join(owner,org);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        doAnswer(call->{
            entered.countDown();
            if (!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for test");
            return call.callRealMethod();
        }).when(redis).opsForValue();
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var read=pool.submit(()->send("GET",org+"/sharing-policy",peer,null,null));
            try {
                assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
                jdbc.sql("SELECT id FROM dms.organizations WHERE id=:org FOR UPDATE NOWAIT")
                        .param("org",orgId(org)).query(UUID.class).single();
                jsonCall("DELETE",org+"/members/"+peer.id(),owner,null,204);
            } finally {
                release.countDown();
            }
            assertThat(read.get().statusCode()).isEqualTo(404);
        }
    }

    @Test
    void sprint7PolicyChangedDuringCacheHitUsesFreshValue() throws Exception {
        var owner=account();
        String org=organization(owner);
        String policy=org+"/sharing-policy";
        assertThat(jsonCall("GET",policy,owner,null,200).path("externalSharing").asBoolean()).isFalse();
        doAnswer(call->{
            jsonCall("PUT",policy,owner,Map.of("externalSharing",true),204);
            return call.callRealMethod();
        }).doCallRealMethod().when(redis).opsForValue();
        assertThat(jsonCall("GET",policy,owner,null,200).path("externalSharing").asBoolean()).isTrue();
    }

    @Test
    void sprint7StorageReadDoesNotLockPendingPurge() throws Exception {
        if (settings.defaultProvider()!=StorageService.Provider.LOCAL) return;
        var owner=account();
        String org=organization(owner);
        String source=file(owner,org,null,"canonical.txt");
        var first=located(jsonCall("GET",source,owner,null,200));
        waitFor(()->jdbc.sql("SELECT state FROM dms.stored_content WHERE organization_id=:org AND object_key=:key")
                .param("org",orgId(org)).param("key",first.key()).query(String.class).single().equals("CANONICAL"));
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        doAnswer(call->{
            entered.countDown();
            if (!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for test");
            return call.callRealMethod();
        }).when(local).open(first.key());
        String pending=file(owner,org,null,"duplicate.txt");
        var other=located(jsonCall("GET",pending,owner,null,200));
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            jdbc.sql("SELECT id FROM dms.documents WHERE organization_id=:org AND id=:id FOR UPDATE NOWAIT")
                    .param("org",orgId(org)).param("id",orgId(pending)).query(UUID.class).single();
            jdbc.sql("SELECT object_key FROM dms.stored_content WHERE organization_id=:org FOR UPDATE NOWAIT")
                    .param("org",orgId(org)).query(UUID.class).list();
            jsonCall("DELETE",pending,owner,null,204);
            assertThat(purge(owner,org+"/trash/"+orgId(pending))).isEqualTo(202);
        } finally {
            release.countDown();
        }
        waitFor(()->!local.exists(other.key()));
        assertThat(refs(org,first)).isOne();
        assertThat(send("GET",source+"/content",owner,null,null).body()).isEqualTo("confidential".getBytes());
    }

    @Test
    void simultaneousIdenticalUploadsShareOnlyPhysicalContentWithinTenant() throws Exception {
        var owner=account();
        String org=organization(owner);
        var peer=join(owner,org);
        String a,b;
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first=pool.submit(()->file(owner,org,null,"first.txt"));
            var second=pool.submit(()->file(peer,org,null,"second.txt"));
            a=first.get();
            b=second.get();
        }
        jsonCall("GET",a,peer,null,404);
        jsonCall("GET",b,owner,null,404);
        var initial=jsonCall("GET",a,owner,null,200);
        var other=jsonCall("GET",b,peer,null,200);
        assertThat(initial.toString()).doesNotContain("contentKey","refs","duplicate","storage");
        assertThat(initial.path("id").asString()).isNotEqualTo(other.path("id").asString());
        waitFor(()->located(initial).equals(located(other)));
        var common=located(other);
        var separate=file(owner,organization(owner),null,"third.txt");
        assertThat(located(jsonCall("GET",separate,owner,null,200))).isNotEqualTo(common);
        var next=upload(peer,b+"/versions","revision.txt","text/plain","confidential".getBytes(),201);
        jsonCall("POST",b+"/versions/"+orgId(b)+"/restore",peer,null,201);
        waitFor(()->refs(org,common)==3);
        jsonCall("DELETE",a,owner,null,204);
        assertThat(purge(owner,org+"/trash/"+orgId(a))).isEqualTo(202);
        waitFor(()->refs(org,common)==2);
        assertThat(provider(common).exists(common.key())).isTrue();
        assertThat(send("GET",b+"/content",peer,null,null).body()).isEqualTo("confidential".getBytes());
        assertThat(send("GET",b+"/versions/"+next.path("id").asString()+"/content",peer,null,null).body())
                .isEqualTo("confidential".getBytes());
        jsonCall("DELETE",b,peer,null,204);
        assertThat(purge(peer,org+"/trash/"+orgId(b))).isEqualTo(202);
        waitFor(()->refs(org,common)==0 && !provider(common).exists(common.key()));
        assertThat(send("GET",separate+"/content",owner,null,null).body()).isEqualTo("confidential".getBytes());
    }

    private long refs(String org, Located object) {
        return jdbc.sql("SELECT refs FROM dms.stored_content WHERE organization_id=:org AND object_key=:key")
                .param("org",orgId(org)).param("key",object.key()).query(Long.class).single();
    }

    @Test
    void failedCanonicalVerificationKeepsIndependentHealthyBytes() throws Exception {
        var owner=account();
        String org=organization(owner);
        var first=located(jsonCall("GET",file(owner,org,null,"first.txt"),owner,null,200));
        waitFor(()->jdbc.sql("SELECT state FROM dms.stored_content WHERE organization_id=:org AND object_key=:key")
                .param("org",orgId(org)).param("key",first.key()).query(String.class).single().equals("CANONICAL"));
        provider(first).delete(first.key());
        var retries=meters.counter("folio.jobs.retry","job","compact");
        double before=retries.count();
        var second=file(owner,org,null,"second.txt");
        waitFor(()->retries.count()>before);
        waitFor(()->jdbc.sql("SELECT count(*) FROM dms.stored_content WHERE organization_id=:org AND state='PENDING' AND due_at>now()")
                .param("org",orgId(org)).query(Integer.class).single()==1);
        assertThat(send("GET",second+"/content",owner,null,null).body()).isEqualTo("confidential".getBytes());
        assertThat(refs(org,first)).isOne();
        // The independent, healthy copy must become canonical after the damaged
        // reference is purged and the retry deadline arrives.
        var original=jdbc.sql("SELECT id FROM dms.documents WHERE organization_id=:org AND content_key=:key")
                .param("org",orgId(org)).param("key",first.key()).query(UUID.class).single();
        jsonCall("DELETE",org+"/documents/"+original,owner,null,204);
        assertThat(purge(owner,org+"/trash/"+original)).isEqualTo(202);
        waitFor(()->refs(org,first)==0);
        jdbc.sql("UPDATE dms.stored_content SET due_at=now() WHERE organization_id=:org AND state='PENDING'")
                .param("org",orgId(org)).update();
        waitFor(()->jdbc.sql("SELECT count(*) FROM dms.stored_content WHERE organization_id=:org AND state='CANONICAL'")
                .param("org",orgId(org)).query(Integer.class).single()==1);
        assertThat(send("GET",second+"/content",owner,null,null).body()).isEqualTo("confidential".getBytes());
    }

    @Test
    void displayCacheInvalidatedOnTenantMutationsAndNeverGrantsAccess() throws Exception {
        var owner=account();
        String org=organization(owner);
        var peer=join(owner,org);
        String policy=org+"/sharing-policy";
        var hits=meters.counter("folio.cache.requests","result","hit");
        var misses=meters.counter("folio.cache.requests","result","miss");
        double before=hits.count();
        jsonCall("GET",policy,owner,null,200);
        jsonCall("GET",policy,owner,null,200);
        assertThat(hits.count()).isEqualTo(before+1);
        double start=misses.count();
        var doc=file(owner,org,null,"private.txt");
        jsonCall("GET",policy,owner,null,200);
        grant(owner,doc+"/permissions/USER/"+peer.id(),204,"READ");
        jsonCall("GET",policy,owner,null,200);
        jsonCall("PUT",doc+"/governance",owner,Map.of("classification","PUBLIC","tags",List.of()),200);
        jsonCall("GET",policy,owner,null,200);
        jsonCall("PUT",doc+"/name",owner,Map.of("name","new.txt"),200);
        jsonCall("GET",policy,owner,null,200);
        jsonCall("DELETE",doc,owner,null,204);
        jsonCall("GET",policy,owner,null,200);
        jsonCall("GET",policy,peer,null,200);
        jsonCall("DELETE",org+"/members/"+peer.id(),owner,null,204);
        jsonCall("GET",policy,peer,null,404);
        jsonCall("GET",policy,owner,null,200);
        assertThat(misses.count()).isEqualTo(start+7);
        jsonCall("PUT",policy,owner,Map.of("externalSharing",true),204);
        assertThat(jsonCall("GET",policy,owner,null,200).path("externalSharing").asBoolean()).isTrue();
        assertThat(jsonCall("GET",organization(owner)+"/sharing-policy",owner,null,200)
                .path("externalSharing").asBoolean()).isFalse();
    }

    @Test
    void unavailableRedisFallsBackForDisplayOnlyAndBlocksTransfers() throws Exception {
        var owner=account();
        String org=organization(owner);
        var outsider=account();
        var doc=file(owner,org,null,"private.txt");
        var policy=org+"/sharing-policy";
        jsonCall("PUT",policy,owner,Map.of("externalSharing",true),204);
        var failure=new org.springframework.dao.DataAccessResourceFailureException("simulated outage");
        doThrow(failure).when(redis).opsForValue();
        assertThat(jsonCall("GET",policy,owner,null,200).path("externalSharing").asBoolean()).isTrue();
        jsonCall("GET",policy,outsider,null,404);
        doThrow(failure).when(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                any(List.class),any(Object[].class));
        jsonCall("GET",doc+"/content",owner,null,503);
    }

    @Test
    void actuatorRequiresSeparateOperatorCredential() throws Exception {
        var user=account();
        for (String path : List.of("/actuator/health","/actuator/metrics")) {
            assertThat(send("GET",path,null,null,null).statusCode()).isIn(401,403);
            assertThat(send("GET",path,user,null,null).statusCode()).isIn(401,403);
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                    .header("X-Management-Token",MANAGEMENT).GET().build();
            var response=client.send(request,HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).doesNotContain("password","storage_key","accessToken");
            if (path.endsWith("health")) assertThat(response.body()).contains("UP").doesNotContain("components");
        }
    }

    @Test
    void retentionDeletesOnlyDueObjects() throws Exception {
        var owner=account();
        String org=organization(owner);
        String path=file(owner,org,null,"due.txt");
        Located object=located(jsonCall("GET",path,owner,null,200));
        String keep=org+"/documents/"+upload(owner,org+"/documents","keep.txt","text/plain",
                "different".getBytes(),201).path("id").asString();
        jsonCall("DELETE",path,owner,null,204);
        jsonCall("DELETE",keep,owner,null,204);
        jdbc.sql("UPDATE dms.documents SET purge_at=now()-interval '1 minute' WHERE id=:id AND organization_id=:org")
                .param("org",orgId(org)).param("id",orgId(path)).update();
        jsonCall("POST",org+"/trash/"+orgId(path)+"/restore",owner,null,404);
        waitFor(()->!provider(object).exists(object.key()));
        assertThat(jsonCall("GET",org+"/trash",owner,null,200).path("items").size()).isOne();
        jsonCall("POST",org+"/trash/"+orgId(keep)+"/restore",owner,null,200);
    }

    @Test
    void timedGrantsLimitDownloadsAndDelegationThroughInheritance() throws Exception {
        var owner=account();
        String org=organization(owner);
        var member=join(owner,org);
        var peer=join(owner,org);
        String folder=folder(owner,org,null,"Dates");
        String doc=file(owner,org,folder,"report.txt");
        String grant=org+"/folders/"+folder+"/permissions/USER/"+member.id();
        String future=java.time.Instant.now().plusSeconds(3600).with(java.time.temporal.ChronoField.NANO_OF_SECOND,123456789).toString();
        jsonCall("PUT",grant,owner,Map.of("permissions",List.of("READ"),"allowDownload",false,"expiresAt",future),204);
        assertThat(jsonCall("GET",doc,member,null,200).path("allowDownload").asBoolean()).isFalse();
        jsonCall("GET",doc+"/content",member,null,404);
        jsonCall("GET",doc+"/versions/"+orgId(doc)+"/content",member,null,404);
        String separate=doc+"/permissions/USER/"+member.id();
        grant(owner,separate,204,"READ");
        assertThat(send("GET",doc+"/content",member,null,null).statusCode()).isEqualTo(200);
        jsonCall("DELETE",separate,owner,null,204);
        jsonCall("GET",doc+"/content",member,null,404);
        jsonCall("PUT",grant,owner,Map.of("permissions",List.of("SHARE"),"expiresAt",future),204);
        grant(member,org+"/folders/"+folder+"/permissions/USER/"+peer.id(),204,"READ");
        assertThat(send("GET",doc+"/content",peer,null,null).statusCode()).isEqualTo(200);
        // Repeating the same PUT must not revoke delegated access due to timestamp rounding.
        jsonCall("PUT",grant,owner,Map.of("permissions",List.of("SHARE"),"expiresAt",future),204);
        jsonCall("GET",doc,peer,null,200);
        assertThat(jdbc.sql("SELECT count(*) FROM dms.resource_grants WHERE organization_id=:org AND delegated AND expires_at IS NOT NULL")
                .param("org",orgId(org)).query(Integer.class).single()).isOne();
        String shorter=java.time.Instant.now().plusSeconds(900).toString();
        jsonCall("PUT",grant,owner,Map.of("permissions",List.of("SHARE"),"expiresAt",shorter),204);
        jsonCall("GET",doc,peer,null,404);
        grant(member,org+"/folders/"+folder+"/permissions/USER/"+peer.id(),204,"READ");
        jsonCall("GET",doc,peer,null,200);
        jdbc.sql("UPDATE dms.resource_grants SET expires_at=now()-interval '1 second' WHERE organization_id=:org")
                .param("org",orgId(org)).update();
        jsonCall("GET",doc,member,null,404);
        jsonCall("GET",doc,peer,null,404);
        jsonCall("PUT",grant,owner,Map.of("permissions",List.of("READ"),"expiresAt","2000-01-01T00:00:00Z"),400);
    }

    @Test
    void linksRequireCurrentPolicyValidSecretAndPassword() throws Exception {
        var owner=account();
        String org=organization(owner);
        var peer=join(owner,org);
        var outside=account();
        var csrf = send("GET", "/api/v1/auth/csrf", null, null, null);
        var anon = new Account(null,null,null,csrf.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0],
                json.readTree(csrf.body()).path("token").asString());
        String doc=file(owner,org,null,"controlled.txt");
        String links=doc+"/links";
        String policy=org+"/sharing-policy";
        String pass=UUID.randomUUID().toString();
        String until=java.time.Instant.now().plusSeconds(3600).toString();
        var config=Map.of("expiresAt",until,"external",true,"allowDownload",true,"password",pass);
        var internal=jsonCall("POST",links,owner,Map.of("expiresAt",until,"allowDownload",false),201);
        var memberKey=Map.of("token",internal.path("token").asString());
        String inspect="/api/v1/shares/inspect", content="/api/v1/shares/content";
        jsonCall("POST",inspect,null,memberKey,403);
        jsonCall("POST",inspect,anon,memberKey,404);
        jsonCall("POST",inspect,outside,memberKey,404);
        jsonCall("POST",inspect,peer,memberKey,200);
        jsonCall("POST",content,peer,memberKey,404);
        jsonCall("GET",doc,peer,null,404);
        jsonCall("PUT",policy,peer,Map.of("externalSharing",true),403);
        jsonCall("PUT",doc+"/governance",owner,Map.of("classification","PUBLIC","tags",List.of()),200);
        jsonCall("POST",inspect,peer,memberKey,404);
        jsonCall("POST",links,owner,config,409);
        jsonCall("PUT",policy,owner,Map.of("externalSharing",true),204);
        jsonCall("POST",links,peer,config,404);
        var issued=jsonCall("POST",links,owner,config,201);
        String token=issued.path("token").asString();
        var key=Map.of("token",token,"password",pass);
        jsonCall("POST",inspect,anon,Map.of("token",token,"password","wrong"),404);
        jsonCall("POST",content,anon,Map.of("token",token),404);
        assertThat(jsonCall("POST",inspect,anon,key,200).toString()).contains("controlled.txt").doesNotContain("documentId","storage");
        assertThat(send("POST",content,anon,json.writeValueAsBytes(key),"application/json").body()).isEqualTo("confidential".getBytes());
        jsonCall("POST",inspect,outside,key,200);
        var audit=jsonCall("GET",org+"/audit?action=DOCUMENT_LINK_OPENED",owner,null,200);
        assertThat(audit.path("items").size()).isGreaterThanOrEqualTo(2);
        assertThat(audit.toString().contains(outside.id()) || audit.toString().contains(token)).isFalse();
        assertThat(jsonCall("GET",links,owner,null,200).toString().contains(token)).isFalse();
        jsonCall("DELETE",links+"/"+issued.path("id").asString(),owner,null,204);
        jsonCall("POST",content,anon,key,404);
        var another=jsonCall("POST",links,owner,config,201);
        var anotherKey=Map.of("token",another.path("token").asString(),"password",pass);
        jsonCall("PUT",policy,owner,Map.of("externalSharing",false),204);
        jsonCall("PUT",policy,owner,Map.of("externalSharing",true),204);
        jsonCall("POST",inspect,anon,anotherKey,404);
        var old=jsonCall("POST",links,owner,config,201);
        upload(owner,doc+"/versions","next.txt","text/plain","next".getBytes(),201);
        jsonCall("POST",content,anon,Map.of("token",old.path("token").asString(),"password",pass),404);
        var expired=jsonCall("POST",links,owner,config,201);
        jdbc.sql("UPDATE dms.share_links SET expires_at=now()-interval '1 second' WHERE document_id=:doc AND organization_id=:org")
                .param("doc",orgId(doc)).param("org",orgId(org)).update();
        jsonCall("POST",inspect,anon,Map.of("token",expired.path("token").asString(),"password",pass),404);
        waitFor(()->jdbc.sql("""
                SELECT revoked_at IS NOT NULL AND password_hash IS NULL FROM dms.share_links
                WHERE organization_id=:org AND id=:id
                """).param("org",orgId(org)).param("id",UUID.fromString(expired.path("id").asString()))
                .query(Boolean.class).single());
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
        return jdbc.sql("SELECT storage_provider AS provider, content_key AS key FROM dms.documents WHERE id = :id")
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
        var result=postFile(owner,path,filename,mime,bytes,key);
        assertThat(result.statusCode()).as("upload %s", filename).isEqualTo(status);
        return json.readTree(result.body());
    }

    private HttpResponse<byte[]> postFile(Account owner, String path, String filename, String mime, byte[] bytes, UUID key) throws Exception {
        String boundary = UUID.randomUUID().toString();
        var body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename
                + "\"\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(bytes);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return send("POST", path, owner, body.toByteArray(), "multipart/form-data; boundary=" + boundary, key);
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
