package com.dms.organization.application;

import static com.dms.organization.application.OrganizationModels.Rejection.*;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import com.dms.identity.application.AuthStore.Account;
import com.dms.organization.application.OrganizationModels.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

@Service
@Transactional
public class Organizations {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final OrganizationStore store;
    private final Clock clock;

    public Organizations(OrganizationStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public Organization create(UUID actor, String name) {
        var org = new Organization(UUID.randomUUID(), name.strip(), Role.OWNER);
        store.create(org.id(), org.name(), actor);
        store.event(org.id(), actor, "ORGANIZATION_CREATED", org.id());
        return org;
    }

    @Transactional(readOnly = true)
    public Page<Organization> list(UUID actor, int size, int offset) {
        return page(store.organizations(actor, size + 1, offset), size, offset);
    }

    public Organization detail(UUID org, UUID actor) {
        authorize(org, actor, false);
        return store.organization(org, actor).orElseThrow(() -> new Rejected(HIDDEN));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireActiveMember(UUID organization, UUID actor, boolean write) {
        authorize(organization, actor, write);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordEvent(UUID organization, UUID actor, String event, UUID subject) {
        store.event(organization, actor, event, subject);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean displayPolicy(UUID org, UUID actor) {
        // Do not hold a connection or a tenant lock while Redis is responding.
        long revision = store.displayRevision(org, actor).orElseThrow(() -> new Rejected(HIDDEN));
        boolean display = store.displayPolicy(org, actor, revision);
        long current = store.displayRevision(org, actor).orElseThrow(() -> new Rejected(HIDDEN));
        if (current == revision) return display;
        return store.currentMemberPolicy(org, actor).orElseThrow(() -> new Rejected(HIDDEN));
    }

    // Security decisions always read PostgreSQL, even if the display cache is warm.
    public boolean externalSharing(UUID org, UUID actor) {
        authorize(org,actor,false);
        return store.externalSharing(org);
    }

    public void externalSharing(UUID org, UUID actor, boolean enabled) {
        require(authorize(org,actor,true)==Role.OWNER,FORBIDDEN);
        store.externalSharing(org,enabled);
        store.event(org,actor,enabled ? "EXTERNAL_SHARING_ENABLED" : "EXTERNAL_SHARING_DISABLED",org);
    }

    public Page<Member> members(UUID org, UUID actor, UUID department, UUID team, int size, int offset) {
        authorize(org, actor, false);
        if (department != null) requireUnit(org, null, department);
        if (team != null) requireUnit(org, department, team);
        return page(store.members(org, department, team, size + 1, offset), size, offset);
    }

    public Page<Unit> units(UUID org, UUID actor, UUID department, int size, int offset) {
        authorize(org, actor, false);
        if (department != null) requireUnit(org, null, department);
        return page(store.units(org, department, size + 1, offset), size, offset);
    }

    public Unit saveUnit(UUID org, UUID actor, UUID department, UUID id, String name) {
        requireManager(org, actor);
        if (department != null) requireUnit(org, null, department);
        boolean create = id == null;
        if (!create) requireUnit(org, department, id);
        var unit = new Unit(create ? UUID.randomUUID() : id, name.strip());
        require(store.writeUnit(org, department, unit.id(), unit.name(), create), CONFLICT);
        store.event(org, actor, (department == null ? "DEPARTMENT_" : "TEAM_")
                + (create ? "CREATED" : "UPDATED"), unit.id());
        return unit;
    }

    public void deactivateUnit(UUID org, UUID actor, UUID department, UUID id) {
        requireManager(org, actor);
        if (department != null) requireUnit(org, null, department);
        requireUnit(org, department, id);
        store.deactivateUnit(org, department, id);
        store.event(org, actor, department == null ? "DEPARTMENT_DEACTIVATED" : "TEAM_DEACTIVATED", id);
    }

    public void assign(UUID org, UUID actor, UUID department, UUID team, UUID user, boolean active) {
        requireManager(org, actor);
        requireUnit(org, null, department);
        if (team != null) requireUnit(org, department, team);
        memberRole(org, user);
        // Directory membership can convey existing document grants.
        require(!active || !actor.equals(user), FORBIDDEN);
        if (team != null) require(store.departmentAssignment(org, department, user), CONFLICT);
        store.assign(org, department, team, user, active);
        store.event(org, actor, (team == null ? "DEPARTMENT_" : "TEAM_")
                + (active ? "MEMBER_ASSIGNED" : "MEMBER_UNASSIGNED"), user);
    }

    public void changeRole(UUID org, UUID actor, UUID user, Role requested) {
        require(authorize(org, actor, true) == Role.OWNER, FORBIDDEN);
        Role current = memberRole(org, user);
        if (current == requested) return;
        protectOwner(org, user, current);
        store.changeRole(org, user, requested);
        if (requested == Role.MEMBER) store.closeInvitations(org, null, user);
        store.event(org, actor, "ROLE_CHANGED", user);
    }

    public void removeMember(UUID org, UUID actor, UUID user) {
        Role role = requireManager(org, actor);
        Role target = memberRole(org, user);
        require(role == Role.OWNER || target == Role.MEMBER, FORBIDDEN);
        protectOwner(org, user, target);
        store.deactivateMember(org, user);
        store.closeInvitations(org, null, user);
        store.event(org, actor, "MEMBER_DEACTIVATED", user);
    }

    public Invitation invite(UUID org, UUID actor, String address) {
        requireManager(org, actor);
        String email = address.toLowerCase(Locale.ROOT);
        require(email.matches("[\\x21-\\x7E]{3,254}"), INVALID_INPUT);
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        var encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        var expires = now().plusHours(48);
        var id = UUID.randomUUID();
        store.closeInvitations(org, email, null);
        store.invite(org, id, actor, email, digest(secret), expires);
        store.event(org, actor, "INVITATION_ISSUED", id);
        return new Invitation(encoded, expires);
    }

    public Organization accept(Account account, String token) {
        require(TOKEN.matcher(token).matches(), HIDDEN);
        byte[] decoded = Base64.getUrlDecoder().decode(token);
        require(Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(token), HIDDEN);
        byte[] hash = digest(decoded);
        UUID org = store.invitationOrganization(hash, account.email()).orElseThrow(() -> new Rejected(HIDDEN));
        require(store.lock(org, true), HIDDEN);
        var invite = store.consumeInvitation(org, hash, account.email(), now())
                .orElseThrow(() -> new Rejected(HIDDEN));
        store.join(org, account.id());
        store.event(org, account.id(), "INVITATION_ACCEPTED", invite);
        return store.organization(org, account.id()).orElseThrow(() -> new Rejected(HIDDEN));
    }

    private Role authorize(UUID org, UUID actor, boolean write) {
        // Check eligibility while locking, then re-read membership in a fresh
        // READ COMMITTED statement in case it changed while waiting.
        require(store.lockForMember(org,actor,write).isPresent(), HIDDEN);
        return memberRole(org, actor);
    }

    private Role requireManager(UUID org, UUID actor) {
        Role role = authorize(org, actor, true);
        require(role.managesHierarchy(), FORBIDDEN);
        return role;
    }

    private Role memberRole(UUID org, UUID user) {
        return store.role(org, user).orElseThrow(() -> new Rejected(HIDDEN));
    }

    private void protectOwner(UUID org, UUID user, Role target) {
        if (target == Role.OWNER) require(store.enabledOwnersExcept(org, user) > 0, CONFLICT);
    }

    private void requireUnit(UUID org, UUID department, UUID id) {
        require(store.unitExists(org, department, id), HIDDEN);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static void require(boolean condition, Rejection reason) {
        if (!condition) throw new Rejected(reason);
    }

    private static <T> Page<T> page(List<T> rows, int size, int offset) {
        if (rows.size() <= size) return new Page<>(rows, null);
        int next = offset + size;
        return new Page<>(rows.subList(0, size), next <= 1_000_000 ? next : null);
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
