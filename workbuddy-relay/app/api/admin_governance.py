from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Query
from fastapi.responses import HTMLResponse, Response

from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/governance")


@router.get("/report")
def governance_report(identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.governance.report()


@router.post("/cleanup")
def governance_cleanup(
    identity: AdminDep,
    services: ServicesDep,
    dryRun: bool = Query(default=True),
) -> dict[str, Any]:
    result = services.governance.cleanup(dryRun)
    if not dryRun:
        details = {
            item["dataset"]: item["deletedRows"] for item in result.get("datasets", [])
        }
        services.audit.record(
            identity, "governance.cleanup", "DATA_GOVERNANCE", "retention", details
        )
    return result


@router.get("/trends")
def governance_trends(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=14),
    horizonDays: int | None = Query(default=None),
) -> dict[str, Any]:
    return services.governance.trend(days, horizonDays)


@router.get("/export")
def governance_export(
    identity: AdminDep,
    services: ServicesDep,
    dataset: str = Query(default=""),
    from_date: str | None = Query(default=None, alias="from"),
    to_date: str | None = Query(default=None, alias="to"),
    limit: int | None = Query(default=None),
    format: str = Query(default="csv"),
) -> Response:
    count, content, safe_format = services.governance.export(
        dataset, from_date, to_date, limit, format
    )
    safe_dataset = "".join(ch if ch.isalnum() or ch in "_-" else "_" for ch in dataset)
    stamp = services.governance._now_local().strftime("%Y-%m-%dT%H-%M-%S")
    extension = "jsonl" if safe_format == "jsonl" else "csv"
    media_type = (
        "application/x-ndjson; charset=utf-8"
        if safe_format == "jsonl"
        else "text/csv; charset=utf-8"
    )
    services.audit.record(
        identity,
        "governance.export",
        "GOVERNANCE_EXPORT",
        dataset,
        {
            "dataset": dataset,
            "from": from_date,
            "to": to_date,
            "format": safe_format,
            "limit": limit,
            "exportedRows": count,
        },
    )
    return Response(
        content=content,
        media_type=media_type,
        headers={
            "Content-Disposition": (
                f'attachment; filename="governance-{safe_dataset}-{stamp}.{extension}"'
            )
        },
    )


@router.get("/snapshots")
def list_snapshots(
    identity: AdminDep,
    services: ServicesDep,
    limit: int | None = Query(default=None),
) -> list[dict[str, Any]]:
    return services.snapshots.list_snapshots(limit)


@router.post("/snapshots")
def create_snapshot(identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    snapshot = services.snapshots.create_snapshot("MANUAL")
    services.audit.record(
        identity,
        "governance.snapshot.create",
        "GOVERNANCE_SNAPSHOT",
        snapshot["id"],
        _snapshot_audit_details(snapshot),
    )
    return snapshot


@router.get("/snapshots/diff")
def diff_snapshots(
    identity: AdminDep,
    services: ServicesDep,
    from_id: str = Query(alias="from"),
    to_id: str = Query(alias="to"),
) -> dict[str, Any]:
    return services.snapshots.diff_snapshots(from_id, to_id)


@router.get("/snapshots/{snapshot_id}")
def get_snapshot(snapshot_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    snapshot = services.snapshots.get_snapshot(snapshot_id)
    snapshot["payload"] = services.snapshots.snapshot_payload(snapshot_id)
    return snapshot


@router.get("/snapshots/{snapshot_id}/visualize")
def visualize_snapshot(snapshot_id: str, identity: AdminDep, services: ServicesDep) -> HTMLResponse:
    html = services.snapshots.visualize(snapshot_id)
    return HTMLResponse(
        content=html,
        headers={
            "Content-Security-Policy": (
                "default-src 'none'; style-src 'unsafe-inline'; img-src data:"
            ),
            "X-Content-Type-Options": "nosniff",
        },
    )


@router.get("/snapshots/{snapshot_id}/download")
def download_snapshot(snapshot_id: str, identity: AdminDep, services: ServicesDep) -> Response:
    payload_json = services.snapshots.raw_payload_json(snapshot_id)
    return Response(
        content=payload_json.encode("utf-8"),
        media_type="application/json",
        headers={
            "Content-Disposition": f'attachment; filename="governance-snapshot-{snapshot_id}.json"'
        },
    )


@router.post("/snapshots/{snapshot_id}/archive")
def archive_snapshot(snapshot_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    snapshot = services.snapshots.archive_snapshot(snapshot_id)
    services.audit.record(
        identity,
        "governance.snapshot.archive",
        "GOVERNANCE_SNAPSHOT",
        snapshot["id"],
        _snapshot_audit_details(snapshot),
    )
    return snapshot


@router.get("/archive-objects")
def list_archive_objects(
    identity: AdminDep,
    services: ServicesDep,
    target: str | None = Query(default=None),
    verificationStatus: str | None = Query(default=None),
    restoreStatus: str | None = Query(default=None),
    lifecycleState: str | None = Query(default=None),
    snapshotId: str | None = Query(default=None),
    limit: int | None = Query(default=None),
) -> list[dict[str, Any]]:
    return services.snapshots.list_objects(
        target, verificationStatus, restoreStatus, lifecycleState, snapshotId, limit
    )


@router.get("/archive-objects/stats")
def archive_object_stats(identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.snapshots.object_stats()


@router.get("/archive-objects/lifecycle-policy")
def archive_lifecycle_policy(identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.snapshots.lifecycle_policy()


@router.post("/archive-objects/verify-batch")
def verify_archive_batch(
    identity: AdminDep,
    services: ServicesDep,
    limit: int | None = Query(default=None),
) -> list[dict[str, Any]]:
    results = services.snapshots.verify_batch(limit)
    healthy = sum(1 for item in results if item.get("status") == "VERIFIED")
    restore_healthy = sum(
        1 for item in results
        if item.get("restoreRequested") and item.get("restoreVerified")
    )
    services.audit.record(
        identity,
        "governance.archive_object.verify_batch",
        "GOVERNANCE_ARCHIVE_OBJECT",
        "batch",
        {
            "processed": len(results),
            "healthy": healthy,
            "failed": len(results) - healthy,
            "restoreHealthy": restore_healthy,
        },
    )
    return results


@router.get("/archive-objects/{object_id}")
def get_archive_object(object_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.snapshots.get_object(object_id)


@router.post("/archive-objects/{object_id}/verify")
def verify_archive_object(
    object_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    result = services.snapshots.verify_object(object_id, restore=False)
    services.audit.record(
        identity,
        "governance.archive_object.verify",
        "GOVERNANCE_ARCHIVE_OBJECT",
        object_id,
        _verification_details(result),
    )
    return result


@router.post("/archive-objects/{object_id}/restore-verify")
def restore_verify_archive_object(
    object_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    result = services.snapshots.verify_object(object_id, restore=True)
    services.audit.record(
        identity,
        "governance.archive_object.restore_verify",
        "GOVERNANCE_ARCHIVE_OBJECT",
        object_id,
        _verification_details(result),
    )
    return result


def _snapshot_audit_details(snapshot: dict[str, Any]) -> dict[str, Any]:
    return {
        "triggerType": snapshot.get("triggerType"),
        "datasetCount": snapshot.get("datasetCount"),
        "totalRows": snapshot.get("totalRows"),
        "eligibleRows": snapshot.get("eligibleRows"),
        "archiveStatus": snapshot.get("archiveStatus"),
        "archiveTarget": snapshot.get("archiveTarget"),
        "archiveLocation": snapshot.get("archiveLocation"),
        "archiveError": snapshot.get("archiveError"),
        "payloadHash": snapshot.get("payloadHash"),
        "payloadSizeBytes": snapshot.get("payloadSizeBytes"),
    }


def _verification_details(result: dict[str, Any]) -> dict[str, Any]:
    return {
        "snapshotId": result.get("snapshotId"),
        "target": result.get("target"),
        "status": result.get("status"),
        "previousStatus": result.get("previousStatus"),
        "checksumMatches": result.get("checksumMatches"),
        "sizeMatches": result.get("sizeMatches"),
        "restoreRequested": result.get("restoreRequested"),
        "restoreVerified": result.get("restoreVerified"),
        "restoreStatus": result.get("restoreStatus"),
        "error": result.get("error"),
    }
