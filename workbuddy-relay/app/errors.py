from __future__ import annotations

import logging
import math
from datetime import datetime

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

logger = logging.getLogger(__name__)


class ApiError(Exception):
    def __init__(
        self,
        status_code: int,
        code: str,
        message: str,
        retry_after_ms: int = 0,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.retry_after_ms = retry_after_ms

    @classmethod
    def bad_request(cls, message: str) -> ApiError:
        return cls(400, "invalid_request", message)

    @classmethod
    def unauthorized(cls, message: str) -> ApiError:
        return cls(401, "unauthorized", message)

    @classmethod
    def forbidden(cls, message: str) -> ApiError:
        return cls(403, "forbidden", message)

    @classmethod
    def not_found(cls, message: str) -> ApiError:
        return cls(404, "not_found", message)

    @classmethod
    def conflict(cls, message: str) -> ApiError:
        return cls(409, "conflict", message)

    @classmethod
    def rate_limited(cls, message: str, retry_after_ms: int = 60_000) -> ApiError:
        return cls(429, "rate_limited", message, retry_after_ms)

    @classmethod
    def upstream(cls, message: str) -> ApiError:
        return cls(502, "upstream_error", message)

    @classmethod
    def unavailable(cls, message: str) -> ApiError:
        return cls(503, "service_unavailable", message)


def _error_body(status: int, code: str, message: str, path: str) -> dict:
    return {
        "timestamp": datetime.now().isoformat(timespec="milliseconds"),
        "status": status,
        "code": code,
        "message": message,
        "path": path,
    }


def install_exception_handlers(app: FastAPI) -> None:
    @app.exception_handler(ApiError)
    async def api_error_handler(request: Request, exc: ApiError) -> JSONResponse:
        headers: dict[str, str] = {}
        if exc.retry_after_ms > 0:
            headers["Retry-After"] = str(max(1, math.ceil(exc.retry_after_ms / 1000)))
        return JSONResponse(
            status_code=exc.status_code,
            content=_error_body(exc.status_code, exc.code, exc.message, request.url.path),
            headers=headers,
        )

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(
        request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        parts = []
        for error in exc.errors():
            location = ".".join(str(item) for item in error.get("loc", ()) if item != "body")
            parts.append(
                f"{location}: {error.get('msg', 'invalid')}" if location else str(error.get("msg"))
            )
        message = "; ".join(parts) or "请求参数无效"
        return JSONResponse(
            status_code=400,
            content=_error_body(400, "invalid_request", message, request.url.path),
        )

    @app.exception_handler(Exception)
    async def unexpected_error_handler(request: Request, exc: Exception) -> JSONResponse:
        logger.exception("unhandled request error path=%s", request.url.path, exc_info=exc)
        return JSONResponse(
            status_code=500,
            content=_error_body(500, "internal_error", "服务内部错误", request.url.path),
        )
