from __future__ import annotations

from fastapi import APIRouter
from fastapi.responses import Response

from .dependencies import ServicesDep

router = APIRouter()


@router.get("/healthz")
def healthz() -> dict[str, str]:
    return {"status": "UP"}


@router.get("/actuator/health")
def actuator_health() -> dict[str, str]:
    return {"status": "UP"}


@router.get("/actuator/info")
def actuator_info(services: ServicesDep) -> dict:
    return {
        "build": {
            "artifact": "openrouter-relay",
            "name": "workbuddy-relay",
            "version": services.settings.version,
        }
    }


@router.get("/actuator/prometheus")
def actuator_prometheus(services: ServicesDep) -> Response:
    return Response(
        content=services.metrics.render(),
        media_type=services.metrics.content_type(),
    )
