from __future__ import annotations

from fastapi import APIRouter, Body

from .dependencies import IdentityDep, ServicesDep

router = APIRouter(prefix="/v1/sessions")


@router.post("")
def create_session(
    identity: IdentityDep,
    services: ServicesDep,
    body: dict = Body(default_factory=dict),
) -> dict:
    return services.sessions.create(
        identity.user_id,
        identity.api_key_id,
        str(body.get("title")) if body.get("title") is not None else None,
    )


@router.get("")
def list_sessions(identity: IdentityDep, services: ServicesDep) -> list[dict]:
    return services.sessions.list_sessions(identity.user_id)


@router.get("/{session_id}")
def get_session(session_id: str, identity: IdentityDep, services: ServicesDep) -> dict:
    return services.sessions.get(session_id, identity.user_id)
