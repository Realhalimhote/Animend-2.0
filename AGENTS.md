1. Never touch signingConfigs or keystore handling. Never commit keystores, keys, tokens or secrets.
2. Never hand-edit bot files in catalogue/: animend_catalogue.csv, animend_ids.csv, todo.csv, report.md, collation_state.json. Edit manual.csv, exclude.csv and include.csv only when told.
3. Catalogue data comes from Wikidata (CC0) only. Never use MAL, AniList, Jikan, AniDB, Kitsu, TMDB, TVDB or scraped sites for catalogue data.
4. Never change the explicit-content filter logic. Never add app network calls unless the task says so. Never guess catalogue data.
5. Run git pull before work. Keep commits small. Run python3 -m unittest discover -s tools and ./gradlew :app:testDebugUnitTest --no-configuration-cache before pushing.
6. Don't claim anything is done, deleted or pushed unless it is. After every task report raw test totals, changed files, the pushed commit hash, and anything not done.
