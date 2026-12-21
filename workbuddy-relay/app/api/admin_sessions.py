from __future__ import annotations

from fastapi import APIRouter, Body, Query
from pydantic import BaseModel, Field

from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/sessions/archived")


class ArchivedSessionCleanupRequest(BaseModel):
    archivedBefore: int | None = None
    expiredBefore: int | None = None
    limit: int | None = Field(default=None, ge=1, le=1000)
    dryRun: bool = False


@router.get("")
def list_archived(
    identity: AdminDep,
    services: ServicesDep,
    userId: str | None = None,
    page: int = Query(default=0, ge=0),
    size: int = Query(default=20, ge=1, le=100),
) -> dict:
    return services.sessions.list_archived(user_id=userId, page=page, size=size)


@router.get("/stats")
def archived_stats(identity: AdminDep, services: ServicesDep) -> dict:
    return services.sessions.archived_stats()


@router.post("/cleanup")
def cleanup_archived(
    identity: AdminDep,
    services: ServicesDep,
    body: ArchivedSessionCleanupRequest | None = Body(default=None),
) -> dict:
    request = body or ArchivedSessionCleanupRequest()
    result = services.sessions.cleanup_archived(
        archived_before=request.archivedBefore,
        expired_before=request.expiredBefore,
        limit=request.limit,
        dry_run=request.dryRun,
    )
    services.audit.record(
        identity,
        "session.archive.cleanup.dry_run"
        if result["dryRun"]
        else "session.archive.cleanup",
        "SESSION_ARCHIVE",
        "archived_sessions",
        {
            "matched": result["matched"],
            "deleted": result["deleted"],
            "skippedLocked": result["skippedLocked"],
            "skippedChanged": result["skippedChanged"],
            "dryRun": result["dryRun"],
            "limit": result["limit"],
            "archivedBefore": result["archivedBefore"],
            "expiredBefore": result["expiredBefore"],
        },
    )
    return result


@router.get("/{session_id}")
def archived_detail(session_id: str, identity: AdminDep, services: ServicesDep) -> dict:
    return services.sessions.get_archived(session_id)


@router.post("/{session_id}/restore")
def restore_archived(session_id: str, identity: AdminDep, services: ServicesDep) -> dict:
    restored = services.sessions.restore_archived(session_id)
    services.audit.record(
        identity,
        "session.archive.restore",
        "SESSION",
        session_id,
        {
            "userId": restored["userId"],
            "messageCount": restored["messageCount"],
        },
    )
    return {**restored, "archivedAt": None}
