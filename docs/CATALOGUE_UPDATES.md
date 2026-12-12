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

## 4. Generating, Validating, and Publishing Catalogue Updates

### Local Publisher CLI (`tools/catalog_publisher.py`)
Python 3.9+ standard library only (zero external dependencies).

```bash
# Run publisher unit tests
python3 -m unittest discover -s tools -p "test_*.py" -v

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
  - `schedule`: Runs every **Sunday at 03:00 UTC** (`cron: "0 3 * * 0"`).
  - `workflow_dispatch`: Preserves manual dry-run (`dry_run: true`) and test-channel (`release_channel: test`) testing inputs.
  - `concurrency`: Uses group `animend-catalog-publisher-${{ github.ref }}` with `cancel-in-progress: false` so runs never overlap or abort mid-publish.
- **Licensing & Provenance Gate (`tools/catalogue_source_policy.json`):**
  - Production publishing stays **`blocked`** by default until `productionPublishingEnabled: true`, `provenanceAudit.status: "approved"`, all four verification flags (`redistributionRightsVerified`, `attributionRequirementsVerified`, `provenanceVerified`, `noticeUpdated`), attribution metadata, and a real non-fixture source snapshot are verified and committed in `tools/catalogue_source_policy.json`.
  - Scheduled runs automatically default to validation/dry-run mode while the licensing gate is closed and surface the `blocked` reason in `$GITHUB_STEP_SUMMARY`.
  - Activating live production publishing also requires repository variable `vars.CATALOG_PRODUCTION_PUBLISHING_APPROVED == 'true'` (plus `confirm_production_publish = PUBLISH_PRODUCTION_CATALOG` on manual production dispatches). Synthetic fixture paths or `"synthetic-fixture"` records are rejected on production.
- **Cross-Run State Recovery & No-Op Skipping:**
  - Published catalogue releases attach `animend-catalog-snapshot.json` and `animend-catalog-snapshot.sha256` alongside `animend-catalog-manifest.json` and `*-delta.json` so subsequent weekly runs reliably recover prior snapshots and monotonic sequences directly from GitHub Releases (never expiring Actions artifacts and without dirtying `main`).
  - Unchanged snapshots (zero meaningful anime/relation diffs after excluding `Music`/`PV`/`CM`) skip publication cleanly (`publicationOutcome: skipped`).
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
