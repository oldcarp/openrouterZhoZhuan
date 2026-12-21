from __future__ import annotations

from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Body, Query

from ..errors import ApiError
from .dependencies import AdminDep, ServicesDep

keys_router = APIRouter(prefix="/v1/admin/keys")
quotas_router = APIRouter(prefix="/v1/admin/quotas")
users_router = APIRouter(prefix="/v1/admin/users")


def _parse_expiry(value: Any, settings: Any) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool):
        raise ApiError.bad_request("expiresAt 必须为 epoch 毫秒或 ISO-8601 时间")
    if isinstance(value, (int, float)):
        return int(value)
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        if text.lstrip("-").isdigit():
            return int(text)
        normalized = text.replace(" ", "T", 1)
        if normalized.endswith("Z"):
            normalized = normalized[:-1] + "+00:00"
        try:
            parsed = datetime.fromisoformat(normalized)
        except ValueError as exc:
            raise ApiError.bad_request("expiresAt 必须为 epoch 毫秒或 ISO-8601 时间") from exc
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=ZoneInfo(settings.business_timezone))
        return int(parsed.timestamp() * 1000)
    raise ApiError.bad_request("expiresAt 必须为 epoch 毫秒或 ISO-8601 时间")


@keys_router.get("")
def list_keys(
    identity: AdminDep,
    services: ServicesDep,
    userId: str | None = Query(default=None),
    page: int = Query(default=0),
    size: int = Query(default=20),
) -> dict[str, Any]:
    return services.auth.list_keys_page(userId, page, size)


@keys_router.get("/{key_id}")
def get_key(key_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.auth.key_summary(services.auth.find_key(key_id))


@keys_router.post("/{key_id}/revoke")
def revoke_key(key_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    row = services.auth.set_key_enabled(key_id, False)
    services.audit.record(
        identity,
        "api_key.revoke",
        "API_KEY",
        row["id"],
        {"userId": row["user_id"], "enabled": False},
    )
    return services.auth.key_summary(row)


@keys_router.post("/{key_id}/enable")
def enable_key(key_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    row = services.auth.set_key_enabled(key_id, True)
    services.audit.record(
        identity,
        "api_key.enable",
        "API_KEY",
        row["id"],
        {"userId": row["user_id"], "enabled": True},
    )
    return services.auth.key_summary(row)


@keys_router.put("/{key_id}/expiry")
def update_expiry(
    key_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] | None = Body(default=None),
) -> dict[str, Any]:
    raw = body.get("expiresAt") if isinstance(body, dict) else None
    expires_at = _parse_expiry(raw, services.settings)
    row = services.auth.update_key_expiry(key_id, expires_at)
    services.audit.record(
        identity,
        "api_key.expiry.update",
        "API_KEY",
        row["id"],
        {"userId": row["user_id"], "expiresAt": row["expires_at"]},
    )
    return services.auth.key_summary(row)


@keys_router.put("/{key_id}/rate-limit")
def update_rate_limit(
    key_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    rate_limit = body.get("rateLimitRpm") if isinstance(body, dict) else None
    row = services.auth.update_key_rate_limit(key_id, rate_limit)
    services.audit.record(
        identity,
        "api_key.rate_limit.update",
        "API_KEY",
        row["id"],
        {"userId": row["user_id"], "rateLimitRpm": int(row["rate_limit_rpm"] or 0)},
    )
    return services.auth.key_summary(row)


@quotas_router.get("/{api_key_id}")
def get_quota(api_key_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    services.auth.find_key(api_key_id)
    return services.quota.admin_snapshot(api_key_id)


@quotas_router.put("/{api_key_id}")
def adjust_quota(
    api_key_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    services.auth.find_key(api_key_id)
    if not isinstance(body, dict):
        raise ApiError.bad_request("请求体必须是 JSON 对象")
    daily = body.get("dailyTokenLimit")
    window = body.get("requestWindowLimit")
    raw_reset = body.get("resetToday")
    reset_today = False if raw_reset is None else raw_reset
    if not isinstance(reset_today, bool):
        raise ApiError.bad_request("resetToday 必须是布尔值")
    snapshot = services.quota.admin_quota_adjust(api_key_id, daily, window, reset_today)
    services.audit.record(
        identity,
        "quota.adjust.reset" if reset_today else "quota.adjust",
        "API_KEY",
        api_key_id,
        {
            "dailyTokenLimit": daily,
            "requestWindowLimit": window,
            "resetToday": reset_today,
            "totalUsedTokens": snapshot["totalUsedTokens"],
            "totalRequests": snapshot["totalRequests"],
        },
    )
    return snapshot


@users_router.put("/{user_id}/tenant")
def assign_tenant(
    user_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    if not isinstance(body, dict):
        raise ApiError.bad_request("请求体必须是 JSON 对象")
    result = services.policies.assign_tenant(user_id, body.get("tenantId"))
    services.audit.record(
        identity,
        "user.tenant.update",
        "USER",
        user_id,
        {"tenantId": result["tenant_id"]},
    )
    return result
