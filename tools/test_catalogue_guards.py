#!/usr/bin/env python3
"""Unit tests for Part K.3 dataset guards and Part M auto-publish guards."""

from __future__ import annotations

import csv
import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import catalog_release_planner as planner  # noqa: E402
import check_catalogue_guards as guards  # noqa: E402


def _make_approved_policy() -> dict:
    return {
        "schemaVersion": 1,
        "productionPublishingEnabled": True,
        "provenanceAudit": {
            "status": "approved",
            "sourceId": "wikidata-cc0",
            "sourceName": "Wikidata (CC0 1.0)",
            "licenseId": "CC0-1.0",
            "redistributionRightsVerified": True,
            "attributionRequirementsVerified": True,
            "provenanceVerified": True,
            "noticeUpdated": True,
            "approvedAt": "2026-06-01T00:00:00Z",
            "approvedBy": "reviewer",
        },
        "sourceSnapshot": {
            "sourceType": "wikidata",
        },
    }


def _make_entry(anime_id: int, **overrides) -> dict:
    base = {
        "animeId": anime_id,
        "title": f"Anime {anime_id}",
        "englishTitle": None,
        "japaneseTitle": None,
        "synopsis": "A clean synopsis.",
        "type": "TV",
        "source": "Original",
        "episodes": 12,
        "status": "Finished Airing",
        "duration": "24 min",
        "rating": "PG-13",
        "year": 2024,
        "season": "Spring",
        "score": None,
        "scoredBy": None,
        "members": None,
        "favorites": None,
        "rank": None,
        "popularity": anime_id,
        "genres": ["Action"],
        "themes": [],
        "demographics": [],
        "studios": [],
        "coverUrl": None,
        "franchiseId": None,
        "installmentOrder": None,
        "isActive": True,
        "supersededByAnimeId": None,
        "metadataSource": "wikidata-cc0",
        "metadataUpdatedAt": 0,
    }
    base.update(overrides)
    return base


def _make_snapshot(entries_list: list[dict], seq: int = 2) -> dict:
    return {
        "schemaVersion": 1,
        "catalogSequence": seq,
        "entriesById": {str(e["animeId"]): e for e in entries_list},
        "relationsByKey": {},
    }


def _write_snapshot_file(path: Path, entries_list: list[dict], seq: int) -> None:
    payload = {
        "catalogSequence": seq,
        "entries": entries_list,
        "relations": [],
    }
    path.write_text(json.dumps(payload), encoding="utf-8")


def _write_csv(path: Path, rows: list[dict]) -> None:
    cols = ["anime_id", "title", "genres", "rating", "synopsis"]
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=cols)
        writer.writeheader()
        for r in rows:
            writer.writerow({k: r.get(k, "") for k in cols})


class CatalogueGuardsTest(unittest.TestCase):
    def test_repo_publish_config_defaults_to_null_and_blocks(self) -> None:
        cfg_path = TOOLS_DIR / "catalogue_publish_config.json"
        self.assertTrue(cfg_path.is_file())
        ok, min_app, errors = guards.check_publish_config(cfg_path)
        self.assertFalse(ok)
        self.assertIsNone(min_app)
        self.assertTrue(any("null" in e.lower() for e in errors))

    def test_publish_config_accepts_positive_int_and_rejects_invalid(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = Path(tmp) / "cfg.json"
            cfg.write_text(json.dumps({"minAppVersionCode": 5}), encoding="utf-8")
            ok, min_app, errors = guards.check_publish_config(cfg)
            self.assertTrue(ok)
            self.assertEqual(min_app, 5)
            self.assertEqual(errors, [])

            cfg.write_text(json.dumps({"minAppVersionCode": 0}), encoding="utf-8")
            ok2, _, errors2 = guards.check_publish_config(cfg)
            self.assertFalse(ok2)
            self.assertTrue(errors2)

            cfg.write_text(json.dumps({"minAppVersionCode": True}), encoding="utf-8")
            ok3, _, errors3 = guards.check_publish_config(cfg)
            self.assertFalse(ok3)
            self.assertTrue(errors3)

    def test_csv_guards_pass_and_fail_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            good_csv = Path(tmp) / "good.csv"
            _write_csv(
                good_csv,
                [
                    {"anime_id": "1", "title": "Clean", "genres": '["Action"]', "rating": "PG-13", "synopsis": "OK"},
                    {"anime_id": "2", "title": "Adult", "genres": '["Hentai"]', "rating": "Rx - Hentai", "synopsis": "OK"},
                    {"anime_id": "3", "title": "Adult2", "genres": '["Erotica"]', "rating": "Rx - Hentai", "synopsis": "OK"},
                ],
            )
            ok, errs, count = guards.check_csv_guards(good_csv, min_rows=3)
            self.assertTrue(ok, errs)
            self.assertEqual(count, 3)

            # Too few rows
            ok_rows, errs_rows, _ = guards.check_csv_guards(good_csv, min_rows=5)
            self.assertFalse(ok_rows)
            self.assertTrue(any("5" in e for e in errs_rows))

            # Missing Rx rating for Erotica/Hentai
            bad_rx = Path(tmp) / "bad_rx.csv"
            _write_csv(
                bad_rx,
                [
                    {"anime_id": "1", "title": "BadH", "genres": '["Hentai"]', "rating": "PG-13", "synopsis": "OK"},
                    {"anime_id": "2", "title": "BadE", "genres": '["Erotica"]', "rating": "", "synopsis": "OK"},
                ],
            )
            ok_rx, errs_rx, _ = guards.check_csv_guards(bad_rx, min_rows=1)
            self.assertFalse(ok_rx)
            self.assertTrue(any("Rx tagging" in e for e in errs_rx))

            # Written by MAL Rewrite / myanimelist.net / anilist.co
            bad_mal = Path(tmp) / "bad_mal.csv"
            _write_csv(
                bad_mal,
                [
                    {"anime_id": "1", "title": "A", "genres": '["Action"]', "rating": "PG-13", "synopsis": "Story. [Written by MAL Rewrite]"},
                    {"anime_id": "2", "title": "B", "genres": '["Action"]', "rating": "PG-13", "synopsis": "https://myanimelist.net/anime/1"},
                    {"anime_id": "3", "title": "C", "genres": '["Action"]', "rating": "PG-13", "synopsis": "https://anilist.co/anime/2"},
                ],
            )
            ok_mal, errs_mal, _ = guards.check_csv_guards(bad_mal, min_rows=1)
            self.assertFalse(ok_mal)
            self.assertIn("written by mal rewrite", errs_mal[0].lower())
            self.assertIn("myanimelist.net", errs_mal[0].lower())
            self.assertIn("anilist.co", errs_mal[0].lower())

    def test_guard_1_policy_approval_fields(self) -> None:
        ok, errs = guards.check_policy_approval_fields(_make_approved_policy())
        self.assertTrue(ok, errs)

        bad = _make_approved_policy()
        bad["provenanceAudit"]["approvedBy"] = ""
        ok_bad, errs_bad = guards.check_policy_approval_fields(bad)
        self.assertFalse(ok_bad)
        self.assertTrue(any("approvedBy" in e for e in errs_bad))

    def test_guard_2_shrink_fraction(self) -> None:
        ok, errs = guards.check_shrink_fraction(1000, 950)
        self.assertTrue(ok, errs)
        ok_bad, errs_bad = guards.check_shrink_fraction(1000, 949)
        self.assertFalse(ok_bad)
        self.assertTrue(any("Shrink guard" in e for e in errs_bad))

    def test_guard_3_changed_rows_limit(self) -> None:
        ok, errs = guards.check_changed_rows_limit({"inserts": 500, "patches": 900, "deactivations": 100})
        self.assertTrue(ok, errs)
        ok_bad, errs_bad = guards.check_changed_rows_limit({"inserts": 501, "patches": 900, "deactivations": 100})
        self.assertFalse(ok_bad)
        self.assertTrue(any("1501" in e for e in errs_bad))

    def test_guard_4_5_6_snapshot_guards(self) -> None:
        good_snap = _make_snapshot([_make_entry(1), _make_entry(2, genres=["Hentai"], rating="Rx - Hentai")])
        ok, errs = guards.check_snapshot_guards(good_snap, min_rows=2)
        self.assertTrue(ok, errs)

        ok_low, errs_low = guards.check_snapshot_guards(good_snap, min_rows=5)
        self.assertFalse(ok_low)
        self.assertTrue(any("Row count" in e for e in errs_low))

        bad_rx_snap = _make_snapshot([_make_entry(1, genres=["Erotica"], rating="R - 17+")])
        ok_rx, errs_rx = guards.check_snapshot_guards(bad_rx_snap, min_rows=1)
        self.assertFalse(ok_rx)
        self.assertTrue(any("Rx tagging" in e for e in errs_rx))

        bad_url_snap = _make_snapshot([_make_entry(1, synopsis="see https://anilist.co/anime/123")])
        ok_url, errs_url = guards.check_snapshot_guards(bad_url_snap, min_rows=1)
        self.assertFalse(ok_url)
        self.assertTrue(any("anilist.co" in e for e in errs_url))

    def test_guard_7_id_permanence(self) -> None:
        ok, errs = guards.check_id_registry_unchanged({"Q1": 1000001, "Q2": 1000002}, {"Q1": 1000001, "Q2": 1000002, "Q3": 1000003})
        self.assertTrue(ok, errs)

        ok_bad, errs_bad = guards.check_id_registry_unchanged({"Q1": 1000001, "Q2": 1000002}, {"Q1": 1000001, "Q2": 1000099})
        self.assertFalse(ok_bad)
        self.assertTrue(any("Q2" in e for e in errs_bad))

    def test_guard_8_delta_non_empty(self) -> None:
        ok, errs = guards.check_delta_non_empty({"inserts": 1, "patches": 0, "deactivations": 0, "relations": 0})
        self.assertTrue(ok, errs)
        ok_bad, errs_bad = guards.check_delta_non_empty({"inserts": 0, "patches": 0, "deactivations": 0, "relations": 0})
        self.assertFalse(ok_bad)
        self.assertTrue(any("Empty-delta" in e for e in errs_bad))

    def test_workflow_run_planner_blocks_on_flag_and_null_config_and_guard_failure(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            policy_path = tdir / "policy.json"
            policy_path.write_text(json.dumps(_make_approved_policy()), encoding="utf-8")

            prev_path = tdir / "prev.json"
            curr_path = tdir / "curr.json"
            _write_snapshot_file(prev_path, [_make_entry(1000001)], seq=1)
            _write_snapshot_file(curr_path, [_make_entry(1000001), _make_entry(1000002)], seq=2)

            cfg_null = tdir / "cfg_null.json"
            cfg_null.write_text(json.dumps({"minAppVersionCode": None}), encoding="utf-8")
            cfg_ok = tdir / "cfg_ok.json"
            cfg_ok.write_text(json.dumps({"minAppVersionCode": 4}), encoding="utf-8")

            # 1. AUTO_PUBLISH_ENABLED != true -> blocked
            r1 = planner.run_publisher_plan(
                trigger_type="workflow_run",
                policy_path=policy_path,
                releases=[],
                previous_paths=[prev_path],
                current_path=curr_path,
                baseline_snapshot_path=None,
                output_dir=tdir / "out1",
                dry_run=False,
                source_mode="snapshot",
                auto_publish_enabled_var="false",
                publish_config_path=cfg_ok,
                min_rows_guard=1,
            )
            self.assertFalse(r1["shouldPublish"])
            self.assertEqual(r1["publicationOutcome"], "blocked")
            self.assertIn("AUTO_PUBLISH_ENABLED", r1["outcomeReason"])

            # 2. minAppVersionCode null -> blocked
            r2 = planner.run_publisher_plan(
                trigger_type="workflow_run",
                policy_path=policy_path,
                releases=[],
                previous_paths=[prev_path],
                current_path=curr_path,
                baseline_snapshot_path=None,
                output_dir=tdir / "out2",
                dry_run=False,
                source_mode="snapshot",
                auto_publish_enabled_var="true",
                publish_config_path=cfg_null,
                min_rows_guard=1,
            )
            self.assertFalse(r2["shouldPublish"])
            self.assertEqual(r2["publicationOutcome"], "blocked")
            self.assertIn("null", r2["outcomeReason"].lower())

            # 3. Guard failure (too few rows vs default 5000) -> blocked
            r3 = planner.run_publisher_plan(
                trigger_type="workflow_run",
                policy_path=policy_path,
                releases=[],
                previous_paths=[prev_path],
                current_path=curr_path,
                baseline_snapshot_path=None,
                output_dir=tdir / "out3",
                dry_run=False,
                source_mode="snapshot",
                auto_publish_enabled_var="true",
                publish_config_path=cfg_ok,
            )
            self.assertFalse(r3["shouldPublish"])
            self.assertEqual(r3["publicationOutcome"], "blocked")
            self.assertIn("Row count guard failed", r3["outcomeReason"])

            # 4. All guards pass -> ready to publish with minAppVersionCode from config
            r4 = planner.run_publisher_plan(
                trigger_type="workflow_run",
                policy_path=policy_path,
                releases=[],
                previous_paths=[prev_path],
                current_path=curr_path,
                baseline_snapshot_path=None,
                output_dir=tdir / "out4",
                dry_run=False,
                source_mode="snapshot",
                auto_publish_enabled_var="true",
                publish_config_path=cfg_ok,
                min_rows_guard=2,
            )
            self.assertTrue(r4["shouldPublish"], r4["outcomeReason"])
            self.assertEqual(r4["publicationOutcome"], "ready")
            self.assertEqual(r4["packages"][0]["minAppVersionCode"], 4)


if __name__ == "__main__":
    unittest.main()
