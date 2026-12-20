#!/usr/bin/env python3
"""
Unit tests for cedya77/anime-offline-database acquisition, schema validation,
initial CSV reconciliation, weekly delta chaining, unchanged skipping,
and licensing gate enforcement (zero live-network dependencies).
"""

import hashlib
import http.server
import json
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from typing import Dict

sys.path.insert(0, str(Path(__file__).resolve().parent))
import catalog_publisher as pub
import catalog_release_planner as planner
import cedya77_source as src


REPO_ROOT = Path(__file__).resolve().parent.parent
POLICY_FILE = REPO_ROOT / "tools" / "catalogue_source_policy.json"
WORKFLOW_FILE = REPO_ROOT / ".github" / "workflows" / "publish-catalogue.yml"


def _make_meta(rev: str = "2026-49", last_update: str = "2026-12-06") -> dict:
    return {
        "$schema": f"https://raw.githubusercontent.com/cedya77/anime-offline-database/refs/tags/{rev}/schemas/anime-offline-database.jsonl.schema.json",
        "license": {
            "name": "Open Data Commons Open Database License (ODbL) v1.0 + Database Contents License (DbCL) v1.0",
            "url": f"https://github.com/cedya77/anime-offline-database/blob/{rev}/LICENSE",
        },
        "repository": "https://github.com/cedya77/anime-offline-database",
        "scoreRange": {"minInclusive": 1.0, "maxInclusive": 10.0},
        "lastUpdate": last_update,
    }


def _make_upstream_entry(
    mal_id=None,
    title: str = "Test Anime",
    anime_type: str = "TV",
    episodes: int = 12,
    status: str = "FINISHED",
    season: str = "SPRING",
    year: int = 2026,
    tags=None,
    studios=None,
    extra_sources=None,
    duration_sec=1440,
    score_mean=8.1,
) -> dict:
    sources = list(extra_sources or [])
    if mal_id is not None:
        if isinstance(mal_id, list):
            for mid in mal_id:
                sources.append(f"https://myanimelist.net/anime/{mid}")
        else:
            sources.append(f"https://myanimelist.net/anime/{mal_id}")
    if not sources:
        sources.append("https://anilist.co/anime/999001")
    season_obj = {"season": season}
    if year is not None:
        season_obj["year"] = year
    obj = {
        "sources": sources,
        "title": title,
        "type": anime_type,
        "episodes": episodes,
        "status": status,
        "animeSeason": season_obj,
        "picture": "https://cdn.example.invalid/poster.jpg",
        "thumbnail": "https://cdn.example.invalid/thumb.jpg",
        "synonyms": [],
        "studios": studios if studios is not None else ["studio sunrise"],
        "producers": [],
        "relatedAnime": [],
        "tags": tags if tags is not None else ["action", "sci-fi", "shounen"],
    }
    if duration_sec is not None:
        obj["duration"] = {"value": duration_sec, "unit": "SECONDS"}
    if score_mean is not None:
        obj["score"] = {
            "arithmeticGeometricMean": score_mean,
            "arithmeticMean": score_mean,
            "median": score_mean,
        }
    return obj


def _write_jsonl(path: Path, meta: dict, entries: list) -> bytes:
    lines = [json.dumps(meta, ensure_ascii=False)]
    for e in entries:
        lines.append(json.dumps(e, ensure_ascii=False))
    data = ("\n".join(lines) + "\n").encode("utf-8")
    path.write_bytes(data)
    return data


def _write_sample_csv(path: Path) -> None:
    headers = [
        "anime_id", "title", "english_title", "japanese_title", "synopsis",
        "type", "source", "episodes", "status", "duration", "rating",
        "year", "season", "score", "scored_by", "members", "favorites",
        "rank", "popularity", "genres", "explicit_genres", "themes",
        "demographics", "studios",
    ]
    rows = [
        # Existing finished record (preserves synopsis, rank, popularity, etc.)
        [
            "1", "Cowboy Bebop", "Cowboy Bebop", "カウボーイビバップ",
            "Space bounty hunters.", "TV", "Original", "26", "Finished Airing",
            "24 min per ep", "R - 17+", "1998", "spring", "8.75", "900000",
            "1800000", "80000", "45", "42", "['Action', 'Sci-Fi']", "[]",
            "['Adult Cast', 'Space']", "[]", "['Sunrise']",
        ],
        # Float-formatted anime_id (matches AnimeCsvParser.parseFlexibleInt) + airing progression candidate
        [
            "500.0", "Upcoming Frontier", "", "", "Existing CSV synopsis",
            "TV", "Manga", "", "Not yet aired", "Unknown", "PG-13",
            "", "", "", "", "", "", "", "", "['Adventure']", "[]",
            "[]", "['Shounen']", "['Bones']",
        ],
        # CSV-only anime absent from upstream (must be retained untouched)
        [
            "777", "Local Only Archive", "", "", "Curated local entry.",
            "OVA", "Original", "2", "Finished Airing", "30 min per ep", "PG-13",
            "2005", "winter", "7.1", "1200", "4000", "20", "3000", "4500",
            "['Drama']", "[]", "[]", "[]", "['Madhouse']",
        ],
        # Malformed row (wrong column count) -> skipped safely like AnimeCsvParser
        ["888", "Broken Row", "too_few_cols"],
    ]
    lines = [",".join(headers)]
    for r in rows:
        quoted = ['"' + c.replace('"', '""') + '"' for c in r]
        lines.append(",".join(quoted))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def _make_approved_cedya_policy(csv_path: Path) -> dict:
    return {
        "schemaVersion": 1,
        "productionPublishingEnabled": True,
        "provenanceAudit": {
            "status": "approved",
            "sourceId": "cedya77/anime-offline-database",
            "sourceName": "cedya77 anime-offline-database",
            "licenseId": "ODbL-1.0 + DbCL-1.0",
            "redistributionRightsVerified": True,
            "attributionRequirementsVerified": True,
            "provenanceVerified": True,
            "noticeUpdated": True,
            "blockedReason": None,
            "approvedAt": "2026-12-12T00:00:00Z",
            "approvedBy": "release-maintainer",
        },
        "sourceSnapshot": {
            "sourceType": "cedya77",
            "snapshotPath": None,
            "baselineSnapshotPath": None,
            "baselineCsvPath": str(csv_path),
            "maxSupportedBaseSnapshots": 4,
            "cedya77": {
                "repository": "cedya77/anime-offline-database",
                "releaseApiUrl": "https://api.github.com/repos/cedya77/anime-offline-database/releases/tags/latest",
                "assetName": "anime-offline-database.jsonl",
            },
        },
    }


class _MockRoutesServer:
    def __init__(self, routes: Dict[str, tuple]) -> None:
        self.routes = routes
        self.calls: Dict[str, int] = {}

        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                outer.calls[self.path] = outer.calls.get(self.path, 0) + 1
                if self.path not in outer.routes:
                    self.send_response(404)
                    self.end_headers()
                    return
                code, content_type, body = outer.routes[self.path]
                self.send_response(code)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, format, *args):
                return

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, exc_type, exc, tb):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)


class Cedya77AcquisitionAndReconciliationTest(unittest.TestCase):
    def test_loopback_acquisition_validates_digest_and_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            jsonl_src = tmp_path / "src.jsonl"
            raw_bytes = _write_jsonl(
                jsonl_src,
                _make_meta("2026-49", "2026-12-06"),
                [_make_upstream_entry(mal_id=9001, title="Mock Horizon", status="UPCOMING", year=2027)],
            )
            sha = hashlib.sha256(raw_bytes).hexdigest()

            rel_body_holder = {}

            def make_routes(port: int) -> Dict[str, tuple]:
                rel_json = json.dumps(
                    {
                        "tag_name": "latest",
                        "published_at": "2026-12-06T12:00:00Z",
                        "assets": [
                            {
                                "name": "anime-offline-database.jsonl",
                                "browser_download_url": f"http://127.0.0.1:{port}/dl/anime-offline-database.jsonl",
                                "size": len(raw_bytes),
                                "digest": f"sha256:{sha}",
                            }
                        ],
                    }
                ).encode("utf-8")
                rel_body_holder["routes"] = {
                    "/releases/latest": (200, "application/json", rel_json),
                    "/dl/anime-offline-database.jsonl": (200, "application/octet-stream", raw_bytes),
                }
                return rel_body_holder["routes"]

            with _MockRoutesServer({}) as srv:
                srv.routes.update(make_routes(srv.port))
                dest = tmp_path / "cache" / "anime-offline-database.jsonl"
                acq = src.acquire_cedya77_jsonl(
                    dest_path=dest,
                    release_api_url=f"http://127.0.0.1:{srv.port}/releases/latest",
                    allow_loopback_http=True,
                    retries=0,
                )
                self.assertEqual(acq["status"], "acquired")
                self.assertTrue(acq["downloaded"])
                self.assertEqual(acq["fileSha256"], sha)
                self.assertTrue(dest.is_file())
                self.assertEqual(acq["parsedUpstream"]["revision"], "2026-49")

                # Unchanged remote digest must skip downloading JSONL completely
                srv.calls.clear()
                skipped = src.acquire_cedya77_jsonl(
                    dest_path=dest,
                    release_api_url=f"http://127.0.0.1:{srv.port}/releases/latest",
                    known_previous_sha256=sha,
                    allow_loopback_http=True,
                    retries=0,
                )
                self.assertEqual(skipped["status"], "unchanged_remote")
                self.assertFalse(skipped["downloaded"])
                self.assertEqual(srv.calls.get("/releases/latest"), 1)
                self.assertNotIn("/dl/anime-offline-database.jsonl", srv.calls)

    def test_upstream_failure_and_sha_mismatch_preserve_existing_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            dest = tmp_path / "cache" / "anime-offline-database.jsonl"
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text("existing-valid-snapshot\n", encoding="utf-8")

            with _MockRoutesServer({"/releases/latest": (503, "text/plain", b"unavailable")}) as srv:
                with self.assertRaises(pub.CatalogPublisherError):
                    src.acquire_cedya77_jsonl(
                        dest_path=dest,
                        release_api_url=f"http://127.0.0.1:{srv.port}/releases/latest",
                        allow_loopback_http=True,
                        retries=0,
                    )
            self.assertEqual(dest.read_text(encoding="utf-8"), "existing-valid-snapshot\n")

            # Tampered SHA256 digest must reject and leave existing cache untouched
            jsonl_bytes = _write_jsonl(
                tmp_path / "good.jsonl",
                _make_meta(),
                [_make_upstream_entry(mal_id=9002, title="Safe Entry")],
            )
            with _MockRoutesServer({}) as srv:
                srv.routes.update(
                    {
                        "/releases/latest": (
                            200,
                            "application/json",
                            json.dumps(
                                {
                                    "tag_name": "latest",
                                    "assets": [
                                        {
                                            "name": "anime-offline-database.jsonl",
                                            "browser_download_url": f"http://127.0.0.1:{srv.port}/dl",
                                            "size": len(jsonl_bytes),
                                            "digest": "sha256:" + ("0" * 64),
                                        }
                                    ],
                                }
                            ).encode("utf-8"),
                        ),
                        "/dl": (200, "application/octet-stream", jsonl_bytes),
                    }
                )
                with self.assertRaises(pub.CatalogPublisherError):
                    src.acquire_cedya77_jsonl(
                        dest_path=dest,
                        release_api_url=f"http://127.0.0.1:{srv.port}/releases/latest",
                        allow_loopback_http=True,
                        retries=0,
                    )
            self.assertEqual(dest.read_text(encoding="utf-8"), "existing-valid-snapshot\n")

    def test_invalid_schema_drift_fails_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            bad_repo = tmp_path / "bad_repo.jsonl"
            meta = _make_meta()
            meta["repository"] = "https://github.com/other/fork"
            _write_jsonl(bad_repo, meta, [_make_upstream_entry(mal_id=10)])
            with self.assertRaises(pub.CatalogPublisherError):
                src.parse_cedya77_jsonl(bad_repo)

            bad_entry = tmp_path / "bad_entry.jsonl"
            broken = _make_upstream_entry(mal_id=10)
            del broken["animeSeason"]
            _write_jsonl(bad_entry, _make_meta(), [broken])
            with self.assertRaises(pub.CatalogPublisherError):
                src.parse_cedya77_jsonl(bad_entry)

    def test_reconciliation_handles_duplicates_statuses_scope_exclusions_and_preserves_csv(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            csv_path = tmp_path / "anime.csv"
            jsonl_path = tmp_path / "cedya.jsonl"
            _write_sample_csv(csv_path)

            entries = [
                # Existing CSV #1 with slight title difference -> conflict logged, CSV preserved untouched
                _make_upstream_entry(mal_id=1, title="Cowboy Bebop (Remastered)", status="FINISHED", episodes=26),
                # Existing CSV #500 progressed in upstream -> recorded in conflicts during initial pass, preserved in CSV baseline
                _make_upstream_entry(mal_id=500, title="Upcoming Frontier", status="ONGOING", episodes=12, season="FALL", year=2026),
                # Eligible missing entries covering UPCOMING, ONGOING, FINISHED, UNKNOWN statuses
                _make_upstream_entry(mal_id=1001, title="Starry Tomorrow", anime_type="TV", status="UPCOMING", episodes=0, season="UNDEFINED", year=None, score_mean=None, duration_sec=None, tags=["action", "music", "hentai"]),
                _make_upstream_entry(mal_id=1002, title="Live Echo", anime_type="ONA", status="ONGOING", episodes=12, season="FALL", year=2026, tags=["slice of life", "shoujo"]),
                _make_upstream_entry(mal_id=1003, title="Golden Dawn", anime_type="MOVIE", status="FINISHED", episodes=1, season="SPRING", year=2025, duration_sec=5400, score_mean=8.4),
                _make_upstream_entry(mal_id=1004, title="Mystery Archive", anime_type="SPECIAL", status="UNKNOWN", episodes=1, season="WINTER", year=2024, tags=["fantasy"]),
                # Excluded entries: UNKNOWN type, Music SPECIAL, PV SPECIAL
                _make_upstream_entry(mal_id=2001, title="Unknown Kind", anime_type="UNKNOWN", status="FINISHED"),
                _make_upstream_entry(mal_id=2002, title="Pop Song MV", anime_type="SPECIAL", status="FINISHED", tags=["music"]),
                _make_upstream_entry(mal_id=2003, title="Game Trailer PV", anime_type="SPECIAL", status="FINISHED", tags=["promotional", "advertisement"]),
                # Ambiguous multi-MAL entry (skipped safely)
                _make_upstream_entry(mal_id=[3001, 3002], title="Merged Entry"),
                # Duplicate MAL ID across two records (first kept, second skipped)
                _make_upstream_entry(mal_id=1003, title="Golden Dawn Duplicate"),
                # Entry lacking MAL ID (only AniList)
                _make_upstream_entry(mal_id=None, title="AniList Only Item"),
            ]
            _write_jsonl(jsonl_path, _make_meta("2026-49", "2026-12-06"), entries)

            r1 = src.reconcile_csv_and_cedya77(csv_path=csv_path, jsonl_path=jsonl_path, target_sequence=1)
            r2 = src.reconcile_csv_and_cedya77(csv_path=csv_path, jsonl_path=jsonl_path, target_sequence=1)

            # Deterministic across runs
            self.assertEqual(
                pub.serialize_snapshot_bytes(r1["snapshot"]),
                pub.serialize_snapshot_bytes(r2["snapshot"]),
            )

            rep = r1["report"]
            self.assertEqual(rep["csvBaseline"]["validRecords"], 3)
            self.assertEqual(rep["csvBaseline"]["skippedMalformedRecords"], 1)
            self.assertEqual(rep["csvBaseline"]["csvOnlyRetainedRecords"], 1)  # #777 retained
            self.assertEqual(rep["upstream"]["noMalIdRecords"], 1)
            self.assertEqual(rep["upstream"]["multiMalIdRecords"], 1)
            self.assertEqual(rep["upstream"]["duplicateMalIdRecords"], 1)
            self.assertEqual(rep["reconciliation"]["matchedExistingCount"], 2)
            self.assertEqual(rep["reconciliation"]["missingExcludedByScopeCount"], 3)
            self.assertEqual(rep["reconciliation"]["newlyAddedEligibleCount"], 4)
            self.assertEqual(rep["reconciliation"]["finalReconciledTotalCount"], 7)

            snap_entries = r1["snapshot"]["entriesById"]
            # Existing CSV fields untouched
            self.assertEqual(snap_entries[1]["title"], "Cowboy Bebop")
            self.assertEqual(snap_entries[1]["synopsis"], "Space bounty hunters.")
            self.assertEqual(snap_entries[1]["metadataSource"], "animend-bundled-csv")
            self.assertIn(777, snap_entries)
            # UPCOMING, ONGOING, FINISHED, UNKNOWN accurately normalized with no fabricated dates/covers
            self.assertEqual(snap_entries[1001]["status"], "Not yet aired")
            self.assertIsNone(snap_entries[1001]["season"])
            self.assertIsNone(snap_entries[1001]["year"])
            self.assertIsNone(snap_entries[1001]["episodes"])  # 0 unknown episodes -> None
            self.assertIsNone(snap_entries[1001]["coverUrl"])
            self.assertIn("Hentai", snap_entries[1001]["genres"])
            self.assertIn("Music", snap_entries[1001]["themes"])  # TV w/ music tag preserved
            self.assertEqual(snap_entries[1002]["status"], "Currently Airing")
            self.assertEqual(snap_entries[1003]["status"], "Finished Airing")
            self.assertEqual(snap_entries[1003]["duration"], "1 hr 30 min")
            self.assertIsNone(snap_entries[1004]["status"])  # UNKNOWN never invented
            # Excluded IDs absent
            for excluded_id in (2001, 2002, 2003, 3001, 3002):
                self.assertNotIn(excluded_id, snap_entries)

    def test_weekly_chaining_recovery_unchanged_skip_and_licensing_gate(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            csv_path = tmp_path / "anime.csv"
            _write_sample_csv(csv_path)

            approved_policy_path = tmp_path / "approved_policy.json"
            approved_policy_path.write_text(json.dumps(_make_approved_cedya_policy(csv_path)), encoding="utf-8")

            w1_jsonl = tmp_path / "week1.jsonl"
            w1_bytes = _write_jsonl(
                w1_jsonl,
                _make_meta("2026-49", "2026-12-06"),
                [
                    _make_upstream_entry(mal_id=1, title="Cowboy Bebop", status="FINISHED", episodes=26),
                    _make_upstream_entry(mal_id=500, title="Upcoming Frontier", status="Not yet aired".upper() if False else "UPCOMING", episodes=0),
                    _make_upstream_entry(mal_id=1001, title="Starry Tomorrow", status="UPCOMING", episodes=0, year=2027),
                ],
            )
            w1_sha = hashlib.sha256(w1_bytes).hexdigest()

            def make_acquirer(jsonl_file: Path, sha: str, rev_tag: str, skip_if_same: bool = True):
                def _acq(dest_path: Path, release_api_url: str, asset_name: str, known_previous_sha256=None):
                    if skip_if_same and known_previous_sha256 and known_previous_sha256 == sha:
                        return {
                            "status": "unchanged_remote",
                            "downloaded": False,
                            "path": None,
                            "releaseMetadata": {"releaseTag": "latest", "publishedAt": "2026-12-06T12:00:00Z", "assetSha256": sha},
                            "fileSha256": sha,
                            "parsedUpstream": None,
                        }
                    dest_path.parent.mkdir(parents=True, exist_ok=True)
                    dest_path.write_bytes(jsonl_file.read_bytes())
                    return {
                        "status": "acquired",
                        "downloaded": True,
                        "path": str(dest_path),
                        "releaseMetadata": {"releaseTag": "latest", "publishedAt": "2026-12-06T12:00:00Z", "assetSha256": sha},
                        "fileSha256": sha,
                        "parsedUpstream": src.parse_cedya77_jsonl(dest_path),
                    }
                return _acq

            # 1. Closed repo default policy must block scheduled production even when live cedya77 is valid
            blocked_out = tmp_path / "blocked_out"
            blocked_rep = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=POLICY_FILE,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=blocked_out,
                dry_run=False,
                production_approval_var="",
                auto_sequence=True,
                source_mode="cedya77",
                baseline_csv_path=csv_path,
                cedya77_acquirer=make_acquirer(w1_jsonl, w1_sha, "2026-49"),
            )
            self.assertEqual(blocked_rep["publicationOutcome"], "blocked")
            self.assertFalse(blocked_rep["shouldPublish"])
            self.assertTrue(blocked_rep["dryRun"])
            self.assertEqual(blocked_rep["previousStateStatus"], "reconciled_csv_baseline")
            self.assertEqual(blocked_rep["deltaValidationStatus"], "passed")
            md = planner.render_markdown_summary(blocked_rep)
            self.assertIn("Initial CSV Reconciliation", md)

            # 2. Approved policy + approval var -> Initial bootstrap seq 1 (CSV) -> seq 2 (reconciled)
            w1_out = tmp_path / "w1_out"
            w1_rep = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=approved_policy_path,
                releases=[],
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=w1_out,
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                write_snapshot_state=True,
                source_mode="cedya77",
                baseline_csv_path=csv_path,
                cedya77_acquirer=make_acquirer(w1_jsonl, w1_sha, "2026-49"),
            )
            self.assertTrue(w1_rep["shouldPublish"])
            self.assertEqual(w1_rep["publicationOutcome"], "ready")
            self.assertEqual(w1_rep["releaseTag"], "catalog-seq-2")
            self.assertEqual(w1_rep["operationCounts"]["inserts"], 1)  # #1001 inserted
            pub.validate_generated_output(w1_out)

            # Simulate catalog-seq-2 release on GitHub
            assets_map = {f"https://example.test/seq2/{f.name}": f.read_bytes() for f in w1_out.iterdir() if f.is_file()}
            releases_after_w1 = [
                {
                    "tag_name": "catalog-seq-2",
                    "draft": False,
                    "prerelease": False,
                    "assets": [
                        {"name": f.name, "browser_download_url": f"https://example.test/seq2/{f.name}", "size": f.stat().st_size}
                        for f in w1_out.iterdir() if f.is_file()
                    ],
                }
            ]

            # 3. Same upstream SHA next run -> skips download & skips publication
            noop_rep = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=approved_policy_path,
                releases=releases_after_w1,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "noop_out",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                source_mode="cedya77",
                baseline_csv_path=csv_path,
                asset_fetcher=lambda u: assets_map[u],
                cedya77_acquirer=make_acquirer(w1_jsonl, w1_sha, "2026-49"),
            )
            self.assertEqual(noop_rep["snapshotComparison"], "no_changes")
            self.assertEqual(noop_rep["publicationOutcome"], "skipped")
            self.assertFalse(noop_rep["shouldPublish"])

            # 4. Week 2 cedya77 update: #1001 airs ONGOING->12eps, #500 forward-transitions UPCOMING->ONGOING, #1005 added
            w2_jsonl = tmp_path / "week2.jsonl"
            w2_bytes = _write_jsonl(
                w2_jsonl,
                _make_meta("2026-50", "2026-12-13"),
                [
                    _make_upstream_entry(mal_id=1, title="Cowboy Bebop", status="FINISHED", episodes=26),
                    _make_upstream_entry(mal_id=500, title="Upcoming Frontier ChangedTitle", status="ONGOING", episodes=12, season="WINTER", year=2026),
                    _make_upstream_entry(mal_id=1001, title="Starry Tomorrow", status="ONGOING", episodes=12, season="FALL", year=2026),
                    _make_upstream_entry(mal_id=1005, title="New Winter Series", status="UPCOMING", episodes=0, season="WINTER", year=2027),
                ],
            )
            w2_sha = hashlib.sha256(w2_bytes).hexdigest()
            w2_out = tmp_path / "w2_out"
            w2_rep = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=approved_policy_path,
                releases=releases_after_w1,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=w2_out,
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                write_snapshot_state=True,
                source_mode="cedya77",
                baseline_csv_path=csv_path,
                asset_fetcher=lambda u: assets_map[u],
                cedya77_acquirer=make_acquirer(w2_jsonl, w2_sha, "2026-50"),
            )
            self.assertTrue(w2_rep["shouldPublish"])
            self.assertEqual(w2_rep["releaseTag"], "catalog-seq-3")
            self.assertEqual(w2_rep["previousStateStatus"], "recovered_from_release")
            self.assertEqual([p["requiredBaseSequence"] for p in w2_rep["packages"]], [1, 2])
            pub.validate_generated_output(w2_out)

            # Verify Week 2 CSV-baseline #500 preserved CSV title & synopsis while updating status/episodes cleanly
            w2_state = json.loads((w2_out / pub.SNAPSHOT_STATE_ASSET_NAME).read_text(encoding="utf-8"))
            by_id = {e["animeId"]: e for e in w2_state["entries"]}
            self.assertEqual(by_id[500]["title"], "Upcoming Frontier")
            self.assertEqual(by_id[500]["synopsis"], "Existing CSV synopsis")
            self.assertEqual(by_id[500]["status"], "Currently Airing")
            self.assertEqual(by_id[500]["episodes"], 12)
            self.assertIn(777, by_id)  # CSV-only entry never removed
            self.assertEqual(by_id[1001]["status"], "Currently Airing")
            self.assertEqual(by_id[1005]["status"], "Not yet aired")

            # 5. Failed upstream acquisition must fail safely and never publish
            def _failing_acquirer(**kwargs):
                raise pub.CatalogPublisherError("simulated 503 network outage")

            err_rep = planner.run_publisher_plan(
                trigger_type="scheduled",
                policy_path=approved_policy_path,
                releases=releases_after_w1,
                previous_paths=[],
                current_path=None,
                baseline_snapshot_path=None,
                output_dir=tmp_path / "err_out",
                dry_run=False,
                production_approval_var="true",
                auto_sequence=True,
                source_mode="cedya77",
                baseline_csv_path=csv_path,
                asset_fetcher=lambda u: assets_map[u],
                cedya77_acquirer=_failing_acquirer,
            )
            self.assertEqual(err_rep["sourceAvailability"], "unavailable")
            self.assertEqual(err_rep["snapshotComparison"], "skipped_upstream_error")
            self.assertEqual(err_rep["publicationOutcome"], "failed")
            self.assertFalse(err_rep["shouldPublish"])

    def test_policy_and_workflow_keep_production_gate_closed_with_cedya77_config(self):
        policy = json.loads(POLICY_FILE.read_text(encoding="utf-8"))
        self.assertFalse(policy["productionPublishingEnabled"])
        self.assertEqual(policy["provenanceAudit"]["status"], "blocked")
        self.assertEqual(policy["provenanceAudit"]["sourceId"], "cedya77/anime-offline-database")
        self.assertFalse(policy["provenanceAudit"]["redistributionRightsVerified"])
        self.assertFalse(policy["provenanceAudit"]["attributionRequirementsVerified"])
        self.assertEqual(policy["sourceSnapshot"]["sourceType"], "cedya77")

        wf = WORKFLOW_FILE.read_text(encoding="utf-8")
        self.assertIn("--source-mode", wf)
        self.assertIn("--baseline-csv", wf)
        self.assertIn("--cedya77-cache-dir", wf)
        self.assertIn("source_mode:", wf)


if __name__ == "__main__":
    unittest.main()
