#!/usr/bin/env python3
"""Unit tests for AniMend's incremental catalogue publisher CLI."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import catalog_publisher as pub


FIXTURES_DIR = Path(__file__).resolve().parent / "fixtures"


class CatalogPublisherTest(unittest.TestCase):
    def test_synthetic_diff_excludes_music_and_emits_sparse_patch_deactivation_insert_relation(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "out_seq2"
            summary = pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                output_dir=out_dir,
                package_id_prefix="synthetic-delta",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="Synthetic seq 1 -> 2 validation",
                published_at="2026-12-12T00:00:00Z",
            )
            self.assertEqual(summary["releaseTag"], "catalog-test-seq-2")
            self.assertTrue(summary["prerelease"])

            manifest = json.loads((out_dir / pub.MANIFEST_ASSET_NAME).read_text(encoding="utf-8"))
            self.assertEqual(manifest["latestCatalogSequence"], 2)
            self.assertEqual(len(manifest["packages"]), 1)
            pkg_desc = manifest["packages"][0]
            self.assertEqual(pkg_desc["requiredBaseSequence"], 1)
            self.assertEqual(pkg_desc["targetSequence"], 2)
            self.assertEqual(pkg_desc["minAppVersionCode"], 3)

            delta_doc = json.loads((out_dir / pkg_desc["assetName"]).read_text(encoding="utf-8"))
            ops = delta_doc["operations"]
            # Music record (990004) must be excluded; only 990003 is inserted
            self.assertEqual([r["animeId"] for r in ops["inserts"]], [990003])
            self.assertEqual([r["animeId"] for r in ops["deactivations"]], [990002])
            self.assertEqual(len(ops["patches"]), 1)
            patch = ops["patches"][0]
            self.assertEqual(patch["animeId"], 990001)
            self.assertEqual(patch["episodes"], 24)
            self.assertEqual(patch["status"], "Finished Airing")
            self.assertNotIn("title", patch)  # Unchanged fields omitted
            self.assertEqual(len(ops["relations"]), 1)
            self.assertEqual(ops["relations"][0]["relationType"], "SEQUEL")

    def test_multi_base_generation_supports_seq1_and_seq2_upgrading_to_seq3(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "out_seq3"
            pub.generate_release_bundle(
                previous_paths=[
                    FIXTURES_DIR / "snapshot_seq1.json",
                    FIXTURES_DIR / "snapshot_seq2.json",
                ],
                current_path=FIXTURES_DIR / "snapshot_seq3.json",
                output_dir=out_dir,
                package_id_prefix="synthetic-delta",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=4,
                release_channel="production",
                release_tag="",
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="Multi-base upgrade to seq 3",
                published_at="2026-12-12T00:00:00Z",
            )
            manifest = json.loads((out_dir / pub.MANIFEST_ASSET_NAME).read_text(encoding="utf-8"))
            self.assertEqual(manifest["releaseTag"], "catalog-seq-3")
            self.assertEqual([p["requiredBaseSequence"] for p in manifest["packages"]], [1, 2])
            self.assertEqual([p["targetSequence"] for p in manifest["packages"]], [3, 3])

    def test_rejects_empty_diff_by_default(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            snap1 = json.loads((FIXTURES_DIR / "snapshot_seq1.json").read_text(encoding="utf-8"))
            snap2 = dict(snap1, catalogSequence=2)
            p1 = tmp_path / "s1.json"
            p2 = tmp_path / "s2.json"
            p1.write_text(json.dumps(snap1), encoding="utf-8")
            p2.write_text(json.dumps(snap2), encoding="utf-8")
            with self.assertRaises(pub.CatalogPublisherError):
                pub.generate_release_bundle(
                    previous_paths=[p1],
                    current_path=p2,
                    output_dir=tmp_path / "out",
                    package_id_prefix="noop",
                    package_version=1,
                    min_app_version_code=3,
                    max_app_version_code=None,
                    release_channel="test",
                    release_tag=None,
                    owner="Realhalimhote",
                    repository="Animend-2.0",
                    download_base_url=None,
                    notes="empty",
                    published_at="2026-12-12T00:00:00Z",
                )

    def test_rejects_invalid_snapshots_and_channel_tag_crossovers(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            bad = tmp_path / "dup.json"
            bad.write_text(
                json.dumps(
                    {
                        "catalogSequence": 2,
                        "entries": [
                            {"animeId": 10, "title": "A"},
                            {"animeId": 10, "title": "B"},
                        ],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(pub.CatalogPublisherError):
                pub.load_snapshot(bad)

        with self.assertRaises(pub.CatalogPublisherError):
            pub.validate_release_tag("catalog-seq-2", "test")
        with self.assertRaises(pub.CatalogPublisherError):
            pub.validate_release_tag("catalog-test-seq-2", "production")

    def test_validate_detects_tampered_delta_checksum_or_size(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "out"
            pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                output_dir=out_dir,
                package_id_prefix="tamper-test",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="tamper check",
                published_at="2026-12-12T00:00:00Z",
            )
            delta_file = out_dir / "tamper-test-v1-delta.json"
            original = delta_file.read_bytes()
            delta_file.write_bytes(original.replace(b"Synthetic Horizon: Encore", b"Tampered Horizon: Encore"))
            with self.assertRaises(pub.CatalogPublisherError):
                pub.validate_generated_output(out_dir)

    def test_check_existing_releases_isolates_channels_and_blocks_duplicates_or_regressions(self):
        existing = [
            {
                "tag_name": "catalog-test-seq-5",
                "draft": False,
                "prerelease": True,
                "assets": [{"name": "animend-catalog-manifest.json"}],
            },
            {
                "tag_name": "catalog-seq-2",
                "draft": False,
                "prerelease": False,
                "assets": [{"name": "animend-catalog-manifest.json"}],
            },
        ]
        # Production seq 3 succeeds even when test seq 5 exists
        res = pub.check_existing_releases(existing, "catalog-seq-3", 3, "production")
        self.assertTrue(res["ok"])
        self.assertEqual(res["highestExistingSequence"], 2)

        # Duplicate tag blocked
        with self.assertRaises(pub.CatalogPublisherError):
            pub.check_existing_releases(existing, "catalog-seq-2", 3, "production")

        # Out-of-order sequence regression blocked
        with self.assertRaises(pub.CatalogPublisherError):
            pub.check_existing_releases(existing, "catalog-seq-2-retry", 2, "production")

    def test_output_is_deterministic_given_fixed_timestamp(self):
        with tempfile.TemporaryDirectory() as tmp1, tempfile.TemporaryDirectory() as tmp2:
            r1 = pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                output_dir=Path(tmp1),
                package_id_prefix="det-pkg",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="deterministic",
                published_at="2026-12-12T00:00:00Z",
            )
            r2 = pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                output_dir=Path(tmp2),
                package_id_prefix="det-pkg",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="deterministic",
                published_at="2026-12-12T00:00:00Z",
            )
            self.assertEqual(r1["manifestSha256"], r2["manifestSha256"])
            self.assertEqual(
                (Path(tmp1) / "det-pkg-v1-delta.json").read_bytes(),
                (Path(tmp2) / "det-pkg-v1-delta.json").read_bytes(),
            )

    def test_hash_contract_keeps_file_sha_and_payload_sha_distinct_and_rejects_swap(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "hash_contract"
            pub.generate_release_bundle(
                previous_paths=[FIXTURES_DIR / "snapshot_seq1.json"],
                current_path=FIXTURES_DIR / "snapshot_seq2.json",
                output_dir=out_dir,
                package_id_prefix="hash-check",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="test",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="hash contract verification",
                published_at="2026-12-12T00:00:00Z",
            )
            manifest_path = out_dir / pub.MANIFEST_ASSET_NAME
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            pkg = manifest["packages"][0]
            delta_bytes = (out_dir / pkg["assetName"]).read_bytes()
            delta_doc = json.loads(delta_bytes.decode("utf-8"))

            expected_file_sha = pub.sha256_hex_bytes(delta_bytes)
            expected_payload_sha = pub.compute_payload_sha256(delta_doc["operations"])

            self.assertEqual(pkg["sizeBytes"], len(delta_bytes))
            self.assertEqual(pkg["sha256"], expected_file_sha)
            self.assertEqual(delta_doc["manifest"]["payloadSha256"], expected_payload_sha)
            self.assertNotEqual(pkg["sha256"], delta_doc["manifest"]["payloadSha256"])

            # Substituting payloadSha256 into descriptor sha256 must fail validation
            broken_manifest = json.loads(json.dumps(manifest))
            broken_manifest["packages"][0]["sha256"] = expected_payload_sha
            manifest_path.write_text(json.dumps(broken_manifest, indent=2) + "\n", encoding="utf-8")
            with self.assertRaises(pub.CatalogPublisherError):
                pub.validate_generated_output(out_dir)

    def test_java_double_formatting_matches_jvm_double_to_string(self):
        self.assertEqual(pub._format_java_double(0.0), "0.0")
        self.assertEqual(pub._format_java_double(8.0), "8.0")
        self.assertEqual(pub._format_java_double(8.45), "8.45")
        self.assertEqual(pub._format_java_double(0.001), "0.001")
        self.assertEqual(pub._format_java_double(0.0005), "5.0E-4")
        self.assertEqual(pub._format_java_double(1e-5), "1.0E-5")


if __name__ == "__main__":
    unittest.main()
