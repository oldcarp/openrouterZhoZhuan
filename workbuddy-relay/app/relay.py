from __future__ import annotations

import asyncio
import json
import logging
import time
import uuid
from dataclasses import dataclass
from typing import Any

from sqlalchemy import select

from . import scheduling
from .auth import Identity
from .config import Settings
from .coordination import GateLease, UpstreamRequestGate
from .db import MODEL_SWITCHES, Database, utc_now_ms
from .errors import ApiError
from .failure_log import record_chat_failure
from .metrics import RelayMetrics
from .models.service import ModelService
from .output_guard import TAIL_CHARS, is_degenerate_repetition
from .provider.openrouter import OpenRouterClient, UpstreamError, UpstreamStream
from .quota import QuotaService
from .sessions import SessionService, SessionTurn

logger = logging.getLogger(__name__)
MAX_ATTEMPTS = 5
INTERNAL_FIELDS = {"session_id", "sessionId", "modality", "priority", "weight", "metadata"}
MESSAGE_ALLOWED_FIELDS = {"role", "content", "name", "tool_calls", "tool_call_id", "function_call"}


@dataclass
class PreparedRequest:
    payload: dict[str, Any]
    outbound_payload: dict[str, Any]
    turn: SessionTurn
    candidates: list[dict[str, Any]]
    modality: str
    estimated_tokens: int
    experiment_id: str | None = None
    experiment_variant: str | None = None


@dataclass
class StreamResult:
    prepared: PreparedRequest
    identity: Identity
    model: dict[str, Any]
    attempts: list[dict[str, Any]]
    stream: UpstreamStream
    line_iter: Any
    first_data: str
    gate_lease: GateLease
    closed: bool = False


class RelayService:
    def __init__(
        self,
        database: Database,
        settings: Settings,
        models: ModelService,
        quota: QuotaService,
        sessions: SessionService,
        metrics: RelayMetrics,
        provider: OpenRouterClient | Any,
        upstream_gate: UpstreamRequestGate,
        operations: Any | None = None,
        policies: Any | None = None,
        rules: Any | None = None,
        traffic: Any | None = None,
        calibration: Any | None = None,
    ) -> None:
        self.database = database
        self.settings = settings
        self.models = models
        self.quota = quota
        self.sessions = sessions
        self.metrics = metrics
        self.provider = provider
        self.upstream_gate = upstream_gate
        self.operations = operations
        self.policies = policies
        self.rules = rules
        self.traffic = traffic
        self.calibration = calibration

    def _op(self, metric: str) -> None:
        if self.operations is not None:
            self.operations.increment(metric)

    def _record_failure(
        self,
        stage: str,
        code: str,
        message: str,
        *,
        model: dict[str, Any] | None = None,
        prepared: PreparedRequest | None = None,
        upstream_status: int | None = None,
    ) -> None:
        record_chat_failure(
            self.settings.data_dir,
            stage=stage,
            error_code=code,
            message=message,
            model_id=model.get("id") if model else None,
            upstream_status=upstream_status,
            modality=prepared.modality if prepared else None,
            session_id=prepared.turn.session_id if prepared else None,
        )

    def _note_cooldown(self) -> None:
        self.metrics.model_rate_limit_cooldown.inc()
        self._op("cooldowns")

    @staticmethod
    def _elapsed_ms(started: float) -> int:
        return max(0, int((time.perf_counter() - started) * 1000))

    @staticmethod
    def _request_type_for(payload: dict[str, Any]) -> str:
        return scheduling.request_type_for(bool(payload.get("tools")), bool(payload.get("stream")))

    @staticmethod
    def _usage_counts(usage: Any) -> tuple[int, int, int]:
        if not isinstance(usage, dict):
            return 0, 0, 0
        def safe(value: Any) -> int:
            if isinstance(value, bool) or not isinstance(value, (int, float)):
                return 0
            return max(0, int(value))
        prompt = safe(usage.get("prompt_tokens"))
        completion = safe(usage.get("completion_tokens"))
        total = safe(usage.get("total_tokens"))
        return prompt, completion, total

    def _record_traffic(
        self,
        model: dict[str, Any],
        prepared: PreparedRequest,
        success: bool,
        latency_ms: int,
        error_code: str | None = None,
        upstream_status: int | None = None,
        prompt_tokens: int = 0,
        completion_tokens: int = 0,
        total_tokens: int = 0,
        with_usage: bool = False,
    ) -> None:
        if self.traffic is None:
            return
        try:
            from .traffic import estimated_cost_usd

            cost = (
                estimated_cost_usd(model, prompt_tokens, completion_tokens)
                if with_usage
                else 0.0
            )
            self.traffic.record_attempt(
                str(model.get("id")),
                success,
                latency_ms,
                error_code=error_code,
                upstream_status=upstream_status,
                pool=prepared.modality,
                request_type=self._request_type_for(prepared.payload),
                prompt_tokens=prompt_tokens,
                completion_tokens=completion_tokens,
                total_tokens=total_tokens,
                cost_usd=cost,
                with_usage=with_usage,
            )
        except Exception:
            logger.debug("failed to record model traffic", exc_info=True)

    def _record_traffic_usage(
        self,
        model: dict[str, Any],
        prepared: PreparedRequest,
        usage: Any,
        fallback_total_tokens: int,
    ) -> None:
        if self.traffic is None:
            return
        try:
            from .traffic import estimated_cost_usd

            prompt, completion, usage_total = self._usage_counts(usage)
            total = usage_total if usage_total > 0 else max(0, int(fallback_total_tokens or 0))
            if prompt <= 0 and completion <= 0 and total <= 0:
                return
            self.traffic.record_usage(
                str(model.get("id")),
                prepared.modality,
                self._request_type_for(prepared.payload),
                prompt,
                completion,
                total,
                estimated_cost_usd(model, prompt, completion),
            )
        except Exception:
            logger.debug("failed to record stream usage traffic", exc_info=True)

    def _record_calibration(
        self,
        prepared: PreparedRequest,
        success: bool,
        latency_ms: int,
        error_code: str | None = None,
        upstream_status: int | None = None,
    ) -> None:
        if self.calibration is None or not prepared.experiment_id:
            return
        try:
            self.calibration.record_attempt(
                prepared.experiment_id,
                prepared.experiment_variant,
                success,
                latency_ms,
                error_code,
                upstream_status,
            )
        except Exception:
            logger.debug("failed to record calibration attempt", exc_info=True)

    async def chat_non_stream(self, payload: dict[str, Any], identity: Identity) -> dict[str, Any]:
        try:
            prepared = self._prepare(payload, identity)
            last_error: UpstreamError | None = None
            attempts: list[dict[str, Any]] = []
            for model in prepared.candidates[:MAX_ATTEMPTS]:
                attempts.append(model)
                rate_limit_retries = 0
                while True:
                    started = time.perf_counter()
                    try:
                        response = await self._chat_via_gate(
                            model["id"], prepared.outbound_payload
                        )
                        if is_degenerate_repetition(self._extract_response_text(response)):
                            logger.warning(
                                "degenerate model output detected model=%s; switching",
                                model["id"],
                            )
                            raise UpstreamError(502, "degenerate_output", "上游模型输出重复退化")
                        if (
                            prepared.modality == "vision"
                            and not self._extract_content(response).strip()
                            and not self._response_has_tool_calls(response)
                        ):
                            logger.warning("empty vision response model=%s; switching", model["id"])
                            raise UpstreamError(502, "empty_response", "上游模型未返回有效内容")
                        latency_ms = self._elapsed_ms(started)
                        self.metrics.upstream_attempts.labels(
                            model=model["id"], result="true"
                        ).inc()
                        self._op("upstream_attempts")
                        self.models.clear_rate_limit(model["id"])
                        if len(attempts) > 1 and last_error is not None:
                            self._record_switch(attempts[0], model, prepared, identity, last_error)
                        result = self._complete_non_stream(
                            response,
                            model,
                            prepared,
                            identity,
                            switched=len(attempts) > 1,
                        )
                        raw_usage = response.get("usage")
                        usage = raw_usage if isinstance(raw_usage, dict) else {}
                        prompt_tokens, completion_tokens, usage_total = self._usage_counts(usage)
                        total_tokens = (
                            usage_total if usage_total > 0 else prompt_tokens + completion_tokens
                        )
                        self._record_traffic(
                            model, prepared, True, latency_ms,
                            prompt_tokens=prompt_tokens, completion_tokens=completion_tokens,
                            total_tokens=total_tokens, with_usage=True,
                        )
                        self._record_calibration(prepared, True, latency_ms)
                        self.metrics.chat_requests.labels(result="true").inc()
                        self._op("chat_requests")
                        return result
                    except UpstreamError as exc:
                        latency_ms = self._elapsed_ms(started)
                        self._record_failure(
                            "chat_attempt",
                            exc.code,
                            exc.message,
                            model=model,
                            prepared=prepared,
                            upstream_status=exc.status_code,
                        )
                        self._record_traffic(
                            model, prepared, False, latency_ms,
                            error_code=exc.code, upstream_status=exc.status_code,
                        )
                        self._record_calibration(
                            prepared, False, latency_ms, exc.code, exc.status_code
                        )
                        self.metrics.upstream_attempts.labels(
                            model=model["id"], result="false"
                        ).inc()
                        self._op("upstream_attempts")
                        self._op("upstream_failures")
                        if exc.status_code == 429 and rate_limit_retries == 0:
                            rate_limit_retries += 1
                            actual_backoff = self._rate_limit_backoff_ms(exc)
                            self._note_cooldown()
                            self.models.mark_rate_limited(
                                model["id"], utc_now_ms() + actual_backoff
                            )
                            if actual_backoff > 0:
                                self._op("backoffs")
                                await asyncio.sleep(actual_backoff / 1000)
                            continue
                        if exc.status_code == 429:
                            self._note_cooldown()
                            self.models.mark_rate_limited(
                                model["id"],
                                utc_now_ms() + self._rate_limit_backoff_ms(exc),
                            )
                            last_error = exc
                            break
                        if exc.code == "upstream_provider_error":
                            self.models.update_health(model["id"], 0.0)
                            last_error = exc
                            break
                        if exc.status_code in (400, 401) or (
                            exc.status_code == 403 and exc.code != "region_blocked"
                        ):
                            logger.warning(
                                "upstream request rejected model=%s status=%s detail=%s",
                                model["id"],
                                exc.status_code,
                                exc.message[:320],
                            )
                            raise exc.to_api_error() from exc
                        self.models.update_health(model["id"], 0.0)
                        last_error = exc
                        break
            raise ApiError.unavailable("全部候选免费模型均不可用")
        except ApiError as exc:
            self._record_failure("chat_request", exc.code, exc.message)
            self.metrics.chat_requests.labels(result="false").inc()
            self._op("chat_requests")
            self._op("chat_failures")
            raise

    async def start_stream(self, payload: dict[str, Any], identity: Identity) -> StreamResult:
        try:
            prepared = self._prepare(payload, identity)
            last_error: UpstreamError | None = None
            attempts: list[dict[str, Any]] = []
            for model in prepared.candidates[:MAX_ATTEMPTS]:
                attempts.append(model)
                rate_limit_retries = 0
                while True:
                    stream: UpstreamStream | None = None
                    gate_lease: GateLease | None = None
                    started = time.perf_counter()
                    try:
                        gate_lease = await self.upstream_gate.acquire()
                        stream = await self.provider.start_stream(
                            model["id"], prepared.outbound_payload
                        )
                        line_iter = stream.aiter_lines()
                        first_data = await self._read_data_line(line_iter)
                        if first_data is None or first_data == "[DONE]":
                            await stream.aclose()
                            raise UpstreamError(502, "upstream_error", "上游未返回有效流式数据")
                        latency_ms = self._elapsed_ms(started)
                        self.metrics.upstream_attempts.labels(
                            model=model["id"], result="true"
                        ).inc()
                        self._op("upstream_attempts")
                        self.models.clear_rate_limit(model["id"])
                        if len(attempts) > 1 and last_error is not None:
                            self._record_switch(attempts[0], model, prepared, identity, last_error)
                        self._record_traffic(model, prepared, True, latency_ms)
                        self._record_calibration(prepared, True, latency_ms)
                        return StreamResult(
                            prepared=prepared,
                            identity=identity,
                            model=model,
                            attempts=list(attempts),
                            stream=stream,
                            line_iter=line_iter,
                            first_data=first_data,
                            gate_lease=gate_lease,
                        )
                    except UpstreamError as exc:
                        failure_latency = self._elapsed_ms(started)
                        self._record_failure(
                            "stream_start",
                            exc.code,
                            exc.message,
                            model=model,
                            prepared=prepared,
                            upstream_status=exc.status_code,
                        )
                        if stream is not None:
                            await stream.aclose()
                        if gate_lease is not None:
                            await gate_lease.aclose()
                        self._record_traffic(
                            model, prepared, False, failure_latency,
                            error_code=exc.code, upstream_status=exc.status_code,
                        )
                        self._record_calibration(
                            prepared, False, failure_latency, exc.code, exc.status_code
                        )
                        self.metrics.upstream_attempts.labels(
                            model=model["id"], result="false"
                        ).inc()
                        self._op("upstream_attempts")
                        self._op("upstream_failures")
                        if exc.status_code == 429 and rate_limit_retries == 0:
                            rate_limit_retries += 1
                            actual_backoff = self._rate_limit_backoff_ms(exc)
                            self._note_cooldown()
                            self.models.mark_rate_limited(
                                model["id"], utc_now_ms() + actual_backoff
                            )
                            if actual_backoff > 0:
                                self._op("backoffs")
                                await asyncio.sleep(actual_backoff / 1000)
                            continue
                        if exc.status_code == 429:
                            self._note_cooldown()
                            self.models.mark_rate_limited(
                                model["id"],
                                utc_now_ms() + self._rate_limit_backoff_ms(exc),
                            )
                            last_error = exc
                            break
                        if exc.code == "upstream_provider_error":
                            self.models.update_health(model["id"], 0.0)
                            last_error = exc
                            break
                        if exc.status_code in (400, 401) or (
                            exc.status_code == 403 and exc.code != "region_blocked"
                        ):
                            logger.warning(
                                "upstream request rejected model=%s status=%s detail=%s",
                                model["id"],
                                exc.status_code,
                                exc.message[:320],
                            )
                            raise exc.to_api_error() from exc
                        self.models.update_health(model["id"], 0.0)
                        last_error = exc
                        break
                    except BaseException:
                        if stream is not None:
                            await stream.aclose()
                        if gate_lease is not None:
                            await gate_lease.aclose()
                        raise
            raise ApiError.unavailable("全部候选免费模型均不可用")
        except ApiError as exc:
            self._record_failure("chat_request", exc.code, exc.message)
            self.metrics.chat_requests.labels(result="false").inc()
            self._op("chat_requests")
            self._op("chat_failures")
            raise

    async def stream_events(self, result: StreamResult, identity: Identity) -> Any:
        prepared = result.prepared
        switched = len(result.attempts) > 1
        upstream_model = result.model["id"]
        content_parts: list[str] = []
        total_tokens: int | None = None
        quota_used: int | None = None
        quota_limit: int | None = None
        completed = False
        quota_announced = False
        usage_recorded = False
        guard_tail = ""
        guarded_chars = 0
        guard_checked = 0
        degenerate = False
        saw_tool_call = False
        abort_code: str | None = None
        abort_message = ""
        timeout_ms = max(0, int(self.settings.relay_stream_timeout_ms))
        deadline = time.monotonic() + timeout_ms / 1000 if timeout_ms > 0 else None

        def x_relay() -> dict[str, Any]:
            value: dict[str, Any] = {
                "session_id": prepared.turn.session_id,
                "model_pool": prepared.modality,
                "model_used": result.model["id"],
                "upstream_model": upstream_model,
                "switched": switched,
                "translated": False,
            }
            if quota_used is not None:
                value["quota_used"] = quota_used
            if quota_limit is not None:
                value["quota_limit"] = quota_limit
            return value

        async def next_line() -> str | None:
            if deadline is None:
                return await self._read_data_line(result.line_iter)
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError
            return await asyncio.wait_for(
                self._read_data_line(result.line_iter), timeout=remaining
            )

        try:
            pending = result.first_data
            try:
                while pending is not None:
                    if pending == "[DONE]":
                        pending = await next_line()
                        continue
                    try:
                        node = json.loads(pending)
                    except json.JSONDecodeError:
                        yield f"data: {pending}\n\n"
                        pending = await next_line()
                        continue
                    if isinstance(node, dict):
                        if isinstance(node.get("model"), str) and node["model"]:
                            upstream_model = node["model"]
                        if self._stream_delta_has_tool_call(node):
                            saw_tool_call = True
                        self._capture_stream_content(node, content_parts)
                        delta_parts = self._stream_delta_parts(node)
                        if delta_parts:
                            delta_text = "".join(delta_parts)
                            guarded_chars += len(delta_text)
                            guard_tail = (guard_tail + delta_text)[-TAIL_CHARS:]
                            if guarded_chars - guard_checked >= 200:
                                guard_checked = guarded_chars
                                if is_degenerate_repetition(guard_tail):
                                    degenerate = True
                                    break
                        usage = node.get("usage")
                        if isinstance(usage, dict):
                            total_tokens = self._usage_total_tokens(
                                usage, prepared, "".join(content_parts)
                            )
                            if not usage_recorded:
                                usage_recorded = True
                                self._record_traffic_usage(
                                    result.model, prepared, usage, total_tokens
                                )
                            quota_used, quota_limit = self.quota.record(
                                identity.api_key_id, result.model["id"], total_tokens
                            )
                            quota_announced = True
                        node["x_relay"] = x_relay()
                        yield (
                            "data: "
                            + json.dumps(node, ensure_ascii=False, separators=(",", ":"))
                            + "\n\n"
                        )
                    else:
                        yield f"data: {pending}\n\n"
                    pending = await next_line()
            except TimeoutError:
                abort_code = "stream_timeout"
                abort_message = "上游流式响应超时，已中止，请重试"

            if degenerate:
                abort_code = "degenerate_output"
                abort_message = "上游模型输出重复退化，已中止生成，请重试"
            if (
                abort_code is None
                and prepared.modality == "vision"
                and not "".join(content_parts).strip()
                and not saw_tool_call
            ):
                abort_code = "empty_response"
                abort_message = "上游模型未返回有效内容，请重试"
            if abort_code is not None:
                self.models.update_health(result.model["id"], 0.0)
                logger.warning(
                    "stream aborted code=%s model=%s chars=%s",
                    abort_code,
                    result.model["id"],
                    guarded_chars,
                )
                self.metrics.chat_requests.labels(result="false").inc()
                self._op("chat_requests")
                self._op("chat_failures")
                self._record_failure(
                    "stream",
                    abort_code,
                    abort_message,
                    model=result.model,
                    prepared=prepared,
                )
                error_payload = {
                    "error": {
                        "message": abort_message,
                        "type": "upstream_error",
                        "code": abort_code,
                    }
                }
                yield (
                    "data: "
                    + json.dumps(error_payload, ensure_ascii=False, separators=(",", ":"))
                    + "\n\n"
                )
                return

            content = "".join(content_parts)
            if total_tokens is None:
                total_tokens = self._fallback_tokens(prepared, content)
                quota_used, quota_limit = self.quota.record(
                    identity.api_key_id, result.model["id"], total_tokens
                )
            if not quota_announced:
                # 上游未返回 usage 时，在 [DONE] 前补一条携带额度信息的兼容分片
                final_chunk = {
                    "id": f"chatcmpl-{prepared.turn.session_id}",
                    "object": "chat.completion.chunk",
                    "model": upstream_model,
                    "choices": [],
                    "x_relay": x_relay(),
                }
                yield (
                    "data: "
                    + json.dumps(final_chunk, ensure_ascii=False, separators=(",", ":"))
                    + "\n\n"
                )
            self.sessions.complete(
                prepared.turn,
                user_id=identity.user_id,
                api_key_id=identity.api_key_id,
                model_id=result.model["id"],
                upstream_model=upstream_model,
                content=content,
            )
            completed = True
            self.metrics.chat_requests.labels(result="true").inc()
            self._op("chat_requests")
            yield "data: [DONE]\n\n"
        except asyncio.CancelledError:
            self._record_failure(
                "stream",
                "cancelled",
                "客户端取消或连接中断",
                model=result.model,
                prepared=prepared,
            )
            self.metrics.chat_requests.labels(result="false").inc()
            self._op("chat_requests")
            self._op("chat_failures")
            raise
        except Exception as exc:
            logger.exception("streaming response failed after first chunk")
            self._record_failure(
                "stream",
                "stream_error",
                str(exc) or type(exc).__name__,
                model=result.model,
                prepared=prepared,
            )
            self.metrics.chat_requests.labels(result="false").inc()
            self._op("chat_requests")
            self._op("chat_failures")
            if not completed:
                try:
                    yield "data: [DONE]\n\n"
                except Exception:
                    pass
        finally:
            await self.close_stream_result(result)

    @staticmethod
    async def close_stream_result(result: StreamResult) -> None:
        if result.closed:
            return
        result.closed = True
        try:
            await result.stream.aclose()
        finally:
            await result.gate_lease.aclose()

    def _rate_limit_backoff_ms(self, error: UpstreamError) -> int:
        if error.retry_after_ms > 0:
            return error.retry_after_ms
        return max(0, self.settings.relay_429_backoff_ms)

    async def _chat_via_gate(self, model_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        gate_lease = await self.upstream_gate.acquire()
        try:
            return await self.provider.chat(model_id, payload)
        finally:
            await gate_lease.aclose()

    def _prepare(self, payload: dict[str, Any], identity: Identity) -> PreparedRequest:
        messages = payload.get("messages")
        if not isinstance(messages, list) or not messages:
            raise ApiError.bad_request("messages 不能为空")
        requested_session, compact = self._session_request(payload, identity)
        turn = self.sessions.prepare(
            requested_session,
            [message for message in messages if isinstance(message, dict)],
            identity.user_id,
            identity.api_key_id,
            compact=compact,
        )
        outbound_messages = [self._clean_message(message) for message in turn.effective_messages]
        estimated = self.quota.estimate_tokens(outbound_messages)
        self.quota.require_quota(identity.api_key_id, estimated)
        modality, candidates = self._resolve_candidates(
            payload, turn.effective_messages, identity
        )
        outbound_payload = {
            key: value for key, value in payload.items() if key not in INTERNAL_FIELDS
        }
        outbound_payload["messages"] = outbound_messages
        experiment_id: str | None = None
        experiment_variant: str | None = None
        if self.calibration is not None and identity is not None:
            assignment = self.calibration.assign(
                identity.api_key_id,
                modality,
                scheduling.request_type_for(
                    bool(payload.get("tools")), bool(payload.get("stream"))
                ),
            )
            if assignment:
                experiment_id, experiment_variant = assignment
        return PreparedRequest(
            payload=payload,
            outbound_payload=outbound_payload,
            turn=turn,
            candidates=candidates,
            modality=modality,
            estimated_tokens=estimated,
            experiment_id=experiment_id,
            experiment_variant=experiment_variant,
        )

    @staticmethod
    def _session_request(payload: dict[str, Any], identity: Identity) -> tuple[str | None, bool]:
        raw = payload.get("session_id") or payload.get("sessionId")
        if isinstance(raw, str) and raw.strip():
            return raw.strip(), False
        for field in (
            "conversation_id",
            "conversationId",
            "thread_id",
            "threadId",
            "prompt_cache_key",
        ):
            value = payload.get(field)
            if isinstance(value, str) and value.strip():
                derived = uuid.uuid5(
                    uuid.NAMESPACE_URL,
                    f"relay-session:{identity.user_id}:{field}:{value.strip()}",
                )
                return f"s-{derived}", True
        return None, True

    def _resolve_candidates(
        self,
        payload: dict[str, Any],
        messages: list[dict[str, Any]],
        identity: Identity | None = None,
    ) -> tuple[str, list[dict[str, Any]]]:
        requested = payload.get("model")
        if isinstance(requested, str) and requested.strip() and requested.strip().lower() != "auto":
            explicit = self.models.find(requested.strip())
            if explicit and explicit["enabled"] and explicit["china_available"]:
                return explicit["modality"], [explicit]
            if not self.settings.relay_compat_auto_route_unknown_models:
                raise ApiError.not_found("指定模型不存在或未启用")
        modality = self._detect_modality(payload, messages)
        needs_tools = bool(payload.get("tools"))
        metadata = payload.get("metadata") if isinstance(payload.get("metadata"), dict) else {}
        needs_reasoning = bool(metadata.get("reasoning"))
        now = utc_now_ms()
        candidates = [
            model
            for model in self.models.list_enabled()
            if model["modality"] == modality
            and (not needs_tools or model["tools"])
            and (not needs_reasoning or model["reasoning"])
            and (model["rate_limited_until"] is None or model["rate_limited_until"] <= now)
        ]
        if not candidates:
            raise ApiError.unavailable("暂无符合请求能力的可用免费模型")
        if self.policies is None or self.rules is None or identity is None:
            return modality, candidates
        token_estimate = self.quota.estimate_tokens(messages)
        policy = self.policies.resolve_for_api_key(identity.api_key_id)
        max_tokens = payload.get("max_tokens")
        if not isinstance(max_tokens, int) or isinstance(max_tokens, bool):
            alternate = payload.get("max_completion_tokens")
            max_tokens = (
                alternate
                if isinstance(alternate, int) and not isinstance(alternate, bool)
                else None
            )
        context = scheduling.build_context(
            pool=modality,
            api_key_id=identity.api_key_id,
            token_estimate=token_estimate,
            requested_priority=payload.get("priority"),
            requested_weight=payload.get("weight"),
            policy=policy,
            tools=needs_tools,
            streaming=bool(payload.get("stream")),
            max_output_tokens=max_tokens,
        )
        explanation = scheduling.explain_models(
            candidates, self.quota, identity.api_key_id, context, self.rules, self.traffic
        )
        selected_id = explanation["selected_model"]
        if selected_id is None:
            raise ApiError.unavailable("当前模型池额度不足或无健康和限流可用模型")
        selected = next(model for model in candidates if model["id"] == selected_id)
        priority_limit = context.required_priority
        ordered = [selected] + [
            model
            for model in candidates
            if model["id"] != selected_id
            and _within_priority(model, priority_limit)
            and model.get("health_score") is not None
            and float(model["health_score"]) >= 0.0
        ]
        return modality, ordered

    @staticmethod
    def _detect_modality(payload: dict[str, Any], messages: list[dict[str, Any]]) -> str:
        requested = str(payload.get("modality") or "").lower()
        if requested in ("text", "vision"):
            return requested
        for message in messages:
            content = message.get("content")
            if isinstance(content, list):
                for part in content:
                    if isinstance(part, dict) and part.get("type") in (
                        "image_url",
                        "image",
                        "input_image",
                    ):
                        return "vision"
        return "text"

    @staticmethod
    def _clean_message(message: dict[str, Any]) -> dict[str, Any]:
        return {
            key: value
            for key, value in message.items()
            if key in MESSAGE_ALLOWED_FIELDS and value is not None
        }

    def _complete_non_stream(
        self,
        response: dict[str, Any],
        model: dict[str, Any],
        prepared: PreparedRequest,
        identity: Identity,
        switched: bool = False,
    ) -> dict[str, Any]:
        upstream_model = str(response.get("model") or model["id"])
        content = self._extract_content(response)
        usage = response.get("usage") if isinstance(response.get("usage"), dict) else {}
        total_tokens = self._usage_total_tokens(usage, prepared, content)
        quota_used, quota_limit = self.quota.record(identity.api_key_id, model["id"], total_tokens)
        response["model"] = model["id"]
        response["x_relay"] = {
            "session_id": prepared.turn.session_id,
            "model_pool": prepared.modality,
            "model_used": model["id"],
            "upstream_model": upstream_model,
            "switched": switched,
            "translated": False,
            "quota_used": quota_used,
            "quota_limit": quota_limit,
        }
        self.sessions.complete(
            prepared.turn,
            user_id=identity.user_id,
            api_key_id=identity.api_key_id,
            model_id=model["id"],
            upstream_model=upstream_model,
            content=content,
        )
        return response

    def _record_switch(
        self,
        from_model: dict[str, Any],
        to_model: dict[str, Any],
        prepared: PreparedRequest,
        identity: Identity,
        error: UpstreamError,
    ) -> None:
        reason = {
            "rate_limited": "rate_limited",
            "region_blocked": "region_blocked",
            "timeout": "timeout",
        }.get(error.code, "upstream_error")
        with self.database.engine.begin() as conn:
            conn.execute(
                MODEL_SWITCHES.insert().values(
                    switch_time=utc_now_ms(),
                    session_id=prepared.turn.session_id,
                    from_model=from_model["id"],
                    to_model=to_model["id"],
                    reason=reason,
                    status="success",
                    user_id=identity.user_id,
                    api_key_id=identity.api_key_id,
                    upstream_status=error.status_code,
                    error_type=error.code,
                    error_message=error.message[:512],
                    backoff_millis=error.retry_after_ms,
                    retry_count=1,
                )
            )
        self.metrics.model_switches.labels(
            from_model=from_model["id"], to_model=to_model["id"]
        ).inc()
        self._op("switches")

    def list_switches(self, identity: Identity) -> list[dict[str, Any]]:
        query = select(MODEL_SWITCHES)
        if identity.role.upper() != "ADMIN":
            query = query.where(MODEL_SWITCHES.c.user_id == identity.user_id)
        query = query.order_by(MODEL_SWITCHES.c.switch_time.desc()).limit(1000)
        with self.database.engine.connect() as conn:
            rows = conn.execute(query).mappings().all()
        return [
            {
                "id": row["id"],
                "time": row["switch_time"],
                "sessionId": row["session_id"],
                "fromModel": row["from_model"],
                "toModel": row["to_model"],
                "reason": row["reason"],
                "status": row["status"],
                "userId": row["user_id"],
                "apiKeyId": row["api_key_id"],
                "upstreamStatus": row["upstream_status"],
                "errorType": row["error_type"],
                "errorMessage": row["error_message"],
                "backoffMillis": row["backoff_millis"],
                "retryCount": row["retry_count"],
            }
            for row in rows
        ]

    @staticmethod
    async def _read_data_line(line_iter: Any) -> str | None:
        while True:
            try:
                line = await anext(line_iter)
            except StopAsyncIteration:
                return None
            if not line:
                continue
            if line.startswith(":"):
                continue
            if line.startswith("data:"):
                return line[5:].strip()

    @staticmethod
    def _stream_delta_parts(node: dict[str, Any]) -> list[str]:
        choices = node.get("choices")
        if not isinstance(choices, list) or not choices:
            return []
        delta = choices[0].get("delta") if isinstance(choices[0], dict) else None
        if not isinstance(delta, dict):
            return []
        parts: list[str] = []
        for field in ("content", "reasoning_content", "reasoning"):
            value = delta.get(field)
            if isinstance(value, str) and value:
                parts.append(value)
        return parts

    @staticmethod
    def _stream_delta_has_tool_call(node: dict[str, Any]) -> bool:
        choices = node.get("choices")
        if not isinstance(choices, list) or not choices:
            return False
        delta = choices[0].get("delta") if isinstance(choices[0], dict) else None
        if not isinstance(delta, dict):
            return False
        return bool(delta.get("tool_calls") or delta.get("function_call"))

    @classmethod
    def _capture_stream_content(cls, node: dict[str, Any], target: list[str]) -> None:
        if sum(len(item) for item in target) >= 200_000:
            return
        for part in cls._stream_delta_parts(node):
            if sum(len(item) for item in target) < 200_000:
                target.append(part)

    @staticmethod
    def _extract_response_text(response: dict[str, Any]) -> str:
        """提取响应中可能包含模型思考/正文的全部文本，用于退化重复检测。"""
        choices = response.get("choices")
        if not isinstance(choices, list) or not choices:
            return ""
        message = choices[0].get("message") if isinstance(choices[0], dict) else None
        if not isinstance(message, dict):
            return ""
        parts: list[str] = []
        for field in ("content", "reasoning_content", "reasoning"):
            value = message.get(field)
            if isinstance(value, str):
                if value:
                    parts.append(value)
            elif isinstance(value, list):
                for part in value:
                    if isinstance(part, dict):
                        text = part.get("text")
                        if isinstance(text, str) and text:
                            parts.append(text)
        return "".join(parts)

    @staticmethod
    def _response_has_tool_calls(response: dict[str, Any]) -> bool:
        choices = response.get("choices")
        if not isinstance(choices, list) or not choices:
            return False
        message = choices[0].get("message") if isinstance(choices[0], dict) else None
        if not isinstance(message, dict):
            return False
        return bool(message.get("tool_calls") or message.get("function_call"))

    @staticmethod
    def _extract_content(response: dict[str, Any]) -> str:
        choices = response.get("choices")
        if not isinstance(choices, list) or not choices:
            return ""
        message = choices[0].get("message") if isinstance(choices[0], dict) else None
        if not isinstance(message, dict):
            return ""
        content = message.get("content")
        if isinstance(content, str):
            return content
        if isinstance(content, list):
            return "".join(
                str(part.get("text") or "")
                for part in content
                if isinstance(part, dict) and part.get("type") == "text"
            )
        return ""

    def _usage_total_tokens(
        self,
        usage: dict[str, Any],
        prepared: PreparedRequest,
        content: str,
    ) -> int:
        total = usage.get("total_tokens")
        if isinstance(total, (int, float)) and total > 0:
            return int(total)
        prompt = usage.get("prompt_tokens")
        completion = usage.get("completion_tokens")
        if isinstance(prompt, (int, float)) or isinstance(completion, (int, float)):
            return int(prompt or 0) + int(completion or 0)
        return self._fallback_tokens(prepared, content)

    def _fallback_tokens(self, prepared: PreparedRequest, content: str) -> int:
        assistant = [{"role": "assistant", "content": content or ""}]
        return prepared.estimated_tokens + self.quota.estimate_tokens(assistant)


def _within_priority(model: dict[str, Any], priority_limit: int) -> bool:
    priority = model.get("priority")
    if priority is None:
        return True
    try:
        return int(str(priority).strip()) <= priority_limit
    except (TypeError, ValueError):
        return True
