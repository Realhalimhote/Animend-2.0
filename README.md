# AniMend

Offline-first Android anime discovery, recommendation, and personal watchlist app built with Kotlin, Jetpack Compose, Room, and DataStore.

- **Application ID**: `com.drxgon.animend`
- **Current Version Baseline**: `2.2` (`versionCode = 4`)
- **Minimum / Target SDK**: Android 7.0 (`minSdk = 24`) / Android 16 (`targetSdk = 36`)
- **Repository**: `Realhalimhote/Animend-2.0`

## Core Features

- **Offline-First 28,820-Record Catalogue**: Imports the bundled `anime_full_dataset.csv` archive into a local Room SQLite database (`animend_catalog.db`, schema v3) with FTS4 (`anime_fts`) full-text search indexing, non-destructive cover-preserving upserts (`minSdk = 24` compatible), and crash-safe baseline initialization (`catalog_sync_state`).
- **Search Intelligence (`TitleSearchNormalizer` + FTS4)**: Case-insensitive, punctuation-normalized search supporting acronyms and common aliases (for example `aot`, `hxh`, `fmab`, `jjk`, `mha`, `bnha`, `sao`, `opm`, `re:zero`), multiplication-sign normalization (`x` ↔ `×`), relaxed plural matching, CJK substring fallback, and 7-tier relevance ranking.
- **Content-Based & Personalized Recommendations (`RecommendationEngine`)**:
  - Similar anime recommendations using dynamic weights across genres, themes, synopsis keywords, studios, demographics, format type, and rating quality, with franchise grouping (`normalizeFranchiseKey`) to cap duplicate franchise sequels/variants.
  - Similar Anime excludes `Watched` and `Watching` entries from the user's library (and normally excludes `Dropped`), keeps `Planned`, `On Hold`, and unwatchlisted titles eligible with candidate backfilling up to 14 items, reacts immediately to library status changes, and occasionally resurfaces at most one strong-affinity `Dropped` match labeled `Revisit`.
  - Home personalized recommendations driven by onboarding preferences plus positive watchlist signals (favourites, ratings `>= 7`, watched/watching entries), with the featured hero pick separated from the **Recommended For You** rail (including during cold-start `Top Rated` fallback) to avoid duplicate appearances.
- **Explicit-Content Onboarding & Content Preferences**:
  - Prompts every user once after the Room catalogue is ready (on fresh installs after genre/theme onboarding, and on upgrades for existing users who have not yet answered) with an explicit `Yes` / `No` choice—neither pre-selected—stored as a nullable DataStore preference (`includeExplicitContent: Boolean?`).
  - When disabled (`false`), excludes `Rx - Hentai` rated titles (regardless of genre) as well as `Hentai` and `Erotica` genres across Home rails, Personalized recommendations, Discover browse/search/facets, and Similar Anime while keeping non-explicit mature titles (`R - 17+`, `R+ - Mild Nudity` without explicit tags) available.
  - Can be changed at any time under **Profile → Content Preferences → Include explicit anime**, immediately refreshing Home, Discover, and Details results without re-triggering onboarding or resetting data.
- **Watchlist & Personal Archive**: Track status (`Planned`, `Watching`, `Watched`, `On Hold`, `Dropped`, `None`), status filter tabs with live counts, favourites, and `1–10` personal ratings across restarts and updates.
- **Persistent Artwork Cache**: Lazily fetches anime poster URLs via Jikan (`api.jikan.moe`) and AniList/GraphQL batch lookup when online, stores `coverUrl` in Room, and caches images locally with Coil (`512 MB` disk cache).
- **Backup & Restore (`BackupRestoreCoordinator`)**:
  - Exports and validates `animend-backup` v1 JSON backups protected by SHA-256 payload checksums, including watchlist entries (`PLANNED`, `WATCHING`, `WATCHED`, `ON_HOLD`, `DROPPED`, `NONE`), ratings, favourites, genre/theme taste preferences, and `includeExplicitContent` (while remaining backward-compatible with earlier v1 backups that omit `includeExplicitContent`).
  - Supports **Replace** and **Merge** (timestamp + tie-break) restore modes with two-stage Room transaction + rollback protection.

## Developer Build & Verification

### Prerequisites
- JDK 17+ and Android SDK (API 36)
- `gradle` on PATH (or local Gradle toolchain)

### Build & Test Commands

```bash
# Build debug APK (uses debugConfig keystore; cannot overwrite release-signed installs)
gradle :app:assembleDebug

# Run Home deduplication, Task 2, library status/similar filter, backup, search, and catalog tests
gradle :app:testDebugUnitTest \
  --tests "com.example.LibraryStatusAndSimilarFilterTest" \
  --tests "com.example.HomeDeduplicationTest" \
  --tests "com.example.RecommendationAndMigrationTest" \
  --tests "com.example.CatalogSchemaMigrationAndBaselineTest" \
  --tests "com.example.CatalogDeltaEngineTest" \
  --tests "com.example.CatalogScopeAndDeltaVisibilityTest" \
  --tests "com.example.RemoteCatalogUpdateTest" \
  --tests "com.example.CatalogUpdateOrchestrationTest" \
  --tests "com.example.DiscoverPullToRefreshTest" \
  --tests "com.example.HomeSearchAndRefreshTest" \
  --tests "com.example.AppUpdateAndReleaseTest" \
  --tests "com.example.ExplicitContentPreferenceTest" \
  --tests "com.example.BackupRestoreUnitTest" \
  --tests "com.example.SearchIntelligenceRobolectricTest" \
  --tests "com.example.AnimeCatalogUnitTest" \
  --tests "com.example.ExampleRobolectricTest" \
  --tests "com.example.ExampleUnitTest"

# Run artwork pipeline and cache tests
gradle :app:testDebugUnitTest \
  --tests "com.example.ImageLoadingPipelineTest" \
  --tests "com.example.ArtworkPipelinePhaseETest" \
  --tests "com.example.PersistentArtworkCacheTest"
```

### Release Signing Notes
- Release builds (`assembleRelease`) require the permanent upload keystore (`KEYSTORE_PATH` or `my-upload-key.jks` with alias `upload`), `STORE_PASSWORD`, and `KEY_PASSWORD`, verified automatically by `verifyReleaseSigningConfig` in CI (`.github/workflows/build-apk.yml`).
- Never generate a fallback release keystore; debug builds emit `SIGNING NOTICE` and use `debug.keystore`.

### Room Schema v3 & Structured Catalogue Foundation (Implemented)
- **Schema Exports (`app/schemas/com.example.data.local.AniMendDatabase/`)**: Schema v2 (`2.json`) and Schema v3 (`3.json`) are committed; future schema revisions must also export their generated JSON via Room/KSP. (Historical `2.1.1` schema exports were not maintained.)
- **Non-Destructive Migration (`MIGRATION_2_3`)**: Appends nullable/defaulted metadata columns to `anime` (`franchiseId`, `installmentOrder`, `isActive DEFAULT 1`, `supersededByAnimeId`, `metadataSource`, `metadataUpdatedAt`) plus indices on `franchiseId` and `isActive` without dropping or recreating `anime`, `anime_fts`, FTS4 triggers, cached `coverUrl`s, or user `watchlist_entries`.
- **New Schema v3 Tables**:
  - `anime_relations` (`sourceAnimeId`, `targetAnimeId`, `relationType`, `franchiseId`, `relationOrder`, `metadataSource`, `metadataUpdatedAt`) with composite PK `(sourceAnimeId, targetAnimeId, relationType)` and no cascading deletes.
  - `catalog_sync_state` singleton tracking (`id = 1`, `baseCatalogVersion`, `currentCatalogVersion`, `baselineInitialized`, `lastPatchId`, `baselineInitializedAtMs`, `lastUpdatedAtMs`).
  - `applied_catalog_packages` package ledger (`packageId`, `packageVersion`, `requiredBaseCatalogVersion`, `targetCatalogVersion`, `payloadSha256`, `appliedAtMs`).
- **Crash-Safe Baseline Initialization**: Fresh installs start uninitialized (`0 / 0 / false`), verified `v2 -> v3` databases with complete records and DataStore import marker promote atomically to baseline version `1` without re-importing CSV, and incomplete or interrupted imports remain uninitialized until verified. Catalog batch upserts preserve cached `coverUrl` values (`COALESCE(incoming.coverUrl, existing.coverUrl)` semantics) on `minSdk = 24+`.
- **Active-Catalogue Visibility & Dynamic Year Bounds**: Home rails, Discover (browse, FTS4, and LIKE fallback), Facets, and Recommendation candidate queries filter `isActive = 1` while keeping `WatchlistDao`, detail lookup, and `BackupRestoreCoordinator` ID validation unfiltered so user library entries survive deactivation. Recent anime and year facets derive their upper bound dynamically from the repository `Clock` (`year + 1`).
- **Catalogue Scope Policy**: AniMend is an anime-only discovery and personal-library app covering `TV`, `Movie`, `OVA`, `ONA`, and `Special` entries while excluding non-anime records (`Music`, `PV`, `CM`, promotional material).

### Incremental Catalogue Delta Engine — Phase 2 (Implemented)
- **Format (`animend-catalog-delta` v1)**: Streaming JSON package format (`CatalogDeltaStreamParser`, `CatalogDeltaCodec`) with manifest (`format`, `formatVersion`, `packageId`, `packageVersion`, `requiredBaseCatalogVersion`, `targetCatalogVersion`, `minCompatibleAppVersionCode`, `payloadSha256`, `counts`, `releaseNotes`) and `operations` (`inserts`, sparse `patches`, `deactivations`, `relations`).
- **Validation & Safety**: Two-pass `JsonReader` streaming validation checks format/version, `minCompatibleAppVersionCode`, baseline initialization, canonical sectioned SHA-256 checksum, operation counts, strict relation types, positive non-self IDs, non-null constraints, unknown-field rejection, sequence/staleness rules, and `(packageId, packageVersion)` receipt conflict checks before opening a write transaction.
- **Transactional Execution (`CatalogDeltaApplier`)**: Coalesces bounded batches inside a single Room SQLite transaction compatible with `minSdk = 24`, preserves cached `coverUrl` values on omitted or explicit-`null` updates, preserves `watchlist_entries` and DataStore preferences, and atomically records `applied_catalog_packages` + `catalog_sync_state`.

### Remote Manifest & Streaming HTTP Delta Downloader — Phase C (Implemented)
- **Public Release Configuration (`CatalogReleaseConfig`)**: Single configuration class targeting `Realhalimhote/Animend-2.0` (`https://api.github.com/`) with no embedded tokens or secrets, bounded timeouts (`10s` connect / `20s` read & write), `512 KiB` manifest limit, and configurable `16 MiB` package size ceiling.
- **Manifest Contract (`animend-catalog-manifest` v1)**:
  - Top-level fields: `format` (`"animend-catalog-manifest"`), `manifestVersion` (`1`), `latestCatalogSequence`, optional `publishedAt`, `releaseTag`, `notes`, and `packages` array.
  - Per-package fields: `packageId`, `packageVersion`, `deltaFormat` (`"animend-catalog-delta"`), `deltaFormatVersion` (`1`), `requiredBaseSequence`, `targetSequence`, `minAppVersionCode`, `maxAppVersionCode` (nullable), `assetName` (safe filename without path segments), `downloadUrl` (`https://`), `sizeBytes`, and `sha256` (64-hex SHA-256 of the downloaded delta file bytes).
- **Release Asset Discovery (`GitHubCatalogReleaseClient`)**: Queries `GET /repos/{owner}/{repo}/releases?per_page=10`, skips drafts/prereleases, locates the newest release containing `animend-catalog-manifest.json` without hardcoding release tags or delta filenames, downloads the bounded manifest, and verifies the matching delta asset (`assetName` + `size`) exists on that release.
- **Streaming Verification (`StreamingCatalogDownloader` + `CatalogUpdateCoordinator`)**:
  - Streams response bytes directly to a confined `.delta.tmp` file using an `8 KiB` buffer while computing SHA-256 on the fly (never buffering the package in memory).
  - Enforces `Content-Length`, `sizeBytes`, and `maxPackageBytes`, checks for truncated/interrupted streams, verifies the file SHA-256, runs `CatalogDeltaStreamParser.validateStream(...)` plus sequence/app-version checks, deletes invalid temporary files on any failure, atomically promotes verified packages to `.delta.json` while pruning obsolete cached copies, and hands verified files to `CatalogDeltaApplier.applyFromFile(...)` through `AnimeRepository`.

### Automatic Catalogue Updates, Pull-to-Refresh & Orchestration — Phase D (Implemented)
- **WorkManager Background Scheduling (`CatalogUpdateScheduler` + `CatalogUpdateWorker`)**:
  - `AniMendApplication` provides a custom `WorkManager` `Configuration` injecting `CatalogUpdateWorker.Factory` (default startup initializer removed via `AndroidManifest.xml`).
  - Strictly gates scheduling behind `AnimeRepository.isBaselineVerifiedComplete()` inside `MainGateViewModel` without blocking startup or onboarding.
  - Enqueues a unique 24-hour periodic job (`animend_catalog_periodic_update`, `ExistingPeriodicWorkPolicy.KEEP`, `NetworkType.CONNECTED`, `requiresBatteryNotLow = true`, exponential backoff) plus a unique one-time first-launch check (`animend_catalog_first_launch_update`, `ExistingWorkPolicy.KEEP`, `NetworkType.CONNECTED`) guarded by device-local DataStore scheduling flags (`firstLaunchCatalogUpdateEnqueued`, `periodicCatalogUpdateScheduled`) so normal restarts never re-enqueue duplicate work.
  - `CatalogUpdateWorker` classifies transient connectivity/stream/5xx/408/429 errors as bounded `Result.retry()` (up to 3 attempts) and unsupported manifests, incompatible app versions, checksum mismatches, invalid delta payloads, sequence mismatches, or unready baselines as permanent `Result.failure()`.
- **Discover Pull-to-Refresh (`DiscoverScreen` + `DiscoverViewModel`)**:
  - Wraps the Discover grid and empty-results container in Material 3 `PullToRefreshBox`, prevents duplicate simultaneous manual refreshes, surfaces concise non-blocking feedback banners (`Updated`, `Already up to date`, or concise error), and keeps offline browsing/search interactive if sync fails.
- **End-to-End Serialization & Reactive UI (`CatalogUpdateCoordinator` + `AnimeRepository.catalogRevision`)**:
  - `CatalogUpdateCoordinator.updateMutex` serializes check/download/verify/apply end-to-end across background workers and manual pull-to-refresh.
  - Mutating delta applications increment `AnimeRepository.catalogRevision`, immediately refreshing active `DiscoverViewModel` items/facets, `HomeViewModel` recommendations/rails, `DetailsViewModel` detail/similar recommendations, and `ProfileViewModel` facet state while strictly enforcing official `Rx` / `Rx - %` / `Rx - Hentai` explicit classification filtering and preserving personal `watchlist_entries` and `UserPreferences`.

### Official Releases, In-App Updates, Home UX & 2.2 Polish — Phase E (Implemented)
- **Official GitHub Release Automation (`.github/workflows/build-apk.yml`)**:
  - Regular pushes to `main` and non-release `workflow_dispatch` runs remain CI verification + downloadable ZIP Actions artifact (`animend-release-apk`).
  - Pushing a release tag (`v*`, excluding `-alpha` / `-beta` / `-rc` suffixes) or running `workflow_dispatch` with `publish_release = true` runs `testDebugUnitTest`, builds and permanently signs the release APK using `ANIMEND_RELEASE_*` secrets (`upload` alias), verifies `aapt2` metadata (`com.drxgon.animend`, `v${versionName}` matching tag) and `apksigner` certificate SHA-256, prevents overwriting existing releases, and publishes a non-draft, non-prerelease GitHub Release with direct `AniMend-v${versionName}.apk`, `AniMend-v${versionName}.apk.sha256`, and formatted `RELEASE_NOTES.md` notes + structured metadata footer.
- **In-App Update Checking, Verification & Installation (`com.example.data.update.*`)**:
  - Separate from catalogue delta sync (`CatalogUpdateCoordinator`), `AppUpdateCoordinator` checks public GitHub Releases on launch (24h throttled via `lastAppUpdateCheckAtMs`, offline/rate-limit safe) and manually via **Profile → App Updates** (`AppUpdateUiState`).
  - Ignores drafts, prereleases, ZIP-only releases, and catalogue-only releases; compares numeric `versionCode`; streams the APK with an `8 KiB` buffer and progress reporting; validates `SHA-256`, package ID (`com.drxgon.animend`), monotonic `versionCode`, and installed signing certificate (`ApkSignatureVerifier`) before launching Android's installer via `FileProvider` (`REQUEST_INSTALL_PACKAGES` + API 26+ unknown-sources settings handling).
- **In-App Patch Notes (`RELEASE_NOTES.md`, `assets/release_notes.md`, `WhatsNewDialog`)**:
  - Parses structured `Added` / `Changed` / `Fixed` sections (`PatchNotesParser`), surfaces "What's New" once per installed `versionCode` upgrade (`lastSeenPatchNotesVersionCode`), and lets users revisit release notes anytime from **Profile**.
- **Home Pull-to-Refresh, Inline Search & Banner Auto-Dismiss**:
  - `HomeScreen` wraps the Home feed in Material 3 `PullToRefreshBox` wired to `HomeViewModel.refreshCatalog()` + `AnimeRepository.syncCatalogUpdateOnce()` and replaces the old Discover redirect with an inline Home search bar (`BasicTextField`, debounced `discoverAnimePaged`, pagination, clear/exit controls, and `BackHandler`) while keeping Discover independent.
  - Shared `CatalogRefreshFeedbackBanner` auto-dismisses success, already-up-to-date, and ordinary transient network/HTTP messages after `5s` (resetting the timer when newer messages arrive), while preserving critical verification/checksum/incompatible-version errors until manually dismissed.
- **Artwork Lookup & Fallback Hardening**:
  - Splits `coverFetchMutex` (fast AniList batching) from `jikanFetchMutex` (rate-limited Jikan fallback), isolates per-item Jikan `IOException`/timeouts, drains queued IDs while remaining online after `coverQueueSemaphore` saturation, and exposes a bounded single-attempt permanent-failure fallback hook (`reportCoverLoadFailed`) that swaps in alternate verified candidates (JPG/WebP/AniList) without wiping valid cached covers when offline.

### Planned Future Phases (Not Yet Implemented)
- Permanent title blacklist / "Never Recommend Again" (deferred to v2.3).
- Provider-verified metadata remediation and automated delta package publishing pipeline (awaiting completion of the separate `cedya77/anime-offline-database` provider audit).
- Structured franchise relation-graph integration in `RecommendationEngine`.

