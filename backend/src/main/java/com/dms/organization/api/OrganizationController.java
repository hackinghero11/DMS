package com.dms.organization.api;

import java.util.UUID;

import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.organization.application.OrganizationModels.*;
import com.dms.organization.application.Organizations;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/organizations")
@SecurityRequirement(name = "bearer")
class OrganizationController {
    private final Organizations organizations;

    OrganizationController(Organizations organizations) {
        this.organizations = organizations;
    }

    @GetMapping
    Page<Organization> list(@AuthenticationPrincipal ActiveSession session,
                            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                            @RequestParam(defaultValue = "0") @Min(0) @Max(1000000) int offset) {
        return organizations.list(session.account().id(), limit, offset);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Organization create(@AuthenticationPrincipal ActiveSession session, @Valid @RequestBody Name body) {
        return organizations.create(session.account().id(), body.name());
    }

    @GetMapping("/{org}")
    Organization detail(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org) {
        return organizations.detail(org, session.account().id());
    }

    record SharingPolicy(@NotNull Boolean externalSharing) { }

    @GetMapping("/{org}/sharing-policy")
    SharingPolicy policy(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org) {
        return new SharingPolicy(organizations.externalSharing(org,session.account().id()));
    }

    @PutMapping("/{org}/sharing-policy")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void policy(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @Valid @RequestBody SharingPolicy body) {
        organizations.externalSharing(org,session.account().id(),body.externalSharing());
    }

    @PostMapping("/{org}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    Invitation invite(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                      @Valid @RequestBody Address body) {
        return organizations.invite(org, session.account().id(), body.email());
    }

    @PostMapping("/invitations/accept")
    Organization accept(@AuthenticationPrincipal ActiveSession session, @Valid @RequestBody InvitationCode body) {
        return organizations.accept(session.account(), body.token());
    }

    @GetMapping({"/{org}/members", "/{org}/departments/{department}/members",
            "/{org}/departments/{department}/teams/{team}/members"})
    Page<Member> members(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                         @PathVariable(required = false) UUID department, @PathVariable(required = false) UUID team,
                         @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                         @RequestParam(defaultValue = "0") @Min(0) @Max(1000000) int offset) {
        return organizations.members(org, session.account().id(), department, team, limit, offset);
    }

    @PutMapping("/{org}/members/{user}/role")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void role(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @PathVariable UUID user,
              @Valid @RequestBody RoleChange body) {
        organizations.changeRole(org, session.account().id(), user, body.role());
    }

    @DeleteMapping("/{org}/members/{user}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deactivateMember(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @PathVariable UUID user) {
        organizations.removeMember(org, session.account().id(), user);
    }

    @GetMapping({"/{org}/departments", "/{org}/departments/{department}/teams"})
    Page<Unit> units(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                     @PathVariable(required = false) UUID department,
                     @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                     @RequestParam(defaultValue = "0") @Min(0) @Max(1000000) int offset) {
        return organizations.units(org, session.account().id(), department, limit, offset);
    }

    @PostMapping({"/{org}/departments", "/{org}/departments/{department}/teams"})
    @ResponseStatus(HttpStatus.CREATED)
    Unit createUnit(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                    @PathVariable(required = false) UUID department, @Valid @RequestBody Name body) {
        return organizations.saveUnit(org, session.account().id(), department, null, body.name());
    }

    @PutMapping({"/{org}/departments/{id}", "/{org}/departments/{department}/teams/{id}"})
    Unit updateUnit(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                    @PathVariable(required = false) UUID department, @PathVariable UUID id,
                    @Valid @RequestBody Name body) {
        return organizations.saveUnit(org, session.account().id(), department, id, body.name());
    }

    @DeleteMapping({"/{org}/departments/{id}", "/{org}/departments/{department}/teams/{id}"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deactivateUnit(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                        @PathVariable(required = false) UUID department, @PathVariable UUID id) {
        organizations.deactivateUnit(org, session.account().id(), department, id);
    }

    @PutMapping({"/{org}/departments/{department}/members/{user}",
            "/{org}/departments/{department}/teams/{team}/members/{user}"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assign(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org,
                @PathVariable UUID department, @PathVariable(required = false) UUID team,
                @PathVariable UUID user, @Valid @RequestBody Assignment body) {
        organizations.assign(org, session.account().id(), department, team, user, body.active());
    }

    record Name(@NotBlank @Size(max = 120) String name) { }
    record Address(@NotBlank @Email @Size(max = 254) String email) { }
    record RoleChange(@NotNull Role role) { }
    record Assignment(@NotNull Boolean active) { }
    record InvitationCode(@NotBlank @Size(max = 200) String token) {
        @Override public String toString() { return "InvitationCode[redacted]"; }
    }
}
