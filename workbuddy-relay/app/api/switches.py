from __future__ import annotations

from fastapi import APIRouter

from .dependencies import IdentityDep, ServicesDep

router = APIRouter(prefix="/v1/switches")


@router.get("")
def list_switches(identity: IdentityDep, services: ServicesDep) -> list[dict]:
    return services.relay.list_switches(identity)
