from __future__ import annotations

import json
import math
from http import HTTPStatus
from typing import Any

from fastapi import APIRouter, Query, Request
from fastapi.responses import JSONResponse, Response

from .. import compat
from ..auth import Identity
from ..errors import ApiError
from ..services import Services
from .chat import chat_completions
from .dependencies import ServicesDep, credential_from_request

router = APIRouter()


def _retry_headers(exc: ApiError) -> dict[str, str]:
    if exc.retry_after_ms > 0:
        return {"Retry-After": str(max(1, math.ceil(exc.retry_after_ms / 1000)))}
    return {}


def _identity(request: Request, services: Services) -> Identity:
    credential = credential_from_request(request, services)
    identity = services.auth.authenticate(credential)
    services.rate_limiter.check_authenticated(request, identity)
    return identity


async def _read_json(request: Request) -> dict[str, Any]:
    raw = await request.body()
    if not raw:
        return {}
    try:
        data = json.loads(raw)
    except ValueError as exc:
        raise ApiError.bad_request("请求体不是合法 JSON") from exc
    return data if isinstance(data, dict) else {}


def _as_bool(value: Any, default: bool) -> bool:
    if isinstance(value, bool):
        return value
    if value is None:
        return default
    if isinstance(value, str):
        lowered = value.strip().lower()
        if lowered in ("true", "1", "yes"):
            return True
        if lowered in ("false", "0", "no", ""):
            return False
        return default
    return default


def _openai_error(exc: ApiError) -> JSONResponse:
    return JSONResponse(
        status_code=exc.status_code,
        content={"error": {"message": exc.message, "type": exc.code, "code": exc.code}},
        headers=_retry_headers(exc),
    )


def _anthropic_error(exc: ApiError) -> JSONResponse:
    status = exc.status_code
    if status == 401:
        error_type = "authentication_error"
    elif status == 403:
        error_type = "permission_error"
    elif status == 404:
        error_type = "not_found_error"
    elif status == 429:
        error_type = "rate_limit_error"
    elif status >= 500:
        error_type = "api_error"
    else:
        error_type = "invalid_request_error"
    return JSONResponse(
        status_code=status,
        content={"type": "error", "error": {"type": error_type, "message": exc.message}},
        headers=_retry_headers(exc),
    )


def _gemini_error(exc: ApiError) -> JSONResponse:
    try:
        status_name = HTTPStatus(exc.status_code).name
    except ValueError:
        status_name = "UNKNOWN"
    return JSONResponse(
        status_code=exc.status_code,
        content={
            "error": {
                "code": exc.status_code,
                "message": exc.message,
                "status": status_name,
            }
        },
        headers=_retry_headers(exc),
    )


def _ollama_error(exc: ApiError) -> JSONResponse:
    return JSONResponse(
        status_code=exc.status_code,
        content={"error": exc.message},
        headers=_retry_headers(exc),
    )


async def _complete(
    services: Services, identity: Identity, args: dict[str, Any]
) -> dict[str, Any]:
    """统一走现有 RelayService 非流式链路，再按目标协议合成响应/流式事件。"""
    payload: dict[str, Any] = {
        "model": compat.resolve_model(services.models, services.settings, args.get("model")),
        "messages": args["messages"],
        "stream": False,
    }
    if args.get("session_id"):
        payload["session_id"] = args["session_id"]
    if args.get("max_tokens") is not None:
        payload["max_tokens"] = args["max_tokens"]
    if args.get("temperature") is not None:
        payload["temperature"] = args["temperature"]
    if args.get("tools"):
        payload["tools"] = args["tools"]
    services.metrics.entry_requests.inc()
    services.operations.increment("entry_requests")
    return await services.relay.chat_non_stream(payload, identity)


# ------------------------------------------------------------------ OpenAI Responses


async def _handle_responses(
    request: Request, services: Services, deployment: str | None
) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.responses_chat_args(body, deployment)
        stream = _as_bool(body.get("stream"), False)
        response = await _complete(services, identity, args)
        completed = compat.responses_object(response, args["model"])
        if not stream:
            return JSONResponse(content=completed)
        return Response(
            content=compat.responses_events(response, completed),
            media_type="text/event-stream",
        )
    except ApiError as exc:
        return _openai_error(exc)


@router.post("/v1/responses")
async def responses_api(request: Request, services: ServicesDep) -> Response:
    return await _handle_responses(request, services, None)


@router.post("/openai/deployments/{deployment}/responses")
async def azure_responses(
    deployment: str, request: Request, services: ServicesDep
) -> Response:
    return await _handle_responses(request, services, deployment)


# ----------------------------------------------------------- OpenAI Legacy Completions


async def _handle_completions(
    request: Request, services: Services, deployment: str | None
) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.completions_chat_args(body, deployment)
        stream = _as_bool(body.get("stream"), False)
        response = await _complete(services, identity, args)
        if not stream:
            return JSONResponse(content=compat.completion_object(response, args["model"]))
        return Response(
            content=compat.legacy_stream_body(response, args["model"]),
            media_type="text/event-stream",
        )
    except ApiError as exc:
        return _openai_error(exc)


@router.post("/v1/completions")
async def legacy_completions(request: Request, services: ServicesDep) -> Response:
    return await _handle_completions(request, services, None)


@router.post("/openai/deployments/{deployment}/completions")
async def azure_completions(
    deployment: str, request: Request, services: ServicesDep
) -> Response:
    return await _handle_completions(request, services, deployment)


@router.post("/openai/deployments/{deployment}/chat/completions")
async def azure_chat_completions(
    deployment: str, request: Request, services: ServicesDep
) -> Any:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        if not compat.text_or(body.get("model"), ""):
            body["model"] = deployment
        return await chat_completions(request, identity, services, body)
    except ApiError as exc:
        return _openai_error(exc)


# --------------------------------------------------------------------- Anthropic Messages


@router.post("/v1/messages")
async def anthropic_messages(request: Request, services: ServicesDep) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        try:
            args = compat.anthropic_chat_args(body)
        except ValueError as exc:
            raise ApiError.bad_request(str(exc)) from exc
        stream = _as_bool(body.get("stream"), False)
        response = await _complete(services, identity, args)
        if not stream:
            return JSONResponse(content=compat.anthropic_message_object(response, args["model"]))
        return Response(
            content=compat.anthropic_message_events(response, args["model"]),
            media_type="text/event-stream",
        )
    except ApiError as exc:
        return _anthropic_error(exc)


# ------------------------------------------------------------------------- Gemini v1beta


@router.get("/v1beta/models")
def gemini_models(request: Request, services: ServicesDep) -> Response:
    try:
        _identity(request, services)
        return JSONResponse(content=compat.gemini_models_payload(services.models.list_enabled()))
    except ApiError as exc:
        return _gemini_error(exc)


@router.post("/v1beta/models/{model}:generateContent")
async def gemini_generate_content(
    model: str, request: Request, services: ServicesDep
) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.gemini_chat_args(model, body)
        response = await _complete(services, identity, args)
        return JSONResponse(content=compat.gemini_object(response, args["model"]))
    except ApiError as exc:
        return _gemini_error(exc)


@router.post("/v1beta/models/{model}:streamGenerateContent")
async def gemini_stream_generate_content(
    model: str,
    request: Request,
    services: ServicesDep,
    alt: str | None = Query(default=None),
) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.gemini_chat_args(model, body)
        response = await _complete(services, identity, args)
        payload = compat.gemini_object(response, args["model"])
        if isinstance(alt, str) and alt.lower() == "sse":
            return Response(
                content=f"data: {compat.dumps(payload)}\n\n",
                media_type="text/event-stream",
            )
        return Response(content=f"[{compat.dumps(payload)}]", media_type="application/json")
    except ApiError as exc:
        return _gemini_error(exc)


# ------------------------------------------------------------------------------ Ollama


@router.get("/api/tags")
def ollama_tags(request: Request, services: ServicesDep) -> Response:
    try:
        _identity(request, services)
        return JSONResponse(content=compat.ollama_tags(services.models.list_enabled()))
    except ApiError as exc:
        return _ollama_error(exc)


@router.get("/api/version")
def ollama_version(request: Request, services: ServicesDep) -> Response:
    try:
        _identity(request, services)
        return JSONResponse(content={"version": "openrouter-relay-compatible"})
    except ApiError as exc:
        return _ollama_error(exc)


@router.get("/api/ps")
def ollama_ps(request: Request, services: ServicesDep) -> Response:
    try:
        _identity(request, services)
        return JSONResponse(content={"models": []})
    except ApiError as exc:
        return _ollama_error(exc)


@router.post("/api/show")
async def ollama_show(request: Request, services: ServicesDep) -> Response:
    try:
        _identity(request, services)
        body = await _read_json(request)
        name = compat.text_or(body.get("model"), compat.text_or(body.get("name"), ""))
        model = services.models.find(name)
        if not model:
            return JSONResponse(status_code=404, content={"error": "model not found"})
        return JSONResponse(content=compat.ollama_show_object(model))
    except ApiError as exc:
        return _ollama_error(exc)


@router.post("/api/chat")
async def ollama_chat(request: Request, services: ServicesDep) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.ollama_chat_args(body)
        stream = _as_bool(body.get("stream"), True)
        response = await _complete(services, identity, args)
        if stream:
            line_one = compat.dumps(
                compat.ollama_chat_chunk(response, args["model"], False, True)
            )
            line_two = compat.dumps(
                compat.ollama_chat_chunk(response, args["model"], True, False)
            )
            return Response(
                content=line_one + "\n" + line_two + "\n",
                media_type="application/x-ndjson",
            )
        return JSONResponse(content=compat.ollama_chat_chunk(response, args["model"], True, True))
    except ApiError as exc:
        return _ollama_error(exc)


@router.post("/api/generate")
async def ollama_generate(request: Request, services: ServicesDep) -> Response:
    try:
        identity = _identity(request, services)
        body = await _read_json(request)
        args = compat.ollama_generate_args(body)
        stream = _as_bool(body.get("stream"), True)
        response = await _complete(services, identity, args)
        if stream:
            first = compat.dumps(
                compat.ollama_generate_chunk(response, args["model"], False, True)
            )
            last = compat.dumps(
                compat.ollama_generate_chunk(response, args["model"], True, False)
            )
            return Response(
                content=first + "\n" + last + "\n",
                media_type="application/x-ndjson",
            )
        return JSONResponse(
            content=compat.ollama_generate_chunk(response, args["model"], True, True)
        )
    except ApiError as exc:
        return _ollama_error(exc)
