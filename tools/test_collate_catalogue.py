#!/usr/bin/env python3
"""Offline unit tests for tools/collate_catalogue.py using a faked sparql()."""

from __future__ import annotations

import csv
import datetime as dt
import io
import json
import re
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple
from unittest import mock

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
        title_fallbacks: Optional[Dict[str, List[Dict[str, Any]]]] = None,
        date_modified: Optional[Dict[str, str]] = None,
        source_works: Optional[Dict[str, List[str]]] = None,
        source_details: Optional[Dict[str, Dict[str, List[str]]]] = None,
        magazine_details: Optional[Dict[str, Dict[str, List[str]]]] = None,
        franchise_links: Optional[Dict[str, List[str]]] = None,
        entity_genres: Optional[Dict[str, List[str]]] = None,
        xref_properties: Optional[List[Tuple[str, str]]] = None,
        xref_candidates: Optional[Dict[str, Dict[str, Any]]] = None,
        image_statements: Optional[Dict[str, List[Tuple[str, str]]]] = None,
    ) -> None:
        self.class_members = class_members or []
        self.p4086_qids = p4086_qids or []
        self.details = details or {}
        self.title_fallbacks = title_fallbacks or {}
        self.date_modified = date_modified or {}
        self.source_works = source_works or {}
        self.source_details = source_details or {}
        self.magazine_details = magazine_details or {}
        self.franchise_links = franchise_links or {}
        self.entity_genres = entity_genres or {}
        self.xref_properties = xref_properties
        self.xref_candidates = xref_candidates or {}
        self.image_statements = image_statements or {}
        self.queries: List[str] = []

    @staticmethod
    def _query_qids(query: str) -> List[str]:
        match = re.search(r"VALUES\s+\?item\s*\{([^}]*)\}", query)
        if not match:
            return []
        return re.findall(r"wd:(Q\d+)", match.group(1))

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
        if "wikibase:Property" in query and "VALUES ?propLabel" in query:
            props = self.xref_properties
            if props is None:
                props = [
                    ("P4086", "MyAnimeList anime ID"),
                    ("P8729", "AniList anime ID"),
                    ("P5646", "AniDB anime ID"),
                    ("P1985", "Anime News Network anime ID"),
                    ("P11713", "Kitsu anime ID"),
                ]
            return _sparql_response(
                [
                    {
                        "prop": _uri(f"http://www.wikidata.org/entity/{pid}"),
                        "propLabel": _b(label),
                    }
                    for pid, label in props
                ]
            )
        qids = self._query_qids(query)
        if 'BIND("class_label" AS ?kind)' in query:
            bindings = []
            for qid in qids:
                info = self.xref_candidates.get(qid, {})
                item_uri = _uri(f"http://www.wikidata.org/entity/{qid}")
                for cls_qid, cls_label in info.get("class_labels", []):
                    bindings.append(
                        {
                            "item": item_uri,
                            "kind": _b("class_label"),
                            "prop": _b(f"http://www.wikidata.org/entity/{cls_qid}"),
                            "val": _b(cls_label),
                        }
                    )
                for pid, ext_val in info.get("ext_ids", {}).items():
                    bindings.append(
                        {
                            "item": item_uri,
                            "kind": _b("ext_id"),
                            "prop": _b(f"http://www.wikidata.org/prop/direct/{pid}"),
                            "val": _b(ext_val),
                        }
                    )
            return _sparql_response(bindings)
        if "wdt:P3383" in query and "wdt:P154" in query and "wdt:P18" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "prop": _b(f"http://www.wikidata.org/prop/direct/{pid}"),
                        "file": _uri(f"http://commons.wikimedia.org/wiki/Special:FilePath/{filename}"),
                    }
                    for qid in qids
                    for pid, filename in self.image_statements.get(qid, [])
                ]
            )
        if "wdt:P4086" in query:
            return _sparql_response(
                [
                    {"item": _uri(f"http://www.wikidata.org/entity/{qid}")}
                    for qid in self.p4086_qids
                ]
            )
        if "schema:dateModified" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "modified": _b(self.date_modified[qid]),
                    }
                    for qid in qids
                    if qid in self.date_modified
                ]
            )
        if 'BIND("label" AS ?prop)' in query:
            bindings = []
            for qid in qids:
                bindings.extend(self.details.get(qid, []))
            return _sparql_response(bindings)
        if "schema:isPartOf <https://en.wikipedia.org/>" in query:
            bindings = []
            for qid in qids:
                bindings.extend(self.title_fallbacks.get(qid, []))
            return _sparql_response(bindings)
        if "wdt:P144 ?src" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "src": _uri(f"http://www.wikidata.org/entity/{src}"),
                    }
                    for qid in qids
                    for src in self.source_works.get(qid, [])
                ]
            )
        if "wdt:P1433 ?mag" in query:
            bindings = []
            for qid in qids:
                info = self.source_details.get(qid, {})
                item_uri = _uri(f"http://www.wikidata.org/entity/{qid}")
                for g in info.get("genres", []):
                    bindings.append({"item": item_uri, "prop": _b("genre"), "val": _b(g)})
                for mag in info.get("magazines", []):
                    bindings.append(
                        {
                            "item": item_uri,
                            "prop": _b("magazine"),
                            "val": _b(f"http://www.wikidata.org/entity/{mag}"),
                        }
                    )
                for cls_lbl in info.get("instance_of", []):
                    bindings.append(
                        {"item": item_uri, "prop": _b("instance_of"), "val": _b(cls_lbl)}
                    )
            return _sparql_response(bindings)
        if "wdt:P2360 ?aud" in query:
            bindings = []
            for qid in qids:
                info = self.magazine_details.get(qid, {})
                item_uri = _uri(f"http://www.wikidata.org/entity/{qid}")
                for g in info.get("genres", []):
                    bindings.append({"item": item_uri, "prop": _b("genre"), "val": _b(g)})
                for aud in info.get("audiences", []):
                    bindings.append({"item": item_uri, "prop": _b("audience"), "val": _b(aud)})
            return _sparql_response(bindings)
        if "wdt:P179|wdt:P361|wdt:P155" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "rel": _uri(f"http://www.wikidata.org/entity/{rel}"),
                    }
                    for qid in qids
                    for rel in self.franchise_links.get(qid, [])
                ]
            )
        if "wdt:P136 ?gn" in query:
            return _sparql_response(
                [
                    {
                        "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                        "val": _b(g),
                    }
                    for qid in qids
                    for g in self.entity_genres.get(qid, [])
                ]
            )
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
    original_languages: Sequence[Tuple[str, str]] = (),  # (qid, en_label)
    countries_of_origin: Sequence[Tuple[str, str]] = (),  # (qid, en_label)
    parts: Sequence[str] = (),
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
    for lang_qid, lang_label in original_languages:
        rows.append(
            {
                "item": item_uri,
                "prop": _b("original_language"),
                "val": _b(f"{lang_qid}|{lang_label}"),
            }
        )
    for c_qid, c_label in countries_of_origin:
        rows.append(
            {
                "item": item_uri,
                "prop": _b("country_of_origin"),
                "val": _b(f"{c_qid}|{c_label}"),
            }
        )
    for part_qid in parts:
        rows.append(
            {
                "item": item_uri,
                "prop": _b("part"),
                "val": _uri(f"http://www.wikidata.org/entity/{part_qid}"),
            }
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
            p4086_qids=["Q100", "Q600", "Q650", "Q700"],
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
                    # No en or mul label -> resolves via ja label fallback
                    ja="無題",
                    classes=[("Q63952888", "anime television series")],
                    sitelinks=15,
                ),
                "Q650": _make_item_bindings(
                    "Q650",
                    # No labels or fallbacks at all -> held back as no_title
                    classes=[("Q63952888", "anime television series")],
                    sitelinks=12,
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
            self.assertEqual(summary["total"], 6)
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

            q600 = by_title["無題"]
            self.assertEqual(q600["english_title"], "")
            self.assertEqual(q600["japanese_title"], "無題")
            self.assertEqual(q600["type"], "TV")

            # Held-back todo.csv sorted by wiki_pages descending.
            todo_header, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_header, cc.TODO_COLUMNS)
            self.assertEqual([r["wikidata_qid"] for r in todo_rows], ["Q700", "Q650"])
            self.assertEqual(todo_rows[0]["reason"], "unrecognised_format")
            self.assertEqual(todo_rows[1]["reason"], "no_title")
            self.assertEqual(todo_rows[1]["working_title"], "")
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
            self.assertIn("Total titles:** 6", report)
            self.assertIn("unrecognised_format", report)
            self.assertIn("no_title", report)
            self.assertIn("Q63952888", report)
            self.assertIn("## Title Fallback Sources", report)
            self.assertIn("## Run Timing", report)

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

    def test_adult_titles_are_included_with_rx_rating_and_explicit_genre(self) -> None:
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
            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            self.assertEqual(todo_rows, [])
            self.assertEqual(len(cat_rows), 1)
            self.assertEqual(cat_rows[0]["anime_id"], "1000001")
            self.assertEqual(cat_rows[0]["rating"], "Rx - Hentai")
            self.assertEqual(json.loads(cat_rows[0]["genres"]), ["Hentai"])
            self.assertEqual(id_rows[0]["wikidata_qid"], "Q900")
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("Adult titles included (tagged Rx - Hentai): 1", report)

            # Manual override without rating + brand-new manual adult row without rating
            # must both remain included with rating defaulted to "Rx - Hentai".
            override = {col: "" for col in cc.MANUAL_COLUMNS}
            override["wikidata_qid"] = "Q900"
            override["episodes"] = "2"

            manual_erotic = {col: "" for col in cc.MANUAL_COLUMNS}
            manual_erotic["title"] = "Manual Erotica Special"
            manual_erotic["type"] = "OVA"
            manual_erotic["genres"] = '["Erotica"]'

            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [
                    [override[c] for c in cc.MANUAL_COLUMNS],
                    [manual_erotic[c] for c in cc.MANUAL_COLUMNS],
                ],
            )

            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_rows, [])
            self.assertEqual(len(cat_rows), 2)
            by_title = {r["title"]: r for r in cat_rows}
            self.assertEqual(by_title["Some Erotic OVA"]["episodes"], "2")
            self.assertEqual(by_title["Some Erotic OVA"]["rating"], "Rx - Hentai")
            self.assertEqual(json.loads(by_title["Some Erotic OVA"]["genres"]), ["Hentai"])
            self.assertEqual(by_title["Manual Erotica Special"]["rating"], "Rx - Hentai")
            self.assertEqual(
                json.loads(by_title["Manual Erotica Special"]["genres"]), ["Erotica"]
            )
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("Adult titles included (tagged Rx - Hentai): 2", report)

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

    def test_enrichment_four_routes_and_empty_title(self) -> None:
        fake = FakeWikidata(
            class_members=[
                ("Q10", "Q63952888"), # Route 1: own data fills all three
                ("Q20", "Q63952888"), # Route 2: source work P144 -> P136 fills all three
                ("Q30", "Q63952888"), # Route 3: magazine P1433 -> P2360/P136 fills demographic
                ("Q40", "Q63952888"), # Route 4: 2-hop franchise fills all three, no year/status/ep copy
                ("Q50", "Q63952888"), # Empty: no data anywhere
                ("Q60", "Q63952888"), # Source work P31 fallback for demographic
            ],
            details={
                "Q10": _make_item_bindings(
                    "Q10",
                    en="Own Data Show",
                    classes=[("Q63952888", "anime television series")],
                    genres=["action", "mecha", "seinen"],
                    sitelinks=50,
                ),
                "Q20": _make_item_bindings(
                    "Q20",
                    en="Adapted From Manga",
                    classes=[("Q63952888", "anime television series")],
                    sitelinks=40,
                ),
                "Q30": _make_item_bindings(
                    "Q30",
                    en="Magazine Demographic Show",
                    classes=[("Q63952888", "anime television series")],
                    genres=["mystery"],  # own genre only
                    sitelinks=30,
                ),
                "Q40": _make_item_bindings(
                    "Q40",
                    en="Franchise Spin-off",
                    classes=[("Q63952888", "anime television series")],
                    # Deliberately omit year, status, episodes to confirm franchise never copies them
                    sitelinks=20,
                ),
                "Q50": _make_item_bindings(
                    "Q50",
                    en="Completely Bare Title",
                    classes=[("Q63952888", "anime television series")],
                    sitelinks=10,
                ),
                "Q60": _make_item_bindings(
                    "Q60",
                    en="Source P31 Fallback",
                    classes=[("Q63952888", "anime television series")],
                    genres=["comedy"],
                    sitelinks=5,
                ),
            },
            source_works={
                "Q20": ["Q2000"],
                "Q30": ["Q3000"],
                "Q60": ["Q6000"],
            },
            source_details={
                "Q2000": {
                    "genres": ["fantasy", "isekai", "shounen manga"],
                    "magazines": [],
                },
                "Q3000": {
                    "genres": ["school"],  # fills theme only; no demographic
                    "magazines": ["Q3001"],
                },
                "Q6000": {
                    "genres": [],
                    "magazines": ["Q6001"],  # magazine has no allowed demographic
                    "instance_of": ["manga", "josei manga"],
                },
            },
            magazine_details={
                "Q3001": {
                    # Non-demographic label "action" and non-allowed "kids" must be ignored.
                    "genres": ["action"],
                    "audiences": ["shojo", "kids"],
                },
                "Q6001": {
                    "genres": ["action"],
                    "audiences": ["kids"],
                },
            },
            franchise_links={
                "Q40": ["Q4001"],    # hop 1 (no genres itself)
                "Q4001": ["Q4002"],  # hop 2 (has genres)
                "Q4002": ["Q4003"],  # hop 3 (must NOT be followed)
            },
            entity_genres={
                "Q4001": [],
                "Q4002": ["science fiction", "military", "shonen"],
                "Q4003": ["horror", "vampire", "seinen"],
            },
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            header, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            # Ensure provenance is never written into the output CSV.
            self.assertEqual(header, cc.OUTPUT_COLUMNS)
            self.assertEqual(len(header), 24)
            by_title = {r["title"]: r for r in rows}

            # Route 1: own data
            q10 = by_title["Own Data Show"]
            self.assertEqual(json.loads(q10["genres"]), ["Action"])
            self.assertEqual(json.loads(q10["themes"]), ["Mecha"])
            self.assertEqual(json.loads(q10["demographics"]), ["Seinen"])

            # Route 2: source work P144 -> P136
            q20 = by_title["Adapted From Manga"]
            self.assertEqual(json.loads(q20["genres"]), ["Fantasy"])
            self.assertEqual(json.loads(q20["themes"]), ["Isekai"])
            self.assertEqual(json.loads(q20["demographics"]), ["Shounen"])

            # Route 3: own genre + source work theme + magazine demographic (ignoring "kids"/"action")
            q30 = by_title["Magazine Demographic Show"]
            self.assertEqual(json.loads(q30["genres"]), ["Mystery"])
            self.assertEqual(json.loads(q30["themes"]), ["School"])
            self.assertEqual(json.loads(q30["demographics"]), ["Shoujo"])

            # Route 4: 2-hop franchise fills all three, hop 3 ignored, year/status/episodes untouched
            q40 = by_title["Franchise Spin-off"]
            self.assertEqual(json.loads(q40["genres"]), ["Sci-Fi"])
            self.assertEqual(json.loads(q40["themes"]), ["Military"])
            self.assertEqual(json.loads(q40["demographics"]), ["Shounen"])
            self.assertEqual(q40["year"], "")
            self.assertEqual(q40["status"], "")
            self.assertEqual(q40["episodes"], "")

            # Empty title stays empty
            q50 = by_title["Completely Bare Title"]
            self.assertEqual(json.loads(q50["genres"]), [])
            self.assertEqual(json.loads(q50["themes"]), [])
            self.assertEqual(json.loads(q50["demographics"]), [])

            # Source work P31 fallback for demographic when magazine had no allowed demo
            q60 = by_title["Source P31 Fallback"]
            self.assertEqual(json.loads(q60["genres"]), ["Comedy"])
            self.assertEqual(json.loads(q60["demographics"]), ["Josei"])

            # Verify Classification Fill Sources table in report.md
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("## Classification Fill Sources", report)
            self.assertIn("| `genres` | 3 | 1 | 0 | 1 | 1 |", report)
            self.assertIn("| `themes` | 1 | 2 | 0 | 1 | 2 |", report)
            self.assertIn("| `demographics` | 1 | 2 | 1 | 1 | 1 |", report)

    def test_inherited_adult_labels_are_included_and_tagged(self) -> None:
        fake = FakeWikidata(
            class_members=[
                ("Q101", "Q63952888"), # adult via source work P136
                ("Q102", "Q63952888"), # adult via magazine P136/P2360
                ("Q103", "Q63952888"), # adult via franchise P136
                ("Q104", "Q63952888"), # own g/t/d filled + inherited erotic magazine
            ],
            details={
                "Q101": _make_item_bindings(
                    "Q101", en="Clean Title Source Adult", classes=[("Q63952888", "anime television series")]
                ),
                "Q102": _make_item_bindings(
                    "Q102", en="Clean Title Mag Adult", classes=[("Q63952888", "anime television series")], genres=["drama"]
                ),
                "Q103": _make_item_bindings(
                    "Q103", en="Clean Title Franchise Adult", classes=[("Q63952888", "anime television series")]
                ),
                "Q104": _make_item_bindings(
                    "Q104",
                    en="Full Own Tags Plus Erotic Mag",
                    classes=[("Q63952888", "anime television series")],
                    genres=["comedy", "school", "seinen"],
                ),
            },
            source_works={"Q101": ["Q1101"], "Q102": ["Q1102"], "Q104": ["Q1104"]},
            source_details={
                "Q1101": {"genres": ["hentai", "romance"], "magazines": []},
                "Q1102": {"genres": [], "magazines": ["Q2102"]},
                "Q1104": {"genres": [], "magazines": ["Q2104"]},
            },
            magazine_details={
                "Q2102": {"genres": ["pornographic fiction"], "audiences": []},
                "Q2104": {"genres": [], "audiences": ["erotic anime"]},
            },
            franchise_links={"Q103": ["Q3103"]},
            entity_genres={"Q3103": ["erotic"]},
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_rows, [])
            self.assertEqual(len(cat_rows), 4)

            by_title = {r["title"]: r for r in cat_rows}
            for row in cat_rows:
                self.assertEqual(row["rating"], "Rx - Hentai")
                genres = json.loads(row["genres"])
                self.assertTrue(
                    "Hentai" in genres or "Erotica" in genres,
                    f"Missing explicit genre for {row['title']}: {genres}",
                )

            self.assertEqual(json.loads(by_title["Clean Title Source Adult"]["genres"]), ["Hentai", "Romance"])
            self.assertEqual(json.loads(by_title["Clean Title Mag Adult"]["genres"]), ["Drama", "Hentai"])
            self.assertEqual(json.loads(by_title["Clean Title Franchise Adult"]["genres"]), ["Erotica"])
            self.assertEqual(json.loads(by_title["Full Own Tags Plus Erotic Mag"]["genres"]), ["Comedy", "Erotica"])

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("Adult titles included (tagged Rx - Hentai): 4", report)

    def test_manual_values_win_over_inherited_values(self) -> None:
        fake = FakeWikidata(
            class_members=[("Q501", "Q63952888")],
            details={
                "Q501": _make_item_bindings(
                    "Q501",
                    en="Manual Beats All",
                    classes=[("Q63952888", "anime television series")],
                )
            },
            source_works={"Q501": ["Q5501"]},
            source_details={
                "Q5501": {"genres": ["fantasy", "isekai"], "magazines": ["Q6501"]},
            },
            magazine_details={
                "Q6501": {"genres": [], "audiences": ["shounen"]},
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            override = {col: "" for col in cc.MANUAL_COLUMNS}
            override["wikidata_qid"] = "Q501"
            override["genres"] = '["Drama"]'
            override["themes"] = '["Historical"]'
            override["demographics"] = '["Josei"]'
            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [[override[c] for c in cc.MANUAL_COLUMNS]],
            )

            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual(len(cat_rows), 1)
            row = cat_rows[0]
            self.assertEqual(json.loads(row["genres"]), ["Drama"])
            self.assertEqual(json.loads(row["themes"]), ["Historical"])
            self.assertEqual(json.loads(row["demographics"]), ["Josei"])

    def test_report_lists_top_30_unmapped_labels_and_batches_enrichment(self) -> None:
        # 35 distinct unmapped labels; verify only top 30 appear and ordering is descending.
        labels = [f"obscure_genre_{i:02d}" for i in range(1, 36)]
        fake = FakeWikidata(
            class_members=[("Q1", "Q63952888"), ("Q2", "Q63952888")],
            details={
                "Q1": _make_item_bindings(
                    "Q1",
                    en="Show One",
                    classes=[("Q63952888", "anime television series")],
                    genres=labels,
                ),
                "Q2": _make_item_bindings(
                    "Q2",
                    en="Show Two",
                    classes=[("Q63952888", "anime television series")],
                    genres=["obscure_genre_35", "obscure_genre_35"],
                ),
            },
            source_works={"Q1": ["Q901"], "Q2": ["Q902"]},
            source_details={"Q901": {"genres": [], "magazines": []}, "Q902": {"genres": [], "magazines": []}},
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, batch_size=1, today=FIXED_TODAY)

            # With batch_size=1 and 2 items needing enrichment, P144 must issue 2 batched queries.
            p144_queries = [q for q in fake.queries if "wdt:P144 ?src" in q]
            self.assertEqual(len(p144_queries), 2)

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("## Top 30 Unmapped Labels", report)
            section = report.split("## Top 30 Unmapped Labels", 1)[1].split("## Field Fill Rates", 1)[0]
            rank_rows = [line for line in section.splitlines() if line.startswith("| ") and line[2].isdigit()]
            self.assertEqual(len(rank_rows), 30)
            self.assertIn("`obscure_genre_35` | 2 |", rank_rows[0])

    def test_franchise_reuses_existing_item_genres_and_skips_when_complete(self) -> None:
        fake = FakeWikidata(
            class_members=[("Q1", "Q63952888"), ("Q2", "Q63952888")],
            details={
                "Q1": _make_item_bindings(
                    "Q1",
                    en="Complete Item",
                    classes=[("Q63952888", "anime television series")],
                    genres=["action", "mecha", "seinen"],
                ),
                "Q2": _make_item_bindings(
                    "Q2",
                    en="Sequel Missing Genres",
                    classes=[("Q63952888", "anime television series")],
                ),
            },
            franchise_links={"Q2": ["Q1"]},  # Q1 is already in items!
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            # No separate entity-genres query needed because Q1 is already in items.
            entity_genre_queries = [
                q
                for q in fake.queries
                if "wdt:P136 ?gn" in q
                and 'BIND("label" AS ?prop)' not in q
                and "wdt:P1433 ?mag" not in q
                and "wdt:P2360 ?aud" not in q
            ]
            self.assertEqual(entity_genre_queries, [])

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            by_title = {r["title"]: r for r in rows}
            q2 = by_title["Sequel Missing Genres"]
            self.assertEqual(json.loads(q2["genres"]), ["Action"])
            self.assertEqual(json.loads(q2["themes"]), ["Mecha"])
            self.assertEqual(json.loads(q2["demographics"]), ["Seinen"])

    def test_genre_label_normalisation_and_requested_mappings(self) -> None:
        # Individual suffix-stripping and requested mappings
        self.assertEqual(
            cc.map_genres_themes_demographics(["  Comedy anime and manga  "]),
            (["Comedy"], [], []),
        )
        self.assertEqual(
            cc.map_genres_themes_demographics(["School anime and manga"]),
            ([], ["School"], []),
        )
        self.assertEqual(
            cc.map_genres_themes_demographics(["Romantic comedy anime and manga"]),
            (["Comedy", "Romance"], [], []),
        )
        self.assertEqual(
            cc.map_genres_themes_demographics(
                [
                    "comedy drama anime",
                    "spokon manga",
                    "fantasy film",
                    "action",
                    "adventure",
                    "science fiction",
                    "drama",
                    "romance",
                    "slice of life",
                    "supernatural",
                    "horror",
                    "mystery",
                    "thriller",
                ]
            ),
            (
                [
                    "Action",
                    "Adventure",
                    "Comedy",
                    "Drama",
                    "Fantasy",
                    "Horror",
                    "Mystery",
                    "Romance",
                    "Sci-Fi",
                    "Slice of Life",
                    "Sports",
                    "Supernatural",
                    "Suspense",
                ],
                [],
                [],
            ),
        )
        self.assertEqual(
            cc.map_genres_themes_demographics(
                [
                    "magical girl anime",
                    "historical manga",
                    "vampire film",
                    "time-travel anime and manga",
                    "post-apocalyptic anime",
                ]
            ),
            (
                [],
                ["Historical", "Mahou Shoujo", "Post-Apocalyptic", "Time Travel", "Vampire"],
                [],
            ),
        )
        self.assertEqual(
            cc.map_genres_themes_demographics(["Children's television series"]),
            ([], [], ["Kids"]),
        )
        # Only one trailing qualifier is stripped.
        unmapped = cc.Counter()
        self.assertEqual(
            cc.map_genres_themes_demographics(["comedy anime anime"], unmapped_counter=unmapped),
            ([], [], []),
        )
        self.assertEqual(unmapped["comedy anime anime"], 1)

    def test_ignored_labels_never_appear_in_unmapped_report_and_eroge_not_auto_held(self) -> None:
        ignored = [
            "visual novel",
            "role-playing video game",
            "eroge",
            "anime",
            "family film",
            "LGBT-related television series",
            "cute girls doing cute things",
            "coming-of-age",
        ]
        fake = FakeWikidata(
            class_members=[("Q1", "Q63952888")],
            details={
                "Q1": _make_item_bindings(
                    "Q1",
                    en="Ignored Label Show",
                    classes=[("Q63952888", "anime television series")],
                    genres=ignored + ["unmapped_sample_label"],
                    sitelinks=10,
                )
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")

            # "eroge" must NOT auto-hold the title.
            self.assertEqual(len(cat_rows), 1)
            self.assertEqual(todo_rows, [])
            # None of the ignored labels (including "coming-of-age") should map to any field.
            self.assertEqual(json.loads(cat_rows[0]["genres"]), [])
            self.assertEqual(json.loads(cat_rows[0]["themes"]), [])
            self.assertEqual(json.loads(cat_rows[0]["demographics"]), [])

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split("## Top 30 Unmapped Labels", 1)[1].split(
                "## Field Fill Rates", 1
            )[0]
            for lbl in ignored:
                self.assertNotIn(f"`{lbl.lower()}`", section)
            self.assertIn("`unmapped_sample_label` | 1 |", section)

        # Adult check still inspects the original label (erotic -> adult, eroge -> ignored).
        self.assertTrue(cc.is_adult_content(["Erotic anime"]))
        self.assertFalse(cc.is_adult_content(["eroge"]))

    def test_no_adult_row_can_be_emitted_with_blank_rating_across_all_paths(self) -> None:
        fake = FakeWikidata(
            class_members=[
                ("Q1", "Q63952888"),   # clean normal anime
                ("Q2", "Q220898"),     # adult via own title ("Hentai" in title)
                ("Q3", "Q220898"),     # adult via own genre + manual genre overwrite without rating
                ("Q4", "Q20650540"),   # held back for unrecognised_format if invalid, wait - Q6 has invalid format
                ("Q6", "Q999999"),     # held back for unrecognised_format
            ],
            details={
                "Q1": _make_item_bindings(
                    "Q1",
                    en="Clean Adventure",
                    classes=[("Q63952888", "anime television series")],
                    genres=["adventure", "eroge"],
                ),
                "Q2": _make_item_bindings(
                    "Q2",
                    en="Secret Hentai Anthology",
                    classes=[("Q220898", "original video animation")],
                    genres=["comedy"],
                ),
                "Q3": _make_item_bindings(
                    "Q3",
                    en="Night Anthology",
                    classes=[("Q220898", "original video animation")],
                    genres=["erotica"],
                ),
                "Q4": _make_item_bindings(
                    "Q4",
                    en="Pornograph Film Label",
                    classes=[("Q20650540", "anime film")],
                    genres=["pornographic fiction"],
                ),
                "Q6": _make_item_bindings(
                    "Q6",
                    en="Bad Format Show",
                    classes=[("Q999999", "unknown")],
                ),
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            _write_manual(
                cat_dir / "animend_ids.csv",
                cc.ID_REGISTRY_COLUMNS,
                [["1000050", "AM-000050", ""]],
            )
            # Manual Q3 overrides genres to Action (no rating), plus QID-only and ID-only manual adult rows.
            m_q3 = {c: "" for c in cc.MANUAL_COLUMNS}
            m_q3["wikidata_qid"] = "Q3"
            m_q3["genres"] = '["Action"]'

            m_qid_only = {c: "" for c in cc.MANUAL_COLUMNS}
            m_qid_only["wikidata_qid"] = "Q8888"
            m_qid_only["title"] = "Manual QID Adult"
            m_qid_only["type"] = "OVA"
            m_qid_only["genres"] = '["Hentai"]'

            m_id_only = {c: "" for c in cc.MANUAL_COLUMNS}
            m_id_only["anime_id"] = "1000050"
            m_id_only["title"] = "Manual ID Erotic"
            m_id_only["type"] = "Special"
            m_id_only["genres"] = '["Erotica"]'

            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [
                    [m_q3[c] for c in cc.MANUAL_COLUMNS],
                    [m_qid_only[c] for c in cc.MANUAL_COLUMNS],
                    [m_id_only[c] for c in cc.MANUAL_COLUMNS],
                ],
            )

            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")

            # Only unrecognised_format in todo.csv; adult_content reason is completely gone.
            self.assertEqual([r["reason"] for r in todo_rows], ["unrecognised_format"])

            by_title = {r["title"]: r for r in cat_rows}
            self.assertEqual(by_title["Clean Adventure"]["rating"], "")
            self.assertEqual(json.loads(by_title["Clean Adventure"]["genres"]), ["Adventure"])

            adult_titles = [
                "Secret Hentai Anthology",
                "Night Anthology",
                "Pornograph Film Label",
                "Manual QID Adult",
                "Manual ID Erotic",
            ]
            for title in adult_titles:
                row = by_title[title]
                self.assertEqual(row["rating"], "Rx - Hentai", f"Blank/wrong rating for {title}")
                genres = json.loads(row["genres"])
                self.assertTrue(
                    "Hentai" in genres or "Erotica" in genres,
                    f"Missing explicit genre for {title}: {genres}",
                )

            self.assertIn("Erotica", json.loads(by_title["Night Anthology"]["genres"]))
            self.assertIn("Hentai", json.loads(by_title["Pornograph Film Label"]["genres"]))
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("Adult titles included (tagged Rx - Hentai): 5", report)

    def test_title_fallback_all_steps_and_report_counts(self) -> None:
        def _fb(qid: str, prop: str, val: str, lang: str = "en") -> Dict[str, Any]:
            return {
                "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                "prop": _b(prop),
                "val": _b(val),
                "lang": _b(lang),
            }

        fake = FakeWikidata(
            class_members=[
                ("Q1", "Q63952888"),  # existing en label (must NOT be queried for fallback)
                ("Q2", "Q63952888"),  # existing mul label (must NOT be queried for fallback)
                ("Q3", "Q63952888"),  # English alias
                ("Q4", "Q63952888"),  # English P1476
                ("Q5", "Q63952888"),  # English P1448
                ("Q6", "Q63952888"),  # English Wikipedia sitelink (disambiguation stripped)
                ("Q7", "Q63952888"),  # romanised Japanese (ja-latn)
                ("Q8", "Q63952888"),  # Japanese label fallback
                ("Q9", "Q63952888"),  # still empty (only fr/de/es ignored)
            ],
            details={
                "Q1": _make_item_bindings(
                    "Q1", en="Original English", classes=[("Q63952888", "anime television series")]
                ),
                "Q2": _make_item_bindings(
                    "Q2", mul="Original Mul", ja="元タイトル", classes=[("Q63952888", "anime television series")]
                ),
                "Q3": _make_item_bindings(
                    "Q3", ja="別名作品", classes=[("Q63952888", "anime television series")]
                ),
                "Q4": _make_item_bindings(
                    "Q4", ja="公式題", classes=[("Q63952888", "anime television series")]
                ),
                "Q5": _make_item_bindings(
                    "Q5", ja="正式名", classes=[("Q63952888", "anime television series")]
                ),
                "Q6": _make_item_bindings(
                    "Q6", ja="百科作品", classes=[("Q63952888", "anime television series")]
                ),
                "Q7": _make_item_bindings(
                    "Q7", ja="ローマ字作品", classes=[("Q63952888", "anime television series")]
                ),
                "Q8": _make_item_bindings(
                    "Q8", ja="日本語のみ", classes=[("Q63952888", "anime television series")]
                ),
                "Q9": _make_item_bindings(
                    "Q9", classes=[("Q63952888", "anime television series")]
                ),
            },
            title_fallbacks={
                # Even if a fake response returned fallbacks for Q1/Q2, they must not be queried.
                "Q1": [_fb("Q1", "en_alias", "Should Never Be Used")],
                "Q2": [_fb("Q2", "en_alias", "Should Never Be Used")],
                "Q3": [_fb("Q3", "en_alias", "Alias Show")],
                "Q4": [_fb("Q4", "p1476", "Official P1476 Title")],
                "Q5": [_fb("Q5", "p1448", "Official P1448 Name")],
                "Q6": [_fb("Q6", "enwiki", "Wiki Show (TV series)")],
                "Q7": [_fb("Q7", "romaji_label", "Romaji Sakuhin", lang="ja-latn")],
                "Q8": [],
                "Q9": [
                    _fb("Q9", "en_alias", "Titre Francais", lang="fr"),
                    _fb("Q9", "p1476", "Deutscher Titel", lang="de"),
                    _fb("Q9", "p1448", "Titulo Espanol", lang="es"),
                ],
            },
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 8)
            self.assertEqual(summary["held_back"], 1)

            # Verify fallback SPARQL query only requested Q3..Q9, NOT Q1 or Q2.
            fb_queries = [
                q for q in fake.queries if "schema:isPartOf <https://en.wikipedia.org/>" in q
            ]
            self.assertEqual(len(fb_queries), 1)
            queried_qids = FakeWikidata._query_qids(fb_queries[0])
            self.assertEqual(queried_qids, ["Q3", "Q4", "Q5", "Q6", "Q7", "Q8", "Q9"])
            self.assertNotIn("Q1", queried_qids)
            self.assertNotIn("Q2", queried_qids)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            by_id = {r["anime_id"]: r for r in rows}
            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            id_by_qid = {r["wikidata_qid"]: r["animend_id"] for r in id_rows}

            # Existing titles unchanged.
            self.assertEqual(by_id[id_by_qid["Q1"]]["title"], "Original English")
            self.assertEqual(by_id[id_by_qid["Q1"]]["english_title"], "Original English")
            self.assertEqual(by_id[id_by_qid["Q2"]]["title"], "Original Mul")
            self.assertEqual(by_id[id_by_qid["Q2"]]["english_title"], "")

            # English fallback steps populate both title and english_title.
            self.assertEqual(by_id[id_by_qid["Q3"]]["title"], "Alias Show")
            self.assertEqual(by_id[id_by_qid["Q3"]]["english_title"], "Alias Show")
            self.assertEqual(by_id[id_by_qid["Q4"]]["title"], "Official P1476 Title")
            self.assertEqual(by_id[id_by_qid["Q4"]]["english_title"], "Official P1476 Title")
            self.assertEqual(by_id[id_by_qid["Q5"]]["title"], "Official P1448 Name")
            self.assertEqual(by_id[id_by_qid["Q5"]]["english_title"], "Official P1448 Name")
            self.assertEqual(by_id[id_by_qid["Q6"]]["title"], "Wiki Show")
            self.assertEqual(by_id[id_by_qid["Q6"]]["english_title"], "Wiki Show")

            # Romaji and Japanese label fill title ONLY, leaving english_title empty.
            self.assertEqual(by_id[id_by_qid["Q7"]]["title"], "Romaji Sakuhin")
            self.assertEqual(by_id[id_by_qid["Q7"]]["english_title"], "")
            self.assertEqual(by_id[id_by_qid["Q8"]]["title"], "日本語のみ")
            self.assertEqual(by_id[id_by_qid["Q8"]]["english_title"], "")

            # Q9 has only fr/de/es -> still empty and held back as no_title.
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(len(todo_rows), 1)
            self.assertEqual(todo_rows[0]["wikidata_qid"], "Q9")
            self.assertEqual(todo_rows[0]["reason"], "no_title")
            self.assertEqual(todo_rows[0]["working_title"], "")

            # Verify report tables.
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            fb_section = report.split("## Title Fallback Sources", 1)[1].split(
                "## Run Timing", 1
            )[0]
            self.assertIn("| English alias | 1 |", fb_section)
            self.assertIn("| English P1476/P1448 | 2 |", fb_section)
            self.assertIn("| English Wikipedia | 1 |", fb_section)
            self.assertIn("| Romanised Japanese | 1 |", fb_section)
            self.assertIn("| Japanese label | 1 |", fb_section)
            self.assertIn("| Still empty | 1 |", fb_section)

            timing_section = report.split("## Run Timing", 1)[1]
            for stage in (
                "Class discovery",
                "P4086 discovery",
                "Item details",
                "Title fallback",
                "Enrichment",
                "Collate & report",
                "**Total**",
            ):
                self.assertIn(stage, timing_section)

    def test_title_fallback_priority_order_and_regional_english(self) -> None:
        item = cc.WikidataItem(
            qid="Q42",
            ja_label="日本語",
            romaji_titles=["Romaji"],
            enwiki_title="Wiki Title (film)",
            en_p1476_p1448=["P1476 Title"],
            en_aliases=["Alias Title"],
        )
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("Alias Title", "Alias Title", "en_alias"),
        )
        item.en_aliases = []
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("P1476 Title", "P1476 Title", "en_p1476_p1448"),
        )
        item.en_p1476_p1448 = []
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("Wiki Title", "Wiki Title", "enwiki"),
        )
        item.enwiki_title = ""
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("Romaji", "", "romaji"),
        )
        item.romaji_titles = []
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("日本語", "", "ja_label"),
        )
        item.ja_label = ""
        self.assertEqual(
            cc.resolve_title_and_english_title(item),
            ("", "", "empty"),
        )

        # Verify regional English tags are accepted and exact "en" ranks ahead.
        def _fb(qid: str, prop: str, val: str, lang: str) -> Dict[str, Any]:
            return {
                "item": _uri(f"http://www.wikidata.org/entity/{qid}"),
                "prop": _b(prop),
                "val": _b(val),
                "lang": _b(lang),
            }

        items_map = {
            "Q1": cc.WikidataItem(qid="Q1"),
            "Q2": cc.WikidataItem(qid="Q2"),
            "Q3": cc.WikidataItem(qid="Q3"),
            "Q4": cc.WikidataItem(qid="Q4"),
            "Q5": cc.WikidataItem(qid="Q5"),
        }
        fake = FakeWikidata(
            title_fallbacks={
                "Q1": [
                    _fb("Q1", "en_alias", "British Title", "en-gb"),
                    _fb("Q1", "en_alias", "Neutral English", "en"),
                ],
                "Q2": [_fb("Q2", "en_alias", "Canadian Title", "en-ca")],
                "Q3": [_fb("Q3", "p1476", "US Title", "en-us")],
                "Q4": [_fb("Q4", "p1448", "Australian Title", "en-au")],
                "Q5": [
                    _fb("Q5", "p1448", "Romaji P1448", "ja-latn"),
                    _fb("Q5", "p1476", "Romaji P1476", "ja-Latn-hepburn"),
                    _fb("Q5", "romaji_alias", "Romaji Alias", "ja-latn"),
                    _fb("Q5", "romaji_label", "Romaji Label", "ja-latn"),
                    _fb("Q5", "romaji_label", "French Ignored", "fr"),
                ],
            }
        )
        cc.fetch_title_fallback_data(items_map, fake)
        self.assertEqual(items_map["Q1"].en_aliases[0], "Neutral English")
        self.assertEqual(items_map["Q2"].en_aliases, ["Canadian Title"])
        self.assertEqual(items_map["Q3"].en_p1476_p1448, ["US Title"])
        self.assertEqual(items_map["Q4"].en_p1476_p1448, ["Australian Title"])
        self.assertEqual(
            items_map["Q5"].romaji_titles,
            ["Romaji Label", "Romaji Alias", "Romaji P1476", "Romaji P1448"],
        )

    def test_strip_wiki_disambiguation(self) -> None:
        cases = [
            ("Cowboy Bebop (TV series)", "Cowboy Bebop"),
            ("Akira (1988 film)", "Akira"),
            ("Monster (anime)", "Monster"),
            ("Gunbuster (OVA)", "Gunbuster"),
            ("Devilman Crybaby (ONA)", "Devilman Crybaby"),
            ("Made in Abyss (season 2)", "Made in Abyss"),
            ("Berserk (manga)", "Berserk"),
            ("Evangelion: 3.0+1.0 (Thrice Upon a Time)", "Evangelion: 3.0+1.0 (Thrice Upon a Time)"),
            ("Movie Title (Part 1)", "Movie Title (Part 1)"),
            ("(film)", "(film)"),
        ]
        for raw, expected in cases:
            self.assertEqual(cc.strip_wiki_disambiguation(raw), expected, raw)

    def test_auto_mode_selection_and_corrupt_state_fallback(self) -> None:
        t0 = dt.datetime(2026, 6, 1, 4, 0, tzinfo=dt.timezone.utc)
        fake = FakeWikidata(
            class_members=[("Q10", "Q63952888"), ("Q20", "Q20650540")],
            details={
                "Q10": _make_item_bindings(
                    "Q10", en="Alpha", classes=[("Q63952888", "anime television series")], sitelinks=50
                ),
                "Q20": _make_item_bindings(
                    "Q20", en="Beta", classes=[("Q20650540", "anime film")], sitelinks=30
                ),
            },
            date_modified={
                "Q10": "2026-05-01T00:00:00Z",
                "Q20": "2026-05-01T00:00:00Z",
            },
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            state_path = cat_dir / cc.STATE_FILENAME

            # 1. Missing state -> auto picks full and writes state.
            s1 = cc.run_collate(
                cat_dir, sparql_fn=fake, now_utc=t0, script_fingerprint="fp-v1"
            )
            self.assertEqual(s1["mode"], "full")
            self.assertIn("collation_state.json is missing", s1["mode_reason"])
            state = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(state["script_fingerprint"], "fp-v1")
            self.assertEqual(state["last_run_utc"], "2026-06-01T04:00:00Z")
            self.assertEqual(state["last_full_refresh_utc"], "2026-06-01T04:00:00Z")
            self.assertEqual(state["discovered_qid_count"], 2)
            self.assertEqual(state["manual_qids"], [])

            # 2. Valid state, same fingerprint, 7 days old -> auto picks incremental and preserves last_full_refresh_utc.
            t7 = t0 + dt.timedelta(days=7)
            s2 = cc.run_collate(
                cat_dir, sparql_fn=fake, now_utc=t7, script_fingerprint="fp-v1"
            )
            self.assertEqual(s2["mode"], "incremental")
            state2 = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(state2["last_run_utc"], "2026-06-08T04:00:00Z")
            self.assertEqual(state2["last_full_refresh_utc"], "2026-06-01T04:00:00Z")

            # 3. Fingerprint changed -> auto picks full and resets last_full_refresh_utc.
            t10 = t0 + dt.timedelta(days=10)
            s3 = cc.run_collate(
                cat_dir, sparql_fn=fake, now_utc=t10, script_fingerprint="fp-v2"
            )
            self.assertEqual(s3["mode"], "full")
            self.assertIn("fingerprint changed", s3["mode_reason"])
            state3 = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(state3["last_full_refresh_utc"], "2026-06-11T04:00:00Z")

            # 4. Last full refresh older than 7 days -> auto picks full.
            t18 = t10 + dt.timedelta(days=8)
            s4 = cc.run_collate(
                cat_dir, sparql_fn=fake, now_utc=t18, script_fingerprint="fp-v2"
            )
            self.assertEqual(s4["mode"], "full")
            self.assertIn("7 days", s4["mode_reason"])

            # 5. Corrupt state file -> auto falls back to full cleanly.
            state_path.write_text("{not valid json", encoding="utf-8")
            s5 = cc.run_collate(
                cat_dir, sparql_fn=fake, now_utc=t18 + dt.timedelta(days=1), script_fingerprint="fp-v2"
            )
            self.assertEqual(s5["mode"], "full")
            self.assertIn("unreadable", s5["mode_reason"])

    def test_incremental_fetch_scope_byte_exact_removed_id_and_todo_manual(self) -> None:
        t0 = dt.datetime(2026, 6, 10, 4, 0, tzinfo=dt.timezone.utc)
        t1 = t0 + dt.timedelta(days=7)  # cutoff = 2026-06-07T04:00:00Z

        # 21 valid items so dropping 1 removed item stays under the 5% shrink guard (1/21 = 4.76%).
        base_members = [(f"Q{i}", "Q63952888") for i in range(1, 22)] + [("Q99", "Q999999")]
        base_details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Show {i}",
                classes=[("Q63952888", "anime television series")],
                episodes=["12"],
                sitelinks=100 - i,
            )
            for i in range(1, 22)
        }
        base_details["Q99"] = _make_item_bindings(
            "Q99", en="Held Back Initially", classes=[("Q999999", "unknown")], sitelinks=5
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            fake1 = FakeWikidata(class_members=base_members, details=base_details)
            cc.run_collate(
                cat_dir, sparql_fn=fake1, now_utc=t0, script_fingerprint="fp-inc"
            )
            # Capture exact raw lines for unchanged rows before run 2.
            _, prev_raw_by_id, err = cc.load_previous_catalogue(cat_dir / "animend_catalogue.csv")
            self.assertIsNone(err)
            _, prev_ids = _read_csv_dicts(cat_dir / "animend_ids.csv")
            qid_to_id = {r["wikidata_qid"]: int(r["animend_id"]) for r in prev_ids}

            # Add manual override on Q4 (should force Q4 into changed set).
            m_q4 = {c: "" for c in cc.MANUAL_COLUMNS}
            m_q4["wikidata_qid"] = "Q4"
            m_q4["episodes"] = "24"
            _write_manual(
                cat_dir / "manual.csv",
                cc.MANUAL_COLUMNS,
                [[m_q4[c] for c in cc.MANUAL_COLUMNS]],
            )

            # Run 2 changes:
            # - Q2: modified AFTER cutoff (episodes 12 -> 13)
            # - Q3: modified BEFORE cutoff (must NOT be fetched)
            # - Q4: manual.csv row (must be fetched)
            # - Q21: REMOVED from discovery (dropped from catalogue, kept in animend_ids.csv)
            # - Q99: was in todo.csv, now valid TV class (re-evaluated & included)
            # - Q200: brand new QID (not in animend_ids.csv)
            run2_members = [(f"Q{i}", "Q63952888") for i in range(1, 21)] + [
                ("Q99", "Q63952888"),
                ("Q200", "Q20650540"),
            ]
            run2_details = dict(base_details)
            run2_details["Q2"] = _make_item_bindings(
                "Q2",
                en="Show 2 Updated",
                classes=[("Q63952888", "anime television series")],
                episodes=["13"],
                sitelinks=98,
            )
            run2_details["Q99"] = _make_item_bindings(
                "Q99",
                en="Previously Held Back",
                classes=[("Q63952888", "anime television series")],
                episodes=["6"],
                sitelinks=5,
            )
            run2_details["Q200"] = _make_item_bindings(
                "Q200",
                en="Brand New Movie",
                classes=[("Q20650540", "anime film")],
                sitelinks=12,
            )
            date_mod = {f"Q{i}": "2026-06-01T00:00:00Z" for i in range(1, 21)}
            date_mod["Q2"] = "2026-06-09T00:00:00Z"  # inside window (> 2026-06-07T04:00Z)
            date_mod["Q3"] = "2026-06-07T03:59:59Z"  # outside window

            fake2 = FakeWikidata(
                class_members=run2_members,
                details=run2_details,
                date_modified=date_mod,
            )
            summary2 = cc.run_collate(
                cat_dir, sparql_fn=fake2, now_utc=t1, script_fingerprint="fp-inc"
            )
            self.assertEqual(summary2["mode"], "incremental")

            # Verify detail query fetched ONLY Q2, Q4, Q99, Q200.
            detail_queries = [q for q in fake2.queries if 'BIND("label" AS ?prop)' in q]
            fetched_detail_qids = [
                q for dq in detail_queries for q in FakeWikidata._query_qids(dq)
            ]
            self.assertEqual(sorted(fetched_detail_qids, key=lambda x: int(x[1:])), ["Q2", "Q4", "Q99", "Q200"])

            # Verify unchanged rows (e.g. Q1, Q3, Q5..Q20) are byte-identical raw CSV records.
            _, curr_raw_by_id, err2 = cc.load_previous_catalogue(cat_dir / "animend_catalogue.csv")
            self.assertIsNone(err2)
            for i in [1, 3, *range(5, 21)]:
                aid = qid_to_id[f"Q{i}"]
                self.assertEqual(curr_raw_by_id[aid], prev_raw_by_id[aid], f"Row Q{i} drifted")

            # Verify Q21 was dropped from catalogue BUT retained in animend_ids.csv (never reused).
            removed_id = qid_to_id["Q21"]
            self.assertNotIn(removed_id, curr_raw_by_id)
            _, curr_ids = _read_csv_dicts(cat_dir / "animend_ids.csv")
            curr_id_by_qid = {r["wikidata_qid"]: int(r["animend_id"]) for r in curr_ids}
            self.assertEqual(curr_id_by_qid["Q21"], removed_id)
            self.assertNotEqual(curr_id_by_qid["Q200"], removed_id)
            self.assertGreater(curr_id_by_qid["Q200"], removed_id)

            # Verify Q1..Q20 kept their exact permanent IDs.
            for i in range(1, 21):
                self.assertEqual(curr_id_by_qid[f"Q{i}"], qid_to_id[f"Q{i}"])

            # Verify todo.csv emptied after Q99 resolved.
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_rows, [])

            # Verify manual_qids saved in state and report contains mode + run changes + timing.
            state2 = json.loads((cat_dir / cc.STATE_FILENAME).read_text(encoding="utf-8"))
            self.assertEqual(state2["manual_qids"], ["Q4"])
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("**Mode used:** incremental", report)
            self.assertIn("## Run Changes", report)
            self.assertIn("| Changed | 2 |", report)
            self.assertIn("| New | 2 |", report)
            self.assertIn("| Removed | 1 |", report)
            self.assertIn("| Unchanged | 18 |", report)
            self.assertIn("## Run Timing", report)
            self.assertIn("Date modified check", report)

            # Run 3: remove Q4 from manual.csv -> previous manual_qids must still trigger Q4 re-evaluation!
            _write_manual(cat_dir / "manual.csv", cc.MANUAL_COLUMNS, [])
            fake3 = FakeWikidata(
                class_members=run2_members,
                details=run2_details,
                date_modified=date_mod,
            )
            cc.run_collate(
                cat_dir, sparql_fn=fake3, now_utc=t1 + dt.timedelta(days=7), script_fingerprint="fp-inc"
            )
            dq3 = [
                q
                for dq in fake3.queries
                if 'BIND("label" AS ?prop)' in dq
                for q in FakeWikidata._query_qids(dq)
            ]
            self.assertIn("Q4", dq3)
            _, rows3 = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            q4_row3 = next(r for r in rows3 if int(r["anime_id"]) == curr_id_by_qid["Q4"])
            self.assertEqual(q4_row3["episodes"], "12")

    def test_incremental_equals_full_on_one_changed_item(self) -> None:
        t0 = dt.datetime(2026, 6, 1, 4, 0, tzinfo=dt.timezone.utc)
        t1 = t0 + dt.timedelta(days=7)
        members = [(f"Q{i}", "Q63952888") for i in range(1, 6)]
        details_v1 = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Series {i}",
                classes=[("Q63952888", "anime television series")],
                episodes=["12"],
                sitelinks=100 - i * 10,
            )
            for i in range(1, 6)
        }
        details_v2 = dict(details_v1)
        details_v2["Q3"] = _make_item_bindings(
            "Q3",
            en="Series 3 Revised",
            classes=[("Q63952888", "anime television series")],
            episodes=["24"],
            sitelinks=70,
        )
        date_mod = {f"Q{i}": "2026-05-01T00:00:00Z" for i in range(1, 6)}
        date_mod["Q3"] = "2026-06-06T00:00:00Z"

        with tempfile.TemporaryDirectory() as tmp1, tempfile.TemporaryDirectory() as tmp2:
            dir_inc = Path(tmp1) / "catalogue"
            dir_full = Path(tmp2) / "catalogue"

            cc.run_collate(
                dir_inc,
                sparql_fn=FakeWikidata(class_members=members, details=details_v1),
                now_utc=t0,
                script_fingerprint="fp-eq",
            )
            cc.run_collate(
                dir_full,
                sparql_fn=FakeWikidata(class_members=members, details=details_v1),
                now_utc=t0,
                script_fingerprint="fp-eq",
            )

            s_inc = cc.run_collate(
                dir_inc,
                sparql_fn=FakeWikidata(
                    class_members=members, details=details_v2, date_modified=date_mod
                ),
                now_utc=t1,
                script_fingerprint="fp-eq",
            )
            s_full = cc.run_collate(
                dir_full,
                sparql_fn=FakeWikidata(class_members=members, details=details_v2),
                now_utc=t1,
                mode="full",
                script_fingerprint="fp-eq",
            )
            self.assertEqual(s_inc["mode"], "incremental")
            self.assertEqual(s_full["mode"], "full")
            self.assertEqual(
                (dir_inc / "animend_catalogue.csv").read_bytes(),
                (dir_full / "animend_catalogue.csv").read_bytes(),
            )
            self.assertEqual(
                (dir_inc / "animend_ids.csv").read_bytes(),
                (dir_full / "animend_ids.csv").read_bytes(),
            )

    def test_shrink_guard_blocks_incremental_without_writing_state_or_csv(self) -> None:
        t0 = dt.datetime(2026, 6, 1, 4, 0, tzinfo=dt.timezone.utc)
        t1 = t0 + dt.timedelta(days=7)
        members = [(f"Q{i}", "Q63952888") for i in range(1, 21)]
        details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}", en=f"Item {i}", classes=[("Q63952888", "anime television series")]
            )
            for i in range(1, 21)
        }
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details),
                now_utc=t0,
                script_fingerprint="fp-sg",
            )
            cat_before = (cat_dir / "animend_catalogue.csv").read_bytes()
            state_before = (cat_dir / cc.STATE_FILENAME).read_bytes()

            # Drop 2 of 20 items (10% > 5% limit).
            shrunk_members = members[:18]
            with self.assertRaises(cc.CollationError):
                cc.run_collate(
                    cat_dir,
                    sparql_fn=FakeWikidata(class_members=shrunk_members, details=details),
                    now_utc=t1,
                    script_fingerprint="fp-sg",
                )
            self.assertEqual((cat_dir / "animend_catalogue.csv").read_bytes(), cat_before)
            self.assertEqual((cat_dir / cc.STATE_FILENAME).read_bytes(), state_before)

    def test_stable_popularity_hysteresis_and_full_unchanged_zero_changes(self) -> None:
        # Unit check for ±100 threshold.
        self.assertEqual(cc.apply_stable_popularity(150, "50"), "50")     # diff == 100 -> keep
        self.assertEqual(cc.apply_stable_popularity(151, "50"), "151")    # diff == 101 -> update
        self.assertEqual(cc.apply_stable_popularity(1, "101"), "101")     # diff == 100 -> keep
        self.assertEqual(cc.apply_stable_popularity(1, "102"), "1")       # diff == 101 -> update
        self.assertEqual(cc.apply_stable_popularity(42, ""), "42")        # new title -> computed

        t0 = dt.datetime(2026, 6, 1, 4, 0, tzinfo=dt.timezone.utc)
        # 120 items so we can trigger a >100 rank shift on Q1 and a small shift on Q2.
        members = [(f"Q{i}", "Q63952888") for i in range(1, 121)]
        details_v1 = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Title {i:03d}",
                classes=[("Q63952888", "anime television series")],
                sitelinks=1000 - i,
            )
            for i in range(1, 121)
        }
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details_v1),
                now_utc=t0,
                script_fingerprint="fp-pop",
            )
            # Full run on unchanged data produces zero changed rows.
            s_same = cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details_v1),
                now_utc=t0 + dt.timedelta(days=30),
                mode="full",
                script_fingerprint="fp-pop",
            )
            self.assertEqual(s_same["changed"], 0)
            self.assertEqual(s_same["new"], 0)
            self.assertEqual(s_same["removed"], 0)
            self.assertEqual(s_same["unchanged"], 120)

            # Now: Q1 drops from rank 1 -> rank 120 (shift 119 > 100 -> updates to 120),
            # Q2 moves from rank 2 -> rank 1 (shift 1 <= 100 -> keeps "2"),
            # and Q999 is a brand new title with sitelinks=9999 -> gets computed rank 1.
            details_v2 = dict(details_v1)
            details_v2["Q1"] = _make_item_bindings(
                "Q1", en="Title 001", classes=[("Q63952888", "anime television series")], sitelinks=1
            )
            details_v2["Q999"] = _make_item_bindings(
                "Q999", en="New Hit", classes=[("Q63952888", "anime television series")], sitelinks=9999
            )
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(
                    class_members=members + [("Q999", "Q63952888")],
                    details=details_v2,
                ),
                now_utc=t0 + dt.timedelta(days=31),
                mode="full",
                script_fingerprint="fp-pop",
            )
            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            id_by_qid = {r["wikidata_qid"]: r["animend_id"] for r in id_rows}
            row_by_id = {r["anime_id"]: r for r in rows}

            self.assertEqual(row_by_id[id_by_qid["Q999"]]["popularity"], "1")    # new title -> computed rank
            self.assertEqual(row_by_id[id_by_qid["Q2"]]["popularity"], "2")      # small shift -> kept old value
            self.assertEqual(row_by_id[id_by_qid["Q1"]]["popularity"], "121")    # big shift (1 -> 121) -> updated

    def test_collate_workflow_has_mode_input_and_120m_timeout(self) -> None:
        wf_path = TOOLS_DIR.parent / ".github" / "workflows" / "collate-catalogue.yml"
        wf = wf_path.read_text(encoding="utf-8")
        self.assertIn('cron: "0 4 * * *"', wf)
        self.assertIn("catalogue/manual.csv", wf)
        self.assertIn("workflow_dispatch:", wf)
        self.assertIn("mode:", wf)
        self.assertIn("timeout-minutes: 120", wf)
        self.assertIn('--mode "${{ inputs.mode || \'auto\' }}"', wf)
        self.assertIn("git add catalogue/", wf)

    def test_incremental_rechecks_date_derived_status(self) -> None:
        t0 = dt.datetime(2026, 6, 14, 4, 0, tzinfo=dt.timezone.utc)
        t1 = t0 + dt.timedelta(days=7)  # 2026-06-21 (within 7-day auto full-refresh window)

        members = [
            ("Q1", "Q20650540"),  # Movie starting 2026-06-15 -> Not yet aired on t0, Finished Airing on t1
            ("Q2", "Q63952888"),  # TV starting 2026-01-01, no end date on t0 -> empty status, year 2026 >= 2025
            ("Q3", "Q63952888"),  # TV starting 2020-01-01, no end date -> empty status, year 2020 < 2025 (skip)
            ("Q4", "Q63952888"),  # TV ended 2024-05-01 -> Finished Airing (byte-identical)
        ]
        details_v1 = {
            "Q1": _make_item_bindings(
                "Q1",
                en="Upcoming Movie",
                classes=[("Q20650540", "anime film")],
                pub_dates=[("2026-06-15T00:00:00Z", "11")],
                sitelinks=40,
            ),
            "Q2": _make_item_bindings(
                "Q2",
                en="Recent Ongoing Show",
                classes=[("Q63952888", "anime television series")],
                start_dates=[("2026-01-10T00:00:00Z", "11")],
                sitelinks=30,
            ),
            "Q3": _make_item_bindings(
                "Q3",
                en="Old Unknown End Show",
                classes=[("Q63952888", "anime television series")],
                start_dates=[("2020-04-01T00:00:00Z", "11")],
                sitelinks=20,
            ),
            "Q4": _make_item_bindings(
                "Q4",
                en="Finished Classic",
                classes=[("Q63952888", "anime television series")],
                start_dates=[("2024-01-05T00:00:00Z", "11")],
                end_dates=[("2024-05-01T00:00:00Z", "11")],
                sitelinks=10,
            ),
        }
        details_v2 = dict(details_v1)
        # Q2 also gained a past end date without a recent dateModified (still caught by year >= current - 1 re-check).
        details_v2["Q2"] = _make_item_bindings(
            "Q2",
            en="Recent Ongoing Show",
            classes=[("Q63952888", "anime television series")],
            start_dates=[("2026-01-10T00:00:00Z", "11")],
            end_dates=[("2026-06-20T00:00:00Z", "11")],
            sitelinks=30,
        )
        old_date_modified = {f"Q{i}": "2026-05-01T00:00:00Z" for i in range(1, 5)}

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details_v1),
                now_utc=t0,
                script_fingerprint="fp-status",
            )
            prev_rows, prev_raw, err1 = cc.load_previous_catalogue(cat_dir / "animend_catalogue.csv")
            self.assertIsNone(err1)
            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            id_by_qid = {r["wikidata_qid"]: int(r["animend_id"]) for r in id_rows}
            self.assertEqual(prev_rows[id_by_qid["Q1"]]["status"], "Not yet aired")
            self.assertEqual(prev_rows[id_by_qid["Q2"]]["status"], "")
            self.assertEqual(prev_rows[id_by_qid["Q3"]]["status"], "")
            self.assertEqual(prev_rows[id_by_qid["Q4"]]["status"], "Finished Airing")

            fake2 = FakeWikidata(
                class_members=members,
                details=details_v2,
                date_modified=old_date_modified,
            )
            s2 = cc.run_collate(
                cat_dir,
                sparql_fn=fake2,
                now_utc=t1,
                script_fingerprint="fp-status",
            )
            self.assertEqual(s2["mode"], "incremental")
            self.assertEqual(s2["status_rechecked"], 2)

            # Only Q1 (Not yet aired) and Q2 (empty status, year 2026 >= 2025) were fetched.
            fetched_qids = [
                q
                for dq in fake2.queries
                if 'BIND("label" AS ?prop)' in dq
                for q in FakeWikidata._query_qids(dq)
            ]
            self.assertEqual(sorted(fetched_qids, key=lambda x: int(x[1:])), ["Q1", "Q2"])

            curr_rows, curr_raw, err2 = cc.load_previous_catalogue(cat_dir / "animend_catalogue.csv")
            self.assertIsNone(err2)
            self.assertEqual(curr_rows[id_by_qid["Q1"]]["status"], "Finished Airing")
            self.assertEqual(curr_rows[id_by_qid["Q2"]]["status"], "Finished Airing")
            # Q3 (old empty-status) and Q4 (Finished Airing) remained byte-identical.
            self.assertEqual(curr_raw[id_by_qid["Q3"]], prev_raw[id_by_qid["Q3"]])
            self.assertEqual(curr_raw[id_by_qid["Q4"]], prev_raw[id_by_qid["Q4"]])

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("| Status re-checked | 2 |", report)


class PartLAndJTests(unittest.TestCase):
    """Offline tests for Part L/L2 (cross-reference admission + exclude.csv) and Part J (image coverage)."""

    def test_xref_default_flag_is_true(self) -> None:
        self.assertTrue(cc.XREF_ADMISSION_ENABLED)

    def test_resolve_xref_properties_warns_on_label_mismatch(self) -> None:
        fake = FakeWikidata(
            xref_properties=[
                ("P4086", "Wrong MAL Label"),
                ("P9001", "AniList anime ID"),
                ("P9002", "AniDB anime ID"),
                # ANN and Kitsu intentionally omitted to test missing-property warnings.
            ]
        )
        with self.assertLogs("collate_catalogue", level="WARNING") as cm:
            resolved = cc.resolve_xref_properties(fake)

        self.assertEqual(resolved["anilist"], ("P9001", "AniList anime ID"))
        self.assertEqual(resolved["anidb"], ("P9002", "AniDB anime ID"))
        self.assertNotIn("mal", resolved)
        joined = "\n".join(cm.output)
        self.assertIn("P4086", joined)
        self.assertIn("Wrong MAL Label", joined)
        self.assertIn("Anime News Network anime ID", joined)
        self.assertIn("Kitsu anime ID", joined)

    def test_evaluate_xref_rules_and_type_inference(self) -> None:
        # Would-admit with duration < 30 min -> Special
        ev_special = cc.evaluate_xref_candidate(
            "Q1",
            "Short Special",
            {"mal": "1", "anilist": "2"},
            ["animated work"],
            [("Q900", "animated work")],
            [15.0],
            excluded_qids=set(),
        )
        self.assertEqual(ev_special["outcome"], "would_admit")
        self.assertTrue(ev_special["qualifies"])
        self.assertEqual(ev_special["inferred_type"], "Special")
        self.assertNotIn("type_guessed", ev_special)

        # Series-like -> TV
        ev_tv = cc.evaluate_xref_candidate(
            "Q2",
            "Series Work",
            {"mal": "1", "kitsu": "3"},
            ["animated web series"],
            [("Q901", "animated web series")],
            [45.0],
            excluded_qids=set(),
        )
        self.assertEqual(ev_tv["outcome"], "would_admit")
        self.assertEqual(ev_tv["inferred_type"], "TV")

        # Film-like -> Movie
        ev_movie = cc.evaluate_xref_candidate(
            "Q3",
            "Film Work",
            {"mal": "1", "anidb": "4"},
            ["animated feature"],
            [("Q902", "animated feature")],
            [90.0],
            excluded_qids=set(),
        )
        self.assertEqual(ev_movie["outcome"], "would_admit")
        self.assertEqual(ev_movie["inferred_type"], "Movie")

        # Rule a: fewer than 2 IDs
        ev_a = cc.evaluate_xref_candidate(
            "Q4",
            "One ID",
            {"mal": "1"},
            ["animated series"],
            [("Q901", "animated series")],
            [],
            excluded_qids=set(),
        )
        self.assertEqual(ev_a["outcome"], "rule_a")
        self.assertFalse(ev_a["qualifies"])

        # Rule b (ii): generic TV/web series labels require >= 3 IDs.
        for generic_lbl in (
            "television series",
            "television program",
            "television series season",
            "web series",
            "web series season",
            "miniseries",
        ):
            ev_gen_2 = cc.evaluate_xref_candidate(
                "Q5",
                f"Generic 2 IDs {generic_lbl}",
                {"mal": "1", "anilist": "2"},
                [generic_lbl],
                [("Q903", generic_lbl)],
                [],
                excluded_qids=set(),
            )
            self.assertEqual(ev_gen_2["outcome"], "rule_a", msg=generic_lbl)
            self.assertFalse(ev_gen_2["qualifies"], msg=generic_lbl)

            ev_gen_3 = cc.evaluate_xref_candidate(
                "Q5",
                f"Generic 3 IDs {generic_lbl}",
                {"mal": "1", "anilist": "2", "anidb": "3"},
                [generic_lbl],
                [("Q903", generic_lbl)],
                [],
                excluded_qids=set(),
            )
            self.assertEqual(ev_gen_3["outcome"], "would_admit", msg=generic_lbl)
            self.assertTrue(ev_gen_3["qualifies"], msg=generic_lbl)
            self.assertEqual(ev_gen_3["inferred_type"], "TV", msg=generic_lbl)

        # Rule b (iii): no class label at all requires >= 4 IDs.
        ev_nolabel_3 = cc.evaluate_xref_candidate(
            "Q55",
            "No Class 3 IDs",
            {"mal": "1", "anilist": "2", "anidb": "3"},
            [],
            [],
            [15.0],
            excluded_qids=set(),
        )
        self.assertEqual(ev_nolabel_3["outcome"], "rule_b")
        self.assertFalse(ev_nolabel_3["qualifies"])

        ev_nolabel_4 = cc.evaluate_xref_candidate(
            "Q56",
            "No Class 4 IDs",
            {"mal": "1", "anilist": "2", "anidb": "3", "ann": "4"},
            [],
            [],
            [15.0],
            excluded_qids=set(),
        )
        self.assertEqual(ev_nolabel_4["outcome"], "would_admit")
        self.assertTrue(ev_nolabel_4["qualifies"])
        self.assertEqual(ev_nolabel_4["inferred_type"], "Special")

        # Rule c: excluded P31 class label terms (Part L + Part L2)
        for term in (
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
        ):
            ev_c = cc.evaluate_xref_candidate(
                "Q6",
                f"Banned {term}",
                {"mal": "1", "anilist": "2", "anidb": "3"},
                [f"animated {term}"],
                [("Q904", f"animated {term}")],
                [],
                excluded_qids=set(),
            )
            self.assertEqual(ev_c["outcome"], "rule_c", msg=f"term={term}")
            self.assertFalse(ev_c["qualifies"], msg=f"term={term}")

        # Unclear type without 'anime' or with <3 IDs -> rejected
        ev_unclear = cc.evaluate_xref_candidate(
            "Q7",
            "Unclear Format",
            {"mal": "1", "anilist": "2", "anidb": "3"},
            ["animated work"],
            [("Q905", "animated work")],
            [],
            excluded_qids=set(),
        )
        self.assertEqual(ev_unclear["outcome"], "unclear_type")
        self.assertFalse(ev_unclear["qualifies"])

        ev_anime_2 = cc.evaluate_xref_candidate(
            "Q71",
            "Anime Only 2 IDs",
            {"mal": "1", "anilist": "2"},
            ["anime project"],
            [("Q906", "anime project")],
            [],
            excluded_qids=set(),
        )
        self.assertEqual(ev_anime_2["outcome"], "unclear_type")
        self.assertFalse(ev_anime_2["qualifies"])

        # Part P: guess_anime_xref_type is removed; unclear-type 'anime' items with >= 3 IDs are held back.
        self.assertFalse(hasattr(cc, "guess_anime_xref_type"))
        for qid_t, label_t, durs_t, eps_t in (
            ("Q72", "anime", [90.0], ["1"]),
            ("Q73", "anime project", [35.0], ["1"]),
            ("Q74", "anime", [24.0], ["12"]),
            ("Q75", "anime", [], []),
        ):
            ev_held = cc.evaluate_xref_candidate(
                qid_t,
                f"Unclear {qid_t}",
                {"mal": "1", "anilist": "2", "anidb": "3"},
                [label_t],
                [("Q907", label_t)],
                durs_t,
                excluded_qids=set(),
                episodes=eps_t,
            )
            # 24 min single duration with 12 episodes is still unclear because ep_count != 1.
            self.assertFalse(ev_held["qualifies"], msg=qid_t)
            self.assertEqual(ev_held["outcome"], "unclear_type", msg=qid_t)
            self.assertEqual(ev_held["inferred_type"], "", msg=qid_t)
            self.assertNotIn("type_guessed", ev_held, msg=qid_t)

        # Excluded QID overrides qualifying candidate
        ev_excl = cc.evaluate_xref_candidate(
            "Q8",
            "Excluded Candidate",
            {"mal": "1", "anilist": "2"},
            ["animated series"],
            [("Q901", "animated series")],
            [],
            excluded_qids={"Q8"},
        )
        self.assertEqual(ev_excl["outcome"], "excluded")
        self.assertFalse(ev_excl["qualifies"])

    def test_xref_report_only_leaves_catalogue_unchanged_and_enabled_admits_adult_tagged(self) -> None:
        members = [
            ("Q1", "Q63952888"),
            ("Q2", "Q999001"),
            ("Q3", "Q999002"),
            ("Q4", "Q999003"),
            ("Q5", "Q999004"),
            ("Q6", "Q999005"),
            ("Q7", "Q999006"),
        ]
        details = {
            "Q1": _make_item_bindings(
                "Q1", en="Included TV", classes=[("Q63952888", "anime television series")], sitelinks=10
            ),
            "Q2": _make_item_bindings(
                "Q2",
                en="Candidate Adult Series",
                classes=[("Q999001", "animated adult series")],
                genres=["hentai"],
                sitelinks=5,
            ),
            "Q3": _make_item_bindings(
                "Q3", en="Only One ID", classes=[("Q999002", "animated series")], sitelinks=4
            ),
            "Q4": _make_item_bindings(
                "Q4", en="No Anim Class", classes=[("Q999003", "novel")], sitelinks=3
            ),
            "Q5": _make_item_bindings(
                "Q5", en="Animated MV", classes=[("Q999004", "animated music video")], sitelinks=2
            ),
            "Q6": _make_item_bindings(
                "Q6", en="Unclear Animated", classes=[("Q999005", "animated work")], sitelinks=1
            ),
            "Q7": _make_item_bindings(
                "Q7",
                en="Guessed Anime Movie",
                classes=[("Q999006", "anime")],
                episodes=["1"],
                durations=[("95", "Q7727")],
                sitelinks=6,
            ),
        }
        xref_props = [
            ("P4086", "MyAnimeList anime ID"),
            ("P9100", "AniList anime ID"),
            ("P9101", "AniDB anime ID"),
            ("P9102", "Anime News Network anime ID"),
            ("P9103", "Kitsu anime ID"),
        ]
        xref_candidates = {
            "Q2": {
                "class_labels": [("Q999001", "animated adult series")],
                "ext_ids": {"P4086": "111", "P9100": "222"},
            },
            "Q3": {
                "class_labels": [("Q999002", "animated series")],
                "ext_ids": {"P4086": "333"},
            },
            "Q4": {
                "class_labels": [("Q999003", "novel")],
                "ext_ids": {"P4086": "444", "P9100": "555"},
            },
            "Q5": {
                "class_labels": [("Q999004", "animated music video")],
                "ext_ids": {"P4086": "666", "P9101": "777"},
            },
            "Q6": {
                "class_labels": [("Q999005", "animated work")],
                "ext_ids": {"P4086": "888", "P9102": "999"},
            },
            "Q7": {
                "class_labels": [("Q999006", "anime")],
                "ext_ids": {"P4086": "101", "P9100": "102", "P9101": "103"},
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            fake = FakeWikidata(
                class_members=members,
                details=details,
                xref_properties=xref_props,
                xref_candidates=xref_candidates,
            )
            with mock.patch.object(cc, "XREF_ADMISSION_ENABLED", False):
                summary_off = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary_off["total"], 1)
            self.assertEqual(summary_off["xref_summary"]["would_admit"], 1)
            self.assertEqual(summary_off["xref_summary"]["admitted"], 0)
            self.assertNotIn("guessed_type", summary_off["xref_summary"])
            self.assertEqual(summary_off["xref_summary"]["rule_a"], 1)
            self.assertEqual(summary_off["xref_summary"]["rule_b"], 1)
            self.assertEqual(summary_off["xref_summary"]["rule_c"], 1)
            self.assertEqual(summary_off["xref_summary"]["unclear_type"], 2)

            header, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual([r["title"] for r in rows], ["Included TV"])
            self.assertNotIn("image_url", header)
            self.assertNotIn("poster", header)
            _, todo_off = _read_csv_dicts(cat_dir / "todo.csv")
            todo_reasons_off = {r["wikidata_qid"]: r["reason"] for r in todo_off}
            self.assertEqual(todo_reasons_off["Q6"], "unclear_type")
            self.assertEqual(todo_reasons_off["Q7"], "unclear_type")
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("## Cross-Reference Admission", report)
            self.assertIn("`would_admit`", report)
            self.assertIn("**Held back for unclear type:** 2", report)
            self.assertNotIn("Guessed type", report)
            self.assertIn("`rule_a`", report)
            self.assertIn("`rule_b`", report)
            self.assertIn("`rule_c`", report)
            self.assertIn("`unclear_type`", report)
            self.assertIn("Candidate Adult Series", report)

            # Confirm starter exclude.csv was created with exact header.
            excl_header, excl_rows = _read_csv_dicts(cat_dir / "exclude.csv")
            self.assertEqual(excl_header, ["wikidata_qid", "reason"])
            self.assertEqual(excl_rows, [])

            # With default XREF_ADMISSION_ENABLED = True, only Q2 (clear type TV) is admitted.
            # Q6 and Q7 (unclear type) are held back in todo.csv with reason unclear_type.
            cat_dir_on = Path(tmp) / "catalogue_on"
            summary_on = cc.run_collate(cat_dir_on, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary_on["total"], 2)
            self.assertEqual(summary_on["xref_summary"]["admitted"], 1)
            self.assertEqual(summary_on["xref_summary"]["unclear_type"], 2)
            self.assertNotIn("guessed_type", summary_on["xref_summary"])
            _, rows_on = _read_csv_dicts(cat_dir_on / "animend_catalogue.csv")
            by_title = {r["title"]: r for r in rows_on}
            self.assertEqual(by_title["Candidate Adult Series"]["type"], "TV")
            self.assertEqual(by_title["Candidate Adult Series"]["rating"], "Rx - Hentai")
            self.assertIn("Hentai", json.loads(by_title["Candidate Adult Series"]["genres"]))
            self.assertNotIn("Guessed Anime Movie", by_title)
            _, todo_on = _read_csv_dicts(cat_dir_on / "todo.csv")
            todo_reasons_on = {r["wikidata_qid"]: r["reason"] for r in todo_on}
            self.assertEqual(todo_reasons_on["Q6"], "unclear_type")
            self.assertEqual(todo_reasons_on["Q7"], "unclear_type")
            report_on = (cat_dir_on / "report.md").read_text(encoding="utf-8")
            self.assertIn("**Held back for unclear type:** 2", report_on)
            self.assertNotIn("guessed:", report_on)

    def test_exclude_csv_blocks_wikidata_and_xref_and_keeps_registry_id(self) -> None:
        members = [("Q1", "Q63952888"), ("Q2", "Q63952888"), ("Q3", "Q999001")]
        details = {
            "Q1": _make_item_bindings(
                "Q1", en="Keep Me", classes=[("Q63952888", "anime television series")], sitelinks=10
            ),
            "Q2": _make_item_bindings(
                "Q2", en="Excluded Direct", classes=[("Q63952888", "anime television series")], sitelinks=9
            ),
            "Q3": _make_item_bindings(
                "Q3", en="Excluded Xref", classes=[("Q999001", "animated series")], sitelinks=8
            ),
        }
        xref_candidates = {
            "Q3": {
                "class_labels": [("Q999001", "animated series")],
                "ext_ids": {"P4086": "11", "P8729": "22"},
            }
        }
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cat_dir.mkdir(parents=True)
            # Pre-seed registry with an existing ID for Q2.
            _write_manual(
                cat_dir / "animend_ids.csv",
                cc.ID_REGISTRY_COLUMNS,
                [["1000042", "AM-1000042", "Q2"]],
            )
            _write_manual(
                cat_dir / "exclude.csv",
                cc.EXCLUDE_COLUMNS,
                [["Q2", "not anime"], ["Q3", "manual block"]],
            )
            fake = FakeWikidata(
                class_members=members,
                details=details,
                xref_candidates=xref_candidates,
            )
            with mock.patch.object(cc, "XREF_ADMISSION_ENABLED", True):
                summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            self.assertEqual(summary["total"], 1)
            self.assertEqual(summary["excluded_count"], 2)
            _, cat_rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual([r["title"] for r in cat_rows], ["Keep Me"])

            # Q2 keeps its existing registry ID so it is never reused.
            _, id_rows = _read_csv_dicts(cat_dir / "animend_ids.csv")
            id_by_qid = {r["wikidata_qid"]: r["animend_id"] for r in id_rows}
            self.assertEqual(id_by_qid["Q2"], "1000042")
            self.assertNotEqual(id_by_qid["Q1"], "1000042")

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("**Excluded (`exclude.csv`):** 2", report)
            self.assertIn("`excluded`", report)

    def test_classify_commons_licence_groups(self) -> None:
        self.assertEqual(cc.classify_commons_licence("CC0"), "CC0/public domain")
        self.assertEqual(cc.classify_commons_licence("Public domain"), "CC0/public domain")
        self.assertEqual(cc.classify_commons_licence("PD-Japan"), "CC0/public domain")
        self.assertEqual(cc.classify_commons_licence("CC BY 4.0"), "CC BY")
        self.assertEqual(cc.classify_commons_licence("CC-BY 3.0"), "CC BY")
        self.assertEqual(cc.classify_commons_licence("CC BY-SA 4.0"), "CC BY-SA")
        self.assertEqual(cc.classify_commons_licence("CC-BY-SA 3.0"), "CC BY-SA")
        # NC/ND must take precedence over CC BY / CC BY-SA.
        self.assertEqual(cc.classify_commons_licence("CC BY-NC-SA 4.0"), "NC/ND")
        self.assertEqual(cc.classify_commons_licence("CC BY-ND 4.0"), "NC/ND")
        self.assertEqual(cc.classify_commons_licence("CC-BY-NC 2.0"), "NC/ND")
        self.assertEqual(cc.classify_commons_licence("Fair use"), "unknown")
        self.assertEqual(cc.classify_commons_licence(""), "unknown")

    def test_fetch_commons_image_info_batches_of_50_rate_limits_and_normalizes(self) -> None:
        files = [f"Anime_{i}.jpg" for i in range(65)]
        seen_requests: List[Tuple[str, str, int]] = []
        sleeps: List[float] = []

        class _FakeResp:
            def __init__(self, payload: Dict[str, Any]) -> None:
                self._raw = json.dumps(payload).encode("utf-8")

            def read(self) -> bytes:
                return self._raw

            def __enter__(self) -> "_FakeResp":
                return self

            def __exit__(self, *args: Any) -> None:
                return None

        def _fake_opener(req: Any, timeout: int = 30) -> _FakeResp:
            parsed = urllib.parse.urlparse(req.full_url)
            params = urllib.parse.parse_qs(parsed.query)
            titles = params["titles"][0].split("|")
            seen_requests.append((req.get_header("User-agent"), parsed.netloc, len(titles)))
            pages: Dict[str, Any] = {}
            normalized: List[Dict[str, str]] = []
            for idx, title in enumerate(titles):
                pages[str(idx)] = {
                    "title": title,
                    "imageinfo": [
                        {
                            "extmetadata": {
                                "LicenseShortName": {"value": "CC BY-SA 4.0"},
                                "Artist": {"value": "<a>Studio Author</a>"},
                                "Credit": {"value": "Own work"},
                            }
                        }
                    ],
                }
            if titles:
                orig = titles[0].replace(" ", "_")
                normalized.append({"from": orig, "to": titles[0]})
            return _FakeResp({"query": {"normalized": normalized, "pages": pages}})

        meta = cc.fetch_commons_image_info(
            files,
            user_agent="AniMendTest/1.0",
            sleep_fn=sleeps.append,
            rate_limit_seconds=0.25,
            opener=_fake_opener,
        )
        self.assertEqual(len(seen_requests), 2)
        self.assertEqual(seen_requests[0], ("AniMendTest/1.0", "commons.wikimedia.org", 50))
        self.assertEqual(seen_requests[1], ("AniMendTest/1.0", "commons.wikimedia.org", 15))
        self.assertEqual(sleeps, [0.25])
        self.assertEqual(meta["Anime 0.jpg"]["licence"], "CC BY-SA 4.0")
        self.assertEqual(meta["Anime 0.jpg"]["author"], "Studio Author")
        self.assertEqual(meta["Anime 64.jpg"]["credit"], "Own work")

    def test_image_coverage_report_counts_and_20_example_cap(self) -> None:
        members = [(f"Q{i}", "Q63952888") for i in range(1, 26)]
        details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Anime {i}",
                classes=[("Q63952888", "anime television series")],
                sitelinks=100 - i,
            )
            for i in range(1, 26)
        }
        image_statements: Dict[str, List[Tuple[str, str]]] = {}
        commons_meta: Dict[str, Dict[str, str]] = {}
        for i in range(1, 26):
            imgs: List[Tuple[str, str]] = [("P18", f"img_{i}.jpg")]
            if i <= 3:
                imgs.append(("P3383", f"poster_{i}.jpg"))
            if i <= 2:
                imgs.append(("P154", f"logo_{i}.png"))
            image_statements[f"Q{i}"] = imgs

            if i <= 5:
                commons_meta[f"img {i}.jpg"] = {"licence": "CC0", "author": "A", "credit": "C"}
            elif i <= 10:
                commons_meta[f"img {i}.jpg"] = {"licence": "CC BY 4.0", "author": "A", "credit": "C"}
            elif i <= 15:
                commons_meta[f"img {i}.jpg"] = {"licence": "CC BY-SA 4.0", "author": "A", "credit": "C"}
            elif i <= 20:
                commons_meta[f"img {i}.jpg"] = {"licence": "CC BY-NC-SA 4.0", "author": "A", "credit": "C"}
            else:
                commons_meta[f"img {i}.jpg"] = {"licence": "All rights reserved", "author": "A", "credit": "C"}
            if i <= 3:
                commons_meta[f"poster {i}.jpg"] = {"licence": "CC BY-SA 4.0", "author": "A", "credit": "C"}
            if i <= 2:
                commons_meta[f"logo {i}.png"] = {"licence": "Public domain", "author": "A", "credit": "C"}

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            summary = cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(
                    class_members=members,
                    details=details,
                    image_statements=image_statements,
                ),
                commons_fn=lambda _files: commons_meta,
                today=FIXED_TODAY,
            )
            cov = summary["image_coverage"]
            self.assertEqual(cov["property_counts"], {"P3383": 3, "P154": 2, "P18": 25})
            self.assertEqual(cov["licence_counts"]["CC0/public domain"], 7)  # 5 img + 2 logo
            self.assertEqual(cov["licence_counts"]["CC BY"], 5)
            self.assertEqual(cov["licence_counts"]["CC BY-SA"], 8)  # 5 img + 3 poster
            self.assertEqual(cov["licence_counts"]["NC/ND"], 5)
            self.assertEqual(cov["licence_counts"]["unknown"], 5)
            self.assertEqual(cov["acceptable_titles"], 15)
            self.assertEqual(len(cov["examples"]), 20)

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("## Image Coverage", report)
            self.assertIn("| `P3383` | Film poster | 3 |", report)
            self.assertIn("| `P154` | Logo | 2 |", report)
            self.assertIn("| `P18` | Image | 25 |", report)
            self.assertIn(
                "Titles with at least one image in an acceptable licence (CC0/public domain, CC BY, CC BY-SA):** 15",
                report,
            )
            self.assertIn("### Example Titles (up to 20)", report)
            header, _ = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual(header, cc.OUTPUT_COLUMNS)

    def test_include_csv_admits_overrides_and_exclude_wins(self) -> None:
        members = [
            ("Q1", "Q63952888"),
            ("Q2", "Q999001"),  # included via include.csv with clear series label -> admitted (skips rules a/b/c)
            ("Q3", "Q999002"),  # in both include.csv and exclude.csv -> exclude wins
            ("Q4", "Q999003"),  # included via include.csv with unclear type -> held back as unclear_type
        ]
        details = {
            "Q1": _make_item_bindings(
                "Q1", en="Normal TV", classes=[("Q63952888", "anime television series")], sitelinks=10
            ),
            "Q2": _make_item_bindings(
                "Q2", en="Included Clear Series", classes=[("Q999001", "television series")], sitelinks=5
            ),
            "Q3": _make_item_bindings(
                "Q3", en="Excluded Override", classes=[("Q999002", "animated series")], sitelinks=6
            ),
            "Q4": _make_item_bindings(
                "Q4",
                en="Included Unclear Type",
                classes=[("Q999003", "anime project")],
                episodes=["1"],
                durations=[("90", "Q7727")],
                sitelinks=7,
            ),
        }
        xref_candidates = {
            "Q2": {"class_labels": [("Q999001", "television series")], "ext_ids": {}},
            "Q3": {"class_labels": [("Q999002", "animated series")], "ext_ids": {"P4086": "1", "P8729": "2"}},
            "Q4": {"class_labels": [("Q999003", "anime project")], "ext_ids": {"P4086": "3"}},
        }
        fake = FakeWikidata(
            class_members=members, details=details, xref_candidates=xref_candidates
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp) / "catalogue"
            cat_dir.mkdir(parents=True)
            _write_manual(
                cat_dir / "include.csv",
                cc.INCLUDE_COLUMNS,
                [["Q2", "clear series label, skip rule a"], ["Q3", "should lose to exclude"], ["Q4", "unclear type"]],
            )
            _write_manual(
                cat_dir / "exclude.csv",
                cc.EXCLUDE_COLUMNS,
                [["Q3", "explicitly excluded"]],
            )
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 2)
            self.assertEqual(summary["xref_summary"]["included_via_include_csv"], 1)
            self.assertEqual(summary["xref_summary"]["unclear_type"], 1)
            self.assertEqual(summary["xref_summary"]["excluded"], 1)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            by_title = {r["title"]: r for r in rows}
            self.assertIn("Normal TV", by_title)
            self.assertIn("Included Clear Series", by_title)
            self.assertEqual(by_title["Included Clear Series"]["type"], "TV")
            self.assertNotIn("Excluded Override", by_title)
            self.assertNotIn("Included Unclear Type", by_title)

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            todo_by_qid = {r["wikidata_qid"]: r["reason"] for r in todo_rows}
            self.assertEqual(todo_by_qid.get("Q4"), "unclear_type")
            self.assertNotIn("Q3", todo_by_qid)

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn("**Included via include.csv:** 1", report)
            self.assertIn("**Held back for unclear type:** 1", report)
            self.assertIn("**Excluded (`exclude.csv`):** 1", report)

    def test_include_csv_missing_and_header_only_are_fine(self) -> None:
        members = [("Q1", "Q63952888")]
        details = {
            "Q1": _make_item_bindings(
                "Q1", en="Only TV", classes=[("Q63952888", "anime television series")], sitelinks=10
            ),
        }
        fake = FakeWikidata(class_members=members, details=details)
        with tempfile.TemporaryDirectory() as tmp:
            # Missing include.csv is fine and must NOT be created by collator.
            missing_dir = Path(tmp) / "missing"
            s1 = cc.run_collate(missing_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(s1["total"], 1)
            self.assertEqual(s1["xref_summary"]["included_via_include_csv"], 0)
            self.assertFalse((missing_dir / "include.csv").exists())

            # Header-only include.csv is fine.
            header_dir = Path(tmp) / "header_only"
            header_dir.mkdir(parents=True)
            _write_manual(header_dir / "include.csv", cc.INCLUDE_COLUMNS, [])
            s2 = cc.run_collate(header_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(s2["total"], 1)
            self.assertEqual(s2["xref_summary"]["included_via_include_csv"], 0)


PART_Q_HEADING = (
    "## Held back: not made in Japan, Korea or China "
    "(no Japanese, Chinese or Korean language)"
)


class PartQOriginCountryTests(unittest.TestCase):
    def test_details_query_fetches_p364_and_p495_in_same_pass(self) -> None:
        query = cc.build_details_query(["Q1", "Q2"])
        self.assertIn("wdt:P364 ?origLang", query)
        self.assertIn("FILTER(ISIRI(?origLang))", query)
        self.assertIn('BIND("original_language" AS ?prop)', query)
        self.assertIn("wdt:P495 ?country", query)
        self.assertIn("FILTER(ISIRI(?country))", query)
        self.assertIn('BIND("country_of_origin" AS ?prop)', query)
        self.assertIn('FILTER(LANG(?origLangLabel) = "en")', query)
        self.assertIn('FILTER(LANG(?countryLabel) = "en")', query)

    def test_has_allowed_origin_language_terms_and_unlabelled(self) -> None:
        for term in (
            "Japanese",
            "Standard Chinese",
            "Mandarin",
            "Putonghua",
            "Cantonese",
            "Taiwanese Hokkien",
            "Hakka",
            "Taiwanese",
            "Korean",
        ):
            with self.subTest(term=term):
                self.assertTrue(cc.has_allowed_origin_language([("Q1", term)]))
        self.assertFalse(cc.has_allowed_origin_language([]))
        self.assertFalse(cc.has_allowed_origin_language([("Q999", "")]))
        self.assertFalse(cc.has_allowed_origin_language([("Q999", "   ")]))
        self.assertFalse(cc.has_allowed_origin_language([("Q1860", "English"), ("Q999", "")]))
        self.assertTrue(
            cc.has_allowed_origin_language([("Q1860", "English"), ("Q5287", "Japanese")])
        )

    def test_origin_country_and_language_filter_rules_todo_and_report(self) -> None:
        members = [
            ("Q1", "Q63952888"),   # US + Japanese -> stays (language rescue)
            ("Q2", "Q63952888"),   # US + English -> held back
            ("Q3", "Q63952888"),   # US + no language -> held back
            ("Q4", "Q63952888"),   # Arabic + Japanese -> stays (language rescue)
            ("Q5", "Q63952888"),   # India + Japanese -> stays (language rescue)
            ("Q6", "Q63952888"),   # Japan + English -> stays
            ("Q7", "Q63952888"),   # South Korea -> stays
            ("Q8", "Q63952888"),   # People's Republic of China -> stays
            ("Q9", "Q63952888"),   # Hong Kong -> stays
            ("Q10", "Q63952888"),  # Taiwan -> stays
            ("Q11", "Q63952888"),  # Macau -> stays
            ("Q12", "Q63952888"),  # France + French -> held back
            ("Q13", "Q63952888"),  # Japan + US -> stays
            ("Q14", "Q63952888"),  # Missing country + English -> stays (no P495)
            ("Q15", "Q63952888"),  # Both missing -> stays (no P495)
            ("Q16", "Q63952888"),  # US + Japanese in exclude.csv -> excluded wins
            ("Q17", "Q63952888"),  # US + English in include.csv -> STILL held back
            ("Q18", "Q63952888"),  # US + unlabelled P364 -> held back (missing lang doesn't protect)
        ]
        details = {
            "Q1": _make_item_bindings(
                "Q1", en="US With Japanese", classes=[("Q63952888", "anime television series")],
                sitelinks=50,
                original_languages=[("Q5287", "Japanese")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q2": _make_item_bindings(
                "Q2", en="US With English", classes=[("Q63952888", "anime television series")],
                sitelinks=48,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q3": _make_item_bindings(
                "Q3", en="US No Lang", classes=[("Q63952888", "anime television series")],
                sitelinks=46,
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q4": _make_item_bindings(
                "Q4", en="Arabic With Japanese", classes=[("Q63952888", "anime television series")],
                sitelinks=44,
                original_languages=[("Q5287", "Japanese")],
                countries_of_origin=[("Q9993", "Arabic")],
            ),
            "Q5": _make_item_bindings(
                "Q5", en="India With Japanese", classes=[("Q63952888", "anime television series")],
                sitelinks=42,
                original_languages=[("Q5287", "Japanese")],
                countries_of_origin=[("Q668", "India")],
            ),
            "Q6": _make_item_bindings(
                "Q6", en="Japan Any Lang", classes=[("Q63952888", "anime television series")],
                sitelinks=40,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q17", "Japan")],
            ),
            "Q7": _make_item_bindings(
                "Q7", en="South Korea Show", classes=[("Q63952888", "anime television series")],
                sitelinks=35,
                countries_of_origin=[("Q884", "South Korea")],
            ),
            "Q8": _make_item_bindings(
                "Q8", en="China Show", classes=[("Q63952888", "anime television series")],
                sitelinks=30,
                countries_of_origin=[("Q148", "People's Republic of China")],
            ),
            "Q9": _make_item_bindings(
                "Q9", en="Hong Kong Show", classes=[("Q63952888", "anime television series")],
                sitelinks=25,
                countries_of_origin=[("Q8646", "Hong Kong")],
            ),
            "Q10": _make_item_bindings(
                "Q10", en="Taiwan Show", classes=[("Q63952888", "anime television series")],
                sitelinks=22,
                countries_of_origin=[("Q865", "Taiwan")],
            ),
            "Q11": _make_item_bindings(
                "Q11", en="Macau Show", classes=[("Q63952888", "anime television series")],
                sitelinks=20,
                countries_of_origin=[("Q14773", "Macau")],
            ),
            "Q12": _make_item_bindings(
                "Q12", en="France Only Show", classes=[("Q63952888", "anime television series")],
                sitelinks=19,
                original_languages=[("Q150", "French")],
                countries_of_origin=[("Q142", "France")],
            ),
            "Q13": _make_item_bindings(
                "Q13", en="Japan US CoProd", classes=[("Q63952888", "anime television series")],
                sitelinks=18,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q17", "Japan"), ("Q30", "United States")],
            ),
            "Q14": _make_item_bindings(
                "Q14", en="Missing Country English Lang", classes=[("Q63952888", "anime television series")],
                sitelinks=15,
                original_languages=[("Q1860", "English")],
            ),
            "Q15": _make_item_bindings(
                "Q15", en="Missing Both", classes=[("Q63952888", "anime television series")],
                sitelinks=14,
            ),
            "Q16": _make_item_bindings(
                "Q16", en="Excluded US Japanese", classes=[("Q63952888", "anime television series")],
                sitelinks=12,
                original_languages=[("Q5287", "Japanese")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q17": _make_item_bindings(
                "Q17", en="Included US English", classes=[("Q63952888", "anime television series")],
                sitelinks=11,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q18": _make_item_bindings(
                "Q18", en="US Unlabelled Lang", classes=[("Q63952888", "anime television series")],
                sitelinks=10,
                original_languages=[("Q999", "")],
                countries_of_origin=[("Q30", "United States")],
            ),
        }
        fake = FakeWikidata(class_members=members, details=details)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            _write_manual(cat_dir / "exclude.csv", cc.EXCLUDE_COLUMNS, [["Q16", "user excluded"]])
            _write_manual(cat_dir / "include.csv", cc.INCLUDE_COLUMNS, [["Q17", "try override"]])

            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 12)
            self.assertEqual(summary["held_back"], 5)

            # Verify no extra full pass beyond the single batched details query.
            detail_queries = [q for q in fake.queries if 'BIND("label" AS ?prop)' in q]
            self.assertEqual(len(detail_queries), 1)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            titles = {r["title"] for r in rows}
            self.assertEqual(
                titles,
                {
                    "US With Japanese",
                    "Arabic With Japanese",
                    "India With Japanese",
                    "Japan Any Lang",
                    "South Korea Show",
                    "China Show",
                    "Hong Kong Show",
                    "Taiwan Show",
                    "Macau Show",
                    "Japan US CoProd",
                    "Missing Country English Lang",
                    "Missing Both",
                },
            )

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            todo_by_qid = {r["wikidata_qid"]: r["reason"] for r in todo_rows}
            self.assertEqual(
                todo_by_qid,
                {
                    "Q2": "not_japanese_or_chinese",
                    "Q3": "not_japanese_or_chinese",
                    "Q12": "not_japanese_or_chinese",
                    "Q17": "not_japanese_or_chinese",
                    "Q18": "not_japanese_or_chinese",
                },
            )
            self.assertNotIn("Q16", todo_by_qid)

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            self.assertIn(PART_Q_HEADING, report)
            section = report.split(PART_Q_HEADING, 1)[1]
            self.assertIn("- **Held back (`not_japanese_or_chinese`):** 5", section)
            self.assertIn("- **Titles with no P495 (stayed):** 2", section)
            self.assertIn(
                "- **Kept by P364 language despite other P495 country (stayed):** 3",
                section,
            )
            self.assertIn("| `Q2` | US With English | English | United States |", section)
            self.assertIn("| `Q3` | US No Lang | *(none)* | United States |", section)
            self.assertIn("| `Q12` | France Only Show | French | France |", section)
            self.assertIn("| `Q17` | Included US English | English | United States |", section)
            self.assertNotIn("Excluded US Japanese", section)

    def test_xref_admitted_us_english_held_back_even_with_include_csv(self) -> None:
        p4086 = ["Q201", "Q202"]
        details = {
            "Q201": _make_item_bindings(
                "Q201",
                en="Xref US English",
                classes=[("Q5398426", "television series")],
                sitelinks=10,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q202": _make_item_bindings(
                "Q202",
                en="Xref Japan",
                classes=[("Q5398426", "television series")],
                sitelinks=12,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q17", "Japan")],
            ),
        }
        xref_candidates = {
            "Q201": {
                "class_labels": [("Q5398426", "television series")],
                "ext_ids": {"P4086": "1", "P8729": "2", "P5646": "3"},
            },
            "Q202": {
                "class_labels": [("Q5398426", "television series")],
                "ext_ids": {"P4086": "4", "P8729": "5", "P5646": "6"},
            },
        }
        fake = FakeWikidata(p4086_qids=p4086, details=details, xref_candidates=xref_candidates)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            _write_manual(cat_dir / "include.csv", cc.INCLUDE_COLUMNS, [["Q201", "force include"]])
            cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual([r["title"] for r in rows], ["Xref Japan"])

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(len(todo_rows), 1)
            self.assertEqual(todo_rows[0]["wikidata_qid"], "Q201")
            self.assertEqual(todo_rows[0]["reason"], "not_japanese_or_chinese")

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split(PART_Q_HEADING, 1)[1]
            self.assertIn("- **Held back (`not_japanese_or_chinese`):** 1", section)
            self.assertIn("| `Q201` | Xref US English | English | United States |", section)

    def test_incremental_origin_country_and_language_transitions(self) -> None:
        t0 = dt.datetime(2026, 4, 1, 12, 0, tzinfo=dt.timezone.utc)
        t1 = dt.datetime(2026, 4, 2, 12, 0, tzinfo=dt.timezone.utc)
        members = [
            ("Q1", "Q63952888"),
            ("Q2", "Q63952888"),
            ("Q3", "Q63952888"),
            ("Q4", "Q63952888"),
        ]

        # Run 1 (full):
        #   Q1 missing P495 (stays),
        #   Q2 US + Japanese (stays, language_rescued),
        #   Q3 Japan (stays) -> becomes US + English in run 2,
        #   Q4 US + English (held back) -> becomes US + Japanese in run 2.
        details_r1 = {
            "Q1": _make_item_bindings(
                "Q1", en="Unchanged No P495", classes=[("Q63952888", "anime television series")],
                sitelinks=30,
            ),
            "Q2": _make_item_bindings(
                "Q2", en="Unchanged US JP", classes=[("Q63952888", "anime television series")],
                sitelinks=25,
                original_languages=[("Q5287", "Japanese")],
                countries_of_origin=[("Q30", "United States")],
            ),
            "Q3": _make_item_bindings(
                "Q3", en="Becomes US EN", classes=[("Q63952888", "anime television series")],
                sitelinks=20,
                countries_of_origin=[("Q17", "Japan")],
            ),
            "Q4": _make_item_bindings(
                "Q4", en="Becomes US JP", classes=[("Q63952888", "anime television series")],
                sitelinks=10,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q30", "United States")],
            ),
        }
        fake1 = FakeWikidata(class_members=members, details=details_r1)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            s1 = cc.run_collate(
                cat_dir, sparql_fn=fake1, now_utc=t0, script_fingerprint="fp-q-refined"
            )
            self.assertEqual(s1["mode"], "full")
            self.assertEqual(s1["total"], 3)
            self.assertEqual(s1["held_back"], 1)

            state1 = json.loads((cat_dir / "collation_state.json").read_text(encoding="utf-8"))
            self.assertEqual(state1["missing_p495_qids"], ["Q1"])
            self.assertEqual(state1["language_rescued_qids"], ["Q2"])

            # Run 2 (incremental): Q1 & Q2 unchanged; Q3 -> US + English; Q4 -> US + Japanese.
            details_r2 = {
                "Q1": details_r1["Q1"],
                "Q2": details_r1["Q2"],
                "Q3": _make_item_bindings(
                    "Q3", en="Becomes US EN", classes=[("Q63952888", "anime television series")],
                    sitelinks=20,
                    original_languages=[("Q1860", "English")],
                    countries_of_origin=[("Q30", "United States")],
                ),
                "Q4": _make_item_bindings(
                    "Q4", en="Becomes US JP", classes=[("Q63952888", "anime television series")],
                    sitelinks=10,
                    original_languages=[("Q5287", "Japanese")],
                    countries_of_origin=[("Q30", "United States")],
                ),
            }
            date_mod = {
                "Q1": "2026-03-01T00:00:00Z",
                "Q2": "2026-03-01T00:00:00Z",
                "Q3": "2026-04-02T06:00:00Z",
                "Q4": "2026-04-02T06:00:00Z",
            }
            fake2 = FakeWikidata(
                class_members=members, details=details_r2, date_modified=date_mod
            )
            s2 = cc.run_collate(
                cat_dir, sparql_fn=fake2, now_utc=t1, script_fingerprint="fp-q-refined"
            )
            self.assertEqual(s2["mode"], "incremental")
            self.assertEqual(s2["total"], 3)
            self.assertEqual(s2["held_back"], 1)

            detail_queries = [q for q in fake2.queries if 'BIND("label" AS ?prop)' in q]
            fetched = {qid for dq in detail_queries for qid in FakeWikidata._query_qids(dq)}
            self.assertEqual(fetched, {"Q3", "Q4"})

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual(
                {r["title"] for r in rows},
                {"Unchanged No P495", "Unchanged US JP", "Becomes US JP"},
            )

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(
                {r["wikidata_qid"]: r["reason"] for r in todo_rows},
                {"Q3": "not_japanese_or_chinese"},
            )

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split(PART_Q_HEADING, 1)[1]
            self.assertIn("- **Held back (`not_japanese_or_chinese`):** 1", section)
            self.assertIn("- **Titles with no P495 (stayed):** 1", section)
            self.assertIn(
                "- **Kept by P364 language despite other P495 country (stayed):** 2",
                section,
            )
            self.assertIn("| `Q3` | Becomes US EN | English | United States |", section)

    def test_unlabelled_p495_returns_missing_and_stays(self) -> None:
        self.assertEqual(cc.classify_origin_country([("Q999", "")]), "missing")
        self.assertEqual(cc.classify_origin_country([("Q999", "   ")]), "missing")

        members = [("Q301", "Q63952888")]
        details = {
            "Q301": _make_item_bindings(
                "Q301",
                en="Unlabelled Country Show",
                classes=[("Q63952888", "anime television series")],
                sitelinks=10,
                countries_of_origin=[("Q999", "")],
            ),
        }
        fake = FakeWikidata(class_members=members, details=details)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 1)
            self.assertEqual(summary["held_back"], 0)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual([r["title"] for r in rows], ["Unlabelled Country Show"])

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_rows, [])

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split(PART_Q_HEADING, 1)[1]
            self.assertIn("- **Held back (`not_japanese_or_chinese`):** 0", section)
            self.assertIn("- **Titles with no P495 (stayed):** 1", section)

    def test_labelled_non_allowed_plus_unlabelled_p495_is_held_back(self) -> None:
        self.assertEqual(
            cc.classify_origin_country([("Q30", "United States"), ("Q999", "")]),
            "not_japanese_or_chinese",
        )

        members = [("Q302", "Q63952888")]
        details = {
            "Q302": _make_item_bindings(
                "Q302",
                en="Mixed US And Unlabelled",
                classes=[("Q63952888", "anime television series")],
                sitelinks=10,
                original_languages=[("Q1860", "English")],
                countries_of_origin=[("Q30", "United States"), ("Q999", "")],
            ),
        }
        fake = FakeWikidata(class_members=members, details=details)
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)
            self.assertEqual(summary["total"], 0)
            self.assertEqual(summary["held_back"], 1)

            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            self.assertEqual(rows, [])

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(len(todo_rows), 1)
            self.assertEqual(todo_rows[0]["wikidata_qid"], "Q302")
            self.assertEqual(todo_rows[0]["reason"], "not_japanese_or_chinese")

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split(PART_Q_HEADING, 1)[1]
            self.assertIn("- **Held back (`not_japanese_or_chinese`):** 1", section)
            self.assertIn("- **Titles with no P495 (stayed):** 0", section)


class UmbrellaSeriesTests(unittest.TestCase):
    def test_umbrella_filter_uses_final_catalogue_children_and_reports_them(self) -> None:
        members = [
            (f"Q{i}", "Q63952888")
            for i in range(1, 26)
            if i != 8
        ]
        details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Show {i}",
                classes=[("Q63952888", "anime television series")],
                sitelinks=100 - i,
            )
            for i in range(1, 26)
            if i != 8
        }
        details["Q1"] = _make_item_bindings(
            "Q1", en="X", classes=[("Q63952888", "anime television series")],
            sitelinks=100, parts=["Q2", "Q3"],
        )
        details["Q2"] = _make_item_bindings(
            "Q2", en="x, season 1", classes=[("Q63952888", "anime television series")],
            sitelinks=98,
        )
        details["Q4"] = _make_item_bindings(
            "Q4", en="Parent One", classes=[("Q63952888", "anime television series")],
            sitelinks=96, parts=["Q5"],
        )
        details["Q6"] = _make_item_bindings(
            "Q6", en="Parent Excluded Child", classes=[("Q63952888", "anime television series")],
            sitelinks=94, parts=["Q7", "Q21", "Q22"],
        )
        details["Q25"] = _make_item_bindings(
            "Q25", en="Parent No Catalogue Children",
            classes=[("Q63952888", "anime television series")],
            sitelinks=75, parts=["Q26", "Q27"],
        )
        details["Q8"] = _make_item_bindings(
            "Q8", en="Unrecognised Child", sitelinks=90,
        )
        fake = FakeWikidata(
            class_members=members,
            p4086_qids=["Q8", "Q26", "Q27"],
            details=details,
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            _write_manual(
                cat_dir / "exclude.csv",
                cc.EXCLUDE_COLUMNS,
                [["Q21", "excluded child"], ["Q22", "excluded child"],
                 ["Q26", "excluded child"], ["Q27", "excluded child"]],
            )
            summary = cc.run_collate(cat_dir, sparql_fn=fake, today=FIXED_TODAY)

            self.assertEqual(summary["total"], 21)
            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            included_qids = {
                entry.wikidata_qid
                for entry in cc.load_id_registry(cat_dir / "animend_ids.csv").entries
                if entry.animend_id in {int(row["anime_id"]) for row in rows}
            }
            self.assertNotIn("Q1", included_qids)
            self.assertTrue({"Q2", "Q3", "Q4", "Q5", "Q6", "Q7", "Q25"} <= included_qids)

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            todo = {row["wikidata_qid"]: row["reason"] for row in todo_rows}
            self.assertEqual(todo["Q1"], "umbrella_series")
            self.assertEqual(todo["Q8"], "unrecognised_format")
            self.assertNotIn("Q4", todo)
            self.assertNotIn("Q6", todo)
            self.assertNotIn("Q25", todo)

            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split("## Held back: umbrella series", 1)[1]
            self.assertIn("- **Candidates found:** 1", section)
            self.assertIn("- **Held back:** 1", section)
            self.assertIn("- **Kept as original series:** 0", section)
            self.assertIn("5% safety cap:** not exceeded (1 would be held back of 22 catalogue items)", section)
            self.assertIn("| `Q1` | X | 2 | x, season 1, Show 3 | a |", section)
            self.assertIn("wdt:P527", " ".join(fake.queries))

            state_path = cat_dir / cc.STATE_FILENAME
            state = json.loads(state_path.read_text(encoding="utf-8"))
            state.pop("umbrella_qids")
            state_path.write_text(json.dumps(state), encoding="utf-8")
            loaded_state, state_error = cc.load_collation_state(state_path)
            self.assertIsNone(state_error)
            self.assertEqual(loaded_state["umbrella_qids"], [])

    def test_season_one_match_rules_original_series_and_candidate_based_cap(self) -> None:
        members = [(f"Q{i}", "Q63952888") for i in range(1, 41)]
        details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Show {i}",
                classes=[("Q63952888", "anime television series")],
                sitelinks=100 - i,
            )
            for i in range(1, 41)
        }
        details["Q1"] = _make_item_bindings(
            "Q1", en="X", classes=[("Q63952888", "anime television series")],
            sitelinks=100, start_dates=[("+2020-01-10T00:00:00Z", "10")],
            parts=["Q2", "Q3"],
        )
        details["Q2"] = _make_item_bindings(
            "Q2", en="x, season 1", classes=[("Q63952888", "anime television series")],
            sitelinks=99, start_dates=[("+2020-04-10T00:00:00Z", "10")],
        )
        details["Q4"] = _make_item_bindings(
            "Q4", en="Different Year", classes=[("Q63952888", "anime television series")],
            sitelinks=96, start_dates=[("+2020-01-10T00:00:00Z", "10")],
            parts=["Q5", "Q6"],
        )
        details["Q5"] = _make_item_bindings(
            "Q5", en="Not First Season", classes=[("Q63952888", "anime television series")],
            sitelinks=95, start_dates=[("+2021-01-10T00:00:00Z", "10")],
        )
        details["Q6"] = _make_item_bindings(
            "Q6", en="Also Not First Season", classes=[("Q63952888", "anime television series")],
            sitelinks=94, start_dates=[("+2022-04-10T00:00:00Z", "10")],
        )
        details["Q7"] = _make_item_bindings(
            "Q7", en="Sailor Moon", classes=[("Q63952888", "anime television series")],
            sitelinks=93, start_dates=[("+1992-01-10T00:00:00Z", "10")],
            parts=["Q8", "Q9", "Q10"],
        )
        for qid, title, start_date in (
            ("Q8", "R", "+1994-01-10T00:00:00Z"),
            ("Q9", "S", "+1995-01-10T00:00:00Z"),
            ("Q10", "Stars", "+1996-01-10T00:00:00Z"),
        ):
            details[qid] = _make_item_bindings(
                qid, en=title, classes=[("Q63952888", "anime television series")],
                start_dates=[(start_date, "10")],
            )
        details["Q11"] = _make_item_bindings(
            "Q11", en="Same Season", classes=[("Q63952888", "anime television series")],
            sitelinks=89, start_dates=[("+2020-02-10T00:00:00Z", "10")],
            parts=["Q12", "Q13"],
        )
        details["Q12"] = _make_item_bindings(
            "Q12", en="Matching year and winter", classes=[("Q63952888", "anime television series")],
            start_dates=[("+2020-03-10T00:00:00Z", "10")],
        )
        details["Q13"] = _make_item_bindings(
            "Q13", en="Other child", classes=[("Q63952888", "anime television series")],
            start_dates=[("+2021-01-10T00:00:00Z", "10")],
        )

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            summary = cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details),
                today=FIXED_TODAY,
            )
            self.assertEqual(summary["total"], 38)
            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            qids_by_id = {
                entry.animend_id: entry.wikidata_qid
                for entry in cc.load_id_registry(cat_dir / "animend_ids.csv").entries
            }
            included_qids = {qids_by_id[int(row["anime_id"])] for row in rows}
            self.assertNotIn("Q1", included_qids)
            self.assertNotIn("Q11", included_qids)
            self.assertTrue({"Q2", "Q3", "Q4", "Q5", "Q6", "Q7", "Q8", "Q9", "Q10"} <= included_qids)

            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(
                {row["wikidata_qid"]: row["reason"] for row in todo_rows},
                {"Q1": "umbrella_series", "Q11": "umbrella_series"},
            )
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split("## Held back: umbrella series", 1)[1]
            self.assertIn("- **Candidates found:** 4", section)
            self.assertIn("- **Held back:** 2", section)
            self.assertIn("- **Kept as original series:** 2", section)
            self.assertIn("5% safety cap:** not exceeded (2 would be held back of 40 catalogue items)", section)
            self.assertIn("| `Q1` | X | 2 | x, season 1, Show 3 | a |", section)
            self.assertIn("| `Q11` | Same Season | 2 | Matching year and winter, Other child | b |", section)
            kept = section.split("### Kept as original series (first 20)", 1)[1]
            self.assertIn("| `Q4` | Different Year | 2 |", kept)
            self.assertIn("| `Q7` | Sailor Moon | 3 |", kept)

    def test_first_season_title_suffix_variants(self) -> None:
        parent = {"title": "X", "year": "", "season": ""}
        for title in (
            "X, season 1",
            "X season 1",
            "X 1st season",
            "X season one",
            "X s1",
            "x, SEASON 1,",
        ):
            with self.subTest(title=title):
                matched = cc._first_season_match(
                    parent,
                    [("Q2", {"title": title, "year": "", "season": ""})],
                )
                self.assertEqual(matched, ("Q2", "a"))

    def test_safety_cap_blocks_umbrella_holds(self) -> None:
        members = [(f"Q{i}", "Q63952888") for i in range(1, 21)]
        details = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Show {i}",
                classes=[("Q63952888", "anime television series")],
                sitelinks=100 - i,
            )
            for i in range(1, 21)
        }
        details["Q1"] = _make_item_bindings(
            "Q1", en="Show 2", classes=[("Q63952888", "anime television series")],
            sitelinks=100, parts=["Q2", "Q3"],
        )
        details["Q2"] = _make_item_bindings(
            "Q2", en="Show 2 season 1", classes=[("Q63952888", "anime television series")],
            sitelinks=98,
        )
        details["Q4"] = _make_item_bindings(
            "Q4", en="Show 5", classes=[("Q63952888", "anime television series")],
            sitelinks=96, parts=["Q5", "Q6"],
        )
        details["Q5"] = _make_item_bindings(
            "Q5", en="Show 5, Season 1", classes=[("Q63952888", "anime television series")],
            sitelinks=95,
        )
        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            summary = cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(class_members=members, details=details),
                today=FIXED_TODAY,
            )
            self.assertEqual(summary["total"], 20)
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertEqual(todo_rows, [])
            report = (cat_dir / "report.md").read_text(encoding="utf-8")
            section = report.split("## Held back: umbrella series", 1)[1]
            self.assertIn("- **Candidates found:** 2", section)
            self.assertIn("- **Held back:** 0", section)
            self.assertIn("- **Kept as original series:** 0", section)
            self.assertIn("5% safety cap:** blocked; no umbrella items held back "
                          "(2 would be held back of 20 catalogue items)", section)
            self.assertIn("| `Q1` | Show 2 | 2 | Show 2 season 1, Show 3 | a |", section)
            self.assertIn("| `Q4` | Show 5 | 2 | Show 5, Season 1, Show 6 | a |", section)

    def test_incremental_run_rechecks_parent_when_child_enters_catalogue(self) -> None:
        t0 = dt.datetime(2026, 6, 1, 4, 0, tzinfo=dt.timezone.utc)
        t1 = t0 + dt.timedelta(days=7)
        members_v1 = [
            (f"Q{i}", "Q63952888")
            for i in range(1, 21)
            if i != 3
        ]
        details_v1 = {
            f"Q{i}": _make_item_bindings(
                f"Q{i}",
                en=f"Show {i}",
                classes=(
                    [("Q63952888", "anime television series")]
                    if i != 3
                    else []
                ),
                sitelinks=100 - i,
            )
            for i in range(1, 21)
        }
        details_v1["Q1"] = _make_item_bindings(
            "Q1", en="Parent", classes=[("Q63952888", "anime television series")],
            sitelinks=99, parts=["Q2", "Q3"],
        )
        details_v1["Q2"] = _make_item_bindings(
            "Q2", en="Parent season 1",
            classes=[("Q63952888", "anime television series")], sitelinks=98,
        )
        members_v2 = members_v1 + [("Q3", "Q63952888")]
        details_v2 = dict(details_v1)
        details_v2["Q3"] = _make_item_bindings(
            "Q3", en="Show 3", classes=[("Q63952888", "anime television series")],
            sitelinks=97,
        )
        modified = {f"Q{i}": "2026-05-01T00:00:00Z" for i in range(1, 21)}
        modified["Q3"] = "2026-06-06T00:00:00Z"

        with tempfile.TemporaryDirectory() as tmp:
            cat_dir = Path(tmp)
            cc.run_collate(
                cat_dir,
                sparql_fn=FakeWikidata(
                    class_members=members_v1, p4086_qids=["Q3"], details=details_v1
                ),
                now_utc=t0,
                script_fingerprint="umbrella-incremental",
            )
            fake2 = FakeWikidata(
                class_members=members_v2,
                p4086_qids=["Q3"],
                details=details_v2,
                date_modified=modified,
            )
            summary = cc.run_collate(
                cat_dir,
                sparql_fn=fake2,
                now_utc=t1,
                script_fingerprint="umbrella-incremental",
            )
            self.assertEqual(summary["mode"], "incremental")
            detail_qids = {
                qid
                for query in fake2.queries
                if 'BIND("label" AS ?prop)' in query
                for qid in FakeWikidata._query_qids(query)
            }
            self.assertTrue({"Q1", "Q3"} <= detail_qids)
            _, rows = _read_csv_dicts(cat_dir / "animend_catalogue.csv")
            qids_by_id = {
                entry.animend_id: entry.wikidata_qid
                for entry in cc.load_id_registry(cat_dir / "animend_ids.csv").entries
            }
            included_qids = {qids_by_id[int(row["anime_id"])] for row in rows}
            self.assertNotIn("Q1", included_qids)
            self.assertTrue({"Q2", "Q3"} <= included_qids)
            _, todo_rows = _read_csv_dicts(cat_dir / "todo.csv")
            self.assertIn(
                {"wikidata_qid": "Q1", "reason": "umbrella_series"},
                [{key: row[key] for key in ("wikidata_qid", "reason")} for row in todo_rows],
            )


if __name__ == "__main__":
    unittest.main()
