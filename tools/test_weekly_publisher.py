#!/usr/bin/env python3
"""Unit tests for AniMend's weekly scheduled catalogue publisher, provenance gate, and state recovery."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import catalog_publisher as pub
import catalog_release_planner as planner

REPO_ROOT = Path(__file__).resolve().parent.parent
TOOLS_DIR = REPO_ROOT / "tools"
FIXTURES_DIR = TOOLS_DIR / "fixtures"
POLICY_FILE = TOOLS_DIR / "catalogue_source_policy.json"
WORKFLOW_FILE = REPO_ROOT / ".github" / "workflows" / "publish-catalogue.yml"


def _make_approved_policy(snapshot_path: Path, baseline_path: Path = None) -> dict:
    return {
        "schemaVersion": 1,
        "productionPublishingEnabled": True,
        "provenanceAudit": {
            "status": "approved",
            "sourceId": "curated-verified-feed",
            "sourceName": "Verified Curated Catalogue Snapshot",
            "licenseId": "CC-BY-SA-4.0",
            "redistributionRightsVerified": True,
            "attributionRequirementsVerified": True,
            "provenanceVerified": True,
            "noticeUpdated": True,
            "blockedReason": None,
            "approvedAt": "2026-12-12T00:00:00Z",
            "approvedBy": "release-maintainer",
        },
        "sourceSnapshot": {
            "snapshotPath": str(snapshot_path),
            "baselineSnapshotPath": str(baseline_path) if baseline_path else None,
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
        "score": 8.2,
        "genres": ["Drama", "Action"],
        "isActive": True,
        "metadataSource": "verified-provider-v1",
        "metadataUpdatedAt": 1791000000000,
    }


class WeeklyCataloguePublisherTest(unittest.TestCase):
    def test_repo_default_policy_blocks_scheduled_runs_and_reports_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "out"
            report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=POLICY_FILE,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=out_dir,
                dry_run=False,  # Scheduled runs must force dry-run while gate is closed
                production_approval_var="",
                auto_sequence=True,
            )
            self.assertEqual(report["triggerType"], "scheduled")
            self.assertEqual(report["releaseChannel"], "production")
            self.assertTrue(report["dryRun"])
            self.assertEqual(report["sourceAvailability"], "missing")
            self.assertEqual(report["provenanceStatus"], "blocked")
            self.assertFalse(report["provenanceGateCleared"])
            self.assertFalse(report["changesDetected"])
            self.assertFalse(report["shouldPublish"])
            self.assertEqual(report["publicationOutcome"], "blocked")
            self.assertFalse((out_dir / pub.MANIFEST_ASSET_NAME).exists())

            md = planner.render_markdown_summary(report)
            self.assertIn("`scheduled`", md)
            self.assertIn("`blocked`", md)
            self.assertIn("`missing`", md)

    def test_licensing_gate_requires_all_audit_flags_policy_enablement_and_approval_var(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            base_snap = tmp_path / "approved_baseline.json"
            curr_snap = tmp_path / "approved_current.json"
            base_snap.write_text(
                json.dumps({"catalogSequence": 1, "entries": [_real_record(101, "Alpha")]}),
                encoding="utf-8",
            )
            curr_snap.write_text(
                json.dumps({"catalogSequence": 2, "entries": [_real_record(101, "Alpha", episodes=24)]}),
                encoding="utf-8",
            )

            # 1. Policy has blocked attribution flag even though source snapshot exists and approval var is true
            partial_policy = _make_approved_policy(curr_snap, base_snap)
            partial_policy["provenanceAudit"]["attributionRequirementsVerified"] = False
            partial_policy_path = tmp_path / "partial_policy.json"
            partial_policy_path.write_text(json.dumps(partial_policy), encoding="utf-8")

            res_partial = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=partial_policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out1",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
            )
            self.assertTrue(res_partial["changesDetected"])
            self.assertEqual(res_partial["deltaValidationStatus"], "passed")
            self.assertTrue(res_partial["dryRun"])
            self.assertFalse(res_partial["shouldPublish"])
            self.assertEqual(res_partial["publicationOutcome"], "blocked")
            self.assertIn("attributionRequirementsVerified", res_partial["outcomeReason"])

            # 2. Policy is fully approved, but CATALOG_PRODUCTION_PUBLISHING_APPROVED var is NOT set
            full_policy_path = tmp_path / "full_policy.json"
            full_policy_path.write_text(
                json.dumps(_make_approved_policy(curr_snap, base_snap)),
                encoding="utf-8",
            )
            res_no_var = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=full_policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out2",
                dry_run=False,
                production_approval_var="false",
                auto_sequence=True,
            )
            self.assertTrue(res_no_var["provenanceGateCleared"])
            self.assertFalse(res_no_var["explicitActivationGranted"])
            self.assertFalse(res_no_var["shouldPublish"])
            self.assertEqual(res_no_var["publicationOutcome"], "blocked")
            self.assertIn("CATALOG_PRODUCTION_PUBLISHING_APPROVED", res_no_var["outcomeReason"])

            # 3. Manual production publish without confirm phrase is blocked even when policy + var are approved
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
                json.dumps(_make_approved_policy(FIXTURES_DIR / "snapshot_seq2.json", FIXTURES_DIR / "snapshot_seq1.json")),
                encoding="utf-8",
            )
            report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_synth",
                dry_run=False,
                production_approval_var="true",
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

            prev_data = {"catalogSequence": 2, "entries": [_real_record(201, "Starlight Story")]}
            prev_path.write_text(json.dumps(prev_data), encoding="utf-8")

            # Same entries even without bumping sequence
            unchanged_curr.write_text(json.dumps(prev_data), encoding="utf-8")

            # Adding an excluded Music entry must produce zero meaningful catalogue changes
            music_data = {
                "catalogSequence": 3,
                "entries": [
                    _real_record(201, "Starlight Story"),
                    _real_record(202, "Opening PV Track", episodes=1, anime_type="Music"),
                ],
            }
            music_only_curr.write_text(json.dumps(music_data), encoding="utf-8")

            policy_same = tmp_path / "policy_same.json"
            policy_same.write_text(json.dumps(_make_approved_policy(unchanged_curr, prev_path)), encoding="utf-8")
            rep_same = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy_same,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_same",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
            )
            self.assertEqual(rep_same["snapshotComparison"], "no_changes")
            self.assertFalse(rep_same["changesDetected"])
            self.assertEqual(rep_same["deltaValidationStatus"], "skipped")
            self.assertFalse(rep_same["shouldPublish"])
            self.assertEqual(rep_same["publicationOutcome"], "skipped")
            self.assertFalse((tmp_path / "out_same" / pub.MANIFEST_ASSET_NAME).exists())

            policy_music = tmp_path / "policy_music.json"
            policy_music.write_text(json.dumps(_make_approved_policy(music_only_curr, prev_path)), encoding="utf-8")
            rep_music = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy_music,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out_music",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
            )
            self.assertEqual(rep_music["snapshotComparison"], "no_changes")
            self.assertFalse(rep_music["changesDetected"])
            self.assertFalse(rep_music["shouldPublish"])
            self.assertEqual(rep_music["publicationOutcome"], "skipped")

    def test_cross_run_recovery_isolates_test_releases_and_builds_multibase_weekly_update(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            seq1_path = tmp_path / "baseline_seq1.json"
            seq2_input_path = tmp_path / "week1_curr.json"
            seq3_input_path = tmp_path / "week2_curr.json"

            seq1_path.write_text(
                json.dumps({"catalogSequence": 1, "entries": [_real_record(301, "Horizon One", episodes=12)]}),
                encoding="utf-8",
            )
            seq2_input_path.write_text(
                json.dumps(
                    {
                        "catalogSequence": 2,
                        "entries": [
                            _real_record(301, "Horizon One", episodes=24),
                            _real_record(302, "Horizon Two", episodes=12),
                        ],
                    }
                ),
                encoding="utf-8",
            )
            # Week 2 upstream source omits bumped sequence (still says 1) to verify auto-sequence progression to seq 3
            seq3_input_path.write_text(
                json.dumps(
                    {
                        "entries": [
                            _real_record(301, "Horizon One", episodes=24),
                            _real_record(302, "Horizon Two", episodes=13),
                            _real_record(303, "Horizon Three", episodes=12),
                        ]
                    }
                ),
                encoding="utf-8",
            )

            # Week 1: baseline -> seq 2
            week1_out = tmp_path / "week1_release"
            policy1 = tmp_path / "policy1.json"
            policy1.write_text(json.dumps(_make_approved_policy(seq2_input_path, seq1_path)), encoding="utf-8")

            week1_report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy1,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=week1_out,
                package_id_prefix="catalog-delta",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                write_snapshot_state=True,
            )
            self.assertTrue(week1_report["shouldPublish"])
            self.assertEqual(week1_report["publicationOutcome"], "ready")
            self.assertEqual(week1_report["releaseTag"], "catalog-seq-2")
            self.assertEqual(week1_report["targetSequence"], 2)
            self.assertTrue((week1_out / pub.SNAPSHOT_STATE_ASSET_NAME).is_file())
            self.assertTrue((week1_out / pub.SNAPSHOT_STATE_SHA256_ASSET_NAME).is_file())

            # Simulate GitHub Releases containing a higher-seq TEST prerelease + Week 1 PRODUCTION release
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
                published_at="2026-12-12T00:00:00Z",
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

            # Week 2: recovers seq 2 from catalog-seq-2 (ignoring catalog-test-seq-99) + baseline seq 1, upgrades to seq 3
            week2_out = tmp_path / "week2_release"
            policy2 = tmp_path / "policy2.json"
            policy2.write_text(json.dumps(_make_approved_policy(seq3_input_path, seq1_path)), encoding="utf-8")

            week2_report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy2,
                releases=simulated_releases,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=week2_out,
                package_id_prefix="catalog-delta",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                write_snapshot_state=True,
                asset_fetcher=lambda url: assets_map[url],
            )
            self.assertEqual(week2_report["previousStateStatus"], "recovered_from_release")
            self.assertEqual(week2_report["previousReleaseTag"], "catalog-seq-2")
            self.assertEqual(week2_report["previousSequence"], 2)
            self.assertEqual(week2_report["targetSequence"], 3)
            self.assertEqual(week2_report["releaseTag"], "catalog-seq-3")
            self.assertTrue(week2_report["shouldPublish"])
            self.assertEqual(week2_report["publicationOutcome"], "ready")
            self.assertEqual(
                [p["requiredBaseSequence"] for p in week2_report["packages"]],
                [1, 2],
            )
            pub.validate_generated_output(week2_out)

            # Corrupt snapshot sha256 on catalog-seq-2 -> fails closed (status=corrupted, never silently resets to seq 1)
            tampered_assets = dict(assets_map)
            tampered_assets["https://example.test/prod/animend-catalog-snapshot.sha256"] = (
                b"0" * 64 + b"  animend-catalog-snapshot.json\n"
            )
            corrupt_report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy2,
                releases=simulated_releases,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "week2_corrupt",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                asset_fetcher=lambda url: tampered_assets[url],
            )
            self.assertEqual(corrupt_report["previousStateStatus"], "corrupted")
            self.assertEqual(corrupt_report["publicationOutcome"], "failed")
            self.assertFalse(corrupt_report["shouldPublish"])

    def test_missing_configured_snapshot_reports_missing_without_publishing(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            missing_path = tmp_path / "nonexistent_source.json"
            policy_path = tmp_path / "policy_missing.json"
            policy_path.write_text(json.dumps(_make_approved_policy(missing_path)), encoding="utf-8")

            report = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "out",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
            )
            self.assertEqual(report["sourceAvailability"], "missing")
            self.assertEqual(report["snapshotComparison"], "skipped_missing_source")
            self.assertFalse(report["shouldPublish"])
            self.assertEqual(report["publicationOutcome"], "skipped")

    def test_workflow_yml_contains_weekly_schedule_concurrency_and_safeguards(self):
        wf = WORKFLOW_FILE.read_text(encoding="utf-8")
        self.assertIn('cron: "0 3 * * 0"', wf)
        self.assertIn("workflow_dispatch:", wf)
        self.assertIn("concurrency:", wf)
        self.assertIn("cancel-in-progress: false", wf)
        self.assertIn("confirm_production_publish:", wf)
        self.assertIn("CATALOG_PRODUCTION_PUBLISHING_APPROVED", wf)
        self.assertIn("tools/catalogue_source_policy.json", wf)
        self.assertIn("GITHUB_STEP_SUMMARY", wf)
        self.assertIn("contents: read", wf)


if __name__ == "__main__":
    unittest.main()
