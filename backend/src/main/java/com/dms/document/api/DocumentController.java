package com.dms.document.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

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

    DocumentController(Documents documents) { this.documents = documents; }

    @GetMapping("/folders")
    Page<Folder> folders(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                         @RequestParam(required = false) UUID folder,
                         @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                         @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int offset) {
        return documents.folders(scope(org, session), folder, limit, offset);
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

    @GetMapping("/documents")
    Page<Item> list(@PathVariable UUID org, @AuthenticationPrincipal ActiveSession session,
                    @RequestParam(required = false) UUID folder, @RequestParam(defaultValue = "") @Size(max = 200) String q,
                    @RequestParam(defaultValue = "NAME") Sort sort,
                    @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                    @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int offset) {
        return documents.list(scope(org, session), folder, q, sort, limit, offset);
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

    @GetMapping("/documents/{id}/content")
    void download(@PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal ActiveSession session,
                  HttpServletResponse response) {
        Scope scope = scope(org, session);
        var download = documents.download(scope, id);
        try (var object = download.content()) {
            Item item = download.item();
            if (object.length() != item.sizeBytes()) throw new StorageService.Unavailable(null);

            documents.checkDownload(scope, id);
            response.setContentType(item.contentType());
            response.setContentLengthLong(item.sizeBytes());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(item.filename(), StandardCharsets.UTF_8).build().toString());

            byte[] buffer = new byte[64 * 1024];
            long remaining = item.sizeBytes();
            var output = response.getOutputStream();
            while (remaining > 0) {
                if (remaining != item.sizeBytes() && (item.sizeBytes() - remaining) % AUTHORIZATION_WINDOW == 0) {
                    documents.checkDownload(scope, id);
                }
                int count = object.stream().readNBytes(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count == 0) throw new IOException("Stored object ended early");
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
            response.reset();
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
