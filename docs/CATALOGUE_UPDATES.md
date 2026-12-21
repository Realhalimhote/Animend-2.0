# AniMend Developer Guide: Incremental Catalogue Updates, Releases & Architecture

This document covers technical architecture, manual Wikidata CC0 release workflows, backward compatibility rules, and build/test commands for AniMend (`com.drxgon.animend`, `Realhalimhote/Animend-2.0`).

---

## 1. Architecture Overview

- **Current Baseline:** App `versionCode = 4`, `versionName = "2.2"`, `minSdk = 24`, `targetSdk = 36`.
- **Database (`AniMendDatabase`, Room schema v3):**
  - Exported schemas live in `app/schemas/com.example.data.local.AniMendDatabase/` (`2.json`, `3.json`).
  - `MIGRATION_2_3` adds `franchiseId`, `installmentOrder`, `isActive` (`DEFAULT 1`), `supersededByAnimeId`, `metadataSource`, and `metadataUpdatedAt` to `anime`, plus `anime_relations`, `catalog_sync_state` (`id = 1`), and `applied_catalog_packages` without touching `watchlist_entries`.
  - All active browse, FTS4/LIKE search, facet, and recommendation queries filter `isActive = 1`; personal `WatchlistDao`, detail lookup, and backup ID validation preserve deactivated entries.
  - **Scope & Content Filtering:** Supported formats are `TV`, `Movie`, `OVA`, `ONA`, `Special`. Non-anime entries (`Music`, `PV`, `CM`, `Promo`, `Promotional`, `Commercial`, `Advertising`) are excluded from active delta ingestion, and explicit-content filtering (`explicit_genres`, `Hentai`/`Erotica`, `Rx`) remains enforced across feeds and search.
- **UI Presentation:** Cover art is drawn locally in Jetpack Compose as genre-tinted editorial title cards (title, release year, format, and primary genre), and generated one-line Wikidata synopses render as compact facts summaries.

---

## 2. Package & Manifest Contracts

### Delta Package (`animend-catalog-delta` v1)
Implemented by `CatalogDeltaStreamParser`, `CatalogDeltaCodec`, `CatalogDeltaApplier`, and `tools/catalog_publisher.py`:
- `manifest`:
  - `format`: `"animend-catalog-delta"`
  - `formatVersion`: `1`
  - `packageId`, `packageVersion`, `requiredBaseCatalogVersion`, `targetCatalogVersion`, `minCompatibleAppVersionCode`
  - `payloadSha256`: canonical sectioned SHA-256 (`SectionedDeltaDigester` over `inserts`, sparse `patches`, `deactivations`, `relations`)
  - `counts`: `{ inserts, patches, deactivations, relations }`
  - `releaseNotes`
- `operations`: `{ inserts, patches, deactivations, relations }`
- **Preservation Guarantees:** Applied atomically in a single Room transaction (`minSdk 24+`), preserving `watchlist_entries`, `UserPreferences` (DataStore), and any legacy nullable columns (`coverUrl` is emitted as `null` for Wikidata rows and omitted from sparse patches).

### Remote Release Manifest (`animend-catalog-manifest` v1)
Implemented by `RemoteCatalogManifestParser` and `RemoteCatalogManifestCodec`:
- Top-level: `format` (`"animend-catalog-manifest"`), `manifestVersion` (`1`), `latestCatalogSequence` (`>= 1`), optional `publishedAt`, `releaseTag`, `notes`, and `packages` array.
- Each `RemoteDeltaPackageDescriptor` contains:
  - `packageId`, `packageVersion`, `deltaFormat`, `deltaFormatVersion`
  - `requiredBaseSequence`, `targetSequence`
  - `minAppVersionCode`, `maxAppVersionCode` (nullable)
  - `assetName` (single filename), `downloadUrl` (`https://`), `sizeBytes` (delta file byte length), `sha256` (SHA-256 hex of the **delta file bytes**, distinct from `CatalogDeltaManifest.payloadSha256` inside the delta JSON).

### Release Discovery & Test-Release Isolation (`GitHubCatalogReleaseClient`)
- Queries public `GET /repos/{owner}/{repo}/releases?per_page=10` (no tokens or secrets embedded).
- Skips APK-only releases that lack `animend-catalog-manifest.json`.
- When `includePrereleases = false` (production builds), excludes:
  1. `draft == true`
  2. `prerelease == true`
  3. Any tag matching test/prerelease tokens (`catalog-test-*`, `test-*`, `-test`, `-alpha`, `-beta`, `-rc`, `prerelease`, `staging`), even if `prerelease` was accidentally left `false`.
- Streaming downloader (`StreamingCatalogDownloader`) writes to `.delta.tmp` using an `8 KiB` buffer, enforces `Content-Length`, `sizeBytes`, and `maxPackageBytes` (`16 MiB`), verifies file byte SHA-256, runs two-pass streaming delta validation, and cleans up temporary files on any failure.
- Scheduling (`CatalogUpdateScheduler` + `CatalogUpdateWorker`) enforces baseline verification readiness, 24h periodic checks, first-launch check, and end-to-end mutex serialization across background workers and **Home** / **Discover** pull-to-refresh.

---

## 3. Backward Compatibility Policy

1. **Catalogue-Only Updates Without APK Upgrades:**
   - Supported app versions **v2.1.1** (`versionCode = 3`) and **v2.2** (`versionCode = 4`) share Room schema v3 and `animend-catalog-delta` v1.
   - Standard metadata patches, new entries, deactivations, and `anime_relations` updates target `minAppVersionCode = 3` (leaving `maxAppVersionCode = null`) so existing installs continue receiving catalogue updates without reinstalling the app.
2. **Multi-Base Cumulative Manifests:**
   - `CatalogUpdateCoordinator` selects the descriptor matching `pkg.requiredBaseSequence == localCurrentCatalogVersion`.
   - When publishing sequence `N > 2` (e.g., `seq 3`), recovered prior snapshots plus the bundled baseline CSV (`seq 1`) are passed to `tools/catalog_publisher.py` so both fresh APK installs (`seq 1`) and intermediate installs (`seq 2`) upgrade directly to `seq 3` from the latest release.
3. **When an APK Upgrade Is Required:**
   - Any future catalogue change introducing new Room columns, new `AnimeRelationType` enum values, or `deltaFormatVersion > 1` **must** raise `minAppVersionCode` in both the delta manifest and remote manifest to the first APK `versionCode` supporting those changes (e.g., `5+`).

---

## 4. Generating and Publishing Updates from Wikidata (CC0)

### Collated Wikidata Source (`catalogue/animend_catalogue.csv` & `catalogue/animend_ids.csv`)
- `tools/collate_catalogue.py` collates **Wikidata (CC0 1.0)** entries into `catalogue/animend_catalogue.csv` and assigns permanent IDs in `catalogue/animend_ids.csv` (`animend_id` integers `1000001+` paired with display codes `AM-000001+` and `wikidata_qid`).
- **Contract Alignment with Android:** Because Android's `AnimeEntity.animeId` and `CatalogDeltaStreamParser` use positive integer primary keys (`anime_id` starting at `1000001`), CSV ingestion and delta JSON carry the permanent integer `animend_id` (`1000001+`) while normalizing CSV `season` values to match `AnimeCsvParser.kt`.
- **Immutable IDs & Soft Deactivations:** Every active `anime_id` is verified against `catalogue/animend_ids.csv`. Existing IDs never change; titles removed from `catalogue/animend_catalogue.csv` emit `operations.deactivations` (`isActive = false`) so user watchlists stay intact.
- **5% Shrink Guard:** If active eligible entries drop by more than `5%` (`SHRINK_LIMIT = 0.05`) compared to the latest baseline or previous published release, `catalog_publisher.py` and `catalog_release_planner.py` fail closed and block publication.
- **Incremental Collation & State (`catalogue/collation_state.json`, `--mode auto|incremental|full`):**
  - Weekly runs default to `--mode auto`, reading `catalogue/collation_state.json` (`last_run_utc`, `last_full_refresh_utc`, `script_fingerprint`, `manual_qids`, `discovered_qid_count`).
  - `auto` switches to `full` whenever the state file is missing/corrupt, the SHA-256 fingerprint of `tools/collate_catalogue.py` changed, `last_full_refresh_utc` is older than `28` days, or the existing catalogue/registry cannot be read; otherwise it runs `incremental`.
  - In `incremental` mode, the script runs discovery (QIDs only), checks `schema:dateModified` against `last_run_utc - 3 days`, and fetches details, title fallbacks, and enrichment **only** for new QIDs, recently modified QIDs, `manual.csv` / prior `manual_qids`, and `todo.csv` QIDs. Every other existing title is copied byte-for-byte from `animend_catalogue.csv`, and removed QIDs are dropped from the catalogue while keeping their permanent ID in `animend_ids.csv`.
  - **Known Incremental Limitation:** Changes on *related* Wikidata items (for example, a source work's genres, a magazine's demographic, or franchise links) and global sitelinks popularity rank shifts greater than 100 places for otherwise unchanged items are not detected during incremental runs; they are picked up by the monthly full refresh (or by triggering `--mode full`).
- **Stable Popularity:** When a title already exists in the previous catalogue, its `popularity` value is preserved unless its newly computed sitelinks rank shifts by more than `100` places. New titles receive their computed rank (or append after existing ranks during incremental runs until the next full refresh). Ranks need not be unique; AniMend breaks ties by `animeId`.

### Local Publisher CLI (`tools/catalog_publisher.py`)
Python 3.9+ standard library only (zero external dependencies).

```bash
# Run all catalogue collation, publisher, planner, and shrink-guard Python tests
python3 -m unittest discover -s tools -p "test_*.py" -v

# Plan & dry-run a delta package directly from catalogue/animend_catalogue.csv against the bundled baseline
python3 tools/catalog_publisher.py plan \
  --trigger-type manual \
  --source-mode wikidata \
  --catalogue-csv catalogue/animend_catalogue.csv \
  --baseline-csv app/src/main/assets/anime_full_dataset.csv \
  --id-registry catalogue/animend_ids.csv \
  --output-dir build/tmp_catalog_dist \
  --report-out build/tmp_catalog_report.json \
  --dry-run \
  --auto-sequence \
  --write-snapshot-state

# Generate and validate a controlled synthetic test delta (seq 1 -> 2)
python3 tools/catalog_publisher.py generate \
  --previous tools/fixtures/snapshot_seq1.json \
  --current tools/fixtures/snapshot_seq2.json \
  --output-dir build/tmp_catalog_dist \
  --package-id synthetic-delta \
  --package-version 1 \
  --min-app-version-code 3 \
  --release-channel test

# Validate any generated output directory (manifest, sizes, file SHA-256, canonical payload SHA-256)
python3 tools/catalog_publisher.py validate --output-dir build/tmp_catalog_dist
```

### Manual-Only GitHub Actions Workflow (`.github/workflows/publish-catalogue.yml`)
- **Separated from APK builds:** APK builds live in `.github/workflows/build-apk.yml`; catalogue updates run manually via `publish-catalogue.yml` without rebuilding the APK.
- **Manual Dispatch Only (`workflow_dispatch`):**
  - No `schedule:` / `cron` triggers exist; every catalogue release is triggered explicitly by a maintainer.
  - Supports `source_mode: wikidata` (default, ingesting `catalogue/animend_catalogue.csv` + `catalogue/animend_ids.csv`) and `source_mode: snapshot` (for explicit fixture/JSON testing).
  - `concurrency`: Uses group `animend-catalog-publisher-${{ github.ref }}` with `cancel-in-progress: false`.
- **Provenance Gate & Publication Safeguards:**
  - `tools/catalogue_source_policy.json` authorizes only `wikidata-cc0` (`CC0-1.0`).
  - Live `production` publishing (`dry_run=false`) requires repository variable `vars.CATALOG_PRODUCTION_PUBLISHING_APPROVED == 'true'` plus confirmation phrase `PUBLISH_PRODUCTION_CATALOG`, and rejects synthetic fixtures.
  - Identical snapshots skip publication cleanly (`publicationOutcome: skipped`), and drops >5% abort cleanly (`shrink_guard_blocked`).
- **Cross-Run State Recovery & Least Privilege:**
  - Published releases attach `animend-catalog-snapshot.json` + `animend-catalog-snapshot.sha256` alongside `animend-catalog-manifest.json` and `*-delta.json` for deterministic SHA-256-verified sequence recovery on future manual runs.
  - Validation job uses `contents: read`; `publish-catalogue-release` (`contents: write`) runs only when `should_publish == 'true'`, keeps `catalog-test-seq-*` isolated from `catalog-seq-*`, and refuses to overwrite existing tags.

---

## 5. Build, Signing & Verification Commands

```bash
# Build debug APK (uses debug.keystore)
./gradlew :app:assembleDebug --no-configuration-cache

# Run full Android JVM + Robolectric test suite
./gradlew :app:testDebugUnitTest --no-configuration-cache

# Run focused catalogue publishing, generator, and backward-compatibility tests
./gradlew :app:testDebugUnitTest \
  --tests "com.example.CatalogPackageGeneratorTest" \
  --tests "com.example.CatalogPublishingAndCompatibilityTest" \
  --tests "com.example.RemoteCatalogUpdateTest" \
  --tests "com.example.CatalogDeltaEngineTest" \
  --tests "com.example.CatalogSchemaMigrationAndBaselineTest" \
  --no-configuration-cache
```

Release builds (`:app:assembleRelease`) require `KEYSTORE_PATH` (or `my-upload-key.jks`, alias `upload`), `STORE_PASSWORD`, and `KEY_PASSWORD`, verified by `verifyReleaseSigningConfig` and CI secrets (`ANIMEND_RELEASE_*`).
