package com.dms.organization.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dms.organization.application.OrganizationModels.Member;
import com.dms.organization.application.OrganizationModels.Organization;
import com.dms.organization.application.OrganizationModels.Role;
import com.dms.organization.application.OrganizationModels.Unit;

public interface OrganizationStore {
    Optional<Long> displayRevision(UUID org, UUID actor);
    Optional<Boolean> currentMemberPolicy(UUID org, UUID actor);
    boolean displayPolicy(UUID org, UUID actor, long revision);
    Optional<Long> lockForMember(UUID org, UUID actor, boolean write);
    boolean externalSharing(UUID org);
    void externalSharing(UUID org, boolean enabled);
    void create(UUID org, String name, UUID owner);
    List<Organization> organizations(UUID user, int limit, int offset);
    Optional<Organization> organization(UUID org, UUID user);
    boolean lock(UUID org, boolean write);
    Optional<Role> role(UUID org, UUID user);
    int enabledOwnersExcept(UUID org, UUID user);
    void changeRole(UUID org, UUID user, Role role);
    void deactivateMember(UUID org, UUID user);
    List<Member> members(UUID org, UUID department, UUID team, int limit, int offset);
    List<Unit> units(UUID org, UUID department, int limit, int offset);
    boolean unitExists(UUID org, UUID department, UUID id);
    boolean writeUnit(UUID org, UUID department, UUID id, String name, boolean create);
    void deactivateUnit(UUID org, UUID department, UUID id);
    boolean departmentAssignment(UUID org, UUID department, UUID user);
    void assign(UUID org, UUID department, UUID team, UUID user, boolean active);
    void closeInvitations(UUID org, String email, UUID issuer);
    void invite(UUID org, UUID id, UUID issuer, String email, byte[] hash, OffsetDateTime expires);
    Optional<UUID> invitationOrganization(byte[] hash, String email);
    Optional<UUID> consumeInvitation(UUID org, byte[] hash, String email, OffsetDateTime now);
    void join(UUID org, UUID user);
    void event(UUID org, UUID actor, String action, UUID subject);
}
