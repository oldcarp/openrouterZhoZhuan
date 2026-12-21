from __future__ import annotations

import math
from typing import Any

from fastapi import APIRouter, Body

from .. import scheduling
from ..errors import ApiError
from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/scheduling")


@router.get("/rules")
def list_rules(identity: AdminDep, services: ServicesDep) -> list[dict[str, Any]]:
    return services.rules.list_rules()


@router.get("/rules/{name}")
def get_rule(name: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.rules.get_rule(name)


@router.put("/rules/{name}")
def update_rule(
    name: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    saved = services.rules.upsert_rule(name, body)
    services.audit.record(
        identity,
        "scheduling_rule.upsert",
        "SCHEDULING_RULE",
        saved["name"],
        {
            "name": saved["name"],
            "baseWeight": saved["baseWeight"],
            "canaryWeight": saved["canaryWeight"],
            "canaryPercent": saved["canaryPercent"],
            "enabled": saved["enabled"],
            "description": saved["description"],
        },
    )
    return saved


@router.delete("/rules/{name}")
def reset_rule(name: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    reset = services.rules.reset_rule(name)
    services.audit.record(
        identity,
        "scheduling_rule.reset",
        "SCHEDULING_RULE",
        reset["name"],
        {"name": reset["name"], "baseWeight": reset["baseWeight"]},
    )
    return {"reset": True, "rule": reset}


@router.get("/explain")
def explain(
    identity: AdminDep,
    services: ServicesDep,
    pool: str = "text",
    apiKeyId: str | None = None,
    tokenEstimate: int = 100,
    requestedPriority: int | None = None,
    requestedWeight: float | None = None,
    tools: bool = False,
    streaming: bool = False,
    maxOutputTokens: int | None = None,
) -> dict[str, Any]:
    if tokenEstimate < 1 or tokenEstimate > 10_000_000:
        raise ApiError.bad_request("tokenEstimate 必须在 1 到 10000000 之间")
    if maxOutputTokens is not None and maxOutputTokens < 0:
        raise ApiError.bad_request("maxOutputTokens 不能小于 0")
    if requestedWeight is not None and not math.isfinite(requestedWeight):
        raise ApiError.bad_request("requestedWeight 必须是有限数值")
    key_id = apiKeyId.strip() if isinstance(apiKeyId, str) and apiKeyId.strip() else "preview"
    pool_value = pool.strip() if isinstance(pool, str) else ""
    policy = services.policies.resolve_for_api_key(key_id)
    context = scheduling.build_context(
        pool=pool_value,
        api_key_id=key_id,
        token_estimate=tokenEstimate,
        requested_priority=requestedPriority,
        requested_weight=requestedWeight,
        policy=policy,
        tools=tools,
        streaming=streaming,
        max_output_tokens=maxOutputTokens,
    )
    candidates = [m for m in services.models.list_enabled() if m["modality"] == pool_value]
    explanation = scheduling.explain_models(
        candidates, services.quota, key_id, context, services.rules, services.traffic
    )
    return scheduling.explain_response(explanation)
