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


class WikidataCsvDeltaPublisherTest(unittest.TestCase):
    CSV_COLUMNS = [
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

    def _write_csv(self, path: Path, rows: list) -> None:
        import csv

        with path.open("w", encoding="utf-8", newline="") as handle:
            writer = csv.DictWriter(handle, fieldnames=self.CSV_COLUMNS)
            writer.writeheader()
            for r in rows:
                row = {k: "" for k in self.CSV_COLUMNS}
                row.update(r)
                writer.writerow(row)

    def _write_registry(self, path: Path, items: list) -> None:
        import csv

        with path.open("w", encoding="utf-8", newline="") as handle:
            writer = csv.DictWriter(
                handle, fieldnames=["animend_id", "code", "wikidata_qid", "canonical_title"]
            )
            writer.writeheader()
            for aid, qid, title in items:
                writer.writerow(
                    {
                        "animend_id": str(aid),
                        "code": f"AM-{aid - 1000000:06d}",
                        "wikidata_qid": qid,
                        "canonical_title": title,
                    }
                )

    def _base_row(self, aid: int, title: str, **overrides: str) -> dict:
        row = {
            "anime_id": str(aid),
            "title": title,
            "english_title": title,
            "type": "TV",
            "episodes": "12",
            "status": "Finished Airing",
            "year": "2024",
            "season": "fall",
            "genres": "['Action', 'Drama']",
            "themes": "['School']",
            "demographics": "['Shounen']",
            "studios": "['Studio Alpha']",
        }
        row.update(overrides)
        return row

    def test_wikidata_csv_insert_patch_deactivation_and_immutable_ids(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prev_csv = tmp_path / "prev.csv"
            curr_csv = tmp_path / "curr.csv"
            reg_csv = tmp_path / "animend_ids.csv"

            # 25 base rows so removing 1 row stays under the 5% shrink guard (1/25 = 4%)
            prev_rows = [self._base_row(1000001 + i, f"Series {i + 1}") for i in range(25)]
            # Update row 1000001 (title + episodes changed, ID unchanged), keep 1000003..1000025,
            # remove 1000002 -> must emit deactivation, insert 1000026 -> must emit insert
            curr_rows = [
                self._base_row(1000001, "Series 1 Revised", episodes="24"),
                *[self._base_row(1000001 + i, f"Series {i + 1}") for i in range(2, 25)],
                self._base_row(1000026, "New Horizon Series", type="Movie", episodes="1", year="2026"),
            ]
            self._write_csv(prev_csv, prev_rows)
            self._write_csv(curr_csv, curr_rows)
            self._write_registry(
                reg_csv,
                [(1000001 + i, f"Q{1000 + i}", f"Series {i + 1}") for i in range(26)],
            )

            out_dir = tmp_path / "delta_out"
            summary = pub.generate_release_bundle(
                previous_paths=[prev_csv],
                current_path=curr_csv,
                output_dir=out_dir,
                package_id_prefix="wikidata-delta",
                package_version=1,
                min_app_version_code=3,
                max_app_version_code=None,
                release_channel="production",
                release_tag=None,
                owner="Realhalimhote",
                repository="Animend-2.0",
                download_base_url=None,
                notes="Wikidata test delta",
                published_at="2026-12-20T00:00:00Z",
                id_registry_path=reg_csv,
            )

            pkg = summary["manifest"]["packages"][0]
            self.assertEqual(pkg["requiredBaseSequence"], 1)
            self.assertEqual(pkg["targetSequence"], 2)

            delta_doc = json.loads((out_dir / pkg["assetName"]).read_text(encoding="utf-8"))
            ops = delta_doc["operations"]

            # 1. New title inserted with permanent ID 1000026
            self.assertEqual([ins["animeId"] for ins in ops["inserts"]], [1000026])
            self.assertEqual(ops["inserts"][0]["title"], "New Horizon Series")
            self.assertEqual(ops["inserts"][0]["season"], "Fall")

            # 2. Changed title & episode count detected as sparse patch; ID stays 1000001
            self.assertEqual(len(ops["patches"]), 1)
            patch = ops["patches"][0]
            self.assertEqual(patch["animeId"], 1000001)
            self.assertEqual(patch["title"], "Series 1 Revised")
            self.assertEqual(patch["episodes"], 24)
            self.assertNotIn("season", patch)  # Unchanged season omitted

            # 3. Removed title (1000002) flagged as deactivation instead of deleted silently
            self.assertEqual([d["animeId"] for d in ops["deactivations"]], [1000002])

    def test_id_registry_enforces_immutable_permanent_ids(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prev_csv = tmp_path / "prev.csv"
            curr_csv = tmp_path / "curr.csv"
            reg_csv = tmp_path / "animend_ids.csv"

            self._write_csv(prev_csv, [self._base_row(1000001, "Locked ID Show")])
            # Unregistered ID 9999999 (as if an ID changed or wasn't allocated in animend_ids.csv)
            self._write_csv(curr_csv, [self._base_row(9999999, "Locked ID Show")])
            self._write_registry(reg_csv, [(1000001, "Q1001", "Locked ID Show")])

            with self.assertRaises(pub.CatalogPublisherError) as ctx:
                pub.generate_release_bundle(
                    previous_paths=[prev_csv],
                    current_path=curr_csv,
                    output_dir=tmp_path / "out_bad_id",
                    package_id_prefix="wikidata-delta",
                    package_version=1,
                    min_app_version_code=3,
                    max_app_version_code=None,
                    release_channel="test",
                    release_tag=None,
                    owner="Realhalimhote",
                    repository="Animend-2.0",
                    download_base_url=None,
                    notes="bad id check",
                    published_at="2026-12-20T00:00:00Z",
                    id_registry_path=reg_csv,
                )
            self.assertIn("missing from permanent ID registry", str(ctx.exception))

    def test_five_percent_shrink_guard_blocks_large_removals(self):
        import catalog_release_planner as planner

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prev_csv = tmp_path / "prev.csv"
            curr_csv = tmp_path / "curr_shrunk.csv"
            reg_csv = tmp_path / "animend_ids.csv"

            # 20 base entries -> removing 2 rows is a 10% drop (> 5% SHRINK_LIMIT)
            self._write_csv(prev_csv, [self._base_row(1000001 + i, f"Title {i + 1}") for i in range(20)])
            self._write_csv(curr_csv, [self._base_row(1000001 + i, f"Title {i + 1}") for i in range(18)])
            self._write_registry(
                reg_csv,
                [(1000001 + i, f"Q{2000 + i}", f"Title {i + 1}") for i in range(20)],
            )

            with self.assertRaises(pub.CatalogPublisherError) as ctx:
                pub.generate_release_bundle(
                    previous_paths=[prev_csv],
                    current_path=curr_csv,
                    output_dir=tmp_path / "out_shrink",
                    package_id_prefix="wikidata-delta",
                    package_version=1,
                    min_app_version_code=3,
                    max_app_version_code=None,
                    release_channel="test",
                    release_tag=None,
                    owner="Realhalimhote",
                    repository="Animend-2.0",
                    download_base_url=None,
                    notes="shrink guard check",
                    published_at="2026-12-20T00:00:00Z",
                    id_registry_path=reg_csv,
                )
            self.assertIn("Shrink guard triggered", str(ctx.exception))

            report = planner.run_publisher_plan(
                trigger_type="manual",
                policy_path=Path(__file__).resolve().parent / "catalogue_source_policy.json",
                releases=[],
                previous_paths=[prev_csv],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "plan_shrink",
                source_mode="wikidata",
                catalogue_csv_path=curr_csv,
                baseline_csv_path=prev_csv,
                id_registry_path=reg_csv,
                release_channel="test",
                dry_run=True,
                auto_sequence=True,
            )
            self.assertEqual(report["snapshotComparison"], "shrink_guard_blocked")
            self.assertEqual(report["publicationOutcome"], "failed")
            self.assertFalse(report["shouldPublish"])
            self.assertIn("Shrink guard triggered", report["outcomeReason"])

    def test_real_wikidata_catalogue_matches_bundled_csv_and_id_registry(self):
        import csv

        repo_root = Path(__file__).resolve().parent.parent
        catalogue_csv = repo_root / "catalogue" / "animend_catalogue.csv"
        bundled_csv = repo_root / "app" / "src" / "main" / "assets" / "anime_full_dataset.csv"
        id_registry = repo_root / "catalogue" / "animend_ids.csv"

        with id_registry.open("r", encoding="utf-8", newline="") as handle:
            registry_ids = {
                int(row["animend_id"].strip())
                for row in csv.DictReader(handle)
                if row.get("animend_id", "").strip()
            }

        def _validate_csv(path: Path) -> set[int]:
            seen_ids: set[int] = set()
            with path.open("r", encoding="utf-8", newline="") as handle:
                reader = csv.DictReader(handle)
                rows = list(reader)
            self.assertGreaterEqual(len(rows), 5000, f"{path.name} must have >= 5000 rows")
            for row in rows:
                aid = int(row["anime_id"].strip())
                self.assertGreaterEqual(aid, 1000001, f"ID {aid} < 1000001 in {path.name}")
                self.assertNotIn(aid, seen_ids, f"Duplicate ID {aid} in {path.name}")
                seen_ids.add(aid)

                genres_raw = row.get("genres", "[]").strip()
                genres = json.loads(genres_raw) if genres_raw else []
                rating = row.get("rating", "").strip()
                is_adult = any(str(g).strip().lower() in ("hentai", "erotica") for g in genres) or rating.lower().startswith("rx")
                if is_adult:
                    self.assertEqual(
                        rating,
                        "Rx - Hentai",
                        f"Adult-tagged row {aid} in {path.name} must have rating 'Rx - Hentai'",
                    )
            return seen_ids

        cat_ids = _validate_csv(catalogue_csv)
        _validate_csv(bundled_csv)
        missing_from_registry = cat_ids - registry_ids
        self.assertEqual(
            missing_from_registry,
            set(),
            f"ID registry missing catalogue IDs: {sorted(missing_from_registry)[:10]}",
        )


if __name__ == "__main__":
    unittest.main()
