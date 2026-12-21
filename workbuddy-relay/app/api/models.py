from __future__ import annotations

from datetime import datetime

from fastapi import APIRouter

from ..models.service import ModelService
from .dependencies import IdentityDep, ServicesDep

router = APIRouter(prefix="/v1/models")


@router.get("")
def list_models(identity: IdentityDep, services: ServicesDep) -> dict:
    return {
        "object": "list",
        "data": [ModelService.to_api(model) for model in services.models.list_enabled()],
    }


@router.get("/status")
def model_status(identity: IdentityDep, services: ServicesDep) -> list[dict]:
    return [
        {
            "model_id": model["id"],
            "modality": model["modality"],
            "enabled": model["enabled"],
            "health_score": model["health_score"],
            "china_available": model["china_available"],
            "reasoning": model["reasoning"],
            "tools": model["tools"],
            "context_length": model["context_length"],
            "priority": model["priority"],
            "tier": model["tier"],
            "updated_at": model["updated_at"],
        }
        for model in services.models.list_enabled()
    ]


@router.post("/refresh")
async def refresh_models(identity: IdentityDep, services: ServicesDep) -> dict:
    models = await services.models.refresh(services.provider)
    now = datetime.now()
    services.audit.record(
        identity,
        "model.refresh",
        "MODEL_CATALOG",
        "models",
        {"modelCount": len(models)},
    )
    return {
        "fetched_date": now.date().isoformat(),
        "fetched_at": now.isoformat(timespec="seconds"),
        "model_count": len(models),
        "models": [model["id"] for model in models],
    }
