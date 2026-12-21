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
import json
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

SPARQL_ENDPOINT = "https://query.wikidata.org/sparql"
DEFAULT_USER_AGENT = (
    "AniMendCatalogueCollator/1.0 "
    "(https://github.com/Realhalimhote/Animend-2.0; CC0 Wikidata collation)"
)

BATCH_SIZE = 200
FIRST_ANIMEND_ID = 1000001
SHRINK_LIMIT = 0.05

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
        "}"
    )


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


def _extract_qid(uri: str) -> str:
    if not uri:
        return ""
    part = uri.rsplit("/", 1)[-1].strip()
    return part if QID_RE.match(part) else ""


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


def fetch_wikidata_items(
    sparql_fn: Callable[[str], Dict[str, Any]],
    batch_size: int = BATCH_SIZE,
    stage_timings: Optional[List[Tuple[str, float]]] = None,
) -> Tuple[Dict[str, WikidataItem], Counter, EnrichmentData]:
    """Fetch all anime QIDs, details, title fallbacks, and enrichment before writing."""
    class_counts: Counter = Counter()
    discovered_qids: Set[str] = set()

    def _record_time(stage_name: str, started: float) -> None:
        if stage_timings is not None:
            stage_timings.append((stage_name, max(0.0, time.monotonic() - started)))

    # 1. Target instance-of classes.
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

    # 2. Items with property P4086 (discovery signal only; ID value not fetched).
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
    items: Dict[str, WikidataItem] = {qid: WikidataItem(qid=qid) for qid in sorted_qids}

    # 3. Fetch details in batches of 200 QIDs.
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
    _record_time("Item details", t0)

    # 4. Fetch fallback title sources only for items missing both en and mul labels.
    t0 = time.monotonic()
    fetch_title_fallback_data(items, sparql_fn, batch_size=batch_size)
    _record_time("Title fallback", t0)

    # 5. Fetch supplemental source-work, magazine, and franchise data.
    t0 = time.monotonic()
    enrichment = fetch_enrichment_data(items, sparql_fn, batch_size=batch_size)
    _record_time("Enrichment", t0)

    return items, class_counts, enrichment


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
) -> Tuple[List[Dict[str, str]], List[Dict[str, str]], str, bool]:
    """Assemble final catalogue rows, todo rows, report markdown, and manual_dirty."""
    collate_started = time.monotonic()
    ref_today = today or dt.datetime.now(dt.timezone.utc).date()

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
    todo_rows: List[Dict[str, str]] = []
    held_back_counts: Counter = Counter()

    source_counts: Counter = Counter()
    title_fallback_counts: Counter = Counter()
    unmapped_labels: Counter = Counter()
    classification_source_counts: Dict[str, Counter] = {
        field_name: Counter() for field_name in CLASSIFICATION_FIELDS
    }

    # Process Wikidata items deterministically.
    for qid in sorted(items.keys(), key=lambda q: int(q[1:])):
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

        if effective_row.get("type", "").strip() not in VALID_TYPES:
            reason = "unrecognised_format"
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
        source_counts["wikidata_with_manual" if manual else "wikidata"] += 1
        unmapped_labels.update(item_unmapped)
        for field_name in CLASSIFICATION_FIELDS:
            classification_source_counts[field_name][class_sources[field_name]] += 1

    # Handle manual rows whose wikidata_qid was not returned by discovery.
    for qid, manual in manual_by_qid.items():
        if qid in included_qids:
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

    # Rank titles by sitelink count descending (1 = most pages).
    ranked_candidates = [
        (idx, row, sitelinks)
        for idx, (row, sitelinks, _qid) in enumerate(included)
        if sitelinks is not None
    ]
    ranked_candidates.sort(
        key=lambda tup: (-tup[2], tup[1].get("title", "").lower(), int(tup[1]["anime_id"]))
    )
    popularity_by_idx: Dict[int, str] = {
        idx: str(rank_pos)
        for rank_pos, (idx, _row, _sl) in enumerate(ranked_candidates, start=1)
    }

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

    final_rows: List[Dict[str, str]] = []
    for idx, (row, _sitelinks, _qid) in enumerate(included):
        aid_int = int(row["anime_id"])
        if aid_int not in manual_pop_override_ids and idx in popularity_by_idx:
            row["popularity"] = popularity_by_idx[idx]
        final_rows.append({col: row.get(col, "") for col in OUTPUT_COLUMNS})

    final_rows.sort(key=lambda r: int(r["anime_id"]))

    todo_rows.sort(
        key=lambda r: (-int(r.get("wiki_pages") or "0"), r.get("wikidata_qid", ""))
    )

    combined_timings: List[Tuple[str, float]] = list(stage_timings or ())
    combined_timings.append(("Collate & report", max(0.0, time.monotonic() - collate_started)))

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
    lines: List[str] = [
        "# AniMend Wikidata Catalogue Report",
        "",
        f"- **Generated (UTC):** {today.isoformat()}",
        f"- **Total titles:** {total}",
        f"- **Held back titles:** {len(todo_rows)}",
        f"- Adult titles included (tagged Rx - Hentai): {adult_included}",
        f"- **Wikidata (auto):** {source_counts.get('wikidata', 0)}",
        f"- **Wikidata (with manual override):** {source_counts.get('wikidata_with_manual', 0)}",
        f"- **Manual (existing ID / QID-only / new):** "
        f"{source_counts.get('manual_existing_id', 0)} / "
        f"{source_counts.get('manual_qid_only', 0)} / "
        f"{source_counts.get('manual_new', 0)}",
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
    path: Path, columns: Sequence[str], rows: Sequence[Dict[str, str]]
) -> None:
    """Write a CSV file with all fields quoted, atomically."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
    )
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, quoting=csv.QUOTE_ALL, lineterminator="\n")
            writer.writerow(columns)
            for row in rows:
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
    batch_size: int = BATCH_SIZE,
    today: Optional[dt.date] = None,
) -> Dict[str, Any]:
    """Run full collation pipeline. Writes nothing unless all steps succeed."""
    catalogue_path = catalogue_dir / "animend_catalogue.csv"
    ids_path = catalogue_dir / "animend_ids.csv"
    todo_path = catalogue_dir / "todo.csv"
    manual_path = catalogue_dir / "manual.csv"
    report_path = catalogue_dir / "report.md"

    # 1. Load and validate existing local files before fetching or writing.
    registry = load_id_registry(ids_path)
    manual_rows, created_starter_manual, manual_header = load_manual_csv(
        manual_path, registry
    )
    prev_count = count_previous_catalogue_rows(catalogue_path)

    # 2. Fetch everything from Wikidata before touching any file.
    active_sparql = sparql_fn or sparql
    stage_timings: List[Tuple[str, float]] = []
    items, class_counts, enrichment = fetch_wikidata_items(
        active_sparql,
        batch_size=batch_size,
        stage_timings=stage_timings,
    )

    # 3. Collate in memory.
    final_rows, todo_rows, report_md, manual_dirty = collate(
        items,
        class_counts,
        registry,
        manual_rows,
        enrichment=enrichment,
        today=today,
        stage_timings=stage_timings,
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
    atomic_write_csv(catalogue_path, OUTPUT_COLUMNS, final_rows)
    atomic_write_csv(todo_path, TODO_COLUMNS, todo_rows)
    atomic_write_text(report_path, report_md)

    return {
        "total": len(final_rows),
        "held_back": len(todo_rows),
        "previous_total": prev_count,
        "report_path": str(report_path),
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
    args = parser.parse_args(argv)

    try:
        summary = run_collate(
            Path(args.output_dir),
            batch_size=max(1, args.batch_size),
        )
    except CollationError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(
        f"Collated {summary['total']} titles "
        f"({summary['held_back']} held back; previous {summary['previous_total']}). "
        f"Report: {summary['report_path']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
