from __future__ import annotations

import logging
from typing import Any

from sqlalchemy import delete, func, select

from ..config import Settings
from ..db import MODELS, Database, utc_now_ms
from ..errors import ApiError

logger = logging.getLogger(__name__)

# 初始引导提示：仅用于首次导入模型时的默认可用性（True），实际可用性由健康探测动态维护。
# 当前可用 = 最近一次探测成功；探测失败/运行时上游故障会标记不可用，后续探测成功会再次启用。
CHINA_AVAILABLE_MODEL_IDS = {
    "nvidia/nemotron-3.5-lightning:free",
    "nvidia/nemotron-3.5-super-vl:free",
}
CHINA_AVAILABLE_PREFIXES = (
    "z-ai/",
    "~z-ai/",
    "~recursive/",
    "recursive/",
)

DEFAULT_MODELS: list[dict[str, Any]] = [
    {
        "id": "z-ai/glm-5.3:free",
        "name": "GLM 主力文本",
        "context_length": 1_048_576,
        "input_cost": 0.0,
        "output_cost": 0.0,
        "reasoning": True,
        "tools": True,
        "modality": "text",
        "category": "TEXT_PRIMARY",
        "description": "1M 上下文，国产可用，支持推理与工具",
        "input_modalities": ["text"],
        "supported_parameters": ["reasoning_effort", "tools", "temperature", "max_tokens"],
        "enabled": True,
        "priority": "0",
        "tier": None,
        "health_score": 100.0,
        "china_available": True,
        "updated_at": 0,
        "rate_limited_until": None,
        "rate_limit_count": 0,
    },
    {
        "id": "~z-ai/glm-latest:free",
        "name": "GLM Latest 别名",
        "context_length": 1_048_576,
        "input_cost": 0.0,
        "output_cost": 0.0,
        "reasoning": True,
        "tools": True,
        "modality": "text",
        "category": "TEXT_PRIMARY",
        "description": "GLM 最新版本别名，国产可用",
        "input_modalities": ["text"],
        "supported_parameters": ["reasoning_effort", "tools", "temperature", "max_tokens"],
        "enabled": True,
        "priority": "1",
        "tier": None,
        "health_score": 100.0,
        "china_available": True,
        "updated_at": 0,
        "rate_limited_until": None,
        "rate_limit_count": 0,
    },
]


TIER_PRIORITY_BASE = {"S": 0, "A": 10, "B": 20, "C": 30, "D": 40}


def tier_rank(raw: Any) -> int:
    if raw is None:
        return 0
    return {"S": 0, "A": 1, "B": 2, "C": 3, "D": 4}.get(str(raw).strip().upper(), 4)


def is_china_available(model_id: str) -> bool:
    """首次导入时的可用性引导提示；不代表永久白名单，动态状态由探测结果覆盖。"""
    return model_id in CHINA_AVAILABLE_MODEL_IDS or model_id.startswith(
        CHINA_AVAILABLE_PREFIXES
    )


def model_priority_tier(model_id: str) -> str:
    """默认优先级（数字越小越优先，管理员可覆盖）。

    线上实测：GLM/Recursive flint 能遵循 Codex Windows PowerShell 环境并正确调用
    工具；Nemotron 文本模型常在 PowerShell 中生成 bash/cmd 语法导致空转循环；
    liquid 1.7B 模型工具调用能力弱，放最后兜底。
    """
    lowered = model_id.lower()
    if "glm" in lowered or "recursive" in lowered:
        return "0"
    if "nemotron" in lowered:
        return "20"
    if "liquid" in lowered:
        return "99"
    return "50"


def parse_openrouter_model(node: dict[str, Any]) -> dict[str, Any]:
    model_id = str(node.get("id") or "")
    architecture = node.get("architecture") or {}
    pricing = node.get("pricing") or {}
    modalities = [str(item) for item in (architecture.get("input_modalities") or []) if item]
    parameters = [str(item) for item in (node.get("supported_parameters") or []) if item]
    modality = (
        "vision" if "text" in modalities and any(item != "text" for item in modalities) else "text"
    )
    reasoning = "reasoning" in parameters or "reasoning_effort" in parameters
    tools = "tools" in parameters or "tool_choice" in parameters
    priority = model_priority_tier(model_id)
    try:
        input_cost = float(pricing.get("prompt") or 0.0)
    except (TypeError, ValueError):
        input_cost = 0.0
    try:
        output_cost = float(pricing.get("completion") or 0.0)
    except (TypeError, ValueError):
        output_cost = 0.0
    return {
        "id": model_id,
        "name": str(node.get("name") or model_id),
        "context_length": int(node.get("context_length") or 0),
        "input_cost": input_cost,
        "output_cost": output_cost,
        "reasoning": reasoning,
        "tools": tools,
        "modality": modality,
        "category": "VISION_PRIMARY" if modality == "vision" else "TEXT_PRIMARY",
        "description": "OpenRouter 实时快照",
        "input_modalities": modalities,
        "supported_parameters": parameters,
        "enabled": True,
        "priority": priority,
        "tier": None,
        "health_score": 100.0,
        "china_available": is_china_available(model_id),
        "updated_at": utc_now_ms(),
        "rate_limited_until": None,
        "rate_limit_count": 0,
    }


class ModelService:
    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings
        self.seed_defaults()

    def seed_defaults(self) -> None:
        with self.database.engine.begin() as conn:
            count = conn.execute(select(func.count()).select_from(MODELS)).scalar_one()
            if count:
                return
            now = utc_now_ms()
            for model in DEFAULT_MODELS:
                self._insert_model(conn, {**model, "updated_at": now})

    def list_enabled(self, include_unavailable: bool = False) -> list[dict[str, Any]]:
        with self.database.engine.connect() as conn:
            query = select(MODELS).where(MODELS.c.enabled.is_(True))
            if not include_unavailable:
                query = query.where(MODELS.c.china_available.is_(True))
            rows = conn.execute(query).mappings().all()
        return sorted((self._row_to_model(row) for row in rows), key=self._sort_key)

    def list_all(self) -> list[dict[str, Any]]:
        with self.database.engine.connect() as conn:
            rows = conn.execute(select(MODELS)).mappings().all()
        return sorted((self._row_to_model(row) for row in rows), key=self._sort_key)

    def find(self, model_id: str | None) -> dict[str, Any] | None:
        if not model_id:
            return None
        with self.database.engine.connect() as conn:
            row = conn.execute(select(MODELS).where(MODELS.c.id == model_id)).mappings().first()
        return self._row_to_model(row) if row else None

    async def refresh(self, provider) -> list[dict[str, Any]]:
        raw_models: list[dict[str, Any]] = []
        fetch_failed = False
        try:
            raw_models = await provider.fetch_models()
        except Exception:
            fetch_failed = True
            logger.warning("model refresh failed; keeping existing catalog", exc_info=True)
        parsed = [
            parse_openrouter_model(item)
            for item in raw_models
            if ":free" in str(item.get("id") or "")
        ]
        existing_models = self.list_all()
        if fetch_failed or not parsed:
            # 上游目录拉取失败或无免费模型时保留既有目录，避免瞬时故障把模型池清成默认 2 个 GLM。
            if existing_models:
                logger.warning(
                    "model refresh %s; keeping %s existing models",
                    "failed" if fetch_failed else "returned no free models",
                    len(existing_models),
                )
                return existing_models
            parsed = [{**model, "updated_at": utc_now_ms()} for model in DEFAULT_MODELS]

        existing = {model["id"]: model for model in existing_models}
        deduped: dict[str, dict[str, Any]] = {}
        for model in parsed:
            previous = existing.get(model["id"])
            if previous:
                model["priority"] = previous["priority"]
                model["enabled"] = previous["enabled"]
                model["health_score"] = previous["health_score"]
                model["last_probed_at"] = previous["last_probed_at"]
                model["rate_limited_until"] = previous["rate_limited_until"]
                model["rate_limit_count"] = previous["rate_limit_count"]
                # 动态可用性：保留探测/运行时状态，不被首次引导提示覆盖
                model["china_available"] = previous["china_available"]
            model["updated_at"] = utc_now_ms()
            deduped[model["id"]] = model

        with self.database.engine.begin() as conn:
            conn.execute(delete(MODELS))
            for model in deduped.values():
                self._insert_model(conn, model)
        return sorted(deduped.values(), key=self._sort_key)

    def import_catalog(
        self, items: list[dict[str, Any]], replace: bool = True
    ) -> list[dict[str, Any]]:
        """由外部筛选流程（如 OpenRouter 模型猎手定时任务）在运行中导入精选免费模型。

        不重启服务；一次性写入梯队/优先级并置为当日可用。只接受 :free 模型。
        """
        if not items:
            raise ApiError.bad_request("模型列表不能为空")
        existing = {model["id"]: model for model in self.list_all()}
        now = utc_now_ms()
        normalized: list[dict[str, Any]] = []
        seen: set[str] = set()
        tier_counts: dict[str, int] = {}
        for raw in items:
            model_id = str(raw.get("id") or "").strip()
            if not model_id or ":free" not in model_id:
                raise ApiError.bad_request(
                    f"仅支持免费模型（id 需包含 :free）：{model_id or '<empty>'}"
                )
            if model_id in seen:
                continue
            seen.add(model_id)
            tier = str(raw.get("tier") or "B").strip().upper()
            if tier not in TIER_PRIORITY_BASE:
                raise ApiError.bad_request(f"未知梯队：{tier}（支持 S/A/B/C/D）")
            prior = existing.get(model_id) or {}
            raw_modalities = raw.get("input_modalities")
            if raw_modalities is None:
                modalities = list(prior.get("input_modalities") or ["text"])
            else:
                modalities = [str(item) for item in raw_modalities if item]
            raw_params = raw.get("supported_parameters")
            if raw_params is None:
                parameters = list(prior.get("supported_parameters") or [])
            else:
                parameters = [str(item) for item in raw_params if item]
            raw_tools = raw.get("tools")
            tools = (
                bool(raw_tools)
                if raw_tools is not None
                else bool(
                    prior.get("tools") or "tools" in parameters or "tool_choice" in parameters
                )
            )
            raw_reasoning = raw.get("reasoning")
            reasoning = (
                bool(raw_reasoning)
                if raw_reasoning is not None
                else bool(
                    prior.get("reasoning")
                    or "reasoning" in parameters
                    or "reasoning_effort" in parameters
                )
            )
            context_length = raw.get("context_length")
            if context_length is None:
                context_length = prior.get("context_length")
            modality = str(
                raw.get("modality")
                or prior.get("modality")
                or ("vision" if any(item != "text" for item in modalities) else "text")
            )
            raw_priority = raw.get("priority")
            if raw_priority is not None:
                try:
                    priority = max(0, min(99, int(raw_priority)))
                except (TypeError, ValueError):
                    priority = TIER_PRIORITY_BASE[tier]
            else:
                offset = min(tier_counts.get(tier, 0), 9)
                priority = min(99, TIER_PRIORITY_BASE[tier] + offset)
            tier_counts[tier] = tier_counts.get(tier, 0) + 1
            normalized.append(
                {
                    "id": model_id,
                    "name": str(raw.get("name") or prior.get("name") or model_id)[:256],
                    "context_length": int(context_length) if context_length is not None else None,
                    "input_cost": 0.0,
                    "output_cost": 0.0,
                    "reasoning": reasoning,
                    "tools": tools,
                    "modality": modality,
                    "category": str(
                        raw.get("category")
                        or prior.get("category")
                        or ("VISION_PRIMARY" if modality == "vision" else "TEXT_PRIMARY")
                    ),
                    "description": str(
                        raw.get("description")
                        or prior.get("description")
                        or "OpenRouter 模型猎手每日筛选"
                    )[:1024],
                    "input_modalities": modalities,
                    "supported_parameters": parameters,
                    "enabled": bool(raw.get("enabled", True)),
                    "priority": str(priority),
                    "tier": tier,
                    "health_score": 100.0,
                    "china_available": True,
                    "updated_at": now,
                    "rate_limited_until": None,
                    "rate_limit_count": 0,
                    "last_probed_at": now,
                }
            )
        keep = [model["id"] for model in normalized]
        with self.database.engine.begin() as conn:
            if replace:
                conn.execute(delete(MODELS))
            else:
                for model_id in keep:
                    conn.execute(delete(MODELS).where(MODELS.c.id == model_id))
            for model in normalized:
                self._insert_model(conn, model)
        logger.info(
            "model catalog imported source=external replace=%s models=%s tiers=%s",
            replace,
            len(normalized),
            {tier: sum(1 for m in normalized if m["tier"] == tier) for tier in TIER_PRIORITY_BASE},
        )
        return sorted(normalized, key=self._sort_key)

    def mark_rate_limited(self, model_id: str, until_ms: int) -> None:
        with self.database.engine.begin() as conn:
            row = conn.execute(
                select(MODELS.c.rate_limit_count).where(MODELS.c.id == model_id)
            ).first()
            count = (row[0] if row and row[0] is not None else 0) + 1
            conn.execute(
                MODELS.update()
                .where(MODELS.c.id == model_id)
                .values(
                    rate_limited_until=until_ms,
                    rate_limit_count=count,
                    updated_at=utc_now_ms(),
                )
            )

    def clear_rate_limit(self, model_id: str) -> None:
        with self.database.engine.begin() as conn:
            conn.execute(
                MODELS.update()
                .where(MODELS.c.id == model_id)
                .values(rate_limited_until=None, updated_at=utc_now_ms())
            )

    def update_health(
        self,
        model_id: str,
        health_score: float,
        mark_probed: bool = False,
        available: bool | None = None,
    ) -> None:
        values: dict[str, Any] = {"health_score": health_score, "updated_at": utc_now_ms()}
        if mark_probed:
            values["last_probed_at"] = utc_now_ms()
        if available is not None:
            values["china_available"] = available
        with self.database.engine.begin() as conn:
            conn.execute(MODELS.update().where(MODELS.c.id == model_id).values(**values))

    def update_enabled(self, model_id: str, enabled: bool) -> dict[str, Any]:
        with self.database.engine.begin() as conn:
            result = conn.execute(
                MODELS.update()
                .where(MODELS.c.id == model_id)
                .values(enabled=enabled, updated_at=utc_now_ms())
            )
            if result.rowcount == 0:
                raise ApiError.not_found("模型不存在")
        return self.find(model_id) or {}

    def update_priority(self, model_id: str, priority: int) -> dict[str, Any]:
        normalized = max(0, min(99, priority))
        with self.database.engine.begin() as conn:
            result = conn.execute(
                MODELS.update()
                .where(MODELS.c.id == model_id)
                .values(priority=str(normalized), updated_at=utc_now_ms())
            )
            if result.rowcount == 0:
                raise ApiError.not_found("模型不存在")
        return self.find(model_id) or {}

    @staticmethod
    def to_api(model: dict[str, Any]) -> dict[str, Any]:
        return {
            "id": model["id"],
            "name": model["name"],
            "contextLength": model["context_length"],
            "inputCost": model["input_cost"],
            "outputCost": model["output_cost"],
            "reasoning": model["reasoning"],
            "tools": model["tools"],
            "modality": model["modality"],
            "category": model["category"],
            "description": model["description"],
            "inputModalities": model["input_modalities"],
            "supportedParameters": model["supported_parameters"],
            "enabled": model["enabled"],
            "priority": model["priority"],
            "tier": model["tier"],
            "healthScore": model["health_score"],
            "chinaAvailable": model["china_available"],
            "updatedAt": model["updated_at"],
            "rateLimitedUntil": model["rate_limited_until"],
            "rateLimitCount": model["rate_limit_count"],
        }

    def _insert_model(self, conn, model: dict[str, Any]) -> None:
        conn.execute(
            MODELS.insert().values(
                id=model["id"],
                name=model["name"],
                context_length=model.get("context_length"),
                input_cost=float(model.get("input_cost") or 0.0),
                output_cost=float(model.get("output_cost") or 0.0),
                reasoning=bool(model.get("reasoning")),
                tools=bool(model.get("tools")),
                modality=model.get("modality") or "text",
                category=model.get("category"),
                description=model.get("description"),
                input_modalities=",".join(model.get("input_modalities") or []),
                supported_parameters=",".join(model.get("supported_parameters") or []),
                enabled=bool(model.get("enabled", True)),
                priority=str(model.get("priority") or "9"),
                tier=model.get("tier"),
                health_score=(
                    float(model["health_score"]) if model.get("health_score") is not None else 100.0
                ),
                china_available=bool(model.get("china_available")),
                updated_at=int(model.get("updated_at") or utc_now_ms()),
                rate_limited_until=model.get("rate_limited_until"),
                rate_limit_count=int(model.get("rate_limit_count") or 0),
                last_probed_at=model.get("last_probed_at"),
            )
        )

    @staticmethod
    def _row_to_model(row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "name": row["name"],
            "context_length": row["context_length"],
            "input_cost": row["input_cost"],
            "output_cost": row["output_cost"],
            "reasoning": bool(row["reasoning"]),
            "tools": bool(row["tools"]),
            "modality": row["modality"],
            "category": row["category"],
            "description": row["description"],
            "input_modalities": ModelService._split_csv(row["input_modalities"]),
            "supported_parameters": ModelService._split_csv(row["supported_parameters"]),
            "enabled": bool(row["enabled"]),
            "priority": row["priority"],
            "tier": row["tier"],
            "health_score": row["health_score"],
            "china_available": bool(row["china_available"]),
            "updated_at": row["updated_at"],
            "rate_limited_until": row["rate_limited_until"],
            "rate_limit_count": row["rate_limit_count"] or 0,
            "last_probed_at": row["last_probed_at"],
        }

    @staticmethod
    def _split_csv(value: str | None) -> list[str]:
        return [item for item in value.split(",") if item] if value else []

    @staticmethod
    def _sort_key(model: dict[str, Any]) -> tuple[int, float, float]:
        try:
            priority = int(model.get("priority") or 99)
        except (TypeError, ValueError):
            priority = 99
        health = float(model.get("health_score") or 0.0)
        cost = float(model.get("input_cost") or 0.0) + float(model.get("output_cost") or 0.0)
        return (priority, -health, cost)
