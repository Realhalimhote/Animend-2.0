# AniMend Release Notes

## [2.2]
### Added
- Official signed GitHub Release APK publishing workflow with SHA-256 verification metadata.
- In-app app-update checking, streamed APK download, SHA-256 + signing certificate verification, and Android installer handoff.
- Dismissible "What's New" patch-notes viewer on update and inside Profile settings.
- Home screen pull-to-refresh synced with the incremental catalogue update coordinator.
- Direct inline search right from the Home screen masthead without leaving Home.

### Changed
- Replaced third-party poster image lookups with local genre-tinted editorial title cards rendered directly in Jetpack Compose.
- Migrated the offline catalogue to the curated Wikidata (CC0) dataset (`8,248` titles) with compact "At a Glance" title facts on Details.
- Catalogue update status banners now auto-dismiss after 5 seconds while keeping critical verification and action-required errors visible until dismissed.

### Fixed
- Adapted Discover sorting and filters to default cleanly to popularity and hide unpopulated score/rank sorts when absent.
- Hardened offline library consistency, explicit-content filtering, and catalogue update error handling without background image retries.

## [2.1.1]
### Added
- Automated incremental catalogue delta sync via GitHub Releases, WorkManager background scheduling, and Discover pull-to-refresh.
- Active-catalogue filtering (`isActive = 1`), dynamic future release-year discovery bounds, and explicit Rx content preference filtering.

### Changed
- Expanded offline-first personal library backup and restore validation while preserving Room schema v3 compatibility.
