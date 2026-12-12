# AniMend Notices & Data Provenance

## Application
AniMend (`com.drxgon.animend`) is an offline-first Android anime companion built with Kotlin, Jetpack Compose, Room, DataStore, WorkManager, OkHttp, Retrofit, Moshi, and Coil.

## Catalogue Data & Redistribution Notice
- The bundled baseline archive (`app/src/main/assets/anime_full_dataset.csv`) provides local offline catalogue initialization inside the application.
- Online poster artwork lookups query public endpoints of **AniList** (`graphql.anilist.co`) and **Jikan** (`api.jikan.moe`) directly from the user's device when online.
- **External Dataset Publication Hold:** Bulk redistribution of third-party catalogue snapshots (including `cedya77/anime-offline-database`) is currently disabled pending completion of source licensing and attribution verification (see `docs/CATALOGUE_PROVENANCE.md`). Controlled test fixtures under `tools/fixtures/` contain synthetic placeholder entries used strictly for schema, delta-checksum, and workflow validation.
