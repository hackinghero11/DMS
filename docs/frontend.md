# Folio workspace · Sprint 8

See the [desktop and mobile explorer](demo.md#recreate-the-screenshots) and [one-command stack startup](../README.md#quick-start-on-windows-or-linux). The My files root requests and shows your own logical usage, including versions and trash, and the upload limit. Repeated restores consume no additional bytes. A full organization can reject an upload even when your own usage is low. Folder, shared, search and filtered views skip the aggregate. An unavailable usage request does not block the file list.

## Start on Windows

Start Docker Desktop. Use an existing checkout with a configured private `.env`, local storage, JDK 21+, Node 24 and npm 11. For a fresh setup, follow the [repository setup](../README.md#run-locally) to generate credentials first. Preserve your existing volumes and configuration. Follow the [upgrade instructions](deployment.md#upgrade-and-rollback) before upgrading an existing installation.

From the project root in PowerShell, run the following. Stop any existing Vite process first. The frontend dependency installation includes the local font and icon packages. Flyway applies migrations through V13 at backend startup. Check the [PostgreSQL prerequisite](database.md#v7-governance) first. The Sprint 4.5 screenshots below predate the new controls.

```powershell
Push-Location backend
.\mvnw.cmd -B -ntp package
Pop-Location
if ($LASTEXITCODE) { throw 'Backend build failed' }
docker compose -f compose.yaml -f compose.backend.yaml up -d --build --wait
if ($LASTEXITCODE) { throw 'Compose startup failed' }
$port = (docker compose -f compose.yaml -f compose.backend.yaml port backend 8080).Split(':')[-1]
$env:DMS_DEV_API_TARGET = "http://127.0.0.1:$port"
npm.cmd --prefix frontend ci
if ($LASTEXITCODE) { throw 'Dependency installation failed' }
npm.cmd --prefix frontend run dev
```

Open [Folio](http://127.0.0.1:5173) and [Mailpit](http://127.0.0.1:8025) with the default local mail settings. The port lookup handles development machines where 8080 is unavailable. Stop Vite with Ctrl+C and run `docker compose -f compose.yaml -f compose.backend.yaml stop` to retain your data.

## Use the workspace

- Choose a workspace from Dashboard. Use the organization selector to switch, create or join. Open **People & teams** for invitations, roles, team and department assignments.
- Use **My files** for all visible resources. **Shared with me** narrows the view to non-owned items. Press Ctrl+K or Command+K to focus search and Enter to search filenames within the active organization and view. Escape clears a focused search. Private ancestors do not appear in navigation.
- Open a folder by name. Choose **New folder** or **Upload** where permitted. Drop multiple supported files into the explorer to queue them. Keep the current view open until the upload completes.
- Open a file to see its details. Use the three-dot button, right-click or Shift+F10 on an item for actions. Arrow keys navigate the menu. Escape dismisses it. Choose **Share** for direct grants or **Version history** for historical downloads and version submission.
- Select individual rows or cards using checkboxes. **Select files on page** selects the current file page. Move a selection of owned files, or remove items with DELETE. Review the confirmation carefully. Files are archived and empty folders are deactivated. Operations are sequential and can partially succeed. A new page or refresh clears selection.
- Use the refresh button after membership or grant changes. Use the moon or sun to change theme. The sidebar, layout and theme are the only persisted preferences.

## Rendered screens

Captured with synthetic data using the local Playwright suite. [Desktop sign-in](screenshots/sign-in.png) · [Mobile sign-in](screenshots/sign-in-mobile.png) · [Desktop explorer](screenshots/files-desktop.png) · [Mobile explorer](screenshots/files-mobile.png) · [Dark list](screenshots/files-dark.png) · [People](screenshots/people.png) · [Sharing](screenshots/sharing.png)

## Scope and limits

Folder and file pages are independent. Only documents support filename search and sorting. The API supplies a next offset instead of a total. There is no search across organizations, full-text search, live revocation notification, atomic batch endpoint or protected thumbnail API. Icons identify file types without requesting content. A download uses the authenticated API. Browsers without the native file picker may buffer the downloaded file in memory before saving it via a short-lived browser-local blob URL. No storage URL is sent to the client.

An operation already accepted by the server can complete after navigation. Queued batch entries stop when the explorer unmounts. Background-tab logout and account changes use BroadcastChannel where available. Revocation outside the current browser takes effect on subsequent server checks. Previously rendered information can remain until refresh. No browser can recall downloaded copies.

## Browser verification

Use a disposable development stack with Mailpit. After installing dependencies, run `npm.cmd --prefix frontend run build`. In the frontend folder install Chromium with `npx.cmd playwright install chromium` and run `npm.cmd test` with the API proxy target set as above. Set `FOLIO_SCREENSHOTS=1` only for a synthetic local run to regenerate the guide images. The tests create real accounts, memberships and files in the configured test stack.

## Sprint 5 walkthrough

1. Upload a synthetic text file at the root of My files. Open its details and add comma-separated tags. Select a level and save. Review the grant removal warning before selecting CONFIDENTIAL or RESTRICTED. Move nested documents to the root first.
2. Combine the filename search with **Filters** for tag, owner email, type, class and inclusive UTC dates. Remove a chip or use **Clear filters**. Shared with me also enforces its non-owner filter.
3. As organization OWNER open **Audit log**, filter by action, actor UUID or outcome and expand an entry for its target and request reference. **Export page** downloads fresh authorized JSON. Store it securely. A private document belonging to another user stays invisible until shared.
4. If the upload is blocked, do not retry the same file as a different type. If checks are temporarily unavailable, contact the operator or retry after recovery. A throttled request must wait for the rate window.

## Sprint 6 walkthrough

1. Choose **Version history** from a file's actions, upload a revision, and compare sizes and SHA-256 values. **Restore version** makes a new current revision. Links to the previous revision close on success. If verification fails, keep the current version and contact the storage operator.
2. Choose **Archive**, confirm, then check **Recycle bin**. **Restore file** returns the document privately to My files. **Delete forever** requires confirmation and queues all stored versions for removal. The browser sends the archive timestamp with either action. Check the refreshed list if the archive changed.
3. Under **Share**, select a recipient, set an optional UTC expiry and choose READ alone, then clear **Allow download** for details-only access. Other independent grants may still permit downloads. Check **Activity** for recent visible changes.
4. For member links, open **Share → Sharing links**. Choose lifetime, password and download access. Refresh the file list if the document changed during sharing. Copy the private link immediately. Members should sign in before opening it. A recipient who signs in later must reopen the original link.
5. For external access, an organization OWNER opens **People & teams → Members → External sharing policy** and confirms enabling external links. The document owner sets PUBLIC in file details and explicitly selects the anonymous option when creating the link. Test with a separate browser profile. Use **Revoke link** or disable external links for the whole organization.
