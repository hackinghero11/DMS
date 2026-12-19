package com.dms.audit.infrastructure;

import java.util.List;
import java.util.UUID;
import com.dms.audit.application.Audit.*;
import com.dms.audit.application.Correlation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAudit implements Store {
    private final JdbcClient db;
    PostgresAudit(JdbcClient db) { this.db = db; }

    public List<Event> visible(UUID org, UUID actor, String action, Outcome outcome, UUID by, int limit, int offset) {
        // Omit the entire event when the viewer lacks current access, including from lookahead.
        return db.sql("""
                SELECT e.id,e.organization_id,e.actor_id,e.action,e.resource_type,e.subject_id,
                       e.occurred_at,e.outcome,e.request_id
                FROM dms.organization_events e
                WHERE e.organization_id=:org
                  AND EXISTS (SELECT 1 FROM dms.organization_memberships viewer
                      JOIN dms.users u ON u.id=viewer.user_id AND u.enabled
                      WHERE viewer.organization_id=:org AND viewer.user_id=:actor
                        AND viewer.active AND viewer.role='OWNER')
                  AND (CAST(:action AS text) IS NULL OR e.action=:action)
                  AND (CAST(:outcome AS text) IS NULL OR e.outcome=:outcome)
                  AND (CAST(:by AS uuid) IS NULL OR e.actor_id=:by)
                  AND (e.resource_type='organization' OR (e.resource_type,e.subject_id) IN
                      (SELECT kind,resource_id FROM dms.resource_access(:org,:actor)))
                ORDER BY e.occurred_at DESC,e.id DESC LIMIT :limit OFFSET :offset
                """).param("org",org).param("actor",actor).param("action",action)
                .param("outcome",outcome==null ? null : outcome.name()).param("by",by)
                .param("limit",limit).param("offset",offset).query(Event.class).list();
    }

    public void failed(UUID org, UUID actor, String action, Outcome outcome) {
        db.sql("""
                INSERT INTO dms.organization_events(id,organization_id,actor_id,action,outcome,request_id)
                VALUES (gen_random_uuid(),(SELECT organization_id FROM dms.organization_memberships
                  WHERE organization_id=:org AND user_id=:actor AND active),:actor,:action,:outcome,:request)
                """).param("org",org).param("actor",actor).param("action",action)
                .param("outcome",outcome.name()).param("request",Correlation.id()).update();
    }
}
