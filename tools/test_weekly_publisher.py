#!/usr/bin/env python3
"""Unit tests for AniMend's manual Wikidata CC0 catalogue publisher, provenance gate, and state recovery."""

import csv
import json
import sys
import tempfile
import unittest
from pathlib import Path
from typing import Optional

sys.path.insert(0, str(Path(__file__).resolve().parent))
import catalog_publisher as pub
import catalog_release_planner as planner

REPO_ROOT = Path(__file__).resolve().parent.parent
TOOLS_DIR = REPO_ROOT / "tools"
FIXTURES_DIR = TOOLS_DIR / "fixtures"
POLICY_FILE = TOOLS_DIR / "catalogue_source_policy.json"
WORKFLOW_FILE = REPO_ROOT / ".github" / "workflows" / "publish-catalogue.yml"


def _make_approved_wikidata_policy(
    snapshot_path: Optional[Path] = None,
    baseline_path: Optional[Path] = None,
    catalogue_csv_path: Optional[Path] = None,
    baseline_csv_path: Optional[Path] = None,
    id_registry_path: Optional[Path] = None,
) -> dict:
    return {
        "schemaVersion": 1,
        "productionPublishingEnabled": True,
        "provenanceAudit": {
            "status": "approved",
            "sourceId": "wikidata-cc0",
            "sourceName": "Wikidata (CC0 1.0)",
            "sourceUrl": "https://www.wikidata.org/",
            "licenseId": "CC0-1.0",
            "collatedBy": "tools/collate_catalogue.py",
            "redistributionRightsVerified": True,
            "attributionRequirementsVerified": True,
            "provenanceVerified": True,
            "noticeUpdated": True,
            "blockedReason": None,
            "approvedAt": "2026-12-20T00:00:00Z",
            "approvedBy": "animend-maintainer",
        },
        "sourceSnapshot": {
            "sourceType": "wikidata" if catalogue_csv_path is not None else "snapshot",
            "snapshotPath": str(snapshot_path) if snapshot_path else None,
            "baselineSnapshotPath": str(baseline_path) if baseline_path else None,
            "catalogueCsvPath": str(catalogue_csv_path) if catalogue_csv_path else None,
            "baselineCsvPath": str(baseline_csv_path) if baseline_csv_path else None,
            "idRegistryPath": str(id_registry_path) if id_registry_path else None,
            "maxSupportedBaseSnapshots": 4,
        },
    }


def _real_record(anime_id: int, title: str, episodes: int = 12, anime_type: str = "TV") -> dict:
    return {
        "animeId": anime_id,
        "title": title,
        "type": anime_type,
        "episodes": episodes,
        "status": "Finished Airing",
        "year": 2026,
        "score": None,
        "genres": ["Drama", "Action"],
        "isActive": True,
        "metadataSource": "wikidata-cc0",
        "metadataUpdatedAt": 1791000000000,
    }


def _write_csv(path: Path, rows: list[dict]) -> None:
    fieldnames = [
        "anime_id",
        "title",
        "english_title",
        "japanese_title",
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
        "synopsis",
    ]
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=fieldnames)
        writer.writeheader()
        for r in rows:
            row_out = {k: "" for k in fieldnames}
            row_out.update(r)
            writer.writerow(row_out)


def _write_id_registry(path: Path, entries: list[tuple[int, str, str]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=["animend_id", "code", "wikidata_qid", "canonical_title"])
        writer.writeheader()
        for aid, qid, title in entries:
            writer.writerow(
                {
                    "animend_id": str(aid),
                    "code": f"AM-{aid - 1000000:06d}",
                    "wikidata_qid": qid,
                    "canonical_title": title,
                }
            )


class ManualWikidataPublisherTest(unittest.TestCase):
    def test_repo_default_policy_approves_wikidata_and_blocks_scheduled_runs(self):
        policy, err = planner.load_source_policy(POLICY_FILE)
        self.assertIsNone(err)
        self.assertTrue(policy["productionPublishingEnabled"])
        self.assertEqual(policy["provenanceAudit"]["status"], "approved")
        self.assertEqual(policy["provenanceAudit"]["sourceId"], "wikidata-cc0")
        self.assertEqual(policy["provenanceAudit"]["licenseId"], "CC0-1.0")

        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "out_sched"
            scheduled_report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=POLICY_FILE,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=out_dir,
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertEqual(scheduled_report["triggerType"], "scheduled")
            self.assertFalse(scheduled_report["shouldPublish"])
            self.assertEqual(scheduled_report["publicationOutcome"], "blocked")
            self.assertIn("manual-only", scheduled_report["outcomeReason"])
            self.assertFalse((out_dir / pub.MANIFEST_ASSET_NAME).exists())

            # Manual dry-run against repo Wikidata CSV & bundled baseline clears provenance gate
            manual_out = Path(tmp) / "out_manual"
            manual_report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=POLICY_FILE,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=manual_out,
                source_mode="wikidata",
                catalogue_csv_path=REPO_ROOT / "catalogue" / "animend_catalogue.csv",
                baseline_csv_path=REPO_ROOT / "app" / "src" / "main" / "assets" / "anime_full_dataset.csv",
                id_registry_path=REPO_ROOT / "catalogue" / "animend_ids.csv",
                dry_run=True,
                auto_sequence=True,
            )
            self.assertEqual(manual_report["provenanceStatus"], "approved")
            self.assertTrue(manual_report["provenanceGateCleared"])
            self.assertEqual(manual_report["sourceAvailability"], "available")
            self.assertIn(manual_report["snapshotComparison"], ("no_changes", "changes_detected"))
            self.assertIn(manual_report["publicationOutcome"], ("skipped", "blocked", "dry_run", "ready"))
            self.assertFalse(manual_report["shouldPublish"])

    def test_licensing_gate_requires_all_audit_flags_wikidata_source_and_confirm_phrase(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            base_snap = tmp_path / "approved_baseline.json"
            curr_snap = tmp_path / "approved_current.json"
            base_snap.write_text(
                json.dumps({"catalogSequence": 1, "entries": [_real_record(1000001, "Alpha")]}),
                encoding="utf-8",
            )
            curr_snap.write_text(
                json.dumps({"catalogSequence": 2, "entries": [_real_record(1000001, "Alpha", episodes=24)]}),
                encoding="utf-8",
            )

            # 1. Partial audit flag blocks production publishing
            partial_policy = _make_approved_wikidata_policy(snapshot_path=curr_snap, baseline_path=base_snap)
            partial_policy["provenanceAudit"]["attributionRequirementsVerified"] = False
            partial_policy_path = tmp_path / "partial_policy.json"
            partial_policy_path.write_text(json.dumps(partial_policy), encoding="utf-8")

            res_partial = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=partial_policy_path,
                releases=[],
                previous_paths=[base_snap],
                current_path=curr_snap,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out1",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertTrue(res_partial["changesDetected"])
            self.assertEqual(res_partial["deltaValidationStatus"], "passed")
            self.assertFalse(res_partial["shouldPublish"])
            self.assertEqual(res_partial["publicationOutcome"], "blocked")
            self.assertIn("attributionRequirementsVerified", res_partial["outcomeReason"])

            # 2. Non-Wikidata source/license is rejected for production
            non_wiki_policy = _make_approved_wikidata_policy(snapshot_path=curr_snap, baseline_path=base_snap)
            non_wiki_policy["provenanceAudit"]["sourceId"] = "third-party-source"
            non_wiki_policy["provenanceAudit"]["licenseId"] = "ODbL-1.0"
            non_wiki_path = tmp_path / "non_wiki_policy.json"
            non_wiki_path.write_text(json.dumps(non_wiki_policy), encoding="utf-8")

            res_non_wiki = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=non_wiki_path,
                releases=[],
                previous_paths=[base_snap],
                current_path=curr_snap,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_non_wiki",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertFalse(res_non_wiki["provenanceGateCleared"])
            self.assertFalse(res_non_wiki["shouldPublish"])
            self.assertEqual(res_non_wiki["publicationOutcome"], "blocked")
            self.assertIn("wikidata-cc0", res_non_wiki["outcomeReason"])

            # 3. Policy approved, but CATALOG_PRODUCTION_PUBLISHING_APPROVED var is NOT set
            full_policy_path = tmp_path / "full_policy.json"
            full_policy_path.write_text(
                json.dumps(_make_approved_wikidata_policy(snapshot_path=curr_snap, baseline_path=base_snap)),
                encoding="utf-8",
            )
            res_no_var = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=full_policy_path,
                releases=[],
                previous_paths=[base_snap],
                current_path=curr_snap,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out2",
                dry_run=False,
                production_approval_var="false",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertTrue(res_no_var["provenanceGateCleared"])
            self.assertFalse(res_no_var["explicitActivationGranted"])
            self.assertFalse(res_no_var["shouldPublish"])
            self.assertEqual(res_no_var["publicationOutcome"], "blocked")
            self.assertIn("CATALOG_PRODUCTION_PUBLISHING_APPROVED", res_no_var["outcomeReason"])

            # 4. Manual production publish without confirm phrase is blocked even when policy + var are approved
            res_no_phrase = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=full_policy_path,
                releases=[],
                previous_paths=[base_snap],
                current_path=curr_snap,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out3",
                release_channel="production",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase="",
            )
            self.assertFalse(res_no_phrase["shouldPublish"])
            self.assertEqual(res_no_phrase["publicationOutcome"], "blocked")
            self.assertIn("PUBLISH_PRODUCTION_CATALOG", res_no_phrase["outcomeReason"])

    def test_synthetic_fixtures_cannot_be_published_on_production_even_when_gates_open(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            policy_path = tmp_path / "approved_policy.json"
            policy_path.write_text(
                json.dumps(
                    _make_approved_wikidata_policy(
                        snapshot_path=FIXTURES_DIR / "snapshot_seq2.json",
                        baseline_path=FIXTURES_DIR / "snapshot_seq1.json",
                    )
                ),
                encoding="utf-8",
            )
            report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_synth",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertTrue(report["sourceIsSynthetic"])
            self.assertFalse(report["shouldPublish"])
            self.assertEqual(report["publicationOutcome"], "blocked")
            self.assertIn("synthetic", report["outcomeReason"].lower())

            # Manual test channel remains permitted for synthetic testing
            test_report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=POLICY_FILE,
                releases=[],
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_test",
                package_id_prefix="synthetic-delta",
                release_channel="test",
                dry_run=False,
            )
            self.assertTrue(test_report["shouldPublish"])
            self.assertEqual(test_report["publicationOutcome"], "ready")
            self.assertEqual(test_report["releaseTag"], "catalog-test-seq-2")

    def test_unchanged_and_music_only_snapshots_skip_publication(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prev_path = tmp_path / "prev.json"
            unchanged_curr = tmp_path / "curr_same.json"
            music_only_curr = tmp_path / "curr_music_only.json"

            prev_data = {"catalogSequence": 2, "entries": [_real_record(1000201, "Starlight Story")]}
            prev_path.write_text(json.dumps(prev_data), encoding="utf-8")
            unchanged_curr.write_text(json.dumps(prev_data), encoding="utf-8")

            music_data = {
                "catalogSequence": 3,
                "entries": [
                    _real_record(1000201, "Starlight Story"),
                    _real_record(1000202, "Opening PV Track", episodes=1, anime_type="Music"),
                ],
            }
            music_only_curr.write_text(json.dumps(music_data), encoding="utf-8")

            policy_same = tmp_path / "policy_same.json"
            policy_same.write_text(
                json.dumps(_make_approved_wikidata_policy(snapshot_path=unchanged_curr, baseline_path=prev_path)),
                encoding="utf-8",
            )
            rep_same = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy_same,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_same",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertEqual(rep_same["snapshotComparison"], "no_changes")
            self.assertFalse(rep_same["changesDetected"])
            self.assertEqual(rep_same["deltaValidationStatus"], "skipped")
            self.assertFalse(rep_same["shouldPublish"])
            self.assertEqual(rep_same["publicationOutcome"], "skipped")
            self.assertFalse((tmp_path / "out_same" / pub.MANIFEST_ASSET_NAME).exists())

            policy_music = tmp_path / "policy_music.json"
            policy_music.write_text(
                json.dumps(_make_approved_wikidata_policy(snapshot_path=music_only_curr, baseline_path=prev_path)),
                encoding="utf-8",
            )
            rep_music = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy_music,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_music",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertEqual(rep_music["snapshotComparison"], "no_changes")
            self.assertFalse(rep_music["changesDetected"])
            self.assertFalse(rep_music["shouldPublish"])
            self.assertEqual(rep_music["publicationOutcome"], "skipped")

    def test_cross_run_recovery_isolates_test_releases_and_builds_multibase_wikidata_update(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            seq1_csv = tmp_path / "baseline_seq1.csv"
            seq2_csv = tmp_path / "release1_curr.csv"
            seq3_csv = tmp_path / "release2_curr.csv"
            id_reg_csv = tmp_path / "animend_ids.csv"

            _write_csv(
                seq1_csv,
                [{"anime_id": "1000001", "title": "Horizon One", "type": "TV", "episodes": "12", "year": "2024"}],
            )
            _write_csv(
                seq2_csv,
                [
                    {"anime_id": "1000001", "title": "Horizon One", "type": "TV", "episodes": "24", "year": "2024"},
                    {"anime_id": "1000002", "title": "Horizon Two", "type": "TV", "episodes": "12", "year": "2025"},
                ],
            )
            _write_csv(
                seq3_csv,
                [
                    {"anime_id": "1000001", "title": "Horizon One", "type": "TV", "episodes": "24", "year": "2024"},
                    {"anime_id": "1000002", "title": "Horizon Two", "type": "TV", "episodes": "13", "year": "2025"},
                    {"anime_id": "1000003", "title": "Horizon Three", "type": "Movie", "episodes": "1", "year": "2026"},
                ],
            )
            _write_id_registry(
                id_reg_csv,
                [
                    (1000001, "Q101", "Horizon One"),
                    (1000002, "Q102", "Horizon Two"),
                    (1000003, "Q103", "Horizon Three"),
                ],
            )

            # Manual Release 1: CSV baseline -> seq 2
            week1_out = tmp_path / "release1"
            policy1 = tmp_path / "policy1.json"
            policy1.write_text(
                json.dumps(
                    _make_approved_wikidata_policy(
                        catalogue_csv_path=seq2_csv,
                        baseline_csv_path=seq1_csv,
                        id_registry_path=id_reg_csv,
                    )
                ),
                encoding="utf-8",
            )

            r1_report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy1,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=week1_out,
                package_id_prefix="catalog-delta",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
                write_snapshot_state=True,
            )
            self.assertTrue(r1_report["shouldPublish"])
            self.assertEqual(r1_report["publicationOutcome"], "ready")
            self.assertEqual(r1_report["releaseTag"], "catalog-seq-2")
            self.assertEqual(r1_report["targetSequence"], 2)
            self.assertTrue((week1_out / pub.SNAPSHOT_STATE_ASSET_NAME).is_file())
            self.assertTrue((week1_out / pub.SNAPSHOT_STATE_SHA256_ASSET_NAME).is_file())

            # Simulate GitHub Releases containing a higher-seq TEST prerelease + seq-2 PRODUCTION release
            test_only_out = tmp_path / "test_release"
            pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq3.json",
                output_dir=test_only_out,
                package_id_prefix="synthetic-test",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag="catalog-test-seq-99",
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="Isolated test prerelease",
                published_at="2026-12-20T00:00:00Z",
                write_snapshot_state=True,
            )

            assets_map = {
                f"https://example.test/prod/{f.name}": f.read_bytes()
                for f in week1_out.iterdir()
                if f.is_file()
            }
            assets_map.update(
                {
                    f"https://example.test/test/{f.name}": f.read_bytes()
                    for f in test_only_out.iterdir()
                    if f.is_file()
                }
            )
            simulated_releases = [
                {
                    "tag_name": "catalog-test-seq-99",
                    "draft": False,
                    "prerelease": True,
                    "assets": [
                        {
                            "name": f.name,
                            "browser_download_url": f"https://example.test/test/{f.name}",
                            "size": f.stat().st_size,
                        }
                        for f in test_only_out.iterdir()
                        if f.is_file()
                    ],
                },
                {
                    "tag_name": "catalog-seq-2",
                    "draft": False,
                    "prerelease": False,
                    "assets": [
                        {
                            "name": f.name,
                            "browser_download_url": f"https://example.test/prod/{f.name}",
                            "size": f.stat().st_size,
                        }
                        for f in week1_out.iterdir()
                        if f.is_file()
                    ],
                },
            ]

            # Manual Release 2: recovers seq 2 from catalog-seq-2 + baseline CSV seq 1, upgrades to seq 3
            week2_out = tmp_path / "release2"
            policy2 = tmp_path / "policy2.json"
            policy2.write_text(
                json.dumps(
                    _make_approved_wikidata_policy(
                        catalogue_csv_path=seq3_csv,
                        baseline_csv_path=seq1_csv,
                        id_registry_path=id_reg_csv,
                    )
                ),
                encoding="utf-8",
            )

            r2_report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy2,
                releases=simulated_releases,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=week2_out,
                package_id_prefix="catalog-delta",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
                write_snapshot_state=True,
                asset_fetcher=lambda url: assets_map[url],
            )
            self.assertEqual(r2_report["previousStateStatus"], "recovered_from_release")
            self.assertEqual(r2_report["previousReleaseTag"], "catalog-seq-2")
            self.assertEqual(r2_report["previousSequence"], 2)
            self.assertEqual(r2_report["targetSequence"], 3)
            self.assertEqual(r2_report["releaseTag"], "catalog-seq-3")
            self.assertTrue(r2_report["shouldPublish"])
            self.assertEqual(r2_report["publicationOutcome"], "ready")
            self.assertEqual(
                [p["requiredBaseSequence"] for p in r2_report["packages"]],
                [1, 2],
            )
            pub.validate_generated_output(week2_out)

            # Corrupt snapshot sha256 on catalog-seq-2 -> fails closed (status=corrupted, never silently resets to seq 1)
            tampered_assets = dict(assets_map)
            tampered_assets["https://example.test/prod/animend-catalog-snapshot.sha256"] = (
                b"0" * 64 + b"  animend-catalog-snapshot.json\n"
            )
            corrupt_report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy2,
                releases=simulated_releases,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "release2_corrupt",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
                asset_fetcher=lambda url: tampered_assets[url],
            )
            self.assertEqual(corrupt_report["previousStateStatus"], "corrupted")
            self.assertEqual(corrupt_report["publicationOutcome"], "failed")
            self.assertFalse(corrupt_report["shouldPublish"])

    def test_missing_configured_csv_reports_missing_without_publishing(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            missing_path = tmp_path / "nonexistent_catalogue.csv"
            policy_path = tmp_path / "policy_missing.json"
            policy_path.write_text(
                json.dumps(_make_approved_wikidata_policy(catalogue_csv_path=missing_path)),
                encoding="utf-8",
            )

            report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out",
                dry_run=False,
                production_approval_var="true",
                manual_confirm_phrase=pub.PRODUCTION_CONFIRM_PHRASE,
                auto_sequence=True,
            )
            self.assertEqual(report["sourceAvailability"], "missing")
            self.assertEqual(report["snapshotComparison"], "skipped_missing_source")
            self.assertFalse(report["shouldPublish"])
            self.assertEqual(report["publicationOutcome"], "skipped")

    def test_workflow_yml_is_manual_only_wikidata_without_cedya77_or_schedule(self):
        wf = WORKFLOW_FILE.read_text(encoding="utf-8")
        wf_lower = wf.lower()
        self.assertIn("workflow_dispatch:", wf)
        self.assertNotIn("schedule:", wf)
        self.assertNotIn("cron:", wf)
        self.assertNotIn("cedya77", wf_lower)
        self.assertNotIn("anime-offline-database", wf_lower)
        self.assertIn("wikidata", wf_lower)
        self.assertIn("catalogue/animend_catalogue.csv", wf)
        self.assertIn("catalogue/animend_ids.csv", wf)
        self.assertIn("app/src/main/assets/anime_full_dataset.csv", wf)
        self.assertIn("concurrency:", wf)
        self.assertIn("cancel-in-progress: false", wf)
        self.assertIn("confirm_production_publish:", wf)
        self.assertIn("CATALOG_PRODUCTION_PUBLISHING_APPROVED", wf)
        self.assertIn("tools/catalogue_source_policy.json", wf)
        self.assertIn("GITHUB_STEP_SUMMARY", wf)
        self.assertIn("contents: read", wf)


if __name__ == "__main__":
    unittest.main()
