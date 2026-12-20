# Folio MVP demonstration

Use two separate browser profiles or a regular window and a private window. Two tabs can share a session. Use synthetic files and addresses on a local Mailpit configuration.

## Start the app

For a new checkout follow [local setup](../README.md#run-locally). For an existing Compose development installation using the same local volumes, take a paired backup of the database and storage before upgrading. Use the existing private `.env` and keep the same Compose project name. Stop old backend instances before upgrading to V9. Verify the [PostgreSQL extension](database.md#v7-governance) is available. From the repository root in PowerShell, after installing the dependencies in the README, run the following.

```powershell
docker compose -f compose.yaml -f compose.backend.yaml stop backend
Push-Location backend
.\mvnw.cmd -B -ntp package
Pop-Location
if ($LASTEXITCODE -ne 0) { throw 'Backend build failed' }
docker compose -f compose.yaml -f compose.backend.yaml up -d --build --wait
if ($LASTEXITCODE -ne 0) { throw 'Check the Compose services' }
$port = (docker compose -f compose.yaml -f compose.backend.yaml port backend 8080).Split(':')[-1]
$env:DMS_DEV_API_TARGET = "http://127.0.0.1:$port"
npm.cmd --prefix frontend run dev
```

This picks up a custom backend port. Restart an existing Vite process if its proxy target changed. Open [Folio](http://127.0.0.1:5173) after the API starts. The [local inbox](http://127.0.0.1:8025) receives development mail. If you use a different storage overlay, retain it and its credentials on upgrade. See [storage configurations](storage.md).

For the redesigned frontend, install the updated dependencies with `npm.cmd --prefix frontend ci` before starting Vite. See the [workspace guide](frontend.md) for navigation, shortcuts and screenshots.

## Demonstrate confidentiality

1. Register two users in separate profiles. Verify each mailbox and sign in. In profile A create an organization and invite B. In B accept the invitation code and open that organization.
2. In A open **My files** and create **Finance**. Inside it create **Review**. Upload `forecast.txt` to Review and a second, private `payroll.txt` to Finance. Use plain UTF-8 text.
3. In B open **My files**. Both folders and files should be absent. Searching for `payroll` returns no matches. Even promoting B to ADMIN does not reveal private files.
4. In A open the three-dot menu on forecast.txt and choose **Share**, choose B and save the default read permission. In B open **Shared with me**. The file is at the top level with metadata, history and download. Neither private folder appears. B cannot rename, archive or share it. In A edit the grant, allow **Rename and add content**, and save. Refresh B and upload another version. A can read both versions.
5. Revoke B’s file grant. In A create an Engineering department and Platform team through **Departments and teams**. Assign B to the department and then the team. In A share the **Review** folder with **Team → Engineering → Platform** for reading. In B refresh Shared with me and open Review. Its path starts there. Finance and payroll.txt remain hidden.
6. In A move forecast.txt from Review to the private Finance folder. B loses the inherited access. Move it back, then unassign B from Platform. Refresh B. The shared folder and file disappear. Share Review with the department to restore access. Remove that grant and verify access ends again.
7. To check broader sharing, grant a separate test folder to **Entire organization**. Every active member can now see it. Revoke the grant. To test delegated sharing, invite a third profile and give B **Share read access with individuals** on a file. B can pass READ to the third person. Removing B’s delegation also removes that downstream grant.

After each change refresh the recipient’s page. Already rendered information and previously downloaded files cannot be recalled. Never paste session credentials or email links into logs. The [API contract](api-contracts.md#sprint-4-permissions-and-discovery) and [test matrix](threat-model.md) cover direct requests and races beyond this demonstration.
