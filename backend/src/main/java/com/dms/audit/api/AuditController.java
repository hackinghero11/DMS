package com.dms.audit.api;

import java.util.UUID;
import com.dms.audit.application.Audit;
import com.dms.audit.application.Audit.*;
import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.organization.application.OrganizationModels.Page;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@io.swagger.v3.oas.annotations.security.SecurityRequirement(name = "bearer")
@RestController
@RequestMapping("/api/v1/organizations/{org}/audit")
class AuditController {
    private final Audit audit;
    AuditController(Audit audit) { this.audit = audit; }

    @GetMapping
    ResponseEntity<Page<Event>> list(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
            @RequestParam(required=false) @Pattern(regexp="[A-Z_]{1,40}") String action,
            @RequestParam(required=false) Outcome outcome, @RequestParam(required=false) UUID actor,
            @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int offset,
            @RequestParam(defaultValue="false") boolean export) {
        var page = audit.events(org,session.account().id(),action,outcome,actor,limit,offset,export);
        var response = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON);
        if (export) response.header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"folio-audit.json\"");
        return response.body(page);
    }
}
