from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Body, Request
from fastapi.responses import StreamingResponse

from .dependencies import IdentityDep, ServicesDep

router = APIRouter()


class ManagedStreamingResponse(StreamingResponse):
    def __init__(self, content: Any, stream_result: Any, closer: Any, **kwargs: Any) -> None:
        super().__init__(content, **kwargs)
        self._stream_result = stream_result
        self._closer = closer

    async def __call__(self, scope, receive, send) -> None:
        try:
            await super().__call__(scope, receive, send)
        finally:
            await self._closer(self._stream_result)


@router.post("/v1/chat/completions")
async def chat_completions(
    request: Request,
    identity: IdentityDep,
    services: ServicesDep,
    payload: dict = Body(...),
):
    services.metrics.entry_requests.inc()
    services.operations.increment("entry_requests")
    if payload.get("stream") is True:
        result = await services.relay.start_stream(payload, identity)
        return ManagedStreamingResponse(
            services.relay.stream_events(result, identity),
            result,
            services.relay.close_stream_result,
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache",
                "X-Accel-Buffering": "no",
            },
        )
    return await services.relay.chat_non_stream(payload, identity)
