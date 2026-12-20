package com.dms.organization.infrastructure;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.dao.DataAccessException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dms.organization.application.OrganizationModels.Member;
import com.dms.organization.application.OrganizationModels.Organization;
import com.dms.organization.application.OrganizationModels.Rejected;
import com.dms.organization.application.OrganizationModels.Rejection;
import com.dms.organization.application.OrganizationModels.Role;
import com.dms.organization.application.OrganizationModels.Unit;
import com.dms.organization.application.OrganizationStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresOrganizations implements OrganizationStore {
    private final JdbcClient jdbc;

    private final StringRedisTemplate cache;
    private final MeterRegistry meters;

    PostgresOrganizations(JdbcClient jdbc, StringRedisTemplate cache, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.meters = meters;
    }

    private static final String MEMBER = """
             FROM dms.organizations o
             JOIN dms.organization_memberships m ON m.organization_id=o.id
             JOIN dms.users u ON u.id=m.user_id
             WHERE o.id=:org AND m.user_id=:actor AND m.active AND u.enabled
            """;

    public Optional<Long> displayRevision(UUID org, UUID actor) {
        return jdbc.sql("SELECT o.catalog_revision " + MEMBER)
                .param("org", org).param("actor", actor).query(Long.class).optional();
    }

    public Optional<Boolean> currentMemberPolicy(UUID org, UUID actor) {
        return jdbc.sql("SELECT o.external_sharing " + MEMBER)
                .param("org", org).param("actor", actor).query(Boolean.class).optional();
    }

    // The application rechecks active membership and revision after cache I/O.
    // Only the UI's one-bit setting is cached. Never use it for issuance or redemption.
    public boolean displayPolicy(UUID org, UUID actor, long revision) {
        String key = "folio:display:v1:"+org+":"+actor+":"+revision;
        try {
            String value = cache.opsForValue().get(key);
            if ("1".equals(value) || "0".equals(value)) {
                meters.counter("folio.cache.requests","result","hit").increment();
                return value.equals("1");
            }
        } catch (DataAccessException failure) {
            meters.counter("folio.cache.requests","result","error").increment();
            return currentMemberPolicy(org, actor).orElseThrow(() -> new Rejected(Rejection.HIDDEN));
        }
        boolean enabled = currentMemberPolicy(org, actor).orElseThrow(() -> new Rejected(Rejection.HIDDEN));
        meters.counter("folio.cache.requests","result","miss").increment();
        try {
            cache.opsForValue().set(key,enabled ? "1" : "0",Duration.ofMinutes(2));
        } catch (DataAccessException failure) {
            meters.counter("folio.cache.requests","result","error").increment();
        }
        return enabled;
    }

    public Optional<Long> lockForMember(UUID org, UUID actor, boolean write) {
        return jdbc.sql("""
                SELECT o.catalog_revision FROM dms.organizations o
                JOIN dms.organization_memberships m ON m.organization_id=o.id
                WHERE o.id=:org AND m.user_id=:actor AND m.active
                """ + (write ? " FOR UPDATE OF o" : " FOR SHARE OF o"))
                .param("org",org).param("actor",actor).query(Long.class).optional();
    }

    public boolean externalSharing(UUID org) {
        return jdbc.sql("SELECT external_sharing FROM dms.organizations WHERE id=:org")
                .param("org",org).query(Boolean.class).single();
    }

    public void externalSharing(UUID org, boolean enabled) {
        jdbc.sql("UPDATE dms.organizations SET external_sharing=:enabled WHERE id=:org")
                .param("org",org).param("enabled",enabled).update();
        if (!enabled) jdbc.sql("""
                UPDATE dms.share_links SET revoked_at=now()
                WHERE organization_id=:org AND external AND revoked_at IS NULL
                """).param("org",org).update();
    }

    @Override
    public void create(UUID org, String name, UUID owner) {
        jdbc.sql("INSERT INTO dms.organizations (id, name) VALUES (:org, :name)")
                .param("org", org).param("name", name).update();
        jdbc.sql("""
                INSERT INTO dms.organization_memberships (organization_id, user_id, role)
                VALUES (:org, :user, 'OWNER')
                """).param("org", org).param("user", owner).update();
    }

    private JdbcClient.StatementSpec organizationsQuery(String suffix, UUID user) {
        return jdbc.sql("""
                SELECT o.id, o.name, m.role FROM dms.organizations o
                JOIN dms.organization_memberships m ON m.organization_id = o.id
                WHERE m.user_id = :user AND m.active
                """ + suffix).param("user", user);
    }

    @Override
    public List<Organization> organizations(UUID user, int limit, int offset) {
        return organizationsQuery(" ORDER BY o.id LIMIT :limit OFFSET :offset", user)
                .param("limit", limit).param("offset", offset).query(Organization.class).list();
    }

    @Override
    public Optional<Organization> organization(UUID org, UUID user) {
        return organizationsQuery(" AND o.id = :org", user).param("org", org).query(Organization.class).optional();
    }

    @Override
    public boolean lock(UUID org, boolean write) {
        return jdbc.sql("SELECT id FROM dms.organizations WHERE id = :org "
                + (write ? "FOR UPDATE" : "FOR SHARE")).param("org", org).query(UUID.class).optional().isPresent();
    }

    @Override
    public Optional<Role> role(UUID org, UUID user) {
        return jdbc.sql("""
                SELECT role FROM dms.organization_memberships
                WHERE organization_id = :org AND user_id = :user AND active
                """).param("org", org).param("user", user).query(String.class).optional().map(Role::valueOf);
    }

    @Override
    public int enabledOwnersExcept(UUID org, UUID user) {
        return jdbc.sql("""
                SELECT count(*) FROM dms.organization_memberships m JOIN dms.users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND m.user_id <> :user AND m.role = 'OWNER' AND m.active AND u.enabled
                """).param("org", org).param("user", user).query(Integer.class).single();
    }

    @Override
    public void changeRole(UUID org, UUID user, Role role) {
        jdbc.sql("""
                UPDATE dms.organization_memberships SET role = :role
                WHERE organization_id = :org AND user_id = :user AND active
                """).param("org", org).param("user", user).param("role", role.name()).update();
    }

    @Override
    public void deactivateMember(UUID org, UUID user) {
        for (String table : List.of("team_memberships", "department_memberships", "organization_memberships")) {
            jdbc.sql("UPDATE dms." + table + " SET active = false WHERE organization_id = :org AND user_id = :user")
                    .param("org", org).param("user", user).update();
        }
        jdbc.sql("""
                UPDATE dms.organization_invitations i SET closed_at = CURRENT_TIMESTAMP
                FROM dms.users u
                WHERE i.organization_id = :org AND u.id = :user AND i.email = u.email AND i.closed_at IS NULL
                """).param("org", org).param("user", user).update();
    }

    @Override
    public List<Member> members(UUID org, UUID department, UUID team, int limit, int offset) {
        String filter = department == null ? "" : (team == null ? """
                AND EXISTS (SELECT 1 FROM dms.department_memberships a
                    WHERE a.organization_id = m.organization_id AND a.user_id = m.user_id
                      AND a.department_id = :department AND a.active)
                """ : """
                AND EXISTS (SELECT 1 FROM dms.team_memberships a
                    WHERE a.organization_id = m.organization_id AND a.user_id = m.user_id
                      AND a.department_id = :department AND a.team_id = :team AND a.active)
                """);
        var query = jdbc.sql("""
                SELECT m.user_id, u.email, m.role FROM dms.organization_memberships m
                JOIN dms.users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND m.active AND u.enabled
                """ + filter + " ORDER BY m.user_id LIMIT :limit OFFSET :offset")
                .param("org", org).param("limit", limit).param("offset", offset);
        if (department != null) query.param("department", department);
        if (team != null) query.param("team", team);
        return query.query(Member.class).list();
    }

    private JdbcClient.StatementSpec unitQuery(String sql, UUID org, UUID department) {
        var query = jdbc.sql(sql.replace("@table", department == null ? "departments" : "teams")
                .replace("@parent", department == null ? "" : "AND department_id = :department"))
                .param("org", org);
        if (department != null) query.param("department", department);
        return query;
    }

    @Override
    public List<Unit> units(UUID org, UUID department, int limit, int offset) {
        return unitQuery("""
                SELECT id, name FROM dms.@table WHERE organization_id = :org @parent AND active
                ORDER BY id LIMIT :limit OFFSET :offset
                """, org, department).param("limit", limit).param("offset", offset).query(Unit.class).list();
    }

    @Override
    public boolean unitExists(UUID org, UUID department, UUID id) {
        return unitQuery("SELECT id FROM dms.@table WHERE organization_id = :org @parent AND id = :id AND active",
                org, department).param("id", id).query(UUID.class).optional().isPresent();
    }

    @Override
    public boolean writeUnit(UUID org, UUID department, UUID id, String name, boolean create) {
        try {
            if (create) {
                String sql = department == null
                        ? "INSERT INTO dms.departments (organization_id, id, name) VALUES (:org, :id, :name)"
                        : "INSERT INTO dms.teams (organization_id, department_id, id, name) VALUES (:org, :department, :id, :name)";
                return unitQuery(sql + " ON CONFLICT DO NOTHING", org, department)
                        .param("id", id).param("name", name).update() == 1;
            }
            return unitQuery("""
                    UPDATE dms.@table SET name = :name WHERE organization_id = :org @parent AND id = :id AND active
                    """, org, department).param("id", id).param("name", name).update() == 1;
        } catch (DuplicateKeyException ex) {
            throw new Rejected(Rejection.CONFLICT);
        }
    }

    @Override
    public void deactivateUnit(UUID org, UUID department, UUID id) {
        if (department == null) {
            for (String table : List.of("team_memberships", "department_memberships", "teams")) {
                jdbc.sql("UPDATE dms." + table + " SET active = false WHERE organization_id = :org AND department_id = :id")
                        .param("org", org).param("id", id).update();
            }
        } else {
            jdbc.sql("""
                    UPDATE dms.team_memberships SET active = false
                    WHERE organization_id = :org AND department_id = :department AND team_id = :id
                    """).param("org", org).param("department", department).param("id", id).update();
        }
        unitQuery("UPDATE dms.@table SET active = false WHERE organization_id = :org @parent AND id = :id",
                org, department).param("id", id).update();
    }

    @Override
    public boolean departmentAssignment(UUID org, UUID department, UUID user) {
        return jdbc.sql("""
                SELECT active FROM dms.department_memberships
                WHERE organization_id = :org AND department_id = :department AND user_id = :user
                """).param("org", org).param("department", department).param("user", user)
                .query(Boolean.class).optional().orElse(false);
    }

    @Override
    public void assign(UUID org, UUID department, UUID team, UUID user, boolean active) {
        if (team == null) {
            if (!active) {
                jdbc.sql("""
                        UPDATE dms.team_memberships SET active = false
                        WHERE organization_id = :org AND department_id = :department AND user_id = :user
                        """).param("org", org).param("department", department).param("user", user).update();
            }
            jdbc.sql("""
                    INSERT INTO dms.department_memberships (organization_id, department_id, user_id, active)
                    VALUES (:org, :department, :user, :active)
                    ON CONFLICT (organization_id, department_id, user_id) DO UPDATE SET active = EXCLUDED.active
                    """).param("org", org).param("department", department).param("user", user).param("active", active).update();
        } else {
            jdbc.sql("""
                    INSERT INTO dms.team_memberships (organization_id, department_id, team_id, user_id, active)
                    VALUES (:org, :department, :team, :user, :active)
                    ON CONFLICT (organization_id, department_id, team_id, user_id) DO UPDATE SET active = EXCLUDED.active
                    """).param("org", org).param("department", department).param("team", team)
                    .param("user", user).param("active", active).update();
        }
    }

    @Override
    public void closeInvitations(UUID org, String email, UUID issuer) {
        var query = jdbc.sql("""
                UPDATE dms.organization_invitations SET closed_at = CURRENT_TIMESTAMP
                WHERE organization_id = :org AND closed_at IS NULL
                """ + (email == null ? " AND invited_by = :issuer" : " AND email = :email")).param("org", org);
        if (email == null) query.param("issuer", issuer);
        else query.param("email", email);
        query.update();
    }

    @Override
    public void invite(UUID org, UUID id, UUID issuer, String email, byte[] hash, OffsetDateTime expires) {
        jdbc.sql("""
                INSERT INTO dms.organization_invitations (id, organization_id, invited_by, email, token_hash, expires_at)
                VALUES (:id, :org, :issuer, :email, :hash, :expires)
                """).param("id", id).param("org", org).param("issuer", issuer).param("email", email)
                .param("hash", hash).param("expires", expires).update();
    }

    @Override
    public Optional<UUID> invitationOrganization(byte[] hash, String email) {
        return jdbc.sql("""
                SELECT organization_id FROM dms.organization_invitations
                WHERE token_hash = :hash AND email = :email AND closed_at IS NULL
                """).param("hash", hash).param("email", email).query(UUID.class).optional();
    }

    @Override
    public Optional<UUID> consumeInvitation(UUID org, byte[] hash, String email, OffsetDateTime now) {
        return jdbc.sql("""
                UPDATE dms.organization_invitations i SET closed_at = :now
                WHERE i.organization_id = :org AND i.token_hash = :hash AND i.email = :email
                  AND EXISTS (SELECT 1 FROM dms.users recipient WHERE recipient.email=i.email AND recipient.email_verified_at IS NOT NULL AND recipient.enabled)
                  AND i.closed_at IS NULL AND i.expires_at > :now
                  AND EXISTS (SELECT 1 FROM dms.organization_memberships m JOIN dms.users u ON u.id = m.user_id
                              WHERE m.organization_id = i.organization_id AND m.user_id = i.invited_by
                                AND m.active AND m.role IN ('OWNER', 'ADMIN') AND u.enabled)
                RETURNING i.id
                """).param("org", org).param("hash", hash).param("email", email).param("now", now)
                .query(UUID.class).optional();
    }

    @Override
    public void join(UUID org, UUID user) {
        jdbc.sql("""
                INSERT INTO dms.organization_memberships (organization_id, user_id, role)
                VALUES (:org, :user, 'MEMBER')
                ON CONFLICT (organization_id, user_id) DO UPDATE SET active = true, role = 'MEMBER'
                WHERE NOT organization_memberships.active
                """).param("org", org).param("user", user).update();
    }

    @Override
    public void event(UUID org, UUID actor, String action, UUID subject) {
        jdbc.sql("""
                INSERT INTO dms.organization_events (id, organization_id, actor_id, action, subject_id, request_id)
                VALUES (:id, :org, :actor, :action, :subject, :request)
                """).param("id", UUID.randomUUID()).param("org", org).param("actor", actor)
                .param("action", action).param("subject", subject)
                .param("request", com.dms.audit.application.Correlation.id()).update();
    }
}
