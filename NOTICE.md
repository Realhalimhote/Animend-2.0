# AniMend Notices & Data Provenance

## Application
AniMend (`com.drxgon.animend`) is an offline-first Android anime companion built with Kotlin, Jetpack Compose, Room, DataStore, WorkManager, OkHttp, Retrofit, Moshi, and Coil.

## Catalogue Data & Redistribution Notice
- **Bundled Baseline (`app/src/main/assets/anime_full_dataset.csv`):** Provides offline local catalogue initialization inside the application (`catalog_sync_state` sequence `1`, `28,820` valid records). Preserved locally in-app and not republished wholesale as a third-party release asset.
- **Online Poster Artwork:** Poster artwork lookups query public endpoints of **AniList** (`graphql.anilist.co`) and **Jikan** (`api.jikan.moe`) directly from the user's device when online. Cover URLs are never redistributed in upstream catalogue delta packages (`coverUrl: null`).
- **Incremental Upstream Source (`cedya77/anime-offline-database`, Acquisition & Validation Wired — Production Publication Gated):**
  - Source repository: `https://github.com/cedya77/anime-offline-database` (derived from `manami-project/anime-offline-database`).
  - Upstream database license: **Open Data Commons Open Database License (ODbL) v1.0**; individual contents license: **Database Contents License (DbCL) v1.0**.
  - Upstream provider caveat: Individual metadata providers (e.g., MyAnimeList, AniList, AniDB, Kitsu, Anime-Planet, aniSearch, AnimeNewsNetwork, LiveChart, Simkl, AnimeCountdown) retain their own rights over metadata and poster artwork URLs; only identifiers and normalized core catalogue fields (with `coverUrl: null`) are processed by the acquisition toolchain.
  - **Current Status:** Automated acquisition, schema validation, and initial CSV reconciliation tooling are integrated in dry-run/validation mode, while automated production release publishing remains **blocked** pending explicit maintainer sign-off on ODbL share-alike compliance, upstream provider redistribution/attribution terms, and bundled CSV provenance (`tools/catalogue_source_policy.json` and `docs/CATALOGUE_PROVENANCE.md`). Controlled test fixtures under `tools/fixtures/` contain synthetic placeholder entries used strictly for schema, delta-checksum, and workflow validation.
