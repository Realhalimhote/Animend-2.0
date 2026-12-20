# AniMend Notices & Data Provenance

## Application
AniMend (`com.drxgon.animend`) is an offline-first Android anime companion built with Kotlin, Jetpack Compose, Room, DataStore, WorkManager, OkHttp, and Moshi.

## Catalogue Data & Redistribution Notice
- **Bundled Baseline (`app/src/main/assets/anime_full_dataset.csv`):** Provides offline local catalogue initialization inside the application (`8,248` Wikidata CC0 records, IDs starting at `1000001`, synced from `catalogue/animend_catalogue.csv`).
- **Title Cards:** Anime cards are rendered locally in Jetpack Compose using title, year, format, and primary genre metadata without third-party poster image lookups.
- **Incremental Upstream Source (`cedya77/anime-offline-database`, Acquisition & Validation Wired — Production Publication Gated):**
  - Source repository: `https://github.com/cedya77/anime-offline-database` (derived from `manami-project/anime-offline-database`).
  - Upstream database license: **Open Data Commons Open Database License (ODbL) v1.0**; individual contents license: **Database Contents License (DbCL) v1.0**.
  - Upstream provider caveat: Individual metadata providers (e.g., MyAnimeList, AniList, AniDB, Kitsu, Anime-Planet, aniSearch, AnimeNewsNetwork, LiveChart, Simkl, AnimeCountdown) retain their own rights over metadata and poster artwork URLs; only identifiers and normalized core catalogue fields (with `coverUrl: null`) are processed by the acquisition toolchain.
  - **Current Status:** Automated acquisition, schema validation, and initial CSV reconciliation tooling are integrated in dry-run/validation mode, while automated production release publishing remains **blocked** pending explicit maintainer sign-off on ODbL share-alike compliance, upstream provider redistribution/attribution terms, and bundled CSV provenance (`tools/catalogue_source_policy.json` and `docs/CATALOGUE_PROVENANCE.md`). Controlled test fixtures under `tools/fixtures/` contain synthetic placeholder entries used strictly for schema, delta-checksum, and workflow validation.
