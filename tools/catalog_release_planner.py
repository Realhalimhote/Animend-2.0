#!/usr/bin/env python3
"""
Weekly schedule planner, licensing/provenance gate, and cross-run state recovery
for AniMend's incremental catalogue publisher.
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

import catalog_publisher as pub
import cedya77_source as cedya77


DEFAULT_MAX_BASE_SNAPSHOTS = 4


def _is_non_blank_str(val: Any) -> bool:
    return isinstance(val, str) and bool(val.strip())


def is_synthetic_snapshot_path(path: Optional[Path]) -> bool:
    if path is None:
        return False
    posix = path.as_posix().lower()
    if "/fixtures/" in posix or posix.startswith("tools/fixtures/") or posix.startswith("fixtures/"):
        return True
    name = path.name.lower()
    return bool(re.match(r"^snapshot_seq\d+\.json$", name))


def snapshot_contains_synthetic_records(snapshot: Dict[str, Any]) -> bool:
    for entry in snapshot.get("entriesById", {}).values():
        src = (entry.get("metadataSource") or "").strip().lower()
        if src in pub.SYNTHETIC_METADATA_SOURCES:
            return True
    for rel in snapshot.get("relationsByKey", {}).values():
        src = (rel.get("metadataSource") or "").strip().lower()
        if src in pub.SYNTHETIC_METADATA_SOURCES:
            return True
    return False


def _fail_closed_policy(reason: str) -> Dict[str, Any]:
    return {
        "schemaVersion": 1,
        "productionPublishingEnabled": False,
        "provenanceAudit": {
            "status": "blocked",
            "sourceId": None,
            "sourceName": None,
            "licenseId": None,
            "redistributionRightsVerified": False,
            "attributionRequirementsVerified": False,
            "provenanceVerified": False,
            "noticeUpdated": False,
            "blockedReason": reason,
            "approvedAt": None,
            "approvedBy": None,
        },
        "sourceSnapshot": {
            "sourceType": "snapshot",
            "snapshotPath": None,
            "baselineSnapshotPath": None,
            "baselineCsvPath": str(cedya77.DEFAULT_BASELINE_CSV_PATH),
            "maxSupportedBaseSnapshots": DEFAULT_MAX_BASE_SNAPSHOTS,
        },
    }


def load_source_policy(policy_path: Optional[Path]) -> Tuple[Dict[str, Any], Optional[str]]:
    if policy_path is None or not policy_path.is_file():
        msg = f"Catalogue source policy file missing ({policy_path}); failing closed."
        return _fail_closed_policy(msg), msg
    try:
        raw = json.loads(policy_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        msg = f"Malformed catalogue source policy '{policy_path}': {exc}; failing closed."
        return _fail_closed_policy(msg), msg
    if not isinstance(raw, dict):
        msg = f"Catalogue source policy '{policy_path}' root must be a JSON object."
        return _fail_closed_policy(msg), msg
    return raw, None


def evaluate_provenance_gate(
    policy: Dict[str, Any],
    channel: str,
    trigger_type: str,
    current_snapshot_path: Optional[Path] = None,
    current_snapshot_data: Optional[Dict[str, Any]] = None,
    production_approval_var: str = "",
    manual_confirm_phrase: str = "",
    dry_run: bool = True,
) -> Dict[str, Any]:
    audit = policy.get("provenanceAudit") if isinstance(policy.get("provenanceAudit"), dict) else {}
    policy_enabled = policy.get("productionPublishingEnabled") is True
    audit_status = str(audit.get("status") or "blocked").strip().lower()
    rights_ok = audit.get("redistributionRightsVerified") is True
    attrib_ok = audit.get("attributionRequirementsVerified") is True
    prov_ok = audit.get("provenanceVerified") is True
    notice_ok = audit.get("noticeUpdated") is True
    metadata_complete = all(
        _is_non_blank_str(audit.get(k))
        for k in ("sourceId", "sourceName", "licenseId", "approvedAt", "approvedBy")
    )

    is_synthetic = is_synthetic_snapshot_path(current_snapshot_path) or (
        current_snapshot_data is not None and snapshot_contains_synthetic_records(current_snapshot_data)
    )

    blockers: List[str] = []
    if not policy_enabled:
        blockers.append("productionPublishingEnabled is false in source policy")
    if audit_status != "approved":
        custom_reason = str(audit.get("blockedReason") or "").strip()
        blockers.append(custom_reason or f"provenanceAudit.status is '{audit_status}'")
    if not rights_ok:
        blockers.append("redistributionRightsVerified is false")
    if not attrib_ok:
        blockers.append("attributionRequirementsVerified is false")
    if not prov_ok:
        blockers.append("provenanceVerified is false")
    if not notice_ok:
        blockers.append("noticeUpdated is false")
    if not metadata_complete:
        blockers.append("provenanceAudit approval metadata (sourceId/sourceName/licenseId/approvedAt/approvedBy) is incomplete")

    provenance_gate_cleared = len(blockers) == 0

    activation_blockers: List[str] = []
    if is_synthetic:
        activation_blockers.append("synthetic fixtures/records cannot be used for production catalogue updates")
    if str(production_approval_var or "").strip().lower() != "true":
        activation_blockers.append("CATALOG_PRODUCTION_PUBLISHING_APPROVED is not set to 'true'")
    if trigger_type == "manual" and channel == "production" and not dry_run:
        if str(manual_confirm_phrase or "").strip() != pub.PRODUCTION_CONFIRM_PHRASE:
            activation_blockers.append(
                f"confirm_production_publish does not match '{pub.PRODUCTION_CONFIRM_PHRASE}'"
            )

    explicit_activation_granted = len(activation_blockers) == 0
    all_blockers = blockers + activation_blockers

    if channel == "test" and trigger_type == "manual":
        # Manual prerelease testing is allowed cleanly while production gate status stays reported accurately.
        return {
            "provenanceStatus": "approved" if provenance_gate_cleared else "blocked",
            "provenanceReason": (
                f"Approved source '{audit.get('sourceId')}'."
                if provenance_gate_cleared
                else "; ".join(blockers)
            ),
            "provenanceGateCleared": provenance_gate_cleared,
            "explicitActivationGranted": False,
            "sourceIsSynthetic": is_synthetic,
            "allowedToPublishLive": not dry_run,
            "liveBlockReason": None if not dry_run else "Dry-run mode is enabled.",
        }

    # Production channel (manual or scheduled)
    allowed_live = (not dry_run) and provenance_gate_cleared and explicit_activation_granted
    live_reason: Optional[str] = None
    if all_blockers:
        live_reason = "; ".join(all_blockers)
    elif dry_run:
        live_reason = "Dry-run mode is enabled."

    return {
        "provenanceStatus": "approved" if provenance_gate_cleared else "blocked",
        "provenanceReason": (
            f"Approved source '{audit.get('sourceId')}' ({audit.get('licenseId')})."
            if provenance_gate_cleared
            else "; ".join(blockers)
        ),
        "provenanceGateCleared": provenance_gate_cleared,
        "explicitActivationGranted": explicit_activation_granted,
        "sourceIsSynthetic": is_synthetic,
        "allowedToPublishLive": allowed_live,
        "liveBlockReason": live_reason,
    }


def _find_asset(release: Dict[str, Any], name: str) -> Optional[Dict[str, Any]]:
    for asset in release.get("assets") or []:
        if isinstance(asset, dict) and str(asset.get("name") or "").strip() == name:
            return asset
    return None


def _parse_sha256_sidecar(text: str) -> Optional[str]:
    token = text.strip().split()[0] if text.strip() else ""
    if pub.SHA256_RE.match(token):
        return token.lower()
    return None


def _extract_tag_sequence(tag: str) -> int:
    m = re.search(r"seq-(\d+)$", tag)
    return int(m.group(1)) if m else 0


def recover_previous_state_from_releases(
    releases: Sequence[Dict[str, Any]],
    channel: str,
    asset_fetcher: Optional[Callable[[str], bytes]] = None,
    max_base_snapshots: int = DEFAULT_MAX_BASE_SNAPSHOTS,
    fallback_baseline_path: Optional[Path] = None,
    write_dir: Optional[Path] = None,
) -> Dict[str, Any]:
    matching: List[Tuple[int, Dict[str, Any], Optional[Dict[str, Any]]]] = []
    for rel in releases:
        if not isinstance(rel, dict) or rel.get("draft"):
            continue
        tag = str(rel.get("tag_name") or "").strip()
        is_rel_test = bool(rel.get("prerelease")) or pub.is_test_or_prerelease_tag(tag)
        if channel == "production" and is_rel_test:
            continue
        if channel == "test" and not is_rel_test:
            continue
        manifest_asset = _find_asset(rel, pub.MANIFEST_ASSET_NAME)
        if manifest_asset is None:
            continue

        manifest_data: Optional[Dict[str, Any]] = None
        seq = _extract_tag_sequence(tag)
        if asset_fetcher is not None and manifest_asset.get("browser_download_url"):
            try:
                m_bytes = asset_fetcher(str(manifest_asset["browser_download_url"]))
                manifest_data = json.loads(m_bytes.decode("utf-8"))
                seq = int(manifest_data.get("latestCatalogSequence") or seq)
            except Exception as exc:
                return {
                    "status": "corrupted",
                    "highestPublishedSequence": seq,
                    "latestReleaseTag": tag,
                    "latestSnapshot": None,
                    "baseSnapshots": [],
                    "recoveredSequences": [],
                    "recoveredPaths": [],
                    "error": f"Failed to read manifest from release '{tag}': {exc}",
                }
        matching.append((seq, rel, manifest_data))

    matching.sort(key=lambda item: item[0], reverse=True)

    if not matching:
        if fallback_baseline_path is not None and fallback_baseline_path.is_file():
            try:
                baseline_snap = pub.load_snapshot(fallback_baseline_path)
            except pub.CatalogPublisherError as exc:
                return {
                    "status": "corrupted",
                    "highestPublishedSequence": 0,
                    "latestReleaseTag": None,
                    "latestSnapshot": None,
                    "baseSnapshots": [],
                    "recoveredSequences": [],
                    "recoveredPaths": [],
                    "error": f"Configured baseline snapshot '{fallback_baseline_path}' is invalid: {exc}",
                }
            written: List[str] = []
            if write_dir is not None:
                write_dir.mkdir(parents=True, exist_ok=True)
                p = write_dir / f"recovered_seq_{baseline_snap['catalogSequence']}.json"
                p.write_bytes(pub.serialize_snapshot_bytes(baseline_snap))
                written.append(str(p))
            return {
                "status": "recovered_from_baseline",
                "highestPublishedSequence": 0,
                "latestReleaseTag": None,
                "latestSnapshot": baseline_snap,
                "baseSnapshots": [baseline_snap],
                "recoveredSequences": [baseline_snap["catalogSequence"]],
                "recoveredPaths": written,
                "error": None,
            }
        return {
            "status": "missing",
            "highestPublishedSequence": 0,
            "latestReleaseTag": None,
            "latestSnapshot": None,
            "baseSnapshots": [],
            "recoveredSequences": [],
            "recoveredPaths": [],
            "error": "No previous catalogue release or baseline snapshot available.",
        }

    highest_seq, latest_rel, latest_manifest = matching[0]
    latest_tag = str(latest_rel.get("tag_name") or "").strip()

    base_snapshots: List[Dict[str, Any]] = []
    seen_seqs = set()

    for idx, (seq, rel, manifest_data) in enumerate(matching[: max(1, max_base_snapshots)]):
        tag = str(rel.get("tag_name") or "").strip()
        snap_asset = _find_asset(rel, pub.SNAPSHOT_STATE_ASSET_NAME)
        if snap_asset is None or not snap_asset.get("browser_download_url"):
            if idx == 0:
                return {
                    "status": "corrupted",
                    "highestPublishedSequence": highest_seq,
                    "latestReleaseTag": latest_tag,
                    "latestSnapshot": None,
                    "baseSnapshots": [],
                    "recoveredSequences": [],
                    "recoveredPaths": [],
                    "error": f"Latest {channel} release '{tag}' is missing required snapshot asset '{pub.SNAPSHOT_STATE_ASSET_NAME}'.",
                }
            continue
        if asset_fetcher is None:
            return {
                "status": "corrupted",
                "highestPublishedSequence": highest_seq,
                "latestReleaseTag": latest_tag,
                "latestSnapshot": None,
                "baseSnapshots": [],
                "recoveredSequences": [],
                "recoveredPaths": [],
                "error": "Asset fetcher is unavailable to download published snapshot asset.",
            }
        try:
            snap_bytes = asset_fetcher(str(snap_asset["browser_download_url"]))
            sha_asset = _find_asset(rel, pub.SNAPSHOT_STATE_SHA256_ASSET_NAME)
            if sha_asset is not None and sha_asset.get("browser_download_url"):
                sha_bytes = asset_fetcher(str(sha_asset["browser_download_url"]))
                expected_sha = _parse_sha256_sidecar(sha_bytes.decode("utf-8"))
                actual_sha = pub.sha256_hex_bytes(snap_bytes)
                if not expected_sha or expected_sha != actual_sha:
                    raise pub.CatalogPublisherError(
                        f"Snapshot SHA-256 mismatch on release '{tag}': expected={expected_sha}, actual={actual_sha}."
                    )
            snap_raw = json.loads(snap_bytes.decode("utf-8"))
            snap = pub.parse_snapshot_dict(snap_raw, label=f"{tag}/{pub.SNAPSHOT_STATE_ASSET_NAME}")
            expected_seq = int((manifest_data or {}).get("latestCatalogSequence") or seq)
            if expected_seq > 0 and snap["catalogSequence"] != expected_seq:
                raise pub.CatalogPublisherError(
                    f"Recovered snapshot sequence ({snap['catalogSequence']}) != manifest sequence ({expected_seq}) on '{tag}'."
                )
            if snap["catalogSequence"] not in seen_seqs:
                seen_seqs.add(snap["catalogSequence"])
                base_snapshots.append(snap)
        except Exception as exc:
            if idx == 0:
                return {
                    "status": "corrupted",
                    "highestPublishedSequence": highest_seq,
                    "latestReleaseTag": latest_tag,
                    "latestSnapshot": None,
                    "baseSnapshots": [],
                    "recoveredSequences": [],
                    "recoveredPaths": [],
                    "error": f"Failed to recover snapshot state from '{tag}': {exc}",
                }

    # Include fallback baseline snapshot (usually seq 1) if not already covered and room remains
    if (
        fallback_baseline_path is not None
        and fallback_baseline_path.is_file()
        and len(base_snapshots) < max(1, max_base_snapshots)
    ):
        try:
            baseline_snap = pub.load_snapshot(fallback_baseline_path)
            if baseline_snap["catalogSequence"] < highest_seq and baseline_snap["catalogSequence"] not in seen_seqs:
                seen_seqs.add(baseline_snap["catalogSequence"])
                base_snapshots.append(baseline_snap)
        except pub.CatalogPublisherError:
            pass

    base_snapshots.sort(key=lambda s: s["catalogSequence"])
    latest_snap = base_snapshots[-1] if base_snapshots else None

    written_paths: List[str] = []
    if write_dir is not None:
        write_dir.mkdir(parents=True, exist_ok=True)
        for snap in base_snapshots:
            p = write_dir / f"recovered_seq_{snap['catalogSequence']}.json"
            p.write_bytes(pub.serialize_snapshot_bytes(snap))
            written_paths.append(str(p))

    return {
        "status": "recovered_from_release",
        "highestPublishedSequence": highest_seq,
        "latestReleaseTag": latest_tag,
        "latestSnapshot": latest_snap,
        "baseSnapshots": base_snapshots,
        "recoveredSequences": [s["catalogSequence"] for s in base_snapshots],
        "recoveredPaths": written_paths,
        "error": None,
    }


def run_publisher_plan(
    trigger_type: str,
    policy_path: Optional[Path],
    releases: Sequence[Dict[str, Any]],
    previous_paths: Sequence[Path],
    current_path: Optional[Path],
    baseline_snapshot_path: Optional[Path],
    output_dir: Path,
    package_id_prefix: str = "catalog-delta",
    package_version: int = 1,
    min_app_version_code: int = 3,
    max_app_version_code: Optional[int] = None,
    release_channel: str = "production",
    release_tag: Optional[str] = None,
    owner: str = "Realhalimhote",
    repository: str = "Animend-2.0",
    download_base_url: Optional[str] = None,
    notes: str = "Automated incremental catalogue update.",
    published_at: Optional[str] = None,
    dry_run: bool = True,
    production_approval_var: str = "",
    manual_confirm_phrase: str = "",
    allow_empty_diff: bool = False,
    auto_sequence: bool = False,
    write_snapshot_state: bool = True,
    asset_fetcher: Optional[Callable[[str], bytes]] = None,
    source_mode: str = "snapshot",
    baseline_csv_path: Optional[Path] = None,
    cedya77_cache_dir: Optional[Path] = None,
    cedya77_acquirer: Optional[Callable[..., Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    effective_channel = "production" if trigger_type == "scheduled" else release_channel
    policy, policy_err = load_source_policy(policy_path)
    src_cfg = policy.get("sourceSnapshot") if isinstance(policy.get("sourceSnapshot"), dict) else {}

    resolved_current_path = current_path
    if resolved_current_path is None and _is_non_blank_str(src_cfg.get("snapshotPath")):
        resolved_current_path = Path(str(src_cfg["snapshotPath"]).strip())

    resolved_baseline_path = baseline_snapshot_path
    if resolved_baseline_path is None and _is_non_blank_str(src_cfg.get("baselineSnapshotPath")):
        resolved_baseline_path = Path(str(src_cfg["baselineSnapshotPath"]).strip())

    resolved_csv_path = baseline_csv_path
    if resolved_csv_path is None and _is_non_blank_str(src_cfg.get("baselineCsvPath")):
        resolved_csv_path = Path(str(src_cfg["baselineCsvPath"]).strip())

    cfg_source_type = str(src_cfg.get("sourceType") or "").strip().lower()
    if source_mode == "auto":
        if resolved_current_path is not None:
            resolved_source_mode = "snapshot"
        elif cfg_source_type == "cedya77":
            resolved_source_mode = "cedya77"
        else:
            resolved_source_mode = "snapshot"
    else:
        resolved_source_mode = source_mode

    max_bases = src_cfg.get("maxSupportedBaseSnapshots", DEFAULT_MAX_BASE_SNAPSHOTS)
    if isinstance(max_bases, bool) or not isinstance(max_bases, int) or max_bases < 1:
        max_bases = DEFAULT_MAX_BASE_SNAPSHOTS

    # Load explicit snapshot if in snapshot mode
    current_snap: Optional[Dict[str, Any]] = None
    source_availability = "missing"
    source_error: Optional[str] = None
    if resolved_source_mode == "snapshot":
        if resolved_current_path is not None:
            if resolved_current_path.is_file():
                try:
                    current_snap = pub.load_snapshot(
                        resolved_current_path,
                        allow_missing_sequence=auto_sequence,
                    )
                    source_availability = "available"
                except pub.CatalogPublisherError as exc:
                    source_availability = "invalid"
                    source_error = str(exc)
            else:
                source_availability = "missing"
                source_error = f"Configured source snapshot file not found: {resolved_current_path}"
        else:
            source_error = "No catalogue source snapshot path is configured."

    prelim_gate = evaluate_provenance_gate(
        policy=policy,
        channel=effective_channel,
        trigger_type=trigger_type,
        current_snapshot_path=resolved_current_path,
        current_snapshot_data=current_snap,
        production_approval_var=production_approval_var,
        manual_confirm_phrase=manual_confirm_phrase,
        dry_run=dry_run,
    )

    # Scheduled runs default to dry-run whenever the production gate or explicit approval is closed.
    effective_dry_run = dry_run
    if trigger_type == "scheduled":
        effective_dry_run = not (
            prelim_gate["provenanceGateCleared"] and prelim_gate["explicitActivationGranted"]
        )

    gate = evaluate_provenance_gate(
        policy=policy,
        channel=effective_channel,
        trigger_type=trigger_type,
        current_snapshot_path=resolved_current_path,
        current_snapshot_data=current_snap,
        production_approval_var=production_approval_var,
        manual_confirm_phrase=manual_confirm_phrase,
        dry_run=effective_dry_run,
    )

    report: Dict[str, Any] = {
        "triggerType": trigger_type,
        "releaseChannel": effective_channel,
        "sourceMode": resolved_source_mode,
        "dryRun": effective_dry_run,
        "sourceAvailability": source_availability,
        "sourcePath": (
            str(resolved_current_path)
            if resolved_current_path is not None
            else (cedya77.CEDYA77_EXPECTED_REPOSITORY if resolved_source_mode == "cedya77" else None)
        ),
        "sourceIsSynthetic": gate["sourceIsSynthetic"],
        "provenanceStatus": gate["provenanceStatus"],
        "provenanceReason": policy_err or gate["provenanceReason"],
        "provenanceGateCleared": gate["provenanceGateCleared"],
        "explicitActivationGranted": gate["explicitActivationGranted"],
        "previousStateStatus": "missing",
        "previousSequence": None,
        "previousReleaseTag": None,
        "targetSequence": None,
        "releaseTag": None,
        "snapshotComparison": "skipped_missing_source",
        "changesDetected": False,
        "operationCounts": None,
        "deltaValidationStatus": "skipped",
        "shouldPublish": False,
        "publicationOutcome": "blocked" if not gate["provenanceGateCleared"] else "skipped",
        "outcomeReason": "",
        "manifestSha256": None,
        "packages": [],
        "upstreamSource": None,
        "reconciliationReport": None,
    }

    if resolved_source_mode == "snapshot" and (source_availability != "available" or current_snap is None):
        if effective_channel == "production" and not gate["provenanceGateCleared"]:
            report["publicationOutcome"] = "blocked"
            report["outcomeReason"] = f"Provenance/licensing gate closed ({report['provenanceReason']}); {source_error}"
        elif source_availability == "invalid":
            report["snapshotComparison"] = "invalid_snapshot"
            report["publicationOutcome"] = "failed"
            report["outcomeReason"] = source_error or "Invalid current snapshot."
        else:
            report["publicationOutcome"] = "blocked" if not gate["provenanceGateCleared"] else "skipped"
            report["outcomeReason"] = source_error or "No source snapshot available."
        return report

    # Resolve previous snapshot(s) before cedya77 acquisition so upstream digest checks can short-circuit cleanly
    prev_snaps: List[Dict[str, Any]] = []
    highest_existing_seq = 0
    if previous_paths:
        try:
            prev_snaps = [pub.load_snapshot(p) for p in previous_paths]
            prev_snaps.sort(key=lambda s: s["catalogSequence"])
            report["previousStateStatus"] = "manual_input"
            report["previousSequence"] = prev_snaps[-1]["catalogSequence"]
        except pub.CatalogPublisherError as exc:
            report["previousStateStatus"] = "corrupted"
            report["snapshotComparison"] = "invalid_snapshot"
            report["publicationOutcome"] = "failed"
            report["outcomeReason"] = str(exc)
            return report
    else:
        recovered = recover_previous_state_from_releases(
            releases=releases,
            channel=effective_channel,
            asset_fetcher=asset_fetcher,
            max_base_snapshots=max_bases,
            fallback_baseline_path=resolved_baseline_path,
        )
        report["previousStateStatus"] = recovered["status"]
        report["previousReleaseTag"] = recovered["latestReleaseTag"]
        highest_existing_seq = recovered["highestPublishedSequence"]
        if recovered["status"] == "corrupted":
            report["snapshotComparison"] = "skipped_missing_baseline"
            report["publicationOutcome"] = "failed"
            report["outcomeReason"] = recovered["error"] or "Failed to recover previous snapshot state."
            return report
        if recovered["latestSnapshot"] is not None:
            prev_snaps = recovered["baseSnapshots"]
            report["previousSequence"] = recovered["latestSnapshot"]["catalogSequence"]
        elif resolved_source_mode == "snapshot":
            report["snapshotComparison"] = "skipped_missing_baseline"
            if not gate["provenanceGateCleared"]:
                report["publicationOutcome"] = "blocked"
                report["outcomeReason"] = (
                    f"Provenance gate closed ({report['provenanceReason']}); no previous release or baseline snapshot available."
                )
            else:
                report["publicationOutcome"] = "skipped"
                report["outcomeReason"] = recovered["error"] or "No previous release or baseline snapshot available."
            return report

    if resolved_source_mode == "cedya77" and current_snap is None:
        cedya_cfg = src_cfg.get("cedya77") if isinstance(src_cfg.get("cedya77"), dict) else {}
        rel_api_url = str(cedya_cfg.get("releaseApiUrl") or cedya77.CEDYA77_RELEASES_API_URL).strip()
        asset_name = str(cedya_cfg.get("assetName") or cedya77.CEDYA77_ASSET_NAME).strip()
        cache_dir = cedya77_cache_dir or (output_dir / "_cedya77_cache")
        jsonl_dest = cache_dir / asset_name

        known_prev_sha: Optional[str] = None
        if prev_snaps:
            prev_src_meta = prev_snaps[-1].get("sourceMetadata")
            if isinstance(prev_src_meta, dict) and _is_non_blank_str(prev_src_meta.get("upstreamAssetSha256")):
                known_prev_sha = str(prev_src_meta["upstreamAssetSha256"]).strip().lower()

        acquirer_fn = cedya77_acquirer or cedya77.acquire_cedya77_jsonl
        try:
            acq = acquirer_fn(
                dest_path=jsonl_dest,
                release_api_url=rel_api_url,
                asset_name=asset_name,
                known_previous_sha256=known_prev_sha,
            )
        except pub.CatalogPublisherError as exc:
            report["sourceAvailability"] = "unavailable"
            report["snapshotComparison"] = "skipped_upstream_error"
            report["shouldPublish"] = False
            report["publicationOutcome"] = "failed"
            report["outcomeReason"] = f"Upstream cedya77 acquisition/validation failed cleanly without altering baseline: {exc}"
            return report

        report["sourceAvailability"] = "available"
        rel_meta = acq.get("releaseMetadata") or {}
        if acq.get("status") == "unchanged_remote" and prev_snaps:
            report["upstreamSource"] = {
                "repository": cedya77.CEDYA77_EXPECTED_REPOSITORY,
                "releaseTag": rel_meta.get("releaseTag"),
                "publishedAt": rel_meta.get("publishedAt"),
                "assetSha256": acq.get("fileSha256"),
                "downloaded": False,
                "skippedReason": "upstream_digest_unchanged",
            }
            report["snapshotComparison"] = "no_changes"
            report["changesDetected"] = False
            report["deltaValidationStatus"] = "skipped"
            report["shouldPublish"] = False
            if effective_channel == "production" and not gate["provenanceGateCleared"] and trigger_type == "scheduled":
                report["publicationOutcome"] = "blocked"
                report["outcomeReason"] = (
                    f"Upstream cedya77 asset digest unchanged ({acq.get('fileSha256')}) vs seq {prev_snaps[-1]['catalogSequence']}; "
                    f"production publishing is also blocked ({report['provenanceReason']})."
                )
            else:
                report["publicationOutcome"] = "skipped"
                report["outcomeReason"] = (
                    f"Upstream cedya77 asset digest unchanged ({acq.get('fileSha256')}) vs seq {prev_snaps[-1]['catalogSequence']}; "
                    "skipped full download and delta generation."
                )
            return report

        parsed_up = acq.get("parsedUpstream")
        if parsed_up is None:
            parsed_up = cedya77.parse_cedya77_jsonl(Path(acq["path"]), strict_entries=True)

        report["upstreamSource"] = {
            "repository": cedya77.CEDYA77_EXPECTED_REPOSITORY,
            "revision": parsed_up["revision"],
            "lastUpdate": parsed_up["metadata"]["lastUpdate"],
            "assetSha256": rel_meta.get("assetSha256") or parsed_up["fileSha256"],
            "downloaded": bool(acq.get("downloaded", True)),
            "totalRecords": parsed_up["totalEntries"],
            "validSchemaRecords": parsed_up["validSchemaEntries"],
            "noMalIdRecords": parsed_up["noMalIdCount"],
            "multiMalIdRecords": len(parsed_up["multiMalRecords"]),
            "duplicateMalIdRecords": len(parsed_up["duplicateMalRecords"]),
            "excludedTotal": parsed_up["excludedTotal"],
            "eligibleCount": len(parsed_up["eligibleEntriesById"]),
        }

        if prev_snaps:
            seen_prev_seqs = {s["catalogSequence"] for s in prev_snaps}
            if (
                resolved_csv_path is not None
                and resolved_csv_path.is_file()
                and 1 not in seen_prev_seqs
                and highest_existing_seq >= 2
                and len(prev_snaps) < max_bases
            ):
                csv_base = cedya77.load_csv_baseline_entries(resolved_csv_path, metadata_updated_at_ms=0)
                prev_snaps = [
                    {
                        "catalogSequence": 1,
                        "entriesById": csv_base["entriesById"],
                        "relationsByKey": {},
                    },
                    *prev_snaps,
                ]
            current_snap = cedya77.build_weekly_snapshot_from_cedya77(
                previous_snapshot=prev_snaps[-1],
                parsed_upstream=parsed_up,
                release_metadata=rel_meta,
            )
            current_snap["catalogSequence"] = prev_snaps[-1]["catalogSequence"] + 1
        elif resolved_csv_path is not None and resolved_csv_path.is_file():
            csv_base = cedya77.load_csv_baseline_entries(resolved_csv_path, metadata_updated_at_ms=0)
            csv_seq1 = {
                "catalogSequence": 1,
                "entriesById": csv_base["entriesById"],
                "relationsByKey": {},
            }
            recon = cedya77.reconcile_csv_and_cedya77(
                csv_path=resolved_csv_path,
                jsonl_path=Path(acq["path"]),
                target_sequence=2,
            )
            prev_snaps = [csv_seq1]
            current_snap = recon["snapshot"]
            current_snap["sourceMetadata"]["upstreamAssetSha256"] = rel_meta.get("assetSha256") or parsed_up["fileSha256"]
            report["previousStateStatus"] = "reconciled_csv_baseline"
            report["previousSequence"] = 1
            report["reconciliationReport"] = recon["report"]
        else:
            report["snapshotComparison"] = "skipped_missing_baseline"
            report["publicationOutcome"] = "blocked" if not gate["provenanceGateCleared"] else "skipped"
            report["outcomeReason"] = (
                f"Provenance gate closed ({report['provenanceReason']}); no previous release or CSV baseline snapshot available."
                if not gate["provenanceGateCleared"]
                else "No previous release, baseline snapshot, or bundled CSV baseline available."
            )
            return report

    assert current_snap is not None
    latest_prev = prev_snaps[-1]

    # Check highest existing sequence across releases in this channel cleanly
    for rel in releases:
        if not isinstance(rel, dict) or rel.get("draft"):
            continue
        tag = str(rel.get("tag_name") or "").strip()
        is_rel_test = bool(rel.get("prerelease")) or pub.is_test_or_prerelease_tag(tag)
        if effective_channel == "production" and is_rel_test:
            continue
        if effective_channel == "test" and not is_rel_test:
            continue
        if _find_asset(rel, pub.MANIFEST_ASSET_NAME) is not None:
            highest_existing_seq = max(highest_existing_seq, _extract_tag_sequence(tag))

    # Semantic snapshot comparison
    changes_detected, latest_ops = pub.has_meaningful_changes(latest_prev, current_snap)
    report["changesDetected"] = changes_detected
    report["operationCounts"] = {
        "inserts": len(latest_ops["inserts"]),
        "patches": len(latest_ops["patches"]),
        "deactivations": len(latest_ops["deactivations"]),
        "relations": len(latest_ops["relations"]),
    }

    if not changes_detected and not allow_empty_diff:
        report["snapshotComparison"] = "no_changes"
        report["deltaValidationStatus"] = "skipped"
        report["shouldPublish"] = False
        if effective_channel == "production" and not gate["provenanceGateCleared"] and trigger_type == "scheduled":
            report["publicationOutcome"] = "blocked"
            report["outcomeReason"] = (
                f"No meaningful changes vs seq {latest_prev['catalogSequence']}; production publishing is also blocked ({report['provenanceReason']})."
            )
        else:
            report["publicationOutcome"] = "skipped"
            report["outcomeReason"] = (
                f"Unchanged snapshot relative to sequence {latest_prev['catalogSequence']} (no meaningful anime or relation changes detected)."
            )
        return report

    report["snapshotComparison"] = "changes_detected"

    # Resolve target sequence
    min_next_seq = max(latest_prev["catalogSequence"], highest_existing_seq) + 1
    if auto_sequence and current_snap["catalogSequence"] < min_next_seq:
        resolved_target_seq = min_next_seq
    else:
        resolved_target_seq = current_snap["catalogSequence"]

    target_snap = dict(current_snap, catalogSequence=resolved_target_seq)
    report["targetSequence"] = resolved_target_seq

    try:
        bundle = pub.generate_release_bundle_from_snapshots(
            previous_snaps=prev_snaps,
            current_snap=target_snap,
            output_dir=output_dir,
            package_id_prefix=package_id_prefix,
            package_version=package_version,
            min_app_version_code=min_app_version_code,
            max_app_version_code=max_app_version_code,
            release_channel=effective_channel,
            release_tag=release_tag,
            owner=owner,
            repository=repository,
            download_base_url=download_base_url,
            notes=notes,
            published_at=published_at,
            allow_empty_diff=allow_empty_diff,
            write_snapshot_state=write_snapshot_state,
        )
        manifest = bundle["manifest"]
        report["releaseTag"] = bundle["releaseTag"]
        report["manifestSha256"] = bundle["manifestSha256"]
        report["packages"] = manifest["packages"]

        # Check release tag uniqueness & monotonic sequence against existing releases
        pub.check_existing_releases(
            releases=releases,
            target_tag=bundle["releaseTag"],
            target_sequence=resolved_target_seq,
            channel=effective_channel,
        )
        report["deltaValidationStatus"] = "passed"
    except pub.CatalogPublisherError as exc:
        report["deltaValidationStatus"] = "failed"
        report["shouldPublish"] = False
        report["publicationOutcome"] = "failed"
        report["outcomeReason"] = str(exc)
        return report

    if gate["allowedToPublishLive"]:
        report["shouldPublish"] = True
        report["publicationOutcome"] = "ready"
        report["outcomeReason"] = (
            f"All validation and approval gates passed; ready to publish '{report['releaseTag']}' (seq {resolved_target_seq})."
        )
    elif effective_channel == "production" and (
        not gate["provenanceGateCleared"] or not gate["explicitActivationGranted"]
    ):
        report["shouldPublish"] = False
        report["publicationOutcome"] = "blocked"
        report["outcomeReason"] = (
            f"Delta package validated in dry-run mode, but live production publication is blocked: "
            f"{gate['liveBlockReason']}."
        )
    else:
        report["shouldPublish"] = False
        report["publicationOutcome"] = "skipped"
        report["outcomeReason"] = "Dry-run mode enabled; delta assets generated and validated without publishing a GitHub Release."

    return report


def render_markdown_summary(report: Dict[str, Any]) -> str:
    counts = report.get("operationCounts")
    counts_str = (
        f"inserts={counts['inserts']}, patches={counts['patches']}, "
        f"deactivations={counts['deactivations']}, relations={counts['relations']}"
        if isinstance(counts, dict)
        else "n/a"
    )
    lines = [
        "### AniMend Catalogue Publisher Report",
        f"- **Trigger Type:** `{report.get('triggerType')}`",
        f"- **Channel / Effective Dry Run:** `{report.get('releaseChannel')}` (dry_run=`{str(report.get('dryRun')).lower()}`)",
        f"- **Source Availability:** `{report.get('sourceAvailability')}` ({report.get('sourcePath') or 'none configured'})",
        f"- **Provenance & Licensing Gate:** `{report.get('provenanceStatus')}` — {report.get('provenanceReason')}",
        f"- **Previous State Recovery:** `{report.get('previousStateStatus')}` (seq=`{report.get('previousSequence') or 'none'}`, tag=`{report.get('previousReleaseTag') or 'none'}`)",
        f"- **Snapshot Comparison:** `{report.get('snapshotComparison')}`",
        f"- **Changes Detected:** `{str(report.get('changesDetected')).lower()}` ({counts_str})",
        f"- **Delta Generation & Validation:** `{report.get('deltaValidationStatus')}`",
        f"- **Publication Outcome:** `{report.get('publicationOutcome')}`",
        f"- **Outcome Reason:** {report.get('outcomeReason')}",
    ]
    if report.get("upstreamSource"):
        up = report["upstreamSource"]
        lines.append(
            f"- **Upstream Source (`{up.get('repository')}`):** rev=`{up.get('revision') or up.get('releaseTag')}`, "
            f"sha256=`{up.get('assetSha256') or 'n/a'}`, downloaded=`{up.get('downloaded')}`"
        )
    if report.get("reconciliationReport"):
        rr = report["reconciliationReport"]["reconciliation"]
        lines.append(
            f"- **Initial CSV Reconciliation:** matched=`{rr['matchedExistingCount']}`, "
            f"added=`{rr['newlyAddedEligibleCount']}`, excluded=`{rr['missingExcludedByScopeCount']}`, "
            f"finalTotal=`{rr['finalReconciledTotalCount']}`"
        )
    if report.get("upstreamSource"):
        up = report["upstreamSource"]
        lines.append(
            f"- **Upstream Source (`{up.get('repository')}`):** rev=`{up.get('revision') or up.get('releaseTag')}`, "
            f"sha256=`{up.get('assetSha256') or 'n/a'}`, downloaded=`{up.get('downloaded')}`"
        )
    if report.get("reconciliationReport"):
        rr = report["reconciliationReport"]["reconciliation"]
        lines.append(
            f"- **Initial CSV Reconciliation:** matched=`{rr['matchedExistingCount']}`, "
            f"added=`{rr['newlyAddedEligibleCount']}`, excluded=`{rr['missingExcludedByScopeCount']}`, "
            f"finalTotal=`{rr['finalReconciledTotalCount']}`"
        )
    if report.get("releaseTag"):
        lines.append(f"- **Target Release Tag / Sequence:** `{report.get('releaseTag')}` (seq `{report.get('targetSequence')}`)")
    if report.get("manifestSha256"):
        lines.append(f"- **Manifest SHA-256:** `{report.get('manifestSha256')}`")
    for pkg in report.get("packages") or []:
        lines.append(
            f"- **Package `{pkg['packageId']}` v{pkg['packageVersion']}:** "
            f"seq `{pkg['requiredBaseSequence']} -> {pkg['targetSequence']}`, "
            f"appVersionCode `{pkg['minAppVersionCode']}..{pkg.get('maxAppVersionCode') or '∞'}`, "
            f"`{pkg['sizeBytes']}` bytes, sha256 `{pkg['sha256']}`"
        )
    return "\n".join(lines) + "\n"
