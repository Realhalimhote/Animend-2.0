# AniMend

Offline-first Android anime discovery, recommendation, and personal watchlist app built with Kotlin, Jetpack Compose, Room, and DataStore.

- **Application ID**: `com.drxgon.animend`
- **Current Version Baseline**: `2.1.1` (`versionCode = 3`)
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
  --tests "com.example.ExplicitContentPreferenceTest" \
  --tests "com.example.BackupRestoreUnitTest" \
  --tests "com.example.SearchIntelligenceRobolectricTest" \
  --tests "com.example.AnimeCatalogUnitTest" \
  --tests "com.example.ExampleRobolectricTest" \
  --tests "com.example.ExampleUnitTest"

# Run artwork pipeline and cache tests
gradle :app:testDebugUnitTest \
  --tests "com.example.ImageLoadingPipelineTest" \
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
- **Catalogue Scope Policy**: AniMend is an anime-only discovery and personal-library app covering `TV`, `Movie`, `OVA`, `ONA`, and `Special` entries while excluding non-anime records (`Music`, `PV`, `CM`, promotional material).

### Incremental Catalogue Delta Engine — Phase 2 (Implemented Locally)
- **Format (`animend-catalog-delta` v1)**: Streaming JSON package format (`CatalogDeltaStreamParser`, `CatalogDeltaCodec`) with manifest (`format`, `formatVersion`, `packageId`, `packageVersion`, `requiredBaseCatalogVersion`, `targetCatalogVersion`, `minCompatibleAppVersionCode`, `payloadSha256`, `counts`, `releaseNotes`) and `operations` (`inserts`, sparse `patches`, `deactivations`, `relations`).
- **Validation & Safety**: Two-pass `JsonReader` streaming validation checks format/version, `minCompatibleAppVersionCode`, baseline initialization, canonical sectioned SHA-256 checksum, operation counts, strict relation types, positive non-self IDs, non-null constraints, unknown-field rejection, sequence/staleness rules, and `(packageId, packageVersion)` receipt conflict checks before opening a write transaction.
- **Transactional Execution (`CatalogDeltaApplier`)**: Coalesces bounded batches inside a single Room SQLite transaction compatible with `minSdk = 24`, preserves cached `coverUrl` values on omitted or explicit-`null` updates, preserves `watchlist_entries` and DataStore preferences, and atomically records `applied_catalog_packages` + `catalog_sync_state`.

### Planned Future Phases (Not Yet Implemented — Incremental Updates Are Not Live Yet)
- Network package delivery, remote manifest polling, automatic background downloads, and WorkManager scheduling.
- Audited metadata remediation delta packages (`r1+`) and non-anime entry exclusion/tombstone (`isActive = false`) filtering across Home, Discover, Search, and Recommendations.
- Structured franchise relation-graph integration in `RecommendationEngine`.
