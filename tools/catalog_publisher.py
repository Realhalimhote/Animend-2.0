#!/usr/bin/env python3
"""
AniMend Incremental Catalogue Delta Generator, Validator, and Release Publisher CLI.

Produces `animend-catalog-delta` (formatVersion 1) packages and matching
`animend-catalog-manifest.json` (manifestVersion 1) manifests directly compatible
with Android's `CatalogDeltaStreamParser`, `RemoteCatalogManifestParser`,
`StreamingCatalogDownloader`, and `CatalogUpdateCoordinator`.

Zero third-party dependencies (Python 3.9+ standard library only).
"""

from __future__ import annotations

import argparse
import ast
import csv
import hashlib
import json
import math
import os
import re
import sys
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Set, Tuple

DELTA_FORMAT_ID = "animend-catalog-delta"
DELTA_FORMAT_VERSION = 1
MANIFEST_FORMAT_ID = "animend-catalog-manifest"
MANIFEST_VERSION = 1
MANIFEST_ASSET_NAME = "animend-catalog-manifest.json"
SNAPSHOT_STATE_ASSET_NAME = "animend-catalog-snapshot.json"
SNAPSHOT_STATE_SHA256_ASSET_NAME = "animend-catalog-snapshot.sha256"
DEFAULT_POLICY_PATH = Path(__file__).resolve().parent / "catalogue_source_policy.json"
DEFAULT_CATALOGUE_CSV_PATH = Path("catalogue/animend_catalogue.csv")
DEFAULT_BASELINE_CSV_PATH = Path("app/src/main/assets/anime_full_dataset.csv")
DEFAULT_ID_REGISTRY_PATH = Path("catalogue/animend_ids.csv")
APPROVED_WIKIDATA_SOURCE_ID = "wikidata-cc0"
APPROVED_WIKIDATA_LICENSE_ID = "CC0-1.0"
SHRINK_LIMIT = 0.05
SYNTHETIC_METADATA_SOURCES = frozenset({"synthetic", "synthetic-fixture", "test-fixture"})
PRODUCTION_CONFIRM_PHRASE = "PUBLISH_PRODUCTION_CATALOG"

DEFAULT_MAX_MANIFEST_BYTES = 512 * 1024
DEFAULT_MAX_PACKAGE_BYTES = 16 * 1024 * 1024
DEFAULT_MAX_SNAPSHOT_STATE_BYTES = 128 * 1024 * 1024

EXCLUDED_NON_ANIME_TYPES = frozenset(
    {"music", "pv", "cm", "promo", "promotional", "commercial", "advertising"}
)

ALLOWED_RELATION_TYPES = frozenset(
    {
        "SEQUEL",
        "PREQUEL",
        "SIDE_STORY",
        "SPIN_OFF",
        "ALTERNATIVE_VERSION",
        "ALTERNATIVE_SETTING",
        "COMPILATION",
        "RECAP",
        "SUMMARY",
        "PARENT_STORY",
        "CHARACTER_CROSSOVER",
        "OTHER",
    }
)

SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
SAFE_ASSET_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,159}$")
TEST_TAG_MARKERS = ("catalog-test-", "-test", "-alpha", "-beta", "-rc", "prerelease", "staging")

# Ordered fields matching CatalogDeltaModels.AnimeInsertRecord & AnimePatchRecord
SCALAR_OPTIONAL_STRING_FIELDS = (
    "englishTitle",
    "japaneseTitle",
    "synopsis",
    "type",
    "source",
)
LIST_FIELDS = ("genres", "themes", "demographics", "studios")


class CatalogPublisherError(ValueError):
    """Raised when snapshot, delta, manifest, or release state validation fails."""


def sha256_hex_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest().lower()


def is_excluded_non_anime_type(anime_type: Optional[str]) -> bool:
    if anime_type is None:
        return False
    return anime_type.strip().lower() in EXCLUDED_NON_ANIME_TYPES


def is_safe_asset_name(name: str) -> bool:
    clean = name.strip()
    return bool(SAFE_ASSET_NAME_RE.match(clean)) and ".." not in clean


def is_test_or_prerelease_tag(tag_name: str) -> bool:
    lower = tag_name.strip().lower()
    return any(marker in lower for marker in TEST_TAG_MARKERS)


def validate_release_tag(tag_name: str, channel: str) -> str:
    clean = tag_name.strip()
    if not clean:
        raise CatalogPublisherError("release_tag must not be blank.")
    if any(ch.isspace() for ch in clean):
        raise CatalogPublisherError(f"release_tag '{clean}' must not contain whitespace.")
    if channel == "test":
        if not clean.startswith("catalog-test-"):
            raise CatalogPublisherError(
                f"Test channel release tag '{clean}' must start with 'catalog-test-' so production clients ignore it."
            )
    elif channel == "production":
        if is_test_or_prerelease_tag(clean):
            raise CatalogPublisherError(
                f"Production release tag '{clean}' must not contain test/prerelease tokens."
            )
    else:
        raise CatalogPublisherError(f"Unknown release channel '{channel}'. Expected 'test' or 'production'.")
    return clean


def _clean_optional_str(value: Any, field: str) -> Optional[str]:
    if value is None:
        return None
    if not isinstance(value, str):
        raise CatalogPublisherError(f"Field '{field}' must be a string or null.")
    trimmed = value.strip()
    return trimmed if trimmed else None


def _clean_required_str(value: Any, field: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise CatalogPublisherError(f"Field '{field}' must be a non-blank string.")
    return value.strip()


def _clean_optional_int(
    value: Any, field: str, min_value: Optional[int] = None, max_value: Optional[int] = None
) -> Optional[int]:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int):
        raise CatalogPublisherError(f"Field '{field}' must be an integer or null.")
    if min_value is not None and value < min_value:
        raise CatalogPublisherError(f"Field '{field}' ({value}) must be >= {min_value}.")
    if max_value is not None and value > max_value:
        raise CatalogPublisherError(f"Field '{field}' ({value}) must be <= {max_value}.")
    return value


def _clean_required_int(
    value: Any, field: str, min_value: Optional[int] = None
) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise CatalogPublisherError(f"Field '{field}' must be an integer.")
    if min_value is not None and value < min_value:
        raise CatalogPublisherError(f"Field '{field}' ({value}) must be >= {min_value}.")
    return value


def _clean_optional_score(value: Any, field: str) -> Optional[float]:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise CatalogPublisherError(f"Field '{field}' must be a number or null.")
    fval = float(value)
    if not math.isfinite(fval) or fval < 0.0 or fval > 10.0:
        raise CatalogPublisherError(f"Field '{field}' ({fval}) must be finite and within 0.0..10.0.")
    return fval


def _clean_string_list(value: Any, field: str) -> List[str]:
    if value is None:
        return []
    if not isinstance(value, list):
        raise CatalogPublisherError(f"Field '{field}' must be an array of strings.")
    result: List[str] = []
    seen: Set[str] = set()
    for item in value:
        if not isinstance(item, str) or not item.strip():
            raise CatalogPublisherError(f"Elements of '{field}' must be non-blank strings.")
        token = item.strip()
        if token not in seen:
            seen.add(token)
            result.append(token)
    return result


def normalize_entry(raw: Dict[str, Any], label: str) -> Dict[str, Any]:
    if not isinstance(raw, dict):
        raise CatalogPublisherError(f"{label} entry must be a JSON object.")
    anime_id = _clean_required_int(raw.get("animeId"), f"{label}.animeId", min_value=1)
    title = _clean_required_str(raw.get("title"), f"{label}.title")
    superseded_by = _clean_optional_int(
        raw.get("supersededByAnimeId"), f"{label}.supersededByAnimeId", min_value=1
    )
    if superseded_by is not None and superseded_by == anime_id:
        raise CatalogPublisherError(f"{label} animeId={anime_id} cannot supersede itself.")

    is_active_raw = raw.get("isActive", True)
    if not isinstance(is_active_raw, bool):
        raise CatalogPublisherError(f"{label}.isActive for animeId={anime_id} must be a boolean.")

    return {
        "animeId": anime_id,
        "title": title,
        "englishTitle": _clean_optional_str(raw.get("englishTitle"), f"{label}.englishTitle"),
        "japaneseTitle": _clean_optional_str(raw.get("japaneseTitle"), f"{label}.japaneseTitle"),
        "synopsis": _clean_optional_str(raw.get("synopsis"), f"{label}.synopsis"),
        "type": _clean_optional_str(raw.get("type"), f"{label}.type"),
        "source": _clean_optional_str(raw.get("source"), f"{label}.source"),
        "episodes": _clean_optional_int(raw.get("episodes"), f"{label}.episodes", min_value=0),
        "status": _clean_optional_str(raw.get("status"), f"{label}.status"),
        "duration": _clean_optional_str(raw.get("duration"), f"{label}.duration"),
        "rating": _clean_optional_str(raw.get("rating"), f"{label}.rating"),
        "year": _clean_optional_int(raw.get("year"), f"{label}.year", min_value=1900, max_value=2100),
        "season": _clean_optional_str(raw.get("season"), f"{label}.season"),
        "score": _clean_optional_score(raw.get("score"), f"{label}.score"),
        "scoredBy": _clean_optional_int(raw.get("scoredBy"), f"{label}.scoredBy", min_value=0),
        "members": _clean_optional_int(raw.get("members"), f"{label}.members", min_value=0),
        "favorites": _clean_optional_int(raw.get("favorites"), f"{label}.favorites", min_value=0),
        "rank": _clean_optional_int(raw.get("rank"), f"{label}.rank", min_value=1),
        "popularity": _clean_optional_int(raw.get("popularity"), f"{label}.popularity", min_value=0),
        "genres": _clean_string_list(raw.get("genres"), f"{label}.genres"),
        "themes": _clean_string_list(raw.get("themes"), f"{label}.themes"),
        "demographics": _clean_string_list(raw.get("demographics"), f"{label}.demographics"),
        "studios": _clean_string_list(raw.get("studios"), f"{label}.studios"),
        "coverUrl": _clean_optional_str(raw.get("coverUrl"), f"{label}.coverUrl"),
        "franchiseId": _clean_optional_str(raw.get("franchiseId"), f"{label}.franchiseId"),
        "installmentOrder": _clean_optional_int(raw.get("installmentOrder"), f"{label}.installmentOrder", min_value=0),
        "isActive": is_active_raw,
        "supersededByAnimeId": superseded_by,
        "metadataSource": _clean_optional_str(raw.get("metadataSource"), f"{label}.metadataSource"),
        "metadataUpdatedAt": _clean_optional_int(
            raw.get("metadataUpdatedAt"), f"{label}.metadataUpdatedAt", min_value=0
        ),
    }


def normalize_relation(raw: Dict[str, Any], label: str) -> Dict[str, Any]:
    if not isinstance(raw, dict):
        raise CatalogPublisherError(f"{label} relation must be a JSON object.")
    src = _clean_required_int(raw.get("sourceAnimeId"), f"{label}.sourceAnimeId", min_value=1)
    dst = _clean_required_int(raw.get("targetAnimeId"), f"{label}.targetAnimeId", min_value=1)
    if src == dst:
        raise CatalogPublisherError(f"{label} relation cannot be self-referential (animeId={src}).")
    rel_type = _clean_required_str(raw.get("relationType"), f"{label}.relationType").upper()
    if rel_type not in ALLOWED_RELATION_TYPES:
        raise CatalogPublisherError(f"{label} relation has invalid relationType '{rel_type}'.")
    metadata_source = _clean_required_str(raw.get("metadataSource"), f"{label}.metadataSource")
    metadata_updated_at = _clean_required_int(
        raw.get("metadataUpdatedAt"), f"{label}.metadataUpdatedAt", min_value=0
    )
    return {
        "sourceAnimeId": src,
        "targetAnimeId": dst,
        "relationType": rel_type,
        "franchiseId": _clean_optional_str(raw.get("franchiseId"), f"{label}.franchiseId"),
        "relationOrder": _clean_optional_int(raw.get("relationOrder"), f"{label}.relationOrder", min_value=0),
        "metadataSource": metadata_source,
        "metadataUpdatedAt": metadata_updated_at,
    }


def parse_snapshot_dict(
    raw: Any,
    label: str = "snapshot",
    allow_missing_sequence: bool = False,
) -> Dict[str, Any]:
    if not isinstance(raw, dict):
        raise CatalogPublisherError(f"Snapshot root in '{label}' must be a JSON object.")

    raw_seq = raw.get("catalogSequence")
    if raw_seq is None and allow_missing_sequence:
        seq = 1
    else:
        seq = _clean_required_int(raw_seq, f"{label}.catalogSequence", min_value=1)

    entries_raw = raw.get("entries")
    if not isinstance(entries_raw, list):
        raise CatalogPublisherError(f"Snapshot '{label}' must contain an 'entries' array.")
    relations_raw = raw.get("relations", [])
    if not isinstance(relations_raw, list):
        raise CatalogPublisherError(f"Snapshot '{label}' field 'relations' must be an array.")

    entries_by_id: Dict[int, Dict[str, Any]] = {}
    for item in entries_raw:
        entry = normalize_entry(item, label)
        aid = entry["animeId"]
        if aid in entries_by_id:
            raise CatalogPublisherError(f"Snapshot '{label}' contains duplicate animeId={aid}.")
        entries_by_id[aid] = entry

    relations_by_key: Dict[Tuple[int, int, str], Dict[str, Any]] = {}
    for item in relations_raw:
        rel = normalize_relation(item, label)
        key = (rel["sourceAnimeId"], rel["targetAnimeId"], rel["relationType"])
        if key in relations_by_key:
            raise CatalogPublisherError(f"Snapshot '{label}' contains duplicate relation {key}.")
        relations_by_key[key] = rel

    source_meta_raw = raw.get("sourceMetadata")
    if source_meta_raw is not None and not isinstance(source_meta_raw, dict):
        raise CatalogPublisherError(f"Snapshot '{label}' field 'sourceMetadata' must be a JSON object.")

    result = {
        "catalogSequence": seq,
        "entriesById": entries_by_id,
        "relationsByKey": relations_by_key,
    }
    if isinstance(source_meta_raw, dict):
        result["sourceMetadata"] = dict(source_meta_raw)
    return result


def load_snapshot(path: Path, allow_missing_sequence: bool = False) -> Dict[str, Any]:
    if not path.is_file():
        raise CatalogPublisherError(f"Snapshot file does not exist: {path}")
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise CatalogPublisherError(f"Malformed snapshot JSON in '{path}': {exc}") from exc

    return parse_snapshot_dict(raw, label=path.name, allow_missing_sequence=allow_missing_sequence)


def _parse_flexible_csv_int(raw: Optional[str], field: str) -> Optional[int]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return None
    try:
        return int(trimmed)
    except ValueError:
        try:
            fval = float(trimmed)
            if math.isfinite(fval):
                return int(fval)
        except ValueError:
            pass
    raise CatalogPublisherError(f"Invalid integer value '{trimmed}' in CSV field '{field}'.")


def _parse_optional_csv_float(raw: Optional[str], field: str) -> Optional[float]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return None
    try:
        fval = float(trimmed)
    except ValueError as exc:
        raise CatalogPublisherError(f"Invalid score '{trimmed}' in CSV field '{field}'.") from exc
    if not math.isfinite(fval) or fval < 0.0 or fval > 10.0:
        raise CatalogPublisherError(f"CSV field '{field}' ({fval}) must be within 0.0..10.0.")
    return fval


def _parse_csv_list_field(raw: Optional[str]) -> List[str]:
    trimmed = (raw or "").strip()
    if not trimmed or trimmed == "[]":
        return []
    parsed: Any = None
    if trimmed.startswith("[") and trimmed.endswith("]"):
        try:
            parsed = json.loads(trimmed)
        except json.JSONDecodeError:
            try:
                parsed = ast.literal_eval(trimmed)
            except (ValueError, SyntaxError):
                parsed = None
    if isinstance(parsed, list):
        items = [str(item).strip() for item in parsed if str(item).strip()]
    else:
        items = [part.strip() for part in trimmed.split(",") if part.strip()]
    seen: Set[str] = set()
    result: List[str] = []
    for token in items:
        if token not in seen:
            seen.add(token)
            result.append(token)
    return result


def load_id_registry_map(id_registry_path: Path) -> Dict[int, Dict[str, str]]:
    if not id_registry_path.is_file():
        raise CatalogPublisherError(f"ID registry file does not exist: {id_registry_path}")
    by_id: Dict[int, Dict[str, str]] = {}
    seen_codes: Set[str] = set()
    seen_qids: Set[str] = set()
    with id_registry_path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if not reader.fieldnames or not {"animend_id", "code", "wikidata_qid"}.issubset(set(reader.fieldnames)):
            raise CatalogPublisherError(
                f"ID registry '{id_registry_path}' must contain animend_id, code, and wikidata_qid columns."
            )
        for row_num, row in enumerate(reader, start=2):
            raw_id = (row.get("animend_id") or "").strip()
            code = (row.get("code") or "").strip()
            qid = (row.get("wikidata_qid") or "").strip()
            aid = _parse_flexible_csv_int(raw_id, "animend_id")
            if aid is None or aid < 1:
                raise CatalogPublisherError(f"ID registry row {row_num} has invalid animend_id '{raw_id}'.")
            if not re.match(r"^AM-\d{6,}$", code):
                raise CatalogPublisherError(f"ID registry row {row_num} has invalid code '{code}'.")
            if not re.match(r"^Q\d+$", qid):
                raise CatalogPublisherError(f"ID registry row {row_num} has invalid wikidata_qid '{qid}'.")
            if aid in by_id:
                raise CatalogPublisherError(f"ID registry contains duplicate animend_id={aid}.")
            if code in seen_codes:
                raise CatalogPublisherError(f"ID registry contains duplicate code '{code}'.")
            if qid in seen_qids:
                raise CatalogPublisherError(f"ID registry contains duplicate wikidata_qid '{qid}'.")
            seen_codes.add(code)
            seen_qids.add(qid)
            by_id[aid] = {"code": code, "wikidataQid": qid}
    return by_id


def validate_snapshot_against_id_registry(
    snapshot: Dict[str, Any],
    id_registry_path: Path,
) -> Dict[int, Dict[str, str]]:
    registry = load_id_registry_map(id_registry_path)
    missing_ids = sorted(aid for aid in snapshot.get("entriesById", {}).keys() if aid not in registry)
    if missing_ids:
        preview = ", ".join(str(x) for x in missing_ids[:10])
        raise CatalogPublisherError(
            f"Catalogue contains {len(missing_ids)} animeId(s) missing from permanent ID registry "
            f"'{id_registry_path}' (e.g., {preview}). IDs must remain registered and immutable."
        )
    return registry


def load_wikidata_csv_snapshot(
    csv_path: Path,
    catalog_sequence: int = 1,
    metadata_source: str = APPROVED_WIKIDATA_SOURCE_ID,
    metadata_updated_at_ms: int = 0,
    id_registry_path: Optional[Path] = None,
) -> Dict[str, Any]:
    if not csv_path.is_file():
        raise CatalogPublisherError(f"Wikidata catalogue CSV file does not exist: {csv_path}")
    raw_bytes = csv_path.read_bytes()
    csv_sha = sha256_hex_bytes(raw_bytes)
    entries_raw: List[Dict[str, Any]] = []
    with csv_path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        required_cols = {"anime_id", "title"}
        if not reader.fieldnames or not required_cols.issubset(set(reader.fieldnames)):
            raise CatalogPublisherError(
                f"CSV '{csv_path}' is missing required header columns ({sorted(required_cols)})."
            )
        for row_num, row in enumerate(reader, start=2):
            anime_id = _parse_flexible_csv_int(row.get("anime_id"), f"{csv_path.name}:{row_num}.anime_id")
            if anime_id is None or anime_id < 1:
                raise CatalogPublisherError(f"{csv_path.name}:{row_num} has invalid anime_id.")
            title = (row.get("title") or "").strip()
            if not title:
                raise CatalogPublisherError(f"{csv_path.name}:{row_num} has blank title for animeId={anime_id}.")
            raw_season = (row.get("season") or "").strip()
            season = (raw_season[:1].upper() + raw_season[1:]) if raw_season else None
            rank_val = _parse_flexible_csv_int(row.get("rank"), f"{csv_path.name}:{row_num}.rank")
            if rank_val is not None and rank_val < 1:
                rank_val = None
            entries_raw.append(
                {
                    "animeId": anime_id,
                    "title": title,
                    "englishTitle": (row.get("english_title") or "").strip() or None,
                    "japaneseTitle": (row.get("japanese_title") or "").strip() or None,
                    "synopsis": (row.get("synopsis") or "").strip() or None,
                    "type": (row.get("type") or "").strip() or None,
                    "source": (row.get("source") or "").strip() or None,
                    "episodes": _parse_flexible_csv_int(row.get("episodes"), f"{csv_path.name}:{row_num}.episodes"),
                    "status": (row.get("status") or "").strip() or None,
                    "duration": (row.get("duration") or "").strip() or None,
                    "rating": (row.get("rating") or "").strip() or None,
                    "year": _parse_flexible_csv_int(row.get("year"), f"{csv_path.name}:{row_num}.year"),
                    "season": season,
                    "score": _parse_optional_csv_float(row.get("score"), f"{csv_path.name}:{row_num}.score"),
                    "scoredBy": _parse_flexible_csv_int(row.get("scored_by"), f"{csv_path.name}:{row_num}.scored_by"),
                    "members": _parse_flexible_csv_int(row.get("members"), f"{csv_path.name}:{row_num}.members"),
                    "favorites": _parse_flexible_csv_int(row.get("favorites"), f"{csv_path.name}:{row_num}.favorites"),
                    "rank": rank_val,
                    "popularity": _parse_flexible_csv_int(row.get("popularity"), f"{csv_path.name}:{row_num}.popularity"),
                    "genres": _parse_csv_list_field(row.get("genres")),
                    "themes": _parse_csv_list_field(row.get("themes")),
                    "demographics": _parse_csv_list_field(row.get("demographics")),
                    "studios": _parse_csv_list_field(row.get("studios")),
                    "coverUrl": None,
                    "isActive": True,
                    "metadataSource": metadata_source,
                    "metadataUpdatedAt": metadata_updated_at_ms,
                }
            )

    snapshot = parse_snapshot_dict(
        {
            "catalogSequence": catalog_sequence,
            "entries": entries_raw,
            "relations": [],
            "sourceMetadata": {
                "sourceId": APPROVED_WIKIDATA_SOURCE_ID,
                "licenseId": APPROVED_WIKIDATA_LICENSE_ID,
                "csvPath": str(csv_path),
                "csvSha256": csv_sha,
                "totalRows": len(entries_raw),
            },
        },
        label=csv_path.name,
    )
    if id_registry_path is not None:
        validate_snapshot_against_id_registry(snapshot, id_registry_path)
    return snapshot


def load_snapshot_or_csv(path: Path, allow_missing_sequence: bool = False) -> Dict[str, Any]:
    if path.suffix.lower() == ".csv":
        return load_wikidata_csv_snapshot(path, catalog_sequence=1)
    return load_snapshot(path, allow_missing_sequence=allow_missing_sequence)


def count_active_included_entries(snapshot: Dict[str, Any]) -> int:
    return sum(
        1
        for entry in snapshot.get("entriesById", {}).values()
        if entry.get("isActive", True) and not is_excluded_non_anime_type(entry.get("type"))
    )


def check_shrink_guard(
    previous_snapshot: Dict[str, Any],
    current_snapshot: Dict[str, Any],
    limit: float = SHRINK_LIMIT,
) -> None:
    prev_count = count_active_included_entries(previous_snapshot)
    curr_count = count_active_included_entries(current_snapshot)
    if prev_count <= 0:
        return
    shrink_ratio = (prev_count - curr_count) / prev_count
    if shrink_ratio > limit:
        raise CatalogPublisherError(
            f"Shrink guard triggered: active catalogue would drop from {prev_count} to {curr_count} "
            f"titles ({shrink_ratio * 100:.2f}% shrinkage > {limit * 100:.1f}% limit). Refusing to publish."
        )


def serialize_snapshot_bytes(
    snapshot: Dict[str, Any],
    target_sequence: Optional[int] = None,
) -> bytes:
    seq = target_sequence if target_sequence is not None else snapshot["catalogSequence"]
    if isinstance(seq, bool) or not isinstance(seq, int) or seq < 1:
        raise CatalogPublisherError(f"Snapshot catalogSequence must be >= 1, got {seq}.")
    entries = [snapshot["entriesById"][aid] for aid in sorted(snapshot["entriesById"].keys())]
    relations = [snapshot["relationsByKey"][key] for key in sorted(snapshot["relationsByKey"].keys())]
    doc: Dict[str, Any] = {
        "catalogSequence": seq,
        "entries": entries,
        "relations": relations,
    }
    if isinstance(snapshot.get("sourceMetadata"), dict):
        doc["sourceMetadata"] = dict(snapshot["sourceMetadata"])
    return (json.dumps(doc, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def write_snapshot_state_files(
    snapshot: Dict[str, Any],
    target_sequence: int,
    output_dir: Path,
) -> Tuple[Path, Path]:
    output_dir.mkdir(parents=True, exist_ok=True)
    snap_bytes = serialize_snapshot_bytes(snapshot, target_sequence=target_sequence)
    snap_sha = sha256_hex_bytes(snap_bytes)
    snap_path = output_dir / SNAPSHOT_STATE_ASSET_NAME
    sha_path = output_dir / SNAPSHOT_STATE_SHA256_ASSET_NAME
    snap_path.write_bytes(snap_bytes)
    sha_path.write_text(f"{snap_sha}  {SNAPSHOT_STATE_ASSET_NAME}\n", encoding="utf-8")
    return snap_path, sha_path


class _CanonicalSectionDigest:
    """Exact Python implementation of Android's `CanonicalSectionDigest` in CatalogDeltaStreamParser.kt."""

    def __init__(self, section_tag: str) -> None:
        self._digest = hashlib.sha256()
        self._digest.update(f"sec:{section_tag}\n".encode("utf-8"))

    def _append_line(self, line: str) -> None:
        self._digest.update(line.encode("utf-8"))
        self._digest.update(b"\n")

    def _append_nullable_str(self, name: str, value: Optional[str]) -> None:
        if value is None:
            self._append_line(f"{name}=NULL")
        else:
            raw = value.encode("utf-8")
            self._append_line(f"{name}=S:{len(raw)}:")
            self._digest.update(raw)
            self._digest.update(b"\n")

    def _append_nullable_int(self, name: str, value: Optional[int]) -> None:
        self._append_line(f"{name}={value if value is not None else 'NULL'}")

    def _append_nullable_double(self, name: str, value: Optional[float]) -> None:
        if value is None:
            formatted = "NULL"
        elif value == 0.0:
            formatted = "0.0"
        else:
            formatted = _format_java_double(value)
        self._append_line(f"{name}={formatted}")

    def _append_string_list(self, name: str, values: Sequence[str]) -> None:
        self._append_line(f"{name}=L:{len(values)}")
        for idx, item in enumerate(values):
            self._append_nullable_str(f"{name}[{idx}]", item)

    def update_insert(self, r: Dict[str, Any]) -> None:
        self._append_line(f"I|{r['animeId']}")
        self._append_nullable_str("title", r["title"])
        self._append_nullable_str("englishTitle", r.get("englishTitle"))
        self._append_nullable_str("japaneseTitle", r.get("japaneseTitle"))
        self._append_nullable_str("synopsis", r.get("synopsis"))
        self._append_nullable_str("type", r.get("type"))
        self._append_nullable_str("source", r.get("source"))
        self._append_nullable_int("episodes", r.get("episodes"))
        self._append_nullable_str("status", r.get("status"))
        self._append_nullable_str("duration", r.get("duration"))
        self._append_nullable_str("rating", r.get("rating"))
        self._append_nullable_int("year", r.get("year"))
        self._append_nullable_str("season", r.get("season"))
        self._append_nullable_double("score", r.get("score"))
        self._append_nullable_int("scoredBy", r.get("scoredBy"))
        self._append_nullable_int("members", r.get("members"))
        self._append_nullable_int("favorites", r.get("favorites"))
        self._append_nullable_int("rank", r.get("rank"))
        self._append_nullable_int("popularity", r.get("popularity"))
        self._append_string_list("genres", r.get("genres", []))
        self._append_string_list("themes", r.get("themes", []))
        self._append_string_list("demographics", r.get("demographics", []))
        self._append_string_list("studios", r.get("studios", []))
        self._append_nullable_str("coverUrl", r.get("coverUrl"))
        self._append_nullable_str("franchiseId", r.get("franchiseId"))
        self._append_nullable_int("installmentOrder", r.get("installmentOrder"))
        self._append_line(f"isActive={'true' if r.get('isActive', True) else 'false'}")
        self._append_nullable_int("supersededByAnimeId", r.get("supersededByAnimeId"))
        self._append_nullable_str("metadataSource", r.get("metadataSource"))
        self._append_nullable_int("metadataUpdatedAt", r.get("metadataUpdatedAt"))

    def update_patch(self, p: Dict[str, Any]) -> None:
        self._append_line(f"P|{p['animeId']}")
        if "title" in p:
            self._append_nullable_str("title", p["title"])
        if "englishTitle" in p:
            self._append_nullable_str("englishTitle", p["englishTitle"])
        if "japaneseTitle" in p:
            self._append_nullable_str("japaneseTitle", p["japaneseTitle"])
        if "synopsis" in p:
            self._append_nullable_str("synopsis", p["synopsis"])
        if "type" in p:
            self._append_nullable_str("type", p["type"])
        if "source" in p:
            self._append_nullable_str("source", p["source"])
        if "episodes" in p:
            self._append_nullable_int("episodes", p["episodes"])
        if "status" in p:
            self._append_nullable_str("status", p["status"])
        if "duration" in p:
            self._append_nullable_str("duration", p["duration"])
        if "rating" in p:
            self._append_nullable_str("rating", p["rating"])
        if "year" in p:
            self._append_nullable_int("year", p["year"])
        if "season" in p:
            self._append_nullable_str("season", p["season"])
        if "score" in p:
            self._append_nullable_double("score", p["score"])
        if "scoredBy" in p:
            self._append_nullable_int("scoredBy", p["scoredBy"])
        if "members" in p:
            self._append_nullable_int("members", p["members"])
        if "favorites" in p:
            self._append_nullable_int("favorites", p["favorites"])
        if "rank" in p:
            self._append_nullable_int("rank", p["rank"])
        if "popularity" in p:
            self._append_nullable_int("popularity", p["popularity"])
        if "genres" in p:
            self._append_string_list("genres", p["genres"])
        if "themes" in p:
            self._append_string_list("themes", p["themes"])
        if "demographics" in p:
            self._append_string_list("demographics", p["demographics"])
        if "studios" in p:
            self._append_string_list("studios", p["studios"])
        if "coverUrl" in p:
            self._append_nullable_str("coverUrl", p["coverUrl"])
        if "franchiseId" in p:
            self._append_nullable_str("franchiseId", p["franchiseId"])
        if "installmentOrder" in p:
            self._append_nullable_int("installmentOrder", p["installmentOrder"])
        if "isActive" in p:
            self._append_line(f"isActive={'true' if p['isActive'] else 'false'}")
        if "supersededByAnimeId" in p:
            self._append_nullable_int("supersededByAnimeId", p["supersededByAnimeId"])
        if "metadataSource" in p:
            self._append_nullable_str("metadataSource", p["metadataSource"])
        if "metadataUpdatedAt" in p:
            self._append_nullable_int("metadataUpdatedAt", p["metadataUpdatedAt"])

    def update_deactivation(self, d: Dict[str, Any]) -> None:
        self._append_line(f"D|{d['animeId']}")
        if "supersededByAnimeId" in d:
            self._append_nullable_int("supersededByAnimeId", d["supersededByAnimeId"])
        if "metadataSource" in d:
            self._append_nullable_str("metadataSource", d["metadataSource"])
        if "metadataUpdatedAt" in d:
            self._append_nullable_int("metadataUpdatedAt", d["metadataUpdatedAt"])

    def update_relation(self, rel: Dict[str, Any]) -> None:
        self._append_line(f"R|{rel['sourceAnimeId']}|{rel['targetAnimeId']}|{rel['relationType']}")
        self._append_nullable_str("franchiseId", rel.get("franchiseId"))
        self._append_nullable_int("relationOrder", rel.get("relationOrder"))
        self._append_nullable_str("metadataSource", rel["metadataSource"])
        self._append_nullable_int("metadataUpdatedAt", rel["metadataUpdatedAt"])

    def hex(self) -> str:
        return self._digest.hexdigest().lower()


def _format_java_double(value: float) -> str:
    # Match Java Double.toString for standard numbers (0.0 handled by caller).
    fval = float(value)
    if fval == 0.0:
        return "0.0"
    abs_val = abs(fval)
    if 1e-3 <= abs_val < 1e7:
        s = repr(fval)
        if "e" not in s and "E" not in s:
            return s if "." in s else f"{s}.0"
    # Java uses scientific notation with a decimal point in the significand and no leading zero in exponent
    s = repr(fval)
    if "e" in s or "E" in s:
        mant, exp_str = s.lower().split("e", 1)
        if "." not in mant:
            mant = f"{mant}.0"
        return f"{mant}E{int(exp_str)}"
    # Fallback for 1e-4 <= abs_val < 1e-3 where Python repr is decimal (e.g. 0.0005 -> 5.0E-4)
    sign = "-" if fval < 0 else ""
    digits_part = s.lstrip("-")
    if "." in digits_part:
        int_part, frac_part = digits_part.split(".", 1)
        if int_part == "0":
            trimmed = frac_part.lstrip("0")
            exp = -(len(frac_part) - len(trimmed) + 1)
            mant = trimmed[0] + ("." + trimmed[1:] if len(trimmed) > 1 else ".0")
            return f"{sign}{mant}E{exp}"
    return s


def compute_payload_sha256(operations: Dict[str, List[Dict[str, Any]]]) -> str:
    inserts_d = _CanonicalSectionDigest("I")
    patches_d = _CanonicalSectionDigest("P")
    deactivations_d = _CanonicalSectionDigest("D")
    relations_d = _CanonicalSectionDigest("R")

    for rec in operations["inserts"]:
        inserts_d.update_insert(rec)
    for rec in operations["patches"]:
        patches_d.update_patch(rec)
    for rec in operations["deactivations"]:
        deactivations_d.update_deactivation(rec)
    for rec in operations["relations"]:
        relations_d.update_relation(rec)

    combined = f"animend-delta-v1|{inserts_d.hex()}|{patches_d.hex()}|{deactivations_d.hex()}|{relations_d.hex()}"
    return sha256_hex_bytes(combined.encode("utf-8"))


PATCH_DIFF_FIELDS = (
    "title",
    "englishTitle",
    "japaneseTitle",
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
    "scoredBy",
    "members",
    "favorites",
    "rank",
    "popularity",
    "genres",
    "themes",
    "demographics",
    "studios",
    "coverUrl",
    "franchiseId",
    "installmentOrder",
    "isActive",
    "supersededByAnimeId",
    "metadataSource",
    "metadataUpdatedAt",
)


def _build_sparse_patch(prev: Dict[str, Any], curr: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    patch: Dict[str, Any] = {"animeId": curr["animeId"]}
    for field in PATCH_DIFF_FIELDS:
        if field == "coverUrl":
            # Only emit non-null coverUrl changes; explicit null would be ignored/preserved anyway.
            if curr["coverUrl"] is not None and curr["coverUrl"] != prev["coverUrl"]:
                patch["coverUrl"] = curr["coverUrl"]
        elif curr[field] != prev[field]:
            patch[field] = curr[field]
    return patch if len(patch) > 1 else None


def _compute_raw_diff(previous: Dict[str, Any], current: Dict[str, Any]) -> Dict[str, List[Dict[str, Any]]]:
    prev_map: Dict[int, Dict[str, Any]] = previous["entriesById"]
    curr_map: Dict[int, Dict[str, Any]] = current["entriesById"]

    inserts: List[Dict[str, Any]] = []
    patches: List[Dict[str, Any]] = []
    deactivations: List[Dict[str, Any]] = []

    for anime_id in sorted(set(prev_map.keys()) | set(curr_map.keys())):
        prev = prev_map.get(anime_id)
        curr = curr_map.get(anime_id)
        prev_included = prev is not None and prev["isActive"] and not is_excluded_non_anime_type(prev["type"])
        curr_included = curr is not None and curr["isActive"] and not is_excluded_non_anime_type(curr["type"])

        if prev is None and curr is not None and curr_included:
            inserts.append(curr)
        elif prev is not None and curr is None:
            if prev_included:
                deact: Dict[str, Any] = {"animeId": anime_id}
                if prev.get("metadataSource") is not None:
                    deact["metadataSource"] = prev["metadataSource"]
                deactivations.append(deact)
        elif prev is not None and curr is not None:
            if prev_included and not curr_included:
                deact = {"animeId": anime_id}
                if curr.get("supersededByAnimeId") != prev.get("supersededByAnimeId"):
                    deact["supersededByAnimeId"] = curr.get("supersededByAnimeId")
                if curr.get("metadataSource") != prev.get("metadataSource"):
                    deact["metadataSource"] = curr.get("metadataSource")
                if curr.get("metadataUpdatedAt") != prev.get("metadataUpdatedAt"):
                    deact["metadataUpdatedAt"] = curr.get("metadataUpdatedAt")
                deactivations.append(deact)
            elif curr_included:
                patch = _build_sparse_patch(prev, curr)
                if patch is not None:
                    patches.append(patch)

    prev_rels = previous["relationsByKey"]
    curr_rels = current["relationsByKey"]
    relations: List[Dict[str, Any]] = []
    for key in sorted(curr_rels.keys()):
        if key not in prev_rels or prev_rels[key] != curr_rels[key]:
            relations.append(curr_rels[key])

    return {
        "inserts": inserts,
        "patches": patches,
        "deactivations": deactivations,
        "relations": relations,
    }


def has_meaningful_changes(
    previous: Dict[str, Any],
    current: Dict[str, Any],
) -> Tuple[bool, Dict[str, List[Dict[str, Any]]]]:
    ops = _compute_raw_diff(previous, current)
    total_ops = (
        len(ops["inserts"])
        + len(ops["patches"])
        + len(ops["deactivations"])
        + len(ops["relations"])
    )
    return (total_ops > 0, ops)


def diff_snapshots(previous: Dict[str, Any], current: Dict[str, Any]) -> Dict[str, List[Dict[str, Any]]]:
    if current["catalogSequence"] <= previous["catalogSequence"]:
        raise CatalogPublisherError(
            f"Target catalogSequence ({current['catalogSequence']}) must be > "
            f"base catalogSequence ({previous['catalogSequence']})."
        )
    return _compute_raw_diff(previous, current)


def encode_delta_document(
    package_id: str,
    package_version: int,
    required_base_sequence: int,
    target_sequence: int,
    min_app_version_code: int,
    release_notes: str,
    operations: Dict[str, List[Dict[str, Any]]],
) -> bytes:
    payload_sha = compute_payload_sha256(operations)
    doc = {
        "manifest": {
            "format": DELTA_FORMAT_ID,
            "formatVersion": DELTA_FORMAT_VERSION,
            "packageId": package_id,
            "packageVersion": package_version,
            "requiredBaseCatalogVersion": required_base_sequence,
            "targetCatalogVersion": target_sequence,
            "minCompatibleAppVersionCode": min_app_version_code,
            "payloadSha256": payload_sha,
            "counts": {
                "inserts": len(operations["inserts"]),
                "patches": len(operations["patches"]),
                "deactivations": len(operations["deactivations"]),
                "relations": len(operations["relations"]),
            },
            "releaseNotes": release_notes,
        },
        "operations": {
            "inserts": operations["inserts"],
            "patches": operations["patches"],
            "deactivations": operations["deactivations"],
            "relations": operations["relations"],
        },
    }
    return (json.dumps(doc, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def validate_generated_output(
    output_dir: Path,
    manifest_name: str = MANIFEST_ASSET_NAME,
    max_manifest_bytes: int = DEFAULT_MAX_MANIFEST_BYTES,
    max_package_bytes: int = DEFAULT_MAX_PACKAGE_BYTES,
    allow_loopback_http: bool = False,
) -> Dict[str, Any]:
    manifest_path = output_dir / manifest_name
    if not manifest_path.is_file():
        raise CatalogPublisherError(f"Manifest file not found: {manifest_path}")
    manifest_bytes = manifest_path.read_bytes()
    if len(manifest_bytes) == 0 or len(manifest_bytes) > max_manifest_bytes:
        raise CatalogPublisherError(
            f"Manifest size {len(manifest_bytes)} bytes is out of bounds (1..{max_manifest_bytes})."
        )

    try:
        manifest = json.loads(manifest_bytes.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise CatalogPublisherError(f"Malformed manifest JSON: {exc}") from exc

    allowed_root = {
        "format",
        "manifestVersion",
        "latestCatalogSequence",
        "publishedAt",
        "releaseTag",
        "notes",
        "packages",
    }
    unknown_root = set(manifest.keys()) - allowed_root
    if unknown_root:
        raise CatalogPublisherError(f"Unknown manifest fields: {sorted(unknown_root)}")

    if manifest.get("format") != MANIFEST_FORMAT_ID:
        raise CatalogPublisherError(f"Invalid manifest format: {manifest.get('format')}")
    if manifest.get("manifestVersion") != MANIFEST_VERSION:
        raise CatalogPublisherError(f"Invalid manifestVersion: {manifest.get('manifestVersion')}")

    latest_seq = _clean_required_int(manifest.get("latestCatalogSequence"), "latestCatalogSequence", min_value=1)
    packages = manifest.get("packages")
    if not isinstance(packages, list) or not packages:
        raise CatalogPublisherError("Manifest 'packages' must be a non-empty array.")

    seen_pkg_ver: Set[Tuple[str, int]] = set()
    seen_base_seq: Set[int] = set()

    allowed_pkg_fields = {
        "packageId",
        "packageVersion",
        "deltaFormat",
        "deltaFormatVersion",
        "requiredBaseSequence",
        "targetSequence",
        "minAppVersionCode",
        "maxAppVersionCode",
        "assetName",
        "downloadUrl",
        "sizeBytes",
        "sha256",
    }

    for pkg in packages:
        if not isinstance(pkg, dict):
            raise CatalogPublisherError("Each manifest package entry must be a JSON object.")
        unknown_pkg = set(pkg.keys()) - allowed_pkg_fields
        if unknown_pkg:
            raise CatalogPublisherError(f"Unknown package descriptor fields: {sorted(unknown_pkg)}")

        pid = _clean_required_str(pkg.get("packageId"), "package.packageId")
        pver = _clean_required_int(pkg.get("packageVersion"), "package.packageVersion", min_value=1)
        if pkg.get("deltaFormat") != DELTA_FORMAT_ID:
            raise CatalogPublisherError(f"Invalid deltaFormat in package '{pid}': {pkg.get('deltaFormat')}")
        if pkg.get("deltaFormatVersion") != DELTA_FORMAT_VERSION:
            raise CatalogPublisherError(
                f"Invalid deltaFormatVersion in package '{pid}': {pkg.get('deltaFormatVersion')}"
            )

        req_base = _clean_required_int(pkg.get("requiredBaseSequence"), "package.requiredBaseSequence", min_value=1)
        target_seq = _clean_required_int(pkg.get("targetSequence"), "package.targetSequence", min_value=2)
        if target_seq <= req_base or target_seq > latest_seq:
            raise CatalogPublisherError(
                f"Package '{pid}' has invalid sequence range {req_base}->{target_seq} for latest={latest_seq}."
            )

        min_app = _clean_required_int(pkg.get("minAppVersionCode"), "package.minAppVersionCode", min_value=1)
        max_app = _clean_optional_int(pkg.get("maxAppVersionCode"), "package.maxAppVersionCode", min_value=min_app)

        asset_name = _clean_required_str(pkg.get("assetName"), "package.assetName")
        if not is_safe_asset_name(asset_name):
            raise CatalogPublisherError(f"Unsafe assetName '{asset_name}'.")

        download_url = _clean_required_str(pkg.get("downloadUrl"), "package.downloadUrl")
        if not (download_url.startswith("https://") or (allow_loopback_http and download_url.startswith("http://127.0.0.1"))):
            raise CatalogPublisherError(f"Package downloadUrl must use HTTPS: '{download_url}'.")

        size_bytes = _clean_required_int(pkg.get("sizeBytes"), "package.sizeBytes", min_value=1)
        if size_bytes > max_package_bytes:
            raise CatalogPublisherError(
                f"Package '{asset_name}' size {size_bytes} exceeds limit {max_package_bytes}."
            )

        sha = _clean_required_str(pkg.get("sha256"), "package.sha256")
        if not SHA256_RE.match(sha):
            raise CatalogPublisherError(f"Invalid SHA-256 '{sha}' in package '{pid}'.")

        if (pid, pver) in seen_pkg_ver:
            raise CatalogPublisherError(f"Duplicate package (packageId, packageVersion)=({pid}, {pver}).")
        seen_pkg_ver.add((pid, pver))
        if req_base in seen_base_seq:
            raise CatalogPublisherError(f"Duplicate requiredBaseSequence={req_base} in manifest.")
        seen_base_seq.add(req_base)

        # Verify actual delta file on disk
        delta_path = output_dir / asset_name
        if not delta_path.is_file():
            raise CatalogPublisherError(f"Missing declared delta asset file: {delta_path}")
        delta_bytes = delta_path.read_bytes()
        if len(delta_bytes) != size_bytes:
            raise CatalogPublisherError(
                f"Delta asset '{asset_name}' size mismatch: manifest={size_bytes}, actual={len(delta_bytes)}."
            )
        actual_file_sha = sha256_hex_bytes(delta_bytes)
        if actual_file_sha != sha.lower():
            raise CatalogPublisherError(
                f"Delta asset '{asset_name}' SHA-256 mismatch: manifest={sha}, actual={actual_file_sha}."
            )

        delta_doc = validate_delta_bytes(
            delta_bytes=delta_bytes,
            expected_package_id=pid,
            expected_package_version=pver,
            expected_base_seq=req_base,
            expected_target_seq=target_seq,
            expected_min_app=min_app,
        )
        payload_sha = str(delta_doc["manifest"]["payloadSha256"]).lower()
        if actual_file_sha == payload_sha:
            raise CatalogPublisherError(
                f"Package '{asset_name}' descriptor sha256 matches delta payloadSha256; "
                "file SHA-256 and canonical payload SHA-256 must remain distinct."
            )

    return manifest


def validate_delta_bytes(
    delta_bytes: bytes,
    expected_package_id: Optional[str] = None,
    expected_package_version: Optional[int] = None,
    expected_base_seq: Optional[int] = None,
    expected_target_seq: Optional[int] = None,
    expected_min_app: Optional[int] = None,
) -> Dict[str, Any]:
    try:
        doc = json.loads(delta_bytes.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise CatalogPublisherError(f"Malformed delta JSON: {exc}") from exc

    if not isinstance(doc, dict) or set(doc.keys()) != {"manifest", "operations"}:
        raise CatalogPublisherError("Delta root must contain exactly 'manifest' and 'operations'.")

    dm = doc["manifest"]
    ops = doc["operations"]
    if not isinstance(dm, dict) or not isinstance(ops, dict):
        raise CatalogPublisherError("Delta 'manifest' and 'operations' must be objects.")

    if dm.get("format") != DELTA_FORMAT_ID or dm.get("formatVersion") != DELTA_FORMAT_VERSION:
        raise CatalogPublisherError("Invalid delta format or formatVersion.")

    pid = _clean_required_str(dm.get("packageId"), "delta.manifest.packageId")
    pver = _clean_required_int(dm.get("packageVersion"), "delta.manifest.packageVersion", min_value=1)
    base_v = _clean_required_int(dm.get("requiredBaseCatalogVersion"), "delta.manifest.requiredBaseCatalogVersion", min_value=1)
    target_v = _clean_required_int(dm.get("targetCatalogVersion"), "delta.manifest.targetCatalogVersion", min_value=2)
    min_app = _clean_required_int(dm.get("minCompatibleAppVersionCode"), "delta.manifest.minCompatibleAppVersionCode", min_value=1)
    if target_v <= base_v:
        raise CatalogPublisherError("Delta targetCatalogVersion must exceed requiredBaseCatalogVersion.")
    if "releaseNotes" in dm and not isinstance(dm["releaseNotes"], str):
        raise CatalogPublisherError("delta.manifest.releaseNotes must be a non-null string.")

    if expected_package_id is not None and pid != expected_package_id:
        raise CatalogPublisherError(f"Delta packageId '{pid}' != manifest '{expected_package_id}'.")
    if expected_package_version is not None and pver != expected_package_version:
        raise CatalogPublisherError(f"Delta packageVersion {pver} != manifest {expected_package_version}.")
    if expected_base_seq is not None and base_v != expected_base_seq:
        raise CatalogPublisherError(f"Delta base {base_v} != manifest {expected_base_seq}.")
    if expected_target_seq is not None and target_v != expected_target_seq:
        raise CatalogPublisherError(f"Delta target {target_v} != manifest {expected_target_seq}.")
    if expected_min_app is not None and min_app != expected_min_app:
        raise CatalogPublisherError(f"Delta minApp {min_app} != manifest {expected_min_app}.")

    counts = dm.get("counts")
    if not isinstance(counts, dict):
        raise CatalogPublisherError("Delta manifest.counts must be an object.")
    for section in ("inserts", "patches", "deactivations", "relations"):
        if section not in ops or not isinstance(ops[section], list):
            raise CatalogPublisherError(f"Delta operations.{section} must be an array.")
        if counts.get(section) != len(ops[section]):
            raise CatalogPublisherError(
                f"Delta counts.{section}={counts.get(section)} != len(operations.{section})={len(ops[section])}."
            )

    allowed_patch_fields = {"animeId", *PATCH_DIFF_FIELDS}
    allowed_deact_fields = {"animeId", "supersededByAnimeId", "metadataSource", "metadataUpdatedAt"}
    non_blank_nullable_str_patch_fields = {"franchiseId", "metadataSource"}
    nullable_str_patch_fields = {
        "englishTitle", "japaneseTitle", "synopsis", "type", "source",
        "status", "duration", "rating", "season", "coverUrl",
    }
    non_neg_int_patch_fields = {"episodes", "scoredBy", "members", "favorites", "popularity", "installmentOrder", "metadataUpdatedAt"}
    pos_int_patch_fields = {"rank", "supersededByAnimeId"}

    normalized_patches: List[Dict[str, Any]] = []
    for p in ops["patches"]:
        if not isinstance(p, dict):
            raise CatalogPublisherError("Each patch entry must be a JSON object.")
        unknown_p = set(p.keys()) - allowed_patch_fields
        if unknown_p:
            raise CatalogPublisherError(f"Unknown patch fields: {sorted(unknown_p)}")
        aid = _clean_required_int(p.get("animeId"), "delta.patch.animeId", min_value=1)
        if len(p) <= 1:
            raise CatalogPublisherError(f"Delta patch for animeId={aid} modifies no fields.")
        norm_p: Dict[str, Any] = {"animeId": aid}
        if "title" in p:
            norm_p["title"] = _clean_required_str(p["title"], "delta.patch.title")
        for sf in nullable_str_patch_fields:
            if sf in p:
                norm_p[sf] = _clean_optional_str(p[sf], f"delta.patch.{sf}")
        for sf in non_blank_nullable_str_patch_fields:
            if sf in p:
                if p[sf] is not None and (not isinstance(p[sf], str) or not p[sf].strip()):
                    raise CatalogPublisherError(
                        f"delta.patch.{sf} must not be an empty string (use null to clear)."
                    )
                norm_p[sf] = p[sf].strip() if p[sf] is not None else None
        for inf in non_neg_int_patch_fields:
            if inf in p:
                norm_p[inf] = _clean_optional_int(p[inf], f"delta.patch.{inf}", min_value=0)
        for pif in pos_int_patch_fields:
            if pif in p:
                norm_p[pif] = _clean_optional_int(p[pif], f"delta.patch.{pif}", min_value=1)
        if "year" in p:
            norm_p["year"] = _clean_optional_int(p["year"], "delta.patch.year", min_value=1900, max_value=2100)
        if "score" in p:
            norm_p["score"] = _clean_optional_score(p["score"], "delta.patch.score")
        if "isActive" in p:
            if not isinstance(p["isActive"], bool):
                raise CatalogPublisherError("delta.patch.isActive must be boolean.")
            norm_p["isActive"] = p["isActive"]
        if "supersededByAnimeId" in norm_p and norm_p["supersededByAnimeId"] == aid:
            raise CatalogPublisherError(f"Patch animeId={aid} cannot supersede itself.")
        for lf in LIST_FIELDS:
            if lf in p:
                if not isinstance(p[lf], list):
                    raise CatalogPublisherError(f"delta.patch.{lf} must be a non-null array.")
                norm_p[lf] = _clean_string_list(p[lf], f"delta.patch.{lf}")
        normalized_patches.append(norm_p)

    normalized_deacts: List[Dict[str, Any]] = []
    for d in ops["deactivations"]:
        if not isinstance(d, dict):
            raise CatalogPublisherError("Each deactivation entry must be a JSON object.")
        unknown_d = set(d.keys()) - allowed_deact_fields
        if unknown_d:
            raise CatalogPublisherError(f"Unknown deactivation fields: {sorted(unknown_d)}")
        did = _clean_required_int(d.get("animeId"), "delta.deactivation.animeId", min_value=1)
        norm_d: Dict[str, Any] = {"animeId": did}
        if "supersededByAnimeId" in d:
            sup = _clean_optional_int(d["supersededByAnimeId"], "delta.deactivation.supersededByAnimeId", min_value=1)
            if sup is not None and sup == did:
                raise CatalogPublisherError(f"Deactivation animeId={did} cannot supersede itself.")
            norm_d["supersededByAnimeId"] = sup
        if "metadataSource" in d:
            ms = d["metadataSource"]
            if ms is not None and (not isinstance(ms, str) or not ms.strip()):
                raise CatalogPublisherError("delta.deactivation.metadataSource must not be empty string.")
            norm_d["metadataSource"] = ms.strip() if ms is not None else None
        if "metadataUpdatedAt" in d:
            norm_d["metadataUpdatedAt"] = _clean_optional_int(
                d["metadataUpdatedAt"], "delta.deactivation.metadataUpdatedAt", min_value=0
            )
        normalized_deacts.append(norm_d)

    normalized_ops = {
        "inserts": [normalize_entry(r, "delta.insert") for r in ops["inserts"]],
        "patches": normalized_patches,
        "deactivations": normalized_deacts,
        "relations": [normalize_relation(r, "delta.relation") for r in ops["relations"]],
    }
    for ins in normalized_ops["inserts"]:
        if is_excluded_non_anime_type(ins.get("type")):
            raise CatalogPublisherError(
                f"Delta insert animeId={ins['animeId']} violates non-anime exclusion rule (type={ins.get('type')})."
            )

    expected_payload_sha = _clean_required_str(dm.get("payloadSha256"), "delta.manifest.payloadSha256").lower()
    actual_payload_sha = compute_payload_sha256(normalized_ops)
    if expected_payload_sha != actual_payload_sha:
        raise CatalogPublisherError(
            f"Delta payloadSha256 mismatch: declared={expected_payload_sha}, computed={actual_payload_sha}."
        )
    return doc


def generate_release_bundle(
    previous_paths: Sequence[Path],
    current_path: Path,
    output_dir: Path,
    package_id_prefix: str,
    package_version: int,
    min_app_version_code: int,
    max_app_version_code: Optional[int],
    release_channel: str,
    release_tag: Optional[str],
    owner: str,
    repository: str,
    download_base_url: Optional[str],
    notes: str,
    published_at: Optional[str],
    max_package_bytes: int = DEFAULT_MAX_PACKAGE_BYTES,
    allow_empty_diff: bool = False,
    write_snapshot_state: bool = False,
    target_sequence_override: Optional[int] = None,
    max_shrink_fraction: Optional[float] = SHRINK_LIMIT,
    id_registry_path: Optional[Path] = None,
) -> Dict[str, Any]:
    if not previous_paths:
        raise CatalogPublisherError("At least one --previous snapshot file is required.")

    previous_snaps = [load_snapshot_or_csv(p) for p in previous_paths]
    current_snap = load_snapshot_or_csv(
        current_path,
        allow_missing_sequence=target_sequence_override is not None,
    )
    if id_registry_path is not None:
        validate_snapshot_against_id_registry(current_snap, id_registry_path)
    if target_sequence_override is not None:
        current_snap = dict(current_snap, catalogSequence=target_sequence_override)
    elif current_path.suffix.lower() == ".csv":
        highest_prev = max(s["catalogSequence"] for s in previous_snaps)
        current_snap = dict(current_snap, catalogSequence=highest_prev + 1)
    return generate_release_bundle_from_snapshots(
        previous_snaps=previous_snaps,
        current_snap=current_snap,
        output_dir=output_dir,
        package_id_prefix=package_id_prefix,
        package_version=package_version,
        min_app_version_code=min_app_version_code,
        max_app_version_code=max_app_version_code,
        release_channel=release_channel,
        release_tag=release_tag,
        owner=owner,
        repository=repository,
        download_base_url=download_base_url,
        notes=notes,
        published_at=published_at,
        max_package_bytes=max_package_bytes,
        allow_empty_diff=allow_empty_diff,
        write_snapshot_state=write_snapshot_state,
        max_shrink_fraction=max_shrink_fraction,
    )


def generate_release_bundle_from_snapshots(
    previous_snaps: Sequence[Dict[str, Any]],
    current_snap: Dict[str, Any],
    output_dir: Path,
    package_id_prefix: str,
    package_version: int,
    min_app_version_code: int,
    max_app_version_code: Optional[int],
    release_channel: str,
    release_tag: Optional[str],
    owner: str,
    repository: str,
    download_base_url: Optional[str],
    notes: str,
    published_at: Optional[str],
    max_package_bytes: int = DEFAULT_MAX_PACKAGE_BYTES,
    allow_empty_diff: bool = False,
    write_snapshot_state: bool = False,
    max_shrink_fraction: Optional[float] = SHRINK_LIMIT,
) -> Dict[str, Any]:
    if not previous_snaps:
        raise CatalogPublisherError("At least one previous snapshot is required.")

    if max_shrink_fraction is not None:
        latest_prev_snap = max(previous_snaps, key=lambda s: s["catalogSequence"])
        check_shrink_guard(latest_prev_snap, current_snap, limit=max_shrink_fraction)

    target_seq = current_snap["catalogSequence"]

    raw_tag = release_tag.strip() if release_tag else ""
    if not raw_tag:
        raw_tag = f"catalog-test-seq-{target_seq}" if release_channel == "test" else f"catalog-seq-{target_seq}"
    resolved_tag = validate_release_tag(raw_tag, release_channel)

    base_url = (
        download_base_url.rstrip("/")
        if download_base_url
        else f"https://github.com/{owner}/{repository}/releases/download/{resolved_tag}"
    )
    allow_loopback = base_url.startswith("http://127.0.0.1")

    output_dir.mkdir(parents=True, exist_ok=True)
    descriptors: List[Dict[str, Any]] = []
    seen_bases: Set[int] = set()
    delta_files: List[Path] = []

    for prev_snap in previous_snaps:
        base_seq = prev_snap["catalogSequence"]
        if base_seq in seen_bases:
            raise CatalogPublisherError(f"Duplicate base catalogSequence={base_seq} across --previous snapshots.")
        seen_bases.add(base_seq)

        operations = diff_snapshots(prev_snap, current_snap)
        total_ops = (
            len(operations["inserts"])
            + len(operations["patches"])
            + len(operations["deactivations"])
            + len(operations["relations"])
        )
        if total_ops == 0 and not allow_empty_diff:
            raise CatalogPublisherError(
                f"Diff from seq {base_seq} -> {target_seq} produced zero operations. "
                "Refusing to publish a no-op delta package (pass --allow-empty-diff to override)."
            )

        pkg_id = (
            f"{package_id_prefix}"
            if len(previous_snaps) == 1
            else f"{package_id_prefix}-{base_seq}-to-{target_seq}"
        )
        asset_name = f"{pkg_id}-v{package_version}-delta.json"
        if not is_safe_asset_name(asset_name):
            raise CatalogPublisherError(f"Generated unsafe delta asset name '{asset_name}'.")

        delta_bytes = encode_delta_document(
            package_id=pkg_id,
            package_version=package_version,
            required_base_sequence=base_seq,
            target_sequence=target_seq,
            min_app_version_code=min_app_version_code,
            release_notes=notes,
            operations=operations,
        )
        if len(delta_bytes) > max_package_bytes:
            raise CatalogPublisherError(
                f"Generated delta '{asset_name}' size {len(delta_bytes)} exceeds limit {max_package_bytes}."
            )

        delta_path = output_dir / asset_name
        delta_path.write_bytes(delta_bytes)
        delta_files.append(delta_path)

        descriptors.append(
            {
                "packageId": pkg_id,
                "packageVersion": package_version,
                "deltaFormat": DELTA_FORMAT_ID,
                "deltaFormatVersion": DELTA_FORMAT_VERSION,
                "requiredBaseSequence": base_seq,
                "targetSequence": target_seq,
                "minAppVersionCode": min_app_version_code,
                "maxAppVersionCode": max_app_version_code,
                "assetName": asset_name,
                "downloadUrl": f"{base_url}/{asset_name}",
                "sizeBytes": len(delta_bytes),
                "sha256": sha256_hex_bytes(delta_bytes),
            }
        )

    descriptors.sort(key=lambda d: d["requiredBaseSequence"])
    resolved_published_at = (
        published_at.strip()
        if published_at and published_at.strip()
        else datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    )
    manifest = {
        "format": MANIFEST_FORMAT_ID,
        "manifestVersion": MANIFEST_VERSION,
        "latestCatalogSequence": target_seq,
        "publishedAt": resolved_published_at,
        "releaseTag": resolved_tag,
        "notes": notes,
        "packages": descriptors,
    }

    manifest_path = output_dir / MANIFEST_ASSET_NAME
    manifest_bytes = (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    manifest_path.write_bytes(manifest_bytes)

    validate_generated_output(
        output_dir=output_dir,
        max_package_bytes=max_package_bytes,
        allow_loopback_http=allow_loopback,
    )

    result = {
        "releaseTag": resolved_tag,
        "prerelease": release_channel == "test",
        "manifestPath": str(manifest_path),
        "manifestSha256": sha256_hex_bytes(manifest_bytes),
        "deltaFiles": [str(p) for p in delta_files],
        "manifest": manifest,
    }
    if write_snapshot_state:
        snap_path, snap_sha_path = write_snapshot_state_files(
            snapshot=current_snap,
            target_sequence=target_seq,
            output_dir=output_dir,
        )
        result["snapshotStatePath"] = str(snap_path)
        result["snapshotStateSha256Path"] = str(snap_sha_path)
    return result


def fetch_url_bytes(
    url: str,
    max_bytes: int = DEFAULT_MAX_PACKAGE_BYTES,
    allow_loopback_http: bool = False,
) -> bytes:
    clean = url.strip()
    if not (clean.startswith("https://") or (allow_loopback_http and clean.startswith("http://127.0.0.1"))):
        raise CatalogPublisherError(f"Refusing non-HTTPS URL '{clean}'.")
    headers = {"Accept": "application/octet-stream, application/json", "User-Agent": "AniMend-CatalogPublisher/1.0"}
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token and clean.startswith("https://api.github.com/"):
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(clean, headers=headers)
    with urllib.request.urlopen(req, timeout=20) as resp:
        data = resp.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise CatalogPublisherError(f"Downloaded asset from '{clean}' exceeded {max_bytes} bytes.")
    return data


def fetch_release_asset_bytes(url: str) -> bytes:
    clean = url.strip().split("?", 1)[0]
    limit = (
        DEFAULT_MAX_SNAPSHOT_STATE_BYTES
        if clean.endswith(f"/{SNAPSHOT_STATE_ASSET_NAME}") or clean.endswith(SNAPSHOT_STATE_ASSET_NAME)
        else DEFAULT_MAX_PACKAGE_BYTES
    )
    return fetch_url_bytes(url, max_bytes=limit)


def fetch_github_releases(owner: str, repository: str, per_page: int = 30) -> List[Dict[str, Any]]:
    url = f"https://api.github.com/repos/{owner}/{repository}/releases?per_page={per_page}"
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "AniMend-CatalogPublisher/1.0"}
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
            if not isinstance(payload, list):
                raise CatalogPublisherError("GitHub Releases API response must be a JSON array.")
            return payload
    except urllib.error.HTTPError as http_err:
        if http_err.code == 404:
            return []
        raise CatalogPublisherError(
            f"GitHub Releases API failed with HTTP {http_err.code}"
        ) from http_err


def check_existing_releases(
    releases: Sequence[Dict[str, Any]],
    target_tag: str,
    target_sequence: int,
    channel: str,
) -> Dict[str, Any]:
    highest_same_channel_seq = 0
    for rel in releases:
        tag = str(rel.get("tag_name") or "").strip()
        if tag == target_tag:
            raise CatalogPublisherError(
                f"GitHub Release with tag '{target_tag}' already exists. Refusing to overwrite or duplicate."
            )
        if rel.get("draft"):
            continue
        is_rel_test = bool(rel.get("prerelease")) or is_test_or_prerelease_tag(tag)
        if channel == "production" and is_rel_test:
            continue
        if channel == "test" and not is_rel_test:
            continue
        has_manifest = any(
            isinstance(a, dict) and a.get("name") == MANIFEST_ASSET_NAME
            for a in (rel.get("assets") or [])
        )
        if not has_manifest:
            continue
        # Extract sequence hint from tag `...-seq-<N>` if present
        m = re.search(r"seq-(\d+)$", tag)
        if m:
            highest_same_channel_seq = max(highest_same_channel_seq, int(m.group(1)))

    if target_sequence <= highest_same_channel_seq:
        raise CatalogPublisherError(
            f"Target sequence {target_sequence} must exceed highest published {channel} "
            f"catalogue sequence ({highest_same_channel_seq})."
        )
    return {
        "ok": True,
        "highestExistingSequence": highest_same_channel_seq,
        "targetSequence": target_sequence,
        "targetTag": target_tag,
    }


def _build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="AniMend catalogue delta generator and validator")
    sub = parser.add_subparsers(dest="command", required=True)

    gen = sub.add_parser("generate", help="Generate and validate delta package(s) and manifest from snapshots or Wikidata CSVs")
    gen.add_argument("--previous", action="append", required=True, type=Path, help="Previous snapshot JSON or CSV path (repeatable for multi-base upgrade support)")
    gen.add_argument("--current", required=True, type=Path, help="Target snapshot JSON or Wikidata CSV path")
    gen.add_argument("--output-dir", required=True, type=Path, help="Directory to write delta and manifest assets")
    gen.add_argument("--package-id", required=True, help="Package ID (used as prefix when multiple --previous provided)")
    gen.add_argument("--package-version", type=int, default=1, help="Package version (>= 1)")
    gen.add_argument("--min-app-version-code", type=int, default=3, help="Minimum supported Android versionCode")
    gen.add_argument("--max-app-version-code", type=int, default=None, help="Optional maximum supported Android versionCode")
    gen.add_argument("--release-channel", choices=("test", "production"), default="test")
    gen.add_argument("--release-tag", default="", help="Optional explicit release tag")
    gen.add_argument("--owner", default="Realhalimhote")
    gen.add_argument("--repository", default="Animend-2.0")
    gen.add_argument("--download-base-url", default="", help="Override base URL for package downloadUrl")
    gen.add_argument("--notes", default="Wikidata CC0 incremental catalogue update.")
    gen.add_argument("--published-at", default="", help="Optional ISO-8601 UTC timestamp")
    gen.add_argument("--max-package-bytes", type=int, default=DEFAULT_MAX_PACKAGE_BYTES)
    gen.add_argument("--allow-empty-diff", action="store_true")
    gen.add_argument("--write-snapshot-state", action="store_true", help="Write canonical snapshot state asset alongside manifest and deltas")
    gen.add_argument("--target-sequence", type=int, default=None, help="Optional explicit target catalogSequence override")
    gen.add_argument("--id-registry", type=Path, default=None, help="Optional animend_ids.csv path to validate ID permanence")

    val = sub.add_parser("validate", help="Validate generated manifest and delta package assets on disk")
    val.add_argument("--output-dir", required=True, type=Path)
    val.add_argument("--allow-loopback-http", action="store_true")

    chk = sub.add_parser("check-release-state", help="Verify GitHub Releases has no duplicate tag or newer sequence")
    chk.add_argument("--releases-json", type=Path, default=None, help="Optional local releases JSON file (otherwise fetches GitHub API)")
    chk.add_argument("--owner", default="Realhalimhote")
    chk.add_argument("--repository", default="Animend-2.0")
    chk.add_argument("--target-tag", required=True)
    chk.add_argument("--target-sequence", type=int, required=True)
    chk.add_argument("--release-channel", choices=("test", "production"), default="test")

    rec = sub.add_parser("recover-state", help="Recover previous successful catalogue snapshot and sequence from GitHub Releases")
    rec.add_argument("--releases-json", type=Path, default=None, help="Optional local releases JSON file")
    rec.add_argument("--owner", default="Realhalimhote")
    rec.add_argument("--repository", default="Animend-2.0")
    rec.add_argument("--release-channel", choices=("test", "production"), default="production")
    rec.add_argument("--baseline-snapshot", type=Path, default=None)
    rec.add_argument("--max-base-snapshots", type=int, default=4)
    rec.add_argument("--output-dir", type=Path, required=True)

    pln = sub.add_parser("plan", help="Evaluate provenance gate, recover state, diff snapshots, and plan manual release run")
    pln.add_argument("--trigger-type", choices=("manual", "workflow_run"), default="manual")
    pln.add_argument("--auto-publish-enabled-var", default="")
    pln.add_argument("--publish-config", type=Path, default=None)
    pln.add_argument("--previous-id-registry", type=Path, default=None)
    pln.add_argument("--policy-file", type=Path, default=DEFAULT_POLICY_PATH)
    pln.add_argument("--releases-json", type=Path, default=None)
    pln.add_argument("--previous", action="append", type=Path, default=[])
    pln.add_argument("--current", type=Path, default=None)
    pln.add_argument("--baseline-snapshot", type=Path, default=None)
    pln.add_argument("--output-dir", type=Path, required=True)
    pln.add_argument("--report-out", type=Path, required=True)
    pln.add_argument("--package-id", default="catalog-delta")
    pln.add_argument("--package-version", type=int, default=1)
    pln.add_argument("--min-app-version-code", type=int, default=3)
    pln.add_argument("--max-app-version-code", type=int, default=None)
    pln.add_argument("--release-channel", choices=("test", "production"), default="production")
    pln.add_argument("--release-tag", default="")
    pln.add_argument("--owner", default="Realhalimhote")
    pln.add_argument("--repository", default="Animend-2.0")
    pln.add_argument("--download-base-url", default="")
    pln.add_argument("--notes", default="Wikidata CC0 incremental catalogue update.")
    pln.add_argument("--published-at", default="")
    pln.add_argument("--dry-run", action="store_true")
    pln.add_argument("--no-dry-run", dest="dry_run", action="store_false")
    pln.set_defaults(dry_run=True)
    pln.add_argument("--production-approval-var", default="")
    pln.add_argument("--manual-confirm-phrase", default="")
    pln.add_argument("--allow-empty-diff", action="store_true")
    pln.add_argument("--auto-sequence", action="store_true")
    pln.add_argument("--write-snapshot-state", action="store_true")
    pln.add_argument("--source-mode", choices=("auto", "wikidata", "snapshot"), default="auto")
    pln.add_argument("--catalogue-csv", type=Path, default=None)
    pln.add_argument("--baseline-csv", type=Path, default=None)
    pln.add_argument("--id-registry", type=Path, default=None)

    sm = sub.add_parser("render-summary", help="Render Markdown summary from a plan_report.json file")
    sm.add_argument("--report", type=Path, required=True)
    sm.add_argument("--outcome-override", default="")
    sm.add_argument("--reason-override", default="")

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    tools_dir = str(Path(__file__).resolve().parent)
    if tools_dir not in sys.path:
        sys.path.insert(0, tools_dir)

    parser = _build_arg_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "generate":
            summary = generate_release_bundle(
                previous_paths=args.previous,
                current_path=args.current,
                output_dir=args.output_dir,
                package_id_prefix=args.package_id,
                package_version=args.package_version,
                min_app_version_code=args.min_app_version_code,
                max_app_version_code=args.max_app_version_code,
                release_channel=args.release_channel,
                release_tag=args.release_tag or None,
                owner=args.owner,
                repository=args.repository,
                download_base_url=args.download_base_url or None,
                notes=args.notes,
                published_at=args.published_at or None,
                max_package_bytes=args.max_package_bytes,
                allow_empty_diff=args.allow_empty_diff,
                write_snapshot_state=args.write_snapshot_state,
                target_sequence_override=args.target_sequence,
                id_registry_path=args.id_registry,
            )
            print(json.dumps(summary, indent=2))
            return 0
        if args.command == "validate":
            manifest = validate_generated_output(
                output_dir=args.output_dir,
                allow_loopback_http=args.allow_loopback_http,
            )
            print(
                json.dumps(
                    {
                        "valid": True,
                        "latestCatalogSequence": manifest["latestCatalogSequence"],
                        "releaseTag": manifest.get("releaseTag"),
                        "packageCount": len(manifest["packages"]),
                    },
                    indent=2,
                )
            )
            return 0
        if args.command == "check-release-state":
            if args.releases_json is not None:
                releases = json.loads(args.releases_json.read_text(encoding="utf-8"))
            else:
                releases = fetch_github_releases(args.owner, args.repository)
            result = check_existing_releases(
                releases=releases,
                target_tag=args.target_tag,
                target_sequence=args.target_sequence,
                channel=args.release_channel,
            )
            print(json.dumps(result, indent=2))
            return 0
        if args.command == "recover-state":
            import catalog_release_planner as planner

            releases = (
                json.loads(args.releases_json.read_text(encoding="utf-8"))
                if args.releases_json is not None
                else fetch_github_releases(args.owner, args.repository)
            )
            recovered = planner.recover_previous_state_from_releases(
                releases=releases,
                channel=args.release_channel,
                asset_fetcher=fetch_release_asset_bytes,
                max_base_snapshots=args.max_base_snapshots,
                fallback_baseline_path=args.baseline_snapshot,
                write_dir=args.output_dir,
            )
            print(json.dumps({k: v for k, v in recovered.items() if k not in ("latestSnapshot", "baseSnapshots")}, indent=2))
            return 0 if recovered["status"] != "corrupted" else 1
        if args.command == "plan":
            import catalog_release_planner as planner

            releases = (
                json.loads(args.releases_json.read_text(encoding="utf-8"))
                if args.releases_json is not None
                else fetch_github_releases(args.owner, args.repository)
            )
            report = planner.run_publisher_plan(
                trigger_type=args.trigger_type,
                policy_path=args.policy_file,
                releases=releases,
                previous_paths=args.previous,
                current_path=args.current,
                baseline_snapshot_path=args.baseline_snapshot,
                output_dir=args.output_dir,
                package_id_prefix=args.package_id,
                package_version=args.package_version,
                min_app_version_code=args.min_app_version_code,
                max_app_version_code=args.max_app_version_code,
                release_channel=args.release_channel,
                release_tag=args.release_tag or None,
                owner=args.owner,
                repository=args.repository,
                download_base_url=args.download_base_url or None,
                notes=args.notes,
                published_at=args.published_at or None,
                dry_run=args.dry_run,
                production_approval_var=args.production_approval_var,
                manual_confirm_phrase=args.manual_confirm_phrase,
                allow_empty_diff=args.allow_empty_diff,
                auto_sequence=args.auto_sequence,
                write_snapshot_state=args.write_snapshot_state,
                asset_fetcher=fetch_release_asset_bytes,
                source_mode=args.source_mode,
                catalogue_csv_path=args.catalogue_csv,
                baseline_csv_path=args.baseline_csv,
                id_registry_path=args.id_registry,
                auto_publish_enabled_var=args.auto_publish_enabled_var,
                publish_config_path=args.publish_config,
                previous_id_registry_path=args.previous_id_registry,
            )
            args.report_out.parent.mkdir(parents=True, exist_ok=True)
            args.report_out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(report, indent=2))
            return 0
        if args.command == "render-summary":
            import catalog_release_planner as planner

            report = json.loads(args.report.read_text(encoding="utf-8"))
            if args.outcome_override:
                report["publicationOutcome"] = args.outcome_override
            if args.reason_override:
                report["outcomeReason"] = args.reason_override
            print(planner.render_markdown_summary(report))
            return 0
    except CatalogPublisherError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
