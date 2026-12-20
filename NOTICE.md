# AniMend Notices & Data Provenance

## Application
AniMend (`com.drxgon.animend`) is an offline-first Android anime companion built with Kotlin, Jetpack Compose, Room, DataStore, WorkManager, OkHttp, and Moshi.

## Catalogue Data & Provenance
- **Sole Approved Catalogue Source — Wikidata (CC0 1.0):**
  - Metadata is collated from **Wikidata** (`https://www.wikidata.org/`) under the **CC0 1.0 Universal Public Domain Dedication** (`CC0-1.0`) via `tools/collate_catalogue.py` into `catalogue/animend_catalogue.csv` with permanent identifiers (`animend_id` starting at `1000001` / `AM-000001` mapped to `wikidata_qid`) in `catalogue/animend_ids.csv`.
  - No MyAnimeList, AniList, Jikan, or anime-offline-database data is bundled, queried, or redistributed.
- **Bundled Baseline (`app/src/main/assets/anime_full_dataset.csv`):**
  - Ships byte-for-byte in sync with `catalogue/animend_catalogue.csv` for offline local Room initialization (`8,248` Wikidata CC0 records, permanent IDs starting at `1000001`).
- **Editorial Title Cards & Summaries:**
  - Title cards are drawn locally in Jetpack Compose using each entry's title, release year, format, and primary genre colour, alongside compact facts summaries—without third-party cover image lookups.
- **Manual Incremental Catalogue Updates (`tools/catalog_publisher.py`, `.github/workflows/publish-catalogue.yml`):**
  - Incremental updates (`animend-catalog-delta` v1 packages and `animend-catalog-manifest.json` v1) are generated manually from `catalogue/animend_catalogue.csv`, verified against `catalogue/animend_ids.csv`, guarded against >5% active-catalogue shrinkage, and preserve user watchlists and personal ratings across updates.
  - Controlled test fixtures under `tools/fixtures/` contain synthetic placeholder entries used strictly for local schema, delta-checksum, and workflow validation and are blocked from production releases.
