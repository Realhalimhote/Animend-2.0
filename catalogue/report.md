# AniMend Wikidata Catalogue Report

- **Generated (UTC):** 2026-12-23
- **Mode used:** incremental (auto -> incremental (state valid, fingerprint matches, full refresh 0.6 days old))
- **Total titles:** 8787
- **Held back titles:** 46
- **Excluded titles (`exclude.csv`):** 24
- Adult titles included (tagged Rx - Hentai): 173
- **Wikidata (auto):** 1745
- **Wikidata (unchanged preserved):** 7042
- **Wikidata (with manual override):** 0
- **Manual (existing ID / QID-only / new):** 0 / 0 / 0

## Run Changes

| Metric | Count |
| --- | ---: |
| Changed | 1 |
| New | 2 |
| Removed | 0 |
| Unchanged | 8784 |
| Status re-checked | 338 |

## Held Back by Reason

| Reason | Count |
| --- | ---: |
| `unclear_type` | 34 |
| `no_title` | 11 |
| `unrecognised_format` | 1 |

## Classification Fill Sources

Provenance counts for included Wikidata titles before any manual override.

| Field | Own data | Source work | Magazine | Franchise | Still empty |
| --- | ---: | ---: | ---: | ---: | ---: |
| `genres` | 1065 | 147 | 0 | 69 | 464 |
| `themes` | 417 | 98 | 0 | 24 | 1206 |
| `demographics` | 17 | 2 | 382 | 8 | 1336 |

## Top 30 Unmapped Labels

| Rank | Label | Count |
| ---: | --- | ---: |
| 1 | `love triangle romance` | 24 |
| 2 | `children's fiction` | 17 |
| 3 | `fantasy television series` | 14 |
| 4 | `science fiction video game` | 13 |
| 5 | `light novel` | 12 |
| 6 | `pirate fiction` | 12 |
| 7 | `anti-war fiction` | 10 |
| 8 | `biopunk` | 10 |
| 9 | `action television series` | 9 |
| 10 | `xianxia` | 9 |
| 11 | `apocalyptic fiction` | 8 |
| 12 | `band anime and manga` | 8 |
| 13 | `battle royale anime and manga` | 7 |
| 14 | `fantasy comedy` | 7 |
| 15 | `manga` | 7 |
| 16 | `xuanhuan` | 7 |
| 17 | `action game` | 6 |
| 18 | `action role-playing game` | 6 |
| 19 | `adventure television series` | 6 |
| 20 | `gacha game` | 6 |
| 21 | `kaiju` | 6 |
| 22 | `romance adventure game` | 6 |
| 23 | `animated film with lgbt character(s)` | 5 |
| 24 | `anime/manga style` | 5 |
| 25 | `anti-war film` | 5 |
| 26 | `bildungsroman` | 5 |
| 27 | `cinematic fairy tale` | 5 |
| 28 | `drama television series` | 5 |
| 29 | `late-night anime` | 5 |
| 30 | `romantic fiction` | 5 |

## Field Fill Rates

| Field | Filled | Percentage |
| --- | ---: | ---: |
| `anime_id` | 8787 | 100.0% |
| `title` | 8787 | 100.0% |
| `english_title` | 8500 | 96.7% |
| `japanese_title` | 8545 | 97.2% |
| `synopsis` | 8787 | 100.0% |
| `type` | 8787 | 100.0% |
| `source` | 0 | 0.0% |
| `episodes` | 4932 | 56.1% |
| `status` | 6418 | 73.0% |
| `duration` | 1626 | 18.5% |
| `rating` | 173 | 2.0% |
| `year` | 7854 | 89.4% |
| `season` | 5339 | 60.8% |
| `score` | 0 | 0.0% |
| `scored_by` | 0 | 0.0% |
| `members` | 0 | 0.0% |
| `favorites` | 0 | 0.0% |
| `rank` | 0 | 0.0% |
| `popularity` | 8787 | 100.0% |
| `genres` | 5563 | 63.3% |
| `explicit_genres` | 0 | 0.0% |
| `themes` | 2292 | 26.1% |
| `demographics` | 1524 | 17.3% |
| `studios` | 5215 | 59.3% |

## Items per Wikidata Class / Discovery Signal

| Class / Property | Label | Items |
| --- | --- | ---: |
| `P4086` | MyAnimeList anime ID (discovery only) | 7381 |
| `Q63952888` | anime television series | 4695 |
| `Q20650540` | anime film | 1213 |
| `Q220898` | original video animation | 672 |
| `Q1047299` | original net animation | 116 |
| `Q104775758` | anime television special | 84 |

## Title Fallback Sources

Fallback title resolution for Wikidata items missing both `en` and `mul` labels.

| Source | Count |
| --- | ---: |
| English alias | 1 |
| English P1476/P1448 | 0 |
| English Wikipedia | 0 |
| Romanised Japanese | 0 |
| Japanese label | 30 |
| Still empty | 11 |

## Run Timing

| Stage | Elapsed (s) |
| --- | ---: |
| Class discovery | 0.28 |
| P4086 discovery | 0.20 |
| Date modified check | 31.19 |
| Item details | 144.91 |
| Title fallback | 14.80 |
| Enrichment | 17.15 |
| Cross-reference check | 0.51 |
| Collate & report | 0.19 |
| Image coverage | 62.20 |
| **Total** | **271.44** |

## Cross-Reference Admission

- **Admission enabled:** `True`
- **Candidates evaluated:** 81
- **Would-admit:** 22
- **Admitted:** 21
- **Included via include.csv:** 1
- **Held back for unclear type:** 34
- **Rejected by rule a (insufficient external IDs):** 0
- **Rejected by rule b (no qualifying class label / ID count):** 1
- **Rejected by rule c (excluded P31 class label):** 0
- **Excluded (`exclude.csv`):** 24

| QID | Title | IDs | Class labels | Rule |
| --- | --- | --- | --- | --- |
| `Q609334` | On Your Mark | anidb:754, anilist:1047, ann:879, kitsu:937, mal:1047 | animated music video | `excluded` |
| `Q900553` | Yurumates | anidb:9144, anilist:14949, mal:14949 | manga series | `excluded` |
| `Q1122254` | Golgo 13 | anidb:5746, anilist:4039, ann:9341, kitsu:3426, mal:4039 | media franchise | `excluded` |
| `Q1302248` | Super Street Fighter IV | anidb:7321, anilist:8026, kitsu:5176, mal:8026 | video game, esports discipline | `excluded` |
| `Q2291886` | Compiler | anidb:1590, anilist:3026, ann:131, kitsu:13132, mal:3026 | manga series | `excluded` |
| `Q2553095` | Kekko Kamen | anidb:1867, anilist:2525, ann:688, kitsu:2290, mal:2525 | film series | `excluded` |
| `Q2632547` | Devilman | anidb:1236, anilist:2252, ann:578, kitsu:2040, mal:2252 | manga, conflation | `excluded` |
| `Q3695858` | Minna Agechau | anidb:3357, anilist:4688, ann:5360, kitsu:3739, mal:4688 | film series | `unclear_type` |
| `Q3796259` | Hello Kitty: Stump Village | anidb:6440, anilist:9770, ann:8943, kitsu:5858, mal:9770 | anime | `unclear_type` |
| `Q4037943` | Egao | anidb:1193, anilist:2953, ann:3205, kitsu:2673, mal:2953 | music video | `excluded` |
| `Q5204243` | Daicon III and IV Opening Animations | anidb:2780, ann:817, kitsu:2484, mal:2724 | film series | `excluded` |
| `Q10847068` | Euphoria | anidb:8508, anilist:10851, ann:13245, mal:10851 | video game | `excluded` |
| `Q11080554` | Cookin' Idol I! My! Mine! | anilist:6119, mal:6119 | television series | `included_via_include_csv` |
| `Q11239438` | Peeping Life | anidb:7302, anilist:6525, kitsu:4597, mal:6525 | anime | `unclear_type` |
| `Q11346227` | YōYō no Neko Tsumami | anidb:4114, anilist:12771, kitsu:6810, mal:12771 | anime | `unclear_type` |
| `Q11346948` | Raja Maharaja | anidb:12541, anilist:8671, kitsu:5433, mal:8671 | musical work/composition | `excluded` |
| `Q11411017` | Cofun Gal no Coffy | anilist:13501, mal:13501 | media franchise | `excluded` |
| `Q11552374` | Densha Kamo Shirenai | anidb:8400, anilist:6777, kitsu:4711, mal:6777 | single | `excluded` |
| `Q11605236` | Crimson Wolf | anidb:1466, anilist:6090, kitsu:4420, mal:6090 | anime | `unclear_type` |
| `Q12620638` | Fairy Dick | anidb:3628, anilist:7625, kitsu:5058, mal:7625 | anime | `unclear_type` |
| `Q15267922` | Chain Chronicle | anidb:10971, anilist:20986, ann:16638, kitsu:10071, mal:28833 | video game, anime | `excluded` |
| `Q17216128` | Heritage from Father | anilist:2190, mal:2190 | video game | `excluded` |
| `Q19954356` | Bikini Warriors | anidb:11251, anilist:21192, ann:17084, kitsu:10920, mal:30782 | media franchise | `rule_b` |
| `Q22124166` | Nemurenu Yoru no Chiisana Ohanashi | anilist:165983, ann:21647, mal:27843 | *(none)* | `unclear_type` |
| `Q22127920` | Doamaiger D | anidb:10857, anilist:20873, kitsu:9735, mal:27785 | anime | `unclear_type` |
| `Q22129016` | Tabimachi Late Show | anidb:11835, anilist:21544, ann:17911, kitsu:11668, mal:32309 | anime | `unclear_type` |
| `Q28065884` | 22/7 | anidb:13399, anilist:101776, kitsu:40868, mal:36191 | girl group, female idol group | `excluded` |
| `Q28411489` | Twin Detectives | anidb:13351, anilist:98863, kitsu:12544, mal:33969 | webcomic, manhua series | `excluded` |
| `Q28692441` | Love Rice | anidb:12553, anilist:97862, kitsu:13148, mal:34402 | anime | `unclear_type` |
| `Q48744620` | Korogashi-ya no Pun | anilist:186745, mal:35700 | *(none)* | `unclear_type` |
| `Q55524468` | Keifuku-san | anidb:13697, anilist:101034, ann:20789, kitsu:14141, mal:36156 | anime, direct-to-video | `unclear_type` |
| `Q57174099` | Mo Dao Zu Shi | anidb:14162, anilist:101972, kitsu:41036, mal:37208 | animated web series | `admitted` |
| `Q60602817` | Voice of Fox | anidb:13735, anilist:102385, ann:21265, kitsu:41942, mal:37106 | anime | `unclear_type` |
| `Q64800360` | from ARGONAVIS | anidb:15256, anilist:113051, kitsu:42688, mal:40677 | musical group | `excluded` |
| `Q105824348` | Schick x Evangelion | kitsu:11143, mal:31115 | anime, television advertisement | `excluded` |
| `Q107645602` | Mrs. Warabi | anidb:16413, anilist:180850, mal:49354 | anime | `unclear_type` |
| `Q107881191` | Shelter | anidb:12482, anilist:97731, kitsu:12668, mal:34320 | animated music video | `excluded` |
| `Q118876026` | Gosu | anidb:17990, anilist:163991, ann:27920, mal:55034 | webtoon, manhwa series | `excluded` |
| `Q125975706` | Ninja Skooler | anidb:18644, anilist:177636, ann:32740, mal:58879 | anime project | `unclear_type` |
| `Q130326053` | Patlabor EZY | anidb:13226, anilist:113555, mal:59889 | anime project | `unclear_type` |
| `Q134455263` | Let Me Check the Walkthrough First!? | anidb:17425, anilist:141882, mal:50571 | animated web series | `admitted` |
| `Q135702172` | Disney Twisted-Wonderland: The Animation | anidb:16908, anilist:140291, ann:24872, mal:50139 | anime series | `admitted` |
| `Q136027036` | Lord of Mysteries | mal:49818 | animated web series | `excluded` |
| `Q136028097` | Lord of Mysteries: The Clown | anidb:19357, anilist:137667, mal:49818 | web series season, animated television season | `admitted` |
| `Q136261721` | Dragon Raja II -The Mourner's Eyes- | anidb:19480, anilist:157692, mal:59662 | web series season | `admitted` |
| `Q136409699` | Apprentice Nail Artist in a Foreign Land | anilist:199592, mal:62606 | anime project | `unclear_type` |
| `Q136647664` | The Fated Magical Princess: Who Made Me a Princess: Season 1 | anidb:19583, anilist:165530, ann:37820, mal:57353 | web series season, animated television season | `admitted` |
| `Q136806568` | GAEA-TIMA the Gigantis | anilist:202385, ann:38020, mal:62967 | anime project | `unclear_type` |
| `Q137104038` | The First Order 2 | anidb:19264, anilist:206283, mal:62945 | web series season, animated television season | `admitted` |
| `Q137670145` | Hitori No Shita - The Outcast: Season 1 | anidb:12200, anilist:21840, ann:18478, kitsu:12250, mal:33421 | web series season, animated television season | `admitted` |
| `Q137716812` | The Person I Loved Asked Me to Die in My Sister’s Stead | anidb:19815, anilist:205619, ann:38259, mal:63268 | anime project | `unclear_type` |
| `Q137802578` | Rakshasa Street 1 | anidb:12358, anilist:99707, mal:33350 | web series season, animated television season | `admitted` |
| `Q137802665` | Rakshasa Street 5 | anidb:20604, anilist:202846, mal:62958 | web series season | `admitted` |
| `Q137802735` | Rakshasa Street Ⅳ | anidb:19009, anilist:185723, mal:59969 | web series season, animated television season | `admitted` |
| `Q137802794` | Rakshasa Street, season 3 | anidb:18139, anilist:156080, mal:55790 | web series season, animated television season | `admitted` |
| `Q138427053` | Neon Genesis Evangelion | anilist:208192, mal:63534 | anime project | `excluded` |
| `Q138798668` | The Condemned Villainess Goes Back in Time and Aims to Become the Ultimate Villain | anilist:212555, ann:38825, mal:63813 | anime project | `unclear_type` |
| `Q139602407` | Dinners with My Darling: How the Former Monster King Ate Her Way to Happiness | anidb:20036, anilist:214874, ann:39356, mal:64091 | anime project | `unclear_type` |
| `Q140436158` | Jurassic Shadows | anidb:20171, anilist:213879, ann:40275, mal:64556 | anime project | `unclear_type` |
| `Q140455795` | Pleasant Goat Sports Game | anidb:16458, anilist:131567, mal:43982 | *(none)* | `unclear_type` |
| `Q140461309` | Oriental Martial Academy | anilist:212969, mal:62707 | animated web series | `admitted` |
| `Q140639674` | White Lightning Season 2 | anilist:216175, mal:64653 | web series season, animated television season | `admitted` |
| `Q141099224` | パンダ李 第1期 | anidb:20232, anilist:211220, mal:63987 | web series season, animated television season | `admitted` |
| `Q141245261` | Pleasant Goat and Big Big Wolf: Rescue Across Time | anidb:16479, anilist:131728, mal:44000 | television series season | `admitted` |
| `Q141246391` | Pleasant Goat and Big Big Wolf: Mighty Little Defenders | anidb:16478, anilist:131727, mal:43999 | *(none)* | `unclear_type` |
| `Q141246665` | Pleasant Goat and Big Big Wolf – Flying Island: The Sky Adventure | anidb:16477, anilist:131726, mal:43998 | *(none)* | `unclear_type` |
| `Q141348202` | You Are a Four Leaf Clover | anilist:216560, ann:40509, mal:64922 | anime project | `unclear_type` |
| `Q141527911` | 記憶管理局 False Memory 第1期 | anidb:19175, anilist:141953, mal:60568 | web series season, animated television season | `admitted` |
| `Q141566208` | Toukiden: Kiwami | anilist:20898, mal:25873 | video game | `excluded` |
| `Q141604046` | 3×3 Eyes | anidb:2, anilist:300, ann:382, kitsu:7749, mal:300 | *(none)* | `unclear_type` |
| `Q141604051` | 3×3 Eyes: Legend of the Divine Demon | anidb:3, anilist:1225, ann:792, kitsu:1102, mal:1225 | *(none)* | `unclear_type` |
| `Q141630502` | Therefore, First Love Was Proven | anidb:20453, anilist:217715, mal:65106 | anime project | `unclear_type` |
| `Q141762705` | Kaiju Decode: The Ring of Aidara | anilist:198663, ann:37927, mal:62507 | anime project | `unclear_type` |
| `Q142065837` | 33-sai Dokushin Onna Kishi Taichō | anilist:219616, mal:65324 | anime project | `unclear_type` |
| `Q142308365` | Luo Xiaohei Zhanji: Xueqian Pian | anidb:20516, anilist:206244, mal:65072 | web series season | `admitted` |
| `Q142331169` | Umineko When They Cry | anidb:20577, anilist:220419, mal:65585 | anime project | `unclear_type` |
| `Q142442346` | Tales of Reincarnation in Maydare | mal:65682 | anime project | `unclear_type` |
| `Q142543955` | DemVAMPS | mal:65170 | *(none)* | `unclear_type` |
| `Q142840119` | Crowned in a Hundred Days Season 1 | anidb:20151, anilist:213484, mal:62957 | animated television season, web series season | `admitted` |
| `Q142842410` | Agate Season 1 | anidb:18375, anilist:141914, mal:55731 | web series season | `admitted` |
| `Q142842440` | Agate Season 2 | anidb:18784, anilist:174702, mal:57575 | web series season | `admitted` |

## Image Coverage

Report-only coverage from Wikidata image statements and Wikimedia Commons extmetadata.

| Property | Label | Titles |
| --- | --- | ---: |
| `P3383` | Film poster | 0 |
| `P154` | Logo | 443 |
| `P18` | Image | 79 |

| Licence Group | Files |
| --- | ---: |
| CC0/public domain | 488 |
| CC BY | 10 |
| CC BY-SA | 18 |
| NC/ND | 0 |
| unknown | 3 |

- **Titles with at least one image in an acceptable licence (CC0/public domain, CC BY, CC BY-SA):** 514

### Example Titles (up to 20)

| QID | Title | File | Licence |
| --- | --- | --- | --- |
| `Q662` | Neon Genesis Evangelion | エヴァンゲリオン.svg | Public domain |
| `Q4277` | Gurren Lagann | Tengen Toppa Gurren Lagann logo.svg | Public domain |
| `Q25059` | Penguindrum | Mawaru-Penguindrum.svg | Public domain |
| `Q29011` | Howl's Moving Castle | Hauru no Ugoku Shiro.gif | Public domain |
| `Q39571` | My Neighbor Totoro | Tonari no Totoro title (green).jpg | Public domain |
| `Q40085` | Harmony | Harmony (2015 film) poster.jpg | unknown |
| `Q51543` | The Cat Returns | Neko no ongaeshi logo.jpg | Public domain |
| `Q53353` | Puella Magi Madoka Magica | Mahō Shōjo Madoka Magika (Logo).svg | Public domain |
| `Q92808` | Steel Jeeg | Jeeg robot d'acciaio - Kotetsu Jeeg.jpg | CC BY-SA 4.0 |
| `Q132053` | Puni Puni Poemy | Puni Puni Poemy logo.png | CC BY-SA 4.0 |
| `Q143276` | Samurai Champloo | Samurai-Champloo-Logo-Red.png | CC BY-SA 4.0 |
| `Q143513` | 5 Centimeters Per Second | 5cm per second logo.svg | Public domain |
| `Q150044` | Resident Evil: Damnation | Resident Evil Damnation logo.jpg | CC0 |
| `Q155653` | Spirited Away | Sen to Chihiro no kamikakushi title.jpg | Public domain |
| `Q167206` | Pom Poko | Heisei tanuki gassen ponpoko title.jpg | Public domain |
| `Q182206` | Evangelion: 3.0 You Can (Not) Redo | Evangelion-3.0-Logo-blue-Vector.svg | Public domain |
| `Q186572` | Princess Mononoke | Princess Mononoke logo.png | Public domain |
| `Q194726` | From Up on Poppy Hill | Kokuriko-zaka kara title text.png | Public domain |
| `Q196602` | Kiki's Delivery Service | Kiki’s Delivery Service.png | Public domain |
| `Q211183` | Tamako Market | Tamako Market logo.svg | Public domain |
