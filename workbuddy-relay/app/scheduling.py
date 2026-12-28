from __future__ import annotations

import hashlib
import math
import threading
import time
from dataclasses import dataclass
from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import delete, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import RELAY_SCHEDULING_RULES, Database, utc_now_ms
from .errors import ApiError
from .models.service import tier_rank

BUCKET_COUNT = 10_000
MAX_WEIGHT = 100.0
MAX_DESCRIPTION_LENGTH = 255
REQUEST_STANDARD = "STANDARD"
REQUEST_STREAMING = "STREAMING"
REQUEST_TOOL_CALL = "TOOL_CALL"

# 七条内置规则与默认权重（与旧 DefaultSchedulingRules 对齐）
RULE_DEFINITIONS: tuple[tuple[str, float], ...] = (
    ("quota_usage", 1.0),
    ("health", 2.0),
    ("priority", 0.5),
    ("context_fit", 1.5),
    ("model_cost", 1.5),
    ("traffic_performance", 1.0),
    ("request_type", 1.0),
)
RULE_DEFAULT_WEIGHTS = dict(RULE_DEFINITIONS)


@dataclass(frozen=True)
class SchedulingContext:
    pool: str
    api_key_id: str
    token_estimate: int
    required_priority: int
    request_weight: float
    required_context_tokens: int
    request_type: str


def canary_bucket(context: SchedulingContext) -> int:
    raw_key = context.api_key_id or ""
    api_key = raw_key.strip() if raw_key.strip() else "anonymous"
    pool = context.pool.strip().lower() if context.pool and context.pool.strip() else "unknown"
    request_type = context.request_type or REQUEST_STANDARD
    source = f"scheduling-rule-v1|{api_key}|{pool}|{request_type}"
    digest = hashlib.sha256(source.encode("utf-8")).digest()
    value = ((digest[0] & 0xFF) << 8) | (digest[1] & 0xFF)
    return value % BUCKET_COUNT


def _clamp(value: float) -> float:
    return max(0.0, min(1.0, value))


def parse_priority(raw: Any) -> int:
    try:
        return max(0, min(99, int(str(raw).strip()))) if raw is not None else 99
    except (TypeError, ValueError):
        return 99


def _parse_priority_sort(raw: Any) -> int:
    try:
        return int(str(raw).strip()) if raw is not None else 99
    except (TypeError, ValueError):
        return 99


def _sanitize_weight(weight: Any, fallback: float = 0.0) -> float:
    try:
        value = float(weight)
    except (TypeError, ValueError):
        return fallback
    if not math.isfinite(value) or value < 0.0:
        return fallback
    return min(MAX_WEIGHT, value)


class SchedulingRuleService:
    """调度规则覆盖与灰度权重解析（对应旧 SchedulingRuleService）。"""

    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings
        self._cache: tuple[float, dict[str, dict[str, Any]]] | None = None
        self._lock = threading.Lock()

    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _iso(self, epoch_ms: int | None) -> str | None:
        if epoch_ms is None:
            return None
        value = datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz()).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    def _invalidate(self) -> None:
        with self._lock:
            self._cache = None

    def _load_overrides(self) -> dict[str, dict[str, Any]]:
        with self.database.engine.connect() as conn:
            rows = conn.execute(select(RELAY_SCHEDULING_RULES)).mappings().all()
        return {str(row["name"]): dict(row) for row in rows}

    def _overrides(self) -> dict[str, dict[str, Any]]:
        ttl = max(0, int(self.settings.relay_scheduling_rule_cache_seconds))
        if ttl <= 0:
            return self._load_overrides()
        now = time.monotonic()
        with self._lock:
            cached = self._cache
            if cached and cached[0] > now:
                return cached[1]
        loaded = self._load_overrides()
        with self._lock:
            self._cache = (now + ttl, loaded)
        return loaded

    def _configuration(
        self, name: str, default_weight: float, row: dict[str, Any] | None
    ) -> dict[str, Any]:
        weight = _sanitize_weight(default_weight)
        if row is None:
            return {
                "name": name,
                "defaultWeight": weight,
                "baseWeight": weight,
                "canaryWeight": None,
                "canaryPercent": 0,
                "enabled": True,
                "overridden": False,
                "description": None,
                "createdAt": None,
                "updatedAt": None,
            }
        return {
            "name": name,
            "defaultWeight": weight,
            "baseWeight": _sanitize_weight(row["base_weight"], weight),
            "canaryWeight": row["canary_weight"],
            "canaryPercent": int(row["canary_percent"]),
            "enabled": bool(row["enabled"]),
            "overridden": True,
            "description": row["description"],
            "createdAt": self._iso(row["created_at"]),
            "updatedAt": self._iso(row["updated_at"]),
        }

    @staticmethod
    def _normalize_name(raw_name: Any) -> str:
        if raw_name is None or not str(raw_name).strip():
            raise ApiError.bad_request("规则名称不能为空")
        return str(raw_name).strip().lower()

    def _require_rule(self, raw_name: Any) -> str:
        name = self._normalize_name(raw_name)
        if name not in RULE_DEFAULT_WEIGHTS:
            raise ApiError.not_found("调度规则不存在")
        return name

    def list_rules(self) -> list[dict[str, Any]]:
        overrides = self._overrides()
        return [
            self._configuration(name, weight, overrides.get(name))
            for name, weight in RULE_DEFINITIONS
        ]

    def get_rule(self, raw_name: Any) -> dict[str, Any]:
        name = self._require_rule(raw_name)
        return self._configuration(name, RULE_DEFAULT_WEIGHTS[name], self._overrides().get(name))

    @staticmethod
    def _validate_spec(body: Any) -> dict[str, Any]:
        if not isinstance(body, dict):
            raise ApiError.bad_request("规则配置不能为空")
        base_weight = body.get("baseWeight")
        if base_weight is None or isinstance(base_weight, bool):
            raise ApiError.bad_request("baseWeight 不能为空")
        if isinstance(base_weight, bool) or not isinstance(base_weight, (int, float)):
            raise ApiError.bad_request("baseWeight 必须在 0 到 100 之间")
        try:
            base_value = float(base_weight)
        except (TypeError, ValueError) as exc:
            raise ApiError.bad_request("baseWeight 必须在 0 到 100 之间") from exc
        _validate_weight("baseWeight", base_value)
        canary_weight = body.get("canaryWeight")
        canary_value: float | None = None
        if canary_weight is not None:
            if isinstance(canary_weight, bool) or not isinstance(canary_weight, (int, float)):
                raise ApiError.bad_request("canaryWeight 必须在 0 到 100 之间")
            canary_value = float(canary_weight)
            _validate_weight("canaryWeight", canary_value)
        canary_percent = body.get("canaryPercent")
        if canary_percent is not None:
            if isinstance(canary_percent, bool) or not isinstance(canary_percent, int):
                raise ApiError.bad_request("canaryPercent 必须在 0 到 100 之间")
            if canary_percent < 0 or canary_percent > 100:
                raise ApiError.bad_request("canaryPercent 必须在 0 到 100 之间")
        enabled = body.get("enabled")
        if enabled is not None and not isinstance(enabled, bool):
            raise ApiError.bad_request("enabled 必须是布尔值")
        description = body.get("description")
        if description is not None:
            if not isinstance(description, str):
                raise ApiError.bad_request("description 必须是字符串")
            if len(description.strip()) > MAX_DESCRIPTION_LENGTH:
                raise ApiError.bad_request("description 长度不能超过 255")
            description = description.strip() or None
        return {
            "baseWeight": base_value,
            "canaryWeight": canary_value,
            "canaryPercent": 0 if canary_percent is None else canary_percent,
            "enabled": True if enabled is None else enabled,
            "description": description,
        }

    def upsert_rule(self, raw_name: Any, body: Any) -> dict[str, Any]:
        name = self._require_rule(raw_name)
        cleaned = self._validate_spec(body)
        now = utc_now_ms()
        with self.database.engine.begin() as conn:
            existing = conn.execute(
                select(RELAY_SCHEDULING_RULES.c.name).where(RELAY_SCHEDULING_RULES.c.name == name)
            ).first()
            values = {
                "base_weight": cleaned["baseWeight"],
                "canary_weight": cleaned["canaryWeight"],
                "canary_percent": cleaned["canaryPercent"],
                "enabled": cleaned["enabled"],
                "description": cleaned["description"],
                "updated_at": now,
            }
            if existing:
                conn.execute(
                    update(RELAY_SCHEDULING_RULES)
                    .where(RELAY_SCHEDULING_RULES.c.name == name)
                    .values(**values)
                )
            else:
                try:
                    with conn.begin_nested():
                        conn.execute(
                            RELAY_SCHEDULING_RULES.insert().values(
                                name=name, created_at=now, **values
                            )
                        )
                except IntegrityError:
                    conn.execute(
                        update(RELAY_SCHEDULING_RULES)
                        .where(RELAY_SCHEDULING_RULES.c.name == name)
                        .values(**values)
                    )
        self._invalidate()
        return self._configuration(
            name, RULE_DEFAULT_WEIGHTS[name], self._load_overrides().get(name)
        )

    def reset_rule(self, raw_name: Any) -> dict[str, Any]:
        name = self._require_rule(raw_name)
        with self.database.engine.begin() as conn:
            conn.execute(
                delete(RELAY_SCHEDULING_RULES).where(RELAY_SCHEDULING_RULES.c.name == name)
            )
        self._invalidate()
        return self._configuration(name, RULE_DEFAULT_WEIGHTS[name], None)

    def resolve(
        self, rule_name: str, default_weight: float, context: SchedulingContext
    ) -> dict[str, Any]:
        normalized = (rule_name or "").strip().lower()
        canonical = RULE_DEFAULT_WEIGHTS.get(normalized)
        fallback = _sanitize_weight(canonical if canonical is not None else default_weight)
        row = self._overrides().get(normalized) if normalized else None
        if row is None:
            return {
                "enabled": True,
                "baseWeight": fallback,
                "canaryWeight": fallback,
                "effectiveWeight": fallback,
                "canaryApplied": False,
            }
        enabled = bool(row["enabled"])
        base_weight = _sanitize_weight(row["base_weight"], fallback)
        canary_weight = (
            base_weight
            if row["canary_weight"] is None
            else _sanitize_weight(row["canary_weight"], base_weight)
        )
        percent = max(0, min(100, int(row["canary_percent"] or 0)))
        bucket = canary_bucket(context)
        canary_applied = enabled and percent > 0 and bucket < percent * 100
        effective = 0.0 if not enabled else (canary_weight if canary_applied else base_weight)
        return {
            "enabled": enabled,
            "baseWeight": base_weight,
            "canaryWeight": canary_weight,
            "effectiveWeight": effective,
            "canaryApplied": canary_applied,
        }


def _validate_weight(field: str, value: float) -> None:
    if not math.isfinite(value) or value < 0.0 or value > MAX_WEIGHT:
        raise ApiError.bad_request(f"{field} 必须在 0 到 100 之间")


def request_type_for(tools_requested: bool, streaming: bool) -> str:
    if tools_requested:
        return REQUEST_TOOL_CALL
    if streaming:
        return REQUEST_STREAMING
    return REQUEST_STANDARD


def effective_priority(policy: Any, requested_priority: Any) -> int:
    limit = int(policy.scheduling_priority_limit)
    if requested_priority is None or isinstance(requested_priority, bool):
        return limit
    try:
        requested = int(requested_priority)
    except (TypeError, ValueError):
        requested = 0
    return min(max(0, requested), limit)


def effective_weight(policy: Any, requested_weight: Any) -> float:
    requested = 1.0
    if isinstance(requested_weight, (int, float)) and not isinstance(requested_weight, bool):
        value = float(requested_weight)
        if math.isfinite(value):
            requested = max(0.1, value)
    return requested * float(policy.scheduling_weight)


def build_context(
    pool: str,
    api_key_id: str,
    token_estimate: int,
    requested_priority: Any,
    requested_weight: Any,
    policy: Any,
    tools: bool = False,
    streaming: bool = False,
    max_output_tokens: int | None = None,
) -> SchedulingContext:
    priority_limit = effective_priority(policy, requested_priority)
    weight = effective_weight(policy, requested_weight)
    output_tokens = max(0, int(max_output_tokens)) if isinstance(max_output_tokens, int) else 0
    required_context = min(2**31 - 1, max(1, int(token_estimate) + output_tokens))
    return SchedulingContext(
        pool=pool,
        api_key_id=api_key_id,
        token_estimate=int(token_estimate),
        required_priority=priority_limit,
        request_weight=weight,
        required_context_tokens=required_context,
        request_type=request_type_for(tools, streaming),
    )


def rule_score(
    name: str,
    model: dict[str, Any],
    context: SchedulingContext,
    used_today: int,
    traffic: Any | None = None,
) -> float:
    if name == "quota_usage":
        weighted_used = max(0, used_today) * max(0.1, context.request_weight)
        return min(1.0, math.log1p(weighted_used) / 20.0)
    if name == "health":
        health = model.get("health_score")
        if health is None:
            return 0.5
        return 1.0 - _clamp(float(health) / 100.0)
    if name == "priority":
        return parse_priority(model.get("priority")) / 99.0
    if name == "context_fit":
        raw_available = model.get("context_length")
        available = max(0.0, float(raw_available)) if raw_available is not None else 0.0
        required = max(1, context.required_context_tokens)
        if available <= 0.0:
            return 1.0
        if available < required:
            return _clamp(0.5 + 0.5 * (1.0 - available / required))
        # 上下文已足够时不再按富余倍数加罚：1M 模型对 120K 请求若被重罚，
        # 会把长上下文/工具调用请求推向刚好够用的弱模型（如 262K 小模型）。
        return 0.0
    if name == "model_cost":
        input_cost = model.get("input_cost")
        output_cost = model.get("output_cost")
        if input_cost is None and output_cost is None:
            return 0.5
        cost_in = max(0.0, float(input_cost)) if input_cost is not None else 0.0
        cost_out = max(0.0, float(output_cost)) if output_cost is not None else 0.0
        return _clamp((cost_in + cost_out) * 1_000_000.0 / 10.0)
    if name == "traffic_performance":
        if traffic is None:
            return 0.5
        return float(
            traffic.traffic_score_for(
                str(model.get("id")), context.pool, context.request_type
            )
        )
    if name == "request_type":
        if context.request_type == REQUEST_TOOL_CALL:
            return 0.0 if model.get("tools") is True else 1.0
        return 0.0
    return 0.0


def _score_rules(
    model: dict[str, Any],
    context: SchedulingContext,
    used_today: int,
    rule_service: SchedulingRuleService,
    traffic: Any | None = None,
) -> list[dict[str, Any]]:
    evaluations: list[dict[str, Any]] = []
    for name, default_weight in RULE_DEFINITIONS:
        resolved = rule_service.resolve(name, default_weight, context)
        raw_score = rule_score(name, model, context, used_today, traffic)
        clamped = _clamp(raw_score) if math.isfinite(raw_score) else 1.0
        effective = (
            max(0.0, float(resolved["effectiveWeight"]))
            if resolved["enabled"] and math.isfinite(float(resolved["effectiveWeight"]))
            else 0.0
        )
        evaluations.append(
            {
                "name": name,
                "enabled": bool(resolved["enabled"]),
                "rawScore": raw_score,
                "clampedScore": clamped,
                "baseWeight": float(resolved["baseWeight"]),
                "canaryWeight": float(resolved["canaryWeight"]),
                "effectiveWeight": effective,
                "canaryApplied": bool(resolved["canaryApplied"]),
                "contribution": effective * clamped,
            }
        )
    return evaluations


def explain_models(
    candidates: list[dict[str, Any]],
    quota_service: Any,
    api_key_id: str,
    context: SchedulingContext,
    rule_service: SchedulingRuleService,
    traffic: Any | None = None,
) -> dict[str, Any]:
    """对应旧 QuotaHealthSchedulerStrategy.explain：逐候选给出排除原因与七条规则评分。"""
    now_ms = utc_now_ms()
    bucket = canary_bucket(context)
    evaluations: list[dict[str, Any]] = []
    for model in candidates:
        model_id = str(model.get("id"))
        health = model.get("health_score")
        rate_limited_until = model.get("rate_limited_until")
        if health is not None and float(health) < 0:
            reason: str | None = "unhealthy"
        elif rate_limited_until is not None and int(rate_limited_until) > now_ms:
            reason = "rate_limited"
        elif model.get("priority") is not None and parse_priority(
            model.get("priority")
        ) > context.required_priority:
            reason = "priority_exceeded"
        elif not quota_service.has_quota(api_key_id, context.token_estimate, model_id=model_id):
            reason = "quota_exhausted"
        else:
            reason = None
        if reason is not None:
            used_today = (
                int(quota_service.used_for_model(api_key_id, model_id))
                if reason == "quota_exhausted"
                else 0
            )
            evaluations.append(
                {
                    "modelId": model_id,
                    "eligible": False,
                    "exclusionReason": reason,
                    "usedToday": used_today,
                    "totalScore": 0.0,
                    "healthScore": health,
                    "priority": model.get("priority"),
                    "contextLength": model.get("context_length"),
                    "tools": model.get("tools"),
                    "rules": [],
                }
            )
            continue
        used_today = int(quota_service.used_for_model(api_key_id, model_id))
        rules = _score_rules(model, context, used_today, rule_service, traffic)
        total_score = sum(float(rule["contribution"]) for rule in rules)
        evaluations.append(
            {
                "modelId": model_id,
                "eligible": True,
                "exclusionReason": None,
                "usedToday": used_today,
                "totalScore": total_score,
                "healthScore": health,
                "priority": model.get("priority"),
                "contextLength": model.get("context_length"),
                "tools": model.get("tools"),
                "rules": rules,
            }
        )
    tier_by_model = {str(model.get("id")): model.get("tier") for model in candidates}

    def _tier_order(item: dict[str, Any]) -> int:
        tier = tier_by_model.get(item["modelId"])
        if tier is None:
            return 0
        health = float(item["healthScore"] or 0.0) if item["healthScore"] is not None else 0.0
        if not item["eligible"] or health <= 0.0:
            return 99
        return tier_rank(tier)

    def _two_way_sort_key(item: dict[str, Any]) -> tuple[Any, ...]:
        priority = _parse_priority_sort(item["priority"])
        health = float(item["healthScore"]) if item["healthScore"] is not None else 0.0
        if tier_by_model.get(item["modelId"]) is None:
            # 未分级模型保持原七规则评分排序（兼容旧目录）
            return (not item["eligible"], 0, float(item["totalScore"]), -health, priority)
        # 外部精选梯队：先按梯队、再按梯队内优先级顺序，最后用评分兜底
        return (
            not item["eligible"],
            _tier_order(item),
            priority,
            float(item["totalScore"]),
            -health,
        )

    evaluations.sort(key=_two_way_sort_key)
    eligible = [item for item in evaluations if item["eligible"]]
    selected = eligible[0]["modelId"] if eligible else None
    return {
        "context": context,
        "canary_bucket": bucket,
        "selected_model": selected,
        "candidate_count": len(candidates),
        "eligible_count": len(eligible),
        "candidates": evaluations,
    }


def explain_response(explanation: dict[str, Any]) -> dict[str, Any]:
    context: SchedulingContext = explanation["context"]
    return {
        "pool": context.pool,
        "apiKeyId": context.api_key_id,
        "tokenEstimate": context.token_estimate,
        "priorityLimit": context.required_priority,
        "requestWeight": context.request_weight,
        "requiredContextTokens": context.required_context_tokens,
        "requestType": context.request_type,
        "canaryBucket": explanation["canary_bucket"],
        "selectedModel": explanation["selected_model"],
        "candidateCount": explanation["candidate_count"],
        "eligibleCount": explanation["eligible_count"],
        "candidates": explanation["candidates"],
    }
