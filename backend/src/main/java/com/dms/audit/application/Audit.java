package com.dms.audit.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.dms.organization.application.Organizations;
import com.dms.organization.application.OrganizationModels.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Audit {
    public record Event(UUID id, UUID organizationId, UUID actorId, String action, String resourceType,
                        UUID subjectId, OffsetDateTime occurredAt, String outcome, UUID requestId) { }
    public enum Outcome { SUCCESS, DENIED, FAILURE }
    public interface Store {
        List<Event> visible(UUID org, UUID actor, String action, Outcome outcome, UUID by, int limit, int offset);
        void failed(UUID org, UUID actor, String action, Outcome outcome);
    }
    private final Store store;
    private final Organizations organizations;

    Audit(Store store, Organizations organizations) {
        this.store = store;
        this.organizations = organizations;
    }

    @Transactional
    public Page<Event> events(UUID org, UUID actor, String action, Outcome outcome, UUID by,
                              int limit, int offset, boolean export) {
        if (organizations.detail(org,actor).role() != Role.OWNER) throw new Rejected(Rejection.FORBIDDEN);
        var rows = store.visible(org,actor,action,outcome,by,limit+1,offset);
        if (export) organizations.recordEvent(org,actor,"AUDIT_EXPORTED",org);
        Integer next = rows.size()>limit && offset+limit<=1_000_000 ? Integer.valueOf(offset+limit) : null;
        return new Page<>(rows.subList(0,Math.min(rows.size(),limit)),next);
    }

    public void failed(UUID org, UUID actor, String action, int status) {
        store.failed(org,actor,action,status>=500 ? Outcome.FAILURE : Outcome.DENIED);
    }
}
