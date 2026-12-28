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


class CuratedModelItem(BaseModel):
    id: str = Field(min_length=1, max_length=128)
    tier: str = Field(default="B", min_length=1, max_length=4)
    priority: int | None = Field(default=None, ge=0, le=99)
    name: str | None = Field(default=None, max_length=256)
    contextLength: int | None = Field(default=None, ge=0)
    inputModalities: list[str] | None = None
    supportedParameters: list[str] | None = None
    tools: bool | None = None
    reasoning: bool | None = None
    modality: str | None = Field(default=None, max_length=64)
    description: str | None = Field(default=None, max_length=1024)
    enabled: bool = True


class ModelCatalogImportRequest(BaseModel):
    source: str = Field(default="openrouter-model-scout", max_length=64)
    replace: bool = True
    models: list[CuratedModelItem] = Field(min_length=1)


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


@router.post("/import")
def import_models(
    body: ModelCatalogImportRequest, identity: AdminDep, services: ServicesDep
) -> dict:
    """运行中导入外部筛选的免费模型清单（按梯队排序），无需重启服务。"""
    items = [
        {
            "id": item.id,
            "tier": item.tier,
            "priority": item.priority,
            "name": item.name,
            "context_length": item.contextLength,
            "input_modalities": item.inputModalities,
            "supported_parameters": item.supportedParameters,
            "tools": item.tools,
            "reasoning": item.reasoning,
            "modality": item.modality,
            "description": item.description,
            "enabled": item.enabled,
        }
        for item in body.models
    ]
    models = services.models.import_catalog(items, replace=body.replace)
    services.audit.record(
        identity,
        "model.catalog.import",
        "MODEL_CATALOG",
        "models",
        {
            "source": body.source,
            "replace": body.replace,
            "modelCount": len(models),
            "tiers": {
                tier: sum(1 for m in models if m.get("tier") == tier)
                for tier in ("S", "A", "B", "C", "D")
            },
        },
    )
    return {
        "source": body.source,
        "replaced": body.replace,
        "model_count": len(models),
        "models": [ModelService.to_api(model) for model in models],
    }
