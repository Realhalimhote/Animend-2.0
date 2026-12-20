#!/usr/bin/env python3
"""
AniMend cedya77/anime-offline-database Acquisition, Normalization, and
Initial CSV Reconciliation Module.

Connects AniMend's incremental catalogue publisher to:
https://github.com/cedya77/anime-offline-database

Zero third-party dependencies (Python 3.9+ standard library only).
"""

from __future__ import annotations

import csv
import hashlib
import json
import math
import os
import re
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Dict, Iterable, List, Optional, Sequence, Set, Tuple

import catalog_publisher as pub


CEDYA77_OWNER = "cedya77"
CEDYA77_REPO = "anime-offline-database"
CEDYA77_RELEASES_API_URL = (
    f"https://api.github.com/repos/{CEDYA77_OWNER}/{CEDYA77_REPO}/releases/tags/latest"
)
CEDYA77_ASSET_NAME = "anime-offline-database.jsonl"
CEDYA77_LATEST_JSONL_URL = (
    f"https://github.com/{CEDYA77_OWNER}/{CEDYA77_REPO}/releases/download/latest/{CEDYA77_ASSET_NAME}"
)
CEDYA77_EXPECTED_REPOSITORY = f"https://github.com/{CEDYA77_OWNER}/{CEDYA77_REPO}"
DEFAULT_BASELINE_CSV_PATH = Path("app/src/main/assets/anime_full_dataset.csv")
MAX_CEDYA77_JSONL_BYTES = 256 * 1024 * 1024  # 256 MiB hard safety cap (~61 MiB expected)

MAL_URL_RE = re.compile(
    r"(?:^|://)(?:www\.)?myanimelist\.net/anime/(\d+)(?:$|[/?#])",
    re.IGNORECASE,
)
SCHEMA_TAG_RE = re.compile(r"/refs/tags/([^/]+)/schemas/", re.IGNORECASE)
ISO_DATE_RE = re.compile(r"^(\d{4})-(\d{2})-(\d{2})$")

CEDYA77_ALLOWED_TYPES = frozenset({"TV", "MOVIE", "OVA", "ONA", "SPECIAL", "UNKNOWN"})
CEDYA77_ALLOWED_STATUSES = frozenset({"FINISHED", "ONGOING", "UPCOMING", "UNKNOWN"})
CEDYA77_ALLOWED_SEASONS = frozenset({"SPRING", "SUMMER", "FALL", "WINTER", "UNDEFINED"})

CEDYA77_TYPE_MAP: Dict[str, str] = {
    "TV": "TV",
    "MOVIE": "Movie",
    "OVA": "OVA",
    "ONA": "ONA",
    "SPECIAL": "Special",
}

CEDYA77_STATUS_MAP: Dict[str, Optional[str]] = {
    "FINISHED": "Finished Airing",
    "ONGOING": "Currently Airing",
    "UPCOMING": "Not yet aired",
    "UNKNOWN": None,
}

CEDYA77_SEASON_MAP: Dict[str, Optional[str]] = {
    "SPRING": "Spring",
    "SUMMER": "Summer",
    "FALL": "Fall",
    "WINTER": "Winter",
    "UNDEFINED": None,
}

# In cedya77/manami-project schema, MAL `Music`, `PV`, and `CM` entries are labeled `SPECIAL`.
# Differentiate true Special anime from Music Videos / CMs / PVs via explicit tag markers.
SPECIAL_EXCLUDED_SCOPE_TAGS = frozenset(
    {
        "music",
        "music video",
        "pv",
        "cm",
        "commercial",
        "commercials",
        "promotional",
        "promo",
        "advertisement",
        "advertising",
    }
)
ANY_TYPE_EXCLUDED_SCOPE_TAGS = frozenset({"pv", "cm", "commercial", "commercials"})

# Canonical AniMend / MAL Genre & Demographic mappings (matches DiscoverQueryBuilder & explicit filter)
CANONICAL_GENRES: Dict[str, str] = {
    "action": "Action",
    "adventure": "Adventure",
    "avant garde": "Avant Garde",
    "avant-garde": "Avant Garde",
    "award winning": "Award Winning",
    "award-winning": "Award Winning",
    "boys love": "Boys Love",
    "boys-love": "Boys Love",
    "comedy": "Comedy",
    "drama": "Drama",
    "ecchi": "Ecchi",
    "erotica": "Erotica",
    "fantasy": "Fantasy",
    "girls love": "Girls Love",
    "girls-love": "Girls Love",
    "gourmet": "Gourmet",
    "hentai": "Hentai",
    "horror": "Horror",
    "mystery": "Mystery",
    "romance": "Romance",
    "sci-fi": "Sci-Fi",
    "sci fi": "Sci-Fi",
    "science fiction": "Sci-Fi",
    "science-fiction": "Sci-Fi",
    "slice of life": "Slice of Life",
    "slice-of-life": "Slice of Life",
    "sports": "Sports",
    "supernatural": "Supernatural",
    "suspense": "Suspense",
}

CANONICAL_DEMOGRAPHICS: Dict[str, str] = {
    "josei": "Josei",
    "kids": "Kids",
    "seinen": "Seinen",
    "shoujo": "Shoujo",
    "shounen": "Shounen",
}

CANONICAL_THEMES: Dict[str, str] = {
    "adult cast": "Adult Cast",
    "anthropomorphic": "Anthropomorphic",
    "anthropomorphism": "Anthropomorphic",
    "cgdct": "CGDCT",
    "childcare": "Childcare",
    "combat sports": "Combat Sports",
    "combat sport": "Combat Sports",
    "crossdressing": "Crossdressing",
    "delinquents": "Delinquents",
    "detective": "Detective",
    "educational": "Educational",
    "gag humor": "Gag Humor",
    "gore": "Gore",
    "harem": "Harem",
    "high stakes game": "High Stakes Game",
    "historical": "Historical",
    "idols (female)": "Idols (Female)",
    "idols (male)": "Idols (Male)",
    "isekai": "Isekai",
    "iyashikei": "Iyashikei",
    "love polygon": "Love Polygon",
    "love status quo": "Love Status Quo",
    "magical sex shift": "Magical Sex Shift",
    "mahou shoujo": "Mahou Shoujo",
    "martial arts": "Martial Arts",
    "mecha": "Mecha",
    "medical": "Medical",
    "military": "Military",
    "music": "Music",
    "mythology": "Mythology",
    "organized crime": "Organized Crime",
    "otaku culture": "Otaku Culture",
    "parody": "Parody",
    "performing arts": "Performing Arts",
    "pets": "Pets",
    "psychological": "Psychological",
    "racing": "Racing",
    "reincarnation": "Reincarnation",
    "reverse harem": "Reverse Harem",
    "romantic subtext": "Romantic Subtext",
    "samurai": "Samurai",
    "school": "School",
    "school life": "School",
    "showbiz": "Showbiz",
    "space": "Space",
    "strategy game": "Strategy Game",
    "super power": "Super Power",
    "superpower": "Super Power",
    "survival": "Survival",
    "team sports": "Team Sports",
    "time travel": "Time Travel",
    "urban fantasy": "Urban Fantasy",
    "vampire": "Vampire",
    "video game": "Video Game",
    "villainess": "Villainess",
    "visual arts": "Visual Arts",
    "workplace": "Workplace",
}

STATUS_FORWARD_PROGRESSION: Dict[Optional[str], Set[Optional[str]]] = {
    "Not yet aired": {"Currently Airing", "Finished Airing"},
    "Currently Airing": {"Finished Airing"},
    None: {"Not yet aired", "Currently Airing", "Finished Airing"},
}


def _parse_flex_int(raw: Optional[str]) -> Optional[int]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return None
    try:
        return int(trimmed)
    except ValueError:
        try:
            fval = float(trimmed)
            return int(fval) if math.isfinite(fval) else None
        except ValueError:
            return None


def _parse_csv_list_field(raw: Optional[str]) -> List[str]:
    """Exact Python mirror of `AnimeCsvParser.parseListField`."""
    trimmed = (raw or "").strip()
    if not trimmed or trimmed == "[]":
        return []
    if not (trimmed.startswith("[") and trimmed.endswith("]")):
        return list(dict.fromkeys(tok.strip() for tok in trimmed.split(",") if tok.strip()))
    inner = trimmed[1:-1]
    result: List[str] = []
    seen: Set[str] = set()
    cur: List[str] = []
    in_quotes = False
    quote_char = '"'
    i = 0
    n = len(inner)
    while i < n:
        ch = inner[i]
        if in_quotes:
            if ch == "\\" and i + 1 < n:
                cur.append(inner[i + 1])
                i += 2
                continue
            if ch == quote_char:
                if i + 1 < n and inner[i + 1] == quote_char:
                    cur.append(quote_char)
                    i += 2
                    continue
                in_quotes = False
            else:
                cur.append(ch)
        else:
            if ch in ('"', "'"):
                in_quotes = True
                quote_char = ch
            elif ch == ",":
                tok = "".join(cur).strip()
                if tok and tok not in seen:
                    seen.add(tok)
                    result.append(tok)
                cur.clear()
            else:
                cur.append(ch)
        i += 1
    tail = "".join(cur).strip()
    if tail and tail not in seen:
        seen.add(tail)
        result.append(tail)
    return result


def _clean_csv_opt_str(raw: Optional[str]) -> Optional[str]:
    trimmed = (raw or "").strip()
    return trimmed if trimmed else None


def _parse_csv_opt_score(raw: Optional[str]) -> Optional[float]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return None
    try:
        fval = float(trimmed)
    except ValueError:
        return None
    if not math.isfinite(fval) or fval < 0.0 or fval > 10.0:
        return None
    return fval


def load_csv_baseline_entries(
    csv_path: Path,
    metadata_updated_at_ms: int = 0,
) -> Dict[str, Any]:
    """
    Parses AniMend's bundled CSV (`app/src/main/assets/anime_full_dataset.csv`)
    matching `AnimeCsvParser.parseStream` semantics identically.
    """
    if not csv_path.is_file():
        raise pub.CatalogPublisherError(f"Bundled baseline CSV not found: {csv_path}")

    entries_by_id: Dict[int, Dict[str, Any]] = {}
    skipped_malformed = 0

    with csv_path.open("r", encoding="utf-8", errors="replace", newline="") as handle:
        reader = csv.reader(handle)
        try:
            header = next(reader)
        except StopIteration as exc:
            raise pub.CatalogPublisherError(f"CSV file '{csv_path}' is empty.") from exc

        col_idx = {name.strip().lstrip("\ufeff"): idx for idx, name in enumerate(header)}
        if "anime_id" not in col_idx or "title" not in col_idx:
            raise pub.CatalogPublisherError(
                f"CSV file '{csv_path}' missing required 'anime_id' or 'title' columns."
            )
        expected_cols = len(header)

        def get(row: Sequence[str], key: str) -> Optional[str]:
            idx = col_idx.get(key)
            return row[idx] if idx is not None and idx < len(row) else None

        for row in reader:
            if len(row) != expected_cols:
                skipped_malformed += 1
                continue
            anime_id = _parse_flex_int(get(row, "anime_id"))
            if anime_id is None or anime_id <= 0:
                skipped_malformed += 1
                continue
            title = (get(row, "title") or "").strip()
            if not title:
                skipped_malformed += 1
                continue

            raw_year = _parse_flex_int(get(row, "year"))
            year = raw_year if (raw_year is not None and 1900 <= raw_year <= 2100) else None
            raw_season = _clean_csv_opt_str(get(row, "season"))
            season = (
                raw_season[0].upper() + raw_season[1:]
                if raw_season
                else None
            )
            raw_episodes = _parse_flex_int(get(row, "episodes"))
            episodes = raw_episodes if (raw_episodes is not None and raw_episodes >= 0) else None
            raw_rank = _parse_flex_int(get(row, "rank"))
            rank = raw_rank if (raw_rank is not None and raw_rank >= 1) else None

            def _non_neg(key: str) -> Optional[int]:
                v = _parse_flex_int(get(row, key))
                return v if (v is not None and v >= 0) else None

            record = {
                "animeId": anime_id,
                "title": title,
                "englishTitle": _clean_csv_opt_str(get(row, "english_title")),
                "japaneseTitle": _clean_csv_opt_str(get(row, "japanese_title")),
                "synopsis": _clean_csv_opt_str(get(row, "synopsis")),
                "type": _clean_csv_opt_str(get(row, "type")),
                "source": _clean_csv_opt_str(get(row, "source")),
                "episodes": episodes,
                "status": _clean_csv_opt_str(get(row, "status")),
                "duration": _clean_csv_opt_str(get(row, "duration")),
                "rating": _clean_csv_opt_str(get(row, "rating")),
                "year": year,
                "season": season,
                "score": _parse_csv_opt_score(get(row, "score")),
                "scoredBy": _non_neg("scored_by"),
                "members": _non_neg("members"),
                "favorites": _non_neg("favorites"),
                "rank": rank,
                "popularity": _non_neg("popularity"),
                "genres": _parse_csv_list_field(get(row, "genres")),
                "themes": _parse_csv_list_field(get(row, "themes")),
                "demographics": _parse_csv_list_field(get(row, "demographics")),
                "studios": _parse_csv_list_field(get(row, "studios")),
                "coverUrl": None,
                "franchiseId": None,
                "installmentOrder": None,
                "isActive": True,
                "supersededByAnimeId": None,
                "metadataSource": "animend-bundled-csv",
                "metadataUpdatedAt": metadata_updated_at_ms,
            }
            entries_by_id[anime_id] = record

    return {
        "entriesById": entries_by_id,
        "validCount": len(entries_by_id),
        "skippedMalformedCount": skipped_malformed,
    }


def _date_str_to_epoch_ms(date_str: str) -> int:
    m = ISO_DATE_RE.match(date_str.strip())
    if not m:
        raise pub.CatalogPublisherError(f"cedya77 metadata 'lastUpdate' is not YYYY-MM-DD: '{date_str}'.")
    dt = datetime(int(m.group(1)), int(m.group(2)), int(m.group(3)), tzinfo=timezone.utc)
    return int(dt.timestamp() * 1000)


def validate_cedya77_metadata(raw_meta: Any) -> Dict[str, Any]:
    if not isinstance(raw_meta, dict):
        raise pub.CatalogPublisherError("cedya77 JSONL line 1 metadata must be a JSON object.")
    repo = str(raw_meta.get("repository") or "").strip()
    if repo != CEDYA77_EXPECTED_REPOSITORY:
        raise pub.CatalogPublisherError(
            f"Unexpected cedya77 repository in JSONL header: '{repo}' (expected '{CEDYA77_EXPECTED_REPOSITORY}')."
        )
    last_update = str(raw_meta.get("lastUpdate") or "").strip()
    if not ISO_DATE_RE.match(last_update):
        raise pub.CatalogPublisherError(
            f"Invalid or missing 'lastUpdate' in cedya77 metadata: '{last_update}'."
        )
    lic = raw_meta.get("license")
    if not isinstance(lic, dict) or not str(lic.get("name") or "").strip() or not str(lic.get("url") or "").strip():
        raise pub.CatalogPublisherError("cedya77 metadata missing required 'license.name' or 'license.url'.")

    schema_url = str(raw_meta.get("$schema") or "").strip()
    schema_tag = None
    if schema_url:
        m = SCHEMA_TAG_RE.search(schema_url)
        if m:
            schema_tag = m.group(1)

    return {
        "schemaUrl": schema_url or None,
        "schemaTag": schema_tag,
        "lastUpdate": last_update,
        "lastUpdateEpochMs": _date_str_to_epoch_ms(last_update),
        "repository": repo,
        "licenseName": str(lic["name"]).strip(),
        "licenseUrl": str(lic["url"]).strip(),
    }


def validate_cedya77_entry(raw: Any, line_num: int) -> None:
    """Validates a JSONL entry against `schemas/anime-offline-database.jsonl.schema.json`."""
    if not isinstance(raw, dict):
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: entry must be a JSON object.")
    required = (
        "sources",
        "title",
        "type",
        "episodes",
        "status",
        "animeSeason",
        "picture",
        "thumbnail",
        "synonyms",
        "studios",
        "producers",
        "relatedAnime",
        "tags",
    )
    missing_fields = [f for f in required if f not in raw]
    if missing_fields:
        raise pub.CatalogPublisherError(
            f"cedya77 line {line_num}: missing required schema fields {missing_fields}."
        )

    if not isinstance(raw["sources"], list) or not all(isinstance(s, str) and s.strip() for s in raw["sources"]):
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: 'sources' must be an array of URIs.")
    if not isinstance(raw["title"], str) or not raw["title"].strip():
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: 'title' must be a non-blank string.")
    if raw["type"] not in CEDYA77_ALLOWED_TYPES:
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: unsupported type '{raw['type']}'.")
    episodes = raw["episodes"]
    if isinstance(episodes, bool) or not isinstance(episodes, (int, float)) or int(episodes) != episodes or episodes < 0:
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: invalid 'episodes'={episodes!r}.")
    if raw["status"] not in CEDYA77_ALLOWED_STATUSES:
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: unsupported status '{raw['status']}'.")

    season_obj = raw["animeSeason"]
    if not isinstance(season_obj, dict) or season_obj.get("season") not in CEDYA77_ALLOWED_SEASONS:
        raise pub.CatalogPublisherError(f"cedya77 line {line_num}: invalid 'animeSeason' object.")
    if "year" in season_obj and season_obj["year"] is not None:
        yr = season_obj["year"]
        if isinstance(yr, bool) or not isinstance(yr, (int, float)) or yr < 1907 or yr > 2100:
            raise pub.CatalogPublisherError(f"cedya77 line {line_num}: invalid 'animeSeason.year'={yr!r}.")

    for list_field in ("synonyms", "studios", "producers", "relatedAnime", "tags"):
        val = raw[list_field]
        if not isinstance(val, list) or not all(isinstance(x, str) for x in val):
            raise pub.CatalogPublisherError(f"cedya77 line {line_num}: '{list_field}' must be array of strings.")

    if "duration" in raw and raw["duration"] is not None:
        dur = raw["duration"]
        if (
            not isinstance(dur, dict)
            or dur.get("unit") != "SECONDS"
            or isinstance(dur.get("value"), bool)
            or not isinstance(dur.get("value"), (int, float))
            or dur["value"] < 1
        ):
            raise pub.CatalogPublisherError(f"cedya77 line {line_num}: invalid 'duration' object.")

    if "score" in raw and raw["score"] is not None:
        sc = raw["score"]
        if not isinstance(sc, dict):
            raise pub.CatalogPublisherError(f"cedya77 line {line_num}: 'score' must be an object.")
        for k in ("arithmeticGeometricMean", "arithmeticMean", "median"):
            if k in sc and sc[k] is not None:
                v = sc[k]
                if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(float(v)):
                    raise pub.CatalogPublisherError(f"cedya77 line {line_num}: invalid 'score.{k}'={v!r}.")


def extract_mal_ids(sources: Sequence[str]) -> List[int]:
    ids: List[int] = []
    seen: Set[int] = set()
    for src in sources:
        m = MAL_URL_RE.search(src)
        if m:
            aid = int(m.group(1))
            if aid > 0 and aid not in seen:
                seen.add(aid)
                ids.append(aid)
    return ids


def classify_cedya77_scope(raw: Dict[str, Any]) -> Tuple[bool, Optional[str]]:
    upstream_type = str(raw["type"])
    if upstream_type == "UNKNOWN" or upstream_type not in CEDYA77_TYPE_MAP:
        return False, "unknown_type"
    lower_tags = {t.strip().lower() for t in raw.get("tags", []) if isinstance(t, str) and t.strip()}
    if lower_tags & ANY_TYPE_EXCLUDED_SCOPE_TAGS:
        return False, "non_anime_pv_or_cm"
    if upstream_type == "SPECIAL" and (lower_tags & SPECIAL_EXCLUDED_SCOPE_TAGS):
        return False, "non_anime_music_or_promo_special"
    return True, None


def _format_duration_from_seconds(seconds_val: float, episodes: Optional[int]) -> Optional[str]:
    if not math.isfinite(seconds_val) or seconds_val < 1:
        return None
    total_sec = int(round(seconds_val))
    if total_sec < 60:
        return f"{total_sec} sec"
    mins = max(1, int(round(total_sec / 60.0)))
    if mins >= 60:
        hrs = mins // 60
        rem = mins % 60
        base = f"{hrs} hr {rem} min" if rem else f"{hrs} hr"
    else:
        base = f"{mins} min"
    if episodes is not None and episodes > 1:
        return f"{base} per ep"
    return base


def _title_case_studio(name: str) -> str:
    clean = " ".join(name.strip().split())
    if not clean:
        return ""
    if clean != clean.lower():
        return clean
    return " ".join(part.capitalize() for part in clean.split(" "))


def normalize_cedya77_entry(
    anime_id: int,
    raw: Dict[str, Any],
    metadata_source: str,
    metadata_updated_at_ms: int,
) -> Dict[str, Any]:
    mapped_type = CEDYA77_TYPE_MAP[raw["type"]]
    mapped_status = CEDYA77_STATUS_MAP[raw["status"]]
    episodes_val = int(raw["episodes"])
    # cedya77 uses episodes=0 when unknown/ongoing episode count isn't finalized
    episodes: Optional[int] = episodes_val if episodes_val > 0 else None

    season_obj = raw["animeSeason"]
    mapped_season = CEDYA77_SEASON_MAP[season_obj["season"]]
    raw_year = season_obj.get("year")
    mapped_year: Optional[int] = (
        int(raw_year) if isinstance(raw_year, (int, float)) and 1900 <= int(raw_year) <= 2100 else None
    )

    duration_str: Optional[str] = None
    if isinstance(raw.get("duration"), dict) and raw["duration"].get("value") is not None:
        duration_str = _format_duration_from_seconds(float(raw["duration"]["value"]), episodes_val)

    score_val: Optional[float] = None
    if isinstance(raw.get("score"), dict):
        sc = raw["score"]
        picked = sc.get("arithmeticMean")
        if picked is None:
            picked = sc.get("median")
        if picked is None:
            picked = sc.get("arithmeticGeometricMean")
        if isinstance(picked, (int, float)) and math.isfinite(float(picked)):
            bounded = max(0.0, min(10.0, float(picked)))
            score_val = round(bounded, 2)

    genres: List[str] = []
    themes: List[str] = []
    demographics: List[str] = []
    seen_g: Set[str] = set()
    seen_t: Set[str] = set()
    seen_d: Set[str] = set()
    for tag in raw.get("tags", []):
        key = tag.strip().lower()
        if not key:
            continue
        if key in CANONICAL_GENRES:
            cg = CANONICAL_GENRES[key]
            if cg not in seen_g:
                seen_g.add(cg)
                genres.append(cg)
        elif key in CANONICAL_DEMOGRAPHICS:
            cd = CANONICAL_DEMOGRAPHICS[key]
            if cd not in seen_d:
                seen_d.add(cd)
                demographics.append(cd)
        elif key in CANONICAL_THEMES:
            ct = CANONICAL_THEMES[key]
            if ct not in seen_t:
                seen_t.add(ct)
                themes.append(ct)

    studios: List[str] = []
    seen_s: Set[str] = set()
    for st in raw.get("studios", []):
        formatted = _title_case_studio(st)
        if formatted and formatted not in seen_s:
            seen_s.add(formatted)
            studios.append(formatted)

    return pub.normalize_entry(
        {
            "animeId": anime_id,
            "title": raw["title"].strip(),
            "englishTitle": None,
            "japaneseTitle": None,
            "synopsis": None,
            "type": mapped_type,
            "source": None,
            "episodes": episodes,
            "status": mapped_status,
            "duration": duration_str,
            "rating": None,
            "year": mapped_year,
            "season": mapped_season,
            "score": score_val,
            "scoredBy": None,
            "members": None,
            "favorites": None,
            "rank": None,
            "popularity": None,
            "genres": genres,
            "themes": themes,
            "demographics": demographics,
            "studios": studios,
            # Artwork URLs in cedya77 point to upstream CDNs whose rights are NOT ODbL-cleared;
            # keep coverUrl null so AniMend resolves posters cleanly on-device via AniList/Jikan.
            "coverUrl": None,
            "franchiseId": None,
            "installmentOrder": None,
            "isActive": True,
            "supersededByAnimeId": None,
            "metadataSource": metadata_source,
            "metadataUpdatedAt": metadata_updated_at_ms,
        },
        label=f"cedya77.anime[{anime_id}]",
    )


def parse_cedya77_jsonl(
    jsonl_path: Path,
    strict_entries: bool = True,
) -> Dict[str, Any]:
    """
    Streams and validates a `cedya77/anime-offline-database` JSONL file.

    Fails closed if line-0 metadata violates schema expectations or if structural
    schema drift occurs (`strict_entries=True`).
    """
    if not jsonl_path.is_file():
        raise pub.CatalogPublisherError(f"cedya77 JSONL file not found: {jsonl_path}")

    file_sha = pub.sha256_hex_bytes(jsonl_path.read_bytes()) if jsonl_path.stat().st_size <= 10 * 1024 * 1024 else _sha256_file(jsonl_path)

    with jsonl_path.open("r", encoding="utf-8") as handle:
        first_line = handle.readline()
        if not first_line.strip():
            raise pub.CatalogPublisherError(f"cedya77 JSONL file '{jsonl_path}' has an empty header line.")
        try:
            raw_meta = json.loads(first_line)
        except json.JSONDecodeError as exc:
            raise pub.CatalogPublisherError(f"Malformed cedya77 metadata JSON in '{jsonl_path}': {exc}") from exc
        meta = validate_cedya77_metadata(raw_meta)

        rev = meta["schemaTag"] or meta["lastUpdate"]
        metadata_source = f"cedya77/anime-offline-database@{rev}"
        meta_ts = meta["lastUpdateEpochMs"]

        total_lines = 0
        valid_schema_count = 0
        invalid_records: List[Dict[str, Any]] = []
        no_mal_count = 0
        multi_mal_records: List[Dict[str, Any]] = []
        duplicate_mal_records: List[Dict[str, Any]] = []
        excluded_by_scope: Dict[str, int] = {
            "unknown_type": 0,
            "non_anime_music_or_promo_special": 0,
            "non_anime_pv_or_cm": 0,
        }
        all_mal_raw_by_id: Dict[int, Dict[str, Any]] = {}
        eligible_entries_by_id: Dict[int, Dict[str, Any]] = {}
        seen_mal_ids: Set[int] = set()

        for line_num, raw_line in enumerate(handle, start=2):
            stripped = raw_line.strip()
            if not stripped:
                continue
            total_lines += 1
            try:
                obj = json.loads(stripped)
                validate_cedya77_entry(obj, line_num)
            except (json.JSONDecodeError, pub.CatalogPublisherError) as exc:
                if strict_entries:
                    raise pub.CatalogPublisherError(f"cedya77 schema error at line {line_num}: {exc}") from exc
                invalid_records.append({"line": line_num, "error": str(exc)})
                continue

            valid_schema_count += 1
            mal_ids = extract_mal_ids(obj["sources"])
            if not mal_ids:
                no_mal_count += 1
                continue
            if len(mal_ids) > 1:
                multi_mal_records.append({"title": obj["title"], "malIds": mal_ids, "type": obj["type"]})
                continue

            anime_id = mal_ids[0]
            if anime_id in seen_mal_ids:
                duplicate_mal_records.append({"animeId": anime_id, "title": obj["title"], "type": obj["type"]})
                continue
            seen_mal_ids.add(anime_id)

            is_eligible, excl_reason = classify_cedya77_scope(obj)

            raw_status = CEDYA77_STATUS_MAP[obj["status"]]
            all_mal_raw_by_id[anime_id] = {
                "animeId": anime_id,
                "title": obj["title"].strip(),
                "rawType": obj["type"],
                "mappedType": CEDYA77_TYPE_MAP.get(obj["type"]),
                "rawStatus": obj["status"],
                "mappedStatus": raw_status,
                "episodes": int(obj["episodes"]) if int(obj["episodes"]) > 0 else None,
                "year": (
                    int(obj["animeSeason"]["year"])
                    if isinstance(obj["animeSeason"].get("year"), (int, float))
                    and 1900 <= int(obj["animeSeason"]["year"]) <= 2100
                    else None
                ),
                "season": CEDYA77_SEASON_MAP[obj["animeSeason"]["season"]],
                "exclusionReason": excl_reason,
            }

            if not is_eligible:
                if excl_reason is not None:
                    excluded_by_scope[excl_reason] = excluded_by_scope.get(excl_reason, 0) + 1
                continue

            eligible_entries_by_id[anime_id] = normalize_cedya77_entry(
                anime_id=anime_id,
                raw=obj,
                metadata_source=metadata_source,
                metadata_updated_at_ms=meta_ts,
            )

    if total_lines == 0:
        raise pub.CatalogPublisherError(f"cedya77 JSONL '{jsonl_path}' contains zero anime entries.")

    return {
        "metadata": meta,
        "revision": rev,
        "fileSha256": file_sha,
        "totalEntries": total_lines,
        "validSchemaEntries": valid_schema_count,
        "invalidSchemaEntries": invalid_records,
        "noMalIdCount": no_mal_count,
        "multiMalRecords": multi_mal_records,
        "duplicateMalRecords": duplicate_mal_records,
        "excludedByScope": excluded_by_scope,
        "excludedTotal": sum(excluded_by_scope.values()),
        "allSingleMalSummaryById": all_mal_raw_by_id,
        "eligibleEntriesById": eligible_entries_by_id,
    }


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest().lower()


def reconcile_csv_and_cedya77(
    csv_path: Path,
    jsonl_path: Path,
    target_sequence: int = 1,
    strict_upstream: bool = True,
) -> Dict[str, Any]:
    """
    Reconciles bundled `anime_full_dataset.csv` with `cedya77/anime-offline-database`:
    - Preserves all valid CSV entries untouched (never deletes CSV-only items, never blindly overwrites CSV fields).
    - Records matched overlap metadata conflicts in the report.
    - Adds only eligible, validated missing MAL-keyed upstream entries.
    """
    parsed_upstream = parse_cedya77_jsonl(jsonl_path, strict_entries=strict_upstream)
    meta = parsed_upstream["metadata"]
    csv_result = load_csv_baseline_entries(csv_path, metadata_updated_at_ms=0)
    csv_entries: Dict[int, Dict[str, Any]] = csv_result["entriesById"]

    reconciled_entries: Dict[int, Dict[str, Any]] = {aid: dict(rec) for aid, rec in csv_entries.items()}

    matched_ids: Set[int] = set()
    conflict_samples: List[Dict[str, Any]] = []
    status_conflicts = 0
    type_conflicts = 0
    title_conflicts = 0
    added_ids: List[int] = []
    added_by_type: Dict[str, int] = {}
    added_by_status: Dict[str, int] = {}
    missing_excluded_total = 0
    missing_excluded_by_reason: Dict[str, int] = {
        "unknown_type": 0,
        "non_anime_music_or_promo_special": 0,
        "non_anime_pv_or_cm": 0,
    }

    upstream_summaries = parsed_upstream["allSingleMalSummaryById"]
    eligible_upstream = parsed_upstream["eligibleEntriesById"]

    for anime_id, summary in upstream_summaries.items():
        if anime_id in csv_entries:
            matched_ids.add(anime_id)
            csv_rec = csv_entries[anime_id]
            diffs: Dict[str, Any] = {}
            if summary["mappedStatus"] is not None and csv_rec["status"] != summary["mappedStatus"]:
                status_conflicts += 1
                diffs["status"] = {"csv": csv_rec["status"], "upstream": summary["mappedStatus"]}
            if summary["mappedType"] is not None and (csv_rec["type"] or "").lower() != summary["mappedType"].lower():
                type_conflicts += 1
                diffs["type"] = {"csv": csv_rec["type"], "upstream": summary["mappedType"]}
            if csv_rec["title"].strip().lower() != summary["title"].strip().lower():
                title_conflicts += 1
                diffs["title"] = {"csv": csv_rec["title"], "upstream": summary["title"]}
            if diffs and len(conflict_samples) < 25:
                conflict_samples.append({"animeId": anime_id, "diffs": diffs})
        else:
            if anime_id in eligible_upstream:
                new_rec = eligible_upstream[anime_id]
                reconciled_entries[anime_id] = new_rec
                added_ids.append(anime_id)
                t_key = str(new_rec.get("type") or "Unknown")
                s_key = str(new_rec.get("status") or "Unknown")
                added_by_type[t_key] = added_by_type.get(t_key, 0) + 1
                added_by_status[s_key] = added_by_status.get(s_key, 0) + 1
            else:
                missing_excluded_total += 1
                reason_key = summary.get("exclusionReason") or "unknown_type"
                missing_excluded_by_reason[reason_key] = missing_excluded_by_reason.get(reason_key, 0) + 1

    csv_only_count = len(csv_entries) - len(matched_ids)
    snapshot = {
        "catalogSequence": target_sequence,
        "entriesById": reconciled_entries,
        "relationsByKey": {},
        "sourceMetadata": {
            "upstreamRepository": CEDYA77_EXPECTED_REPOSITORY,
            "upstreamRevision": parsed_upstream["revision"],
            "upstreamLastUpdate": meta["lastUpdate"],
            "upstreamAssetSha256": parsed_upstream["fileSha256"],
            "reconciledBaselineCsvCount": csv_result["validCount"],
            "reconciledAddedCount": len(added_ids),
        },
    }

    report = {
        "upstream": {
            "repository": CEDYA77_EXPECTED_REPOSITORY,
            "revision": parsed_upstream["revision"],
            "lastUpdate": meta["lastUpdate"],
            "schemaUrl": meta["schemaUrl"],
            "licenseName": meta["licenseName"],
            "licenseUrl": meta["licenseUrl"],
            "jsonlSha256": parsed_upstream["fileSha256"],
            "totalRecords": parsed_upstream["totalEntries"],
            "validSchemaRecords": parsed_upstream["validSchemaEntries"],
            "invalidSchemaRecords": len(parsed_upstream["invalidSchemaEntries"]),
            "noMalIdRecords": parsed_upstream["noMalIdCount"],
            "multiMalIdRecords": len(parsed_upstream["multiMalRecords"]),
            "duplicateMalIdRecords": len(parsed_upstream["duplicateMalRecords"]),
            "upstreamExcludedByScope": parsed_upstream["excludedByScope"],
        },
        "csvBaseline": {
            "path": str(csv_path),
            "validRecords": csv_result["validCount"],
            "skippedMalformedRecords": csv_result["skippedMalformedCount"],
            "csvOnlyRetainedRecords": csv_only_count,
        },
        "reconciliation": {
            "matchedExistingCount": len(matched_ids),
            "newlyAddedEligibleCount": len(added_ids),
            "missingExcludedByScopeCount": missing_excluded_total,
            "missingExcludedBreakdown": missing_excluded_by_reason,
            "addedByType": added_by_type,
            "addedByStatus": added_by_status,
            "conflictCounts": {
                "status": status_conflicts,
                "type": type_conflicts,
                "title": title_conflicts,
            },
            "conflictSamples": conflict_samples,
            "finalReconciledTotalCount": len(reconciled_entries),
            "targetSequence": target_sequence,
        },
    }

    return {
        "snapshot": snapshot,
        "report": report,
        "parsedUpstream": parsed_upstream,
    }


def build_weekly_snapshot_from_cedya77(
    previous_snapshot: Dict[str, Any],
    parsed_upstream: Dict[str, Any],
    release_metadata: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    """
    Produces the next target snapshot from an acquired weekly cedya77 parse + prior recovered snapshot:
    - Never removes or deactivates existing entries simply because cedya77 omits them.
    - Preserves curated CSV fields on bundled-CSV entries (`metadataSource == 'animend-bundled-csv'`),
      allowing only safe status forward transitions or null-field fills for episodes/year/season.
    - Updates `cedya77/...`-sourced entries cleanly without modifying existing fields if values didn't change
      (so `metadataUpdatedAt` and `metadataSource` do not create spurious no-op patches).
    - Adds newly discovered eligible single-MAL entries.
    """
    prev_entries: Dict[int, Dict[str, Any]] = previous_snapshot["entriesById"]
    next_entries: Dict[int, Dict[str, Any]] = {aid: dict(rec) for aid, rec in prev_entries.items()}
    eligible = parsed_upstream["eligibleEntriesById"]
    rev = parsed_upstream["revision"]
    meta = parsed_upstream["metadata"]

    for anime_id, up_rec in eligible.items():
        if anime_id not in next_entries:
            next_entries[anime_id] = dict(up_rec)
            continue

        cur = dict(next_entries[anime_id])
        src = str(cur.get("metadataSource") or "")
        if src.startswith("cedya77/"):
            comparable_fields = (
                "title",
                "type",
                "episodes",
                "status",
                "duration",
                "year",
                "season",
                "score",
                "genres",
                "themes",
                "demographics",
                "studios",
            )
            changed = any(cur.get(f) != up_rec.get(f) for f in comparable_fields)
            if changed:
                updated = dict(cur)
                for f in comparable_fields:
                    updated[f] = up_rec[f]
                updated["metadataSource"] = up_rec["metadataSource"]
                updated["metadataUpdatedAt"] = up_rec["metadataUpdatedAt"]
                next_entries[anime_id] = updated
        else:
            # Preserved CSV baseline or manually curated entry: only apply safe forward-airing transitions
            # or fill strictly missing episodes/year/season; never alter synopsis/ranks/scores/titles/coverUrl.
            patched = dict(cur)
            did_patch = False
            up_status = up_rec.get("status")
            cur_status = cur.get("status")
            if up_status in STATUS_FORWARD_PROGRESSION.get(cur_status, set()):
                patched["status"] = up_status
                did_patch = True
            if patched.get("episodes") is None and up_rec.get("episodes") is not None:
                patched["episodes"] = up_rec["episodes"]
                did_patch = True
            if patched.get("year") is None and up_rec.get("year") is not None:
                patched["year"] = up_rec["year"]
                did_patch = True
            if patched.get("season") is None and up_rec.get("season") is not None:
                patched["season"] = up_rec["season"]
                did_patch = True
            if did_patch:
                patched["metadataUpdatedAt"] = up_rec["metadataUpdatedAt"]
                next_entries[anime_id] = patched

    source_meta = {
        "upstreamRepository": CEDYA77_EXPECTED_REPOSITORY,
        "upstreamRevision": rev,
        "upstreamLastUpdate": meta["lastUpdate"],
        "upstreamAssetSha256": (release_metadata or {}).get("assetSha256") or parsed_upstream["fileSha256"],
        "upstreamPublishedAt": (release_metadata or {}).get("publishedAt"),
    }

    return {
        "catalogSequence": previous_snapshot["catalogSequence"],
        "entriesById": next_entries,
        "relationsByKey": dict(previous_snapshot.get("relationsByKey") or {}),
        "sourceMetadata": source_meta,
    }


def _http_urlopen_with_retries(
    req: urllib.request.Request,
    timeout: int,
    retries: int = 2,
    backoff_seconds: float = 1.0,
):
    last_err: Optional[Exception] = None
    for attempt in range(retries + 1):
        try:
            return urllib.request.urlopen(req, timeout=timeout)
        except urllib.error.HTTPError as err:
            last_err = err
            if err.code in (429, 500, 502, 503, 504) and attempt < retries:
                try:
                    err.close()
                except Exception:
                    pass
                time.sleep(backoff_seconds * (2 ** attempt))
                continue
            try:
                err.close()
            except Exception:
                pass
            raise
        except (urllib.error.URLError, TimeoutError, OSError) as err:
            last_err = err
            if attempt < retries:
                time.sleep(backoff_seconds * (2 ** attempt))
                continue
            raise
    assert last_err is not None
    raise last_err


def _validate_https_url(url: str, allow_loopback_http: bool = False) -> str:
    clean = url.strip()
    if clean.startswith("https://") or (allow_loopback_http and clean.startswith("http://127.0.0.1")):
        return clean
    raise pub.CatalogPublisherError(f"Refusing non-HTTPS cedya77 URL: '{clean}'.")


def fetch_cedya77_release_metadata(
    release_api_url: str = CEDYA77_RELEASES_API_URL,
    asset_name: str = CEDYA77_ASSET_NAME,
    allow_loopback_http: bool = False,
    retries: int = 2,
) -> Dict[str, Any]:
    url = _validate_https_url(release_api_url, allow_loopback_http=allow_loopback_http)
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "AniMend-CatalogPublisher/1.0",
    }
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token and url.startswith("https://api.github.com/"):
        headers["Authorization"] = f"Bearer {token}"

    req = urllib.request.Request(url, headers=headers)
    try:
        with _http_urlopen_with_retries(req, timeout=20, retries=retries) as resp:
            payload = json.loads(resp.read(2 * 1024 * 1024).decode("utf-8"))
    except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError, OSError, json.JSONDecodeError) as exc:
        raise pub.CatalogPublisherError(f"Failed to query cedya77 release API '{url}': {exc}") from exc

    if not isinstance(payload, dict):
        raise pub.CatalogPublisherError("cedya77 GitHub Release response must be a JSON object.")

    assets = payload.get("assets")
    if not isinstance(assets, list):
        raise pub.CatalogPublisherError("cedya77 GitHub Release response missing 'assets' list.")

    target_asset = None
    for asset in assets:
        if isinstance(asset, dict) and str(asset.get("name") or "").strip() == asset_name:
            target_asset = asset
            break
    if target_asset is None:
        raise pub.CatalogPublisherError(
            f"cedya77 release '{payload.get('tag_name')}' does not contain asset '{asset_name}'."
        )

    download_url = str(target_asset.get("browser_download_url") or "").strip()
    if not download_url:
        raise pub.CatalogPublisherError(f"cedya77 asset '{asset_name}' missing 'browser_download_url'.")
    _validate_https_url(download_url, allow_loopback_http=allow_loopback_http)

    raw_digest = str(target_asset.get("digest") or "").strip()
    asset_sha256: Optional[str] = None
    if raw_digest.lower().startswith("sha256:"):
        cand = raw_digest.split(":", 1)[1].strip().lower()
        if pub.SHA256_RE.match(cand):
            asset_sha256 = cand

    return {
        "releaseTag": str(payload.get("tag_name") or "latest").strip(),
        "publishedAt": str(payload.get("published_at") or "").strip() or None,
        "assetName": asset_name,
        "downloadUrl": download_url,
        "sizeBytes": target_asset.get("size"),
        "assetSha256": asset_sha256,
        "assetUpdatedAt": str(target_asset.get("updated_at") or "").strip() or None,
    }


def acquire_cedya77_jsonl(
    dest_path: Path,
    release_api_url: str = CEDYA77_RELEASES_API_URL,
    asset_name: str = CEDYA77_ASSET_NAME,
    known_previous_sha256: Optional[str] = None,
    max_bytes: int = MAX_CEDYA77_JSONL_BYTES,
    allow_loopback_http: bool = False,
    retries: int = 2,
    release_metadata_fetcher: Optional[Callable[..., Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """
    Fetches cedya77 JSONL release metadata, skips downloading when `known_previous_sha256`
    matches the upstream asset digest (and optionally cached `dest_path` is intact),
    streams download into a temporary file, verifies size and SHA-256 digest, validates
    metadata/schema, and atomically promotes to `dest_path`.
    """
    meta_fn = release_metadata_fetcher or fetch_cedya77_release_metadata
    rel_meta = meta_fn(
        release_api_url=release_api_url,
        asset_name=asset_name,
        allow_loopback_http=allow_loopback_http,
        retries=retries,
    )

    remote_sha = rel_meta.get("assetSha256")
    if known_previous_sha256 and remote_sha and known_previous_sha256.lower() == remote_sha.lower():
        return {
            "status": "unchanged_remote",
            "downloaded": False,
            "path": str(dest_path) if dest_path.is_file() else None,
            "releaseMetadata": rel_meta,
            "fileSha256": remote_sha.lower(),
            "parsedUpstream": None,
        }

    dl_url = _validate_https_url(rel_meta["downloadUrl"], allow_loopback_http=allow_loopback_http)
    expected_size = rel_meta.get("sizeBytes")
    if isinstance(expected_size, int) and expected_size > max_bytes:
        raise pub.CatalogPublisherError(
            f"cedya77 remote asset size ({expected_size}) exceeds safety cap ({max_bytes})."
        )

    dest_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dest_path.parent / f".{dest_path.name}.{os.getpid()}.tmp"
    hasher = hashlib.sha256()
    total_bytes = 0

    headers = {
        "Accept": "application/octet-stream",
        "User-Agent": "AniMend-CatalogPublisher/1.0",
    }
    req = urllib.request.Request(dl_url, headers=headers)
    try:
        with _http_urlopen_with_retries(req, timeout=60, retries=retries) as resp:
            with tmp_path.open("wb") as out_f:
                while True:
                    chunk = resp.read(256 * 1024)
                    if not chunk:
                        break
                    total_bytes += len(chunk)
                    if total_bytes > max_bytes:
                        raise pub.CatalogPublisherError(
                            f"cedya77 download exceeded maximum allowed size ({max_bytes} bytes)."
                        )
                    hasher.update(chunk)
                    out_f.write(chunk)

        if total_bytes == 0:
            raise pub.CatalogPublisherError("Downloaded cedya77 JSONL file is empty.")
        if isinstance(expected_size, int) and expected_size > 0 and total_bytes != expected_size:
            raise pub.CatalogPublisherError(
                f"cedya77 download size mismatch: expected={expected_size}, got={total_bytes}."
            )

        actual_sha = hasher.hexdigest().lower()
        if remote_sha and actual_sha != remote_sha.lower():
            raise pub.CatalogPublisherError(
                f"cedya77 SHA-256 mismatch: expected={remote_sha}, actual={actual_sha}."
            )

        parsed = parse_cedya77_jsonl(tmp_path, strict_entries=True)
        os.replace(tmp_path, dest_path)

        return {
            "status": "acquired",
            "downloaded": True,
            "path": str(dest_path),
            "releaseMetadata": rel_meta,
            "fileSha256": actual_sha,
            "parsedUpstream": parsed,
        }
    except Exception as exc:
        if tmp_path.exists():
            try:
                tmp_path.unlink()
            except OSError:
                pass
        if isinstance(exc, pub.CatalogPublisherError):
            raise
        raise pub.CatalogPublisherError(f"Failed acquiring cedya77 JSONL from '{dl_url}': {exc}") from exc


def render_reconciliation_markdown(report: Dict[str, Any]) -> str:
    up = report["upstream"]
    base = report["csvBaseline"]
    rec = report["reconciliation"]
    conflicts = rec["conflictCounts"]
    lines = [
        "### AniMend Initial Catalogue Reconciliation Report (`cedya77/anime-offline-database`)",
        f"- **Upstream Repository:** `{up['repository']}` (revision `{up['revision']}`, `lastUpdate={up['lastUpdate']}`)",
        f"- **Upstream License:** `{up['licenseName']}`",
        f"- **Upstream JSONL SHA-256:** `{up['jsonlSha256']}`",
        f"- **Upstream Records Parsed:** `{up['totalRecords']}` valid schema (`{up['invalidSchemaRecords']}` invalid, `{up['noMalIdRecords']}` no MAL ID, `{up['multiMalIdRecords']}` multi-MAL ambiguous, `{up['duplicateMalIdRecords']}` duplicate MAL ID)",
        f"- **Bundled CSV Baseline (`{base['path']}`):** `{base['validRecords']}` valid records preserved (`{base['skippedMalformedRecords']}` malformed CSV rows skipped, `{base['csvOnlyRetainedRecords']}` CSV-only retained)",
        f"- **Matched Existing Records:** `{rec['matchedExistingCount']}` (conflicts logged without overwriting CSV: status=`{conflicts['status']}`, type=`{conflicts['type']}`, title=`{conflicts['title']}`)",
        f"- **Missing Records Excluded by Scope:** `{rec['missingExcludedByScopeCount']}` ({rec['missingExcludedBreakdown']})",
        f"- **Newly Added Eligible Records:** `{rec['newlyAddedEligibleCount']}` (`byType={rec['addedByType']}`, `byStatus={rec['addedByStatus']}`)",
        f"- **Final Reconciled Baseline Count:** `{rec['finalReconciledTotalCount']}` (target sequence `{rec['targetSequence']}`)",
    ]
    return "\n".join(lines) + "\n"
