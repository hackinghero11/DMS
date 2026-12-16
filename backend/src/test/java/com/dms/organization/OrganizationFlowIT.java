package com.dms.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class OrganizationFlowIT {
    private static final String ORGS = "/api/v1/organizations";
    private static final String AUTH = "/api/v1/auth";
    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired StringRedisTemplate redis;

    @BeforeEach
    void resetRateLimits() {
        redis.delete(List.of("dms:auth:login:127.0.0.1", "dms:auth:register:127.0.0.1"));
    }

    @Test
    void creationPaginationAndIsolation() throws Exception {
        var owner = account();
        var stranger = account();
        String first = organization(owner, "First");
        String second = organization(owner, "Second");
        var page = read("GET", ORGS + "?limit=1", owner, null, 200);
        assertThat(page.path("items").size()).isEqualTo(1);
        var next = read("GET", ORGS + "?limit=1&offset=" + page.path("nextOffset").asInt(), owner, null, 200);
        assertThat(List.of(page.path("items").get(0).path("id").asString(), next.path("items").get(0).path("id").asString()))
                .containsExactlyInAnyOrder(first, second);
        assertThat(next.path("nextOffset").isNull()).isTrue();
        assertThat(read("GET", ORGS, stranger, null, 200).path("items").size()).isZero();
        read("GET", ORGS + "?limit=0", owner, null, 400);
        read("GET", ORGS + "/" + first, stranger, null, 404);
        read("GET", ORGS + "/" + first + "/members", stranger, null, 404);
        read("POST", ORGS + "/" + first + "/departments", stranger, Map.of("name", "Attempt"), 404);
        read("GET", ORGS, null, null, 401);
        assertThat(send("POST", ORGS, owner.withoutCsrf(), Map.of("name", "Bearer authenticated")).statusCode()).isEqualTo(201);
        assertThat(send("POST", AUTH + "/logout", owner.withoutCsrf(), null).statusCode()).isEqualTo(403);
        var csrfOnly = new Client(null, owner.email(), null, owner.cookie(), owner.csrf());
        read("POST", ORGS, csrfOnly, Map.of("name", "Cookie only"), 401);
    }

    @Test
    void invitationsAreEmailBoundExpiringSingleUseAndReplaceable() throws Exception {
        var owner = account();
        var member = account();
        var stranger = account();
        String org = organization(owner, "Invitations");
        String expired = invite(owner, org, member);
        jdbc.sql("""
                UPDATE dms.organization_invitations SET expires_at = CURRENT_TIMESTAMP - interval '1 minute'
                WHERE organization_id = :org AND closed_at IS NULL
                """).param("org", UUID.fromString(org)).update();
        accept(member, expired, 404);

        String replaced = invite(owner, org, member);
        String current = invite(owner, org, member);
        accept(member, replaced, 404);
        accept(stranger, current, 404);
        var membership = accept(member, current, 200);
        assertThat(membership.path("id").asString()).isEqualTo(org);
        assertThat(membership.path("role").asString()).isEqualTo("MEMBER");
        accept(member, current, 404);
        String other = organization(stranger, "Other organization");
        accept(member, invite(stranger, other, member), 200);
        assertThat(read("GET", ORGS, member, null, 200).path("items").size()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT has_table_privilege(current_user, 'dms.organization_events', 'UPDATE')")
                .query(Boolean.class).single()).isFalse();
    }

    @Test
    void roleEnforcementBlocksEscalationAndLastOwnerRemoval() throws Exception {
        var owner = account();
        var admin = account();
        var member = account();
        String org = organization(owner, "Roles");
        String base = ORGS + "/" + org;
        accept(admin, invite(owner, org, admin), 200);
        accept(member, invite(owner, org, member), 200);
        changeRole(owner, base, admin, "ADMIN", 204);
        changeRole(admin, base, admin, "OWNER", 403);
        changeRole(admin, base, member, "ADMIN", 403);
        changeRole(owner, base, owner, "MEMBER", 409);
        read("DELETE", base + "/members/" + owner.id(), owner, null, 409);
        read("DELETE", base + "/members/" + owner.id(), admin, null, 403);
        read("POST", base + "/invitations", member, Map.of("email", owner.email()), 403);
        read("POST", base + "/departments", member, Map.of("name", "Forbidden"), 403);
        assertThat(unit(admin, base + "/departments", "Allowed")).isNotBlank();
        var next = account();
        String issuedByAdmin = invite(admin, org, next);
        changeRole(owner, base, admin, "MEMBER", 204);
        accept(next, issuedByAdmin, 404);
        read("DELETE", base + "/members/" + member.id(), owner, null, 204);
        read("GET", base, member, null, 404);
    }

    @Test
    void hierarchyAssignmentsAreScopedAndCascaded() throws Exception {
        var owner = account();
        var member = account();
        var external = account();
        var org = organization(owner, "Hierarchy");
        String base = ORGS + "/" + org;
        accept(member, invite(owner, org, member), 200);
        String otherOrg = ORGS + "/" + organization(external, "Other");
        String otherDepartment = unit(external, otherOrg + "/departments", "Other department");
        String department = unit(owner, base + "/departments", "Delivery");
        String peer = unit(owner, base + "/departments", "Peer");
        String dep = base + "/departments/" + department;
        String first = unit(owner, dep + "/teams", "First");
        String second = unit(owner, dep + "/teams", "Second");
        String team = dep + "/teams/" + first;
        read("PUT", dep, owner, Map.of("name", "Renamed department"), 200);
        read("PUT", team, owner, Map.of("name", "Renamed team"), 200);
        read("PUT", base + "/departments/" + otherDepartment, owner, Map.of("name", "Forbidden"), 404);
        read("PUT", base + "/departments/" + peer + "/teams/" + first, owner, Map.of("name", "Wrong parent"), 404);
        read("POST", dep + "/teams", owner, Map.of("name", "RENAMED TEAM"), 409);
        read("PUT", team + "/members/" + member.id(), owner, Map.of("active", true), 409);
        read("PUT", dep + "/members/" + external.id(), owner, Map.of("active", true), 404);
        read("PUT", dep + "/members/" + member.id(), owner, Map.of("active", true), 204);
        read("PUT", team + "/members/" + member.id(), owner, Map.of("active", true), 204);
        read("PUT", dep + "/teams/" + second + "/members/" + member.id(), owner, Map.of("active", true), 204);
        assertThat(read("GET", team + "/members", member, null, 200).path("items").size()).isEqualTo(1);
        assertThat(read("GET", dep + "/teams?limit=1", member, null, 200).path("nextOffset").asInt()).isEqualTo(1);
        read("DELETE", team, owner, null, 204);
        read("GET", team + "/members", member, null, 404);
        String pendingAtRemoval = invite(owner, org, member);
        read("DELETE", base + "/members/" + member.id(), owner, null, 204);
        accept(member, pendingAtRemoval, 404);
        accept(member, invite(owner, org, member), 200);
        assertThat(read("GET", dep + "/teams/" + second + "/members", member, null, 200).path("items").size()).isZero();
        read("DELETE", dep, owner, null, 204);
        read("GET", dep + "/teams", member, null, 404);
    }

    @Test
    void simultaneousOwnerRemovalsLeaveOneOwner() throws Exception {
        var owner = account();
        var second = account();
        String org = organization(owner, "Concurrent");
        String base = ORGS + "/" + org;
        accept(second, invite(owner, org, second), 200);
        changeRole(owner, base, second, "OWNER", 204);
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return send("DELETE", base + "/members/" + owner.id(), owner, null).statusCode();
            });
            var b = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return send("DELETE", base + "/members/" + second.id(), second, null).statusCode();
            });
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(204, 409);
        }
        assertThat(jdbc.sql("""
                SELECT count(*) FROM dms.organization_memberships
                WHERE organization_id = :org AND active AND role = 'OWNER'
                """).param("org", UUID.fromString(org)).query(Long.class).single()).isEqualTo(1);
    }

    private Client account() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        var unauthed = new Client(null, email, null, null, null);
        var csrf = send("GET", AUTH + "/csrf", unauthed, null);
        assertThat(csrf.statusCode()).isEqualTo(200);
        var client = new Client(null, email, null, csrf.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                json.readTree(csrf.body()).path("token").asString());
        var credentials = Map.of("email", email, "password", UUID.randomUUID().toString());
        read("POST", AUTH + "/register", client, credentials, 204);
        jdbc.sql("UPDATE dms.users SET email_verified_at=now() WHERE email=lower(:email)").param("email",email).update();
        String access = read("POST", AUTH + "/login", client, credentials, 200).path("accessToken").asString();
        var authed = new Client(null, email, access, client.cookie(), client.csrf());
        String id = read("GET", AUTH + "/me", authed, null, 200).path("id").asString();
        return new Client(id, email, access, authed.cookie(), authed.csrf());
    }

    private String organization(Client client, String name) throws Exception {
        var org = read("POST", ORGS, client, Map.of("name", name), 201);
        assertThat(org.path("role").asString()).isEqualTo("OWNER");
        return org.path("id").asString();
    }

    private String unit(Client client, String path, String name) throws Exception {
        return read("POST", path, client, Map.of("name", name), 201).path("id").asString();
    }

    private String invite(Client issuer, String org, Client target) throws Exception {
        return read("POST", ORGS + "/" + org + "/invitations", issuer, Map.of("email", target.email()), 201)
                .path("token").asString();
    }

    private JsonNode accept(Client client, String token, int status) throws Exception {
        return read("POST", ORGS + "/invitations/accept", client, Map.of("token", token), status);
    }

    private void changeRole(Client actor, String base, Client target, String role, int status) throws Exception {
        read("PUT", base + "/members/" + target.id() + "/role", actor, Map.of("role", role), status);
    }

    private JsonNode read(String method, String path, Client client, Object body, int status) throws Exception {
        var response = send(method, path, client, body);
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(status);
        return response.body().isEmpty() ? null : json.readTree(response.body());
    }

    private HttpResponse<String> send(String method, String path, Client client, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(12));
        if (client != null && client.access() != null) request.header("Authorization", "Bearer " + client.access());
        if (client != null && client.csrf() != null) request.header("X-CSRF-TOKEN", client.csrf()).header("Cookie", client.cookie());
        if (body != null) request.header("Content-Type", "application/json");
        return http.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private record Client(String id, String email, String access, String cookie, String csrf) {
        Client withoutCsrf() { return new Client(id, email, access, null, null); }
        @Override public String toString() { return "Client[redacted]"; }
    }
}
