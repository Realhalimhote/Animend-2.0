#!/usr/bin/env python3
"""Offline unit tests for tools/collate_catalogue.py using a faked sparql()."""

from __future__ import annotations

import csv
import datetime as dt
import io
import json
import sys
import tempfile
import unittest
import urllib.error
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import collate_catalogue as cc  # noqa: E402


FIXED_TODAY = dt.date(2026, 6, 15)


def _b(value: str) -> Dict[str, str]:
    return {"type": "literal", "value": value}


def _uri(value: str) -> Dict[str, str]:
    return {"type": "uri", "value": value}


def _sparql_response(bindings: List[Dict[str, Any]]) -> Dict[str, Any]:
    return {"results": {"bindings": bindings}}


class FakeWikidata:
    """In-memory SPARQL responder returning deterministic Wikidata JSON."""

    def __init__(
        self,
        class_members: Optional[List[Tuple[str, str]]] = None,
        p4086_qids: Optional[List[str]] = None,
        details: Optional[Dict[str, List[Dict[str, Any]]]] = None,
    ) -> None:
        self.class_members = class_members or []
        self.p4086_qids = p4086_qids or []
        self.details = details or {}
        self.queries: List[str] = []

    def __call__(self, query: str) -> Dict[str, Any]:
        self.queries.append(query)
        if "VALUES ?cls" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "cls": _uri(f"http://www.wikidata.org/entity/{cls_qid}"),
                    }
                    for qid, cls_qid in self.class_members
                ]
            )
        if "wdt:P4086" in query:
            return _sparql_response(
                [
                    {"item": _uri(f"http://www.wikidata.org/entity/{qid}")}
                    for qid in self.p4086_qids
                ]
            )
        if "VALUES ?item" in query:
            bindings: List[Dict[str, Any]] = []
            for qid, item_rows in self.details.items():
                if f"wd:{qid} " in query or f"wd:{qid}}}" in query or query.endswith(f"wd:{qid}"):
                    bindings.extend(item_rows)
            return _sparql_response(bindings)
        raise AssertionError(f"Unexpected SPARQL query:\n{query}")


def _make_item_bindings(
    qid: str,
    *,
    en: Optional[str] = None,
    mul: Optional[str] = None,
    ja: Optional[str] = None,
    classes: Sequence[Tuple[str, str]] = (),
    episodes: Sequence[str] = (),
    durations: Sequence[Tuple[str, str]] = (),  # (amount, unit_qid)
    studios: Sequence[str] = (),
    genres: Sequence[str] = (),
    sitelinks: Optional[int] = None,
    start_dates: Sequence[Tuple[str, str]] = (),  # (iso, precision)
    pub_dates: Sequence[Tuple[str, str]] = (),
    end_dates: Sequence[Tuple[str, str]] = (),
) -> List[Dict[str, Any]]:
    item_uri = _uri(f"http://www.wikidata.org/entity/{qid}")
    rows: List[Dict[str, Any]] = []
    if en is not None:
        rows.append({"item": item_uri, "prop": _b("label"), "val": _b(en), "lang": _b("en")})
    if mul is not None:
        rows.append({"item": item_uri, "prop": _b("label"), "val": _b(mul), "lang": _b("mul")})
    if ja is not None:
        rows.append({"item": item_uri, "prop": _b("label"), "val": _b(ja), "lang": _b("ja")})
    for cls_qid, cls_label in classes:
        rows.append(
            {
                "item": item_uri,
                "prop": _b("instance_of"),
                "val": _b(f"{cls_qid}|{cls_label}"),
            }
        )
    for ep in episodes:
        rows.append({"item": item_uri, "prop": _b("episodes"), "val": _b(ep)})
    for amount, unit_qid in durations:
        rows.append(
            {
                "item": item_uri,
                "prop": _b("duration"),
                "val": _b(amount),
                "unit": _uri(f"http://www.wikidata.org/entity/{unit_qid}"),
            }
        )
    for studio in studios:
        rows.append({"item": item_uri, "prop": _b("studio"), "val": _b(studio)})
    for genre in genres:
        rows.append({"item": item_uri, "prop": _b("genre"), "val": _b(genre)})
    if sitelinks is not None:
        rows.append({"item": item_uri, "prop": _b("sitelinks"), "val": _b(str(sitelinks))})
    for iso, prec in start_dates:
        rows.append(
            {"item": item_uri, "prop": _b("start_date"), "val": _b(iso), "prec": _b(prec)}
        )
    for iso, prec in pub_dates:
        rows.append(
            {"item": item_uri, "prop": _b("pub_date"), "val": _b(iso), "prec": _b(prec)}
        )
    for iso, prec in end_dates:
        rows.append(
            {"item": item_uri, "prop": _b("end_date"), "val": _b(iso), "prec": _b(prec)}
        )
    return rows


def _read_csv_dicts(path: Path) -> Tuple[List[str], List[Dict[str, str]]]:
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader)
        rows = [dict(zip(header, r)) for r in reader]
    return header, rows


def _write_manual(path: Path, header: Sequence[str], rows: Sequence[Sequence[str]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f, quoting=csv.QUOTE_ALL, lineterminator="\n")
        writer.writerow(header)
        writer.writerows(rows)


class CollateCatalogueTests(unittest.TestCase):
    def test_complete_rows_and_mapping_rules(self) -> None:
        fake = FakeWikidata(
            class_members=[
                ("Q100", "Q63952888"),
                ("Q200", "Q20650540"),
                ("Q300", "Q1047299"),
                ("Q400", "Q104775758"),
                ("Q500", "Q220898"),
            ],
            p4086_qids=["Q100", "Q600", "Q700"],
            details={
                "Q100": _make_item_bindings(
                    "Q100",
                    en="Star Drifters",
                    ja="星ドリフターズ",
                    classes=[("Q63952888", "anime television series")],
                    episodes=["26"],
                    durations=[("24", "Q7727")],
                    studios=["Studio Alpha"],
                    genres=["science fiction", "sport", "thriller", "mecha", "shonen"],
                    sitelinks=40,
                    start_dates=[("1998-04-03T00:00:00Z", "11")],
                    end_dates=[("1998-09-25T00:00:00Z", "11")],
                ),
                "Q200": _make_item_bindings(
                    "Q200",
                    mul="Aoi Kaze",  # falls back to "mul"
                    ja="青い風",
                    classes=[("Q20650540", "anime film")],
                    durations=[("2", "Q25235")],  # 2 hours -> 120 min
                    studios=["Studio Beta"],
                    genres=["drama", "historical", "seinen"],
                    sitelinks=80,
                    pub_dates=[("2015-07-10T00:00:00Z", "11")],
                ),
                "Q300": _make_item_bindings(
                    "Q300",
                    en="Future Net Show",
                    classes=[("Q1047299", "original net animation")],
                    episodes=["12"],
                    durations=[("20", "Q7727")],
                    genres=["isekai", "school", "harem", "shojo"],
                    sitelinks=10,
                    start_dates=[("2027-01-15T00:00:00Z", "10")],
                ),
                "Q400": _make_item_bindings(
                    "Q400",
                    en="Year Precision Special",
                    classes=[("Q104775758", "anime television special")],
                    durations=[("400", "Q7727")],  # > 300 min -> empty
                    genres=["music", "military", "psychological", "martial arts", "vampire", "josei"],
                    sitelinks=5,
                    start_dates=[("2025-01-01T00:00:00Z", "9")],  # year precision -> no season
                ),
                "Q500": _make_item_bindings(
                    "Q500",
                    en="Old OVA",
                    classes=[("Q220898", "original video animation")],
                    episodes=["4"],
                    durations=[("2", "Q7727")],  # < 5 min -> empty
                    sitelinks=2,
                    start_dates=[("2026-01-01T00:00:00Z", "10")],
                    # No end date and not in future -> status empty
                ),
                "Q600": _make_item_bindings(
                    "Q600",
                    # No en or mul label -> held back as no_title
                    ja="無題",
                    classes=[("Q63952888", "anime television series")],
                    sitelinks=15,
                ),
                "Q700": _make_item_bindings(
                    "Q700",
                    en="Mystery Franchise",
                    classes=[("Q7725634", "literary work")],
                    sitelinks=30,
                ),
            },
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 5)
            self.assertEqual(summary["held_back"], 2)

            # Verify output CSV header, quoting, and values.
            cat_path = cat_dir / "animend_catalogue.csv"
            raw_lines = cat_path.read_text(encoding="utf-8").splitlines()
            self.assertTrue(raw_lines[0].startswith('"anime_id",'))
            for line in raw_lines:
                self.assertTrue(line.startswith('"') and line.endswith('"'))

            header, rows = _read_csv_dicts(cat_path)
            self.assertEqual(header, cc.OUTPUT_COLUMNS)
            self.assertEqual(len(header), 24)
            by_title = {r["title"]: r for r in rows}

            q100 = by_title["Star Drifters"]
            self.assertEqual(q100["anime_id"], "1000001")
            self.assertEqual(q100["english_title"], "Star Drifters")
            self.assertEqual(q100["japanese_title"], "星ドリフターズ")
            self.assertEqual(q100["type"], "TV")
            self.assertEqual(q100["episodes"], "26")
            self.assertEqual(q100["duration"], "24 min per ep")
            self.assertEqual(q100["year"], "1998")
            self.assertEqual(q100["season"], "spring")
            self.assertEqual(q100["status"], "Finished Airing")
            self.assertEqual(q100["popularity"], "2")  # 40 < 80
            self.assertEqual(
                json.loads(q100["genres"]), ["Sci-Fi", "Sports", "Suspense"]
            )
            self.assertEqual(json.loads(q100["explicit_genres"]), [])
            self.assertEqual(json.loads(q100["themes"]), ["Mecha"])
            self.assertEqual(json.loads(q100["demographics"]), ["Shounen"])
            self.assertEqual(json.loads(q100["studios"]), ["Studio Alpha"])
            self.assertEqual(
                q100["synopsis"],
                "A 1998 sci-fi sports TV anime from Studio Alpha, 26 episodes.",
            )
            for empty_col in ("score", "scored_by", "members", "favorites", "rank", "rating", "source"):
                self.assertEqual(q100[empty_col], "")

            q200 = by_title["Aoi Kaze"]
            self.assertEqual(q200["type"], "Movie")
            self.assertEqual(q200["duration"], "120 min")
            self.assertEqual(q200["season"], "")
            self.assertEqual(q200["status"], "Finished Airing")
            self.assertEqual(q200["popularity"], "1")
            self.assertEqual(json.loads(q200["themes"]), ["Historical"])
            self.assertEqual(json.loads(q200["demographics"]), ["Seinen"])

            q300 = by_title["Future Net Show"]
            self.assertEqual(q300["type"], "ONA")
            self.assertEqual(q300["season"], "winter")
            self.assertEqual(q300["status"], "Not yet aired")
            self.assertEqual(json.loads(q300["themes"]), ["Harem", "Isekai", "School"])
            self.assertEqual(json.loads(q300["demographics"]), ["Shoujo"])

            q400 = by_title["Year Precision Special"]
            self.assertEqual(q400["type"], "Special")
            self.assertEqual(q400["season"], "")
            self.assertEqual(q400["duration"], "")
            self.assertEqual(
                json.loads(q400["themes"]),
                ["Martial Arts", "Military", "Music", "Psychological", "Vampire"],
            )
            self.assertEqual(json.loads(q400["demographics"]), ["Josei"])

            q500 = by_title["Old OVA"]
            self.assertEqual(q500["type"], "OVA")
            self.assertEqual(q500["duration"], "")
            self.assertEqual(q500["season"], "")
            self.assertEqual(q500["status"], "")

            # Held-back todo.csv sorted by wiki_pages descending.
            todo_header, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_header, cc.TODO_COLUMNS)
            self.assertEqual([r["wikidata_qid"] for r in todo_rows], ["Q700", "Q600"])
            self.assertEqual(todo_rows[0]["reason"], "unrecognised_format")
            self.assertEqual(todo_rows[1]["reason"], "no_title")
            self.assertEqual(todo_rows[1]["working_title"], "無題")
            self.assertEqual(todo_rows[0]["link"], "https://www.wikidata.org/wiki/Q700")

            # Starter manual.csv created on first run.
            manual_header, manual_rows = _read_csv_dicts(cat_dir / "manual.csv")
            self.assertEqual(manual_header, cc.MANUAL_COLUMNS)
            self.assertEqual(manual_rows, [])

            # Registry check.
            id_header, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            self.assertEqual(id_header, cc.ID_REGISTRY_COLUMNS)
            self.assertEqual(id_rows[0]["code"], "AM-000001")
            self.assertEqual(id_rows[0]["animend_id"], "1000001")

            # Report check.
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("Total titles:** 5", report)
            self.assertIn("unrecognised_format", report)
            self.assertIn("no_title", report)
            self.assertIn("Q63952888", report)

    def test_id_stability_across_runs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            fake1 = FakeWikidata(
                class_members=[("Q10", "Q63952888"), ("Q20", "Q20650540")],
                details={
                    "Q10": _make_item_bindings(
                        "Q10", en="First Show", classes=[("Q63952888", "anime television series")]
                    ),
                    "Q20": _make_item_bindings(
                        "Q20", en="Second Film", classes=[("Q20650540", "anime film")]
                    ),
                },
            )
            cc.run_collate(cat_dir, sparql_fn=fake1, today=FIXED_TODAY)

            # Second run adds Q5 (lower QID number) before Q10 and Q20.
            fake2 = FakeWikidata(
                class_members=[
                    ("Q5", "Q63952888"),
                    ("Q10", "Q63952888"),
                    ("Q20", "Q20650540"),
                ],
                details={
                    "Q5": _make_item_bindings(
                        "Q5", en="Newer Entry", classes=[("Q63952888", "anime television series")]
                    ),
                    "Q10": _make_item_bindings(
                        "Q10", en="First Show", classes=[("Q63952888", "anime television series")]
                    ),
                    "Q20": _make_item_bindings(
                        "Q20", en="Second Film", classes=[("Q20650540", "anime film")]
                    ),
                },
            )
            cc.run_collate(cat_dir, sparql_fn=fake2, today=FIXED_TODAY)

            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            qid_to_id = {r["wikidata_qid"]: (r["animend_id"], r["code"]) for r in id_rows}
            self.assertEqual(qid_to_id["Q10"], ("1000001", "AM-000001"))
            self.assertEqual(qid_to_id["Q20"], ("1000002", "AM-000002"))
            self.assertEqual(qid_to_id["Q5"], ("1000003", "AM-000003"))

    def test_manual_overrides_and_new_manual_id_writeback(self) -> None:
        fake = FakeWikidata(
            class_members=[("Q100", "Q63952888")],
            details={
                "Q100": _make_item_bindings(
                    "Q100",
                    en="Original Name",
                    classes=[("Q63952888", "anime television series")],
                    episodes=["12"],
                    studios=["Old Studio"],
                    sitelinks=10,
                )
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            # Add override for Q100 + brand-new manual row with neither QID nor anime_id.
            row_q100 = {col: "" for col in cc.MANUAL_COLUMNS}
            row_q100["wikidata_qid"] = "Q100"
            row_q100["title"] = "Corrected Name"
            row_q100["score"] = "8.5"
            row_q100["source"] = "Original"
            row_q100["rating"] = "PG-13"

            row_new = {col: "" for col in cc.MANUAL_COLUMNS}
            row_new["title"] = "Indie Short"
            row_new["type"] = "OVA"
            row_new["year"] = "2024"
            row_new["episodes"] = "1"
            row_new["genres"] = '["Drama"]'

            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [
                    [row_q100[c] for c in cc.MANUAL_COLUMNS],
                    [row_new[c] for c in cc.MANUAL_COLUMNS],
                ],
            )

            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            by_title = {r["title"]: r for r in cat_rows}
            self.assertIn("Corrected Name", by_title)
            self.assertNotIn("Original Name", by_title)
            self.assertEqual(by_title["Corrected Name"]["episodes"], "12")
            self.assertEqual(by_title["Corrected Name"]["score"], "8.5")
            self.assertEqual(by_title["Corrected Name"]["source"], "Original")
            self.assertEqual(by_title["Corrected Name"]["rating"], "PG-13")
            self.assertEqual(json.loads(by_title["Corrected Name"]["studios"]), ["Old Studio"])

            self.assertIn("Indie Short", by_title)
            new_id = by_title["Indie Short"]["anime_id"]
            self.assertEqual(new_id, "1000002")

            # Verify permanent ID was written back into manual.csv.
            _, manual_rows = _read_csv_dicts(cat_dir / "manual.csv")
            indie_manual = [r for r in manual_rows if r["title"] == "Indie Short"][0]
            self.assertEqual(indie_manual["anime_id"], "1000002")

    def test_adult_titles_require_manual_rating(self) -> None:
        fake = FakeWikidata(
            class_members=[("Q900", "Q220898")],
            details={
                "Q900": _make_item_bindings(
                    "Q900",
                    en="Some Erotic OVA",
                    classes=[("Q220898", "original video animation")],
                    genres=["hentai"],
                    sitelinks=7,
                )
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(cat_rows, [])
            self.assertEqual(len(todo_rows), 1)
            self.assertEqual(todo_rows[0]["reason"], "adult_content")

            # Now supply a rating via manual.csv -> should be released into catalogue.
            release = {col: "" for col in cc.MANUAL_COLUMNS}
            release["wikidata_qid"] = "Q900"
            release["rating"] = "Rx - Hentai"
            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [[release[c] for c in cc.MANUAL_COLUMNS]],
            )

            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(len(cat_rows), 1)
            self.assertEqual(cat_rows[0]["rating"], "Rx - Hentai")
            self.assertEqual(todo_rows, [])

    def test_wikidata_catches_up_with_manual_title_no_duplicate_same_id(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"

            # Run 1: user adds a brand-new manual title without a Wikidata QID.
            fake1 = FakeWikidata()
            manual_row = {col: "" for col in cc.MANUAL_COLUMNS}
            manual_row["title"] = "Dawn Brigade"
            manual_row["type"] = "TV"
            manual_row["year"] = "2025"
            manual_row["source"] = "Manga"
            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [[manual_row[c] for c in cc.MANUAL_COLUMNS]],
            )
            cc.run_collate(cat_dir, sparql_fn=fake1, today=FIXED_TODAY)

            _, cat1 = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual(len(cat1), 1)
            original_id = cat1[0]["anime_id"]
            self.assertEqual(original_id, "1000001")

            # Run 2: Wikidata now has "Dawn Brigade" as Q777. Without linking QID,
            # Wikidata item is held back -> NO duplicate, same ID preserved!
            fake2 = FakeWikidata(
                class_members=[("Q777", "Q63952888")],
                details={
                    "Q777": _make_item_bindings(
                        "Q777",
                        en="Dawn Brigade",
                        classes=[("Q63952888", "anime television series")],
                        episodes=["24"],
                        studios=["Studio Dawn"],
                        sitelinks=12,
                        start_dates=[("2025-04-01T00:00:00Z", "10")],
                    )
                },
            )
            cc.run_collate(cat_dir, sparql_fn=fake2, today=FIXED_TODAY)

            _, cat2 = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo2 = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(len(cat2), 1)
            self.assertEqual(cat2[0]["anime_id"], original_id)
            self.assertEqual(len(todo2), 1)
            self.assertEqual(todo2[0]["wikidata_qid"], "Q777")
            self.assertEqual(todo2[0]["reason"], "matches_manual_entry")

            # Run 3: user links Q777 in manual.csv on the existing anime_id row.
            # Same ID, merged Wikidata + manual fields, zero duplicates!
            linked = dict(manual_row)
            linked["wikidata_qid"] = "Q777"
            linked["anime_id"] = original_id
            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [[linked[c] for c in cc.MANUAL_COLUMNS]],
            )
            cc.run_collate(cat_dir, sparql_fn=fake2, today=FIXED_TODAY)

            _, cat3 = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo3 = _read_csv_dicts(cat_dir / "todo.csv")
            _, ids3 = _read_csv_dicts(cat_dir / "animend_ids.csv")
            self.assertEqual(len(cat3), 1)
            self.assertEqual(cat3[0]["anime_id"], original_id)
            self.assertEqual(cat3[0]["episodes"], "24")
            self.assertEqual(cat3[0]["source"], "Manga")
            self.assertEqual(json.loads(cat3[0]["studios"]), ["Studio Dawn"])
            self.assertEqual(todo3, [])
            self.assertEqual(len(ids3), 1)
            self.assertEqual(ids3[0]["wikidata_qid"], "Q777")
            self.assertEqual(ids3[0]["animend_id"], original_id)

    def test_bad_manual_csv_cases_rejected_without_writing(self) -> None:
        fake = FakeWikidata(
            class_members=[("Q1", "Q63952888")],
            details={
                "Q1": _make_item_bindings(
                    "Q1", en="One", classes=[("Q63952888", "anime television series")]
                )
            },
        )

        # 1. Unknown column
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(cat_dir / "manual.csv", ["wikidata_qid", "anime_id", "bogus_col"], [])
            with self.assertRaisesRegex(cc.CollationError, "Unknown column"):
                cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertFalse((cat_dir / "animend_catalogue.csv").exists())

        # 2. Too many cells (unquoted comma)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(
                cat_dir / "manual.csv",
                ["wikidata_qid", "anime_id", "title"],
                [["Q1", "", "Hello", "World"]],
            )
            with self.assertRaisesRegex(cc.CollationError, "too many cells"):
                cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertFalse((cat_dir / "animend_catalogue.csv").exists())

        # 3. Duplicate wikidata_qid rows
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(
                cat_dir / "manual.csv",
                ["wikidata_qid", "anime_id", "title"],
                [["Q1", "", "One"], ["Q1", "", "One Copy"]],
            )
            with self.assertRaisesRegex(cc.CollationError, "Duplicate wikidata_qid"):
                cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

        # 4. QID conflict against animend_ids.csv
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(
                cat_dir / "animend_ids.csv",
                cc.ID_REGISTRY_COLUMNS,
                [["1000001", "AM-000001", "Q1"], ["1000002", "AM-000002", "Q2"]],
            )
            _write_manual(
                cat_dir / "manual.csv",
                ["wikidata_qid", "anime_id", "title"],
                [["Q2", "1000001", "Conflict"]],
            )
            with self.assertRaisesRegex(cc.CollationError, "QID conflict"):
                cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

        # 5. Duplicate entries in animend_ids.csv
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(
                cat_dir / "animend_ids.csv",
                cc.ID_REGISTRY_COLUMNS,
                [["1000001", "AM-000001", "Q1"], ["1000001", "AM-000002", "Q2"]],
            )
            with self.assertRaisesRegex(cc.CollationError, "Duplicate animend_id"):
                cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

    def test_shrink_guard_aborts_without_modifying_files(self) -> None:
        items_20 = [(f"Q{i}", "Q63952888") for i in range(1, 21)]
        details_20 = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Title {i}",
                classes=[("Q63952888", "anime television series")],
            )
            for i in range(1, 21)
        }
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=items_20, details=details_20),
                today=FIXED_TODAY,
            )
            before_csv = (cat_dir / "animend_catalogue.csv").read_text(encoding="utf-8")
            before_ids = (cat_dir / "animend_ids.csv").read_text(encoding="utf-8")

            # Drop from 20 to 18 (10% shrink > 5%) -> must abort cleanly.
            items_18 = items_20[:18]
            details_18 = {k: v for k, v in details_20.items() if int(k[1:]) <= 18}
            with self.assertRaisesRegex(cc.CollationError, "Shrink guard"):
                cc.run_collate(
                    cat_dir,
                    sparql_fn=FakeWikidata(class_members=items_18, details=details_18),
                    today=FIXED_TODAY,
                )
            self.assertEqual(
                (cat_dir / "animend_catalogue.csv").read_text(encoding="utf-8"),
                before_csv,
            )
            self.assertEqual(
                (cat_dir / "animend_ids.csv").read_text(encoding="utf-8"),
                before_ids,
            )

            # Drop from 20 to 19 (exact 5% shrink) -> allowed.
            items_19 = items_20[:19]
            details_19 = {k: v for k, v in details_20.items() if int(k[1:]) <= 19}
            summary = cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=items_19, details=details_19),
                today=FIXED_TODAY,
            )
            self.assertEqual(summary["total"], 19)

    def test_sparql_retry_honours_retry_after(self) -> None:
        sleeps: List[float] = []
        calls = {"n": 0}

        class _FakeResp:
            def __init__(self, payload: bytes) -> None:
                self._payload = payload

            def read(self) -> bytes:
                return self._payload

            def __enter__(self) -> "_FakeResp":
                return self

            def __exit__(self, *args: Any) -> None:
                return None

        def fake_opener(req: Any, timeout: int = 90) -> _FakeResp:
            calls["n"] += 1
            if calls["n"] == 1:
                raise urllib.error.HTTPError(
                    url=cc.SPARQL_ENDPOINT,
                    code=429,
                    msg="Too Many Requests",
                    hdrs={"Retry-After": "3"},  # type: ignore[arg-type]
                    fp=io.BytesIO(b""),
                )
            if calls["n"] == 2:
                raise urllib.error.HTTPError(
                    url=cc.SPARQL_ENDPOINT,
                    code=503,
                    msg="Service Unavailable",
                    hdrs={},  # type: ignore[arg-type]
                    fp=io.BytesIO(b""),
                )
            return _FakeResp(b'{"results":{"bindings":[]}}')

        result = cc.sparql(
            "SELECT * WHERE {}",
            sleep_fn=sleeps.append,
            opener=fake_opener,
            base_backoff=1.0,
        )
        self.assertEqual(result, {"results": {"bindings": []}})
        self.assertEqual(calls["n"], 3)
        self.assertEqual(sleeps, [3.0, 2.0])


if __name__ == "__main__":
    unittest.main()
