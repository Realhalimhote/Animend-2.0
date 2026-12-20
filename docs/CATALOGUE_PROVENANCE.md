# AniMend Catalogue Provenance & Licensing Status

## 1. Sole Approved Source: Wikidata (CC0 1.0)
- **Source & License:** All catalogue metadata is derived from **Wikidata** (`https://www.wikidata.org/`) under **CC0 1.0 Public Domain Dedication (`CC0-1.0`)**, collated reproducibly by `tools/collate_catalogue.py` into `catalogue/animend_catalogue.csv`.
- **Permanent Identifiers (`catalogue/animend_ids.csv`):**
  - Every entry holds an immutable integer ID (`animend_id` starting at `1000001`), paired with its human-readable display code (`AM-000001+`) and `wikidata_qid`.
  - Removed titles are never deleted destructively from user watchlists; incremental delta packages emit `deactivations` (`isActive = false`) while leaving personal `watchlist_entries` and backups intact.
- **Excluded Sources:** MyAnimeList, AniList, Jikan, and anime-offline-database are completely removed and prohibited from both the bundled catalogue and incremental updates.

## 2. Bundled Baseline Dataset (`app/src/main/assets/anime_full_dataset.csv`)
- **Role:** Ships inside the APK as the offline baseline database imported into Room (`8,248` Wikidata CC0 records, IDs starting at `1000001`).
- **Parity Guarantee:** Kept byte-for-byte identical to `catalogue/animend_catalogue.csv` (verified in unit tests).
- **Record Scope & Content Controls:** Supports anime formats (`TV`, `Movie`, `OVA`, `ONA`, `Special`). Explicit-content titles are gated by user preferences (`explicit_genres`, `Hentai`/`Erotica`, `Rx`), and non-anime entries (`Music`, `PV`, `CM`) are excluded from active incremental ingestion.

## 3. Manual Publishing Policy & Gate Enforcement
- `tools/catalogue_source_policy.json` records `wikidata-cc0` (`CC0-1.0`) with `productionPublishingEnabled: true` and `provenanceAudit.status: "approved"`.
- `.github/workflows/publish-catalogue.yml` runs strictly on **manual dispatch (`workflow_dispatch`)** with no scheduled `cron` trigger.
- Live production GitHub Release publication requires:
  1. `trigger_type == "manual"` (automated triggers are rejected by `tools/catalog_release_planner.py`).
  2. Verified Wikidata `wikidata-cc0` / `CC0-1.0` source policy and validated `catalogue/animend_ids.csv` ID permanence.
  3. Active-catalogue shrink guard passing (`<= 5%` drop relative to previous baseline/release).
  4. Repository variable `CATALOG_PRODUCTION_PUBLISHING_APPROVED == "true"` and explicit confirmation phrase `PUBLISH_PRODUCTION_CATALOG` when `dry_run=false`.
- Synthetic fixtures (`tools/fixtures/snapshot_seq*.json`) remain blocked from `production` releases and restricted to manual `test` dry-runs/prereleases.

## 4. Local Editorial Title Cards
- Titles across **Home**, **Discover**, **Watchlist**, and **Details** are rendered locally in Jetpack Compose as genre-tinted editorial title cards showing title, release year, format, and primary genre, with no external image lookups or artwork CDNs.
