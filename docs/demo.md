# Demonstrating Folio

Use the [quick start](../README.md#quick-start-on-windows-or-linux) on an isolated machine. Start with a clean shell so exported production variables cannot override Compose. The seed runs only when invoked, targets fixed loopback ports and verifies registrations through Mailpit. It uses the real HTTP endpoints. Repeating it creates more data and replaces your local sign-in file. Keep that file private. Do not expose the demo stack or inbox to the internet.

## Presentation sequence

1. Register a new fictional address under example.test. Retrieve its verification link in the local inbox, confirm using the registration password and sign in. Create a workspace. Switch to the seeded owner in a separate browser profile.
2. Compare **Aurora Research** and **Juniper Studio**. In Aurora, open **People & teams** and inspect the Research department and Field team. Use the peer account in another profile.
3. Open **Field studies**. Upload a new UTF-8 text file and navigate back with breadcrumbs. The team has inherited READ. Confirm that the peer sees the file and cannot edit it. Search for Survey, inspect the three history entries and download the restored revision. Run the automated checks before adding further revisions.
4. Find **Expedition summary** by its fieldwork tag. Inspect INTERNAL classification and the individual one-day grant with downloads disabled. Review activity and the owner's **Audit log**. Restore Old itinerary from the recycle bin. Compare the owner byte count before and after restore.
5. Compare logical and physical bytes with [the operator report](storage.md#storage-budgets). Survey and Expedition summary contain identical synthetic bytes with different permissions. Wait for background maintenance. Narrow the viewport, open navigation and try keyboard menus.

## Recreate the screenshots

With a fresh seeded demo running and frontend dependencies installed via `npm ci` from frontend, run `npx playwright install chromium` there. Return to the repository root and run `node frontend/preview-demo.mjs`. It signs in, checks for horizontal overflow and writes the following images. Only publish synthetic screenshots.

[Desktop, 1366 × 840](screenshots/sprint8-1366.png) · [Mobile, 390 × 844](screenshots/sprint8-390.png)

## Optional local object-store exercise

Run after the local seed. Keep the same project name and volumes. The bundled MinIO build targets AMD64. Its internal credentials and automatic bucket initialization are exclusive to this disposable demo.

```sh
docker compose --env-file .env.demo -p folio-rc8 -f compose.release.yaml -f compose.demo.yaml -f compose.demo-minio.yaml up -d --build --wait --wait-timeout 200
node ops/demo.mjs check
node ops/demo.mjs append
```

The first check reads the original local revision after changing defaults. Append writes Adapter sample via S3 and stores its ID in `.env.demo-extra` for the [recovery exercise](backup.md). Continue including the MinIO override while any S3 references exist.
