package com.dms.organization.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class OrganizationModels {
    private OrganizationModels() { }

    public enum Role {
        OWNER, ADMIN, MEMBER;

        public boolean managesHierarchy() {
            return this != MEMBER;
        }
    }

    public record Organization(UUID id, String name, Role role) { }
    public record Member(UUID userId, String email, Role role) { }
    public record Unit(UUID id, String name) { }
    public record Page<T>(List<T> items, Integer nextOffset) { }

    public record Invitation(String token, OffsetDateTime expiresAt) {
        @Override public String toString() { return "Invitation[redacted]"; }
    }

    public enum Rejection { HIDDEN, FORBIDDEN, CONFLICT, INVALID_INPUT }

    public static final class Rejected extends RuntimeException {
        private final Rejection reason;

        public Rejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() { return reason; }
    }
}
