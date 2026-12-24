# AniMend Wikidata Catalogue Report

- **Generated (UTC):** 2026-12-24
- **Mode used:** full (forced via --mode full)
- **Total titles:** 8642
- **Held back titles:** 194
- **Excluded titles (`exclude.csv`):** 24
- Adult titles included (tagged Rx - Hentai): 173
- **Wikidata (auto):** 8642
- **Wikidata (unchanged preserved):** 0
- **Wikidata (with manual override):** 0
- **Manual (existing ID / QID-only / new):** 0 / 0 / 0

## Run Changes

| Metric | Count |
| --- | ---: |
| Changed | 809 |
| New | 0 |
| Removed | 148 |
| Unchanged | 7833 |
| Status re-checked | 0 |

## Held Back by Reason

| Reason | Count |
| --- | ---: |
| `not_japanese_or_chinese` | 148 |
| `unclear_type` | 34 |
| `no_title` | 11 |
| `unrecognised_format` | 1 |

## Classification Fill Sources

Provenance counts for included Wikidata titles before any manual override.

| Field | Own data | Source work | Magazine | Franchise | Still empty |
| --- | ---: | ---: | ---: | ---: | ---: |
| `genres` | 4297 | 721 | 0 | 486 | 3138 |
| `themes` | 1662 | 394 | 0 | 215 | 6371 |
| `demographics` | 52 | 4 | 1436 | 26 | 7124 |

## Top 30 Unmapped Labels

| Rank | Label | Count |
| ---: | --- | ---: |
| 1 | `love triangle romance` | 41 |
| 2 | `anti-war fiction` | 39 |
| 3 | `light novel` | 38 |
| 4 | `animated film` | 36 |
| 5 | `science fiction video game` | 36 |
| 6 | `biopunk` | 35 |
| 7 | `idol anime and manga` | 34 |
| 8 | `romance adventure game` | 33 |
| 9 | `comedy television series` | 31 |
| 10 | `bishōjo game` | 27 |
| 11 | `children's fiction` | 27 |
| 12 | `band anime and manga` | 26 |
| 13 | `action game` | 24 |
| 14 | `action role-playing game` | 24 |
| 15 | `j-pop` | 24 |
| 16 | `video game magazine` | 24 |
| 17 | `pirate fiction` | 23 |
| 18 | `crossover fiction` | 22 |
| 19 | `manga` | 22 |
| 20 | `gacha game` | 21 |
| 21 | `xianxia` | 20 |
| 22 | `adventure video game` | 19 |
| 23 | `fairy tale` | 19 |
| 24 | `romantic fiction` | 19 |
| 25 | `drama television series` | 18 |
| 26 | `fantasy television series` | 17 |
| 27 | `dating sim` | 16 |
| 28 | `otome game` | 15 |
| 29 | `xuanhuan` | 15 |
| 30 | `action television series` | 14 |

## Field Fill Rates

| Field | Filled | Percentage |
| --- | ---: | ---: |
| `anime_id` | 8642 | 100.0% |
| `title` | 8642 | 100.0% |
| `english_title` | 8369 | 96.8% |
| `japanese_title` | 8433 | 97.6% |
| `synopsis` | 8642 | 100.0% |
| `type` | 8642 | 100.0% |
| `source` | 0 | 0.0% |
| `episodes` | 4892 | 56.6% |
| `status` | 6349 | 73.5% |
| `duration` | 1566 | 18.1% |
| `rating` | 173 | 2.0% |
| `year` | 7748 | 89.7% |
| `season` | 5300 | 61.3% |
| `score` | 0 | 0.0% |
| `scored_by` | 0 | 0.0% |
| `members` | 0 | 0.0% |
| `favorites` | 0 | 0.0% |
| `rank` | 0 | 0.0% |
| `popularity` | 8642 | 100.0% |
| `genres` | 5508 | 63.7% |
| `explicit_genres` | 0 | 0.0% |
| `themes` | 2271 | 26.3% |
| `demographics` | 1518 | 17.6% |
| `studios` | 5157 | 59.7% |

## Items per Wikidata Class / Discovery Signal

| Class / Property | Label | Items |
| --- | --- | ---: |
| `P4086` | MyAnimeList anime ID (discovery only) | 7390 |
| `Q63952888` | anime television series | 4694 |
| `Q20650540` | anime film | 1213 |
| `Q220898` | original video animation | 672 |
| `Q1047299` | original net animation | 116 |
| `Q104775758` | anime television special | 84 |

## Title Fallback Sources

Fallback title resolution for Wikidata items missing both `en` and `mul` labels.

| Source | Count |
| --- | ---: |
| English alias | 6 |
| English P1476/P1448 | 0 |
| English Wikipedia | 0 |
| Romanised Japanese | 0 |
| Japanese label | 273 |
| Still empty | 11 |

## Run Timing

| Stage | Elapsed (s) |
| --- | ---: |
| Class discovery | 0.48 |
| P4086 discovery | 0.53 |
| Item details | 47.03 |
| Title fallback | 0.38 |
| Enrichment | 32.78 |
| Cross-reference check | 0.46 |
| Collate & report | 0.63 |
| Image coverage | 16.70 |
| **Total** | **98.98** |

## Cross-Reference Admission

- **Admission enabled:** `True`
- **Candidates evaluated:** 142
- **Would-admit:** 83
- **Admitted:** 75
- **Included via include.csv:** 8
- **Held back for unclear type:** 34
- **Rejected by rule a (insufficient external IDs):** 0
- **Rejected by rule b (no qualifying class label / ID count):** 1
- **Rejected by rule c (excluded P31 class label):** 0
- **Excluded (`exclude.csv`):** 24

| QID | Title | IDs | Class labels | Rule |
| --- | --- | --- | --- | --- |
| `Q445279` | There She Is!! | anidb:8043, anilist:6505, kitsu:4585, mal:6505 | animated web series | `admitted` |
| `Q609334` | On Your Mark | anidb:754, anilist:1047, ann:879, kitsu:937, mal:1047 | animated music video | `excluded` |
| `Q900553` | Yurumates | anidb:9144, anilist:14949, mal:14949 | manga series | `excluded` |
| `Q1122254` | Golgo 13 | anidb:5746, anilist:4039, ann:9341, kitsu:3426, mal:4039 | media franchise | `excluded` |
| `Q1302248` | Super Street Fighter IV | anidb:7321, anilist:8026, kitsu:5176, mal:8026 | video game, esports discipline | `excluded` |
| `Q2291886` | Compiler | anidb:1590, anilist:3026, ann:131, kitsu:13132, mal:3026 | manga series | `excluded` |
| `Q2419200` | Tokimeki Memorial Only Love | anilist:1555, ann:6825, mal:1555 | anime television program | `admitted` |
| `Q2553095` | Kekko Kamen | anidb:1867, anilist:2525, ann:688, kitsu:2290, mal:2525 | film series | `excluded` |
| `Q2632547` | Devilman | anidb:1236, anilist:2252, ann:578, kitsu:2040, mal:2252 | manga, conflation | `excluded` |
| `Q3695858` | Minna Agechau | anidb:3357, anilist:4688, ann:5360, kitsu:3739, mal:4688 | film series | `unclear_type` |
| `Q3796259` | Hello Kitty: Stump Village | anidb:6440, anilist:9770, ann:8943, kitsu:5858, mal:9770 | anime | `unclear_type` |
| `Q3942784` | Lupin VIII | anidb:9861, anilist:13249, ann:2155, kitsu:6922, mal:13249 | anime, manga series | `included_via_include_csv` |
| `Q4037943` | Egao | anidb:1193, anilist:2953, ann:3205, kitsu:2673, mal:2953 | music video | `excluded` |
| `Q5204243` | Daicon III and IV Opening Animations | anidb:2780, ann:817, kitsu:2484, mal:2724 | film series | `excluded` |
| `Q5456041` | Five Numbers! | anidb:8083, anilist:9782, ann:12148, kitsu:5865, mal:9782 | anime | `admitted` |
| `Q10847068` | Euphoria | anidb:8508, anilist:10851, ann:13245, mal:10851 | video game | `excluded` |
| `Q11080554` | Cookin' Idol I! My! Mine! | anilist:6119, mal:6119 | television series | `included_via_include_csv` |
| `Q11239438` | Peeping Life | anidb:7302, anilist:6525, kitsu:4597, mal:6525 | anime | `unclear_type` |
| `Q11276663` | Hirake! Ponkikki | anidb:7164, anilist:130366, ann:4723, kitsu:10596, mal:30027 | television program | `admitted` |
| `Q11326987` | Growing Up With Hello Kitty | anilist:140317, kitsu:9861, mal:25871 | anime television program | `admitted` |
| `Q11346227` | YōYō no Neko Tsumami | anidb:4114, anilist:12771, kitsu:6810, mal:12771 | anime | `unclear_type` |
| `Q11346948` | Raja Maharaja | anidb:12541, anilist:8671, kitsu:5433, mal:8671 | musical work/composition | `excluded` |
| `Q11411017` | Cofun Gal no Coffy | anilist:13501, mal:13501 | media franchise | `excluded` |
| `Q11434197` | Daisuki! Hello Kitty | anidb:5874, anilist:3202, kitsu:2854, mal:3202 | television program | `admitted` |
| `Q11449304` | Uchūjin Pipi | anidb:5073, anilist:19985, ann:23337, kitsu:9684, mal:19985 | television series | `admitted` |
| `Q11496967` | Tezuka Osamu ga Kieta!? 20 Seiki Saigo no Kaijiken | anidb:8488, anilist:4941, ann:10988, kitsu:3862, mal:4941 | anime television program | `admitted` |
| `Q11552374` | Densha Kamo Shirenai | anidb:8400, anilist:6777, kitsu:4711, mal:6777 | single | `excluded` |
| `Q11579258` | Shiroi Kiba White Fang Monogatari | anidb:2360, anilist:5933, kitsu:4349, mal:5933 | anime television program | `admitted` |
| `Q11605236` | Crimson Wolf | anidb:1466, anilist:6090, kitsu:4420, mal:6090 | anime | `unclear_type` |
| `Q12594696` | Milo's Bug Quest | anidb:13194, mal:48197 | television program | `included_via_include_csv` |
| `Q12620638` | Fairy Dick | anidb:3628, anilist:7625, kitsu:5058, mal:7625 | anime | `unclear_type` |
| `Q15267922` | Chain Chronicle | anidb:10971, anilist:20986, ann:16638, kitsu:10071, mal:28833 | video game, anime | `excluded` |
| `Q16168370` | Mischievous Hany | anidb:15750, anilist:17893, mal:17893 | Korean animated series | `admitted` |
| `Q16188107` | Tteodori Kkachi | anidb:8250, mal:35528 | Korean animated series | `admitted` |
| `Q17216128` | Heritage from Father | anilist:2190, mal:2190 | video game | `excluded` |
| `Q19954356` | Bikini Warriors | anidb:11251, anilist:21192, ann:17084, kitsu:10920, mal:30782 | media franchise | `rule_b` |
| `Q20417861` | Beyblade: Metal Fury | anidb:8298, anilist:10370, kitsu:6152, mal:10370 | television series | `admitted` |
| `Q22124166` | Nemurenu Yoru no Chiisana Ohanashi | anilist:165983, ann:21647, mal:27843 | *(none)* | `unclear_type` |
| `Q22127920` | Doamaiger D | anidb:10857, anilist:20873, kitsu:9735, mal:27785 | anime | `unclear_type` |
| `Q22129016` | Tabimachi Late Show | anidb:11835, anilist:21544, ann:17911, kitsu:11668, mal:32309 | anime | `unclear_type` |
| `Q25951920` | Persona 5 The Animation: The Day Breakers | anidb:11607, anilist:21432, kitsu:11602, mal:31645 | anime television program | `admitted` |
| `Q28065884` | 22/7 | anidb:13399, anilist:101776, kitsu:40868, mal:36191 | girl group, female idol group | `excluded` |
| `Q28411489` | Twin Detectives | anidb:13351, anilist:98863, kitsu:12544, mal:33969 | webcomic, manhua series | `excluded` |
| `Q28692441` | Love Rice | anidb:12553, anilist:97862, kitsu:13148, mal:34402 | anime | `unclear_type` |
| `Q48744620` | Korogashi-ya no Pun | anilist:186745, mal:35700 | *(none)* | `unclear_type` |
| `Q55524468` | Keifuku-san | anidb:13697, anilist:101034, ann:20789, kitsu:14141, mal:36156 | anime, direct-to-video | `unclear_type` |
| `Q55736619` | Dino Mecard | mal:37752 | television series | `included_via_include_csv` |
| `Q56345309` | Dragon Ball Z Kai: The Final Chapters | anidb:10452, anilist:20635, kitsu:8351, mal:22777 | anime television program | `admitted` |
| `Q57174099` | Mo Dao Zu Shi | anidb:14162, anilist:101972, kitsu:41036, mal:37208 | animated web series | `admitted` |
| `Q57606006` | Larva Island | anilist:119837, mal:38446 | television series | `included_via_include_csv` |
| `Q60602817` | Voice of Fox | anidb:13735, anilist:102385, ann:21265, kitsu:41942, mal:37106 | anime | `unclear_type` |
| `Q60764505` | The Leader | anidb:14646, anilist:107617, kitsu:42145, mal:39022 | animated web series | `admitted` |
| `Q61099920` | Pipilu Rangers | mal:47806 | television program | `included_via_include_csv` |
| `Q63981729` | Future Boy Conan the Return of the Great Plane | anidb:4676, anilist:2614, kitsu:2378, mal:2614 | anime television program | `admitted` |
| `Q64800360` | from ARGONAVIS | anidb:15256, anilist:113051, kitsu:42688, mal:40677 | musical group | `excluded` |
| `Q105824348` | Schick x Evangelion | kitsu:11143, mal:31115 | anime, television advertisement | `excluded` |
| `Q107645602` | Mrs. Warabi | anidb:16413, anilist:180850, mal:49354 | anime | `unclear_type` |
| `Q107881191` | Shelter | anidb:12482, anilist:97731, kitsu:12668, mal:34320 | animated music video | `excluded` |
| `Q110946281` | The King's Avatar | anidb:12560, anilist:98861, mal:33926 | animated web series | `admitted` |
| `Q114288296` | Alice in Deadly School | anidb:12330, anilist:21569, kitsu:12541, mal:33839 | anime television program | `admitted` |
| `Q116177963` | My Three Body Season 3 | anilist:123028, mal:42461 | animated television season, web series season | `admitted` |
| `Q117864785` | Pleasant Goat and Big Big Wolf – Ultimate Battle: The Next Generation | anidb:16483, anilist:131783, mal:49079 | television series season | `admitted` |
| `Q117865269` | Pleasant Goat and Big Big Wolf: Dunk for Victories | anidb:16482, anilist:131732, mal:49078 | television series season | `admitted` |
| `Q118136196` | Pleasant Goat and Big Big Wolf: Against the Dark Force | anidb:16481, anilist:131731, mal:44002 | television series season | `admitted` |
| `Q118136200` | Pleasant Goat and Big Big Wolf: The Intriguing Alien Guests | anidb:16480, anilist:131729, mal:44001 | television series season | `admitted` |
| `Q118876026` | Gosu | anidb:17990, anilist:163991, ann:27920, mal:55034 | webtoon, manhwa series | `excluded` |
| `Q123465873` | Pokémon Concierge | anilist:162147, mal:54633 | television series | `included_via_include_csv` |
| `Q123531391` | Pleasant Goat and Big Big Wolf: The Little Detective | anidb:16474, anilist:131721, mal:43995 | television series season | `admitted` |
| `Q125034983` | The Richest Man in Game | anidb:18483, anilist:156112, mal:57663 | animated web series | `admitted` |
| `Q125975706` | Ninja Skooler | anidb:18644, anilist:177636, ann:32740, mal:58879 | anime project | `unclear_type` |
| `Q130326053` | Patlabor EZY | anidb:13226, anilist:113555, mal:59889 | anime project | `unclear_type` |
| `Q134455263` | Let Me Check the Walkthrough First!? | anidb:17425, anilist:141882, mal:50571 | animated web series | `admitted` |
| `Q134589207` | Balala the Fairies: Magic Star Fate Castle | anidb:17593, anilist:151780, mal:56132 | web series season, animated television season | `admitted` |
| `Q135668402` | Against the Gods | anilist:134095, mal:55745 | animated web series | `admitted` |
| `Q135702172` | Disney Twisted-Wonderland: The Animation | anidb:16908, anilist:140291, ann:24872, mal:50139 | anime series | `admitted` |
| `Q136027036` | Lord of Mysteries | mal:49818 | animated web series | `excluded` |
| `Q136028097` | Lord of Mysteries: The Clown | anidb:19357, anilist:137667, mal:49818 | animated television season, web series season | `admitted` |
| `Q136147704` | Lee's Detective Agency | anilist:140665, mal:53852 | miniseries, animated web series | `admitted` |
| `Q136261721` | Dragon Raja II -The Mourner's Eyes- | anidb:19480, anilist:157692, mal:59662 | web series season | `admitted` |
| `Q136308905` | The Most Powerful Vendor | anilist:198695, mal:60586 | animated web series | `admitted` |
| `Q136356005` | Slay the Gods, season 1 | anidb:18801, anilist:168105, kitsu:48625, mal:59306 | animated television season, web series season | `admitted` |
| `Q136409699` | Apprentice Nail Artist in a Foreign Land | anilist:199592, mal:62606 | anime project | `unclear_type` |
| `Q136530433` | Left-Hand Layup! 2nd Season | anidb:19130, anilist:168116, mal:60415 | animated television season, web series season | `admitted` |
| `Q136647664` | The Fated Magical Princess: Who Made Me a Princess: Season 1 | anidb:19583, anilist:165530, ann:37820, mal:57353 | animated television season, web series season | `admitted` |
| `Q136702055` | Throne of Seal 2nd Season | anidb:18458, anilist:153499, mal:52684 | animated television season, web series season | `admitted` |
| `Q136702059` | Throne of Seal 1st Season | anidb:17350, anilist:146409, mal:51335 | animated television season, web series season | `admitted` |
| `Q136749318` | Stellar Transformation 6 | anidb:19137, anilist:168082, kitsu:48057, mal:607871 | animated television season, web series season | `admitted` |
| `Q136806568` | GAEA-TIMA the Gigantis | anilist:202385, ann:38020, mal:62967 | anime project | `unclear_type` |
| `Q136927322` | Turning Mecard W, season 1 | anilist:109871, mal:35542 | animated television season | `admitted` |
| `Q136927334` | Turning Mecard W, season 2 | anilist:128977, mal:35543 | animated television season | `admitted` |
| `Q137104012` | The First Order 1 | anidb:18255, anilist:141857, mal:55733 | web series season, animated television season | `admitted` |
| `Q137104038` | The First Order 2 | anidb:19264, anilist:206283, mal:62945 | web series season, animated television season | `admitted` |
| `Q137531126` | Beyond Time's Gaze, Season 1 | anilist:205905, mal:62340 | web series season, animated television season | `admitted` |
| `Q137568268` | On The Edge, season 1 | anidb:16267, anilist:129832, kitsu:44785, mal:48759 | web series season, animated television season | `admitted` |
| `Q137670145` | Hitori No Shita - The Outcast: Season 1 | anidb:12200, anilist:21840, ann:18478, kitsu:12250, mal:33421 | web series season, animated television season | `admitted` |
| `Q137716812` | The Person I Loved Asked Me to Die in My Sister’s Stead | anidb:19815, anilist:205619, ann:38259, mal:63268 | anime project | `unclear_type` |
| `Q137780426` | jade Dynasty Final Season | anidb:20282, anilist:206189, mal:62990 | web series season, animated television season | `admitted` |
| `Q137802578` | Rakshasa Street 1 | anidb:12358, anilist:99707, mal:33350 | web series season, animated television season | `admitted` |
| `Q137802665` | Rakshasa Street 5 | anidb:20604, anilist:202846, mal:62958 | web series season | `admitted` |
| `Q137802735` | Rakshasa Street Ⅳ | anidb:19009, anilist:185723, mal:59969 | web series season, animated television season | `admitted` |
| `Q137802794` | Rakshasa Street, season 3 | anidb:18139, anilist:156080, mal:55790 | web series season, animated television season | `admitted` |
| `Q137802827` | Zhen Hun Jie 2 Chongzhi Ban | anilist:121528, mal:42359 | web series season, animated television season | `admitted` |
| `Q137804140` | Thrud | anilist:141892, mal:56246 | animated web series | `admitted` |
| `Q138427053` | Neon Genesis Evangelion | anilist:208192, mal:63534 | anime project | `excluded` |
| `Q138581160` | The All-Devouring Whale: Homecoming, season 1 | anidb:19323, anilist:191974, kitsu:49892, mal:60572 | web series season, animated television season | `admitted` |
| `Q138798668` | The Condemned Villainess Goes Back in Time and Aims to Become the Ultimate Villain | anilist:212555, ann:38825, mal:63813 | anime project | `unclear_type` |
| `Q139602407` | Dinners with My Darling: How the Former Monster King Ate Her Way to Happiness | anidb:20036, anilist:214874, ann:39356, mal:64091 | anime project | `unclear_type` |
| `Q140361164` | Super Cube: Season 1 | anidb:19234, anilist:166442, mal:60057 | web series season, animated television season | `admitted` |
| `Q140436158` | Jurassic Shadows | anidb:20171, anilist:213879, ann:40275, mal:64556 | anime project | `unclear_type` |
| `Q140455795` | Pleasant Goat Sports Game | anidb:16458, anilist:131567, mal:43982 | *(none)* | `unclear_type` |
| `Q140461309` | Oriental Martial Academy | anilist:212969, mal:62707 | animated web series | `admitted` |
| `Q140639674` | White Lightning Season 2 | anilist:216175, mal:64653 | animated television season, web series season | `admitted` |
| `Q140639685` | White Lightning Season 1 | anidb:18804, anilist:137802, mal:51333 | animated television season, web series season | `admitted` |
| `Q140680217` | 端脳 第1期 | anilist:99708, mal:28673 | animated television season, web series season | `admitted` |
| `Q141099224` | パンダ李 第1期 | anidb:20232, anilist:211220, mal:63987 | animated television season, web series season | `admitted` |
| `Q141245261` | Pleasant Goat and Big Big Wolf: Rescue Across Time | anidb:16479, anilist:131728, mal:44000 | television series season | `admitted` |
| `Q141245612` | Pleasant Goat and Big Big Wolf (first season) | anidb:13392, anilist:107070, mal:31150 | television series season | `admitted` |
| `Q141246391` | Pleasant Goat and Big Big Wolf: Mighty Little Defenders | anidb:16478, anilist:131727, mal:43999 | *(none)* | `unclear_type` |
| `Q141246665` | Pleasant Goat and Big Big Wolf – Flying Island: The Sky Adventure | anidb:16477, anilist:131726, mal:43998 | *(none)* | `unclear_type` |
| `Q141348202` | You Are a Four Leaf Clover | anilist:216560, ann:40509, mal:64922 | anime project | `unclear_type` |
| `Q141527911` | 記憶管理局 False Memory 第1期 | anidb:19175, anilist:141953, mal:60568 | web series season, animated television season | `admitted` |
| `Q141566208` | Toukiden: Kiwami | anilist:20898, mal:25873 | video game | `excluded` |
| `Q141581441` | 紫禁・御猫房〜紫禁城猫警備室〜 第1期 | anilist:166443, mal:61640 | web series season, animated television season | `admitted` |
| `Q141604046` | 3×3 Eyes | anidb:2, anilist:300, ann:382, kitsu:7749, mal:300 | *(none)* | `unclear_type` |
| `Q141604051` | 3×3 Eyes: Legend of the Divine Demon | anidb:3, anilist:1225, ann:792, kitsu:1102, mal:1225 | *(none)* | `unclear_type` |
| `Q141630502` | Therefore, First Love Was Proven | anidb:20453, anilist:217715, mal:65106 | anime project | `unclear_type` |
| `Q141660639` | Soulmate Adventure 2nd Season | anidb:18159, anilist:141868, mal:55692 | web series season, animated television season | `admitted` |
| `Q141660661` | Soulmate Adventure 1st Season | anidb:13447, anilist:101843, mal:36184 | web series season, animated television season | `admitted` |
| `Q141660683` | Soulmate Adventure 2nd Season Special | anidb:18807, anilist:179839, mal:59391 | web series season, animated television season | `admitted` |
| `Q141674521` | Star Martial God Technique | anilist:129203, mal:47044 | animated web series | `admitted` |
| `Q141678182` | 新・異常生物見聞録：序 第1期 | anilist:156104, mal:60581 | web series season, animated television season | `admitted` |
| `Q141762705` | Kaiju Decode: The Ring of Aidara | anilist:198663, ann:37927, mal:62507 | anime project | `unclear_type` |
| `Q142065837` | 33-sai Dokushin Onna Kishi Taichō | anilist:219616, mal:65324 | anime project | `unclear_type` |
| `Q142308295` | The Legend of Luo Xiaohei Season 1 | anidb:14829, anilist:102663, mal:33443 | web series season | `admitted` |
| `Q142308365` | Luo Xiaohei Zhanji: Xueqian Pian | anidb:20516, anilist:206244, mal:65072 | web series season | `admitted` |
| `Q142308368` | The Legend of Luoxiaohei: The Gate of All Living Beings | mal:48791 | web series season | `included_via_include_csv` |
| `Q142331169` | Umineko When They Cry | anidb:20577, anilist:220419, mal:65585 | anime project | `unclear_type` |
| `Q142442346` | Tales of Reincarnation in Maydare | mal:65682 | anime project | `unclear_type` |
| `Q142543955` | DemVAMPS | mal:65170 | *(none)* | `unclear_type` |
| `Q142840119` | Crowned in a Hundred Days Season 1 | anidb:20151, anilist:213484, mal:62957 | web series season, animated television season | `admitted` |
| `Q142842410` | Agate Season 1 | anidb:18375, anilist:141914, mal:55731 | web series season | `admitted` |
| `Q142842440` | Agate Season 2 | anidb:18784, anilist:174702, mal:57575 | web series season | `admitted` |

## Image Coverage

Report-only coverage from Wikidata image statements and Wikimedia Commons extmetadata.

| Property | Label | Titles |
| --- | --- | ---: |
| `P3383` | Film poster | 0 |
| `P154` | Logo | 438 |
| `P18` | Image | 76 |

| Licence Group | Files |
| --- | ---: |
| CC0/public domain | 483 |
| CC BY | 9 |
| CC BY-SA | 17 |
| NC/ND | 0 |
| unknown | 3 |

- **Titles with at least one image in an acceptable licence (CC0/public domain, CC BY, CC BY-SA):** 507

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
| `Q155653` | Spirited Away | Sen to Chihiro no kamikakushi title.jpg | Public domain |
| `Q167206` | Pom Poko | Heisei tanuki gassen ponpoko title.jpg | Public domain |
| `Q182206` | Evangelion: 3.0 You Can (Not) Redo | Evangelion-3.0-Logo-blue-Vector.svg | Public domain |
| `Q186572` | Princess Mononoke | Princess Mononoke logo.png | Public domain |
| `Q194726` | From Up on Poppy Hill | Kokuriko-zaka kara title text.png | Public domain |
| `Q196602` | Kiki's Delivery Service | Kiki’s Delivery Service.png | Public domain |
| `Q211183` | Tamako Market | Tamako Market logo.svg | Public domain |
| `Q236728` | Ponyo | شعار بونيو على جرف البحر.svg | Public domain |

## Held back: not Japanese or Chinese

- **Held back (`not_japanese_or_chinese`):** 148
- **Titles with no P364 (stayed):** 398

| QID | Title | Language labels | Country labels |
| --- | --- | --- | --- |
| `Q130801` | Bernard | Spanish, Korean | Spain, France, South Korea |
| `Q150044` | Resident Evil: Damnation | English | Japan |
| `Q445279` | There She Is!! | Korean | South Korea |
| `Q483447` | Olympus Guardian | Korean | South Korea |
| `Q484226` | My Beautiful Girl, Mari | Korean | South Korea |
| `Q484783` | Aachi & Ssipak | Korean | South Korea |
| `Q488937` | Wonderful Days | Korean | United States, South Korea |
| `Q489500` | Mix Master | Korean | South Korea |
| `Q491579` | Space Gundam V | Korean | South Korea |
| `Q492339` | Robocar Poli | Korean | South Korea |
| `Q494740` | Iron Kid | Korean | South Korea |
| `Q497809` | Leafie, A Hen into the Wild | Korean | South Korea |
| `Q562140` | Yobi, the Five Tailed Fox | Korean | South Korea |
| `Q624254` | Oseam | Korean | South Korea |
| `Q624337` | BASToF Lemon | Korean | South Korea |
| `Q625209` | Voltar the Invincible | Korean | South Korea |
| `Q768001` | First Squad | Russian | Japan, Russia |
| `Q818733` | Alfred J. Kwak | Dutch | Spain, Japan, Netherlands, Germany |
| `Q823376` | Die Bambus-Bären-Bande | French | France, Germany |
| `Q838313` | Around the World with Willy Fog | Spanish | Spain |
| `Q865900` | Birthday Boy | Korean | Australia, South Korea |
| `Q897751` | Cubix | Korean | South Korea |
| `Q901145` | Interstella 5555: The 5tory of the 5ecret 5tar 5ystem | English | Japan, France |
| `Q913207` | Once Upon a Time... Life | French | France |
| `Q1106732` | Ark | English | United States |
| `Q1309220` | Doraemon: Nobita and the Birth of Japan | Hindi | Japan |
| `Q1366626` | Once Upon a Time... Space | French | Japan, France |
| `Q2194608` | Pokémon: The Mastermind of Mirage Pokémon | English | United States, Japan |
| `Q2287397` | Batman: Gotham Knight | English | United States, Japan, South Korea |
| `Q2700340` | Starship Troopers: Invasion | English | Japan, United States |
| `Q2793431` | Dragon Age: Dawn of the Seeker | English | Japan |
| `Q3129561` | Heist: Who Stole the American Dream? | English | United States |
| `Q3418385` | Ramayana: The Legend of Prince Rama | English | Japan, India |
| `Q3658413` | Cardcaptor Sakura: The Movie | English | Japan |
| `Q4120156` | D.I.C.E. | English | United States, Japan |
| `Q6442234` | Kuiba | Putonghua | People's Republic of China |
| `Q6783993` | Mass Effect: Paragon Lost | English | United States, Japan |
| `Q7217734` | Petit Petit Muse | Korean | South Korea |
| `Q7267751` | The Legend of Qin | Putonghua | People's Republic of China |
| `Q7690305` | Tayo the Little Bus | Korean | South Korea |
| `Q7744577` | The King of Pigs | Korean | South Korea |
| `Q7766542` | The Stingiest Man in Town | English | United States, Japan |
| `Q7880568` | Ultraman: The Adventure Begins | English | United States, Japan |
| `Q11331170` | Beanuts | English | Japan |
| `Q15576249` | Pucca | English | United States, South Korea |
| `Q15909519` | Port of Return | Standard Taiwanese Mandarin | Taiwan |
| `Q16162873` | The Satellite Girl and Milk Cow | Korean | South Korea |
| `Q16163527` | The Fake | Korean | South Korea |
| `Q17001097` | Dragon Nest: Warriors' Dawn | English | United States, People's Republic of China |
| `Q17191449` | Appleseed Alpha | English | United States, Japan |
| `Q17500875` | Deus Ex Baryon | Standard Taiwanese Mandarin | Taiwan |
| `Q19854341` | Mask Masters | English, Korean | Malaysia, South Korea |
| `Q21825272` | Turning Mecard | Korean | South Korea |
| `Q22681637` | Resident Evil: Vendetta | English | Japan |
| `Q24841899` | Super Wings | Korean | United States, People's Republic of China, South Korea |
| `Q25207551` | Seoul Station | Korean | South Korea |
| `Q28496979` | Mutafukaz | French | France, Japan |
| `Q28700825` | Turning Mecard W: The Revival of Black Mirror | Korean | South Korea |
| `Q30203541` | Starship Troopers: Traitor of Mars | English | United States, Japan |
| `Q33123641` | Dahufa | Putonghua | People's Republic of China |
| `Q43303084` | Savior of the Earth | Korean | South Korea |
| `Q47358121` | Super Kid | Korean | South Korea |
| `Q55606650` | Cardfight!! Vanguard | Putonghua | Japan |
| `Q55734968` | Miniforce | Korean | South Korea |
| `Q55735377` | Turning Mecard W: Secret of Vandine | Korean | South Korea |
| `Q57568569` | Shining Star | Korean | People's Republic of China, South Korea |
| `Q64691257` | Ttoli Janggun | Korean | South Korea |
| `Q64995911` | The Great Rabbit | no linguistic content | Japan |
| `Q65250648` | Bugsbot Ignition | Korean | People's Republic of China, South Korea |
| `Q65267772` | Synostone | Korean | People's Republic of China, South Korea |
| `Q65297127` | Animal Rescue | Korean | South Korea |
| `Q74107759` | Go Astro Boy Go! | English | France, Japan |
| `Q76013940` | Red Shoes and the Seven Dwarfs | Korean | South Korea |
| `Q93110354` | Fifteen Children Space Adventure | Korean | South Korea |
| `Q99040316` | Beauty Water | Korean | South Korea |
| `Q104848864` | Blade Runner: Black Lotus | English | United States, Japan |
| `Q110946281` | The King's Avatar | Putonghua | People's Republic of China |
| `Q114658732` | Oni: Thunder God's Tale | English | United States, Japan |
| `Q115322550` | Lookism | Korean | South Korea |
| `Q115945817` | The Daily Life of the Immortal King | Putonghua | People's Republic of China |
| `Q115959661` | God Troubles Me | Putonghua | People's Republic of China |
| `Q117351362` | Scott Pilgrim Takes Off | English | United States |
| `Q118106191` | Bastions | Korean | South Korea |
| `Q121347792` | Supertrons | Korean | People's Republic of China, South Korea |
| `Q122602530` | Shasha & Milo | English | France, People's Republic of China, South Korea |
| `Q123569922` | Hero Inside | English | People's Republic of China, Thailand, South Korea |
| `Q124709051` | Swallowed Star | Putonghua | People's Republic of China |
| `Q131937861` | Ne Zha 2 | Putonghua | People's Republic of China |
| `Q133294800` | Dragon Raja | Putonghua | People's Republic of China |
| `Q133354268` | Exorcism Chronicles: The Beginning | Korean | South Korea |
| `Q134588240` | Black Star and the Golden Bat | Korean | South Korea |
| `Q134589207` | Balala the Fairies: Magic Star Fate Castle | Putonghua | People's Republic of China |
| `Q134596656` | Adventurer Carly | Putonghua | People's Republic of China |
| `Q134749049` | White Snake: Afloat | Putonghua | People's Republic of China |
| `Q134979821` | The Summer | Korean | South Korea |
| `Q134979905` | The Summer | Korean | South Korea |
| `Q135420006` | The Legend of Hei 2 | Putonghua | People's Republic of China |
| `Q135432802` | Tom and Jerry: Forbidden Compass | Putonghua | People's Republic of China |
| `Q135639525` | Renegade Immortal (Donghua) | Putonghua | People's Republic of China |
| `Q136035371` | Pyramid Game | Korean | South Korea |
| `Q136147704` | Lee's Detective Agency | Putonghua | People's Republic of China |
| `Q136261721` | Dragon Raja II -The Mourner's Eyes- | Putonghua | Japan, People's Republic of China |
| `Q136261750` | Dragon Raja -The Blazing Dawn- | Putonghua | Japan, People's Republic of China |
| `Q136308905` | The Most Powerful Vendor | Putonghua | People's Republic of China |
| `Q136388804` | My Daughter is a Zombie | Korean | South Korea |
| `Q136442347` | All Saints Street | Putonghua | People's Republic of China |
| `Q136647664` | The Fated Magical Princess: Who Made Me a Princess: Season 1 | Putonghua | Japan, People's Republic of China |
| `Q136749792` | TwinFizz Family | Korean | South Korea |
| `Q136927322` | Turning Mecard W, season 1 | Korean | South Korea |
| `Q136927334` | Turning Mecard W, season 2 | Korean | South Korea |
| `Q137104012` | The First Order 1 | Putonghua | People's Republic of China |
| `Q137104038` | The First Order 2 | Putonghua | People's Republic of China |
| `Q137485155` | Slay the Gods Movie: The Dead of Cangnan | Putonghua | People's Republic of China |
| `Q137531126` | Beyond Time's Gaze, Season 1 | Putonghua | People's Republic of China |
| `Q137568268` | On The Edge, season 1 | Putonghua | People's Republic of China |
| `Q137645222` | Dongguo Xiaojie | Putonghua | People's Republic of China |
| `Q137773160` | Jade Dynasty | Putonghua | People's Republic of China |
| `Q137780426` | jade Dynasty Final Season | Putonghua | *(none)* |
| `Q137780441` | Jade Dynasty Movie：The Past Decade of Gui Li | Putonghua | People's Republic of China |
| `Q137802578` | Rakshasa Street 1 | Putonghua | People's Republic of China |
| `Q137802665` | Rakshasa Street 5 | Putonghua | People's Republic of China |
| `Q137802735` | Rakshasa Street Ⅳ | Putonghua | People's Republic of China |
| `Q137802794` | Rakshasa Street, season 3 | Putonghua | People's Republic of China |
| `Q137802827` | Zhen Hun Jie 2 Chongzhi Ban | Putonghua | People's Republic of China |
| `Q137804140` | Thrud | Putonghua | People's Republic of China |
| `Q137808072` | 4 Week Lovers | Korean | South Korea |
| `Q137808165` | Semantic Error | Korean | South Korea |
| `Q137863161` | I am NeZha 2 | Putonghua | People's Republic of China |
| `Q138503013` | Way of Choices | Putonghua | People's Republic of China |
| `Q138581160` | The All-Devouring Whale: Homecoming, season 1 | Putonghua | People's Republic of China |
| `Q138799936` | In Search of Gods | Putonghua | People's Republic of China |
| `Q139595609` | Pino & Shinoby | Italian | Italy, Japan |
| `Q139967852` | Soul Land: Sword Master | Putonghua | People's Republic of China |
| `Q139971376` | Soul Land Movie: The Battle of Two Gods | Putonghua | People's Republic of China |
| `Q140365745` | False Memory | Putonghua | People's Republic of China |
| `Q140461309` | Oriental Martial Academy | Putonghua | People's Republic of China |
| `Q140680217` | 端脳 第1期 | Putonghua | People's Republic of China |
| `Q140732175` | Three Kingdoms: The Beginning | Putonghua | People's Republic of China |
| `Q141099224` | パンダ李 第1期 | Putonghua | People's Republic of China |
| `Q141527911` | 記憶管理局 False Memory 第1期 | Putonghua | People's Republic of China |
| `Q141581441` | 紫禁・御猫房〜紫禁城猫警備室〜 第1期 | Putonghua | People's Republic of China |
| `Q141678182` | 新・異常生物見聞録：序 第1期 | Putonghua | *(none)* |
| `Q142308295` | The Legend of Luo Xiaohei Season 1 | Putonghua | People's Republic of China |
| `Q142308365` | Luo Xiaohei Zhanji: Xueqian Pian | Putonghua | People's Republic of China |
| `Q142308368` | The Legend of Luoxiaohei: The Gate of All Living Beings | Putonghua | People's Republic of China |
| `Q142840119` | Crowned in a Hundred Days Season 1 | Putonghua | People's Republic of China |
| `Q142842410` | Agate Season 1 | Putonghua | People's Republic of China |
| `Q142842440` | Agate Season 2 | Putonghua | People's Republic of China |
