from __future__ import annotations

import hashlib
import html
import math
import re
import uuid
from datetime import datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import delete, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import (
    CALIBRATION_EXPERIMENT_METRICS_DAILY,
    CALIBRATION_EXPERIMENT_PLANS,
    CALIBRATION_EXPERIMENTS,
    Database,
    utc_now_ms,
)
from .errors import ApiError

MODE_CANARY = "CANARY"
MODE_OBSERVATION = "OBSERVATION"

STATUS_PENDING = "PENDING"
STATUS_RUNNING = "RUNNING"
STATUS_COMPLETED = "COMPLETED"
STATUS_ROLLED_BACK = "ROLLED_BACK"
STATUS_CANCELLED = "CANCELLED"
STATUS_FAILED = "FAILED"
STATUS_PROMOTED = "PROMOTED"

VARIANT_CONTROL = "CONTROL"
VARIANT_TREATMENT = "TREATMENT"
VARIANT_OBSERVATION = "OBSERVATION"
ACTIVE_SLOT = "ACTIVE"

SCHEDULING_WEIGHT = re.compile(r"^scheduling\.([a-z0-9_]+)\.weight$")
OBSERVATION_PARAMETERS = {
    "relay.upstream-concurrency.max-requests",
    "relay.context.recent-messages",
    "scheduling.traffic_performance.weight",
    "relay.alert.queue-rejection-rate",
    "relay.alert.entry-rate-limit-rate",
    "relay.alert.upstream-429-rate",
    "relay.alert.switch-rate",
    "relay.alert.upstream-error-rate",
    "relay.alert.minimum-samples",
    "relay.governance.traffic-retention-days",
}
WEIGHT_EPSILON = 1.0e-9
MAX_NOTES_LENGTH = 512
MAX_LIST_SIZE = 100
MAX_ERROR_LENGTH = 512


def _round4(value: float) -> float:
    if not math.isfinite(value):
        return 0.0
    return math.floor(value * 10_000.0 + 0.5) / 10_000.0


def _format_value(value: float) -> str:
    return f"{float(value):.4f}"


def _truncate(value: Any, limit: int) -> str:
    if value is None:
        return ""
    trimmed = str(value).strip()
    return trimmed if len(trimmed) <= limit else trimmed[:limit]


def _metric_hash(experiment_id: str, variant: str, day: str) -> str:
    source = f"{experiment_id}\x00{variant}\x00{day}".encode()
    return hashlib.sha256(source).hexdigest()


def _variant_metrics(variant: str, values: list[int]) -> dict[str, Any]:
    attempts, successes, failures, rate_limited, total_latency = values
    attempts = max(0, attempts)
    successes = max(0, successes)
    failures = max(0, failures)
    rate_limited = max(0, rate_limited)
    total_latency = max(0, total_latency)
    return {
        "variant": variant,
        "attempts": attempts,
        "successes": successes,
        "failures": failures,
        "rateLimited": rate_limited,
        "totalLatencyMillis": total_latency,
        "successRate": 0.0 if attempts == 0 else _round4(successes / attempts),
        "failureRate": 0.0 if attempts == 0 else _round4(failures / attempts),
        "rateLimitRate": 0.0 if attempts == 0 else _round4(rate_limited / attempts),
        "averageLatencyMillis": 0.0 if attempts == 0 else _round4(total_latency / attempts),
    }


class CalibrationService:
    """校准实验、指标、计划与复盘（对应旧 CalibrationExperiment*Service）。"""

    def __init__(
        self,
        database: Database,
        settings: Settings,
        rules: Any,
        alerts: Any | None = None,
        locks: Any | None = None,
        audit: Any | None = None,
    ) -> None:
        self.database = database
        self.settings = settings
        self.rules = rules
        self.alerts = alerts
        self.locks = locks
        self.audit = audit

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _now_local(self) -> datetime:
        return datetime.now(self._tz()).replace(tzinfo=None)

    def _to_ms(self, value: datetime) -> int:
        aware = value.replace(tzinfo=self._tz()) if value.tzinfo is None else value
        return int(aware.timestamp() * 1000)

    def _from_ms(self, value: Any) -> datetime | None:
        if value is None:
            return None
        return datetime.fromtimestamp(int(value) / 1000, tz=self._tz()).replace(tzinfo=None)

    def _iso(self, value: Any) -> str | None:
        if value is None:
            return None
        if isinstance(value, (int, float)):
            value = self._from_ms(value)
        if isinstance(value, datetime):
            return value.replace(tzinfo=None).isoformat(timespec="seconds")
        return str(value)

    def _parse_scheduled_at(self, raw: Any) -> datetime | None:
        if raw is None:
            return None
        if isinstance(raw, datetime):
            value = raw
        elif isinstance(raw, str) and raw.strip():
            text = raw.strip()
            if text.endswith("Z"):
                text = text[:-1] + "+00:00"
            try:
                value = datetime.fromisoformat(text)
            except ValueError as exc:
                raise ApiError.bad_request("scheduledAt 必须为 ISO-8601 时间") from exc
        else:
            raise ApiError.bad_request("scheduledAt 必须为 ISO-8601 时间")
        if value.tzinfo is not None:
            value = value.astimezone(self._tz()).replace(tzinfo=None)
        return value.replace(microsecond=0)

    def _active_alert_count(self) -> int:
        if self.alerts is None:
            return 0
        try:
            return sum(1 for item in self.alerts.statuses() if item.get("active"))
        except Exception:
            return 0

    def _fresh_rule(self, rule_name: str) -> dict[str, Any]:
        if hasattr(self.rules, "_invalidate"):
            self.rules._invalidate()
        return self.rules.get_rule(rule_name)

    def _require_experiment(self, experiment_id: str | None) -> dict[str, Any]:
        if experiment_id is None or not str(experiment_id).strip():
            raise ApiError.bad_request("实验 ID 不能为空")
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENTS).where(
                        CALIBRATION_EXPERIMENTS.c.id == str(experiment_id).strip()
                    )
                )
                .mappings()
                .first()
            )
        if row is None:
            raise ApiError.not_found("校准实验不存在")
        return dict(row)

    def _require_plan(self, plan_id: str | None) -> dict[str, Any]:
        if plan_id is None or not str(plan_id).strip():
            raise ApiError.bad_request("计划 ID 不能为空")
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENT_PLANS).where(
                        CALIBRATION_EXPERIMENT_PLANS.c.id == str(plan_id).strip()
                    )
                )
                .mappings()
                .first()
            )
        if row is None:
            raise ApiError.not_found("校准实验计划不存在")
        return dict(row)

    def _active_experiment(self) -> dict[str, Any] | None:
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENTS).where(
                        CALIBRATION_EXPERIMENTS.c.active_slot == ACTIVE_SLOT
                    )
                )
                .mappings()
                .first()
            )
        return dict(row) if row is not None else None

    # ------------------------------------------------------------- runtime hooks
    def assign(
        self, api_key_id: str | None, pool: str | None, request_type: str | None
    ) -> tuple[str, str] | None:
        try:
            experiment = self._active_experiment()
            if experiment is None:
                return None
            if experiment["mode"] == MODE_OBSERVATION:
                return experiment["id"], VARIANT_OBSERVATION
            from .scheduling import RULE_DEFAULT_WEIGHTS, SchedulingContext

            target_rule = experiment.get("target_rule") or ""
            context = SchedulingContext(
                pool=pool or "",
                api_key_id=api_key_id or "",
                token_estimate=0,
                required_priority=0,
                request_weight=1.0,
                required_context_tokens=1,
                request_type=request_type or "STANDARD",
            )
            resolved = self.rules.resolve(
                target_rule, float(RULE_DEFAULT_WEIGHTS.get(target_rule, 0.0)), context
            )
            variant = VARIANT_TREATMENT if resolved.get("canaryApplied") else VARIANT_CONTROL
            return experiment["id"], variant
        except Exception:
            return None

    def record_attempt(
        self,
        experiment_id: str | None,
        variant: str | None,
        success: bool,
        latency_millis: int,
        error_code: str | None = None,
        upstream_status: int | None = None,
    ) -> None:
        if not experiment_id or not variant:
            return
        normalized_variant = self._normalize_variant(variant)
        safe_latency = max(0, int(latency_millis or 0))
        status = int(upstream_status) if upstream_status is not None else None
        rate_limited = status == 429 or str(error_code or "").strip().lower() == "rate_limited"
        day = self._now_local().date().isoformat()
        now_ms = utc_now_ms()
        table = CALIBRATION_EXPERIMENT_METRICS_DAILY
        where = (
            table.c.experiment_id == experiment_id,
            table.c.variant == normalized_variant,
            table.c.date == day,
        )
        try:
            with self.database.engine.begin() as conn:

                def increment() -> int:
                    result = conn.execute(
                        update(table)
                        .where(*where)
                        .values(
                            attempts=table.c.attempts + 1,
                            successes=table.c.successes + (1 if success else 0),
                            failures=table.c.failures + (0 if success else 1),
                            rate_limited=table.c.rate_limited + (1 if rate_limited else 0),
                            total_latency_millis=table.c.total_latency_millis + safe_latency,
                            last_updated_at=now_ms,
                        )
                    )
                    return int(result.rowcount or 0)

                if increment() == 0:
                    try:
                        with conn.begin_nested():
                            conn.execute(
                                table.insert().values(
                                    id=_metric_hash(experiment_id, normalized_variant, day),
                                    experiment_id=experiment_id,
                                    variant=normalized_variant,
                                    date=day,
                                    attempts=0,
                                    successes=0,
                                    failures=0,
                                    rate_limited=0,
                                    total_latency_millis=0,
                                    last_updated_at=now_ms,
                                )
                            )
                    except IntegrityError:
                        pass
                    increment()
        except Exception:
            pass

    def metrics(self, experiment_id: str | None) -> dict[str, dict[str, Any]]:
        control = [0, 0, 0, 0, 0]
        treatment = [0, 0, 0, 0, 0]
        observation = [0, 0, 0, 0, 0]
        if experiment_id and str(experiment_id).strip():
            with self.database.engine.connect() as conn:
                rows = (
                    conn.execute(
                        select(CALIBRATION_EXPERIMENT_METRICS_DAILY).where(
                            CALIBRATION_EXPERIMENT_METRICS_DAILY.c.experiment_id
                            == str(experiment_id)
                        )
                    )
                    .mappings()
                    .all()
                )
            for row in rows:
                variant = self._normalize_variant(row["variant"])
                target = {
                    VARIANT_CONTROL: control,
                    VARIANT_TREATMENT: treatment,
                    VARIANT_OBSERVATION: observation,
                }.get(variant)
                if target is None:
                    continue
                target[0] += int(row["attempts"] or 0)
                target[1] += int(row["successes"] or 0)
                target[2] += int(row["failures"] or 0)
                target[3] += int(row["rate_limited"] or 0)
                target[4] += int(row["total_latency_millis"] or 0)
        return {
            "control": _variant_metrics(VARIANT_CONTROL, control),
            "treatment": _variant_metrics(VARIANT_TREATMENT, treatment),
            "observation": _variant_metrics(VARIANT_OBSERVATION, observation),
        }

    # ------------------------------------------------------------- normalizing
    @staticmethod
    def _normalize_variant(value: Any) -> str:
        if value is None or not str(value).strip():
            return VARIANT_OBSERVATION
        return str(value).strip().upper()[:32]

    @staticmethod
    def _normalize_mode(raw_mode: Any) -> str:
        if raw_mode is None or not str(raw_mode).strip():
            return MODE_CANARY
        mode = str(raw_mode).strip().upper()
        if mode not in (MODE_CANARY, MODE_OBSERVATION):
            raise ApiError.bad_request("mode 仅支持 CANARY 或 OBSERVATION")
        return mode

    @staticmethod
    def _normalize_parameter(raw_parameter: Any) -> str:
        if raw_parameter is None or not str(raw_parameter).strip():
            raise ApiError.bad_request("parameter 不能为空")
        parameter = str(raw_parameter).strip().lower()
        if len(parameter) > 128:
            raise ApiError.bad_request("parameter 过长")
        return parameter

    def normalize_spec(self, body: Any) -> dict[str, Any]:
        if not isinstance(body, dict):
            raise ApiError.bad_request("实验配置不能为空")
        s = self.settings
        mode = self._normalize_mode(body.get("mode"))
        parameter = self._normalize_parameter(body.get("parameter"))
        raw_candidate = body.get("candidateValue")
        if raw_candidate is None or isinstance(raw_candidate, bool):
            raise ApiError.bad_request("candidateValue 必须是有限数值")
        try:
            candidate = float(raw_candidate)
        except (TypeError, ValueError) as exc:
            raise ApiError.bad_request("candidateValue 必须是有限数值") from exc
        if not math.isfinite(candidate):
            raise ApiError.bad_request("candidateValue 必须是有限数值")
        if candidate < 0.0:
            raise ApiError.bad_request("candidateValue 不能小于 0")
        if mode == MODE_CANARY and candidate > 100.0:
            raise ApiError.bad_request("CANARY candidateValue 必须在 0 到 100 之间")
        if mode == MODE_CANARY:
            if not SCHEDULING_WEIGHT.match(parameter):
                raise ApiError.bad_request("CANARY 仅支持 scheduling.<rule>.weight")
        elif parameter not in OBSERVATION_PARAMETERS and not SCHEDULING_WEIGHT.match(parameter):
            raise ApiError.bad_request("OBSERVATION 仅支持校准报告中的已知参数")

        max_duration = max(1, int(s.relay_calibration_experiment_max_duration_minutes))
        default_duration = max(
            1, min(max_duration, int(s.relay_calibration_experiment_default_duration_minutes))
        )
        raw_duration = body.get("durationMinutes")
        if raw_duration is None:
            duration = default_duration
        elif isinstance(raw_duration, bool) or not isinstance(raw_duration, (int, float)):
            raise ApiError.bad_request(f"durationMinutes 必须在 1 到 {max_duration} 之间")
        else:
            duration = int(raw_duration)
        if duration < 1 or duration > max_duration:
            raise ApiError.bad_request(f"durationMinutes 必须在 1 到 {max_duration} 之间")

        floor = max(1, int(s.relay_calibration_experiment_min_samples_floor))
        default_samples = max(floor, int(s.relay_calibration_experiment_default_min_samples))
        raw_samples = body.get("minSamples")
        if raw_samples is None:
            min_samples = default_samples
        elif isinstance(raw_samples, bool) or not isinstance(raw_samples, (int, float)):
            raise ApiError.bad_request(f"minSamples 必须在 {floor} 到 1000000 之间")
        else:
            min_samples = int(raw_samples)
        if min_samples < floor or min_samples > 1_000_000:
            raise ApiError.bad_request(f"minSamples 必须在 {floor} 到 1000000 之间")

        max_percent = max(1, min(100, int(s.relay_calibration_experiment_max_canary_percent)))
        default_percent = max(
            1, min(max_percent, int(s.relay_calibration_experiment_default_canary_percent))
        )
        if mode == MODE_CANARY:
            raw_percent = body.get("canaryPercent")
            if raw_percent is None:
                canary_percent = default_percent
            elif isinstance(raw_percent, bool) or not isinstance(raw_percent, (int, float)):
                raise ApiError.bad_request(f"canaryPercent 必须在 1 到 {max_percent} 之间")
            else:
                canary_percent = int(raw_percent)
            if canary_percent < 1 or canary_percent > max_percent:
                raise ApiError.bad_request(f"canaryPercent 必须在 1 到 {max_percent} 之间")
        else:
            canary_percent = 0

        notes = _truncate(body.get("notes"), MAX_NOTES_LENGTH)
        raw_stop_samples = body.get("stopWhenMinSamplesReached")
        stop_when = (
            bool(s.relay_calibration_experiment_default_stop_when_min_samples_reached)
            if raw_stop_samples is None
            else bool(raw_stop_samples)
        )
        raw_stop_alert = body.get("stopOnActiveAlert")
        stop_alert = (
            bool(s.relay_calibration_experiment_default_stop_on_active_alert)
            if raw_stop_alert is None
            else bool(raw_stop_alert)
        )

        def rate_threshold(field: str, raw: Any) -> float | None:
            if raw is None:
                return None
            if isinstance(raw, bool):
                raise ApiError.bad_request(field + " 必须在 0 到 1 之间")
            try:
                value = float(raw)
            except (TypeError, ValueError) as exc:
                raise ApiError.bad_request(field + " 必须在 0 到 1 之间") from exc
            if not math.isfinite(value) or value < 0.0 or value > 1.0:
                raise ApiError.bad_request(field + " 必须在 0 到 1 之间")
            return value

        raw_latency = body.get("maxLatencyIncreaseRatio")
        latency_ratio: float | None = None
        if raw_latency is not None:
            if isinstance(raw_latency, bool):
                raise ApiError.bad_request("maxLatencyIncreaseRatio 必须在 0.1 到 1000 之间")
            try:
                latency_ratio = float(raw_latency)
            except (TypeError, ValueError) as exc:
                raise ApiError.bad_request(
                    "maxLatencyIncreaseRatio 必须在 0.1 到 1000 之间"
                ) from exc
            if not math.isfinite(latency_ratio) or latency_ratio < 0.1 or latency_ratio > 1_000.0:
                raise ApiError.bad_request("maxLatencyIncreaseRatio 必须在 0.1 到 1000 之间")
        return {
            "mode": mode,
            "parameter": parameter,
            "candidateValue": candidate,
            "canaryPercent": canary_percent,
            "durationMinutes": duration,
            "minSamples": min_samples,
            "notes": notes,
            "stopWhenMinSamplesReached": stop_when,
            "stopOnActiveAlert": stop_alert,
            "maxFailureRateIncrease": rate_threshold(
                "maxFailureRateIncrease", body.get("maxFailureRateIncrease")
            ),
            "maxRateLimitRateIncrease": rate_threshold(
                "maxRateLimitRateIncrease", body.get("maxRateLimitRateIncrease")
            ),
            "maxAbsoluteFailureRate": rate_threshold(
                "maxAbsoluteFailureRate", body.get("maxAbsoluteFailureRate")
            ),
            "maxAbsoluteRateLimitRate": rate_threshold(
                "maxAbsoluteRateLimitRate", body.get("maxAbsoluteRateLimitRate")
            ),
            "maxLatencyIncreaseRatio": latency_ratio,
        }

    # ------------------------------------------------------------- experiments
    def _prepare_canary(self, spec: dict[str, Any]) -> dict[str, Any]:
        matcher = SCHEDULING_WEIGHT.match(spec["parameter"])
        if not matcher:
            raise ApiError.bad_request("CANARY 仅支持 scheduling.<rule>.weight")
        rule_name = matcher.group(1)
        current = self._fresh_rule(rule_name)
        if not current.get("enabled"):
            raise ApiError.conflict("目标调度规则已停用，禁止启动实验")
        if int(current.get("canaryPercent") or 0) > 0:
            raise ApiError.conflict("目标调度规则已有灰度配置，禁止覆盖")
        candidate = float(spec["candidateValue"])
        base_weight = float(current["baseWeight"])
        if abs(base_weight - candidate) <= WEIGHT_EPSILON:
            raise ApiError.bad_request("candidateValue 必须与当前基础权重不同")
        canary_percent = int(spec["canaryPercent"])
        return {
            "rule_name": rule_name,
            "baseline_value": _format_value(base_weight),
            "previous_overridden": bool(current.get("overridden")),
            "previous_base_weight": base_weight,
            "previous_canary_weight": current.get("canaryWeight"),
            "previous_canary_percent": current.get("canaryPercent"),
            "previous_enabled": bool(current.get("enabled")),
            "previous_description": current.get("description"),
            "applied_base_weight": base_weight,
            "applied_canary_weight": candidate,
            "applied_canary_percent": canary_percent,
            "canary_percent": canary_percent,
        }

    def start(self, body: Any, created_by: str | None) -> dict[str, Any]:
        return self._start_internal(body, created_by, None)

    def start_for_plan(
        self, body: Any, created_by: str | None, plan_id: str | None
    ) -> dict[str, Any]:
        if plan_id is None or not str(plan_id).strip():
            raise ApiError.bad_request("计划 ID 不能为空")
        return self._start_internal(body, created_by, str(plan_id).strip())

    def _start_internal(
        self, body: Any, created_by: str | None, plan_id: str | None
    ) -> dict[str, Any]:
        spec = self.normalize_spec(body)
        if self._active_alert_count() > 0:
            raise ApiError.conflict("存在激活告警，禁止启动校准实验")
        if self._active_experiment() is not None:
            raise ApiError.conflict("已有运行中的校准实验")
        canary: dict[str, Any] | None = None
        if spec["mode"] == MODE_CANARY:
            canary = self._prepare_canary(spec)
        now = self._now_local()
        now_ms = self._to_ms(now)
        experiment_id = str(uuid.uuid4())
        values: dict[str, Any] = {
            "id": experiment_id,
            "version": 0,
            "mode": spec["mode"],
            "parameter": spec["parameter"],
            "target_rule": canary["rule_name"] if canary else None,
            "baseline_value": canary["baseline_value"] if canary else None,
            "candidate_value": _format_value(spec["candidateValue"]),
            "canary_percent": canary["canary_percent"] if canary else 0,
            "duration_minutes": spec["durationMinutes"],
            "min_samples": spec["minSamples"],
            "plan_id": plan_id,
            "stop_on_active_alert": spec["stopOnActiveAlert"],
            "stop_when_min_samples_reached": spec["stopWhenMinSamplesReached"],
            "max_failure_rate_increase": spec["maxFailureRateIncrease"],
            "max_rate_limit_rate_increase": spec["maxRateLimitRateIncrease"],
            "max_absolute_failure_rate": spec["maxAbsoluteFailureRate"],
            "max_absolute_rate_limit_rate": spec["maxAbsoluteRateLimitRate"],
            "max_latency_increase_ratio": spec["maxLatencyIncreaseRatio"],
            "status": STATUS_RUNNING,
            "active_slot": ACTIVE_SLOT,
            "previous_overridden": canary["previous_overridden"] if canary else False,
            "previous_base_weight": canary["previous_base_weight"] if canary else None,
            "previous_canary_weight": canary["previous_canary_weight"] if canary else None,
            "previous_canary_percent": canary["previous_canary_percent"] if canary else None,
            "previous_enabled": canary["previous_enabled"] if canary else None,
            "previous_description": canary["previous_description"] if canary else None,
            "applied_base_weight": canary["applied_base_weight"] if canary else None,
            "applied_canary_weight": canary["applied_canary_weight"] if canary else None,
            "applied_canary_percent": canary["applied_canary_percent"] if canary else None,
            "created_by": _truncate(created_by, 64),
            "notes": spec["notes"],
            "created_at": now_ms,
            "started_at": now_ms,
            "ends_at": self._to_ms(now + timedelta(minutes=spec["durationMinutes"])),
            "ended_at": None,
            "promoted_at": None,
        }
        try:
            with self.database.engine.begin() as conn:
                conn.execute(CALIBRATION_EXPERIMENTS.insert().values(**values))
        except IntegrityError as exc:
            raise ApiError.conflict("已有运行中的校准实验") from exc
        if canary is not None:
            try:
                self.rules.upsert_rule(
                    canary["rule_name"],
                    {
                        "baseWeight": canary["applied_base_weight"],
                        "canaryWeight": canary["applied_canary_weight"],
                        "canaryPercent": canary["applied_canary_percent"],
                        "enabled": True,
                        "description": "calibration experiment " + experiment_id,
                    },
                )
            except Exception:
                with self.database.engine.begin() as conn:
                    conn.execute(
                        delete(CALIBRATION_EXPERIMENTS).where(
                            CALIBRATION_EXPERIMENTS.c.id == experiment_id
                        )
                    )
                raise
        return self.report(self._require_experiment(experiment_id))

    def list_experiments(self, requested_limit: int | None = None) -> list[dict[str, Any]]:
        limit = (
            50
            if requested_limit is None or requested_limit <= 0
            else min(MAX_LIST_SIZE, int(requested_limit))
        )
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENTS)
                    .order_by(CALIBRATION_EXPERIMENTS.c.started_at.desc())
                    .limit(limit)
                )
                .mappings()
                .all()
            )
        return [self.report(dict(row)) for row in rows]

    def get(self, experiment_id: str) -> dict[str, Any]:
        return self.report(self._require_experiment(experiment_id))

    def evaluate(self, experiment_id: str) -> dict[str, Any]:
        return self._evaluate_row(self._require_experiment(experiment_id), self._now_local())

    def evaluate_running(self) -> dict[str, Any] | None:
        row = self._active_experiment()
        if row is None:
            return None
        return self._evaluate_row(row, self._now_local())

    def _guardrails(self, row: dict[str, Any]) -> dict[str, Any]:
        s = self.settings
        floor = max(1, int(s.relay_calibration_experiment_min_samples_floor))
        guardrail_samples = max(1, min(int(row["min_samples"]), floor))
        return {
            "guardrailMinSamples": guardrail_samples,
            "maxFailureRateIncrease": float(row["max_failure_rate_increase"])
            if row.get("max_failure_rate_increase") is not None
            else float(s.relay_calibration_experiment_max_failure_rate_increase),
            "maxRateLimitRateIncrease": float(row["max_rate_limit_rate_increase"])
            if row.get("max_rate_limit_rate_increase") is not None
            else float(s.relay_calibration_experiment_max_rate_limit_rate_increase),
            "maxAbsoluteFailureRate": float(row["max_absolute_failure_rate"])
            if row.get("max_absolute_failure_rate") is not None
            else float(s.relay_calibration_experiment_max_absolute_failure_rate),
            "maxAbsoluteRateLimitRate": float(row["max_absolute_rate_limit_rate"])
            if row.get("max_absolute_rate_limit_rate") is not None
            else float(s.relay_calibration_experiment_max_absolute_rate_limit_rate),
            "maxLatencyIncreaseRatio": float(row["max_latency_increase_ratio"])
            if row.get("max_latency_increase_ratio") is not None
            else float(s.relay_calibration_experiment_max_latency_increase_ratio),
        }

    def _effective_stop_alert(self, row: dict[str, Any]) -> bool:
        value = row.get("stop_on_active_alert")
        if value is None:
            return bool(self.settings.relay_calibration_experiment_default_stop_on_active_alert)
        return bool(value)

    def _effective_stop_samples(self, row: dict[str, Any]) -> bool:
        value = row.get("stop_when_min_samples_reached")
        if value is None:
            return bool(
                self.settings.relay_calibration_experiment_default_stop_when_min_samples_reached
            )
        return bool(value)

    def report(self, row: dict[str, Any]) -> dict[str, Any]:
        return {
            "id": row["id"],
            "mode": row["mode"],
            "parameter": row["parameter"],
            "targetRule": row.get("target_rule"),
            "baselineValue": row.get("baseline_value"),
            "candidateValue": row["candidate_value"],
            "canaryPercent": int(row["canary_percent"] or 0),
            "durationMinutes": int(row["duration_minutes"]),
            "minSamples": int(row["min_samples"]),
            "status": row["status"],
            "outcome": row.get("outcome"),
            "decisionReason": row.get("decision_reason"),
            "canaryActive": row["mode"] == MODE_CANARY and row["status"] == STATUS_RUNNING,
            "createdBy": row.get("created_by") or "",
            "notes": row.get("notes") or "",
            "createdAt": self._iso(row.get("created_at")),
            "startedAt": self._iso(row.get("started_at")),
            "endsAt": self._iso(row.get("ends_at")),
            "endedAt": self._iso(row.get("ended_at")),
            "promotedAt": self._iso(row.get("promoted_at")),
            "metrics": self.metrics(row["id"]),
            "guardrails": self._guardrails(row),
            "planId": row.get("plan_id"),
            "stopOnActiveAlert": self._effective_stop_alert(row),
            "stopWhenMinSamplesReached": self._effective_stop_samples(row),
        }

    def _has_samples(self, metrics: dict[str, Any], minimum: int) -> bool:
        return int(metrics.get("attempts") or 0) >= max(1, int(minimum))

    def _guardrail_breach(
        self, row: dict[str, Any], metrics_snapshot: dict[str, Any], active_alerts: int
    ) -> str | None:
        guardrails = self._guardrails(row)
        if self._effective_stop_alert(row) and active_alerts > 0:
            return "active_alert_during_experiment"
        guardrail_samples = int(guardrails["guardrailMinSamples"])
        reasons: list[str] = []
        if row["mode"] == MODE_CANARY:
            control = metrics_snapshot["control"]
            treatment = metrics_snapshot["treatment"]
            if not self._has_samples(control, guardrail_samples) or not self._has_samples(
                treatment, guardrail_samples
            ):
                return None
            if treatment["failureRate"] > control["failureRate"] + guardrails[
                "maxFailureRateIncrease"
            ] or (treatment["failureRate"] > guardrails["maxAbsoluteFailureRate"]):
                reasons.append("treatment_failure_rate_guardrail")
            if treatment["rateLimitRate"] > control["rateLimitRate"] + guardrails[
                "maxRateLimitRateIncrease"
            ] or (treatment["rateLimitRate"] > guardrails["maxAbsoluteRateLimitRate"]):
                reasons.append("treatment_rate_limit_guardrail")
            if control["averageLatencyMillis"] > 0.0 and treatment["averageLatencyMillis"] > (
                control["averageLatencyMillis"] * guardrails["maxLatencyIncreaseRatio"]
            ):
                reasons.append("treatment_latency_guardrail")
        else:
            observation = metrics_snapshot["observation"]
            if not self._has_samples(observation, guardrail_samples):
                return None
            if observation["failureRate"] > guardrails["maxAbsoluteFailureRate"]:
                reasons.append("observation_failure_rate_guardrail")
            if observation["rateLimitRate"] > guardrails["maxAbsoluteRateLimitRate"]:
                reasons.append("observation_rate_limit_guardrail")
        return ",".join(reasons) if reasons else None

    def _matches_applied(self, row: dict[str, Any], current: dict[str, Any]) -> bool:
        if (
            not current.get("overridden")
            or not current.get("enabled")
            or row.get("applied_base_weight") is None
            or row.get("applied_canary_weight") is None
            or row.get("applied_canary_percent") is None
        ):
            return False
        base_matches = (
            abs(float(current["baseWeight"]) - float(row["applied_base_weight"])) <= WEIGHT_EPSILON
        )
        canary_matches = (
            current.get("canaryWeight") is not None
            and abs(float(current["canaryWeight"]) - float(row["applied_canary_weight"]))
            <= WEIGHT_EPSILON
        )
        percent_matches = int(current["canaryPercent"]) == int(row["applied_canary_percent"])
        description_matches = ("calibration experiment " + str(row["id"])) == str(
            current.get("description")
        )
        return base_matches and canary_matches and percent_matches and description_matches

    def _restore_rule_if_unchanged(self, row: dict[str, Any]) -> bool:
        current = self._fresh_rule(row["target_rule"])
        if not self._matches_applied(row, current):
            return False
        if not row.get("previous_overridden"):
            self.rules.reset_rule(row["target_rule"])
        else:
            self.rules.upsert_rule(
                row["target_rule"],
                {
                    "baseWeight": row.get("previous_base_weight"),
                    "canaryWeight": row.get("previous_canary_weight"),
                    "canaryPercent": row.get("previous_canary_percent") or 0,
                    "enabled": bool(row.get("previous_enabled")),
                    "description": row.get("previous_description"),
                },
            )
        return True

    def _finish(
        self,
        row: dict[str, Any],
        status: str,
        outcome: str,
        reason: str,
        now: datetime,
    ) -> str:
        if row["mode"] == MODE_CANARY and not self._restore_rule_if_unchanged(row):
            self._mark_rule_drift(row, now, "scheduling_rule_modified_during_experiment")
            return "rule_drift_detected"
        now_ms = self._to_ms(now)
        values = {
            "status": status,
            "outcome": outcome,
            "decision_reason": reason,
            "active_slot": None,
            "ended_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENTS)
                .where(CALIBRATION_EXPERIMENTS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return "rollback" if status == STATUS_ROLLED_BACK else "complete"

    def _mark_rule_drift(self, row: dict[str, Any], now: datetime, reason: str) -> None:
        now_ms = self._to_ms(now)
        values = {
            "status": STATUS_FAILED,
            "outcome": "rule_drift_detected",
            "decision_reason": reason,
            "active_slot": None,
            "ended_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENTS)
                .where(CALIBRATION_EXPERIMENTS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)

    def _evaluate_row(self, row: dict[str, Any], now: datetime) -> dict[str, Any]:
        if row["status"] != STATUS_RUNNING:
            return {"report": self.report(row), "changed": False, "transitionAction": None}
        metrics_snapshot = self.metrics(row["id"])
        guardrail_reason = self._guardrail_breach(row, metrics_snapshot, self._active_alert_count())
        if guardrail_reason is not None:
            action = self._finish(
                row, STATUS_ROLLED_BACK, "guardrail_breach", guardrail_reason, now
            )
            return {"report": self.report(row), "changed": True, "transitionAction": action}
        if self._effective_stop_samples(row):
            if row["mode"] == MODE_CANARY:
                enough = self._has_samples(
                    metrics_snapshot["control"], int(row["min_samples"])
                ) and self._has_samples(metrics_snapshot["treatment"], int(row["min_samples"]))
                if enough:
                    action = self._finish(
                        row,
                        STATUS_COMPLETED,
                        "candidate_eligible_for_review",
                        "target_samples_reached",
                        now,
                    )
                    return {"report": self.report(row), "changed": True, "transitionAction": action}
            elif self._has_samples(metrics_snapshot["observation"], int(row["min_samples"])):
                action = self._finish(
                    row,
                    STATUS_COMPLETED,
                    "observation_completed",
                    "target_samples_reached",
                    now,
                )
                return {"report": self.report(row), "changed": True, "transitionAction": action}
        ends_at = self._from_ms(row["ends_at"])
        if ends_at is None or not now < ends_at:
            if row["mode"] == MODE_CANARY:
                enough = self._has_samples(
                    metrics_snapshot["control"], int(row["min_samples"])
                ) and self._has_samples(metrics_snapshot["treatment"], int(row["min_samples"]))
                if enough:
                    action = self._finish(
                        row,
                        STATUS_COMPLETED,
                        "candidate_eligible_for_review",
                        "target_samples_reached_and_guardrails_passed",
                        now,
                    )
                else:
                    action = self._finish(
                        row,
                        STATUS_COMPLETED,
                        "inconclusive_insufficient_samples",
                        "duration_elapsed_before_min_samples",
                        now,
                    )
                return {"report": self.report(row), "changed": True, "transitionAction": action}
            enough = self._has_samples(metrics_snapshot["observation"], int(row["min_samples"]))
            if enough:
                action = self._finish(
                    row,
                    STATUS_COMPLETED,
                    "observation_completed",
                    "observation_window_clean",
                    now,
                )
            else:
                action = self._finish(
                    row,
                    STATUS_COMPLETED,
                    "inconclusive_insufficient_samples",
                    "duration_elapsed_before_min_samples",
                    now,
                )
            return {"report": self.report(row), "changed": True, "transitionAction": action}
        return {"report": self.report(row), "changed": False, "transitionAction": None}

    def stop(self, experiment_id: str, reason: str | None) -> dict[str, Any]:
        row = self._require_experiment(experiment_id)
        if row["status"] != STATUS_RUNNING:
            raise ApiError.conflict("实验已结束，不能重复停止")
        now = self._now_local()
        safe_reason = _truncate(reason, MAX_NOTES_LENGTH) or "manual_stop"
        if row["mode"] == MODE_CANARY and not self._restore_rule_if_unchanged(row):
            self._mark_rule_drift(row, now, "manual_stop_preserved_external_rule_change")
            return self.report(row)
        now_ms = self._to_ms(now)
        values = {
            "status": STATUS_CANCELLED,
            "outcome": "manual_cancelled",
            "decision_reason": safe_reason,
            "active_slot": None,
            "ended_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENTS)
                .where(CALIBRATION_EXPERIMENTS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return self.report(row)

    def promote(self, experiment_id: str) -> dict[str, Any]:
        row = self._require_experiment(experiment_id)
        if (
            row["mode"] != MODE_CANARY
            or row["status"] != STATUS_COMPLETED
            or row.get("outcome") != "candidate_eligible_for_review"
        ):
            raise ApiError.conflict("仅已安全完成且候选值可复核的 CANARY 实验可采纳")
        if self._active_alert_count() > 0:
            raise ApiError.conflict("存在激活告警，禁止采纳实验候选值")
        try:
            candidate = float(row["candidate_value"])
        except (TypeError, ValueError) as exc:
            raise ApiError.conflict("实验候选值无法解析") from exc
        if not math.isfinite(candidate):
            raise ApiError.conflict("实验候选值无法解析")
        self.rules.upsert_rule(
            row["target_rule"],
            {
                "baseWeight": candidate,
                "canaryWeight": None,
                "canaryPercent": 0,
                "enabled": True,
                "description": "promoted calibration experiment " + row["id"],
            },
        )
        now = self._now_local()
        now_ms = self._to_ms(now)
        values = {
            "status": STATUS_PROMOTED,
            "outcome": "candidate_promoted",
            "decision_reason": "manual_promotion_after_experiment",
            "promoted_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENTS)
                .where(CALIBRATION_EXPERIMENTS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return self.report(row)

    # ---------------------------------------------------------------- reviews
    def compare(self, from_id: str | None, to_id: str | None) -> dict[str, Any]:
        if not from_id or not str(from_id).strip() or not to_id or not str(to_id).strip():
            raise ApiError.bad_request("from 和 to 不能为空")
        if str(from_id).strip() == str(to_id).strip():
            raise ApiError.bad_request("对比实验不能相同")
        left = self.get(str(from_id).strip())
        right = self.get(str(to_id).strip())
        return self.compare_reports(left, right)

    def compare_reports(self, left: dict[str, Any], right: dict[str, Any]) -> dict[str, Any]:
        def delta(a: dict[str, Any], b: dict[str, Any]) -> dict[str, Any]:
            return {
                "attemptsDelta": int(b["attempts"]) - int(a["attempts"]),
                "successesDelta": int(b["successes"]) - int(a["successes"]),
                "failuresDelta": int(b["failures"]) - int(a["failures"]),
                "rateLimitedDelta": int(b["rateLimited"]) - int(a["rateLimited"]),
                "successRateDelta": _round4(float(b["successRate"]) - float(a["successRate"])),
                "failureRateDelta": _round4(float(b["failureRate"]) - float(a["failureRate"])),
                "rateLimitRateDelta": _round4(
                    float(b["rateLimitRate"]) - float(a["rateLimitRate"])
                ),
                "averageLatencyMillisDelta": _round4(
                    float(b["averageLatencyMillis"]) - float(a["averageLatencyMillis"])
                ),
            }

        def effect(report: dict[str, Any]) -> dict[str, Any]:
            if report["mode"] != MODE_CANARY:
                return {
                    "eligibleForReview": False,
                    "treatmentMinusControlSuccessRate": 0.0,
                    "treatmentMinusControlFailureRate": 0.0,
                    "treatmentMinusControlRateLimitRate": 0.0,
                    "treatmentToControlLatencyRatio": 0.0,
                }
            control = report["metrics"]["control"]
            treatment = report["metrics"]["treatment"]
            eligible = int(control["attempts"]) >= int(report["minSamples"]) and int(
                treatment["attempts"]
            ) >= int(report["minSamples"])
            latency_ratio = (
                0.0
                if float(control["averageLatencyMillis"]) <= 0.0
                else float(treatment["averageLatencyMillis"])
                / float(control["averageLatencyMillis"])
            )
            return {
                "eligibleForReview": eligible,
                "treatmentMinusControlSuccessRate": _round4(
                    float(treatment["successRate"]) - float(control["successRate"])
                ),
                "treatmentMinusControlFailureRate": _round4(
                    float(treatment["failureRate"]) - float(control["failureRate"])
                ),
                "treatmentMinusControlRateLimitRate": _round4(
                    float(treatment["rateLimitRate"]) - float(control["rateLimitRate"])
                ),
                "treatmentToControlLatencyRatio": _round4(latency_ratio),
            }

        return {
            "fromId": left["id"],
            "toId": right["id"],
            "fromMode": left["mode"],
            "toMode": right["mode"],
            "fromParameter": left["parameter"],
            "toParameter": right["parameter"],
            "fromStatus": left["status"],
            "toStatus": right["status"],
            "fromOutcome": left["outcome"],
            "toOutcome": right["outcome"],
            "comparable": left["mode"] == right["mode"] and left["parameter"] == right["parameter"],
            "controlDelta": delta(left["metrics"]["control"], right["metrics"]["control"]),
            "treatmentDelta": delta(left["metrics"]["treatment"], right["metrics"]["treatment"]),
            "observationDelta": delta(
                left["metrics"]["observation"], right["metrics"]["observation"]
            ),
            "fromEffect": effect(left),
            "toEffect": effect(right),
        }

    # ------------------------------------------------------------------- plans
    def _validate_scheduled_at(self, raw: Any, now: datetime) -> datetime:
        requested = self._parse_scheduled_at(raw)
        if requested is None:
            raise ApiError.bad_request("scheduledAt 不能为空")
        if requested < now:
            raise ApiError.bad_request("scheduledAt 不能早于当前时间")
        max_lead_days = int(self.settings.relay_calibration_experiment_max_plan_lead_days)
        if max_lead_days > 0 and requested > now + timedelta(days=max_lead_days):
            raise ApiError.bad_request(f"scheduledAt 最多提前 {max_lead_days} 天")
        return requested

    def _apply_plan_values(self, spec: dict[str, Any], scheduled_at: datetime) -> dict[str, Any]:
        return {
            "mode": spec["mode"],
            "parameter": spec["parameter"],
            "candidate_value": _format_value(spec["candidateValue"]),
            "canary_percent": spec["canaryPercent"],
            "duration_minutes": spec["durationMinutes"],
            "min_samples": spec["minSamples"],
            "notes": spec["notes"],
            "stop_on_active_alert": bool(spec["stopOnActiveAlert"]),
            "stop_when_min_samples_reached": bool(spec["stopWhenMinSamplesReached"]),
            "max_failure_rate_increase": spec["maxFailureRateIncrease"],
            "max_rate_limit_rate_increase": spec["maxRateLimitRateIncrease"],
            "max_absolute_failure_rate": spec["maxAbsoluteFailureRate"],
            "max_absolute_rate_limit_rate": spec["maxAbsoluteRateLimitRate"],
            "max_latency_increase_ratio": spec["maxLatencyIncreaseRatio"],
            "scheduled_at": self._to_ms(scheduled_at),
            "enabled": True,
        }

    def create_plan(self, body: Any, created_by: str | None) -> dict[str, Any]:
        normalized = self.normalize_spec(body)
        now = self._now_local()
        scheduled_at = self._validate_scheduled_at(
            body.get("scheduledAt") if isinstance(body, dict) else None, now
        )
        now_ms = self._to_ms(now)
        plan_id = str(uuid.uuid4())
        values = {
            "id": plan_id,
            "version": 0,
            **self._apply_plan_values(normalized, scheduled_at),
            "status": STATUS_PENDING,
            "experiment_id": None,
            "last_error": None,
            "created_by": _truncate(created_by, 64),
            "created_at": now_ms,
            "started_at": None,
            "ended_at": None,
            "updated_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(CALIBRATION_EXPERIMENT_PLANS.insert().values(**values))
        return self._plan_report(self._require_plan(plan_id))

    def update_plan(self, plan_id: str, body: Any) -> dict[str, Any]:
        row = self._require_plan(plan_id)
        if row["status"] != STATUS_PENDING or not row["enabled"]:
            raise ApiError.conflict("仅待运行计划可修改")
        normalized = self.normalize_spec(body)
        now = self._now_local()
        scheduled_at = self._validate_scheduled_at(
            body.get("scheduledAt") if isinstance(body, dict) else None, now
        )
        values = self._apply_plan_values(normalized, scheduled_at)
        values["updated_at"] = self._to_ms(now)
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENT_PLANS)
                .where(CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return self._plan_report(row)

    def cancel_plan(self, plan_id: str) -> dict[str, Any]:
        row = self._require_plan(plan_id)
        if row["status"] != STATUS_PENDING:
            raise ApiError.conflict("仅待运行计划可取消")
        now_ms = self._to_ms(self._now_local())
        values = {
            "status": STATUS_CANCELLED,
            "enabled": False,
            "ended_at": now_ms,
            "updated_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENT_PLANS)
                .where(CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return self._plan_report(row)

    def delete_plan(self, plan_id: str) -> None:
        row = self._require_plan(plan_id)
        if row["status"] in (
            STATUS_RUNNING,
            STATUS_COMPLETED,
            STATUS_ROLLED_BACK,
            STATUS_PROMOTED,
        ):
            raise ApiError.conflict("运行中或已产生实验结果的计划不能删除")
        with self.database.engine.begin() as conn:
            conn.execute(
                delete(CALIBRATION_EXPERIMENT_PLANS).where(
                    CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"]
                )
            )

    def _reconcile_plan(self, row: dict[str, Any], now: datetime) -> None:
        experiment_id = row.get("experiment_id")
        if not experiment_id or not str(experiment_id).strip():
            return
        try:
            experiment = self._require_experiment(experiment_id)
        except ApiError:
            return
        experiment_status = experiment.get("status")
        if not experiment_status or experiment_status == row["status"]:
            return
        if row["status"] in (STATUS_RUNNING, STATUS_COMPLETED, STATUS_CANCELLED):
            now_ms = self._to_ms(now)
            ended_at = None
            if experiment_status != STATUS_RUNNING:
                ended_at = experiment.get("ended_at") or now_ms
            values = {
                "status": experiment_status,
                "ended_at": ended_at if ended_at is not None else row.get("ended_at"),
                "updated_at": now_ms,
            }
            with self.database.engine.begin() as conn:
                conn.execute(
                    update(CALIBRATION_EXPERIMENT_PLANS)
                    .where(CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"])
                    .values(**values)
                )
            row.update(values)

    def get_plan(self, plan_id: str) -> dict[str, Any]:
        row = self._require_plan(plan_id)
        self._reconcile_plan(row, self._now_local())
        return self._plan_report(row)

    def list_plans(self, requested_limit: int | None = None) -> list[dict[str, Any]]:
        limit = (
            50
            if requested_limit is None or requested_limit <= 0
            else min(MAX_LIST_SIZE, int(requested_limit))
        )
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENT_PLANS).order_by(
                        CALIBRATION_EXPERIMENT_PLANS.c.created_at.desc()
                    )
                )
                .mappings()
                .all()
            )
        result: list[dict[str, Any]] = []
        now = self._now_local()
        for raw in rows:
            if len(result) >= limit:
                break
            row = dict(raw)
            self._reconcile_plan(row, now)
            result.append(self._plan_report(row))
        return result

    def _plan_to_spec(self, row: dict[str, Any]) -> dict[str, Any]:
        try:
            candidate = float(row["candidate_value"])
        except (TypeError, ValueError) as exc:
            raise ApiError.conflict("计划候选值无法解析") from exc
        return {
            "mode": row["mode"],
            "parameter": row["parameter"],
            "candidateValue": candidate,
            "canaryPercent": row["canary_percent"],
            "durationMinutes": row["duration_minutes"],
            "minSamples": row["min_samples"],
            "notes": row.get("notes") or "",
            "stopWhenMinSamplesReached": bool(row["stop_when_min_samples_reached"]),
            "stopOnActiveAlert": bool(row["stop_on_active_alert"]),
            "maxFailureRateIncrease": row.get("max_failure_rate_increase"),
            "maxRateLimitRateIncrease": row.get("max_rate_limit_rate_increase"),
            "maxAbsoluteFailureRate": row.get("max_absolute_failure_rate"),
            "maxAbsoluteRateLimitRate": row.get("max_absolute_rate_limit_rate"),
            "maxLatencyIncreaseRatio": row.get("max_latency_increase_ratio"),
        }

    def _mark_plan_running(
        self, row: dict[str, Any], experiment: dict[str, Any], now: datetime
    ) -> dict[str, Any]:
        now_ms = self._to_ms(now)
        started = self._parse_scheduled_at(experiment.get("startedAt")) or now
        values = {
            "status": STATUS_RUNNING,
            "experiment_id": experiment["id"],
            "started_at": self._to_ms(started),
            "ended_at": None,
            "last_error": None,
            "enabled": True,
            "updated_at": now_ms,
        }
        try:
            with self.database.engine.begin() as conn:
                conn.execute(
                    update(CALIBRATION_EXPERIMENT_PLANS)
                    .where(CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"])
                    .values(**values)
                )
        except IntegrityError as exc:
            raise ApiError.conflict("计划状态更新冲突") from exc
        row.update(values)
        return row

    def _mark_plan_failed(
        self, row: dict[str, Any], message: str | None, now: datetime
    ) -> dict[str, Any]:
        now_ms = self._to_ms(now)
        values = {
            "status": STATUS_FAILED,
            "last_error": _truncate(message or "计划启动失败", MAX_ERROR_LENGTH),
            "ended_at": now_ms,
            "updated_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(
                update(CALIBRATION_EXPERIMENT_PLANS)
                .where(CALIBRATION_EXPERIMENT_PLANS.c.id == row["id"])
                .values(**values)
            )
        row.update(values)
        return row

    def run_plan_now(self, plan_id: str) -> dict[str, Any]:
        row = self._require_plan(plan_id)
        if row["status"] == STATUS_RUNNING:
            raise ApiError.conflict("计划已关联运行中的实验")
        if row["status"] not in (STATUS_PENDING, STATUS_FAILED):
            raise ApiError.conflict("仅待运行或启动失败的计划可手动运行")
        now = self._now_local()
        try:
            experiment = self.start_for_plan(
                self._plan_to_spec(row), row.get("created_by"), row["id"]
            )
            self._mark_plan_running(row, experiment, now)
            return self._plan_report(row)
        except ApiError as exc:
            if not (exc.status_code == 409 and "已有运行中的校准实验" in str(exc.message)):
                self._mark_plan_failed(row, exc.message, now)
            raise

    def sync_running_plans(self) -> None:
        now = self._now_local()
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENT_PLANS).where(
                        CALIBRATION_EXPERIMENT_PLANS.c.status == STATUS_RUNNING
                    )
                )
                .mappings()
                .all()
            )
        for raw in rows:
            self._reconcile_plan(dict(raw), now)

    def run_due_plans(self, results: list[dict[str, Any]] | None = None) -> list[dict[str, Any]]:
        now = self._now_local()
        now_ms = self._to_ms(now)
        with self.database.engine.connect() as conn:
            due = (
                conn.execute(
                    select(CALIBRATION_EXPERIMENT_PLANS)
                    .where(
                        CALIBRATION_EXPERIMENT_PLANS.c.status == STATUS_PENDING,
                        CALIBRATION_EXPERIMENT_PLANS.c.enabled.is_(True),
                        CALIBRATION_EXPERIMENT_PLANS.c.scheduled_at <= now_ms,
                    )
                    .order_by(CALIBRATION_EXPERIMENT_PLANS.c.scheduled_at)
                )
                .mappings()
                .all()
            )
        output = results if results is not None else []
        for raw in due:
            row = dict(raw)
            if self._active_experiment() is not None:
                output.append(
                    {
                        "planId": row["id"],
                        "action": "DEFERRED",
                        "experimentId": None,
                        "status": row["status"],
                        "error": "已有运行中的校准实验",
                    }
                )
                continue
            try:
                experiment = self.start_for_plan(
                    self._plan_to_spec(row), row.get("created_by"), row["id"]
                )
                self._mark_plan_running(row, experiment, now)
                output.append(
                    {
                        "planId": row["id"],
                        "action": "STARTED",
                        "experimentId": experiment["id"],
                        "status": row["status"],
                        "error": None,
                    }
                )
            except ApiError as exc:
                if exc.status_code == 409 and "已有运行中的校准实验" in str(exc.message):
                    output.append(
                        {
                            "planId": row["id"],
                            "action": "DEFERRED",
                            "experimentId": None,
                            "status": row["status"],
                            "error": exc.message,
                        }
                    )
                else:
                    self._mark_plan_failed(row, exc.message, now)
                    output.append(
                        {
                            "planId": row["id"],
                            "action": "FAILED",
                            "experimentId": None,
                            "status": row["status"],
                            "error": row.get("last_error"),
                        }
                    )
            except Exception as exc:  # pragma: no cover - defensive
                self._mark_plan_failed(row, str(exc), now)
                output.append(
                    {
                        "planId": row["id"],
                        "action": "FAILED",
                        "experimentId": None,
                        "status": row["status"],
                        "error": row.get("last_error"),
                    }
                )
        return output

    def _plan_report(self, row: dict[str, Any]) -> dict[str, Any]:
        experiment_report = None
        experiment_id = row.get("experiment_id")
        if experiment_id and str(experiment_id).strip():
            try:
                experiment_report = self.get(str(experiment_id))
            except Exception:
                experiment_report = None
        return {
            "id": row["id"],
            "mode": row["mode"],
            "parameter": row["parameter"],
            "candidateValue": row["candidate_value"],
            "canaryPercent": int(row["canary_percent"] or 0),
            "durationMinutes": int(row["duration_minutes"]),
            "minSamples": int(row["min_samples"]),
            "notes": row.get("notes") or "",
            "stopOnActiveAlert": bool(row["stop_on_active_alert"]),
            "stopWhenMinSamplesReached": bool(row["stop_when_min_samples_reached"]),
            "maxFailureRateIncrease": row.get("max_failure_rate_increase"),
            "maxRateLimitRateIncrease": row.get("max_rate_limit_rate_increase"),
            "maxAbsoluteFailureRate": row.get("max_absolute_failure_rate"),
            "maxAbsoluteRateLimitRate": row.get("max_absolute_rate_limit_rate"),
            "maxLatencyIncreaseRatio": row.get("max_latency_increase_ratio"),
            "scheduledAt": self._iso(row.get("scheduled_at")),
            "enabled": bool(row["enabled"]),
            "status": row["status"],
            "experimentId": experiment_id,
            "lastError": row.get("last_error"),
            "createdBy": row.get("created_by") or "",
            "createdAt": self._iso(row.get("created_at")),
            "startedAt": self._iso(row.get("started_at")),
            "endedAt": self._iso(row.get("ended_at")),
            "updatedAt": self._iso(row.get("updated_at")),
            "experiment": experiment_report,
        }

    # --------------------------------------------------------------- scheduler
    def run_scheduled(self) -> dict[str, Any]:
        lease = None
        if self.locks is not None:
            try:
                lease = self.locks.try_acquire("calibration-experiment-evaluation", 60_000)
            except Exception:
                lease = None
            if lease is None:
                return {"skipped": True}
        transitions: list[dict[str, Any]] = []
        plan_results: list[dict[str, Any]] = []
        try:
            evaluation = self.evaluate_running()
            if evaluation and evaluation.get("changed"):
                transitions.append(evaluation)
            self.sync_running_plans()
            plan_results = self.run_due_plans()
        finally:
            if lease is not None:
                try:
                    self.locks.release(lease.lock_key, lease.owner_id)
                except Exception:
                    pass
        if self.audit is not None:
            for item in transitions:
                report = item["report"]
                action = item.get("transitionAction")
                audit_action = {
                    "rollback": "calibration_experiment.auto_rollback",
                    "complete": "calibration_experiment.auto_complete",
                    "rule_drift_detected": "calibration_experiment.auto_drift_detected",
                }.get(action, "calibration_experiment.auto_transition")
                try:
                    self.audit.record(
                        None,
                        audit_action,
                        "CALIBRATION_EXPERIMENT",
                        report["id"],
                        {
                            "mode": report["mode"],
                            "parameter": report["parameter"],
                            "status": report["status"],
                            "outcome": report["outcome"],
                            "decisionReason": report["decisionReason"],
                            "canaryPercent": report["canaryPercent"],
                            "controlAttempts": report["metrics"]["control"]["attempts"],
                            "treatmentAttempts": report["metrics"]["treatment"]["attempts"],
                            "observationAttempts": report["metrics"]["observation"]["attempts"],
                            "planId": report.get("planId"),
                        },
                    )
                except Exception:
                    pass
            for item in plan_results:
                if item.get("action") == "DEFERRED":
                    continue
                audit_action = (
                    "calibration_plan.auto_start"
                    if item.get("action") == "STARTED"
                    else "calibration_plan.auto_start_failed"
                )
                try:
                    self.audit.record(
                        None,
                        audit_action,
                        "CALIBRATION_PLAN",
                        item.get("planId"),
                        {
                            "action": item.get("action"),
                            "status": item.get("status"),
                            "experimentId": item.get("experimentId"),
                            "error": item.get("error"),
                        },
                    )
                except Exception:
                    pass
        return {
            "skipped": False,
            "transitions": transitions,
            "planResults": plan_results,
        }


class ThresholdCalibrationService:
    """阈值校准报告（对应旧 ThresholdCalibrationService）。"""

    def __init__(
        self,
        settings: Settings,
        capacity: Any,
        operations: Any,
        alerts: Any,
        governance: Any,
    ) -> None:
        self.settings = settings
        self.capacity = capacity
        self.operations = operations
        self.alerts = alerts
        self.governance = governance

    def _now_local(self) -> datetime:
        return self.capacity.traffic.now_local()

    def _confidence(self, samples: int, min_samples: int) -> str:
        if samples < min_samples:
            return "low"
        if samples >= min_samples * 5:
            return "high"
        return "medium"

    def _active_alerts(self) -> int:
        try:
            return sum(1 for item in self.alerts.statuses() if item.get("active"))
        except Exception:
            return 0

    def report(self, requested_days: int | None = None) -> dict[str, Any]:
        days = 7 if requested_days is None else int(requested_days)
        if days < 1 or days > 90:
            raise ApiError.bad_request("days 必须在 1 到 90 之间")
        metrics = self.operations.metrics_summary(days)
        events = self.operations.event_summary(days)
        capacity = self.capacity.report(days)
        governance = self.governance.report()
        active_alerts = self._active_alerts()
        s = self.settings
        min_samples = max(1, int(s.relay_alert_minimum_samples))

        recommendations: list[dict[str, Any]] = []
        recommendations.append(self._concurrency_recommendation(capacity, min_samples))
        recommendations.append(self._context_recommendation(capacity, min_samples))
        recommendations.append(self._traffic_weight_recommendation(capacity, min_samples))
        recommendations.append(
            self._rate_recommendation(
                "relay.alert.queue-rejection-rate",
                float(s.relay_alert_queue_rejection_rate),
                float(metrics["queueRejectionRate"]),
                int(metrics["upstreamAttempts"]) + int(metrics["queueRejected"]),
                min_samples,
                f"queueRejected={metrics['queueRejected']}, attempts={metrics['upstreamAttempts']}",
            )
        )
        recommendations.append(
            self._rate_recommendation(
                "relay.alert.entry-rate-limit-rate",
                float(s.relay_alert_entry_rate_limit_rate),
                float(metrics["entryRateLimitRate"]),
                int(metrics["entryRequests"]),
                min_samples,
                "entryRateLimited="
                f"{metrics['rateLimited']}, entryRequests={metrics['entryRequests']}",
            )
        )
        recommendations.append(
            self._rate_recommendation(
                "relay.alert.upstream-429-rate",
                float(s.relay_alert_upstream_429_rate),
                float(metrics["upstream429Rate"]),
                int(metrics["upstreamAttempts"]),
                min_samples,
                f"cooldowns={metrics['cooldowns']}, attempts={metrics['upstreamAttempts']}",
            )
        )
        recommendations.append(
            self._rate_recommendation(
                "relay.alert.switch-rate",
                float(s.relay_alert_switch_rate),
                float(metrics["switchRate"]),
                int(metrics["chatRequests"]),
                min_samples,
                f"switches={metrics['switches']}, chatRequests={metrics['chatRequests']}",
            )
        )
        recommendations.append(
            self._rate_recommendation(
                "relay.alert.upstream-error-rate",
                float(s.relay_alert_upstream_error_rate),
                float(metrics["upstreamErrorRate"]),
                int(metrics["upstreamAttempts"]),
                min_samples,
                "upstreamFailures="
                f"{metrics['upstreamFailures']}, attempts={metrics['upstreamAttempts']}",
            )
        )
        recommendations.append(self._minimum_samples_recommendation(metrics, min_samples, days))
        recommendations.append(self._retention_recommendation(governance, days))

        warnings: list[str] = []
        if int(events.get("failed") or 0) > 0:
            warnings.append(
                f"operational_events_failed={events['failed']}; "
                "先处理失败巡检/自愈/演练事件再应用校准建议"
            )
        if active_alerts > 0:
            warnings.append(f"active_alerts={active_alerts}; 告警激活期间禁止放宽阈值")
        datasets = governance.get("datasets") or []
        governance_total_rows = sum(int(item.get("totalRows") or 0) for item in datasets)
        governance_eligible_rows = sum(int(item.get("eligibleRows") or 0) for item in datasets)
        if governance_eligible_rows > 0:
            warnings.append(
                f"governance_eligible_rows={governance_eligible_rows}; "
                "建议先执行治理 dry-run 并评估清理"
            )
        return {
            "generatedAt": self._now_local().isoformat(timespec="seconds"),
            "windowDays": days,
            "minimumSamples": min_samples,
            "operationalMetrics": metrics,
            "operationalEvents": events,
            "activeAlerts": active_alerts,
            "governanceDatasetCount": len(datasets),
            "governanceTotalRows": governance_total_rows,
            "governanceEligibleRows": governance_eligible_rows,
            "warnings": warnings,
            "recommendations": recommendations,
        }

    @staticmethod
    def _recommendation(
        parameter: str,
        current: str,
        recommended: str,
        unit: str,
        change: bool,
        confidence: str,
        reason: str,
        evidence: str,
        apply_mode: str,
        safety_note: str,
    ) -> dict[str, Any]:
        return {
            "parameter": parameter,
            "currentValue": current,
            "recommendedValue": recommended,
            "unit": unit,
            "changeRecommended": change,
            "confidence": confidence,
            "reason": reason,
            "evidence": evidence,
            "applyMode": apply_mode,
            "safetyNote": safety_note,
        }

    def _concurrency_recommendation(
        self, capacity: dict[str, Any], min_samples: int
    ) -> dict[str, Any]:
        current = int(capacity["currentConcurrency"])
        recommended = int(capacity["recommendedConcurrency"])
        return self._recommendation(
            "relay.upstream-concurrency.max-requests",
            str(current),
            str(recommended),
            "requests",
            recommended != current,
            self._confidence(int(capacity["totalAttempts"]), min_samples),
            capacity["concurrencyRecommendationReason"],
            f"attempts={capacity['totalAttempts']}, failureRate={capacity['failureRate']}, "
            f"rateLimitedRate={capacity['rateLimitedRate']}, "
            f"avgLatencyMillis={capacity['averageLatencyMillis']}",
            "config_restart",
            "结合入口限流、上游模型 RPM 与数据库连接预算评估后逐级调整",
        )

    def _context_recommendation(self, capacity: dict[str, Any], min_samples: int) -> dict[str, Any]:
        current = int(capacity["currentRecentMessages"])
        recommended = int(capacity["recommendedRecentMessages"])
        return self._recommendation(
            "relay.context.recent-messages",
            str(current),
            str(recommended),
            "messages",
            recommended != current,
            self._confidence(int(capacity["totalQuotaRequests"]), min_samples),
            capacity["contextRecommendationReason"],
            f"totalTokens={capacity['totalTokens']}, "
            f"quotaRequests={capacity['totalQuotaRequests']}, "
            f"avgTokensPerRequest={capacity['averageTokensPerRequest']}",
            "config_restart",
            "减少上下文会降低 token 成本，但可能影响长会话质量；增加前确认上下文预算",
        )

    def _traffic_weight_recommendation(
        self, capacity: dict[str, Any], min_samples: int
    ) -> dict[str, Any]:
        current = float(capacity["currentTrafficRuleWeight"])
        recommended = float(capacity["recommendedTrafficRuleWeight"])
        return self._recommendation(
            "scheduling.traffic_performance.weight",
            _format_value(current),
            _format_value(recommended),
            "weight",
            recommended != current,
            self._confidence(
                int(capacity["totalAttempts"]),
                max(1, int(self.settings.relay_traffic_min_samples)),
            ),
            capacity["trafficRuleRecommendationReason"],
            f"trafficAttempts={capacity['totalAttempts']}, "
            f"rateLimitedRate={capacity['rateLimitedRate']}, "
            f"failureRate={capacity['failureRate']}",
            "scheduling_rule_api",
            "可通过 PUT /v1/admin/scheduling/rules/traffic_performance 灰度生效，无需重启",
        )

    def _rate_recommendation(
        self,
        parameter: str,
        current_threshold: float,
        observed_rate: float,
        samples: int,
        min_samples: int,
        evidence: str,
    ) -> dict[str, Any]:
        confidence = self._confidence(samples, min_samples)
        if samples < min_samples:
            return self._recommendation(
                parameter,
                _format_value(current_threshold),
                _format_value(current_threshold),
                "ratio",
                False,
                "low",
                "insufficient_metrics_samples",
                evidence,
                "config_restart",
                "样本不足时不调整告警阈值",
            )
        observed = _round4(observed_rate)
        if observed > current_threshold:
            return self._recommendation(
                parameter,
                _format_value(current_threshold),
                _format_value(current_threshold),
                "ratio",
                False,
                confidence,
                "observed_above_threshold_keep_strict",
                f"{evidence}, observedRate={_format_value(observed)}",
                "config_restart",
                "当前处于压力区间，禁止自动放宽阈值；先按 Runbook 排查",
            )
        if observed <= current_threshold * 0.5:
            candidate = max(current_threshold * 0.5, observed * 2.0 + 0.005)
            candidate = min(current_threshold, max(0.01, _round4(candidate)))
            if candidate < current_threshold:
                return self._recommendation(
                    parameter,
                    _format_value(current_threshold),
                    _format_value(candidate),
                    "ratio",
                    True,
                    confidence,
                    "tighten_based_on_low_observed_rate",
                    f"{evidence}, observedRate={_format_value(observed)}",
                    "config_restart",
                    "单次最多收紧 50%，调整后观察误报率",
                )
        return self._recommendation(
            parameter,
            _format_value(current_threshold),
            _format_value(current_threshold),
            "ratio",
            False,
            confidence,
            "stable",
            f"{evidence}, observedRate={_format_value(observed)}",
            "config_restart",
            "当前阈值与观测范围匹配",
        )

    def _minimum_samples_recommendation(
        self, metrics: dict[str, Any], current: int, days: int
    ) -> dict[str, Any]:
        daily_samples = max(int(metrics["entryRequests"]), int(metrics["upstreamAttempts"])) // max(
            1, days
        )
        target = current
        reason = "stable"
        if daily_samples >= 1_000 and current < 20:
            target = 20
            reason = "high_volume_noise_filter"
        elif daily_samples >= 200 and current < 10:
            target = 10
            reason = "medium_volume_noise_filter"
        elif daily_samples >= 50 and current < 7:
            target = 7
            reason = "noise_filter"
        confidence = "low" if daily_samples < 10 else ("medium" if daily_samples < 100 else "high")
        return self._recommendation(
            "relay.alert.minimum-samples",
            str(current),
            str(target),
            "samples",
            target != current,
            confidence,
            reason,
            f"dailySamples={daily_samples}, entryRequests={metrics['entryRequests']}, "
            f"upstreamAttempts={metrics['upstreamAttempts']}",
            "config_restart",
            "提高最小样本可降低低流量误报，但会延迟小样本告警",
        )

    def _retention_recommendation(self, governance: dict[str, Any], days: int) -> dict[str, Any]:
        current = max(0, int(self.settings.relay_governance_traffic_retention_days))
        recommended = current
        reason = "stable"
        if current > 0 and current < days:
            recommended = days
            reason = "retention_shorter_than_calibration_window"
        eligible = 0
        for item in governance.get("datasets") or []:
            if item.get("dataset") == "traffic":
                eligible = int(item.get("eligibleRows") or 0)
                break
        return self._recommendation(
            "relay.governance.traffic-retention-days",
            str(current),
            str(recommended),
            "days",
            recommended != current,
            "high",
            reason,
            f"requestedDays={days}, eligibleTrafficRows={eligible}",
            "config_restart",
            "保留期必须覆盖容量校准窗口；缩短前先备份并 dry-run",
        )


# --------------------------------------------------------------------- visualize
def _esc(value: Any) -> str:
    if value is None:
        return ""
    return html.escape(str(value), quote=True)


def _display(value: Any) -> str:
    if value is None or str(value).strip() == "":
        return "-"
    return str(value)


def _format_rate(value: float) -> str:
    return f"{value * 100.0:.2f}%"


def _format_signed_rate(value: float) -> str:
    return f"{value * 100.0:+.2f}%"


def _page(title: str, body: str) -> str:
    return (
        '<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8">'
        '<meta name="viewport" content="width=device-width,initial-scale=1">'
        f"<title>{_esc(title)}</title><style>"
        "body{font-family:system-ui,-apple-system,Segoe UI,sans-serif;margin:0;"
        "background:#f8fafc;color:#0f172a}"
        "main{max-width:1280px;margin:0 auto;padding:24px}"
        "h1{font-size:24px;margin:0 0 8px}h2{font-size:19px;margin:28px 0 12px}"
        "h3{font-size:15px;margin:16px 0 8px}"
        ".meta{color:#475569;font-size:13px}.grid{display:grid;"
        "grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px;margin:16px 0}"
        ".card{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:14px;"
        "box-shadow:0 1px 2px #0f172a0d}"
        ".label{font-size:12px;color:#64748b}.value{font-size:19px;font-weight:700;"
        "margin-top:4px;word-break:break-word}"
        ".panel{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:16px;"
        "overflow:auto;margin-bottom:12px}"
        "table{border-collapse:collapse;width:100%;font-size:13px}"
        "th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left;white-space:nowrap}"
        "th{color:#475569;background:#f1f5f9;font-weight:600}.muted{color:#64748b}"
        ".bad{color:#b91c1c;font-weight:600}.good{color:#047857}.warn{color:#b45309}"
        "code{background:#f1f5f9;padding:2px 6px;border-radius:4px;font-size:12px}"
        "svg{width:100%;height:auto;display:block;background:#fff;border-radius:6px}"
        "svg{width:100%;height:auto;display:block;background:#fff;border-radius:6px}"
        "</style></head><body><main>" + body + "</main></body></html>"
    )


def _card(label: str, value: Any) -> str:
    return (
        f'<div class="card"><div class="label">{_esc(label)}</div>'
        f'<div class="value">{_esc(value)}</div></div>'
    )


def _row(label: str, value: Any) -> str:
    return f"<tr><th>{_esc(label)}</th><td>{_esc(_display(value))}</td></tr>"


def _variants(report: dict[str, Any]) -> list[dict[str, Any]]:
    metrics = report["metrics"]
    return [metrics["control"], metrics["treatment"], metrics["observation"]]


def _timeline_table(report: dict[str, Any]) -> str:
    rows = [
        _row("实验 ID", report["id"]),
        _row("计划 ID", report.get("planId")),
        _row("目标规则", report.get("targetRule")),
        _row("基线值", report.get("baselineValue")),
        _row("候选值", report.get("candidateValue")),
        _row("启动者", report.get("createdBy")),
        _row("创建时间", report.get("createdAt")),
        _row("开始时间", report.get("startedAt")),
        _row("计划结束", report.get("endsAt")),
        _row("实际结束", report.get("endedAt")),
        _row("采纳时间", report.get("promotedAt")),
        _row("结论", report.get("outcome")),
        _row("决策原因", report.get("decisionReason")),
        _row("备注", report.get("notes")),
    ]
    return '<div class="panel"><table><tbody>' + "".join(rows) + "</tbody></table></div>"


def _metrics_table(report: dict[str, Any]) -> str:
    rows = []
    for variant in _variants(report):
        rows.append(
            "<tr>"
            f"<td>{_esc(variant['variant'])}</td>"
            f"<td>{variant['attempts']}</td>"
            f"<td>{variant['successes']}</td>"
            f"<td>{variant['failures']}</td>"
            f"<td>{variant['rateLimited']}</td>"
            f"<td>{_format_rate(variant['successRate'])}</td>"
            f"<td>{_format_rate(variant['failureRate'])}</td>"
            f"<td>{_format_rate(variant['rateLimitRate'])}</td>"
            f"<td>{variant['averageLatencyMillis']:.2f}</td>"
            "</tr>"
        )
    return (
        '<div class="panel"><table><thead><tr><th>组</th><th>尝试</th><th>成功</th>'
        "<th>失败</th><th>429</th><th>成功率</th><th>失败率</th><th>429率</th>"
        "<th>平均延迟(ms)</th></tr></thead><tbody>" + "".join(rows) + "</tbody></table></div>"
    )


def _rate_chart(report: dict[str, Any]) -> str:
    width, height = 720, 240
    svg = [
        f'<svg viewBox="0 0 {width} {height}" role="img" aria-label="分组比率">',
        '<line x1="50" y1="200" x2="700" y2="200" stroke="#94a3b8"/>',
        '<text x="50" y="16" font-size="11" fill="#64748b">100%</text>',
        '<text x="50" y="214" font-size="11" fill="#64748b">0</text>',
    ]
    colors = ("#059669", "#dc2626", "#d97706")
    labels = ("成功", "失败", "429")
    variants = [v for v in _variants(report) if v["attempts"] > 0]
    if not variants:
        svg.append('<text x="250" y="110" font-size="13" fill="#64748b">暂无数据</text>')
    else:
        group_width = 600.0 / len(variants)
        bar_width = 18.0
        for index, variant in enumerate(variants):
            group_x = 60.0 + index * group_width
            values = (variant["successRate"], variant["failureRate"], variant["rateLimitRate"])
            for bar, value in enumerate(values):
                clamped = max(0.0, min(1.0, float(value)))
                bar_height = clamped * 160.0
                x = group_x + bar * (bar_width + 4.0)
                y = 200.0 - bar_height
                svg.append(
                    f'<rect x="{x:.1f}" y="{y:.1f}" width="{bar_width}" height="{bar_height:.1f}" '
                    f'rx="2" fill="{colors[bar]}"><title>{_esc(variant["variant"])} {labels[bar]}: '
                    f"{_format_rate(clamped)}</title></rect>"
                )
            svg.append(
                f'<text x="{group_x + 4:.1f}" y="224" font-size="11" fill="#334155">'
                f"{_esc(variant['variant'])}</text>"
            )
    svg.append("</svg>")
    return "".join(svg)


def _bar_chart(title: str, labels: list[str], values: list[int]) -> str:
    if not values:
        return f'<h3>{_esc(title)}</h3><p class="muted">暂无数据</p>'
    width, height = 720, 220
    max_value = max([1] + [v for v in values if v is not None])
    step = (width - 70) / max(1, len(values))
    bar_width = max(8.0, min(48.0, step - 12.0))
    parts = [
        f"<h3>{_esc(title)}</h3>",
        f'<svg viewBox="0 0 {width} {height}" role="img" aria-label="{_esc(title)}">',
        '<line x1="50" y1="170" x2="700" y2="170" stroke="#94a3b8"/>',
        f'<text x="4" y="28" font-size="11" fill="#64748b">{max_value}</text>',
        '<text x="20" y="170" font-size="11" fill="#64748b">0</text>',
    ]
    for index, value in enumerate(values):
        safe_value = 0 if value is None else max(0, int(value))
        bar_height = (safe_value / max_value) * 146.0
        x = 50.0 + index * step + (step - bar_width) / 2.0
        y = 170.0 - bar_height
        parts.append(
            f'<rect x="{x:.1f}" y="{y:.1f}" width="{bar_width:.1f}" height="{bar_height:.1f}" '
            f'rx="2" fill="#2563eb"><title>{_esc(labels[index])}: {safe_value}</title></rect>'
            f'<text x="{x + bar_width / 2.0 - 20.0:.1f}" y="198" font-size="11" fill="#334155">'
            f"{_esc(labels[index])}</text>"
        )
    parts.append("</svg>")
    return "".join(parts)


def _guardrail_table(report: dict[str, Any]) -> str:
    guardrails = report["guardrails"]
    variants = _variants(report)
    total = sum(v["attempts"] for v in variants)
    rows = [
        (
            "最小样本",
            str(guardrails["guardrailMinSamples"]),
            str(report["minSamples"]),
            str(min(v["attempts"] for v in variants)),
            total >= report["minSamples"],
        ),
        ("最大失败率增量", _format_rate(guardrails["maxFailureRateIncrease"]), "-", "-", False),
        ("最大429率增量", _format_rate(guardrails["maxRateLimitRateIncrease"]), "-", "-", False),
        (
            "绝对失败率上限",
            _format_rate(guardrails["maxAbsoluteFailureRate"]),
            _display(report.get("outcome")),
            "-",
            False,
        ),
        ("绝对429率上限", _format_rate(guardrails["maxAbsoluteRateLimitRate"]), "-", "-", False),
        ("延迟放大上限", f"{guardrails['maxLatencyIncreaseRatio']:.2f}x", "-", "-", False),
    ]
    body = "".join(
        f"<tr><td>{_esc(name)}</td><td>{_esc(configured)}</td><td>{_esc(observed)}</td>"
        f'<td>{_esc(samples)}</td><td class="{"good" if ok else "warn"}">'
        f"{'PASSED' if ok else 'WAITING_SAMPLES'}</td></tr>"
        for name, configured, observed, samples, ok in rows
    )
    return (
        '<div class="panel"><table><thead><tr><th>守卫</th><th>配置</th><th>观测/状态</th>'
        "<th>样本</th><th>状态</th></tr></thead><tbody>" + body + "</tbody></table></div>"
    )


def _experiment_body(report: dict[str, Any], heading: str) -> str:
    h = heading
    body = (
        '<div class="grid">'
        + _card("状态", _display(report["status"]))
        + _card("结论", _display(report["outcome"]))
        + _card("模式", report["mode"])
        + _card("灰度比例", f"{report['canaryPercent']}%")
        + _card("目标样本", report["minSamples"])
        + _card("目标规则", _display(report.get("targetRule")))
        + "</div>"
    )
    body += f"<h{h}>实验信息与时间线</h{h}>" + _timeline_table(report)
    body += f"<h{h}>分组指标</h{h}>" + _metrics_table(report)
    body += (
        '<div class="panel">'
        + _rate_chart(report)
        + _bar_chart(
            "平均延迟（ms）",
            [v["variant"] for v in _variants(report)],
            [int(round(v["averageLatencyMillis"])) for v in _variants(report)],
        )
        + "</div>"
    )
    body += f"<h{h}>停止条件与守卫</h{h}>" + _guardrail_table(report)
    return body


def render_experiment(report: dict[str, Any]) -> str:
    body = (
        "<h1>校准实验复盘</h1>"
        f'<div class="meta">实验 <code>{_esc(report["id"])}</code> · 模式 {_esc(report["mode"])}'
        f" · 参数 <code>{_esc(report['parameter'])}</code> · "
        f"启动者 {_esc(report.get('createdBy'))}</div>"
    )
    body += _experiment_body(report, "2")
    body += (
        '<p class="meta">本报告为只读复盘视图，不包含原始请求、API Key 或 Secret；'
        "数据来自实验分组聚合表，动态内容均在服务端经过 HTML 转义。</p>"
    )
    return _page("校准实验复盘 " + str(report["id"]), body)


def render_comparison(
    comparison: dict[str, Any], left: dict[str, Any], right: dict[str, Any]
) -> str:
    def delta_row(label: str, delta: dict[str, Any]) -> str:
        return (
            f"<tr><td>{_esc(label)}</td><td>{delta['attemptsDelta']:+d}</td>"
            f"<td>{delta['successesDelta']:+d}</td><td>{delta['failuresDelta']:+d}</td>"
            f"<td>{delta['rateLimitedDelta']:+d}</td>"
            f"<td>{_format_signed_rate(delta['successRateDelta'])}</td>"
            f"<td>{_format_signed_rate(delta['failureRateDelta'])}</td>"
            f"<td>{_format_signed_rate(delta['rateLimitRateDelta'])}</td>"
            f"<td>{delta['averageLatencyMillisDelta']:+.2f}</td></tr>"
        )

    mode_note = (
        "同模式同参数，可直接比较"
        if comparison["comparable"]
        else "模式或参数不同，仅作历史参考"
    )
    body = (
        "<h1>校准实验历史对比</h1>"
        f'<div class="meta">基准 <code>{_esc(left["id"])}</code> · '
        f'对比 <code>{_esc(right["id"])}</code>'
        f" · {mode_note}</div>"
    )
    body += (
        '<div class="grid">'
        + _card("可比性", "同口径" if comparison["comparable"] else "仅参考")
        + _card("基准状态", f"{_display(left['status'])} / {_display(left['outcome'])}")
        + _card("对比状态", f"{_display(right['status'])} / {_display(right['outcome'])}")
        + _card("基准样本", sum(v["attempts"] for v in _variants(left)))
        + _card("对比样本", sum(v["attempts"] for v in _variants(right)))
        + "</div>"
    )
    body += (
        '<h2>决策与结果差异</h2><div class="panel"><table><thead><tr><th>项</th>'
        "<th>基准 A</th><th>对比 B</th></tr></thead><tbody>"
        f"<tr><td>模式</td><td>{_esc(left['mode'])}</td><td>{_esc(right['mode'])}</td></tr>"
        f"<tr><td>参数</td><td>{_esc(left['parameter'])}</td><td>{_esc(right['parameter'])}</td></tr>"
        f"<tr><td>状态</td><td>{_esc(left['status'])}</td><td>{_esc(right['status'])}</td></tr>"
        f"<tr><td>结论</td><td>{_esc(_display(left['outcome']))}</td>"
        f"<td>{_esc(_display(right['outcome']))}</td></tr>"
        "</tbody></table></div>"
    )
    body += (
        '<h2>分组指标变化（对比实验 - 基准实验）</h2><div class="panel"><table><thead><tr>'
        "<th>组</th><th>尝试</th><th>成功</th><th>失败</th><th>429</th><th>成功率</th>"
        "<th>失败率</th><th>429率</th><th>平均延迟(ms)</th></tr></thead><tbody>"
        + delta_row("CONTROL", comparison["controlDelta"])
        + delta_row("TREATMENT", comparison["treatmentDelta"])
        + delta_row("OBSERVATION", comparison["observationDelta"])
        + "</tbody></table></div>"
    )
    body += (
        '<h2>CANARY 处置效果</h2><div class="panel"><table><thead><tr><th>实验</th>'
        "<th>可复核</th><th>成功率差</th><th>失败率差</th><th>429率差</th><th>延迟比</th>"
        "</tr></thead><tbody>"
        + "".join(
            f"<tr><td>{_esc(label)}</td>"
            f"<td>{'是' if effect['eligibleForReview'] else '否'}</td>"
            f"<td>{_format_signed_rate(effect['treatmentMinusControlSuccessRate'])}</td>"
            f"<td>{_format_signed_rate(effect['treatmentMinusControlFailureRate'])}</td>"
            f"<td>{_format_signed_rate(effect['treatmentMinusControlRateLimitRate'])}</td>"
            f"<td>{effect['treatmentToControlLatencyRatio']:.2f}</td></tr>"
            for label, effect in (
                ("基准实验 A", comparison["fromEffect"]),
                ("对比实验 B", comparison["toEffect"]),
            )
        )
        + "</tbody></table></div>"
    )
    body += "<h2>基准实验 A</h2>" + _experiment_body(left, "3")
    body += "<h2>对比实验 B</h2>" + _experiment_body(right, "3")
    body += (
        '<p class="meta">对比只展示聚合指标差异，不替代业务质量、成本与人工采纳评估；'
        "历史实验不会因对比自动修改任何调度规则。</p>"
    )
    return _page(f"校准实验对比 {left['id']} vs {right['id']}", body)
