package com.dms.document.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import java.util.Set;
import com.dms.document.application.DocumentModels.Classification;
import com.dms.document.application.DocumentModels.Filters;
import jakarta.validation.constraints.Pattern;
import com.dms.document.application.DocumentModels.Resource;
import com.dms.document.application.DocumentModels.Subject;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

import com.dms.document.application.DocumentModels.Version;
import com.dms.document.application.DocumentModels.Permission;
import com.dms.document.application.DocumentModels.PermissionPage;
import com.dms.document.application.DocumentModels.Folder;
import com.dms.document.application.DocumentModels.Item;
import com.dms.document.application.DocumentModels.Page;
import com.dms.document.application.DocumentModels.Scope;
import com.dms.document.application.DocumentModels.Sort;
import com.dms.document.application.Documents;
import com.dms.document.application.StorageService;
import com.dms.identity.application.AuthStore.ActiveSession;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/organizations/{org}")
@SecurityRequirement(name = "bearer")
class DocumentController {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentController.class);
    private static final int AUTHORIZATION_WINDOW = 1024 * 1024;
    private final Documents documents;

    private final com.dms.identity.application.Sessions sessions;

    DocumentController(Documents documents, com.dms.identity.application.Sessions sessions) {
        this.documents = documents;
        this.sessions = sessions;
    }

    private void checkTransfer(ActiveSession session, Scope scope, UUID id) {
        if (sessions.findActive(session.sessionId(),session.account().id()).isEmpty()) {
            throw new com.dms.identity.application.AuthFailure(com.dms.identity.application.AuthFailure.Reason.INVALID_SESSION);
        }
        documents.checkDownload(scope,id);
    }

    @GetMapping("/folders")
    Page<Folder> folders(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                         @RequestParam(required = false) UUID folder,
                         @RequestParam(defaultValue = "false") boolean shared,
                         @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                         @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int offset) {
        return documents.folders(scope(org, session), folder, shared, limit, offset);
    }

    @GetMapping("/folders/{id}")
    Folder folder(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session) {
        return documents.folder(scope(org, session), id);
    }

    @GetMapping("/folders/breadcrumbs")
    List<Folder> breadcrumbs(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                             @RequestParam(required = false) UUID folder) {
        return documents.breadcrumbs(scope(org, session), folder);
    }

    @PostMapping("/folders")
    @ResponseStatus(HttpStatus.CREATED)
    Folder createFolder(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                        @Valid @RequestBody FolderCreate body) {
        return documents.createFolder(scope(org, session), body.parentId(), body.name());
    }

    @PutMapping("/folders/{id}/name")
    Folder renameFolder(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                        @Valid @RequestBody Name body) {
        return documents.renameFolder(scope(org, session), id, body.name());
    }

    @PutMapping("/folders/{id}/parent")
    Folder moveFolder(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                      @RequestBody Destination body) {
        return documents.moveFolder(scope(org, session), id, body.folderId());
    }

    @DeleteMapping("/folders/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteFolder(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session) {
        documents.deleteFolder(scope(org, session), id);
    }

    @GetMapping("/storage")
    com.dms.document.application.DocumentModels.Usage usage(@PathVariable UUID org,
            @AuthenticationPrincipal ActiveSession session) {
        return documents.usage(scope(org,session));
    }

    @GetMapping("/documents")
    Page<Item> list(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                    @RequestParam(required = false) UUID folder, @RequestParam(defaultValue = "") @Size(max = 200) String q,
                    @Valid @ModelAttribute Filters filters, @RequestParam(defaultValue = "NAME") Sort sort,
                    @RequestParam(defaultValue = "false") boolean shared,
                    @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                    @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int offset) {
        return documents.list(scope(org, session), folder, q, filters, sort, shared, limit, offset);
    }

    @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Item upload(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                @RequestParam(required = false) UUID folder, @RequestPart("file") MultipartFile file) {
        try (var input = file.getInputStream()) {
            return documents.upload(scope(org, session), folder, file.getOriginalFilename(), input);
        } catch (IOException ex) {
            throw new StorageService.Unavailable(ex);
        }
    }

    record Governance(@NotNull Classification classification,
                      @NotNull @Size(max=12) List<@NotNull @Pattern(regexp="[A-Za-z0-9][A-Za-z0-9 _-]{0,31}") String> tags) { }

    @PutMapping("/documents/{id}/governance")
    Item govern(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                @Valid @RequestBody Governance body) {
        return documents.govern(scope(org, session), id, body.classification(), body.tags());
    }

    @GetMapping("/documents/{id}")
    Item metadata(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session) {
        return documents.metadata(scope(org, session), id);
    }

    @PutMapping("/documents/{id}/name")
    Item rename(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                @Valid @RequestBody Name body) {
        return documents.rename(scope(org, session), id, body.name());
    }

    @PutMapping("/documents/{id}/folder")
    Item move(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
              @RequestBody Destination body) {
        return documents.move(scope(org, session), id, body.folderId());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session) {
        documents.delete(scope(org, session), id);
    }

    @PostMapping(path="/documents/{id}/versions", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Version add(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                @RequestHeader("Idempotency-Key") UUID key, @RequestPart("file") MultipartFile file) {
        try (var stream=file.getInputStream()) {
            return documents.uploadVersion(scope(org,session),id,key,file.getOriginalFilename(),stream);
        } catch (IOException ex) { throw new StorageService.Unavailable(ex); }
    }

    @GetMapping("/documents/{id}/versions")
    Page<Version> history(@PathVariable UUID org,@PathVariable UUID id,@AuthenticationPrincipal ActiveSession session,
                          @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
                          @RequestParam(defaultValue="0") @Min(0) @Max(1_000_000) int offset) {
        return documents.history(scope(org,session),id,limit,offset);
    }

    @GetMapping("/documents/{id}/versions/{version}")
    Version version(@PathVariable UUID org,@PathVariable UUID id,@PathVariable UUID version,@AuthenticationPrincipal ActiveSession session) {
        return documents.version(scope(org,session),id,version);
    }

    @GetMapping("/documents/{id}/grants")
    PermissionPage grants(@PathVariable UUID org,@PathVariable UUID id,@AuthenticationPrincipal ActiveSession session,
                       @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
                       @RequestParam(defaultValue="0") @Min(0) @Max(1_000_000) int offset) {
        return documents.grants(scope(org,session),Resource.documents,id,true,limit,offset);
    }

    @PutMapping("/documents/{id}/grants/{user}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void grant(@PathVariable UUID org,@PathVariable UUID id,@PathVariable UUID user,@AuthenticationPrincipal ActiveSession session,
               @Valid @RequestBody GrantBody body) {
        if (body.permission() != Permission.READ && body.permission() != Permission.EDIT) {
            throw new com.dms.document.application.DocumentModels.Rejected(com.dms.document.application.DocumentModels.Failure.INVALID);
        }
        documents.grant(scope(org,session), Resource.documents,id,Subject.USER,user,
                Permission.encode(Set.of(body.permission())),true);
    }

    @DeleteMapping("/documents/{id}/grants/{user}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable UUID org,@PathVariable UUID id,@PathVariable UUID user,@AuthenticationPrincipal ActiveSession session) {
        documents.grant(scope(org,session),Resource.documents,id,Subject.USER,user,0,true);
    }

    @GetMapping("/{kind:documents|folders}/{id}/permissions")
    PermissionPage permissions(@PathVariable UUID org, @PathVariable Resource kind, @PathVariable UUID id,
                            @AuthenticationPrincipal ActiveSession session,
                            @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
                            @RequestParam(defaultValue="0") @Min(0) @Max(1_000_000) int offset) {
        return documents.grants(scope(org, session), kind, id, false, limit, offset);
    }

    @PutMapping("/{kind:documents|folders}/{id}/permissions/{type}/{subject}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assign(@PathVariable UUID org, @PathVariable Resource kind, @PathVariable UUID id,
                @PathVariable Subject type, @PathVariable UUID subject, @AuthenticationPrincipal ActiveSession session,
                @Valid @RequestBody Assignment body) {
        documents.grant(scope(org, session), kind, id, type, subject, Permission.encode(body.permissions()), false,
                body.expiresAt(), !Boolean.FALSE.equals(body.allowDownload()));
    }

    @DeleteMapping("/{kind:documents|folders}/{id}/permissions/{type}/{subject}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID org, @PathVariable Resource kind, @PathVariable UUID id,
                @PathVariable Subject type, @PathVariable UUID subject, @AuthenticationPrincipal ActiveSession session) {
        documents.grant(scope(org, session), kind, id, type, subject, 0, false);
    }

    record Assignment(@NotNull @Size(min=1,max=5) Set<@NotNull Permission> permissions, java.time.OffsetDateTime expiresAt, Boolean allowDownload) { }
    record GrantBody(@jakarta.validation.constraints.NotNull Permission permission) { }

    @PostMapping("/documents/{id}/versions/{version}/restore")
    @ResponseStatus(HttpStatus.CREATED)
    Version restore(@PathVariable UUID org, @PathVariable UUID id, @PathVariable UUID version,
                    @AuthenticationPrincipal ActiveSession session) {
        return documents.restoreVersion(scope(org,session),id,version);
    }

    @GetMapping("/trash")
    Page<com.dms.document.application.DocumentModels.Trash> trash(@PathVariable UUID org,
            @AuthenticationPrincipal ActiveSession session,
            @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int offset) {
        return documents.trash(scope(org,session),limit,offset);
    }

    @GetMapping("/activity")
    Page<com.dms.document.application.DocumentModels.Activity> activity(@PathVariable UUID org,
            @AuthenticationPrincipal ActiveSession session,
            @RequestParam(defaultValue="25") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int offset) {
        return documents.activity(scope(org,session),limit,offset);
    }

    @PostMapping("/trash/{id}/restore")
    Item recover(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                 @RequestHeader(value="X-Archived-At",required=false)
                 @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) OffsetDateTime archivedAt) {
        return documents.recover(scope(org,session),id,archivedAt);
    }

    @DeleteMapping("/trash/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void purge(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
               @RequestHeader("X-Confirm-Purge") UUID confirmation,
               @RequestHeader(value="X-Archived-At",required=false)
               @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) OffsetDateTime archivedAt) {
        if (!id.equals(confirmation)) throw new com.dms.document.application.DocumentModels.Rejected(
                com.dms.document.application.DocumentModels.Failure.INVALID);
        documents.purge(scope(org,session),id,archivedAt);
    }

    @GetMapping({"/documents/{id}/content","/documents/{id}/versions/{version}/content"})
    void download(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                  @PathVariable(required=false) UUID version, HttpServletResponse response) {
        Scope scope = scope(org, session);
        var download = documents.download(scope, id, version);
        stream(download,response,()->checkTransfer(session,scope,id));
    }

    static void stream(Documents.Download download, HttpServletResponse response, Runnable recheck) {
        try (var object = download.content()) {
            var item = download;
            if (object.length() != item.sizeBytes()) throw new StorageService.Unavailable(null);

            byte[] buffer = new byte[64 * 1024];
            long remaining = item.sizeBytes();
            var output = response.getOutputStream();
            while (remaining > 0) {
                int count = object.stream().readNBytes(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count == 0) throw new IOException("Stored object ended early");
                // Storage reads can block while a session, link or ACL is revoked.
                if ((item.sizeBytes() - remaining) % AUTHORIZATION_WINDOW == 0) recheck.run();
                if (remaining == item.sizeBytes()) {
                    response.setContentType(item.contentType());
                    response.setContentLengthLong(item.sizeBytes());
                    response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename(item.filename(), StandardCharsets.UTF_8).build().toString());
                }
                output.write(buffer, 0, count);
                remaining -= count;
            }
        } catch (IOException | RuntimeException ex) {
            if (response.isCommitted()) {
                // Close an incomplete response without appending an error payload to the file.
                LOG.warn("Document transfer interrupted ({})", ex.getClass().getSimpleName());
                try {
                    response.getOutputStream().close();
                } catch (IOException ignored) {
                    // The client may already have disconnected.
                }
                return;
            }
            if (response.containsHeader(HttpHeaders.CONTENT_DISPOSITION)) {
                String requestId = response.getHeader("X-Request-Id");
                response.reset();
                if (requestId != null) response.setHeader("X-Request-Id", requestId);
            }
            if (ex instanceof RuntimeException failure) throw failure;
            throw new StorageService.Unavailable(ex);
        }
    }

    private static Scope scope(UUID organization, ActiveSession session) {
        return new Scope(organization, session.account().id());
    }

    record FolderCreate(@NotBlank @Size(max = 200) String name, UUID parentId) { }
    record Name(@NotBlank @Size(max = 200) String name) { }
    record Destination(UUID folderId) { }
}
