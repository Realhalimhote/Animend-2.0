# AniMend

Offline-first Android anime discovery, recommendation, and personal watchlist app built with Kotlin, Jetpack Compose, Room, and DataStore.

- **Application ID**: `com.drxgon.animend`
- **Current Version Baseline**: `2.1.1` (`versionCode = 3`)
- **Minimum / Target SDK**: Android 7.0 (`minSdk = 24`) / Android 16 (`targetSdk = 36`)
- **Repository**: `Realhalimhote/Animend-2.0`

## Core Features

- **Offline-First 28,820-Record Catalogue**: Imports the bundled `anime_full_dataset.csv` archive into a local Room SQLite database (`animend.db`, schema v2) with FTS4 (`anime_fts`) full-text search indexing.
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
