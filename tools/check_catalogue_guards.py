#!/usr/bin/env python3
"""Guard checks for AniMend's bundled dataset and automated catalogue publishing.

Checks:
- At least 5000 rows (configurable for unit tests).
- Every row with genre Hentai or Erotica has rating "Rx - Hentai".
- No "Written by MAL Rewrite" text anywhere in any row.
- No myanimelist.net or anilist.co URLs anywhere in any row.

Also provides reusable publish-time guards for Part M:
- Source policy approval fields are non-empty.
- Row count did not shrink by more than 5%.
- No more than 1500 changed rows (inserts + patches + deactivations).
- AniMend IDs unchanged for existing QIDs.
- Delta is non-empty.
- catalogue_publish_config.json minAppVersionCode is a positive integer (not null).
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

MIN_CATALOGUE_ROWS = 5000
MAX_SHRINK_FRACTION = 0.05
MAX_CHANGED_ROWS = 1500
REQUIRED_ADULT_RATING = "Rx - Hentai"
ADULT_GENRES = frozenset({"hentai", "erotica"})
FORBIDDEN_TEXT_SUBSTRINGS = (
    "written by mal rewrite",
    "myanimelist.net",
    "anilist.co",
)
REQUIRED_POLICY_APPROVAL_FIELDS = (
    "sourceId",
    "sourceName",
    "licenseId",
    "approvedAt",
    "approvedBy",
)
DEFAULT_DATASET_PATH = Path("app/src/main/assets/anime_full_dataset.csv")
DEFAULT_PUBLISH_CONFIG_PATH = Path("tools/catalogue_publish_config.json")


def _parse_genres_cell(raw: str) -> List[str]:
    text = (raw or "").strip()
    if not text:
        return []
    if text.startswith("["):
        try:
            parsed = json.loads(text)
            if isinstance(parsed, list):
                return [str(x).strip() for x in parsed if str(x).strip()]
        except json.JSONDecodeError:
            pass
    sep = "|" if "|" in text else ","
    return [part.strip() for part in text.split(sep) if part.strip()]


def _has_adult_genre(genres: Iterable[str]) -> bool:
    return any(g.strip().lower() in ADULT_GENRES for g in genres)


def _find_forbidden_text(values: Iterable[str]) -> List[str]:
    hits: List[str] = []
    for val in values:
        if not val:
            continue
        low = val.lower()
        for needle in FORBIDDEN_TEXT_SUBSTRINGS:
            if needle in low and needle not in hits:
                hits.append(needle)
    return hits


def check_csv_guards(
    csv_path: Path,
    min_rows: int = MIN_CATALOGUE_ROWS,
) -> Tuple[bool, List[str], int]:
    """Validate a catalogue CSV file against Part K.3 guards.

    Returns ``(ok, errors, valid_row_count)``.
    """
    errors: List[str] = []
    if not csv_path.is_file():
        return False, [f"Dataset CSV file not found: {csv_path}"], 0

    valid_ids = set()
    rx_violations: List[str] = []
    forbidden_hits: List[str] = []

    with csv_path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        for row_num, row in enumerate(reader, start=2):
            raw_id = (row.get("anime_id") or "").strip()
            title = (row.get("title") or "").strip()
            try:
                aid = int(float(raw_id))
            except ValueError:
                aid = -1
            if aid > 0 and title:
                valid_ids.add(aid)

            genres = _parse_genres_cell(row.get("genres") or "")
            rating = (row.get("rating") or "").strip()
            if _has_adult_genre(genres) and rating != REQUIRED_ADULT_RATING:
                if len(rx_violations) < 10:
                    rx_violations.append(
                        f"row {row_num} (anime_id={raw_id or '?'}, title={title!r}) has rating {rating!r}, expected {REQUIRED_ADULT_RATING!r}"
                    )

            row_hits = _find_forbidden_text(v for v in row.values() if isinstance(v, str))
            if row_hits:
                for hit in row_hits:
                    if len(forbidden_hits) < 10:
                        forbidden_hits.append(f"row {row_num} (anime_id={raw_id or '?'}): contains {hit!r}")

    row_count = len(valid_ids)
    if row_count < min_rows:
        errors.append(
            f"Row count guard failed: expected at least {min_rows} valid unique rows, found {row_count}."
        )
    if rx_violations:
        errors.append(
            f"Rx tagging guard failed ({len(rx_violations)}+ violation(s)): " + "; ".join(rx_violations)
        )
    if forbidden_hits:
        errors.append(
            f"MAL/AniList contamination guard failed ({len(forbidden_hits)}+ hit(s)): " + "; ".join(forbidden_hits)
        )
    return len(errors) == 0, errors, row_count


def check_snapshot_guards(
    snapshot: Dict[str, Any],
    min_rows: int = MIN_CATALOGUE_ROWS,
) -> Tuple[bool, List[str]]:
    """Validate an in-memory publisher snapshot against Part M content guards."""
    errors: List[str] = []
    entries = snapshot.get("entriesById") or {}
    row_count = len(entries)
    if row_count < min_rows:
        errors.append(
            f"Row count guard failed: expected at least {min_rows} rows, found {row_count}."
        )

    rx_violations: List[str] = []
    forbidden_hits: List[str] = []

    for aid, entry in entries.items():
        if not isinstance(entry, dict):
            continue
        genres = entry.get("genres") or []
        if isinstance(genres, str):
            genres = _parse_genres_cell(genres)
        rating = str(entry.get("rating") or "").strip()
        if _has_adult_genre(genres) and rating != REQUIRED_ADULT_RATING:
            if len(rx_violations) < 10:
                rx_violations.append(
                    f"animeId={aid} has rating {rating!r}, expected {REQUIRED_ADULT_RATING!r}"
                )

        str_values: List[str] = []
        for val in entry.values():
            if isinstance(val, str):
                str_values.append(val)
            elif isinstance(val, list):
                str_values.extend(x for x in val if isinstance(x, str))
        row_hits = _find_forbidden_text(str_values)
        for hit in row_hits:
            if len(forbidden_hits) < 10:
                forbidden_hits.append(f"animeId={aid}: contains {hit!r}")

    if rx_violations:
        errors.append(
            f"Rx tagging guard failed: " + "; ".join(rx_violations)
        )
    if forbidden_hits:
        errors.append(
            f"MAL/AniList contamination guard failed: " + "; ".join(forbidden_hits)
        )
    return len(errors) == 0, errors


def check_policy_approval_fields(policy: Dict[str, Any]) -> Tuple[bool, List[str]]:
    """Verify source policy approval fields are present and non-empty."""
    errors: List[str] = []
    audit = policy.get("provenanceAudit") if isinstance(policy.get("provenanceAudit"), dict) else {}
    missing = [
        key
        for key in REQUIRED_POLICY_APPROVAL_FIELDS
        if not (isinstance(audit.get(key), str) and audit[key].strip())
    ]
    if missing:
        errors.append(
            "Source policy approval fields are missing or empty: " + ", ".join(missing) + "."
        )
    if policy.get("productionPublishingEnabled") is not True:
        errors.append("Source policy productionPublishingEnabled is not true.")
    if str(audit.get("status") or "").strip().lower() != "approved":
        errors.append(f"Source policy provenanceAudit.status is '{audit.get('status')}', expected 'approved'.")
    return len(errors) == 0, errors


def check_publish_config(config_path: Path) -> Tuple[bool, Optional[int], List[str]]:
    """Load tools/catalogue_publish_config.json and verify minAppVersionCode is set."""
    if not config_path.is_file():
        return False, None, [f"Publish config file missing: {config_path}."]
    try:
        data = json.loads(config_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        return False, None, [f"Malformed publish config {config_path}: {exc}."]
    if not isinstance(data, dict):
        return False, None, [f"Publish config {config_path} must be a JSON object."]

    raw_min = data.get("minAppVersionCode")
    if raw_min is None:
        return (
            False,
            None,
            ["Auto-publish refused: minAppVersionCode in tools/catalogue_publish_config.json is null."],
        )
    if isinstance(raw_min, bool) or not isinstance(raw_min, int) or raw_min < 1:
        return (
            False,
            None,
            [f"Auto-publish refused: minAppVersionCode must be a positive integer, got {raw_min!r}."],
        )
    return True, raw_min, []


def load_id_registry_map(registry_path: Path) -> Dict[str, int]:
    """Return mapping of ``wikidata_qid -> animend_id`` from animend_ids.csv."""
    mapping: Dict[str, int] = {}
    with registry_path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        for row in reader:
            qid = (row.get("wikidata_qid") or "").strip()
            raw_id = (row.get("animend_id") or "").strip()
            if not qid or not raw_id:
                continue
            mapping[qid] = int(raw_id)
    return mapping


def check_id_registry_unchanged(
    previous_map: Dict[str, int],
    current_map: Dict[str, int],
) -> Tuple[bool, List[str]]:
    """Verify existing QIDs kept their exact AniMend ID."""
    errors: List[str] = []
    changed: List[str] = []
    for qid, prev_id in previous_map.items():
        if qid in current_map and current_map[qid] != prev_id:
            if len(changed) < 10:
                changed.append(f"{qid}: {prev_id} -> {current_map[qid]}")
        elif qid not in current_map:
            if len(changed) < 10:
                changed.append(f"{qid}: {prev_id} -> missing")
    if changed:
        errors.append(
            "AniMend ID permanence guard failed for existing QID(s): " + "; ".join(changed)
        )
    return len(errors) == 0, errors


def check_shrink_fraction(
    previous_count: int,
    current_count: int,
    max_shrink_fraction: float = MAX_SHRINK_FRACTION,
) -> Tuple[bool, List[str]]:
    if previous_count <= 0:
        return True, []
    min_allowed = previous_count * (1.0 - max_shrink_fraction)
    if current_count < min_allowed:
        drop_pct = ((previous_count - current_count) / previous_count) * 100.0
        return (
            False,
            [
                f"Shrink guard failed: row count dropped from {previous_count} to {current_count} "
                f"({drop_pct:.2f}% > {max_shrink_fraction * 100.0:.1f}% limit)."
            ],
        )
    return True, []


def check_changed_rows_limit(
    operation_counts: Dict[str, int],
    max_changed_rows: int = MAX_CHANGED_ROWS,
) -> Tuple[bool, List[str]]:
    inserts = int(operation_counts.get("inserts", 0))
    patches = int(operation_counts.get("patches", 0))
    deactivations = int(operation_counts.get("deactivations", 0))
    changed = inserts + patches + deactivations
    if changed > max_changed_rows:
        return (
            False,
            [
                f"Changed-row guard failed: {changed} changed rows "
                f"(inserts={inserts}, patches={patches}, deactivations={deactivations}) "
                f"exceeds limit {max_changed_rows}."
            ],
        )
    return True, []


def check_delta_non_empty(operation_counts: Dict[str, int]) -> Tuple[bool, List[str]]:
    total = sum(
        int(operation_counts.get(k, 0))
        for k in ("inserts", "patches", "deactivations", "relations")
    )
    if total <= 0:
        return False, ["Empty-delta guard failed: delta contains zero operations."]
    return True, []


def evaluate_auto_publish_guards(
    *,
    policy: Dict[str, Any],
    previous_count: int,
    current_snapshot: Dict[str, Any],
    operation_counts: Dict[str, int],
    previous_id_map: Optional[Dict[str, int]] = None,
    current_id_map: Optional[Dict[str, int]] = None,
    min_rows: int = MIN_CATALOGUE_ROWS,
    max_shrink_fraction: float = MAX_SHRINK_FRACTION,
    max_changed_rows: int = MAX_CHANGED_ROWS,
) -> Tuple[bool, List[str]]:
    """Run all 8 Part M publish guards and return ``(all_ok, failure_reasons)``."""
    reasons: List[str] = []

    _, err = check_policy_approval_fields(policy)
    reasons.extend(err)

    current_count = len(current_snapshot.get("entriesById") or {})
    _, err = check_shrink_fraction(previous_count, current_count, max_shrink_fraction=max_shrink_fraction)
    reasons.extend(err)

    _, err = check_changed_rows_limit(operation_counts, max_changed_rows=max_changed_rows)
    reasons.extend(err)

    _, err = check_snapshot_guards(current_snapshot, min_rows=min_rows)
    reasons.extend(err)

    if previous_id_map is not None and current_id_map is not None:
        _, err = check_id_registry_unchanged(previous_id_map, current_id_map)
        reasons.extend(err)

    _, err = check_delta_non_empty(operation_counts)
    reasons.extend(err)

    return len(reasons) == 0, reasons


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify AniMend catalogue dataset guards."
    )
    parser.add_argument(
        "csv_path",
        nargs="?",
        type=Path,
        default=DEFAULT_DATASET_PATH,
        help="Path to anime CSV file (default: app/src/main/assets/anime_full_dataset.csv)",
    )
    parser.add_argument(
        "--min-rows",
        type=int,
        default=MIN_CATALOGUE_ROWS,
        help=f"Minimum valid unique rows required (default: {MIN_CATALOGUE_ROWS})",
    )
    args = parser.parse_args(argv)
    ok, errors, count = check_csv_guards(args.csv_path, min_rows=args.min_rows)
    if not ok:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1
    print(f"Catalogue guards passed: {count} unique valid rows checked in {args.csv_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
