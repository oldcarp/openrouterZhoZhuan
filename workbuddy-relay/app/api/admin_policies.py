from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Body

from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/policies")


@router.get("")
def list_policies(identity: AdminDep, services: ServicesDep) -> list[dict[str, Any]]:
    return services.policies.list_policies()


@router.get("/effective/{api_key_id}")
def effective_policy(api_key_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.policies.effective_policy_for_admin(api_key_id)


@router.get("/{scope_type}/{scope_id}")
def get_policy(
    scope_type: str, scope_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    scope = services.policies.parse_scope(scope_type)
    return services.policies.get(scope, scope_id)


@router.put("/{scope_type}/{scope_id}")
def upsert_policy(
    scope_type: str,
    scope_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    scope = services.policies.parse_scope(scope_type)
    saved = services.policies.upsert(scope, scope_id, body)
    services.audit.record(
        identity,
        "policy.upsert",
        "POLICY",
        saved["id"],
        {
            "scopeType": saved["scopeType"],
            "scopeId": saved["scopeId"],
            "dailyTokenLimit": saved["dailyTokenLimit"],
            "requestWindowLimit": saved["requestWindowLimit"],
            "schedulingPriorityLimit": saved["schedulingPriorityLimit"],
            "schedulingWeight": saved["schedulingWeight"],
            "enabled": saved["enabled"],
        },
    )
    return saved


@router.delete("/{scope_type}/{scope_id}")
def delete_policy(
    scope_type: str, scope_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    scope = services.policies.parse_scope(scope_type)
    result = services.policies.delete(scope, scope_id)
    services.audit.record(
        identity,
        "policy.delete",
        "POLICY",
        f"{result['scope_type']}:{result['scope_id']}",
        {"scopeType": result["scope_type"], "scopeId": result["scope_id"]},
    )
    return result
