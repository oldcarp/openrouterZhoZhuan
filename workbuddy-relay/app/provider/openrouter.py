from __future__ import annotations

import json
from dataclasses import dataclass

import httpx

from ..config import Settings
from ..errors import ApiError


def _extract_error_detail(body: str) -> str:
    """提取上游错误体中的可读细节（截断），便于客户端与运维定位 400 原因。"""
    raw = (body or "").strip()
    if not raw:
        return ""
    parts: list[str] = []
    try:
        parsed = json.loads(raw)
    except (TypeError, ValueError):
        parsed = None
    if isinstance(parsed, dict):
        error = parsed.get("error") if isinstance(parsed.get("error"), dict) else parsed
        message = error.get("message") or parsed.get("message")
        if isinstance(message, str) and message.strip():
            parts.append(message.strip())
        metadata = error.get("metadata")
        if isinstance(metadata, dict):
            provider = metadata.get("provider_name")
            if isinstance(provider, str) and provider.strip():
                parts.append(f"provider={provider.strip()}")
            inner = metadata.get("raw")
            if isinstance(inner, str) and inner.strip():
                inner_parsed = None
                try:
                    inner_parsed = json.loads(inner)
                except (TypeError, ValueError):
                    pass
                if isinstance(inner_parsed, dict):
                    detail = inner_parsed.get("detail") or inner_parsed.get("title")
                    status = inner_parsed.get("status")
                    if detail:
                        prefix = f"status={status} " if status else ""
                        parts.append(f"{prefix}{detail}")
                else:
                    parts.append(inner.strip())
    else:
        parts.append(raw)
    text = " ".join(" ".join(parts).split())
    return text[:280]


@dataclass
class UpstreamError(Exception):
    status_code: int
    code: str
    message: str
    retry_after_ms: int = 0

    def to_api_error(self) -> ApiError:
        if self.status_code == 429:
            return ApiError.rate_limited(self.message, self.retry_after_ms or 30_000)
        if self.code == "region_blocked":
            return ApiError(403, "region_blocked", self.message)
        if self.status_code == 401:
            return ApiError.unauthorized(self.message)
        if self.status_code == 400:
            return ApiError.bad_request(self.message)
        return ApiError.upstream(self.message)


def classify_upstream(status: int, body: str, retry_after_ms: int = 0) -> UpstreamError:
    normalized = (body or "").lower()
    if status == 429 or "rate limit" in normalized or "rate_limit" in normalized:
        return UpstreamError(status, "rate_limited", "上游限流", max(0, retry_after_ms))
    if status == 403 and (
        "not available in your region" in normalized
        or "region" in normalized
        or "geo" in normalized
    ):
        return UpstreamError(status, "region_blocked", "模型区域限制")
    if status == 403:
        return UpstreamError(status, "invalid_request", "上游拒绝请求")
    if status == 401:
        return UpstreamError(status, "unauthorized", "上游鉴权失败")
    if status == 400:
        detail = _extract_error_detail(body)
        provider_error = (
            "provider returned error" in normalized
            or '"provider_name"' in normalized
            or ('"metadata"' in normalized and '"raw"' in normalized)
        )
        suffix = f": {detail}" if detail else ""
        if provider_error:
            # OpenRouter 会把上游模型服务异常（如 DEGRADED/Bad Request）包成 400
            return UpstreamError(status, "upstream_provider_error", f"上游模型服务异常{suffix}")
        return UpstreamError(status, "invalid_request", f"上游请求无效{suffix}")
    if status in (408, 504):
        return UpstreamError(status, "timeout", "上游处理超时")
    return UpstreamError(status, "upstream_error", f"上游异常: {status}")


class UpstreamStream:
    def __init__(self, response: httpx.Response) -> None:
        self.response = response

    async def aiter_lines(self):
        try:
            async for line in self.response.aiter_lines():
                yield line
        except httpx.TimeoutException as exc:
            raise UpstreamError(504, "timeout", "上游流式超时") from exc
        except httpx.HTTPError as exc:
            raise UpstreamError(502, "upstream_error", "上游流式读取失败") from exc
        finally:
            await self.aclose()

    async def aclose(self) -> None:
        await self.response.aclose()


class OpenRouterClient:
    def __init__(
        self,
        settings: Settings,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.settings = settings
        timeout = httpx.Timeout(
            connect=settings.relay_upstream_connect_timeout_ms / 1000,
            read=settings.relay_upstream_read_timeout_ms / 1000,
            write=30.0,
            pool=10.0,
        )
        self._client = httpx.AsyncClient(
            base_url=settings.openrouter_base_url.rstrip("/"),
            timeout=timeout,
            transport=transport,
        )

    def _headers(self) -> dict[str, str]:
        if not self.settings.openrouter_api_key.strip():
            return {}
        return {"Authorization": f"Bearer {self.settings.openrouter_api_key.strip()}"}

    async def fetch_models(self) -> list[dict]:
        if not self.settings.openrouter_api_key.strip():
            return []
        try:
            response = await self._client.get("/models", headers=self._headers())
        except httpx.TimeoutException as exc:
            raise UpstreamError(504, "timeout", "上游模型刷新超时") from exc
        except httpx.HTTPError as exc:
            raise UpstreamError(502, "upstream_error", "上游模型刷新失败") from exc
        if response.status_code >= 400:
            raise classify_upstream(
                response.status_code,
                response.text,
                self._retry_after_ms(response.headers.get("retry-after")),
            )
        payload = response.json()
        return list(payload.get("data") or [])

    async def chat(self, model_id: str, payload: dict) -> dict:
        body = {**payload, "model": model_id, "stream": False}
        try:
            response = await self._client.post(
                "/chat/completions", json=body, headers=self._headers()
            )
        except httpx.TimeoutException as exc:
            raise UpstreamError(504, "timeout", "上游处理超时") from exc
        except httpx.HTTPError as exc:
            raise UpstreamError(502, "upstream_error", "上游连接失败") from exc
        if response.status_code >= 400:
            raise classify_upstream(
                response.status_code,
                response.text,
                self._retry_after_ms(response.headers.get("retry-after")),
            )
        return response.json()

    async def probe(self, model_id: str) -> bool:
        try:
            await self.chat(
                model_id,
                {
                    "messages": [{"role": "user", "content": "ping"}],
                    "max_tokens": 1,
                },
            )
        except UpstreamError:
            return False
        return True

    async def start_stream(self, model_id: str, payload: dict) -> UpstreamStream:
        body = {**payload, "model": model_id, "stream": True}
        request = self._client.build_request(
            "POST", "/chat/completions", json=body, headers=self._headers()
        )
        try:
            response = await self._client.send(request, stream=True)
        except httpx.TimeoutException as exc:
            raise UpstreamError(504, "timeout", "上游流式连接超时") from exc
        except httpx.HTTPError as exc:
            raise UpstreamError(502, "upstream_error", "上游流式连接失败") from exc
        if response.status_code >= 400:
            raw = await response.aread()
            retry_after_ms = self._retry_after_ms(response.headers.get("retry-after"))
            await response.aclose()
            raise classify_upstream(
                response.status_code,
                raw.decode("utf-8", "replace"),
                retry_after_ms,
            )
        return UpstreamStream(response)

    @staticmethod
    def _retry_after_ms(value: str | None) -> int:
        if not value or not value.strip():
            return 0
        try:
            return max(0, int(value.strip())) * 1000
        except ValueError:
            return 0

    async def aclose(self) -> None:
        await self._client.aclose()
