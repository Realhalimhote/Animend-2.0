# AniMend Catalogue Provenance & Licensing Status

## 1. Bundled Baseline Dataset (`app/src/main/assets/anime_full_dataset.csv`)
- **Role:** Ships as the offline baseline database imported into Room (`catalog_sync_state` sequence `1`) on first launch.
- **Record Scope:** Contains anime metadata entries; non-anime promotional/music entries (`Music`, `PV`, `CM`) are excluded from active incremental ingestion and remediation policies.
- **Status:** Preserved unchanged in-app for offline baseline initialization.

## 2. External Provider Audit Status (`cedya77/anime-offline-database`)
- **Audit State:** **Unresolved / Blocked for Automated Publication.**
- Bulk automated acquisition and redistribution of `cedya77/anime-offline-database` (or derived bulk catalogue releases) has **not** been cleared for redistribution rights, upstream source attribution granularity, or downstream metadata licensing compliance.
- **Enforcement in Repository:**
  - `.github/workflows/publish-catalogue.yml` defaults to `dry_run: true` using controlled synthetic test fixtures (`tools/fixtures/snapshot_seq*.json`) solely for schema, checksum, and parser verification.
  - No `cedya77/anime-offline-database` fetcher or bulk remediation release pipeline is enabled.
  - Do **not** publish real or bulk-derived catalogue delta releases via `publish-catalogue.yml` until the provider provenance and licensing audit is formally completed and documented here and in `NOTICE.md`.

## 3. Artwork Lookup Services (Online Only)
- Cover posters are resolved on demand client-side via public **AniList GraphQL** (`graphql.anilist.co`) and **Jikan** (`api.jikan.moe`) APIs when the user has connectivity, and are cached locally by Coil and Room (`coverUrl`). Cover URLs are not bulk-redistributed in bundled assets or test fixtures.
