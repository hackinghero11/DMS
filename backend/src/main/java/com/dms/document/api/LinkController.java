package com.dms.document.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.ShareLinks;
import com.dms.document.application.ShareLinks.*;
import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.identity.application.RateLimiter;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class LinkController {
    private static final String LINKS="/organizations/{org}/documents/{doc}/links";
    private final ShareLinks links;
    private final RateLimiter limiter;

    LinkController(ShareLinks links, RateLimiter limiter) {
        this.links=links;
        this.limiter=limiter;
    }

    record NewLink(@NotNull OffsetDateTime expiresAt, Boolean external, Boolean allowDownload,
                   @Size(max=72) String password, OffsetDateTime expectedModifiedAt) {
        @Override public String toString() { return "NewLink[redacted]"; }
    }

    record Presentation(@NotNull @Pattern(regexp="[a-zA-Z0-9_-]{43}") String token, @Size(max=72) String password) {
        @Override public String toString() { return "Presentation[redacted]"; }
    }

    @PostMapping(LINKS)
    @ResponseStatus(HttpStatus.CREATED)
    Issued issue(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @PathVariable UUID doc,
                 @RequestBody @Valid NewLink body) {
        limiter.checkLink(session.account().id().toString());
        return links.create(new Scope(org,session.account().id()),doc,body.expiresAt(),Boolean.TRUE.equals(body.external()),
                Boolean.TRUE.equals(body.allowDownload()),body.password(),body.expectedModifiedAt());
    }

    @GetMapping(LINKS)
    Page<Link> list(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @PathVariable UUID doc,
                    @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
                    @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int offset) {
        return links.list(new Scope(org,session.account().id()),doc,limit,offset);
    }

    @DeleteMapping(LINKS+"/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal ActiveSession session, @PathVariable UUID org, @PathVariable UUID doc,
                @PathVariable UUID id) {
        links.revoke(new Scope(org,session.account().id()),doc,id);
    }

    @PostMapping("/shares/inspect")
    Info inspect(@AuthenticationPrincipal ActiveSession session, @RequestBody @Valid Presentation body,
                 HttpServletRequest request) {
        limiter.checkLink(request.getRemoteAddr());
        return links.inspect(body.token(),body.password(),session);
    }

    @PostMapping("/shares/content")
    void content(@AuthenticationPrincipal ActiveSession session, @RequestBody @Valid Presentation body,
                 HttpServletRequest request, HttpServletResponse response) {
        limiter.checkLink(request.getRemoteAddr());
        Transfer transfer=links.download(body.token(),body.password(),session);
        DocumentController.stream(transfer.data(),response,transfer.recheck());
    }
}
