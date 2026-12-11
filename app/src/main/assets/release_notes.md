# AniMend Release Notes

## [2.2]
### Added
- Official signed GitHub Release APK publishing workflow with SHA-256 verification metadata.
- In-app app-update checking, streamed APK download, SHA-256 + signing certificate verification, and Android installer handoff.
- Dismissible "What's New" patch-notes viewer on update and inside Profile settings.
- Home screen pull-to-refresh synced with the incremental catalogue update coordinator.
- Direct inline search right from the Home screen masthead without leaving Home.

### Changed
- Catalogue update status banners now auto-dismiss after 5 seconds while keeping critical verification and action-required errors visible until dismissed.
- Separated AniList batch artwork resolution from Jikan fallback concurrency and added bounded recovery for permanently failing cover URLs.

### Fixed
- Prevented saturated online artwork queues and individual Jikan timeouts from stalling remaining cover lookups (including split-part titles).
- Preserved valid cached covers on transient or offline failures without repeated recomposition retries.

## [2.1.1]
### Added
- Automated incremental catalogue delta sync via GitHub Releases, WorkManager background scheduling, and Discover pull-to-refresh.
- Active-catalogue filtering (`isActive = 1`), dynamic future release-year discovery bounds, and explicit Rx content preference filtering.

### Changed
- Expanded offline-first personal library backup and restore validation while preserving Room schema v3 compatibility.
