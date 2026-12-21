from __future__ import annotations

from fastapi import APIRouter
from pydantic import BaseModel, Field

from ..models.service import ModelService
from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/models")


class ModelToggleRequest(BaseModel):
    modelId: str = Field(min_length=1)


class ModelPriorityRequest(BaseModel):
    modelId: str = Field(min_length=1)
    priority: int = Field(ge=0, le=99)


@router.get("")
def list_all_models(identity: AdminDep, services: ServicesDep) -> list[dict]:
    return [ModelService.to_api(model) for model in services.models.list_all()]


@router.post("/disable")
def disable_model(body: ModelToggleRequest, identity: AdminDep, services: ServicesDep) -> dict:
    model = ModelService.to_api(services.models.update_enabled(body.modelId, False))
    services.audit.record(
        identity,
        "model.disable",
        "MODEL",
        body.modelId,
        {"enabled": False},
    )
    return model


@router.post("/enable")
def enable_model(body: ModelToggleRequest, identity: AdminDep, services: ServicesDep) -> dict:
    model = ModelService.to_api(services.models.update_enabled(body.modelId, True))
    services.audit.record(
        identity,
        "model.enable",
        "MODEL",
        body.modelId,
        {"enabled": True},
    )
    return model


@router.put("/priority")
def update_priority(body: ModelPriorityRequest, identity: AdminDep, services: ServicesDep) -> dict:
    model = ModelService.to_api(services.models.update_priority(body.modelId, body.priority))
    services.audit.record(
        identity,
        "model.priority.update",
        "MODEL",
        body.modelId,
        {"priority": body.priority},
    )
    return model
