<p align="center">
  <img src="public/assets/aistudio/file_0000000074f88210949e5bf13a6bab4a_29602c55.png" alt="AniMend Logo" width="120" />
</p>

# AniMend

**AniMend** is a private, offline-first Android anime companion for discovering new series, getting tailored recommendations, and keeping your personal watchlist organized—with no account or internet connection required to browse your library.

---

## What You Can Do with AniMend

- **Browse & Search Offline**
  Explore an offline anime catalogue right on your phone. Search works with common acronyms and short titles (such as `aot`, `hxh`, `fmab`, `jjk`, or `opm`), English titles, and Japanese titles, and lets you narrow results by genre, theme, format, release year, and rating.
- **Get Personalized Recommendations**
  During your first launch, pick genres and themes you enjoy to get immediate recommendations on **Home**. As you rate shows and mark titles as **Watching** or **Watched**, AniMend refines your **Recommended For You** picks and **Similar Anime** suggestions while hiding titles you have already watched or dropped.
- **Track Your Watchlist Privately**
  Organize anime into **Planned**, **Watching**, **Watched**, **On Hold**, or **Dropped**, mark **Favourites**, and keep `1–10` personal ratings. Your entire watchlist stays on your device.
- **Control Mature Content**
  On setup—and anytime afterward under **Profile → Content Preferences**—choose whether explicit titles appear in feeds, search, and recommendations.
- **Editorial Title Cards**
  AniMend draws genre-tinted editorial title cards directly in Jetpack Compose using each title's name, format, primary genre, and release year—no third-party cover downloads required.
- **Back Up & Restore Your Library**
  Export your watchlist, ratings, favourites, and preferences to a backup file and restore or merge it later if you switch phones or reinstall.
- **Stay Up to Date Without Reinstalling**
  AniMend separates catalogue updates from app releases: you can pull down to refresh on **Home** or **Discover** (or let background checks run when connected) to receive published catalogue updates without downloading a new APK, and check **Profile → App Updates** whenever a new app version is released.

---

## Download & Install

- **Requirements:** Android 7.0 or newer (`minSdk 24`), no account or sign-up required.
- **Install from GitHub Releases:** Download the signed APK from the [**AniMend Releases**](https://github.com/Realhalimhote/Animend-2.0/releases) page on GitHub, open the `.apk` file on your Android device, and follow the prompt to install.
- **Verify Updates In-App:** Once installed, open **Profile → App Updates** inside AniMend to check for newer signed APK releases directly from GitHub.
- **Source Baseline:** Current codebase version is `2.2` (catalogue updates work independently of APK releases for compatible versions `v2.1.1+`).

---

## Roadmap

### Available Today
- Offline anime catalogue browsing, filtering, and acronym-aware search
- Personalized **Home** recommendations and **Similar Anime** suggestions
- Personal watchlist (`Planned`, `Watching`, `Watched`, `On Hold`, `Dropped`), favourites, and `1–10` ratings
- Explicit-content preference toggle
- Library export and replace/merge restore
- In-app signed GitHub APK update checks & release notes viewer
- Incremental catalogue update client (ready for published catalogue releases)

### Planned Next
- **Never Recommend Again:** Permanent title blacklisting from recommendation feeds (planned for v2.3)
- **Wikidata (CC0) Catalogue Releases:** Manual incremental catalogue updates published directly from the curated Wikidata (CC0) dataset
- **Franchise Graph Recommendations:** Smarter sequel/spin-off awareness across related anime entries

---

## Credits & Documentation

- **Anime Data & Attribution:** See [`NOTICE.md`](NOTICE.md) and [`docs/CATALOGUE_PROVENANCE.md`](docs/CATALOGUE_PROVENANCE.md) for data source notes and open attribution status.
- **Developers & Contributors:** Build commands, signing rules, and technical specifications for incremental catalogue publishing live in [`docs/CATALOGUE_UPDATES.md`](docs/CATALOGUE_UPDATES.md) and [`RELEASE_NOTES.md`](RELEASE_NOTES.md).
