# AniMend Developer Guide: Incremental Catalogue Updates, Releases & Architecture

This document covers technical architecture, release workflows, backward compatibility rules, and build/test commands for AniMend (`com.drxgon.animend`, `Realhalimhote/Animend-2.0`).

---

## 1. Architecture Overview

- **Current Baseline:** App `versionCode = 4`, `versionName = "2.2"`, `minSdk = 24`, `targetSdk = 36`.
- **Database (`AniMendDatabase`, Room schema v3):**
  - Exported schemas live in `app/schemas/com.example.data.local.AniMendDatabase/` (`2.json`, `3.json`).
  - `MIGRATION_2_3` adds `franchiseId`, `installmentOrder`, `isActive` (`DEFAULT 1`), `supersededByAnimeId`, `metadataSource`, and `metadataUpdatedAt` to `anime`, plus `anime_relations`, `catalog_sync_state` (`id = 1`), and `applied_catalog_packages` without touching `watchlist_entries` or cached `coverUrl`s.
  - All active browse, FTS4/LIKE search, facet, and recommendation queries filter `isActive = 1`; personal `WatchlistDao`, detail lookup, and backup ID validation preserve deactivated entries.
  - **Scope Policy:** Supported types are `TV`, `Movie`, `OVA`, `ONA`, `Special`. Non-anime entries (`Music`, `PV`, `CM`, `Promo`, `Promotional`, `Commercial`, `Advertising`) are excluded from active delta ingestion.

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
- **Preservation Guarantees:** Applied atomically in a single Room transaction (`minSdk 24+`), preserving `watchlist_entries`, `UserPreferences` (DataStore), and locally cached `coverUrl` values when `coverUrl` is omitted or explicitly `null`.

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
   - When publishing sequence `N > 2` (e.g., `seq 3`), pass all still-supported prior snapshots to `tools/catalog_publisher.py generate --previous seq1.json --previous seq2.json --current seq3.json` so baseline installs still at `seq 1` and upgraded installs at `seq 2` can both upgrade directly to `seq 3` from the latest release.
3. **When an APK Upgrade Is Required:**
   - Any future catalogue change introducing new Room columns, new `AnimeRelationType` enum values, or `deltaFormatVersion > 1` **must** raise `minAppVersionCode` in both the delta manifest and remote manifest to the first APK `versionCode` supporting those changes (e.g., `5+`).
   - Older clients (`versionCode 3` or `4`) cleanly reject incompatible packages with `CatalogUpdateFailure.IncompatibleAppVersion` without mutating Room data or sequence state, while legacy maintenance packages can optionally cap `maxAppVersionCode`.

---

## 4. Generating, Acquiring, Reconciling, and Publishing Catalogue Updates

### Upstream Acquisition & Initial CSV Reconciliation (`tools/cedya77_source.py`)
AniMend integrates with [`cedya77/anime-offline-database`](https://github.com/cedya77/anime-offline-database) via standard-library-only Python modules (`tools/cedya77_source.py`, `tools/catalog_publisher.py`, `tools/catalog_release_planner.py`):
- **Upstream Release Retrieval (`fetch-cedya77`):**
  - Queries GitHub Release metadata (`releases/tags/latest`) to inspect asset digest (`sha256`), size, release tag, and JSONL line-1 metadata (`$schema` revision tag e.g. `2026-49`, `lastUpdate`, `repository`, `license`).
  - Compares the remote asset SHA-256 against `sourceMetadata.upstreamAssetSha256` from the latest recovered GitHub Release snapshot and skips downloading the full `anime-offline-database.jsonl` asset (`~61.5 MB`) whenever unchanged.
  - Downloads via bounded HTTPS streaming to a temp file, verifies byte size and SHA-256, validates every entry against `schemas/anime-offline-database.jsonl.schema.json`, and cleans temporary files on any failure without disturbing previously valid snapshots.
- **Identifier, Scope & Status Normalization:**
  - Matches records strictly via `myanimelist.net/anime/<id>` in `sources`; entries lacking a MAL ID (`7,572` in `2026-49`) or listing multiple distinct MAL IDs (`16` ambiguous entries) are tracked in the reconciliation report and skipped safely rather than invented or merged arbitrarily.
  - Preserves exact airing statuses (`FINISHED -> "Finished Airing"`, `ONGOING -> "Currently Airing"`, `UPCOMING -> "Not yet aired"`, `UNKNOWN -> null`) and seasons (`UNDEFINED -> null`), without fabricating missing premiere years or episode counts (`episodes == 0 -> null`).
  - Excludes `UNKNOWN` types as well as non-anime `Music` / `PV` / `CM` / `Promotional` / `Advertisement` entries folded under cedya77 `SPECIAL` (or `pv`/`cm`/`commercial` tags), while keeping genuine `TV`/`Movie`/`OVA`/`ONA`/`Special` anime (including music-themed TV/Movie series).
  - Sets `coverUrl = null` on all ingested records so third-party artwork CDN URLs are never redistributed.
- **Initial CSV Reconciliation (`reconcile-initial`):**
  - Parses `app/src/main/assets/anime_full_dataset.csv` identically to `AnimeCsvParser` (`28,820` valid baseline entries).
  - Preserves all bundled CSV records intact (never removes CSV-only records and never overwrites curated CSV metadata on overlap, logging status/type/title conflicts cleanly in the report) while adding eligible missing single-MAL entries (`1,906` entries in `2026-49`, bringing the reconciled baseline to `30,726` active + archived entries).
  - Because Android APK v2.1.1+ and v2.2 installs initialize Room from the bundled CSV at `catalogSequence = 1`, the planner publishes initial enrichment as `seq 1 (CSV baseline) -> seq 2 (reconciled CSV + cedya77)`, and subsequent weekly runs recover `seq 2+` (plus `seq 1`) to emit cumulative multi-base deltas.

### Local Publisher CLI (`tools/catalog_publisher.py`)
Python 3.9+ standard library only (zero external dependencies).

```bash
# Run all publisher, weekly planner, and cedya77 acquisition/reconciliation unit tests
python3 -m unittest discover -s tools -p "test_*.py" -v

# Fetch & verify latest cedya77 JSONL release locally
python3 tools/catalog_publisher.py fetch-cedya77 \
  --dest build/cedya77_cache/anime-offline-database.jsonl

# Run initial CSV reconciliation against a downloaded cedya77 JSONL snapshot
python3 tools/catalog_publisher.py reconcile-initial \
  --csv app/src/main/assets/anime_full_dataset.csv \
  --jsonl build/cedya77_cache/anime-offline-database.jsonl \
  --snapshot-out build/tmp_reconcile/reconciled_baseline_seq1.json \
  --report-out build/tmp_reconcile/reconciliation_report.json \
  --markdown-out build/tmp_reconcile/reconciliation_report.md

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

### Dedicated GitHub Actions Workflow (`.github/workflows/publish-catalogue.yml`)
- **Separated from APK builds:** APK builds live in `.github/workflows/build-apk.yml`; catalogue updates run via `publish-catalogue.yml` independently without requiring an APK rebuild.
- **Weekly Schedule + Manual Dispatch:**
  - `schedule`: Runs every **Sunday at 03:00 UTC** (`cron: "0 3 * * 0"`) with `--source-mode auto`, automatically fetching/validating `cedya77/anime-offline-database` in runner temp space (unless overridden by `vars.CATALOG_SOURCE_SNAPSHOT_PATH`).
  - `workflow_dispatch`: Preserves manual `snapshot` synthetic dry-run (`dry_run: true`, `release_channel: test`) testing inputs and exposes optional `source_mode: cedya77` for on-demand acquisition dry-runs.
  - `concurrency`: Uses group `animend-catalog-publisher-${{ github.ref }}` with `cancel-in-progress: false` so runs never overlap or abort mid-publish.
- **Licensing & Provenance Gate (`tools/catalogue_source_policy.json`):**
  - Production publishing stays **`blocked`** by default until `productionPublishingEnabled: true`, `provenanceAudit.status: "approved"`, all four verification flags (`redistributionRightsVerified`, `attributionRequirementsVerified`, `provenanceVerified`, `noticeUpdated`), and attribution/legal sign-off are committed in `tools/catalogue_source_policy.json`.
  - Scheduled runs automatically default to validation/dry-run mode while the licensing gate is closed and surface upstream status, reconciliation counts, and the exact `blocked` reason in `$GITHUB_STEP_SUMMARY`.
  - Activating live production publishing also requires repository variable `vars.CATALOG_PRODUCTION_PUBLISHING_APPROVED == 'true'` (plus `confirm_production_publish = PUBLISH_PRODUCTION_CATALOG` on manual production dispatches). Synthetic fixture paths or `"synthetic-fixture"` records are rejected on production.
- **Cross-Run State Recovery & No-Op Skipping:**
  - Published catalogue releases attach `animend-catalog-snapshot.json` (preserving `sourceMetadata` with `upstreamRevision` and `upstreamAssetSha256`) and `animend-catalog-snapshot.sha256` alongside `animend-catalog-manifest.json` and `*-delta.json` so subsequent weekly runs reliably recover prior snapshots and monotonic sequences directly from GitHub Releases.
  - Identical upstream SHA-256 digests or zero meaningful anime/relation diffs skip delta generation and publication cleanly (`publicationOutcome: skipped` or `blocked` when provenance gate is closed).
- **Least Privilege & Isolation:** Top-level job uses `contents: read`; `publish-catalogue-release` (`contents: write`) executes only when `should_publish == 'true'`, keeps `catalog-test-seq-*` prereleases isolated from `catalog-seq-*` production releases, and refuses to overwrite any existing release tag.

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
