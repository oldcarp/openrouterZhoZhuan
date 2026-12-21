from __future__ import annotations

from fastapi import APIRouter, Query

from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/audit")


@router.get("")
def list_audit(
    identity: AdminDep,
    services: ServicesDep,
    actorUserId: str | None = None,
    action: str | None = None,
    targetType: str | None = None,
    page: int = Query(default=0, ge=0),
    size: int = Query(default=20, ge=1, le=100),
) -> dict:
    return services.audit.search(
        actor_user_id=actorUserId,
        action=action,
        target_type=targetType,
        page=page,
        size=size,
    )
