#!/usr/bin/env python3
"""Collate an anime catalogue for AniMend from Wikidata (CC0).

Uses Python 3 standard library only. Fetches all data from Wikidata's SPARQL
endpoint before modifying any file, validates manual overrides and the ID
registry strictly, enforces a 5% shrink guard, and writes all outputs
atomically.

Outputs (under ``catalogue/`` by default):
  - animend_catalogue.csv  (24 columns, all fields quoted)
  - animend_ids.csv        (permanent ID registry: animend_id, code, wikidata_qid)
  - todo.csv               (held-back titles sorted by wiki_pages descending)
  - manual.csv             (created with starter header on first run; updated
                            only when assigning IDs to new manual-only titles)
  - report.md              (summary counts, hold-back reasons, fill %, classes)
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import email.utils
import hashlib
import json
import logging
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Dict, Iterable, List, Optional, Sequence, Set, Tuple

logger = logging.getLogger(__name__)

SPARQL_ENDPOINT = "https://query.wikidata.org/sparql"
DEFAULT_USER_AGENT = (
    "AniMendCatalogueCollator/1.0 "
    "(https://github.com/Realhalimhote/Animend-2.0; CC0 Wikidata collation)"
)

BATCH_SIZE = 200
FIRST_ANIMEND_ID = 1000001
SHRINK_LIMIT = 0.05
STATE_FILENAME = "collation_state.json"
FULL_REFRESH_MAX_AGE_DAYS = 7
MODIFIED_OVERLAP_DAYS = 3
POPULARITY_STABILITY_THRESHOLD = 100
VALID_MODES: Tuple[str, ...] = ("auto", "incremental", "full")

# Part L / L2 / I2: cross-reference admission and user-managed lists.
XREF_ADMISSION_ENABLED = True
EXCLUDE_FILENAME = "exclude.csv"
EXCLUDE_COLUMNS: List[str] = ["wikidata_qid", "reason"]
INCLUDE_FILENAME = "include.csv"
INCLUDE_COLUMNS: List[str] = ["wikidata_qid", "reason"]

# Part Q: country of origin (P495) + original language (P364) rule.
ORIGIN_COUNTRY_HOLD_REASON = "not_japanese_or_chinese"
ALLOWED_ORIGIN_COUNTRY_LABELS: Set[str] = {
    "japan",
    "south korea",
    "people's republic of china",
    "hong kong",
    "taiwan",
    "macau",
}
ALLOWED_ORIGIN_LANGUAGE_TERMS: Tuple[str, ...] = (
    "japanese",
    "chinese",
    "mandarin",
    "putonghua",
    "cantonese",
    "hokkien",
    "hakka",
    "taiwanese",
    "korean",
)

XREF_PROPERTY_LABELS: Dict[str, str] = {
    "mal": "MyAnimeList anime ID",
    "anilist": "AniList anime ID",
    "anidb": "AniDB anime ID",
    "ann": "Anime News Network anime ID",
    "kitsu": "Kitsu anime ID",
}
XREF_GENERIC_SERIES_LABELS: Set[str] = {
    "television series",
    "television program",
    "television series season",
    "web series",
    "web series season",
    "miniseries",
}
XREF_EXCLUDED_CLASS_TERMS: Tuple[str, ...] = (
    "music video",
    "song",
    "single",
    "album",
    "advertisement",
    "commercial",
    "promotional",
    "trailer",
    "video game",
    "musical work",
    "musical group",
    "band",
    "idol group",
    "fan film",
    "amateur",
    "manga",
    "webcomic",
    "manhwa",
    "manhua",
    "film series",
    "media franchise",
    "conflation",
)
XREF_SERIES_LABEL_TERMS: Tuple[str, ...] = (
    "series",
    "season",
    "broadcast",
    "tv show",
    "television show",
    "television program",
)
XREF_FILM_LABEL_TERMS: Tuple[str, ...] = (
    "film",
    "movie",
    "theatrical",
    "feature",
)

# Part J: image coverage (report-only; never written to animend_catalogue.csv).
COMMONS_API_ENDPOINT = "https://commons.wikimedia.org/w/api.php"
COMMONS_BATCH_SIZE = 50
COMMONS_RATE_LIMIT_SECONDS = 0.2
IMAGE_PROPERTIES: Tuple[Tuple[str, str], ...] = (
    ("P3383", "Film poster"),
    ("P154", "Logo"),
    ("P18", "Image"),
)
LICENCE_GROUPS: Tuple[str, ...] = (
    "CC0/public domain",
    "CC BY",
    "CC BY-SA",
    "NC/ND",
    "unknown",
)
ACCEPTABLE_LICENCE_GROUPS: Set[str] = {
    "CC0/public domain",
    "CC BY",
    "CC BY-SA",
}
IMAGE_COVERAGE_EXAMPLES_LIMIT = 20

OUTPUT_COLUMNS: List[str] = [
    "anime_id",
    "title",
    "english_title",
    "japanese_title",
    "synopsis",
    "type",
    "source",
    "episodes",
    "status",
    "duration",
    "rating",
    "year",
    "season",
    "score",
    "scored_by",
    "members",
    "favorites",
    "rank",
    "popularity",
    "genres",
    "explicit_genres",
    "themes",
    "demographics",
    "studios",
]

LIST_COLUMNS: Set[str] = {
    "genres",
    "explicit_genres",
    "themes",
    "demographics",
    "studios",
}

MANUAL_COLUMNS: List[str] = ["wikidata_qid"] + OUTPUT_COLUMNS
ID_REGISTRY_COLUMNS: List[str] = ["animend_id", "code", "wikidata_qid"]
TODO_COLUMNS: List[str] = ["wikidata_qid", "working_title", "reason", "wiki_pages", "link"]

# Core Wikidata classes requested for discovery.
TARGET_CLASS_LABELS: Dict[str, str] = {
    "Q63952888": "anime television series",
    "Q20650540": "anime film",
    "Q220898": "original video animation",
    "Q1047299": "original net animation",
    "Q104775758": "anime television special",
}

# Wikidata quantity unit QIDs -> multiplier to minutes.
UNIT_TO_MINUTES: Dict[str, float] = {
    "Q7727": 1.0,       # minute
    "Q11574": 1.0 / 60, # second
    "Q25235": 60.0,     # hour
}

# Format mapping from Wikidata P31 QIDs (checked in priority order).
QID_TO_TYPE: Dict[str, str] = {
    "Q104775758": "Special", # anime television special
    "Q220898": "OVA",        # original video animation
    "Q113687694": "OVA",     # original video animation series
    "Q1047299": "ONA",       # original net animation
    "Q113671041": "ONA",     # original net animation series
    "Q20650540": "Movie",    # anime film
    "Q202866": "Movie",      # animated film
    "Q29168811": "Movie",    # animated feature film
    "Q17517379": "Movie",    # animated short film
    "Q506240": "Movie",      # television film
    "Q63952888": "TV",       # anime television series
    "Q100269041": "TV",      # anime television series season
}

ADULT_TERMS: Tuple[str, ...] = ("hentai", "erotic", "pornograph")

# Map lowercased Wikidata genre labels -> (genres, themes, demographics).
GENRE_MAP: Dict[str, Tuple[List[str], List[str], List[str]]] = {
    # Standard AniMend genres
    "action": (["Action"], [], []),
    "action anime": (["Action"], [], []),
    "action-adventure": (["Action", "Adventure"], [], []),
    "action adventure": (["Action", "Adventure"], [], []),
    "adventure": (["Adventure"], [], []),
    "avant-garde": (["Avant Garde"], [], []),
    "avant garde": (["Avant Garde"], [], []),
    "experimental": (["Avant Garde"], [], []),
    "boys' love": (["Boys Love"], [], []),
    "boys love": (["Boys Love"], [], []),
    "yaoi": (["Boys Love"], [], []),
    "shonen-ai": (["Boys Love"], [], []),
    "shounen-ai": (["Boys Love"], [], []),
    "comedy": (["Comedy"], [], []),
    "comic": (["Comedy"], [], []),
    "comedy-drama": (["Comedy", "Drama"], [], []),
    "comedy drama": (["Comedy", "Drama"], [], []),
    "romantic comedy": (["Comedy", "Romance"], [], []),
    "romcom": (["Comedy", "Romance"], [], []),
    "drama": (["Drama"], [], []),
    "ecchi": (["Ecchi"], [], []),
    "erotica": (["Erotica"], [], []),
    "erotic": (["Erotica"], [], []),
    "fantasy": (["Fantasy"], [], []),
    "dark fantasy": (["Fantasy"], [], []),
    "high fantasy": (["Fantasy"], [], []),
    "epic fantasy": (["Fantasy"], [], []),
    "urban fantasy": (["Fantasy"], ["Urban Fantasy"], []),
    "science fantasy": (["Fantasy", "Sci-Fi"], [], []),
    "girls' love": (["Girls Love"], [], []),
    "girls love": (["Girls Love"], [], []),
    "yuri": (["Girls Love"], [], []),
    "shojo-ai": (["Girls Love"], [], []),
    "shoujo-ai": (["Girls Love"], [], []),
    "gourmet": (["Gourmet"], [], []),
    "cooking": (["Gourmet"], [], []),
    "food": (["Gourmet"], [], []),
    "hentai": (["Hentai"], [], []),
    "horror": (["Horror"], [], []),
    "mystery": (["Mystery"], [], []),
    "whodunit": (["Mystery"], [], []),
    "romance": (["Romance"], [], []),
    "romantic": (["Romance"], [], []),
    "science fiction": (["Sci-Fi"], [], []),
    "sci-fi": (["Sci-Fi"], [], []),
    "sci fi": (["Sci-Fi"], [], []),
    "cyberpunk": (["Sci-Fi"], [], []),
    "steampunk": (["Sci-Fi"], [], []),
    "space opera": (["Sci-Fi"], ["Space"], []),
    "slice of life": (["Slice of Life"], [], []),
    "spokon": (["Sports"], [], []),
    "sport": (["Sports"], [], []),
    "sports": (["Sports"], [], []),
    "supernatural": (["Supernatural"], [], []),
    "paranormal": (["Supernatural"], [], []),
    "occult": (["Supernatural"], [], []),
    "suspense": (["Suspense"], [], []),
    "thriller": (["Suspense"], [], []),
    # Themes (explicitly requested + clean exact AniMend matches)
    "mecha": ([], ["Mecha"], []),
    "school": ([], ["School"], []),
    "school life": ([], ["School"], []),
    "high school": ([], ["School"], []),
    "isekai": ([], ["Isekai"], []),
    "music": ([], ["Music"], []),
    "musical": ([], ["Music"], []),
    "historical": ([], ["Historical"], []),
    "historical fiction": ([], ["Historical"], []),
    "period drama": ([], ["Historical"], []),
    "military": ([], ["Military"], []),
    "military science fiction": (["Sci-Fi"], ["Military"], []),
    "war": ([], ["Military"], []),
    "psychological": ([], ["Psychological"], []),
    "psychological thriller": (["Suspense"], ["Psychological"], []),
    "psychological drama": (["Drama"], ["Psychological"], []),
    "martial arts": ([], ["Martial Arts"], []),
    "harem": ([], ["Harem"], []),
    "reverse harem": ([], ["Reverse Harem"], []),
    "vampire": ([], ["Vampire"], []),
    "vampire fiction": ([], ["Vampire"], []),
    "space": ([], ["Space"], []),
    "samurai": ([], ["Samurai"], []),
    "detective": ([], ["Detective"], []),
    "magical girl": ([], ["Mahou Shoujo"], []),
    "mahou shoujo": ([], ["Mahou Shoujo"], []),
    "time travel": ([], ["Time Travel"], []),
    "parody": ([], ["Parody"], []),
    "superhero": ([], ["Super Power"], []),
    "super power": ([], ["Super Power"], []),
    "gore": ([], ["Gore"], []),
    "mythology": ([], ["Mythology"], []),
    "racing": ([], ["Racing"], []),
    "survival": ([], ["Survival"], []),
    "reincarnation": ([], ["Reincarnation"], []),
    "video game": ([], ["Video Game"], []),
    # Demographics
    "shonen": ([], [], ["Shounen"]),
    "shounen": ([], [], ["Shounen"]),
    "shōnen": ([], [], ["Shounen"]),
    "shonen manga": ([], [], ["Shounen"]),
    "shounen manga": ([], [], ["Shounen"]),
    "shojo": ([], [], ["Shoujo"]),
    "shoujo": ([], [], ["Shoujo"]),
    "shōjo": ([], [], ["Shoujo"]),
    "shojo manga": ([], [], ["Shoujo"]),
    "shoujo manga": ([], [], ["Shoujo"]),
    "seinen": ([], [], ["Seinen"]),
    "seinen manga": ([], [], ["Seinen"]),
    "josei": ([], [], ["Josei"]),
    "josei manga": ([], [], ["Josei"]),
    "kodomomuke": ([], [], ["Kids"]),
    "kids": ([], [], ["Kids"]),
    # Additional common Wikidata anime / manga / film labels
    "action fiction": (["Action"], [], []),
    "adventure fiction": (["Adventure"], [], []),
    "comedy fiction": (["Comedy"], [], []),
    "drama fiction": (["Drama"], [], []),
    "fantasy fiction": (["Fantasy"], [], []),
    "horror fiction": (["Horror"], [], []),
    "mystery fiction": (["Mystery"], [], []),
    "romance fiction": (["Romance"], [], []),
    "slice-of-life": (["Slice of Life"], [], []),
    "slice of life fiction": (["Slice of Life"], [], []),
    "sport fiction": (["Sports"], [], []),
    "sports fiction": (["Sports"], [], []),
    "supernatural fiction": (["Supernatural"], [], []),
    "suspense fiction": (["Suspense"], [], []),
    "thriller fiction": (["Suspense"], [], []),
    "historical drama": (["Drama"], ["Historical"], []),
    "military fiction": ([], ["Military"], []),
    "psychological fiction": ([], ["Psychological"], []),
    "psychological horror": (["Horror"], ["Psychological"], []),
    "crime": (["Mystery"], ["Detective"], []),
    "crime fiction": (["Mystery"], ["Detective"], []),
    "detective fiction": (["Mystery"], ["Detective"], []),
    "noir": (["Mystery"], [], []),
    "neo-noir": (["Mystery"], [], []),
    "spy": (["Suspense"], [], []),
    "spy fiction": (["Suspense"], [], []),
    "espionage": (["Suspense"], [], []),
    "dystopian": (["Sci-Fi"], [], []),
    "dystopian fiction": (["Sci-Fi"], [], []),
    "dystopia": (["Sci-Fi"], [], []),
    "post-apocalyptic": ([], ["Post-Apocalyptic"], []),
    "post-apocalyptic fiction": (["Sci-Fi"], ["Survival"], []),
    "apocalyptic": (["Sci-Fi"], ["Survival"], []),
    "apocalyptic and post-apocalyptic fiction": (["Sci-Fi"], ["Survival"], []),
    "coming of age": (["Drama"], [], []),
    "coming-of-age story": (["Drama"], [], []),
    "coming-of-age fiction": (["Drama"], [], []),
    "teen drama": (["Drama"], ["School"], []),
    "teen romance": (["Romance"], ["School"], []),
    "school drama": (["Drama"], ["School"], []),
    "school comedy": (["Comedy"], ["School"], []),
    "romantic drama": (["Drama", "Romance"], [], []),
    "romance drama": (["Drama", "Romance"], [], []),
    "tragedy": (["Drama"], [], []),
    "tragicomedy": (["Comedy", "Drama"], [], []),
    "slapstick": (["Comedy"], ["Gag Humor"], []),
    "gag": (["Comedy"], ["Gag Humor"], []),
    "gag comedy": (["Comedy"], ["Gag Humor"], []),
    "gag humor": (["Comedy"], ["Gag Humor"], []),
    "satire": (["Comedy"], ["Parody"], []),
    "spoof": (["Comedy"], ["Parody"], []),
    "magical realism": (["Fantasy"], [], []),
    "sword and sorcery": (["Fantasy"], [], []),
    "sword-and-sorcery": (["Fantasy"], [], []),
    "yokai": (["Supernatural"], ["Mythology"], []),
    "youkai": (["Supernatural"], ["Mythology"], []),
    "zombie": (["Horror"], ["Survival"], []),
    "zombie fiction": (["Horror"], ["Survival"], []),
    "superhero fiction": (["Action"], ["Super Power"], []),
    "space western": (["Sci-Fi"], ["Space"], []),
    "time-travel": ([], ["Time Travel"], []),
    "virtual reality": (["Sci-Fi"], ["Video Game"], []),
    "video game fiction": ([], ["Video Game"], []),
    "workplace": ([], ["Workplace"], []),
    "workplace drama": (["Drama"], ["Workplace"], []),
    "medical": ([], ["Medical"], []),
    "medical drama": (["Drama"], ["Medical"], []),
    "childcare": ([], ["Childcare"], []),
    "pets": ([], ["Pets"], []),
    "combat sports": (["Sports"], ["Combat Sports"], []),
    "team sports": (["Sports"], ["Team Sports"], []),
    "organized crime": ([], ["Organized Crime"], []),
    "mafia": ([], ["Organized Crime"], []),
    "yakuza": ([], ["Organized Crime"], []),
    "shōnen-ai": (["Boys Love"], [], []),
    "shōjo-ai": (["Girls Love"], [], []),
    "iyashikei": (["Slice of Life"], ["Iyashikei"], []),
    "cgdct": ([], ["CGDCT"], []),
    "delinquent": ([], ["Delinquents"], []),
    "delinquents": ([], ["Delinquents"], []),
    "otaku": ([], ["Otaku Culture"], []),
    "otaku culture": ([], ["Otaku Culture"], []),
    "performing arts": ([], ["Performing Arts"], []),
    "visual arts": ([], ["Visual Arts"], []),
    "showbiz": ([], ["Showbiz"], []),
    "anthropomorphic": ([], ["Anthropomorphic"], []),
    "cross-dressing": ([], ["Crossdressing"], []),
    "crossdressing": ([], ["Crossdressing"], []),
    "gender bender": ([], ["Magical Sex Shift"], []),
    "magical sex shift": ([], ["Magical Sex Shift"], []),
    "love polygon": ([], ["Love Polygon"], []),
    "villainess": ([], ["Villainess"], []),
    "strategy game": ([], ["Strategy Game"], []),
    "high stakes game": ([], ["High Stakes Game"], []),
    "educational": ([], ["Educational"], []),
    "adult cast": ([], ["Adult Cast"], []),
    "kodomo": ([], [], ["Kids"]),
    "children": ([], [], ["Kids"]),
    "children's": ([], [], ["Kids"]),
    "children's television series": ([], [], ["Kids"]),
    "romantic fantasy": (["Fantasy", "Romance"], [], []),
    "science fiction film": (["Sci-Fi"], [], []),
    "action film": (["Action"], [], []),
    "adventure film": (["Adventure"], [], []),
    "comedy film": (["Comedy"], [], []),
    "drama film": (["Drama"], [], []),
    "fantasy film": (["Fantasy"], [], []),
    "horror film": (["Horror"], [], []),
    "mystery film": (["Mystery"], [], []),
    "romance film": (["Romance"], [], []),
    "thriller film": (["Suspense"], [], []),
    "war film": ([], ["Military"], []),
    "parody film": (["Comedy"], ["Parody"], []),
    "erotic anime": (["Erotica"], [], []),
    "erotic manga": (["Erotica"], [], []),
    "pornography": (["Hentai"], [], []),
    "pornographic": (["Hentai"], [], []),
}

IGNORED_GENRE_LABELS: Set[str] = {
    "visual novel",
    "role-playing video game",
    "eroge",
    "anime",
    "family film",
    "lgbt-related television series",
    "cute girls doing cute things",
    "coming-of-age",
}

ALLOWED_MAGAZINE_DEMOGRAPHICS: Set[str] = {"Shounen", "Shoujo", "Seinen", "Josei"}
CLASSIFICATION_FIELDS: Tuple[str, ...] = ("genres", "themes", "demographics")
PROVENANCE_SOURCES: Tuple[str, ...] = (
    "own",
    "source_work",
    "magazine",
    "franchise",
    "empty",
)

VALID_TYPES: Set[str] = {"TV", "Movie", "OVA", "ONA", "Special"}
QID_RE = re.compile(r"^Q\d+$")
ISO_DATE_RE = re.compile(r"^\+?(\d{4})-(\d{2})-(\d{2})")

ENGLISH_LANG_TAGS: Tuple[str, ...] = ("en", "en-gb", "en-ca", "en-us", "en-au")
ENGLISH_LANG_TAG_SET: Set[str] = set(ENGLISH_LANG_TAGS)
TITLE_FALLBACK_ORDER: Tuple[Tuple[str, str], ...] = (
    ("en_alias", "English alias"),
    ("en_p1476_p1448", "English P1476/P1448"),
    ("enwiki", "English Wikipedia"),
    ("romaji", "Romanised Japanese"),
    ("ja_label", "Japanese label"),
    ("empty", "Still empty"),
)
WIKI_DISAMBIG_RE = re.compile(
    r"\s*\("
    r"(?:"
    r"(?:\d{4}\s+)?(?:"
    r"anime(?:\s+(?:tv|television)\s+series|\s+series|\s+film|\s+special)?|"
    r"animated(?:\s+(?:tv|television)\s+series|\s+series|\s+feature\s+film|\s+short\s+film|\s+film)?|"
    r"(?:tv|television)\s+(?:series|special|film)|"
    r"original\s+(?:video|net)\s+animation|"
    r"ova|ona|film|movie|manga|special|series|franchise|web\s+series|"
    r"short\s+film|feature\s+film|video\s+game|light\s+novel|novel"
    r")"
    r"|season\s+\d+"
    r")\)\s*$",
    re.IGNORECASE,
)


class CollationError(RuntimeError):
    """Raised when validation, safety guards, or Wikidata fetching fails."""


@dataclass
class WikidataDate:
    raw: str
    precision: int
    year: int
    month: int
    day: int


@dataclass
class WikidataItem:
    qid: str
    en_label: str = ""
    mul_label: str = ""
    ja_label: str = ""
    instance_of: List[Tuple[str, str]] = field(default_factory=list)  # (qid, label)
    episodes: List[str] = field(default_factory=list)
    durations_min: List[float] = field(default_factory=list)
    studios: List[str] = field(default_factory=list)
    genres: List[str] = field(default_factory=list)
    sitelinks: Optional[int] = None
    start_dates: List[WikidataDate] = field(default_factory=list)
    pub_dates: List[WikidataDate] = field(default_factory=list)
    end_dates: List[WikidataDate] = field(default_factory=list)
    en_aliases: List[str] = field(default_factory=list)
    en_p1476_p1448: List[str] = field(default_factory=list)
    enwiki_title: str = ""
    romaji_titles: List[str] = field(default_factory=list)
    original_languages: List[Tuple[str, str]] = field(default_factory=list)  # (qid, en_label)
    countries_of_origin: List[Tuple[str, str]] = field(default_factory=list)  # (qid, en_label)
    parts: List[str] = field(default_factory=list)


@dataclass
class EnrichmentData:
    """Supplemental Wikidata links/labels for automatic classification inheritance."""

    source_works: Dict[str, List[str]] = field(default_factory=dict)
    source_genres: Dict[str, List[str]] = field(default_factory=dict)
    source_instance_of: Dict[str, List[str]] = field(default_factory=dict)
    source_magazines: Dict[str, List[str]] = field(default_factory=dict)
    magazine_genres: Dict[str, List[str]] = field(default_factory=dict)
    magazine_audiences: Dict[str, List[str]] = field(default_factory=dict)
    franchise_hop1: Dict[str, List[str]] = field(default_factory=dict)
    franchise_hop2: Dict[str, List[str]] = field(default_factory=dict)
    related_genres: Dict[str, List[str]] = field(default_factory=dict)


@dataclass
class IdEntry:
    animend_id: int
    code: str
    wikidata_qid: str


@dataclass
class IdRegistry:
    entries: List[IdEntry] = field(default_factory=list)
    by_id: Dict[int, IdEntry] = field(default_factory=dict)
    by_qid: Dict[str, IdEntry] = field(default_factory=dict)
    next_id: int = FIRST_ANIMEND_ID
    dirty: bool = False

    def add_entry(self, entry: IdEntry) -> None:
        if entry.animend_id in self.by_id:
            raise CollationError(
                f"Duplicate animend_id {entry.animend_id} in animend_ids.csv."
            )
        if entry.wikidata_qid and entry.wikidata_qid in self.by_qid:
            raise CollationError(
                f"Duplicate wikidata_qid {entry.wikidata_qid} in animend_ids.csv."
            )
        self.entries.append(entry)
        self.by_id[entry.animend_id] = entry
        if entry.wikidata_qid:
            self.by_qid[entry.wikidata_qid] = entry
        if entry.animend_id >= self.next_id:
            self.next_id = entry.animend_id + 1

    def get_or_assign(self, wikidata_qid: str = "") -> IdEntry:
        qid = wikidata_qid.strip()
        if qid and qid in self.by_qid:
            return self.by_qid[qid]
        animend_id = self.next_id
        self.next_id += 1
        code = format_code(animend_id)
        entry = IdEntry(animend_id=animend_id, code=code, wikidata_qid=qid)
        self.entries.append(entry)
        self.by_id[animend_id] = entry
        if qid:
            self.by_qid[qid] = entry
        self.dirty = True
        return entry

    def bind_qid(self, animend_id: int, wikidata_qid: str) -> IdEntry:
        qid = wikidata_qid.strip()
        if animend_id not in self.by_id:
            raise CollationError(
                f"Cannot bind {qid} to unknown anime_id {animend_id}."
            )
        entry = self.by_id[animend_id]
        existing_qid_entry = self.by_qid.get(qid)
        if existing_qid_entry is not None and existing_qid_entry.animend_id != animend_id:
            raise CollationError(
                f"QID conflict: {qid} is already assigned to anime_id "
                f"{existing_qid_entry.animend_id}, not {animend_id}."
            )
        if entry.wikidata_qid and entry.wikidata_qid != qid:
            raise CollationError(
                f"QID conflict: anime_id {animend_id} is already bound to "
                f"{entry.wikidata_qid}, not {qid}."
            )
        if entry.wikidata_qid != qid:
            entry.wikidata_qid = qid
            self.by_qid[qid] = entry
            self.dirty = True
        return entry


@dataclass
class ManualRow:
    row_number: int
    values: Dict[str, str]

    @property
    def wikidata_qid(self) -> str:
        return self.values.get("wikidata_qid", "").strip()

    @property
    def anime_id(self) -> str:
        return self.values.get("anime_id", "").strip()


def format_code(animend_id: int) -> str:
    """Format an AniMend permanent ID (e.g. 1000001 -> AM-000001)."""
    offset = animend_id - (FIRST_ANIMEND_ID - 1)
    if offset < 1:
        offset = animend_id
    return f"AM-{offset:06d}"


def normalize_title(text: str) -> str:
    """Normalize a title for duplicate / manual-entry matching."""
    cleaned = re.sub(r"[\s:;\-–—_.,!?'\"()\[\]/]+", " ", text.strip().lower())
    return re.sub(r"\s+", " ", cleaned).strip()


def parse_retry_after(header_value: Optional[str]) -> Optional[float]:
    """Parse HTTP Retry-After header (seconds or HTTP-date)."""
    if not header_value:
        return None
    raw = header_value.strip()
    try:
        delay = float(raw)
        return max(0.0, delay)
    except ValueError:
        pass
    try:
        parsed_dt = email.utils.parsedate_to_datetime(raw)
        if parsed_dt.tzinfo is None:
            parsed_dt = parsed_dt.replace(tzinfo=dt.timezone.utc)
        now = dt.datetime.now(dt.timezone.utc)
        return max(0.0, (parsed_dt - now).total_seconds())
    except (TypeError, ValueError):
        return None


def sparql(
    query: str,
    *,
    endpoint: str = SPARQL_ENDPOINT,
    user_agent: str = DEFAULT_USER_AGENT,
    timeout: int = 90,
    max_retries: int = 5,
    base_backoff: float = 2.0,
    sleep_fn: Callable[[float], None] = time.sleep,
    opener: Optional[Callable[..., Any]] = None,
) -> Dict[str, Any]:
    """Execute a SPARQL query against Wikidata with retry/backoff."""
    encoded = urllib.parse.urlencode({"query": query, "format": "json"}).encode("utf-8")
    req = urllib.request.Request(
        endpoint,
        data=encoded,
        headers={
            "Accept": "application/sparql-results+json",
            "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
            "User-Agent": user_agent,
        },
        method="POST",
    )
    open_fn = opener or urllib.request.urlopen

    last_err: Optional[Exception] = None
    for attempt in range(max_retries + 1):
        try:
            with open_fn(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
            return json.loads(raw)
        except urllib.error.HTTPError as exc:
            last_err = exc
            if exc.code in (429, 500, 502, 503, 504) and attempt < max_retries:
                retry_after = parse_retry_after(
                    exc.headers.get("Retry-After") if exc.headers else None
                )
                delay = (
                    retry_after
                    if retry_after is not None
                    else base_backoff * (2 ** attempt)
                )
                sleep_fn(delay)
                continue
            raise CollationError(
                f"Wikidata SPARQL HTTP error {exc.code}: {exc.reason}"
            ) from exc
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
            last_err = exc
            if attempt < max_retries:
                sleep_fn(base_backoff * (2 ** attempt))
                continue
            raise CollationError(f"Wikidata SPARQL request failed: {exc}") from exc

    raise CollationError(f"Wikidata SPARQL request failed after retries: {last_err}")


def build_class_discovery_query() -> str:
    classes = " ".join(f"wd:{qid}" for qid in TARGET_CLASS_LABELS)
    return (
        "SELECT DISTINCT ?item ?cls WHERE {\n"
        f"  VALUES ?cls {{ {classes} }}\n"
        "  ?item wdt:P31 ?cls .\n"
        "}"
    )


def build_p4086_discovery_query() -> str:
    return (
        "SELECT DISTINCT ?item WHERE {\n"
        "  ?item wdt:P4086 [] .\n"
        "}"
    )


def build_details_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?prop ?val ?lang ?prec ?unit WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  {\n"
        "    ?item rdfs:label ?val .\n"
        '    BIND("label" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        '    FILTER(?lang IN ("en", "mul", "ja"))\n'
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P31 ?cls .\n"
        '    OPTIONAL { ?cls rdfs:label ?clsLabel . FILTER(LANG(?clsLabel) = "en") }\n'
        '    BIND("instance_of" AS ?prop)\n'
        '    BIND(CONCAT(REPLACE(STR(?cls), "^.*/", ""), "|", COALESCE(?clsLabel, "")) AS ?val)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item p:P1113 ?stmt .\n"
        "    ?stmt wikibase:rank ?r ; ps:P1113 ?val .\n"
        "    FILTER(?r != wikibase:DeprecatedRank)\n"
        '    BIND("episodes" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item p:P2047 ?stmt .\n"
        "    ?stmt wikibase:rank ?r ; psv:P2047 ?dv .\n"
        "    FILTER(?r != wikibase:DeprecatedRank)\n"
        "    ?dv wikibase:quantityAmount ?val ; wikibase:quantityUnit ?unit .\n"
        '    BIND("duration" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P272 ?st .\n"
        '    OPTIONAL { ?st rdfs:label ?stEn . FILTER(LANG(?stEn) = "en") }\n'
        '    OPTIONAL { ?st rdfs:label ?stMul . FILTER(LANG(?stMul) = "mul") }\n'
        '    OPTIONAL { ?st rdfs:label ?stJa . FILTER(LANG(?stJa) = "ja") }\n'
        '    BIND("studio" AS ?prop)\n'
        "    BIND(COALESCE(?stEn, ?stMul, ?stJa) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P136 ?gn .\n"
        '    OPTIONAL { ?gn rdfs:label ?gnEn . FILTER(LANG(?gnEn) = "en") }\n'
        '    OPTIONAL { ?gn rdfs:label ?gnMul . FILTER(LANG(?gnMul) = "mul") }\n'
        '    BIND("genre" AS ?prop)\n'
        "    BIND(COALESCE(?gnEn, ?gnMul) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wikibase:sitelinks ?val .\n"
        '    BIND("sitelinks" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item p:P580 ?stmt .\n"
        "    ?stmt wikibase:rank ?r ; psv:P580 ?tv .\n"
        "    FILTER(?r != wikibase:DeprecatedRank)\n"
        "    ?tv wikibase:timeValue ?val ; wikibase:timePrecision ?prec .\n"
        '    BIND("start_date" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item p:P577 ?stmt .\n"
        "    ?stmt wikibase:rank ?r ; psv:P577 ?tv .\n"
        "    FILTER(?r != wikibase:DeprecatedRank)\n"
        "    ?tv wikibase:timeValue ?val ; wikibase:timePrecision ?prec .\n"
        '    BIND("pub_date" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item p:P582 ?stmt .\n"
        "    ?stmt wikibase:rank ?r ; psv:P582 ?tv .\n"
        "    FILTER(?r != wikibase:DeprecatedRank)\n"
        "    ?tv wikibase:timeValue ?val ; wikibase:timePrecision ?prec .\n"
        '    BIND("end_date" AS ?prop)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P364 ?origLang .\n"
        "    FILTER(ISIRI(?origLang))\n"
        '    OPTIONAL { ?origLang rdfs:label ?origLangLabel . FILTER(LANG(?origLangLabel) = "en") }\n'
        '    BIND("original_language" AS ?prop)\n'
        '    BIND(CONCAT(REPLACE(STR(?origLang), "^.*/", ""), "|", COALESCE(?origLangLabel, "")) AS ?val)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P495 ?country .\n"
        "    FILTER(ISIRI(?country))\n"
        '    OPTIONAL { ?country rdfs:label ?countryLabel . FILTER(LANG(?countryLabel) = "en") }\n'
        '    BIND("country_of_origin" AS ?prop)\n'
        '    BIND(CONCAT(REPLACE(STR(?country), "^.*/", ""), "|", COALESCE(?countryLabel, "")) AS ?val)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P527 ?part .\n"
        "    FILTER(ISIRI(?part))\n"
        '    BIND("part" AS ?prop)\n'
        "    BIND(?part AS ?val)\n"
        "  }\n"
        "}"
    )


def is_allowed_origin_country(qid: str, label: str) -> bool:
    """Return True if a P495 (QID, English label) pair is Japan, Korea, or China/HK/TW/MO."""
    del qid
    low = label.strip().lower()
    if not low:
        return False
    return (
        low in ALLOWED_ORIGIN_COUNTRY_LABELS
        or "china" in low
        or "korea" in low
    )


def classify_origin_country(
    countries_of_origin: Sequence[Tuple[str, str]],
) -> str:
    """Classify a candidate's P495 values: 'missing', 'allowed', or 'not_japanese_or_chinese'."""
    labelled = [(q.strip(), lbl.strip()) for q, lbl in countries_of_origin if lbl.strip()]
    if not labelled:
        return "missing"
    if any(is_allowed_origin_country(q, lbl) for q, lbl in labelled):
        return "allowed"
    return ORIGIN_COUNTRY_HOLD_REASON


def has_allowed_origin_language(
    original_languages: Sequence[Tuple[str, str]],
) -> bool:
    """Return True if any P364 entry has an English label matching an allowed language term."""
    for _qid, label in original_languages:
        low = label.strip().lower()
        if not low:
            continue
        if any(term in low for term in ALLOWED_ORIGIN_LANGUAGE_TERMS):
            return True
    return False


def _format_qid_label_list(pairs: Sequence[Tuple[str, str]]) -> str:
    """Format (QID, English label) pairs for report display, preferring the label."""
    seen: Set[str] = set()
    parts: List[str] = []
    for qid, label in pairs:
        display = label.strip() or qid.strip()
        if display and display not in seen:
            seen.add(display)
            parts.append(display)
    return ", ".join(parts) if parts else "*(none)*"


def _is_english_lang(lang: str) -> bool:
    return lang.strip().lower() in ENGLISH_LANG_TAG_SET


def _is_romaji_lang(lang: str) -> bool:
    low = lang.strip().lower()
    return low == "ja-latn" or low.startswith("ja-latn-")


def strip_wiki_disambiguation(title: str) -> str:
    """Strip one trailing English Wikipedia disambiguation suffix if present."""
    cleaned = title.strip()
    if not cleaned:
        return ""
    stripped = WIKI_DISAMBIG_RE.sub("", cleaned).strip()
    return stripped if stripped else cleaned


def resolve_title_and_english_title(item: WikidataItem) -> Tuple[str, str, str]:
    """Resolve (title, english_title, source_key) with strict English-first fallback.

    Items that already have an ``en`` or ``mul`` label keep their existing title
    and ``english_title`` untouched. Romaji and Japanese labels never populate
    ``english_title``.
    """
    if item.en_label:
        return item.en_label, item.en_label, "en_label"
    if item.mul_label:
        return item.mul_label, "", "mul_label"
    for candidate in item.en_aliases:
        cleaned = candidate.strip()
        if cleaned:
            return cleaned, cleaned, "en_alias"
    for candidate in item.en_p1476_p1448:
        cleaned = candidate.strip()
        if cleaned:
            return cleaned, cleaned, "en_p1476_p1448"
    if item.enwiki_title:
        cleaned = strip_wiki_disambiguation(item.enwiki_title)
        if cleaned:
            return cleaned, cleaned, "enwiki"
    for candidate in item.romaji_titles:
        cleaned = candidate.strip()
        if cleaned:
            return cleaned, "", "romaji"
    if item.ja_label:
        return item.ja_label, "", "ja_label"
    return "", "", "empty"


def build_title_fallback_query(qids: Sequence[str]) -> str:
    """Fetch English aliases, P1476/P1448, enwiki sitelink, and ja-latn forms."""
    values = " ".join(f"wd:{qid}" for qid in qids)
    en_list = ", ".join(f'"{tag}"' for tag in ENGLISH_LANG_TAGS)
    en_filter = f"LCASE(LANG(?val)) IN ({en_list})"
    romaji_filter = (
        '(LCASE(LANG(?val)) = "ja-latn" || STRSTARTS(LCASE(LANG(?val)), "ja-latn-"))'
    )
    return (
        "SELECT DISTINCT ?item ?prop ?val ?lang WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  {\n"
        "    ?item skos:altLabel ?val .\n"
        '    BIND("en_alias" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        f"    FILTER({en_filter})\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P1476 ?val .\n"
        '    BIND("p1476" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        f"    FILTER({en_filter} || {romaji_filter})\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P1448 ?val .\n"
        '    BIND("p1448" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        f"    FILTER({en_filter} || {romaji_filter})\n"
        "  }\n"
        "  UNION {\n"
        "    ?article schema:about ?item ;\n"
        "      schema:isPartOf <https://en.wikipedia.org/> ;\n"
        "      schema:name ?val .\n"
        '    BIND("enwiki" AS ?prop)\n'
        '    BIND("en" AS ?lang)\n'
        "  }\n"
        "  UNION {\n"
        "    ?item rdfs:label ?val .\n"
        '    BIND("romaji_label" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        f"    FILTER({romaji_filter})\n"
        "  }\n"
        "  UNION {\n"
        "    ?item skos:altLabel ?val .\n"
        '    BIND("romaji_alias" AS ?prop)\n'
        "    BIND(LANG(?val) AS ?lang)\n"
        f"    FILTER({romaji_filter})\n"
        "  }\n"
        "}"
    )


def fetch_title_fallback_data(
    items: Dict[str, WikidataItem],
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
) -> None:
    """Populate fallback title fields only for items without an en or mul label."""
    missing_qids = _sorted_qids(
        qid
        for qid, item in items.items()
        if not item.en_label and not item.mul_label
    )
    if not missing_qids:
        return

    en_aliases_buf: Dict[str, List[Tuple[int, str]]] = {}
    en_p_buf: Dict[str, List[Tuple[int, str]]] = {}
    romaji_buf: Dict[str, List[Tuple[int, str]]] = {}

    def _lang_rank_en(lang: str) -> int:
        low = lang.strip().lower()
        try:
            return ENGLISH_LANG_TAGS.index(low)
        except ValueError:
            return len(ENGLISH_LANG_TAGS)

    def _record_unique(
        bucket: Dict[str, List[Tuple[int, str]]],
        qid: str,
        rank: int,
        val: str,
    ) -> None:
        entries = bucket.setdefault(qid, [])
        for idx, (existing_rank, existing_val) in enumerate(entries):
            if existing_val == val:
                if rank < existing_rank:
                    entries[idx] = (rank, val)
                return
        entries.append((rank, val))

    for start in range(0, len(missing_qids), batch_size):
        batch = missing_qids[start : start + batch_size]
        data = sparql_fn(build_title_fallback_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            qid = _extract_qid(_binding_value(row, "item"))
            if qid not in items:
                continue
            prop = _binding_value(row, "prop").strip()
            val = _binding_value(row, "val").strip()
            lang = _binding_value(row, "lang").strip().lower()
            if not val:
                continue

            if prop == "en_alias" and _is_english_lang(lang):
                _record_unique(en_aliases_buf, qid, _lang_rank_en(lang), val)
            elif prop in ("p1476", "p1448"):
                prop_offset = 0 if prop == "p1476" else 10
                if _is_english_lang(lang):
                    _record_unique(en_p_buf, qid, prop_offset + _lang_rank_en(lang), val)
                elif _is_romaji_lang(lang):
                    romaji_rank = 20 if prop == "p1476" else 30
                    _record_unique(romaji_buf, qid, romaji_rank, val)
            elif prop == "enwiki":
                if not items[qid].enwiki_title:
                    items[qid].enwiki_title = val
            elif prop == "romaji_label" and _is_romaji_lang(lang):
                _record_unique(romaji_buf, qid, 0, val)
            elif prop == "romaji_alias" and _is_romaji_lang(lang):
                _record_unique(romaji_buf, qid, 10, val)

    for qid in missing_qids:
        item = items[qid]
        if qid in en_aliases_buf:
            item.en_aliases = [
                val for _, val in sorted(en_aliases_buf[qid], key=lambda pair: pair[0])
            ]
        if qid in en_p_buf:
            item.en_p1476_p1448 = [
                val for _, val in sorted(en_p_buf[qid], key=lambda pair: pair[0])
            ]
        if qid in romaji_buf:
            item.romaji_titles = [
                val for _, val in sorted(romaji_buf[qid], key=lambda pair: pair[0])
            ]


def build_date_modified_query(qids: Sequence[str]) -> str:
    """Fetch schema:dateModified timestamps for discovered QIDs in batches."""
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?modified WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  ?item schema:dateModified ?modified .\n"
        "}"
    )


def _format_utc_iso(ts: dt.datetime) -> str:
    utc_ts = ts.astimezone(dt.timezone.utc) if ts.tzinfo else ts.replace(tzinfo=dt.timezone.utc)
    return utc_ts.replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _parse_utc_iso(raw: Any) -> Optional[dt.datetime]:
    if not isinstance(raw, str):
        return None
    text = raw.strip()
    if not text:
        return None
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        parsed = dt.datetime.fromisoformat(text)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        return parsed.replace(tzinfo=dt.timezone.utc)
    return parsed.astimezone(dt.timezone.utc)


def compute_script_fingerprint(script_path: Optional[Path] = None) -> str:
    """Return the SHA-256 hex digest of tools/collate_catalogue.py."""
    target = script_path or Path(__file__).resolve()
    digest = hashlib.sha256()
    with target.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fetch_modified_dates(
    qids: Sequence[str],
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
) -> Dict[str, dt.datetime]:
    """Fetch schema:dateModified timestamps for ``qids`` in batches."""
    result: Dict[str, dt.datetime] = {}
    sorted_qids = _sorted_qids(qids)
    for start in range(0, len(sorted_qids), batch_size):
        batch = sorted_qids[start : start + batch_size]
        data = sparql_fn(build_date_modified_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            qid = _extract_qid(_binding_value(row, "item"))
            raw_ts = _binding_value(row, "modified")
            if not qid or not raw_ts:
                continue
            parsed = _parse_utc_iso(raw_ts)
            if parsed is None:
                continue
            prev = result.get(qid)
            if prev is None or parsed > prev:
                result[qid] = parsed
    return result


PID_RE = re.compile(r"^P\d+$")


def _extract_qid(uri: str) -> str:
    if not uri:
        return ""
    part = uri.rsplit("/", 1)[-1].strip()
    return part if QID_RE.match(part) else ""


def _extract_pid(uri: str) -> str:
    if not uri:
        return ""
    part = uri.rsplit("/", 1)[-1].strip()
    return part if PID_RE.match(part) else ""


def _strip_html(text: str) -> str:
    if not text:
        return ""
    cleaned = re.sub(r"<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", cleaned).strip()


def _md_cell(text: str) -> str:
    return re.sub(r"\s+", " ", (text or "").replace("|", "\\|")).strip()


def _parse_wikidata_date(raw: str, precision_raw: str) -> Optional[WikidataDate]:
    match = ISO_DATE_RE.match((raw or "").strip())
    if not match:
        return None
    try:
        precision = int(precision_raw)
        year = int(match.group(1))
        month = int(match.group(2))
        day = int(match.group(3))
    except (TypeError, ValueError):
        return None
    if year < 1900 or year > 2100:
        return None
    if precision >= 10 and not (1 <= month <= 12):
        return None
    if precision >= 11 and not (1 <= day <= 31):
        return None
    return WikidataDate(raw=raw, precision=precision, year=year, month=month, day=day)


def _binding_value(binding: Dict[str, Any], key: str) -> str:
    node = binding.get(key)
    if isinstance(node, dict):
        return str(node.get("value", ""))
    return ""


def build_source_links_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?src WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  ?item wdt:P144 ?src .\n"
        "}"
    )


def build_source_details_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?prop ?val WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  {\n"
        "    ?item wdt:P136 ?gn .\n"
        '    OPTIONAL { ?gn rdfs:label ?gnEn . FILTER(LANG(?gnEn) = "en") }\n'
        '    OPTIONAL { ?gn rdfs:label ?gnMul . FILTER(LANG(?gnMul) = "mul") }\n'
        '    BIND("genre" AS ?prop)\n'
        "    BIND(COALESCE(?gnEn, ?gnMul) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P1433 ?mag .\n"
        '    BIND("magazine" AS ?prop)\n'
        "    BIND(STR(?mag) AS ?val)\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P31 ?cls .\n"
        '    OPTIONAL { ?cls rdfs:label ?clsEn . FILTER(LANG(?clsEn) = "en") }\n'
        '    OPTIONAL { ?cls rdfs:label ?clsMul . FILTER(LANG(?clsMul) = "mul") }\n'
        '    BIND("instance_of" AS ?prop)\n'
        "    BIND(COALESCE(?clsEn, ?clsMul) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "}"
    )


def build_magazine_details_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?prop ?val WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  {\n"
        "    ?item wdt:P136 ?gn .\n"
        '    OPTIONAL { ?gn rdfs:label ?gnEn . FILTER(LANG(?gnEn) = "en") }\n'
        '    OPTIONAL { ?gn rdfs:label ?gnMul . FILTER(LANG(?gnMul) = "mul") }\n'
        '    BIND("genre" AS ?prop)\n'
        "    BIND(COALESCE(?gnEn, ?gnMul) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "  UNION {\n"
        "    ?item wdt:P2360 ?aud .\n"
        '    OPTIONAL { ?aud rdfs:label ?audEn . FILTER(LANG(?audEn) = "en") }\n'
        '    OPTIONAL { ?aud rdfs:label ?audMul . FILTER(LANG(?audMul) = "mul") }\n'
        '    BIND("audience" AS ?prop)\n'
        "    BIND(COALESCE(?audEn, ?audMul) AS ?val)\n"
        "    FILTER(BOUND(?val))\n"
        "  }\n"
        "}"
    )


def build_franchise_links_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?rel WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  ?item (wdt:P179|wdt:P361|wdt:P155) ?rel .\n"
        "}"
    )


def build_entity_genres_query(qids: Sequence[str]) -> str:
    values = " ".join(f"wd:{qid}" for qid in qids)
    return (
        "SELECT DISTINCT ?item ?val WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        "  ?item wdt:P136 ?gn .\n"
        '  OPTIONAL { ?gn rdfs:label ?gnEn . FILTER(LANG(?gnEn) = "en") }\n'
        '  OPTIONAL { ?gn rdfs:label ?gnMul . FILTER(LANG(?gnMul) = "mul") }\n'
        "  BIND(COALESCE(?gnEn, ?gnMul) AS ?val)\n"
        "  FILTER(BOUND(?val))\n"
        "}"
    )


def _append_unique(mapping: Dict[str, List[str]], key: str, value: str) -> None:
    if not key or not value:
        return
    bucket = mapping.setdefault(key, [])
    if value not in bucket:
        bucket.append(value)


def _sorted_qids(qids: Iterable[str]) -> List[str]:
    return sorted({q for q in qids if QID_RE.match(q)}, key=lambda q: int(q[1:]))


def fetch_enrichment_data(
    items: Dict[str, WikidataItem],
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
) -> EnrichmentData:
    """Fetch P144 source works, P1433 magazines, and 2-hop franchise links."""
    enrichment = EnrichmentData()
    if not items:
        return enrichment

    # Only query titles missing at least one of genres, themes, or demographics.
    missing_any: List[str] = []
    for qid in _sorted_qids(items.keys()):
        g, t, d = map_genres_themes_demographics(items[qid].genres)
        if not (g and t and d):
            missing_any.append(qid)

    if not missing_any:
        return enrichment

    # Route 2: "based on" (P144) links from anime titles to source works.
    for start in range(0, len(missing_any), batch_size):
        batch = missing_any[start : start + batch_size]
        data = sparql_fn(build_source_links_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            item_qid = _extract_qid(_binding_value(row, "item"))
            src_qid = _extract_qid(_binding_value(row, "src"))
            if item_qid in items and src_qid:
                _append_unique(enrichment.source_works, item_qid, src_qid)

    all_src_qids = _sorted_qids(
        sq for qid in missing_any for sq in enrichment.source_works.get(qid, [])
    )
    for start in range(0, len(all_src_qids), batch_size):
        batch = all_src_qids[start : start + batch_size]
        data = sparql_fn(build_source_details_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            src_qid = _extract_qid(_binding_value(row, "item"))
            prop = _binding_value(row, "prop")
            val = _binding_value(row, "val").strip()
            if not src_qid or not val:
                continue
            if prop == "genre":
                _append_unique(enrichment.source_genres, src_qid, val)
            elif prop == "magazine":
                mag_qid = _extract_qid(val)
                if mag_qid:
                    _append_unique(enrichment.source_magazines, src_qid, mag_qid)
            elif prop == "instance_of":
                _append_unique(enrichment.source_instance_of, src_qid, val)

    # Route 3: Magazines (P1433) for titles still missing demographics.
    mag_qids_needed: Set[str] = set()
    after_source_missing_any: List[str] = []
    for qid in missing_any:
        g, t, d = map_genres_themes_demographics(items[qid].genres)
        src_qids = enrichment.source_works.get(qid, [])
        src_labels = [
            lbl for sq in src_qids for lbl in enrichment.source_genres.get(sq, [])
        ]
        sg, st, sd = map_genres_themes_demographics(src_labels)
        g = g or sg
        t = t or st
        d = d or sd
        if not d:
            for sq in src_qids:
                for mq in enrichment.source_magazines.get(sq, []):
                    mag_qids_needed.add(mq)
        if not (g and t and d):
            after_source_missing_any.append(qid)

    sorted_mag_qids = _sorted_qids(mag_qids_needed)
    for start in range(0, len(sorted_mag_qids), batch_size):
        batch = sorted_mag_qids[start : start + batch_size]
        data = sparql_fn(build_magazine_details_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            mag_qid = _extract_qid(_binding_value(row, "item"))
            prop = _binding_value(row, "prop")
            val = _binding_value(row, "val").strip()
            if not mag_qid or not val:
                continue
            if prop == "genre":
                _append_unique(enrichment.magazine_genres, mag_qid, val)
            elif prop == "audience":
                _append_unique(enrichment.magazine_audiences, mag_qid, val)

    # Filter down to items still missing any field after own + source + magazine.
    still_missing_any: List[str] = []
    for qid in after_source_missing_any:
        g, t, d = map_genres_themes_demographics(items[qid].genres)
        src_qids = enrichment.source_works.get(qid, [])
        src_labels = [
            lbl for sq in src_qids for lbl in enrichment.source_genres.get(sq, [])
        ]
        sg, st, sd = map_genres_themes_demographics(src_labels)
        g = g or sg
        t = t or st
        d = d or sd
        if not d:
            mag_labels = [
                lbl
                for sq in src_qids
                for mq in enrichment.source_magazines.get(sq, [])
                for lbl in (
                    enrichment.magazine_genres.get(mq, [])
                    + enrichment.magazine_audiences.get(mq, [])
                )
            ]
            _, _, md = map_genres_themes_demographics(mag_labels)
            d = [x for x in md if x in ALLOWED_MAGAZINE_DEMOGRAPHICS]
        if not d:
            p31_labels = [
                lbl
                for sq in src_qids
                for lbl in enrichment.source_instance_of.get(sq, [])
            ]
            _, _, p31_d = map_genres_themes_demographics(p31_labels)
            d = p31_d
        if not (g and t and d):
            still_missing_any.append(qid)

    if not still_missing_any:
        return enrichment

    # Route 4: Franchise links (P179, P361, P155), up to 2 steps.
    hop1_all: Set[str] = set()
    for start in range(0, len(still_missing_any), batch_size):
        batch = still_missing_any[start : start + batch_size]
        data = sparql_fn(build_franchise_links_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            item_qid = _extract_qid(_binding_value(row, "item"))
            rel_qid = _extract_qid(_binding_value(row, "rel"))
            if item_qid and rel_qid and rel_qid != item_qid:
                _append_unique(enrichment.franchise_hop1, item_qid, rel_qid)
                hop1_all.add(rel_qid)

    sorted_hop1 = _sorted_qids(hop1_all)
    hop2_all: Set[str] = set()
    for start in range(0, len(sorted_hop1), batch_size):
        batch = sorted_hop1[start : start + batch_size]
        data = sparql_fn(build_franchise_links_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            from_qid = _extract_qid(_binding_value(row, "item"))
            rel2_qid = _extract_qid(_binding_value(row, "rel"))
            if from_qid and rel2_qid and rel2_qid != from_qid:
                _append_unique(enrichment.franchise_hop2, from_qid, rel2_qid)
                hop2_all.add(rel2_qid)

    # Reuse P136 labels already fetched for anime items; query only unknown relatives.
    rel_to_fetch: List[str] = []
    for rq in _sorted_qids(hop1_all | hop2_all):
        if rq in items:
            if items[rq].genres:
                enrichment.related_genres[rq] = list(items[rq].genres)
        else:
            rel_to_fetch.append(rq)

    for start in range(0, len(rel_to_fetch), batch_size):
        batch = rel_to_fetch[start : start + batch_size]
        data = sparql_fn(build_entity_genres_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            rel_qid = _extract_qid(_binding_value(row, "item"))
            val = _binding_value(row, "val").strip()
            if rel_qid and val:
                _append_unique(enrichment.related_genres, rel_qid, val)

    return enrichment


def discover_wikidata_qids(
    sparql_fn: Callable[[str], Dict[str, Any]],
    stage_timings: Optional[List[Tuple[str, float]]] = None,
) -> Tuple[List[str], Counter]:
    """Run class and P4086 discovery queries (QIDs only)."""
    class_counts: Counter = Counter()
    discovered_qids: Set[str] = set()

    def _record_time(stage_name: str, started: float) -> None:
        if stage_timings is not None:
            stage_timings.append((stage_name, max(0.0, time.monotonic() - started)))

    t0 = time.monotonic()
    class_data = sparql_fn(build_class_discovery_query())
    for row in class_data.get("results", {}).get("bindings", []):
        qid = _extract_qid(_binding_value(row, "item"))
        cls_qid = _extract_qid(_binding_value(row, "cls"))
        if qid:
            discovered_qids.add(qid)
            if cls_qid:
                class_counts[cls_qid] += 1
    _record_time("Class discovery", t0)

    t0 = time.monotonic()
    p4086_data = sparql_fn(build_p4086_discovery_query())
    p4086_count = 0
    for row in p4086_data.get("results", {}).get("bindings", []):
        qid = _extract_qid(_binding_value(row, "item"))
        if qid:
            discovered_qids.add(qid)
            p4086_count += 1
    if p4086_count:
        class_counts["P4086"] = p4086_count
    _record_time("P4086 discovery", t0)

    sorted_qids = sorted(discovered_qids, key=lambda q: int(q[1:]))
    return sorted_qids, class_counts


def fetch_wikidata_details_for_qids(
    target_qids: Sequence[str],
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
    stage_timings: Optional[List[Tuple[str, float]]] = None,
) -> Tuple[Dict[str, WikidataItem], EnrichmentData]:
    """Fetch details, title fallbacks, and enrichment only for ``target_qids``."""
    sorted_qids = _sorted_qids(target_qids)
    items: Dict[str, WikidataItem] = {qid: WikidataItem(qid=qid) for qid in sorted_qids}

    def _record_time(stage_name: str, started: float) -> None:
        if stage_timings is not None:
            stage_timings.append((stage_name, max(0.0, time.monotonic() - started)))

    t0 = time.monotonic()
    for start in range(0, len(sorted_qids), batch_size):
        batch = sorted_qids[start : start + batch_size]
        detail_data = sparql_fn(build_details_query(batch))
        for row in detail_data.get("results", {}).get("bindings", []):
            qid = _extract_qid(_binding_value(row, "item"))
            if qid not in items:
                continue
            item = items[qid]
            prop = _binding_value(row, "prop")
            val = _binding_value(row, "val").strip()

            if prop == "label":
                lang = _binding_value(row, "lang").strip().lower()
                if lang == "en" and val:
                    item.en_label = val
                elif lang == "mul" and val:
                    item.mul_label = val
                elif lang == "ja" and val:
                    item.ja_label = val
            elif prop == "instance_of" and val:
                if "|" in val:
                    cls_qid, cls_label = val.split("|", 1)
                else:
                    cls_qid, cls_label = "", val
                pair = (cls_qid.strip(), cls_label.strip())
                if pair not in item.instance_of:
                    item.instance_of.append(pair)
            elif prop == "episodes" and val:
                item.episodes.append(val)
            elif prop == "duration" and val:
                unit_qid = _extract_qid(_binding_value(row, "unit"))
                factor = UNIT_TO_MINUTES.get(unit_qid)
                if factor is not None:
                    try:
                        minutes = float(val) * factor
                        item.durations_min.append(minutes)
                    except ValueError:
                        pass
            elif prop == "studio" and val:
                if val not in item.studios:
                    item.studios.append(val)
            elif prop == "genre" and val:
                if val not in item.genres:
                    item.genres.append(val)
            elif prop == "sitelinks" and val:
                try:
                    item.sitelinks = int(float(val))
                except ValueError:
                    pass
            elif prop in ("start_date", "pub_date", "end_date") and val:
                prec_raw = _binding_value(row, "prec")
                parsed = _parse_wikidata_date(val, prec_raw)
                if parsed is not None:
                    if prop == "start_date":
                        item.start_dates.append(parsed)
                    elif prop == "pub_date":
                        item.pub_dates.append(parsed)
                    else:
                        item.end_dates.append(parsed)
            elif prop in ("original_language", "country_of_origin") and val:
                if "|" in val:
                    val_qid, val_label = val.split("|", 1)
                else:
                    val_qid, val_label = "", val
                pair = (val_qid.strip(), val_label.strip())
                if not pair[0] and not pair[1]:
                    continue
                target_list = (
                    item.original_languages
                    if prop == "original_language"
                    else item.countries_of_origin
                )
                if pair not in target_list:
                    target_list.append(pair)
            elif prop == "part":
                part_qid = _extract_qid(val)
                if part_qid and part_qid not in item.parts:
                    item.parts.append(part_qid)
    _record_time("Item details", t0)

    t0 = time.monotonic()
    fetch_title_fallback_data(items, sparql_fn, batch_size=batch_size)
    _record_time("Title fallback", t0)

    t0 = time.monotonic()
    enrichment = fetch_enrichment_data(items, sparql_fn, batch_size=batch_size)
    _record_time("Enrichment", t0)

    return items, enrichment


def fetch_wikidata_items(
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
    stage_timings: Optional[List[Tuple[str, float]]] = None,
) -> Tuple[Dict[str, WikidataItem], Counter, EnrichmentData]:
    """Fetch all anime QIDs, details, title fallbacks, and enrichment before writing."""
    sorted_qids, class_counts = discover_wikidata_qids(
        sparql_fn, stage_timings=stage_timings
    )
    items, enrichment = fetch_wikidata_details_for_qids(
        sorted_qids,
        sparql_fn,
        batch_size=batch_size,
        stage_timings=stage_timings,
    )
    return items, class_counts, enrichment


def build_xref_property_lookup_query() -> str:
    """Look up Part L external-ID properties by their English labels at run time."""
    label_literals = " ".join(f'"{label}"@en' for label in XREF_PROPERTY_LABELS.values())
    return (
        "SELECT DISTINCT ?prop ?propLabel WHERE {\n"
        "  {\n"
        f"    VALUES ?propLabel {{ {label_literals} }}\n"
        "    ?prop a wikibase:Property ;\n"
        "          rdfs:label ?propLabel .\n"
        "  }\n"
        "  UNION\n"
        "  {\n"
        "    BIND(wd:P4086 AS ?prop)\n"
        "    ?prop rdfs:label ?propLabel .\n"
        '    FILTER(LANG(?propLabel) = "en")\n'
        "  }\n"
        "}"
    )


def resolve_xref_properties(
    sparql_fn: Callable[[str], Dict[str, Any]],
) -> Dict[str, Tuple[str, str]]:
    """Resolve external-ID property IDs by English label, warning on any mismatch."""
    data = sparql_fn(build_xref_property_lookup_query())
    expected_by_lower = {
        label.lower(): (key, label) for key, label in XREF_PROPERTY_LABELS.items()
    }
    matches_by_key: Dict[str, List[Tuple[str, str]]] = {
        key: [] for key in XREF_PROPERTY_LABELS
    }
    p4086_labels: Set[str] = set()

    for row in data.get("results", {}).get("bindings", []):
        pid = _extract_pid(_binding_value(row, "prop"))
        label = _binding_value(row, "propLabel").strip()
        if not pid or not label:
            continue
        if pid == "P4086":
            p4086_labels.add(label)
            if label.lower() != XREF_PROPERTY_LABELS["mal"].lower():
                logger.warning(
                    "Wikidata property P4086 English label mismatch: expected %r, got %r.",
                    XREF_PROPERTY_LABELS["mal"],
                    label,
                )
        matched = expected_by_lower.get(label.lower())
        if matched is None:
            continue
        key, _expected_label = matched
        pair = (pid, label)
        if pair not in matches_by_key[key]:
            matches_by_key[key].append(pair)

    resolved: Dict[str, Tuple[str, str]] = {}
    for key, expected_label in XREF_PROPERTY_LABELS.items():
        candidates = sorted(matches_by_key[key], key=lambda p: int(p[0][1:]))
        if not candidates:
            logger.warning(
                "Could not resolve Wikidata property for %r by English label.",
                expected_label,
            )
            continue
        if len(candidates) > 1:
            logger.warning(
                "Multiple Wikidata properties matched English label %r: %s; using %s.",
                expected_label,
                ", ".join(pid for pid, _ in candidates),
                candidates[0][0],
            )
        pid, actual_label = candidates[0]
        if actual_label != expected_label:
            logger.warning(
                "Wikidata property %s label casing mismatch: expected %r, got %r.",
                pid,
                expected_label,
                actual_label,
            )
        resolved[key] = (pid, actual_label)

    if p4086_labels and "mal" in resolved and resolved["mal"][0] != "P4086":
        logger.warning(
            "Resolved %r to %s instead of P4086 (P4086 labels: %s).",
            XREF_PROPERTY_LABELS["mal"],
            resolved["mal"][0],
            ", ".join(sorted(p4086_labels)),
        )
    return resolved


def build_xref_candidates_query(qids: Sequence[str], pids: Sequence[str]) -> str:
    """Fetch external-ID statements (for resolved PIDs) and all P31 class labels."""
    values = " ".join(f"wd:{qid}" for qid in qids)
    valid_pids = [pid for pid in pids if PID_RE.match(pid)]
    union_parts: List[str] = [
        "  {\n"
        "    ?item wdt:P31 ?cls .\n"
        "    ?cls rdfs:label ?val .\n"
        '    FILTER(LANG(?val) IN ("en", "mul"))\n'
        '    BIND("class_label" AS ?kind)\n'
        '    BIND(STR(?cls) AS ?prop)\n'
        "  }"
    ]
    if valid_pids:
        prop_values = " ".join(f"wdt:{pid}" for pid in valid_pids)
        union_parts.append(
            "  {\n"
            f"    VALUES ?pred {{ {prop_values} }}\n"
            "    ?item ?pred ?val .\n"
            '    BIND("ext_id" AS ?kind)\n'
            "    BIND(STR(?pred) AS ?prop)\n"
            "  }"
        )
    body = "\n  UNION\n".join(union_parts)
    return (
        "SELECT DISTINCT ?item ?kind ?prop ?val WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        f"{body}\n"
        "}"
    )


def _single_duration_minutes(durations_min: Sequence[float]) -> Optional[int]:
    rounded: Set[int] = set()
    for val in durations_min:
        if val > 0:
            rounded.add(round(val))
    if len(rounded) == 1:
        return next(iter(rounded))
    return None


def _parse_single_episode_count(episodes: Sequence[str]) -> Optional[int]:
    ep_str = map_episodes(episodes)
    if not ep_str:
        return None
    try:
        return int(ep_str)
    except ValueError:
        return None


def infer_xref_type(
    instance_of: Sequence[Tuple[str, str]],
    durations_min: Sequence[float],
    episodes: Sequence[str] = (),
) -> str:
    """Infer anime type for a Part L candidate; returns '' if unclear."""
    mapped = map_type(instance_of)
    if mapped in VALID_TYPES:
        return mapped

    ep_count = _parse_single_episode_count(episodes)
    single_minutes = _single_duration_minutes(durations_min)
    if single_minutes is not None and 0 < single_minutes < 30 and (ep_count is None or ep_count == 1):
        return "Special"

    labels_low = [lbl.strip().lower() for _qid, lbl in instance_of if lbl and lbl.strip()]
    series_like = any(
        any(term in lbl for term in XREF_SERIES_LABEL_TERMS) for lbl in labels_low
    )
    film_like = any(
        any(term in lbl for term in XREF_FILM_LABEL_TERMS) for lbl in labels_low
    )
    if series_like and not film_like:
        return "TV"
    if film_like and not series_like:
        return "Movie"
    return ""


def evaluate_xref_candidate(
    qid: str,
    title: str,
    external_ids: Dict[str, str],
    class_labels: Sequence[str],
    instance_of: Sequence[Tuple[str, str]],
    durations_min: Sequence[float],
    excluded_qids: Set[str],
    admission_enabled: bool = False,
    episodes: Sequence[str] = (),
    included_qids: Optional[Set[str]] = None,
) -> Dict[str, Any]:
    """Evaluate a single unrecognised_format candidate against Part L / L2 rules."""
    present_ids = {k: v for k, v in external_ids.items() if v and v.strip()}
    id_count = len(present_ids)

    dedup_labels: List[str] = []
    seen_labels_low: Set[str] = set()
    for lbl in class_labels:
        clean = lbl.strip()
        if clean and clean.lower() not in seen_labels_low:
            dedup_labels.append(clean)
            seen_labels_low.add(clean.lower())
    for _cls_qid, lbl in instance_of:
        clean = lbl.strip()
        if clean and clean.lower() not in seen_labels_low:
            dedup_labels.append(clean)
            seen_labels_low.add(clean.lower())

    inferred_type = infer_xref_type(instance_of, durations_min, episodes=episodes)

    matched_banned: List[str] = []
    for lbl in dedup_labels:
        low = lbl.lower()
        for term in XREF_EXCLUDED_CLASS_TERMS:
            if term in low and term not in matched_banned:
                matched_banned.append(term)

    labels_low = [lbl.lower() for lbl in dedup_labels]
    has_anim = any("anim" in low for low in labels_low)
    has_generic_series = any(low in XREF_GENERIC_SERIES_LABELS for low in labels_low)
    has_no_class_label = len(dedup_labels) == 0

    # Rule b:
    # (i) class label contains "anim", OR
    # (ii) generic series label with >= 3 IDs, OR
    # (iii) no class label at all with >= 4 IDs.
    passes_rule_b = (
        has_anim
        or (has_generic_series and id_count >= 3)
        or (has_no_class_label and id_count >= 4)
    )
    # Rule a: >= 2 IDs normally, or >= 3 for generic series labels when no "anim" label.
    passes_rule_a = id_count >= 3 if (has_generic_series and not has_anim) else id_count >= 2

    included_set = included_qids or set()
    if qid in excluded_qids:
        outcome = "excluded"
        admit = False
    elif qid in included_set:
        if inferred_type not in VALID_TYPES:
            outcome = "unclear_type"
            admit = False
        else:
            outcome = "included_via_include_csv"
            admit = True
    elif not passes_rule_a:
        outcome = "rule_a"
        admit = False
    elif not passes_rule_b:
        outcome = "rule_b"
        admit = False
    elif matched_banned:
        outcome = "rule_c"
        admit = False
    elif inferred_type not in VALID_TYPES:
        outcome = "unclear_type"
        admit = False
    else:
        outcome = "admitted" if admission_enabled else "would_admit"
        admit = True

    return {
        "qid": qid,
        "title": title,
        "external_ids": present_ids,
        "class_labels": dedup_labels,
        "inferred_type": inferred_type,
        "matched_banned": matched_banned,
        "outcome": outcome,
        "qualifies": admit,
    }


def fetch_xref_evaluations(
    candidates: Sequence[Tuple[str, str]],
    items: Dict[str, WikidataItem],
    sparql_fn: Callable[[str], Dict[str, Any]],
    excluded_qids: Set[str],
    batch_size: int = BATCH_SIZE,
    admission_enabled: bool = False,
    included_qids: Optional[Set[str]] = None,
) -> Tuple[List[Dict[str, Any]], Dict[str, str]]:
    """Fetch external-ID statements + P31 labels and evaluate Part L candidates."""
    if not candidates:
        return [], {}

    resolved_props = resolve_xref_properties(sparql_fn)
    pid_to_key: Dict[str, str] = {pid: key for key, (pid, _lbl) in resolved_props.items()}
    pids = list(pid_to_key.keys())

    sorted_candidates = sorted(candidates, key=lambda pair: int(pair[0][1:]))
    candidate_qids = [qid for qid, _title in sorted_candidates]
    ext_ids_by_qid: Dict[str, Dict[str, str]] = {qid: {} for qid in candidate_qids}
    class_pairs_by_qid: Dict[str, List[Tuple[str, str]]] = {
        qid: list(items[qid].instance_of) if qid in items else [] for qid in candidate_qids
    }
    class_labels_by_qid: Dict[str, List[str]] = {
        qid: [lbl for _cid, lbl in class_pairs_by_qid[qid] if lbl] for qid in candidate_qids
    }

    for start in range(0, len(candidate_qids), batch_size):
        batch = candidate_qids[start : start + batch_size]
        data = sparql_fn(build_xref_candidates_query(batch, pids))
        for row in data.get("results", {}).get("bindings", []):
            qid = _extract_qid(_binding_value(row, "item"))
            if qid not in ext_ids_by_qid:
                continue
            kind = _binding_value(row, "kind").strip()
            prop_uri = _binding_value(row, "prop").strip()
            val = _binding_value(row, "val").strip()
            if not val:
                continue
            if kind == "ext_id":
                pid = _extract_pid(prop_uri)
                key = pid_to_key.get(pid)
                if key and key not in ext_ids_by_qid[qid]:
                    ext_ids_by_qid[qid][key] = val
            elif kind == "class_label":
                cls_qid = _extract_qid(prop_uri)
                pair = (cls_qid, val)
                if pair not in class_pairs_by_qid[qid]:
                    class_pairs_by_qid[qid].append(pair)
                if val not in class_labels_by_qid[qid]:
                    class_labels_by_qid[qid].append(val)

    evaluations: List[Dict[str, Any]] = []
    for qid, title in sorted_candidates:
        item = items.get(qid)
        durations = item.durations_min if item is not None else ()
        episodes = item.episodes if item is not None else ()
        evaluations.append(
            evaluate_xref_candidate(
                qid=qid,
                title=title,
                external_ids=ext_ids_by_qid[qid],
                class_labels=class_labels_by_qid[qid],
                instance_of=class_pairs_by_qid[qid],
                durations_min=durations,
                excluded_qids=excluded_qids,
                admission_enabled=admission_enabled,
                episodes=episodes,
                included_qids=included_qids,
            )
        )
    return evaluations, {k: v[0] for k, v in resolved_props.items()}


def build_image_statements_query(qids: Sequence[str]) -> str:
    """Fetch P3383 (film poster), P154 (logo), and P18 (image) statements."""
    values = " ".join(f"wd:{qid}" for qid in qids)
    prop_values = " ".join(f"wdt:{pid}" for pid, _label in IMAGE_PROPERTIES)
    return (
        "SELECT DISTINCT ?item ?prop ?file WHERE {\n"
        f"  VALUES ?item {{ {values} }}\n"
        f"  VALUES ?pred {{ {prop_values} }}\n"
        "  ?item ?pred ?file .\n"
        "  BIND(STR(?pred) AS ?prop)\n"
        "}"
    )


def _commons_filename_from_value(raw_val: str) -> str:
    val = (raw_val or "").strip()
    if not val:
        return ""
    if "Special:FilePath/" in val:
        val = val.split("Special:FilePath/", 1)[1]
        val = urllib.parse.unquote(val)
    elif val.startswith("http://commons.wikimedia.org/wiki/File:") or val.startswith(
        "https://commons.wikimedia.org/wiki/File:"
    ):
        val = val.split("/wiki/File:", 1)[1]
        val = urllib.parse.unquote(val)
    if val.lower().startswith("file:"):
        val = val[5:]
    return val.replace("_", " ").strip()


def classify_commons_licence(license_short_name: str) -> str:
    """Classify a Wikimedia Commons LicenseShortName into Part J licence groups."""
    raw = (license_short_name or "").strip().lower()
    if not raw:
        return "unknown"
    norm = re.sub(r"\s+", " ", raw)

    # CC0 / Public domain
    if (
        "cc0" in norm
        or "cc-0" in norm
        or "public domain" in norm
        or "no known copyright" in norm
        or norm.startswith("pd-")
        or norm == "pdm"
        or re.search(r"\bpd\b", norm)
    ):
        return "CC0/public domain"

    # Check NC/ND before CC BY / CC BY-SA so e.g. CC BY-NC-SA classifies as NC/ND.
    if (
        "noncommercial" in norm
        or "non-commercial" in norm
        or "noderivs" in norm
        or "no-deriv" in norm
        or re.search(r"(?:^|[\s\-_/])nc(?:$|[\s\-_/])", norm)
        or re.search(r"(?:^|[\s\-_/])nd(?:$|[\s\-_/])", norm)
    ):
        return "NC/ND"

    if (
        "cc by-sa" in norm
        or "cc-by-sa" in norm
        or "cc by sa" in norm
        or "attribution-sharealike" in norm
        or "attribution sharealike" in norm
    ):
        return "CC BY-SA"

    if (
        "cc by" in norm
        or "cc-by" in norm
        or re.search(r"\bcc\s+by\b", norm)
        or "creative commons attribution" in norm
    ):
        return "CC BY"

    return "unknown"


def fetch_commons_image_info(
    filenames: Sequence[str],
    *,
    user_agent: str = DEFAULT_USER_AGENT,
    timeout: int = 30,
    sleep_fn: Callable[[float], None] = time.sleep,
    rate_limit_seconds: float = COMMONS_RATE_LIMIT_SECONDS,
    opener: Optional[Callable[..., Any]] = None,
) -> Dict[str, Dict[str, str]]:
    """Query Wikimedia Commons API in batches of 50 for image extmetadata."""
    unique_files: List[str] = []
    seen: Set[str] = set()
    for name in filenames:
        clean = _commons_filename_from_value(name)
        if clean and clean not in seen:
            unique_files.append(clean)
            seen.add(clean)
    if not unique_files:
        return {}

    open_fn = opener or urllib.request.urlopen
    result: Dict[str, Dict[str, str]] = {}

    for batch_idx, start in enumerate(range(0, len(unique_files), COMMONS_BATCH_SIZE)):
        if batch_idx > 0 and rate_limit_seconds > 0:
            sleep_fn(rate_limit_seconds)
        batch = unique_files[start : start + COMMONS_BATCH_SIZE]
        titles_param = "|".join(f"File:{name}" for name in batch)
        query_str = urllib.parse.urlencode(
            {
                "action": "query",
                "prop": "imageinfo",
                "iiprop": "extmetadata",
                "format": "json",
                "titles": titles_param,
            }
        )
        req = urllib.request.Request(
            f"{COMMONS_API_ENDPOINT}?{query_str}",
            headers={
                "Accept": "application/json",
                "User-Agent": user_agent,
            },
            method="GET",
        )
        try:
            with open_fn(req, timeout=timeout) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError) as exc:
            logger.warning(
                "Wikimedia Commons API batch %d failed (%d files): %s",
                batch_idx + 1,
                len(batch),
                exc,
            )
            continue

        query_obj = payload.get("query", {}) or {}
        norm_map: Dict[str, str] = {}
        for item in query_obj.get("normalized", []) or []:
            src = item.get("from", "")
            dst = item.get("to", "")
            if src and dst:
                norm_map[dst] = src

        pages = query_obj.get("pages", {}) or {}
        for page in pages.values():
            title = str(page.get("title", "")).strip()
            if not title:
                continue
            imageinfo = page.get("imageinfo") or []
            extmeta = imageinfo[0].get("extmetadata", {}) if imageinfo else {}
            lic = _strip_html(str((extmeta.get("LicenseShortName") or {}).get("value", "")))
            author = _strip_html(str((extmeta.get("Artist") or {}).get("value", "")))
            credit = _strip_html(str((extmeta.get("Credit") or {}).get("value", "")))
            meta = {
                "licence": lic,
                "author": author,
                "credit": credit,
            }
            canonical = _commons_filename_from_value(title)
            if canonical:
                result[canonical] = meta
            if title in norm_map:
                orig = _commons_filename_from_value(norm_map[title])
                if orig:
                    result[orig] = meta

    return result


def collect_image_coverage(
    included_items: Sequence[Tuple[str, str]],
    sparql_fn: Callable[[str], Dict[str, Any]],
    *,
    commons_fn: Optional[Callable[[Sequence[str]], Dict[str, Dict[str, str]]]] = None,
    batch_size: int = BATCH_SIZE,
) -> Dict[str, Any]:
    """Collect report-only image coverage stats for included (qid, title) pairs."""
    sorted_pairs = sorted(
        [(qid, title) for qid, title in included_items if QID_RE.match(qid)],
        key=lambda p: int(p[0][1:]),
    )
    valid_pids = {pid for pid, _label in IMAGE_PROPERTIES}
    prop_counts: Dict[str, int] = {pid: 0 for pid, _label in IMAGE_PROPERTIES}
    licence_counts: Dict[str, int] = {grp: 0 for grp in LICENCE_GROUPS}

    if not sorted_pairs:
        return {
            "property_counts": prop_counts,
            "licence_counts": licence_counts,
            "acceptable_titles": 0,
            "examples": [],
            "total_files": 0,
        }

    title_by_qid = {qid: title for qid, title in sorted_pairs}
    qids = [qid for qid, _title in sorted_pairs]
    files_by_qid: Dict[str, Dict[str, List[str]]] = {
        qid: {pid: [] for pid, _label in IMAGE_PROPERTIES} for qid in qids
    }
    all_filenames: List[str] = []
    seen_filenames: Set[str] = set()

    for start in range(0, len(qids), batch_size):
        batch = qids[start : start + batch_size]
        data = sparql_fn(build_image_statements_query(batch))
        for row in data.get("results", {}).get("bindings", []):
            qid = _extract_qid(_binding_value(row, "item"))
            pid = _extract_pid(_binding_value(row, "prop"))
            filename = _commons_filename_from_value(_binding_value(row, "file"))
            if qid not in files_by_qid or pid not in valid_pids or not filename:
                continue
            if filename not in files_by_qid[qid][pid]:
                files_by_qid[qid][pid].append(filename)
            if filename not in seen_filenames:
                all_filenames.append(filename)
                seen_filenames.add(filename)

    for qid in qids:
        for pid, _label in IMAGE_PROPERTIES:
            if files_by_qid[qid][pid]:
                prop_counts[pid] += 1

    commons_meta: Dict[str, Dict[str, str]] = {}
    if all_filenames and commons_fn is not None:
        raw_meta = commons_fn(all_filenames) or {}
        for k, v in raw_meta.items():
            clean_k = _commons_filename_from_value(k)
            if clean_k and isinstance(v, dict):
                commons_meta[clean_k] = v

    acceptable_titles = 0
    examples: List[Dict[str, str]] = []
    for filename in all_filenames:
        meta = commons_meta.get(filename, {})
        grp = classify_commons_licence(str(meta.get("licence", "")))
        licence_counts[grp] += 1

    for qid in qids:
        has_acceptable = False
        chosen_example: Optional[Dict[str, str]] = None
        for pid, _label in IMAGE_PROPERTIES:
            for filename in files_by_qid[qid][pid]:
                meta = commons_meta.get(filename, {})
                lic_raw = str(meta.get("licence", "")).strip()
                grp = classify_commons_licence(lic_raw)
                if grp in ACCEPTABLE_LICENCE_GROUPS:
                    has_acceptable = True
                if chosen_example is None:
                    chosen_example = {
                        "qid": qid,
                        "title": title_by_qid.get(qid, ""),
                        "property": pid,
                        "filename": filename,
                        "licence": lic_raw or "unknown",
                        "licence_group": grp,
                    }
        if has_acceptable:
            acceptable_titles += 1
        if chosen_example is not None and len(examples) < IMAGE_COVERAGE_EXAMPLES_LIMIT:
            examples.append(chosen_example)

    return {
        "property_counts": prop_counts,
        "licence_counts": licence_counts,
        "acceptable_titles": acceptable_titles,
        "examples": examples,
        "total_files": len(all_filenames),
    }


def map_type(instance_of: Sequence[Tuple[str, str]]) -> str:
    """Map Wikidata instance-of (QID, label) pairs to an AniMend format."""
    if not instance_of:
        return ""

    # Priority order ensures TV specials / films beat generic television series.
    priority_order = ("Special", "OVA", "ONA", "Movie", "TV")
    core_matched: Set[str] = set()
    label_matched: Set[str] = set()

    for cls_qid, cls_label in instance_of:
        if cls_qid in QID_TO_TYPE:
            mapped = QID_TO_TYPE[cls_qid]
            if cls_qid in TARGET_CLASS_LABELS:
                core_matched.add(mapped)
            else:
                label_matched.add(mapped)
            continue
        low = cls_label.strip().lower()
        if not low:
            continue
        if any(p in low for p in ("television special", "tv special", "anime special")):
            label_matched.add("Special")
        elif "original video animation" in low or re.search(r"\bova\b", low):
            label_matched.add("OVA")
        elif "original net animation" in low or re.search(r"\bona\b", low):
            label_matched.add("ONA")
        elif any(
            p in low
            for p in (
                "anime film",
                "animated film",
                "animated feature film",
                "animated short film",
                "television film",
                "theatrical film",
                "short film",
            )
        ) or low in ("film", "movie"):
            label_matched.add("Movie")
        elif any(
            p in low
            for p in (
                "anime television series",
                "animated television series",
            )
        ):
            label_matched.add("TV")

    candidates = core_matched or label_matched
    for candidate in priority_order:
        if candidate in candidates:
            return candidate
    return ""


def _date_sort_key(d: WikidataDate) -> Tuple[int, int, int, int]:
    return (
        d.year,
        d.month if d.precision >= 10 else 13,
        d.day if d.precision >= 11 else 32,
        -d.precision,
    )


def _pick_earliest_start(item: WikidataItem) -> Optional[WikidataDate]:
    candidates = [d for d in (item.start_dates + item.pub_dates) if d.precision >= 9]
    if not candidates:
        return None
    return min(candidates, key=_date_sort_key)


def _month_to_season(month: int) -> str:
    if month in (1, 2, 3):
        return "winter"
    if month in (4, 5, 6):
        return "spring"
    if month in (7, 8, 9):
        return "summer"
    return "fall"


def _last_day_of_month(year: int, month: int) -> dt.date:
    if month == 12:
        return dt.date(year, 12, 31)
    return dt.date(year, month + 1, 1) - dt.timedelta(days=1)


def _is_strictly_past(d: WikidataDate, today: dt.date) -> bool:
    if d.precision >= 11:
        try:
            return dt.date(d.year, d.month, d.day) < today
        except ValueError:
            return False
    if d.precision == 10:
        return _last_day_of_month(d.year, d.month) < today
    if d.precision == 9:
        return d.year < today.year
    return False


def _is_strictly_future(d: WikidataDate, today: dt.date) -> bool:
    if d.precision >= 11:
        try:
            return dt.date(d.year, d.month, d.day) > today
        except ValueError:
            return False
    if d.precision == 10:
        return dt.date(d.year, d.month, 1) > today
    if d.precision == 9:
        return d.year > today.year
    return False


def derive_status(
    item: WikidataItem,
    anime_type: str,
    earliest_start: Optional[WikidataDate],
    today: dt.date,
) -> str:
    """Return only what the dates prove ('Finished Airing', 'Not yet aired', or '')."""
    valid_ends = [d for d in item.end_dates if d.precision >= 9]
    if valid_ends:
        latest_end = max(valid_ends, key=_date_sort_key)
        if _is_strictly_past(latest_end, today):
            return "Finished Airing"

    if anime_type == "Movie" and earliest_start is not None:
        if _is_strictly_past(earliest_start, today):
            return "Finished Airing"

    if earliest_start is not None and _is_strictly_future(earliest_start, today):
        return "Not yet aired"

    return ""


def map_episodes(raw_values: Sequence[str]) -> str:
    """Return a single positive integer episode count string, or ''."""
    parsed: Set[int] = set()
    for raw in raw_values:
        try:
            fval = float(raw)
        except ValueError:
            continue
        if fval <= 0 or not fval.is_integer():
            continue
        parsed.add(int(fval))
    if len(parsed) == 1:
        return str(next(iter(parsed)))
    return ""


def map_duration(durations_min: Sequence[float], anime_type: str) -> str:
    """Format duration if a single value between 5 and 300 minutes exists."""
    rounded: Set[int] = set()
    for val in durations_min:
        if val <= 0:
            continue
        rounded.add(round(val))
    if len(rounded) != 1:
        return ""
    minutes = next(iter(rounded))
    if not (5 <= minutes <= 300):
        return ""
    if anime_type == "Movie":
        return f"{minutes} min"
    return f"{minutes} min per ep"


def normalize_genre_label(label: str) -> str:
    """Lowercase, trim, and strip one trailing anime/manga/film qualifier."""
    normalized = label.replace("\u2019", "'").replace("\u2018", "'")
    low = re.sub(r"\s+", " ", normalized.strip().lower())
    if not low:
        return ""
    for suffix in (" anime and manga", " anime", " manga", " film"):
        if low.endswith(suffix):
            return low[: -len(suffix)].strip()
    return low


def map_genres_themes_demographics(
    raw_labels: Sequence[str],
    unmapped_counter: Optional[Counter] = None,
) -> Tuple[List[str], List[str], List[str]]:
    """Map Wikidata genre labels into AniMend (genres, themes, demographics)."""
    genres: Set[str] = set()
    themes: Set[str] = set()
    demographics: Set[str] = set()

    for label in raw_labels:
        normalized = label.replace("\u2019", "'").replace("\u2018", "'")
        low = re.sub(r"\s+", " ", normalized.strip().lower())
        if not low:
            continue
        key = normalize_genre_label(label)
        if low in IGNORED_GENRE_LABELS or key in IGNORED_GENRE_LABELS:
            continue
        entry = GENRE_MAP.get(key)
        if entry is None and key != low:
            entry = GENRE_MAP.get(low)
        if entry is not None:
            g_list, t_list, d_list = entry
            genres.update(g_list)
            themes.update(t_list)
            demographics.update(d_list)
        elif unmapped_counter is not None:
            unmapped_counter[low] += 1

    return sorted(genres), sorted(themes), sorted(demographics)


def resolve_classification(
    item: WikidataItem,
    enrichment: Optional[EnrichmentData] = None,
    unmapped_counter: Optional[Counter] = None,
) -> Tuple[List[str], List[str], List[str], Dict[str, str], bool]:
    """Fill genres, themes, and demographics in strict fallback order.

    Order per field:
      1. own          (title P136)
      2. source_work  (P144 -> P136)
      3. magazine     (demographics only: P144 -> P1433 -> P136/P2360 when
                       shonen/shojo/seinen/josei; then source work P31 fallback)
      4. franchise    (P179/P361/P155 up to 2 steps -> P136)

    Returns ``(genres, themes, demographics, sources_by_field, inherited_adult)``.
    """
    sources: Dict[str, str] = {
        "genres": "empty",
        "themes": "empty",
        "demographics": "empty",
    }
    inherited_adult = False

    # 1. Title's own genre (P136).
    genres, themes, demographics = map_genres_themes_demographics(
        item.genres, unmapped_counter=unmapped_counter
    )
    if genres:
        sources["genres"] = "own"
    if themes:
        sources["themes"] = "own"
    if demographics:
        sources["demographics"] = "own"

    if enrichment is None or (genres and themes and demographics):
        return genres, themes, demographics, sources, inherited_adult

    # 2. Source work via "based on" (P144) -> P136.
    src_qids = enrichment.source_works.get(item.qid, [])
    if src_qids:
        src_labels = [
            lbl for sq in src_qids for lbl in enrichment.source_genres.get(sq, [])
        ]
        if is_adult_content(src_labels):
            inherited_adult = True
        sg, st, sd = map_genres_themes_demographics(
            src_labels, unmapped_counter=unmapped_counter
        )
        if not genres and sg:
            genres = sg
            sources["genres"] = "source_work"
        if not themes and st:
            themes = st
            sources["themes"] = "source_work"
        if not demographics and sd:
            demographics = sd
            sources["demographics"] = "source_work"

    # 3. Demographic from source work's magazine (P1433 -> P136 / P2360),
    #    then source work's own instance-of demographic label fallback.
    if not demographics and src_qids:
        mag_labels = [
            lbl
            for sq in src_qids
            for mq in enrichment.source_magazines.get(sq, [])
            for lbl in (
                enrichment.magazine_genres.get(mq, [])
                + enrichment.magazine_audiences.get(mq, [])
            )
        ]
        if is_adult_content(mag_labels):
            inherited_adult = True
        _, _, md = map_genres_themes_demographics(
            mag_labels, unmapped_counter=unmapped_counter
        )
        mag_demo = [d for d in md if d in ALLOWED_MAGAZINE_DEMOGRAPHICS]
        if mag_demo:
            demographics = mag_demo
            sources["demographics"] = "magazine"
        else:
            src_p31_labels = [
                lbl
                for sq in src_qids
                for lbl in enrichment.source_instance_of.get(sq, [])
            ]
            if is_adult_content(src_p31_labels):
                inherited_adult = True
            # Do not pollute unmapped genre report with class labels like "manga".
            _, _, p31_d = map_genres_themes_demographics(
                src_p31_labels, unmapped_counter=None
            )
            if p31_d:
                demographics = p31_d
                sources["demographics"] = "source_work"

    # 4. Franchise relatives via P179 / P361 / P155, up to 2 steps.
    if not (genres and themes and demographics):
        hop1_qids = [
            q for q in enrichment.franchise_hop1.get(item.qid, []) if q != item.qid
        ]
        hop1_set = set(hop1_qids)
        hop2_qids: List[str] = []
        seen_hop2: Set[str] = set()
        for q1 in hop1_qids:
            for q2 in enrichment.franchise_hop2.get(q1, []):
                if q2 != item.qid and q2 not in hop1_set and q2 not in seen_hop2:
                    seen_hop2.add(q2)
                    hop2_qids.append(q2)

        for hop_qids in (hop1_qids, hop2_qids):
            if genres and themes and demographics:
                break
            if not hop_qids:
                continue
            rel_labels = [
                lbl
                for rq in hop_qids
                for lbl in enrichment.related_genres.get(rq, [])
            ]
            if is_adult_content(rel_labels):
                inherited_adult = True
            fg, ft, fd = map_genres_themes_demographics(
                rel_labels, unmapped_counter=unmapped_counter
            )
            if not genres and fg:
                genres = fg
                sources["genres"] = "franchise"
            if not themes and ft:
                themes = ft
                sources["themes"] = "franchise"
            if not demographics and fd:
                demographics = fd
                sources["demographics"] = "franchise"

    return genres, themes, demographics, sources, inherited_adult


def is_adult_content(labels: Iterable[str]) -> bool:
    for label in labels:
        low = (label or "").lower()
        if any(term in low for term in ADULT_TERMS):
            return True
    return False


def collect_inherited_adult_labels(
    item: WikidataItem,
    enrichment: Optional[EnrichmentData] = None,
) -> List[str]:
    """Collect any adult-matching labels inherited via source work, magazine, or franchise."""
    if enrichment is None:
        return []

    candidates: List[str] = []
    src_qids = enrichment.source_works.get(item.qid, [])
    for sq in src_qids:
        candidates.extend(enrichment.source_genres.get(sq, []))
        candidates.extend(enrichment.source_instance_of.get(sq, []))
        for mq in enrichment.source_magazines.get(sq, []):
            candidates.extend(enrichment.magazine_genres.get(mq, []))
            candidates.extend(enrichment.magazine_audiences.get(mq, []))

    hop1_qids = [
        q for q in enrichment.franchise_hop1.get(item.qid, []) if q != item.qid
    ]
    hop1_set = set(hop1_qids)
    hop2_qids: List[str] = []
    seen_hop2: Set[str] = set()
    for q1 in hop1_qids:
        for q2 in enrichment.franchise_hop2.get(q1, []):
            if q2 != item.qid and q2 not in hop1_set and q2 not in seen_hop2:
                seen_hop2.add(q2)
                hop2_qids.append(q2)

    for rq in hop1_qids + hop2_qids:
        candidates.extend(enrichment.related_genres.get(rq, []))

    return [
        lbl
        for lbl in candidates
        if lbl and any(term in lbl.lower() for term in ADULT_TERMS)
    ]


def collect_wikidata_adult_labels(
    item: WikidataItem,
    enrichment: Optional[EnrichmentData] = None,
) -> List[str]:
    """Collect own and inherited Wikidata labels that trigger adult classification."""
    all_labels: List[str] = [item.en_label, item.mul_label, item.ja_label]
    all_labels.extend(item.genres)
    all_labels.extend(lbl for _, lbl in item.instance_of)
    all_labels.extend(collect_inherited_adult_labels(item, enrichment))
    return [
        lbl
        for lbl in all_labels
        if lbl and any(term in lbl.lower() for term in ADULT_TERMS)
    ]


def apply_adult_tags(
    row: Dict[str, str],
    extra_adult_labels: Sequence[str] = (),
) -> bool:
    """Tag adult rows with ``rating = 'Rx - Hentai'`` (if blank) and explicit genre.

    Returns ``True`` when adult content is detected on the row or ``extra_adult_labels``.
    """
    row_genres = parse_list_json(row.get("genres", "[]"))
    row_explicit = parse_list_json(row.get("explicit_genres", "[]"))
    rating_val = row.get("rating", "").strip()
    rating_low = rating_val.lower()
    rating_is_rx = rating_low == "rx" or rating_low.startswith("rx -")

    row_labels: List[str] = [
        row.get("title", ""),
        row.get("english_title", ""),
        row.get("japanese_title", ""),
        *row_genres,
        *row_explicit,
    ]
    matched_labels = [
        lbl
        for lbl in [*extra_adult_labels, *row_labels]
        if lbl and any(term in lbl.lower() for term in ADULT_TERMS)
    ]
    rating_is_adult = rating_is_rx or any(term in rating_low for term in ADULT_TERMS)

    if not matched_labels and not rating_is_adult:
        return False

    has_hentai_signal = (
        any(g.lower() == "hentai" for g in row_genres)
        or any(
            "hentai" in lbl.lower() or "pornograph" in lbl.lower()
            for lbl in matched_labels
        )
    )
    has_erotica_signal = (
        any(g.lower() == "erotica" for g in row_genres)
        or any("erotic" in lbl.lower() for lbl in matched_labels)
    )

    if has_hentai_signal:
        target_explicit_genre = "Hentai"
    elif has_erotica_signal:
        target_explicit_genre = "Erotica"
    else:
        target_explicit_genre = "Hentai"

    if not any(g.lower() in ("hentai", "erotica") for g in row_genres):
        row["genres"] = format_list_json(sorted({*row_genres, target_explicit_genre}))

    if not rating_val:
        row["rating"] = "Rx - Hentai"

    return True


def _format_genre_for_sentence(genre: str) -> str:
    if genre == "Sci-Fi":
        return "sci-fi"
    return genre.lower()


def _format_studios_for_sentence(studios: Sequence[str]) -> str:
    names = [s.strip() for s in studios if s.strip()]
    if not names:
        return ""
    if len(names) == 1:
        return names[0]
    if len(names) == 2:
        return f"{names[0]} and {names[1]}"
    return f"{', '.join(names[:-1])} and {names[-1]}"


def generate_synopsis(row: Dict[str, str]) -> str:
    """Generate a concise one-line factual description from collated fields."""
    year = row.get("year", "").strip()
    anime_type = row.get("type", "").strip()
    genres = parse_list_json(row.get("genres", "[]"))
    studios = parse_list_json(row.get("studios", "[]"))
    episodes = row.get("episodes", "").strip()
    duration = row.get("duration", "").strip()

    type_phrase = {
        "TV": "TV anime",
        "Movie": "anime film",
        "OVA": "OVA",
        "ONA": "ONA",
        "Special": "TV special",
    }.get(anime_type, "anime")

    descriptors: List[str] = []
    if year:
        descriptors.append(year)
    if genres:
        genre_words = [_format_genre_for_sentence(g) for g in genres[:2]]
        descriptors.append(" ".join(genre_words))
    descriptors.append(type_phrase)

    phrase = " ".join(descriptors)
    article = "An" if phrase[:1].lower() in ("a", "e", "i", "o", "u") else "A"
    sentence = f"{article} {phrase}"

    studio_text = _format_studios_for_sentence(studios)
    if studio_text:
        sentence += f" from {studio_text}"

    if episodes and anime_type != "Movie":
        unit = "episode" if episodes == "1" else "episodes"
        sentence += f", {episodes} {unit}"
    elif duration and anime_type == "Movie":
        sentence += f", {duration}"

    return sentence + "."


def format_list_json(values: Sequence[str]) -> str:
    clean = [v.strip() for v in values if v and v.strip()]
    return json.dumps(clean, ensure_ascii=False)


def parse_list_json(raw: str) -> List[str]:
    text = (raw or "").strip()
    if not text or text == "[]":
        return []
    if text.startswith("["):
        try:
            loaded = json.loads(text)
        except json.JSONDecodeError as exc:
            raise CollationError(f"Invalid JSON array in list column: {text!r}") from exc
        if not isinstance(loaded, list):
            raise CollationError(f"Expected JSON array in list column: {text!r}")
        return [str(x).strip() for x in loaded if str(x).strip()]
    return [part.strip() for part in text.split(",") if part.strip()]


def load_id_registry(path: Path) -> IdRegistry:
    """Load and strictly validate catalogue/animend_ids.csv."""
    registry = IdRegistry()
    if not path.exists():
        return registry

    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader, None)
        if header is None:
            return registry
        normalized_header = [col.strip().lstrip("\ufeff") for col in header]
        if normalized_header != ID_REGISTRY_COLUMNS:
            raise CollationError(
                f"Invalid header in {path}: expected {ID_REGISTRY_COLUMNS}, "
                f"got {normalized_header}."
            )
        seen_codes: Set[str] = set()
        for line_num, row in enumerate(reader, start=2):
            if not row or all(not cell.strip() for cell in row):
                continue
            if len(row) != len(ID_REGISTRY_COLUMNS):
                raise CollationError(
                    f"Malformed row {line_num} in {path}: expected "
                    f"{len(ID_REGISTRY_COLUMNS)} cells, got {len(row)}."
                )
            id_raw, code, qid = row[0].strip(), row[1].strip(), row[2].strip()
            try:
                animend_id = int(id_raw)
            except ValueError as exc:
                raise CollationError(
                    f"Invalid animend_id {id_raw!r} on line {line_num} of {path}."
                ) from exc
            if animend_id < 1:
                raise CollationError(
                    f"animend_id must be positive on line {line_num} of {path}."
                )
            if not code:
                raise CollationError(
                    f"Empty code on line {line_num} of {path}."
                )
            if code in seen_codes:
                raise CollationError(
                    f"Duplicate code {code!r} on line {line_num} of {path}."
                )
            seen_codes.add(code)
            if qid and not QID_RE.match(qid):
                raise CollationError(
                    f"Invalid wikidata_qid {qid!r} on line {line_num} of {path}."
                )
            registry.add_entry(
                IdEntry(animend_id=animend_id, code=code, wikidata_qid=qid)
            )
    return registry


def load_exclude_csv(path: Path) -> Tuple[Dict[str, str], bool]:
    """Load and validate catalogue/exclude.csv (wikidata_qid, reason).

    Returns ``(excluded_map, created_starter)``.
    """
    if not path.exists():
        return {}, True

    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader, None)
        if header is None:
            return {}, True
        normalized_header = [col.strip().lstrip("\ufeff") for col in header]
        if normalized_header != EXCLUDE_COLUMNS:
            raise CollationError(
                f"Invalid header in {path}: expected {EXCLUDE_COLUMNS}, "
                f"got {normalized_header}."
            )
        excluded: Dict[str, str] = {}
        for line_num, row in enumerate(reader, start=2):
            if not row or all(not cell.strip() for cell in row):
                continue
            if len(row) > len(EXCLUDE_COLUMNS):
                raise CollationError(
                    f"Malformed row {line_num} in {path}: expected "
                    f"{len(EXCLUDE_COLUMNS)} cells, got {len(row)}."
                )
            qid = row[0].strip()
            reason = row[1].strip() if len(row) > 1 else ""
            if not QID_RE.match(qid):
                raise CollationError(
                    f"Invalid wikidata_qid {qid!r} on line {line_num} of {path}."
                )
            if qid not in excluded:
                excluded[qid] = reason
    return excluded, False


def load_include_csv(path: Path) -> Dict[str, str]:
    """Load and validate user-managed catalogue/include.csv (wikidata_qid, reason).

    Read-only: never creates or writes the file. Missing or header-only files return ``{}``.
    """
    if not path.exists():
        return {}

    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader, None)
        if header is None:
            return {}
        normalized_header = [col.strip().lstrip("\ufeff") for col in header]
        if normalized_header != INCLUDE_COLUMNS:
            raise CollationError(
                f"Invalid header in {path}: expected {INCLUDE_COLUMNS}, "
                f"got {normalized_header}."
            )
        included: Dict[str, str] = {}
        for line_num, row in enumerate(reader, start=2):
            if not row or all(not cell.strip() for cell in row):
                continue
            if len(row) > len(INCLUDE_COLUMNS):
                raise CollationError(
                    f"Malformed row {line_num} in {path}: expected "
                    f"{len(INCLUDE_COLUMNS)} cells, got {len(row)}."
                )
            qid = row[0].strip()
            reason = row[1].strip() if len(row) > 1 else ""
            if not QID_RE.match(qid):
                raise CollationError(
                    f"Invalid wikidata_qid {qid!r} on line {line_num} of {path}."
                )
            if qid not in included:
                included[qid] = reason
    return included


def load_manual_csv(
    path: Path, registry: IdRegistry
) -> Tuple[List[ManualRow], bool, List[str]]:
    """Load and strictly validate catalogue/manual.csv.

    Returns ``(rows, created_starter, header_columns)``.
    """
    if not path.exists():
        return [], True, list(MANUAL_COLUMNS)

    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader, None)
        if header is None:
            return [], True, list(MANUAL_COLUMNS)

        header_cols = [col.strip().lstrip("\ufeff") for col in header]
        allowed = set(MANUAL_COLUMNS)
        unknown = [col for col in header_cols if col not in allowed]
        if unknown:
            raise CollationError(
                f"Unknown column(s) in {path}: {', '.join(unknown)}."
            )
        if "wikidata_qid" not in header_cols or "anime_id" not in header_cols:
            raise CollationError(
                f"{path} must contain 'wikidata_qid' and 'anime_id' columns."
            )

        rows: List[ManualRow] = []
        seen_qids: Dict[str, int] = {}
        seen_ids: Dict[str, int] = {}
        seen_new_keys: Dict[Tuple[str, str, str], int] = {}

        for row_num, raw_row in enumerate(reader, start=2):
            if not raw_row or all(not cell.strip() for cell in raw_row):
                continue
            if len(raw_row) > len(header_cols):
                raise CollationError(
                    f"Row {row_num} in {path} has too many cells "
                    f"({len(raw_row)} > {len(header_cols)}); check for unquoted commas."
                )
            if len(raw_row) < len(header_cols):
                raise CollationError(
                    f"Row {row_num} in {path} has too few cells "
                    f"({len(raw_row)} < {len(header_cols)})."
                )

            values = {col: raw_row[idx].strip() for idx, col in enumerate(header_cols)}
            for list_col in LIST_COLUMNS:
                if values.get(list_col):
                    # Validate JSON array syntax up front before any write.
                    values[list_col] = format_list_json(parse_list_json(values[list_col]))

            qid = values.get("wikidata_qid", "")
            aid = values.get("anime_id", "")

            if qid and not QID_RE.match(qid):
                raise CollationError(
                    f"Invalid wikidata_qid {qid!r} on row {row_num} of {path}."
                )
            if qid:
                if qid in seen_qids:
                    raise CollationError(
                        f"Duplicate wikidata_qid {qid!r} in {path} "
                        f"(rows {seen_qids[qid]} and {row_num})."
                    )
                seen_qids[qid] = row_num

            aid_int: Optional[int] = None
            if aid:
                try:
                    aid_int = int(aid)
                except ValueError as exc:
                    raise CollationError(
                        f"Invalid anime_id {aid!r} on row {row_num} of {path}."
                    ) from exc
                if aid in seen_ids:
                    raise CollationError(
                        f"Duplicate anime_id {aid!r} in {path} "
                        f"(rows {seen_ids[aid]} and {row_num})."
                    )
                seen_ids[aid] = row_num
                if aid_int not in registry.by_id:
                    raise CollationError(
                        f"Unknown anime_id {aid_int} on row {row_num} of {path} "
                        f"(not present in animend_ids.csv)."
                    )

            # Check QID conflicts against the existing registry.
            if qid and aid_int is not None:
                entry_by_id = registry.by_id[aid_int]
                entry_by_qid = registry.by_qid.get(qid)
                if entry_by_qid is not None and entry_by_qid.animend_id != aid_int:
                    raise CollationError(
                        f"QID conflict on row {row_num} of {path}: {qid} already maps "
                        f"to anime_id {entry_by_qid.animend_id}, not {aid_int}."
                    )
                if entry_by_id.wikidata_qid and entry_by_id.wikidata_qid != qid:
                    raise CollationError(
                        f"QID conflict on row {row_num} of {path}: anime_id {aid_int} "
                        f"already maps to {entry_by_id.wikidata_qid}, not {qid}."
                    )

            if not qid and not aid:
                title = values.get("title", "")
                if not title:
                    raise CollationError(
                        f"Brand-new manual row {row_num} in {path} must specify a title."
                    )
                dedup_key = (
                    normalize_title(title),
                    values.get("type", "").lower(),
                    values.get("year", ""),
                )
                if dedup_key in seen_new_keys:
                    raise CollationError(
                        f"Duplicate brand-new manual row in {path} "
                        f"(rows {seen_new_keys[dedup_key]} and {row_num}) for {title!r}."
                    )
                seen_new_keys[dedup_key] = row_num

            if values.get("type") and values["type"] not in VALID_TYPES:
                raise CollationError(
                    f"Invalid type {values['type']!r} on row {row_num} of {path}; "
                    f"expected one of {sorted(VALID_TYPES)}."
                )

            rows.append(ManualRow(row_number=row_num, values=values))

    return rows, False, header_cols


def count_previous_catalogue_rows(path: Path) -> int:
    if not path.exists():
        return 0
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader, None)
        if header is None:
            return 0
        return sum(1 for row in reader if row and any(c.strip() for c in row))


def _iter_raw_csv_records(text: str) -> List[Tuple[str, List[str]]]:
    """Split RFC-4180 CSV text into (exact_raw_record, parsed_fields) pairs."""
    records: List[Tuple[str, List[str]]] = []
    n = len(text)
    pos = 0
    while pos < n:
        start = pos
        in_quotes = False
        while pos < n:
            ch = text[pos]
            if in_quotes:
                if ch == '"':
                    if pos + 1 < n and text[pos + 1] == '"':
                        pos += 2
                        continue
                    in_quotes = False
                pos += 1
            else:
                if ch == '"':
                    in_quotes = True
                    pos += 1
                elif ch == "\r":
                    end = pos
                    pos += 2 if pos + 1 < n and text[pos + 1] == "\n" else 1
                    break
                elif ch == "\n":
                    end = pos
                    pos += 1
                    break
                else:
                    pos += 1
        else:
            if in_quotes:
                raise ValueError("Unclosed quoted field in CSV.")
            end = pos

        raw_record = text[start:end]
        if raw_record == "" and pos >= n:
            continue
        parsed = next(csv.reader([raw_record]), [])
        records.append((raw_record, parsed))
    return records


def load_previous_catalogue(
    path: Path,
) -> Tuple[Dict[int, Dict[str, str]], Dict[int, str], Optional[str]]:
    """Load previous animend_catalogue.csv with raw record text for byte-exact copy."""
    if not path.exists():
        return {}, {}, f"{path.name} is missing"
    try:
        text = path.read_text(encoding="utf-8")
        records = _iter_raw_csv_records(text)
    except (OSError, UnicodeDecodeError, ValueError, csv.Error) as exc:
        return {}, {}, f"{path.name} unreadable ({exc})"
    if not records:
        return {}, {}, f"{path.name} is empty"
    header = [c.strip().lstrip("\ufeff") for c in records[0][1]]
    if header != OUTPUT_COLUMNS:
        return {}, {}, f"{path.name} header does not match expected columns"

    rows_by_id: Dict[int, Dict[str, str]] = {}
    raw_by_id: Dict[int, str] = {}
    for raw_record, fields in records[1:]:
        if not fields or all(not cell.strip() for cell in fields):
            continue
        if len(fields) != len(OUTPUT_COLUMNS):
            return {}, {}, f"{path.name} has malformed row width"
        row_dict = dict(zip(OUTPUT_COLUMNS, fields))
        try:
            aid = int(row_dict["anime_id"].strip())
        except ValueError:
            return {}, {}, f"{path.name} has invalid anime_id {row_dict.get('anime_id')!r}"
        if aid in rows_by_id:
            return {}, {}, f"{path.name} has duplicate anime_id {aid}"
        rows_by_id[aid] = row_dict
        raw_by_id[aid] = raw_record
    return rows_by_id, raw_by_id, None


def load_previous_todo(path: Path) -> Tuple[Dict[str, Dict[str, str]], Optional[str]]:
    """Load previous todo.csv keyed by wikidata_qid."""
    if not path.exists():
        return {}, None
    try:
        with path.open("r", encoding="utf-8", newline="") as f:
            reader = csv.reader(f)
            header = next(reader, None)
            if header is None:
                return {}, None
            header_cols = [c.strip().lstrip("\ufeff") for c in header]
            if header_cols != TODO_COLUMNS:
                return {}, f"{path.name} header does not match expected columns"
            by_qid: Dict[str, Dict[str, str]] = {}
            for fields in reader:
                if not fields or all(not cell.strip() for cell in fields):
                    continue
                if len(fields) != len(TODO_COLUMNS):
                    return {}, f"{path.name} has malformed row width"
                row_dict = dict(zip(TODO_COLUMNS, fields))
                qid = row_dict.get("wikidata_qid", "").strip()
                if qid and QID_RE.match(qid):
                    by_qid[qid] = row_dict
            return by_qid, None
    except (OSError, UnicodeDecodeError, csv.Error) as exc:
        return {}, f"{path.name} unreadable ({exc})"


def load_collation_state(path: Path) -> Tuple[Optional[Dict[str, Any]], Optional[str]]:
    """Load and validate catalogue/collation_state.json."""
    if not path.exists():
        return None, f"{path.name} is missing"
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        return None, f"{path.name} unreadable ({exc})"
    if not isinstance(data, dict):
        return None, f"{path.name} root must be a JSON object"
    last_run_dt = _parse_utc_iso(data.get("last_run_utc"))
    if last_run_dt is None:
        return None, f"{path.name} missing/invalid last_run_utc"
    last_full_dt = _parse_utc_iso(data.get("last_full_refresh_utc"))
    if last_full_dt is None:
        return None, f"{path.name} missing/invalid last_full_refresh_utc"
    fp = data.get("script_fingerprint")
    if not isinstance(fp, str) or not fp.strip():
        return None, f"{path.name} missing/invalid script_fingerprint"
    manual_qids = data.get("manual_qids")
    if not isinstance(manual_qids, list) or not all(isinstance(q, str) for q in manual_qids):
        return None, f"{path.name} missing/invalid manual_qids"
    disc_count = data.get("discovered_qid_count")
    if not isinstance(disc_count, int) or isinstance(disc_count, bool) or disc_count < 0:
        return None, f"{path.name} missing/invalid discovered_qid_count"
    missing_p495_raw = data.get("missing_p495_qids", [])
    if not isinstance(missing_p495_raw, list) or not all(
        isinstance(q, str) for q in missing_p495_raw
    ):
        return None, f"{path.name} invalid missing_p495_qids"
    language_rescued_raw = data.get("language_rescued_qids", [])
    if not isinstance(language_rescued_raw, list) or not all(
        isinstance(q, str) for q in language_rescued_raw
    ):
        return None, f"{path.name} invalid language_rescued_qids"
    umbrella_raw = data.get("umbrella_qids", [])
    if not isinstance(umbrella_raw, list) or not all(isinstance(q, str) for q in umbrella_raw):
        return None, f"{path.name} invalid umbrella_qids"
    return (
        {
            "last_run_utc": data["last_run_utc"],
            "last_full_refresh_utc": data["last_full_refresh_utc"],
            "last_run_dt": last_run_dt,
            "last_full_dt": last_full_dt,
            "script_fingerprint": fp.strip(),
            "manual_qids": [q.strip() for q in manual_qids if q.strip()],
            "discovered_qid_count": disc_count,
            "missing_p495_qids": [q.strip() for q in missing_p495_raw if q.strip()],
            "language_rescued_qids": [q.strip() for q in language_rescued_raw if q.strip()],
            "umbrella_qids": [q.strip() for q in umbrella_raw if q.strip()],
        },
        None,
    )


def apply_stable_popularity(
    computed_rank: int,
    prev_popularity: str,
    threshold: int = POPULARITY_STABILITY_THRESHOLD,
) -> str:
    """Keep previous popularity unless the new rank shifts by more than ``threshold``."""
    raw = (prev_popularity or "").strip()
    if raw:
        try:
            prev_rank = int(raw)
        except ValueError:
            prev_rank = 0
        if prev_rank > 0 and abs(computed_rank - prev_rank) <= threshold:
            return str(prev_rank)
    return str(computed_rank)


def select_collation_mode(
    requested_mode: str,
    *,
    catalogue_path: Path,
    ids_path: Path,
    todo_path: Path,
    state_path: Path,
    current_fingerprint: str,
    now_utc: dt.datetime,
) -> Tuple[
    str,
    str,
    Optional[Dict[str, Any]],
    Dict[int, Dict[str, str]],
    Dict[int, str],
    Dict[str, Dict[str, str]],
]:
    """Decide ('full'|'incremental', reason, state, prev_rows, prev_raw, prev_todo)."""
    prev_rows, prev_raw, cat_err = load_previous_catalogue(catalogue_path)
    prev_todo, todo_err = load_previous_todo(todo_path)
    state, state_err = load_collation_state(state_path)
    ids_missing = not ids_path.exists()

    if requested_mode == "full":
        return (
            "full",
            "forced via --mode full",
            state,
            prev_rows if cat_err is None else {},
            prev_raw if cat_err is None else {},
            prev_todo if todo_err is None else {},
        )

    fallback_reasons: List[str] = []
    if state_err is not None:
        fallback_reasons.append(state_err)
    if cat_err is not None:
        fallback_reasons.append(cat_err)
    if ids_missing:
        fallback_reasons.append(f"{ids_path.name} is missing")
    if todo_err is not None:
        fallback_reasons.append(todo_err)

    if requested_mode == "incremental":
        if fallback_reasons:
            return (
                "full",
                f"incremental requested but fell back to full ({'; '.join(fallback_reasons)})",
                state,
                prev_rows if cat_err is None else {},
                prev_raw if cat_err is None else {},
                prev_todo if todo_err is None else {},
            )
        return (
            "incremental",
            "forced via --mode incremental",
            state,
            prev_rows,
            prev_raw,
            prev_todo,
        )

    # auto mode
    if fallback_reasons:
        return (
            "full",
            f"auto -> full ({'; '.join(fallback_reasons)})",
            state,
            prev_rows if cat_err is None else {},
            prev_raw if cat_err is None else {},
            prev_todo if todo_err is None else {},
        )

    assert state is not None
    if state["script_fingerprint"] != current_fingerprint:
        return (
            "full",
            "auto -> full (script fingerprint changed)",
            state,
            prev_rows,
            prev_raw,
            prev_todo,
        )

    age = now_utc - state["last_full_dt"]
    if age > dt.timedelta(days=FULL_REFRESH_MAX_AGE_DAYS):
        age_days = age.total_seconds() / 86400.0
        return (
            "full",
            f"auto -> full (last full refresh is {age_days:.1f} days old > {FULL_REFRESH_MAX_AGE_DAYS} days)",
            state,
            prev_rows,
            prev_raw,
            prev_todo,
        )

    age_days = max(0.0, age.total_seconds() / 86400.0)
    return (
        "incremental",
        f"auto -> incremental (state valid, fingerprint matches, full refresh {age_days:.1f} days old)",
        state,
        prev_rows,
        prev_raw,
        prev_todo,
    )


def compute_run_changes(
    prev_rows_by_id: Dict[int, Dict[str, str]],
    final_rows: Sequence[Dict[str, str]],
) -> Dict[str, int]:
    """Compare final rows against previous catalogue by anime_id."""
    curr_by_id = {int(r["anime_id"]): r for r in final_rows}
    prev_ids = set(prev_rows_by_id.keys())
    curr_ids = set(curr_by_id.keys())
    new_count = len(curr_ids - prev_ids)
    removed_count = len(prev_ids - curr_ids)
    changed_count = 0
    unchanged_count = 0
    for aid in prev_ids & curr_ids:
        prev_row = prev_rows_by_id[aid]
        curr_row = curr_by_id[aid]
        if any(prev_row.get(col, "") != curr_row.get(col, "") for col in OUTPUT_COLUMNS):
            changed_count += 1
        else:
            unchanged_count += 1
    return {
        "changed": changed_count,
        "new": new_count,
        "removed": removed_count,
        "unchanged": unchanged_count,
    }


def empty_catalogue_row() -> Dict[str, str]:
    row = {col: "" for col in OUTPUT_COLUMNS}
    for col in LIST_COLUMNS:
        row[col] = "[]"
    return row


def apply_manual_overrides(base: Dict[str, str], manual: ManualRow) -> Dict[str, str]:
    merged = dict(base)
    for col in OUTPUT_COLUMNS:
        if col == "anime_id":
            continue
        override = manual.values.get(col, "")
        if override != "":
            merged[col] = override
    return merged


def _first_season_match(
    parent_row: Dict[str, str],
    child_rows: Sequence[Tuple[str, Dict[str, str]]],
) -> Optional[Tuple[str, str]]:
    """Return the first child QID and matching rule for an umbrella's first season."""
    parent_title = parent_row.get("title", "").strip().casefold().rstrip(",").rstrip()
    suffixes = (
        ", season 1",
        " season 1",
        " 1st season",
        " season one",
        " s1",
    )
    valid_seasons = {"spring", "summer", "fall", "winter"}
    parent_year = parent_row.get("year", "").strip()
    parent_season = parent_row.get("season", "").strip().casefold()
    for child_qid, child_row in child_rows:
        child_title = child_row.get("title", "").strip().casefold().rstrip(",").rstrip()
        if parent_title and any(child_title == parent_title + suffix for suffix in suffixes):
            return child_qid, "a"
    if parent_year and parent_season in valid_seasons:
        for child_qid, child_row in child_rows:
            child_year = child_row.get("year", "").strip()
            child_season = child_row.get("season", "").strip().casefold()
            if (
                child_year == parent_year
                and child_season == parent_season
                and child_season in valid_seasons
            ):
                return child_qid, "b"
    return None


def _build_base_row_from_wikidata(
    item: WikidataItem,
    today: dt.date,
    enrichment: Optional[EnrichmentData] = None,
    unmapped_counter: Optional[Counter] = None,
) -> Tuple[Dict[str, str], str, bool, Dict[str, str]]:
    """Convert a WikidataItem into a base row, type, adult flag, and field sources."""
    title, english_title, _title_source = resolve_title_and_english_title(item)
    anime_type = map_type(item.instance_of)
    earliest_start = _pick_earliest_start(item)
    year = str(earliest_start.year) if earliest_start else ""
    season = ""
    if (
        earliest_start is not None
        and earliest_start.precision >= 10
        and anime_type in ("TV", "ONA")
    ):
        season = _month_to_season(earliest_start.month)

    status = derive_status(item, anime_type, earliest_start, today)
    episodes = map_episodes(item.episodes)
    duration = map_duration(item.durations_min, anime_type)
    genres, themes, demographics, class_sources, inherited_adult = (
        resolve_classification(
            item,
            enrichment=enrichment,
            unmapped_counter=unmapped_counter,
        )
    )
    studios = sorted({s.strip() for s in item.studios if s.strip()})
    adult_labels = collect_wikidata_adult_labels(item, enrichment=enrichment)

    row = empty_catalogue_row()
    row.update(
        {
            "title": title,
            "english_title": english_title,
            "japanese_title": item.ja_label,
            "type": anime_type,
            "episodes": episodes,
            "status": status,
            "duration": duration,
            "year": year,
            "season": season,
            "genres": format_list_json(genres),
            "explicit_genres": "[]",
            "themes": format_list_json(themes),
            "demographics": format_list_json(demographics),
            "studios": format_list_json(studios),
        }
    )
    adult = apply_adult_tags(row, adult_labels) or inherited_adult
    if adult and not row.get("rating", "").strip():
        row["rating"] = "Rx - Hentai"
    row["synopsis"] = generate_synopsis(row)
    return row, anime_type, adult, class_sources


def collate(
    items: Dict[str, WikidataItem],
    class_counts: Counter,
    registry: IdRegistry,
    manual_rows: List[ManualRow],
    *,
    enrichment: Optional[EnrichmentData] = None,
    today: Optional[dt.date] = None,
    stage_timings: Optional[Sequence[Tuple[str, float]]] = None,
    prev_rows_by_id: Optional[Dict[int, Dict[str, str]]] = None,
    unchanged_qids: Optional[Set[str]] = None,
    carried_todo_rows: Optional[Sequence[Dict[str, str]]] = None,
    mode_used: str = "full",
    mode_reason: str = "",
    status_rechecked_count: int = 0,
    excluded_qids: Optional[Set[str]] = None,
    xref_admission_enabled: bool = False,
    xref_evals: Optional[Sequence[Dict[str, Any]]] = None,
    image_coverage: Optional[Dict[str, Any]] = None,
    prev_missing_p495_qids: Optional[Set[str]] = None,
    prev_language_rescued_qids: Optional[Set[str]] = None,
    report_context_out: Optional[Dict[str, Any]] = None,
) -> Tuple[List[Dict[str, str]], List[Dict[str, str]], str, bool]:
    """Assemble final catalogue rows, todo rows, report markdown, and manual_dirty."""
    collate_started = time.monotonic()
    ref_today = today or dt.datetime.now(dt.timezone.utc).date()
    prev_map = prev_rows_by_id or {}
    keep_unchanged_qids = unchanged_qids or set()
    excluded_set = set(excluded_qids or ())
    excluded_seen: Set[str] = set()
    prev_missing_p495_set = set(prev_missing_p495_qids or ())
    prev_language_rescued_set = set(prev_language_rescued_qids or ())
    xref_by_qid: Dict[str, Dict[str, Any]] = {
        str(ev["qid"]): ev for ev in (xref_evals or ())
    }

    manual_by_qid: Dict[str, ManualRow] = {}
    manual_by_id: Dict[int, ManualRow] = {}
    manual_new_rows: List[ManualRow] = []
    manual_dirty = False

    for mr in manual_rows:
        if mr.wikidata_qid and mr.anime_id:
            aid_int = int(mr.anime_id)
            registry.bind_qid(aid_int, mr.wikidata_qid)
            manual_by_qid[mr.wikidata_qid] = mr
            manual_by_id[aid_int] = mr
        elif mr.wikidata_qid:
            manual_by_qid[mr.wikidata_qid] = mr
        elif mr.anime_id:
            manual_by_id[int(mr.anime_id)] = mr
        else:
            manual_new_rows.append(mr)

    # Track normalized titles of manual entries that have NO wikidata_qid.
    manual_no_qid_titles: Set[str] = set()
    for mr in manual_rows:
        if not mr.wikidata_qid:
            t = mr.values.get("title", "")
            if t:
                manual_no_qid_titles.add(normalize_title(t))

    included: List[Tuple[Dict[str, str], Optional[int], str]] = []  # (row, sitelinks, qid)
    included_ids: Set[int] = set()
    included_qids: Set[str] = set()
    preserved_ids: Set[int] = set()
    included_stats_by_qid: Dict[str, Tuple[Counter, Counter, Dict[str, str]]] = {}
    todo_rows: List[Dict[str, str]] = [
        t_row
        for t_row in (carried_todo_rows or ())
        if t_row.get("wikidata_qid", "") not in excluded_set
    ]
    held_back_counts: Counter = Counter()
    for t_row in todo_rows:
        reason_existing = t_row.get("reason", "").strip()
        if reason_existing:
            held_back_counts[reason_existing] += 1
    origin_held_back_entries: List[Dict[str, str]] = []
    missing_p495_qids: Set[str] = set()
    language_rescued_qids: Set[str] = set()

    source_counts: Counter = Counter()
    title_fallback_counts: Counter = Counter()
    unmapped_labels: Counter = Counter()
    classification_source_counts: Dict[str, Counter] = {
        field_name: Counter() for field_name in CLASSIFICATION_FIELDS
    }

    # Include unchanged titles verbatim from previous catalogue (incremental mode).
    for qid in sorted(keep_unchanged_qids, key=lambda q: int(q[1:])):
        if qid in excluded_set:
            excluded_seen.add(qid)
            continue
        entry = registry.by_qid.get(qid)
        if entry is None:
            continue
        prev_row = prev_map.get(entry.animend_id)
        if prev_row is None:
            continue
        row_copy = {col: prev_row.get(col, "") for col in OUTPUT_COLUMNS}
        included.append((row_copy, None, qid))
        included_ids.add(entry.animend_id)
        included_qids.add(qid)
        preserved_ids.add(entry.animend_id)
        if qid in prev_missing_p495_set:
            missing_p495_qids.add(qid)
        if qid in prev_language_rescued_set:
            language_rescued_qids.add(qid)
        source_counts["unchanged_preserved"] += 1
        included_stats_by_qid[qid] = (
            Counter({"unchanged_preserved": 1}),
            Counter(),
            {},
        )

    # Process Wikidata items deterministically.
    for qid in sorted(items.keys(), key=lambda q: int(q[1:])):
        if qid in included_qids:
            continue
        if qid in excluded_set:
            excluded_seen.add(qid)
            continue
        item = items[qid]
        manual = manual_by_qid.get(qid)
        if manual is None and qid in registry.by_qid:
            manual = manual_by_id.get(registry.by_qid[qid].animend_id)

        resolved_title, _resolved_en_title, title_source = resolve_title_and_english_title(item)
        if not item.en_label and not item.mul_label:
            title_fallback_counts[title_source] += 1

        item_unmapped: Counter = Counter()
        base_row, mapped_type, is_adult, class_sources = _build_base_row_from_wikidata(
            item,
            ref_today,
            enrichment=enrichment,
            unmapped_counter=item_unmapped,
        )
        working_title = resolved_title or item.ja_label
        wiki_pages = item.sitelinks if item.sitelinks is not None else 0
        link = f"https://www.wikidata.org/wiki/{qid}"

        # Apply manual overrides, then guarantee adult tagging + rating before inclusion.
        effective_row = apply_manual_overrides(base_row, manual) if manual else base_row
        adult_labels = collect_wikidata_adult_labels(item, enrichment=enrichment)
        if apply_adult_tags(effective_row, adult_labels) or is_adult:
            if not effective_row.get("rating", "").strip():
                effective_row["rating"] = "Rx - Hentai"

        if not (manual and manual.values.get("synopsis", "")):
            effective_row["synopsis"] = generate_synopsis(effective_row)

        if not effective_row.get("title", "").strip():
            reason = "no_title"
            todo_rows.append(
                {
                    "wikidata_qid": qid,
                    "working_title": working_title,
                    "reason": reason,
                    "wiki_pages": str(wiki_pages),
                    "link": link,
                }
            )
            held_back_counts[reason] += 1
            continue

        was_xref_admitted = False
        if effective_row.get("type", "").strip() not in VALID_TYPES:
            xref_ev = xref_by_qid.get(qid)
            is_include_override = (
                xref_ev is not None and xref_ev.get("outcome") == "included_via_include_csv"
            )
            if (
                (xref_admission_enabled or is_include_override)
                and xref_ev is not None
                and xref_ev.get("qualifies")
                and qid not in excluded_set
            ):
                inferred_type = str(xref_ev.get("inferred_type", "")).strip()
                if inferred_type in VALID_TYPES:
                    effective_row["type"] = inferred_type
                    if not effective_row.get("duration", "").strip():
                        effective_row["duration"] = map_duration(
                            item.durations_min, inferred_type
                        )
                    earliest_start = _pick_earliest_start(item)
                    if (
                        earliest_start is not None
                        and earliest_start.precision >= 10
                        and inferred_type in ("TV", "ONA")
                        and not effective_row.get("season", "").strip()
                    ):
                        effective_row["season"] = _month_to_season(earliest_start.month)
                    if not (manual and manual.values.get("status", "")):
                        effective_row["status"] = derive_status(
                            item, inferred_type, earliest_start, ref_today
                        )
                    if apply_adult_tags(effective_row, adult_labels) or is_adult:
                        if not effective_row.get("rating", "").strip():
                            effective_row["rating"] = "Rx - Hentai"
                    if not (manual and manual.values.get("synopsis", "")):
                        effective_row["synopsis"] = generate_synopsis(effective_row)
                    was_xref_admitted = True
            if effective_row.get("type", "").strip() not in VALID_TYPES:
                reason = (
                    "unclear_type"
                    if (xref_ev is not None and xref_ev.get("outcome") == "unclear_type")
                    else "unrecognised_format"
                )
                todo_rows.append(
                    {
                        "wikidata_qid": qid,
                        "working_title": effective_row.get("title") or working_title,
                        "reason": reason,
                        "wiki_pages": str(wiki_pages),
                        "link": link,
                    }
                )
                held_back_counts[reason] += 1
                continue

        # Part Q: hold back only when BOTH are true:
        #   (1) P495 has at least one English-labelled value and none is Japan, Korea, or China/HK/TW/MO;
        #   (2) P364 has no English-labelled value matching ALLOWED_ORIGIN_LANGUAGE_TERMS.
        # Unlabelled P364 values count as missing and do not protect the title.
        # include.csv does NOT override; exclude.csv already won above.
        origin_country_status = classify_origin_country(item.countries_of_origin)
        lang_rescued = (
            origin_country_status == ORIGIN_COUNTRY_HOLD_REASON
            and has_allowed_origin_language(item.original_languages)
        )
        if origin_country_status == ORIGIN_COUNTRY_HOLD_REASON and not lang_rescued:
            reason = ORIGIN_COUNTRY_HOLD_REASON
            title_for_report = effective_row.get("title") or working_title
            todo_rows.append(
                {
                    "wikidata_qid": qid,
                    "working_title": title_for_report,
                    "reason": reason,
                    "wiki_pages": str(wiki_pages),
                    "link": link,
                }
            )
            held_back_counts[reason] += 1
            origin_held_back_entries.append(
                {
                    "qid": qid,
                    "title": title_for_report,
                    "languages": _format_qid_label_list(item.original_languages),
                    "countries": _format_qid_label_list(item.countries_of_origin),
                }
            )
            continue

        # Hold back new Wikidata titles that match a manual entry without a QID.
        is_known = qid in registry.by_qid or manual is not None
        if not is_known:
            norm_candidates = {
                normalize_title(t)
                for t in (item.en_label, item.mul_label, item.ja_label, resolved_title)
                if t
            }
            if norm_candidates & manual_no_qid_titles:
                reason = "matches_manual_entry"
                todo_rows.append(
                    {
                        "wikidata_qid": qid,
                        "working_title": effective_row.get("title") or working_title,
                        "reason": reason,
                        "wiki_pages": str(wiki_pages),
                        "link": link,
                    }
                )
                held_back_counts[reason] += 1
                continue

        entry = registry.get_or_assign(qid)
        effective_row["anime_id"] = str(entry.animend_id)
        included.append((effective_row, item.sitelinks, qid))
        included_ids.add(entry.animend_id)
        included_qids.add(qid)
        if was_xref_admitted:
            source_counts["xref_admitted"] += 1
        source_key = "wikidata_with_manual" if manual else "wikidata"
        source_counts[source_key] += 1
        item_source_counts = Counter({source_key: 1})
        if was_xref_admitted:
            item_source_counts["xref_admitted"] += 1
        if origin_country_status == "missing":
            missing_p495_qids.add(qid)
        elif lang_rescued:
            language_rescued_qids.add(qid)
        unmapped_labels.update(item_unmapped)
        for field_name in CLASSIFICATION_FIELDS:
            classification_source_counts[field_name][class_sources[field_name]] += 1
        included_stats_by_qid[qid] = (
            item_source_counts,
            item_unmapped.copy(),
            dict(class_sources),
        )

    # Handle manual rows whose wikidata_qid was not returned by discovery.
    for qid, manual in manual_by_qid.items():
        if qid in included_qids:
            continue
        if qid in excluded_set:
            excluded_seen.add(qid)
            continue
        if any(t["wikidata_qid"] == qid for t in todo_rows):
            continue
        row = apply_manual_overrides(empty_catalogue_row(), manual)
        if not row.get("title", "").strip() or row.get("type", "") not in VALID_TYPES:
            continue
        apply_adult_tags(row)
        if not manual.values.get("synopsis", ""):
            row["synopsis"] = generate_synopsis(row)
        entry = registry.get_or_assign(qid)
        row["anime_id"] = str(entry.animend_id)
        included.append((row, None, qid))
        included_ids.add(entry.animend_id)
        included_qids.add(qid)
        source_counts["manual_qid_only"] += 1
        included_stats_by_qid[qid] = (
            Counter({"manual_qid_only": 1}),
            Counter(),
            {},
        )

    # Handle manual rows referencing an existing anime_id with no QID.
    for aid_int, manual in manual_by_id.items():
        if aid_int in included_ids or manual.wikidata_qid:
            continue
        row = apply_manual_overrides(empty_catalogue_row(), manual)
        if not row.get("title", "").strip():
            continue
        apply_adult_tags(row)
        if not manual.values.get("synopsis", ""):
            row["synopsis"] = generate_synopsis(row)
        row["anime_id"] = str(aid_int)
        included.append((row, None, ""))
        included_ids.add(aid_int)
        source_counts["manual_existing_id"] += 1

    # Handle brand-new manual rows (neither wikidata_qid nor anime_id).
    for manual in manual_new_rows:
        row = apply_manual_overrides(empty_catalogue_row(), manual)
        apply_adult_tags(row)
        if not manual.values.get("synopsis", ""):
            row["synopsis"] = generate_synopsis(row)
        entry = registry.get_or_assign("")
        manual.values["anime_id"] = str(entry.animend_id)
        manual_dirty = True
        row["anime_id"] = str(entry.animend_id)
        included.append((row, None, ""))
        included_ids.add(entry.animend_id)
        source_counts["manual_new"] += 1

    # Evaluate parents against one post-filter snapshot; removing one never changes another's count.
    included_row_by_qid = {
        qid: row
        for row, _sitelinks, qid in included
        if qid
    }
    umbrella_entries: List[Dict[str, Any]] = []
    kept_original_umbrellas: List[Dict[str, Any]] = []
    for qid in sorted(included_qids, key=lambda q: int(q[1:])):
        item = items.get(qid)
        if item is None:
            continue
        child_qids = sorted(
            set(item.parts) & included_qids,
            key=lambda q: int(q[1:]),
        )
        if len(child_qids) >= 2:
            parent_row = included_row_by_qid[qid]
            children = [
                (child_qid, included_row_by_qid[child_qid])
                for child_qid in child_qids
            ]
            matched = _first_season_match(parent_row, children)
            entry = {
                "qid": qid,
                "title": parent_row.get("title", ""),
                "children": [
                    {"qid": child_qid, "title": child_row.get("title", "")}
                    for child_qid, child_row in children
                ],
            }
            if matched is None:
                kept_original_umbrellas.append(entry)
            else:
                entry["matched_child_qid"] = matched[0]
                entry["matched_child_title"] = included_row_by_qid[matched[0]].get(
                    "title", ""
                )
                entry["match_rule"] = matched[1]
                umbrella_entries.append(entry)

    umbrella_base_total = len(included)
    umbrella_cap_blocked = (
        bool(umbrella_entries)
        and len(umbrella_entries) * 100 > umbrella_base_total * 5
    )
    umbrella_held_back_count = 0
    if umbrella_entries and not umbrella_cap_blocked:
        umbrella_qids = {entry["qid"] for entry in umbrella_entries}
        retained: List[Tuple[Dict[str, str], Optional[int], str]] = []
        for row, sitelinks, qid in included:
            if qid not in umbrella_qids:
                retained.append((row, sitelinks, qid))
                continue
            todo_rows.append(
                {
                    "wikidata_qid": qid,
                    "working_title": row.get("title", ""),
                    "reason": "umbrella_series",
                    "wiki_pages": str(items[qid].sitelinks or 0),
                    "link": f"https://www.wikidata.org/wiki/{qid}",
                }
            )
            held_back_counts["umbrella_series"] += 1
            umbrella_held_back_count += 1
            anime_id = int(row["anime_id"])
            included_ids.discard(anime_id)
            included_qids.discard(qid)
            preserved_ids.discard(anime_id)

            source_stats, unmapped_stats, class_source_stats = included_stats_by_qid.pop(
                qid, (Counter(), Counter(), {})
            )
            for key, count in source_stats.items():
                source_counts[key] -= count
                if source_counts[key] <= 0:
                    del source_counts[key]
            unmapped_labels.subtract(unmapped_stats)
            for key in list(unmapped_labels):
                if unmapped_labels[key] <= 0:
                    del unmapped_labels[key]
            for field_name, source in class_source_stats.items():
                counts = classification_source_counts[field_name]
                counts[source] -= 1
                if counts[source] <= 0:
                    del counts[source]
        included = retained

    # Re-apply manual popularity overrides so manual always wins.
    manual_pop_override_ids: Set[int] = {
        int(row["anime_id"])
        for row, _sl, qid in included
        if (
            (qid in manual_by_qid and manual_by_qid[qid].values.get("popularity", "") != "")
            or (
                int(row["anime_id"]) in manual_by_id
                and manual_by_id[int(row["anime_id"])].values.get("popularity", "") != ""
            )
        )
    }

    # Compute popularity ranks with ±100 stability hysteresis.
    popularity_by_idx: Dict[int, str] = {}
    if mode_used == "incremental" and preserved_ids:
        max_existing_pop = 0
        for row, _sl, _qid in included:
            aid_int = int(row["anime_id"])
            prev_pop = prev_map.get(aid_int, {}).get("popularity", "").strip()
            if prev_pop:
                try:
                    pval = int(prev_pop)
                    if pval > max_existing_pop:
                        max_existing_pop = pval
                except ValueError:
                    pass
        new_candidates: List[Tuple[int, Dict[str, str], int]] = []
        for idx, (row, sitelinks, _qid) in enumerate(included):
            aid_int = int(row["anime_id"])
            if aid_int in preserved_ids:
                continue
            prev_pop = prev_map.get(aid_int, {}).get("popularity", "").strip()
            if prev_pop:
                popularity_by_idx[idx] = prev_pop
            elif sitelinks is not None:
                new_candidates.append((idx, row, sitelinks))
        new_candidates.sort(
            key=lambda tup: (-tup[2], tup[1].get("title", "").lower(), int(tup[1]["anime_id"]))
        )
        for offset, (idx, _row, _sl) in enumerate(new_candidates, start=1):
            popularity_by_idx[idx] = str(max_existing_pop + offset)
    else:
        ranked_candidates = [
            (idx, row, sitelinks)
            for idx, (row, sitelinks, _qid) in enumerate(included)
            if sitelinks is not None
        ]
        ranked_candidates.sort(
            key=lambda tup: (-tup[2], tup[1].get("title", "").lower(), int(tup[1]["anime_id"]))
        )
        for rank_pos, (idx, row, _sl) in enumerate(ranked_candidates, start=1):
            aid_int = int(row["anime_id"])
            prev_pop = prev_map.get(aid_int, {}).get("popularity", "")
            popularity_by_idx[idx] = apply_stable_popularity(rank_pos, prev_pop)

    final_rows: List[Dict[str, str]] = []
    for idx, (row, _sitelinks, _qid) in enumerate(included):
        aid_int = int(row["anime_id"])
        if aid_int not in preserved_ids and aid_int not in manual_pop_override_ids and idx in popularity_by_idx:
            row["popularity"] = popularity_by_idx[idx]
        final_rows.append({col: row.get(col, "") for col in OUTPUT_COLUMNS})

    final_rows.sort(key=lambda r: int(r["anime_id"]))

    todo_rows.sort(
        key=lambda r: (-int(r.get("wiki_pages") or "0"), r.get("wikidata_qid", ""))
    )

    run_changes = compute_run_changes(prev_map, final_rows)
    run_changes["status_rechecked"] = status_rechecked_count

    combined_timings: List[Tuple[str, float]] = list(stage_timings or ())
    combined_timings.append(("Collate & report", max(0.0, time.monotonic() - collate_started)))

    origin_held_back_entries.sort(
        key=lambda e: int(e["qid"][1:]) if QID_RE.match(e["qid"]) else 0
    )

    if report_context_out is not None:
        report_context_out.update(
            {
                "held_back_counts": held_back_counts,
                "source_counts": source_counts,
                "classification_source_counts": classification_source_counts,
                "title_fallback_counts": title_fallback_counts,
                "unmapped_labels": unmapped_labels,
                "stage_timings": combined_timings,
                "run_changes": run_changes,
                "origin_held_back_entries": origin_held_back_entries,
                "missing_p495_qids": missing_p495_qids,
                "language_rescued_qids": language_rescued_qids,
                "umbrella_entries": umbrella_entries,
                "umbrella_held_back_count": umbrella_held_back_count,
                "umbrella_cap_blocked": umbrella_cap_blocked,
                "umbrella_base_total": umbrella_base_total,
                "kept_original_umbrellas": kept_original_umbrellas,
            }
        )

    report = build_report(
        final_rows=final_rows,
        todo_rows=todo_rows,
        held_back_counts=held_back_counts,
        class_counts=class_counts,
        source_counts=source_counts,
        classification_source_counts=classification_source_counts,
        title_fallback_counts=title_fallback_counts,
        unmapped_labels=unmapped_labels,
        stage_timings=combined_timings,
        mode_used=mode_used,
        mode_reason=mode_reason,
        run_changes=run_changes,
        excluded_count=len(excluded_set),
        xref_evals=xref_evals,
        xref_admission_enabled=xref_admission_enabled,
        image_coverage=image_coverage,
        origin_held_back_entries=origin_held_back_entries,
        missing_p495_count=len(missing_p495_qids),
        language_rescued_count=len(language_rescued_qids),
        umbrella_entries=umbrella_entries,
        umbrella_held_back_count=umbrella_held_back_count,
        umbrella_cap_blocked=umbrella_cap_blocked,
        umbrella_base_total=umbrella_base_total,
        kept_original_umbrellas=kept_original_umbrellas,
        today=ref_today,
    )
    return final_rows, todo_rows, report, manual_dirty


def build_report(
    final_rows: Sequence[Dict[str, str]],
    todo_rows: Sequence[Dict[str, str]],
    held_back_counts: Counter,
    class_counts: Counter,
    source_counts: Counter,
    today: dt.date,
    classification_source_counts: Optional[Dict[str, Counter]] = None,
    title_fallback_counts: Optional[Counter] = None,
    unmapped_labels: Optional[Counter] = None,
    stage_timings: Optional[Sequence[Tuple[str, float]]] = None,
    mode_used: str = "full",
    mode_reason: str = "",
    run_changes: Optional[Dict[str, int]] = None,
    excluded_count: int = 0,
    xref_evals: Optional[Sequence[Dict[str, Any]]] = None,
    xref_admission_enabled: bool = False,
    image_coverage: Optional[Dict[str, Any]] = None,
    origin_held_back_entries: Optional[Sequence[Dict[str, str]]] = None,
    missing_p495_count: int = 0,
    language_rescued_count: int = 0,
    umbrella_entries: Optional[Sequence[Dict[str, Any]]] = None,
    umbrella_held_back_count: int = 0,
    umbrella_cap_blocked: bool = False,
    umbrella_base_total: int = 0,
    kept_original_umbrellas: Optional[Sequence[Dict[str, Any]]] = None,
) -> str:
    total = len(final_rows)
    adult_included = sum(
        1
        for r in final_rows
        if r.get("rating", "").strip().lower() == "rx"
        or r.get("rating", "").strip().lower().startswith("rx -")
        or any(
            g.lower() in ("hentai", "erotica")
            for g in parse_list_json(r.get("genres", "[]"))
        )
    )
    mode_line = f"{mode_used} ({mode_reason})" if mode_reason else mode_used
    changes = run_changes or {"changed": 0, "new": 0, "removed": 0, "unchanged": 0}
    lines: List[str] = [
        "# AniMend Wikidata Catalogue Report",
        "",
        f"- **Generated (UTC):** {today.isoformat()}",
        f"- **Mode used:** {mode_line}",
        f"- **Total titles:** {total}",
        f"- **Held back titles:** {len(todo_rows)}",
        f"- **Excluded titles (`{EXCLUDE_FILENAME}`):** {excluded_count}",
        f"- Adult titles included (tagged Rx - Hentai): {adult_included}",
        f"- **Wikidata (auto):** {source_counts.get('wikidata', 0)}",
        f"- **Wikidata (unchanged preserved):** {source_counts.get('unchanged_preserved', 0)}",
        f"- **Wikidata (with manual override):** {source_counts.get('wikidata_with_manual', 0)}",
        f"- **Manual (existing ID / QID-only / new):** "
        f"{source_counts.get('manual_existing_id', 0)} / "
        f"{source_counts.get('manual_qid_only', 0)} / "
        f"{source_counts.get('manual_new', 0)}",
        "",
        "## Run Changes",
        "",
        "| Metric | Count |",
        "| --- | ---: |",
        f"| Changed | {changes.get('changed', 0)} |",
        f"| New | {changes.get('new', 0)} |",
        f"| Removed | {changes.get('removed', 0)} |",
        f"| Unchanged | {changes.get('unchanged', 0)} |",
        f"| Status re-checked | {changes.get('status_rechecked', 0)} |",
        "",
        "## Held Back by Reason",
        "",
    ]

    if held_back_counts:
        lines.append("| Reason | Count |")
        lines.append("| --- | ---: |")
        for reason, count in sorted(held_back_counts.items(), key=lambda kv: (-kv[1], kv[0])):
            lines.append(f"| `{reason}` | {count} |")
    else:
        lines.append("None.")

    umbrella_list = list(umbrella_entries or ())
    kept_original_list = list(kept_original_umbrellas or ())
    umbrella_candidate_count = len(umbrella_list) + len(kept_original_list)
    umbrella_cap_status = (
        "blocked; no umbrella items held back"
        if umbrella_cap_blocked
        else "not exceeded"
    )
    lines.extend(
        [
            "",
            "## Held back: umbrella series",
            "",
            f"- **Candidates found:** {umbrella_candidate_count}",
            f"- **Held back:** {umbrella_held_back_count}",
            f"- **Kept as original series:** {len(kept_original_list)}",
            f"- **5% safety cap:** {umbrella_cap_status} "
            f"({len(umbrella_list)} would be held back of {umbrella_base_total} catalogue items)",
            "",
        ]
    )
    if umbrella_list:
        lines.extend(
            [
                "### Umbrellas meeting the first-season rule",
                "",
                "| QID | Title | Children in catalogue | First three child titles | Matched rule |",
                "| --- | --- | ---: | --- | --- |",
            ]
        )
        for entry in umbrella_list:
            first_child_titles = ", ".join(
                child.get("title", "") for child in entry.get("children", [])[:3]
            )
            lines.append(
                f"| `{entry.get('qid', '')}` | {_md_cell(str(entry.get('title', '')))} | "
                f"{len(entry.get('children', []))} | {_md_cell(first_child_titles)} | "
                f"{entry.get('match_rule', '')} |"
            )
    else:
        lines.append("None.")
    lines.extend(["", "### Kept as original series (first 20)", ""])
    if kept_original_list:
        lines.extend(
            [
                "| QID | Title | Children in catalogue |",
                "| --- | --- | ---: |",
            ]
        )
        for entry in kept_original_list[:20]:
            lines.append(
                f"| `{entry.get('qid', '')}` | {_md_cell(str(entry.get('title', '')))} | "
                f"{len(entry.get('children', []))} |"
            )
    else:
        lines.append("None.")

    lines.extend(
        [
            "",
            "## Classification Fill Sources",
            "",
            "Provenance counts for included Wikidata titles before any manual override.",
            "",
            "| Field | Own data | Source work | Magazine | Franchise | Still empty |",
            "| --- | ---: | ---: | ---: | ---: | ---: |",
        ]
    )
    src_map = classification_source_counts or {}
    for field_name in CLASSIFICATION_FIELDS:
        counts = src_map.get(field_name, Counter())
        lines.append(
            f"| `{field_name}` | "
            f"{counts.get('own', 0)} | "
            f"{counts.get('source_work', 0)} | "
            f"{counts.get('magazine', 0)} | "
            f"{counts.get('franchise', 0)} | "
            f"{counts.get('empty', 0)} |"
        )

    lines.extend(
        [
            "",
            "## Top 30 Unmapped Labels",
            "",
        ]
    )
    top_unmapped = (
        sorted(unmapped_labels.items(), key=lambda kv: (-kv[1], kv[0]))[:30]
        if unmapped_labels
        else []
    )
    if top_unmapped:
        lines.append("| Rank | Label | Count |")
        lines.append("| ---: | --- | ---: |")
        for idx, (label, count) in enumerate(top_unmapped, start=1):
            lines.append(f"| {idx} | `{label}` | {count} |")
    else:
        lines.append("None.")

    lines.extend(
        [
            "",
            "## Field Fill Rates",
            "",
            "| Field | Filled | Percentage |",
            "| --- | ---: | ---: |",
        ]
    )
    for col in OUTPUT_COLUMNS:
        if total == 0:
            filled = 0
            pct = 0.0
        else:
            if col in LIST_COLUMNS:
                filled = sum(1 for r in final_rows if r.get(col, "[]") not in ("", "[]"))
            else:
                filled = sum(1 for r in final_rows if r.get(col, "").strip() != "")
            pct = (filled / total) * 100.0
        lines.append(f"| `{col}` | {filled} | {pct:.1f}% |")

    lines.extend(
        [
            "",
            "## Items per Wikidata Class / Discovery Signal",
            "",
            "| Class / Property | Label | Items |",
            "| --- | --- | ---: |",
        ]
    )
    if class_counts:
        for key, count in sorted(class_counts.items(), key=lambda kv: (-kv[1], kv[0])):
            label = TARGET_CLASS_LABELS.get(key, "MyAnimeList anime ID (discovery only)")
            lines.append(f"| `{key}` | {label} | {count} |")
    else:
        lines.append("| *(none)* | - | 0 |")

    lines.extend(
        [
            "",
            "## Title Fallback Sources",
            "",
            "Fallback title resolution for Wikidata items missing both `en` and `mul` labels.",
            "",
            "| Source | Count |",
            "| --- | ---: |",
        ]
    )
    fb_counts = title_fallback_counts or Counter()
    for key, label in TITLE_FALLBACK_ORDER:
        lines.append(f"| {label} | {fb_counts.get(key, 0)} |")

    lines.extend(
        [
            "",
            "## Run Timing",
            "",
            "| Stage | Elapsed (s) |",
            "| --- | ---: |",
        ]
    )
    timings = list(stage_timings or ())
    if timings:
        total_elapsed = sum(elapsed for _, elapsed in timings)
        for stage_name, elapsed in timings:
            lines.append(f"| {stage_name} | {elapsed:.2f} |")
        lines.append(f"| **Total** | **{total_elapsed:.2f}** |")
    else:
        lines.append("| *(not recorded)* | 0.00 |")

    # Part L / L2: Cross-Reference Admission (always written).
    evals_list = list(xref_evals or ())
    xref_counts = Counter(str(ev.get("outcome", "")) for ev in evals_list)
    qualifying_count = sum(1 for ev in evals_list if ev.get("qualifies"))
    admitted_count = xref_counts.get("admitted", 0)
    included_via_csv_count = xref_counts.get("included_via_include_csv", 0)
    unclear_type_count = xref_counts.get("unclear_type", 0)
    lines.extend(
        [
            "",
            "## Cross-Reference Admission",
            "",
            f"- **Admission enabled:** `{xref_admission_enabled}`",
            f"- **Candidates evaluated:** {len(evals_list)}",
            f"- **Would-admit:** {qualifying_count}",
            f"- **Admitted:** {admitted_count}",
            f"- **Included via include.csv:** {included_via_csv_count}",
            f"- **Held back for unclear type:** {unclear_type_count}",
            f"- **Rejected by rule a (insufficient external IDs):** {xref_counts.get('rule_a', 0)}",
            f"- **Rejected by rule b (no qualifying class label / ID count):** {xref_counts.get('rule_b', 0)}",
            f"- **Rejected by rule c (excluded P31 class label):** {xref_counts.get('rule_c', 0)}",
            f"- **Excluded (`{EXCLUDE_FILENAME}`):** {excluded_count}",
            "",
        ]
    )
    if evals_list:
        lines.append("| QID | Title | IDs | Class labels | Rule |")
        lines.append("| --- | --- | --- | --- | --- |")
        for ev in evals_list:
            ext_ids = ev.get("external_ids", {}) or {}
            ids_str = ", ".join(f"{k}:{v}" for k, v in sorted(ext_ids.items())) or "*(none)*"
            labels_str = ", ".join(ev.get("class_labels", []) or ()) or "*(none)*"
            outcome = str(ev.get("outcome", ""))
            rule_cell = f"`{outcome}`"
            lines.append(
                f"| `{ev.get('qid', '')}` | {_md_cell(str(ev.get('title', '')))} | "
                f"{_md_cell(ids_str)} | {_md_cell(labels_str)} | {rule_cell} |"
            )
    else:
        lines.append("No `unrecognised_format` candidates evaluated.")

    # Part J: Image Coverage (report-only).
    img = image_coverage or {
        "property_counts": {pid: 0 for pid, _label in IMAGE_PROPERTIES},
        "licence_counts": {grp: 0 for grp in LICENCE_GROUPS},
        "acceptable_titles": 0,
        "examples": [],
    }
    prop_counts = img.get("property_counts", {}) or {}
    lic_counts = img.get("licence_counts", {}) or {}
    examples = list(img.get("examples", []) or ())[:IMAGE_COVERAGE_EXAMPLES_LIMIT]
    lines.extend(
        [
            "",
            "## Image Coverage",
            "",
            "Report-only coverage from Wikidata image statements and Wikimedia Commons extmetadata.",
            "",
            "| Property | Label | Titles |",
            "| --- | --- | ---: |",
        ]
    )
    for pid, label in IMAGE_PROPERTIES:
        lines.append(f"| `{pid}` | {label} | {prop_counts.get(pid, 0)} |")

    lines.extend(
        [
            "",
            "| Licence Group | Files |",
            "| --- | ---: |",
        ]
    )
    for grp in LICENCE_GROUPS:
        lines.append(f"| {grp} | {lic_counts.get(grp, 0)} |")

    lines.extend(
        [
            "",
            f"- **Titles with at least one image in an acceptable licence "
            f"(CC0/public domain, CC BY, CC BY-SA):** {img.get('acceptable_titles', 0)}",
            "",
        ]
    )
    if examples:
        lines.append("### Example Titles (up to 20)")
        lines.append("")
        lines.append("| QID | Title | File | Licence |")
        lines.append("| --- | --- | --- | --- |")
        for ex in examples:
            lines.append(
                f"| `{ex.get('qid', '')}` | {_md_cell(str(ex.get('title', '')))} | "
                f"{_md_cell(str(ex.get('filename', '')))} | "
                f"{_md_cell(str(ex.get('licence', 'unknown')))} |"
            )
    else:
        lines.append("No image examples found.")

    # Part Q: Country of origin (P495) + original language (P364) rule summary and table.
    origin_entries = list(origin_held_back_entries or ())
    origin_held_count = held_back_counts.get(ORIGIN_COUNTRY_HOLD_REASON, len(origin_entries))
    lines.extend(
        [
            "",
            "## Held back: not made in Japan, Korea or China (no Japanese, Chinese or Korean language)",
            "",
            f"- **Held back (`{ORIGIN_COUNTRY_HOLD_REASON}`):** {origin_held_count}",
            f"- **Titles with no P495 (stayed):** {missing_p495_count}",
            f"- **Kept by P364 language despite other P495 country (stayed):** {language_rescued_count}",
            "",
        ]
    )
    if origin_entries:
        lines.append("| QID | Title | Language labels | Country labels |")
        lines.append("| --- | --- | --- | --- |")
        for entry in origin_entries:
            lines.append(
                f"| `{entry.get('qid', '')}` | {_md_cell(str(entry.get('title', '')))} | "
                f"{_md_cell(str(entry.get('languages', '*(none)*')))} | "
                f"{_md_cell(str(entry.get('countries', '*(none)*')))} |"
            )
    else:
        lines.append("None.")

    lines.append("")
    return "\n".join(lines)


def atomic_write_text(path: Path, content: str) -> None:
    """Write UTF-8 text atomically via a temp file in the same directory."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
    )
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="") as f:
            f.write(content)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def atomic_write_csv(
    path: Path,
    columns: Sequence[str],
    rows: Sequence[Dict[str, str]],
    preserved_raw_by_id: Optional[Dict[int, str]] = None,
) -> None:
    """Write a CSV file with all fields quoted, atomically.

    When ``preserved_raw_by_id`` is provided (incremental mode), matching rows
    are written verbatim byte-for-byte from the previous catalogue file.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
    )
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, quoting=csv.QUOTE_ALL, lineterminator="\n")
            writer.writerow(columns)
            for row in rows:
                if preserved_raw_by_id is not None:
                    raw_id = row.get("anime_id", "").strip()
                    if raw_id:
                        try:
                            aid = int(raw_id)
                        except ValueError:
                            aid = -1
                        raw_line = preserved_raw_by_id.get(aid)
                        if raw_line is not None:
                            f.write(raw_line + "\n")
                            continue
                writer.writerow([row.get(col, "") for col in columns])
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def check_shrink_guard(prev_count: int, new_count: int, limit: float = SHRINK_LIMIT) -> None:
    """Abort if the catalogue would shrink by more than ``limit`` (default 5%)."""
    if prev_count <= 0:
        return
    shrink_ratio = (prev_count - new_count) / prev_count
    if shrink_ratio > limit:
        raise CollationError(
            f"Shrink guard triggered: catalogue would drop from {prev_count} to "
            f"{new_count} titles ({shrink_ratio * 100:.2f}% shrinkage > {limit * 100:.0f}% limit). "
            "No files were written."
        )


def run_collate(
    catalogue_dir: Path,
    *,
    sparql_fn: Optional[Callable[[str], Dict[str, Any]]] = None,
    commons_fn: Optional[Callable[[Sequence[str]], Dict[str, Dict[str, str]]]] = None,
    commons_sleep_fn: Callable[[float], None] = time.sleep,
    batch_size: int = BATCH_SIZE,
    today: Optional[dt.date] = None,
    mode: str = "auto",
    now_utc: Optional[dt.datetime] = None,
    script_fingerprint: Optional[str] = None,
) -> Dict[str, Any]:
    """Run full or incremental collation pipeline. Writes nothing unless all steps succeed."""
    if mode not in VALID_MODES:
        raise CollationError(
            f"Invalid mode {mode!r}; expected one of {', '.join(VALID_MODES)}."
        )

    catalogue_path = catalogue_dir / "animend_catalogue.csv"
    ids_path = catalogue_dir / "animend_ids.csv"
    todo_path = catalogue_dir / "todo.csv"
    manual_path = catalogue_dir / "manual.csv"
    exclude_path = catalogue_dir / EXCLUDE_FILENAME
    include_path = catalogue_dir / INCLUDE_FILENAME
    report_path = catalogue_dir / "report.md"
    state_path = catalogue_dir / STATE_FILENAME

    run_now_utc = (
        now_utc.astimezone(dt.timezone.utc)
        if now_utc and now_utc.tzinfo
        else (now_utc.replace(tzinfo=dt.timezone.utc) if now_utc else dt.datetime.now(dt.timezone.utc))
    )
    ref_today = today or run_now_utc.date()
    current_fingerprint = script_fingerprint or compute_script_fingerprint()

    # 1. Load and validate existing local files before fetching or writing.
    registry = load_id_registry(ids_path)
    manual_rows, created_starter_manual, manual_header = load_manual_csv(
        manual_path, registry
    )
    excluded_map, created_starter_exclude = load_exclude_csv(exclude_path)
    excluded_qids = set(excluded_map.keys())
    included_map = load_include_csv(include_path)
    included_qids = set(included_map.keys())
    prev_count = count_previous_catalogue_rows(catalogue_path)

    mode_used, mode_reason, prev_state, prev_rows, prev_raw, prev_todo = select_collation_mode(
        mode,
        catalogue_path=catalogue_path,
        ids_path=ids_path,
        todo_path=todo_path,
        state_path=state_path,
        current_fingerprint=current_fingerprint,
        now_utc=run_now_utc,
    )

    current_manual_qids = sorted({mr.wikidata_qid for mr in manual_rows if mr.wikidata_qid})

    # 2. Fetch everything from Wikidata before touching any file.
    active_sparql = sparql_fn or sparql
    stage_timings: List[Tuple[str, float]] = []
    discovered_qids, class_counts = discover_wikidata_qids(
        active_sparql, stage_timings=stage_timings
    )
    discovered_set = set(discovered_qids)

    unchanged_qids: Set[str] = set()
    carried_todo_rows: List[Dict[str, str]] = []
    if mode_used == "incremental" and prev_state is not None:
        cutoff = prev_state["last_run_dt"] - dt.timedelta(days=MODIFIED_OVERLAP_DAYS)
        t0 = time.monotonic()
        modified_dates = fetch_modified_dates(
            discovered_qids, active_sparql, batch_size=batch_size
        )
        stage_timings.append(("Date modified check", max(0.0, time.monotonic() - t0)))

        modified_qids = {
            qid for qid, mod_dt in modified_dates.items() if mod_dt > cutoff
        }
        umbrella_recheck_qids = set(prev_state.get("umbrella_qids", []))
        new_qids = {qid for qid in discovered_qids if qid not in registry.by_qid}
        manual_union_qids = set(prev_state["manual_qids"]) | set(current_manual_qids)
        todo_qids = set(prev_todo.keys())

        missing_from_prev_outputs = {
            qid
            for qid in discovered_qids
            if qid in registry.by_qid
            and registry.by_qid[qid].animend_id not in prev_rows
            and qid not in prev_todo
        }

        min_recheck_year = ref_today.year - 1
        status_recheck_qids: Set[str] = set()
        for qid in discovered_qids:
            entry = registry.by_qid.get(qid)
            if entry is None:
                continue
            prev_row = prev_rows.get(entry.animend_id)
            if prev_row is None:
                continue
            prev_status = prev_row.get("status", "").strip()
            if prev_status == "Not yet aired":
                status_recheck_qids.add(qid)
            elif prev_status == "":
                raw_year = prev_row.get("year", "").strip()
                try:
                    prev_year = int(raw_year)
                except ValueError:
                    prev_year = -1
                if prev_year >= min_recheck_year:
                    status_recheck_qids.add(qid)

        include_force_qids = {
            qid
            for qid in included_qids
            if qid not in excluded_qids
            and (
                qid not in registry.by_qid
                or registry.by_qid[qid].animend_id not in prev_rows
            )
        }
        changed_qids = (
            new_qids
            | modified_qids
            | manual_union_qids
            | todo_qids
            | umbrella_recheck_qids
            | missing_from_prev_outputs
            | status_recheck_qids
            | include_force_qids
        ) & discovered_set

        unchanged_qids = (discovered_set - changed_qids) - excluded_qids
        for t_qid in sorted(todo_qids & unchanged_qids, key=lambda q: int(q[1:])):
            carried_todo_rows.append(prev_todo[t_qid])

        fetch_targets = sorted(changed_qids, key=lambda q: int(q[1:]))
        items, enrichment = fetch_wikidata_details_for_qids(
            fetch_targets,
            active_sparql,
            batch_size=batch_size,
            stage_timings=stage_timings,
        )
    else:
        status_recheck_qids = set()
        items, enrichment = fetch_wikidata_details_for_qids(
            discovered_qids,
            active_sparql,
            batch_size=batch_size,
            stage_timings=stage_timings,
        )

    # 2b. Part L: evaluate held-back unrecognised_format items (report-only when flag is False).
    manual_by_qid_check = {mr.wikidata_qid: mr for mr in manual_rows if mr.wikidata_qid}
    unrecognised_candidates: List[Tuple[str, str]] = []
    for qid in sorted(items.keys(), key=lambda q: int(q[1:])):
        item = items[qid]
        manual = manual_by_qid_check.get(qid)
        resolved_title, _resolved_en_title, _title_source = resolve_title_and_english_title(item)
        effective_title = (
            manual.values.get("title", "").strip() if manual else ""
        ) or resolved_title
        effective_type = (
            manual.values.get("type", "").strip() if manual else ""
        ) or map_type(item.instance_of)
        if effective_title and effective_type not in VALID_TYPES:
            unrecognised_candidates.append((qid, effective_title))

    t_xref = time.monotonic()
    xref_evals, _resolved_xref_pids = fetch_xref_evaluations(
        unrecognised_candidates,
        items,
        active_sparql,
        excluded_qids=excluded_qids,
        batch_size=batch_size,
        admission_enabled=XREF_ADMISSION_ENABLED,
        included_qids=included_qids,
    )
    stage_timings.append(("Cross-reference check", max(0.0, time.monotonic() - t_xref)))

    # 3. Collate in memory (preliminary pass without image coverage, then attach Part J report).
    report_ctx: Dict[str, Any] = {}
    final_rows, todo_rows, _prelim_report_md, manual_dirty = collate(
        items,
        class_counts,
        registry,
        manual_rows,
        enrichment=enrichment,
        today=ref_today,
        stage_timings=stage_timings,
        prev_rows_by_id=prev_rows,
        unchanged_qids=unchanged_qids if mode_used == "incremental" else None,
        carried_todo_rows=carried_todo_rows if mode_used == "incremental" else None,
        mode_used=mode_used,
        mode_reason=mode_reason,
        status_rechecked_count=len(status_recheck_qids),
        excluded_qids=excluded_qids,
        xref_admission_enabled=XREF_ADMISSION_ENABLED,
        xref_evals=xref_evals,
        prev_missing_p495_qids=(
            set(prev_state["missing_p495_qids"])
            if mode_used == "incremental" and prev_state is not None
            else None
        ),
        prev_language_rescued_qids=(
            set(prev_state["language_rescued_qids"])
            if mode_used == "incremental" and prev_state is not None
            else None
        ),
        report_context_out=report_ctx,
    )

    # 3b. Part J: report-only image coverage for included items.
    t_img = time.monotonic()
    qid_by_id = {
        entry.animend_id: entry.wikidata_qid
        for entry in registry.entries
        if entry.wikidata_qid
    }
    included_qid_titles: List[Tuple[str, str]] = []
    for row in final_rows:
        try:
            aid_int = int(row.get("anime_id", ""))
        except ValueError:
            continue
        qid = qid_by_id.get(aid_int, "")
        if qid:
            included_qid_titles.append((qid, row.get("title", "")))

    active_commons_fn: Optional[Callable[[Sequence[str]], Dict[str, Dict[str, str]]]]
    if commons_fn is not None:
        active_commons_fn = commons_fn
    elif sparql_fn is None:
        active_commons_fn = lambda files: fetch_commons_image_info(
            files, sleep_fn=commons_sleep_fn
        )
    else:
        active_commons_fn = None

    image_coverage = collect_image_coverage(
        included_qid_titles,
        active_sparql,
        commons_fn=active_commons_fn,
        batch_size=batch_size,
    )
    img_elapsed = max(0.0, time.monotonic() - t_img)
    final_timings: List[Tuple[str, float]] = list(report_ctx["stage_timings"])
    final_timings.append(("Image coverage", img_elapsed))
    run_changes = report_ctx["run_changes"]

    report_md = build_report(
        final_rows=final_rows,
        todo_rows=todo_rows,
        held_back_counts=report_ctx["held_back_counts"],
        class_counts=class_counts,
        source_counts=report_ctx["source_counts"],
        classification_source_counts=report_ctx["classification_source_counts"],
        title_fallback_counts=report_ctx["title_fallback_counts"],
        unmapped_labels=report_ctx["unmapped_labels"],
        stage_timings=final_timings,
        mode_used=mode_used,
        mode_reason=mode_reason,
        run_changes=run_changes,
        excluded_count=len(excluded_qids),
        xref_evals=xref_evals,
        xref_admission_enabled=XREF_ADMISSION_ENABLED,
        image_coverage=image_coverage,
        origin_held_back_entries=report_ctx["origin_held_back_entries"],
        missing_p495_count=len(report_ctx["missing_p495_qids"]),
        language_rescued_count=len(report_ctx["language_rescued_qids"]),
        umbrella_entries=report_ctx["umbrella_entries"],
        umbrella_held_back_count=report_ctx["umbrella_held_back_count"],
        umbrella_cap_blocked=report_ctx["umbrella_cap_blocked"],
        umbrella_base_total=report_ctx["umbrella_base_total"],
        kept_original_umbrellas=report_ctx["kept_original_umbrellas"],
        today=ref_today,
    )

    # 4. Enforce shrink guard before writing anything.
    check_shrink_guard(prev_count, len(final_rows))

    # 5. Write outputs atomically.
    if created_starter_manual:
        atomic_write_csv(manual_path, MANUAL_COLUMNS, [])
    elif manual_dirty:
        atomic_write_csv(
            manual_path,
            manual_header,
            [mr.values for mr in manual_rows],
        )

    if created_starter_exclude:
        atomic_write_csv(exclude_path, EXCLUDE_COLUMNS, [])

    atomic_write_csv(
        ids_path,
        ID_REGISTRY_COLUMNS,
        [
            {
                "animend_id": str(e.animend_id),
                "code": e.code,
                "wikidata_qid": e.wikidata_qid,
            }
            for e in sorted(registry.entries, key=lambda x: x.animend_id)
        ],
    )

    preserved_raw_for_write: Optional[Dict[int, str]] = None
    if mode_used == "incremental" and unchanged_qids:
        preserved_raw_for_write = {
            registry.by_qid[qid].animend_id: prev_raw[registry.by_qid[qid].animend_id]
            for qid in unchanged_qids
            if qid in registry.by_qid and registry.by_qid[qid].animend_id in prev_raw
        }

    atomic_write_csv(
        catalogue_path,
        OUTPUT_COLUMNS,
        final_rows,
        preserved_raw_by_id=preserved_raw_for_write,
    )
    atomic_write_csv(todo_path, TODO_COLUMNS, todo_rows)
    atomic_write_text(report_path, report_md)

    now_iso = _format_utc_iso(run_now_utc)
    last_full_iso = (
        now_iso
        if mode_used == "full" or prev_state is None
        else prev_state["last_full_refresh_utc"]
    )
    state_payload = {
        "last_run_utc": now_iso,
        "last_full_refresh_utc": last_full_iso,
        "script_fingerprint": current_fingerprint,
        "manual_qids": current_manual_qids,
        "discovered_qid_count": len(discovered_qids),
        "missing_p495_qids": sorted(
            report_ctx["missing_p495_qids"], key=lambda q: int(q[1:])
        ),
        "language_rescued_qids": sorted(
            report_ctx["language_rescued_qids"], key=lambda q: int(q[1:])
        ),
        "umbrella_qids": sorted(
            {
                qid
                for qid, item in items.items()
                if len(set(item.parts)) >= 2
            },
            key=lambda q: int(q[1:]),
        ),
    }
    atomic_write_text(state_path, json.dumps(state_payload, indent=2) + "\n")

    xref_summary = {
        "candidates": len(xref_evals),
        "would_admit": sum(1 for ev in xref_evals if ev.get("qualifies")),
        "admitted": sum(1 for ev in xref_evals if ev.get("outcome") == "admitted"),
        "included_via_include_csv": sum(
            1 for ev in xref_evals if ev.get("outcome") == "included_via_include_csv"
        ),
        "rule_a": sum(1 for ev in xref_evals if ev.get("outcome") == "rule_a"),
        "rule_b": sum(1 for ev in xref_evals if ev.get("outcome") == "rule_b"),
        "rule_c": sum(1 for ev in xref_evals if ev.get("outcome") == "rule_c"),
        "unclear_type": sum(1 for ev in xref_evals if ev.get("outcome") == "unclear_type"),
        "excluded": len(excluded_qids),
    }

    return {
        "total": len(final_rows),
        "held_back": len(todo_rows),
        "previous_total": prev_count,
        "mode": mode_used,
        "mode_reason": mode_reason,
        "changed": run_changes["changed"],
        "new": run_changes["new"],
        "removed": run_changes["removed"],
        "unchanged": run_changes["unchanged"],
        "status_rechecked": len(status_recheck_qids),
        "excluded_count": len(excluded_qids),
        "xref_summary": xref_summary,
        "image_coverage": image_coverage,
        "report_path": str(report_path),
        "state_path": str(state_path),
    }


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="Collate AniMend's CC0 anime catalogue from Wikidata."
    )
    parser.add_argument(
        "--output-dir",
        default="catalogue",
        help="Directory for catalogue CSVs and report (default: catalogue)",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=BATCH_SIZE,
        help=f"QIDs per SPARQL detail batch (default: {BATCH_SIZE})",
    )
    parser.add_argument(
        "--mode",
        choices=VALID_MODES,
        default="auto",
        help="Collation mode: auto (default), incremental, or full",
    )
    args = parser.parse_args(argv)

    try:
        summary = run_collate(
            Path(args.output_dir),
            batch_size=max(1, args.batch_size),
            mode=args.mode,
        )
    except CollationError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(
        f"Collated {summary['total']} titles in {summary['mode']} mode "
        f"({summary['held_back']} held back; previous {summary['previous_total']}; "
        f"changed={summary['changed']} new={summary['new']} removed={summary['removed']} "
        f"unchanged={summary['unchanged']}). "
        f"Report: {summary['report_path']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
