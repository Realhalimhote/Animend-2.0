# AniMend Wikidata Catalogue Report

- **Generated (UTC):** 2026-12-25
- **Mode used:** full (forced via --mode full)
- **Total titles:** 8774
- **Held back titles:** 61
- **Excluded titles (`exclude.csv`):** 25
- Adult titles included (tagged Rx - Hentai): 173
- **Wikidata (auto):** 8774
- **Wikidata (unchanged preserved):** 0
- **Wikidata (with manual override):** 0
- **Manual (existing ID / QID-only / new):** 0 / 0 / 0

## Run Changes

| Metric | Count |
| --- | ---: |
| Changed | 732 |
| New | 142 |
| Removed | 10 |
| Unchanged | 7900 |
| Status re-checked | 0 |

## Held Back by Reason

| Reason | Count |
| --- | ---: |
| `unclear_type` | 34 |
| `not_japanese_or_chinese` | 15 |
| `no_title` | 11 |
| `unrecognised_format` | 1 |

## Classification Fill Sources

Provenance counts for included Wikidata titles before any manual override.

| Field | Own data | Source work | Magazine | Franchise | Still empty |
| --- | ---: | ---: | ---: | ---: | ---: |
| `genres` | 4348 | 726 | 0 | 492 | 3208 |
| `themes` | 1682 | 396 | 0 | 216 | 6480 |
| `demographics` | 62 | 4 | 1436 | 28 | 7244 |

## Top 30 Unmapped Labels

| Rank | Label | Count |
| ---: | --- | ---: |
| 1 | `biopunk` | 42 |
| 2 | `love triangle romance` | 41 |
| 3 | `animated film` | 40 |
| 4 | `comedy television series` | 40 |
| 5 | `anti-war fiction` | 39 |
| 6 | `light novel` | 38 |
| 7 | `science fiction video game` | 36 |
| 8 | `idol anime and manga` | 34 |
| 9 | `romance adventure game` | 33 |
| 10 | `fantasy television series` | 31 |
| 11 | `xianxia` | 29 |
| 12 | `bishōjo game` | 27 |
| 13 | `children's fiction` | 27 |
| 14 | `band anime and manga` | 26 |
| 15 | `action television series` | 25 |
| 16 | `action game` | 24 |
| 17 | `action role-playing game` | 24 |
| 18 | `j-pop` | 24 |
| 19 | `video game magazine` | 24 |
| 20 | `xuanhuan` | 24 |
| 21 | `adventure television series` | 23 |
| 22 | `pirate fiction` | 23 |
| 23 | `crossover fiction` | 22 |
| 24 | `gacha game` | 22 |
| 25 | `manga` | 22 |
| 26 | `adventure video game` | 19 |
| 27 | `drama television series` | 19 |
| 28 | `fairy tale` | 19 |
| 29 | `romantic fiction` | 19 |
| 30 | `science fiction television series` | 17 |

## Field Fill Rates

| Field | Filled | Percentage |
| --- | ---: | ---: |
| `anime_id` | 8774 | 100.0% |
| `title` | 8774 | 100.0% |
| `english_title` | 8495 | 96.8% |
| `japanese_title` | 8535 | 97.3% |
| `synopsis` | 8774 | 100.0% |
| `type` | 8774 | 100.0% |
| `source` | 0 | 0.0% |
| `episodes` | 4935 | 56.2% |
| `status` | 6415 | 73.1% |
| `duration` | 1616 | 18.4% |
| `rating` | 173 | 2.0% |
| `year` | 7848 | 89.4% |
| `season` | 5341 | 60.9% |
| `score` | 0 | 0.0% |
| `scored_by` | 0 | 0.0% |
| `members` | 0 | 0.0% |
| `favorites` | 0 | 0.0% |
| `rank` | 0 | 0.0% |
| `popularity` | 8774 | 100.0% |
| `genres` | 5570 | 63.5% |
| `explicit_genres` | 0 | 0.0% |
| `themes` | 2294 | 26.1% |
| `demographics` | 1530 | 17.4% |
| `studios` | 5209 | 59.4% |

## Items per Wikidata Class / Discovery Signal

| Class / Property | Label | Items |
| --- | --- | ---: |
| `P4086` | MyAnimeList anime ID (discovery only) | 7391 |
| `Q63952888` | anime television series | 4693 |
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
| Class discovery | 3.11 |
| P4086 discovery | 0.70 |
| Item details | 261.81 |
| Title fallback | 1.14 |
| Enrichment | 248.66 |
| Cross-reference check | 0.89 |
| Collate & report | 0.96 |
| Image coverage | 179.20 |
| **Total** | **696.48** |

## Cross-Reference Admission

- **Admission enabled:** `True`
- **Candidates evaluated:** 143
- **Would-admit:** 84
- **Admitted:** 76
- **Included via include.csv:** 8
- **Held back for unclear type:** 34
- **Rejected by rule a (insufficient external IDs):** 0
- **Rejected by rule b (no qualifying class label / ID count):** 1
- **Rejected by rule c (excluded P31 class label):** 0
- **Excluded (`exclude.csv`):** 25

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
| `Q28065884` | 22/7 | anidb:13399, anilist:101776, kitsu:40868, mal:36191 | female idol group, girl group | `excluded` |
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
| `Q116177963` | My Three Body Season 3 | anilist:123028, mal:42461 | web series season, animated television season | `admitted` |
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
| `Q134589207` | Balala the Fairies: Magic Star Fate Castle | anidb:17593, anilist:151780, mal:56132 | animated television season, web series season | `admitted` |
| `Q135668402` | Against the Gods | anilist:134095, mal:55745 | animated web series | `admitted` |
| `Q135702172` | Disney Twisted-Wonderland: The Animation | anidb:16908, anilist:140291, ann:24872, mal:50139 | anime series | `admitted` |
| `Q136027036` | Lord of Mysteries | mal:49818 | animated web series | `excluded` |
| `Q136028097` | Lord of Mysteries: The Clown | anidb:19357, anilist:137667, mal:49818 | web series season, animated television season | `admitted` |
| `Q136147704` | Lee's Detective Agency | anilist:140665, mal:53852 | miniseries, animated web series | `admitted` |
| `Q136261721` | Dragon Raja II -The Mourner's Eyes- | anidb:19480, anilist:157692, mal:59662 | web series season | `admitted` |
| `Q136308905` | The Most Powerful Vendor | anilist:198695, mal:60586 | animated web series | `admitted` |
| `Q136356005` | Slay the Gods, season 1 | anidb:18801, anilist:168105, kitsu:48625, mal:59306 | web series season, animated television season | `admitted` |
| `Q136409699` | Apprentice Nail Artist in a Foreign Land | anilist:199592, mal:62606 | anime project | `unclear_type` |
| `Q136530433` | Left-Hand Layup! 2nd Season | anidb:19130, anilist:168116, mal:60415 | web series season, animated television season | `admitted` |
| `Q136647664` | The Fated Magical Princess: Who Made Me a Princess: Season 1 | anidb:19583, anilist:165530, ann:37820, mal:57353 | web series season, animated television season | `admitted` |
| `Q136702055` | Throne of Seal 2nd Season | anidb:18458, anilist:153499, mal:52684 | web series season, animated television season | `admitted` |
| `Q136702059` | Throne of Seal 1st Season | anidb:17350, anilist:146409, mal:51335 | web series season, animated television season | `admitted` |
| `Q136749318` | Stellar Transformation 6 | anidb:19137, anilist:168082, kitsu:48057, mal:607871 | web series season, animated television season | `admitted` |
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
| `Q140639674` | White Lightning Season 2 | anilist:216175, mal:64653 | web series season, animated television season | `admitted` |
| `Q140639685` | White Lightning Season 1 | anidb:18804, anilist:137802, mal:51333 | web series season, animated television season | `admitted` |
| `Q140680217` | 端脳 第1期 | anilist:99708, mal:28673 | web series season, animated television season | `admitted` |
| `Q141099224` | パンダ李 第1期 | anidb:20232, anilist:211220, mal:63987 | web series season, animated television season | `admitted` |
| `Q141245261` | Pleasant Goat and Big Big Wolf: Rescue Across Time | anidb:16479, anilist:131728, mal:44000 | television series season | `admitted` |
| `Q141245612` | Pleasant Goat and Big Big Wolf (first season) | anidb:13392, anilist:107070, mal:31150 | television series season | `admitted` |
| `Q141246391` | Pleasant Goat and Big Big Wolf: Mighty Little Defenders | anidb:16478, anilist:131727, mal:43999 | *(none)* | `unclear_type` |
| `Q141246665` | Pleasant Goat and Big Big Wolf – Flying Island: The Sky Adventure | anidb:16477, anilist:131726, mal:43998 | *(none)* | `unclear_type` |
| `Q141348202` | You Are a Four Leaf Clover | anilist:216560, ann:40509, mal:64922 | anime project | `unclear_type` |
| `Q141527911` | 記憶管理局 False Memory 第1期 | anidb:19175, anilist:141953, mal:60568 | animated television season, web series season | `admitted` |
| `Q141566208` | Toukiden: Kiwami | anilist:20898, mal:25873 | video game | `excluded` |
| `Q141581441` | 紫禁・御猫房〜紫禁城猫警備室〜 第1期 | anilist:166443, mal:61640 | animated television season, web series season | `admitted` |
| `Q141604046` | 3×3 Eyes | anidb:2, anilist:300, ann:382, kitsu:7749, mal:300 | *(none)* | `unclear_type` |
| `Q141604051` | 3×3 Eyes: Legend of the Divine Demon | anidb:3, anilist:1225, ann:792, kitsu:1102, mal:1225 | *(none)* | `unclear_type` |
| `Q141630502` | Therefore, First Love Was Proven | anidb:20453, anilist:217715, mal:65106 | anime project | `unclear_type` |
| `Q141660639` | Soulmate Adventure 2nd Season | anidb:18159, anilist:141868, mal:55692 | animated television season, web series season | `admitted` |
| `Q141660661` | Soulmate Adventure 1st Season | anidb:13447, anilist:101843, mal:36184 | animated television season, web series season | `admitted` |
| `Q141660683` | Soulmate Adventure 2nd Season Special | anidb:18807, anilist:179839, mal:59391 | animated television season, web series season | `admitted` |
| `Q141674521` | Star Martial God Technique | anilist:129203, mal:47044 | animated web series | `admitted` |
| `Q141678182` | 新・異常生物見聞録：序 第1期 | anilist:156104, mal:60581 | web series season, animated television season | `admitted` |
| `Q141762705` | Kaiju Decode: The Ring of Aidara | anilist:198663, ann:37927, mal:62507 | anime project | `unclear_type` |
| `Q142065837` | 33-sai Dokushin Onna Kishi Taichō | anilist:219616, mal:65324 | anime project | `unclear_type` |
| `Q142247542` | Girls' Frontline | anilist:110521, mal:40151 | animated web series | `admitted` |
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
| `P154` | Logo | 444 |
| `P18` | Image | 78 |

| Licence Group | Files |
| --- | ---: |
| CC0/public domain | 489 |
| CC BY | 9 |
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

## Held back: not made in Japan, Korea or China

- **Held back (`not_japanese_or_chinese`):** 15
- **Titles with no P495 (stayed):** 206

| QID | Title | Language labels | Country labels |
| --- | --- | --- | --- |
| `Q823376` | Die Bambus-Bären-Bande | French | France, Germany |
| `Q838313` | Around the World with Willy Fog | Spanish | Spain |
| `Q913207` | Once Upon a Time... Life | French | France |
| `Q1106732` | Ark | English | United States |
| `Q1613495` | Highlander: The Search for Vengeance | English, Japanese | United States |
| `Q3129561` | Heist: Who Stole the American Dream? | English | United States |
| `Q5837184` | Pac-Man and the Ghostly Adventures | Japanese | United States |
| `Q11339173` | Pozzie | *(none)* | Italy |
| `Q12594696` | Milo's Bug Quest | *(none)* | United States |
| `Q15971587` | Iron Man: Rise of Technovore | Japanese | United States |
| `Q26268317` | Rainbow Magic: Return to Rainspell Island | *(none)* | United Kingdom |
| `Q97339311` | Mighty Orbots | English, Japanese | United States |
| `Q117351362` | Scott Pilgrim Takes Off | English | United States |
| `Q123354230` | Detective Conan: The Million-dollar Pentagram | Japanese | Arabic |
| `Q137004234` | Ninja Hattori-kun Returns | Japanese | India |
