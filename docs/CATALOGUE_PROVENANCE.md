# AniMend Catalogue Provenance & Licensing Status

## 1. Bundled Baseline Dataset (`app/src/main/assets/anime_full_dataset.csv`)
- **Role:** Ships inside the APK as the offline baseline database imported into Room (`catalog_sync_state` sequence `1`, `28,820` valid records out of `28,822` CSV data rows; `2` malformed CSV rows skipped by `AnimeCsvParser`).
- **Record Scope:** Contains anime metadata entries; non-anime promotional/music entries (`Music`, `PV`, `CM`) are excluded from active incremental ingestion and remediation policies.
- **Preservation & Redistribution Boundary:** Preserved intact in-app for offline baseline initialization and user watchlist integrity. Because its Kaggle-derived origin has not been cleared for bulk redistribution as a standalone release archive, it is **not** republished wholesale as a GitHub Release asset.

## 2. Upstream Source Inspection: `cedya77/anime-offline-database`
- **Repository:** `https://github.com/cedya77/anime-offline-database` (derived from `manami-project/anime-offline-database`).
- **Release Distribution & Schema:** Upstream assets are published weekly as GitHub Release assets under rolling tag `latest` (and weekly tags `<YYYY>-<WW>`, e.g., `2026-49`), specifically `anime-offline-database.jsonl`, validated against `schemas/anime-offline-database.jsonl.schema.json`. Line 1 carries metadata (`$schema`, `license`, `repository`, `scoreRange`, `lastUpdate`); subsequent lines carry anime objects (`sources`, `title`, `type`, `episodes`, `status`, `animeSeason`, `picture`, `thumbnail`, `synonyms`, `studios`, `producers`, `relatedAnime`, `tags`, optional `duration` and `score`).
- **License Terms Verified in Repository:**
  - **Open Data Commons Open Database License (ODbL) v1.0** covering the compiled database (`LICENSE`).
  - **Database Contents License (DbCL) v1.0** covering database contents.
  - Requires clear attribution to **both** `cedya77/anime-offline-database` and `manami-project` when redistributed, Share-Alike obligations for adapted/derivative databases published publicly (meaning any publicly distributed adapted/merged database release assets must be offered under an ODbL v1.0-compatible license without DRM/TPM), and explicit upstream metadata caveats.
- **Third-Party Metadata Provider & Artwork Caveats:**
  - Upstream `README.md` explicitly notes: *"Individual metadata providers hold their own rights over the data they publish. This dataset records identifiers and the relationships between them."*
  - Upstream `picture` and `thumbnail` URLs point to third-party provider CDNs (e.g., MyAnimeList/AniList CDNs) and are **not** covered by ODbL redistribution grants. Accordingly, AniMend's ingestion pipeline **strips `picture`/`thumbnail` (`coverUrl = null`)** and never redistributes cover image URLs.
- **Audit State:** **Implemented & Validated in Dry-Run Mode; Automated Production Publication Remains Blocked Pending Maintainer Legal Sign-Off.**
  - Required approvals before flipping `tools/catalogue_source_policy.json`:
    1. Maintainer/legal confirmation of ODbL v1.0 Share-Alike compliance for published derivative delta/snapshot release assets (`animend-catalog-manifest.json`, `*-delta.json`, `animend-catalog-snapshot.json`).
    2. Explicit verification of acceptable scope regarding third-party metadata provider terms (titles/episodes/statuses/tags extracted vs excluded).
    3. Finalized user-facing attribution placement in `NOTICE.md` / in-app credits for `cedya77/anime-offline-database` and `manami-project`.
    4. Setting `productionPublishingEnabled: true`, `provenanceAudit.status: "approved"`, all four verification flags to `true`, `approvedAt`/`approvedBy`, and repository variable `CATALOG_PRODUCTION_PUBLISHING_APPROVED = "true"`.

## 3. Repository Gate Enforcement
- `tools/catalogue_source_policy.json` sets `productionPublishingEnabled: false`, `provenanceAudit.status: "blocked"`, `sourceSnapshot.sourceType: "cedya77"`, and `baselineCsvPath: "app/src/main/assets/anime_full_dataset.csv"`.
- `.github/workflows/publish-catalogue.yml` runs automated `cedya77` acquisition, schema validation, reconciliation, and dry-run delta validation on the weekly schedule (Sunday 03:00 UTC), while blocking live production release creation and surfacing the exact `blocked` reason in `$GITHUB_STEP_SUMMARY`.
- Synthetic fixtures (`tools/fixtures/snapshot_seq*.json`) are strictly prohibited from production releases by `tools/catalog_release_planner.py`.

## 4. Artwork Lookup Services (Online Only)
- Cover posters are resolved on demand client-side via public **AniList GraphQL** (`graphql.anilist.co`) and **Jikan** (`api.jikan.moe`) APIs when the user has connectivity, and are cached locally by Coil and Room (`coverUrl`). Cover URLs are never bulk-redistributed in bundled assets, upstream snapshots, or delta packages.
