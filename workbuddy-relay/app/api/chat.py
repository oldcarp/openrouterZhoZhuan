from __future__ import annotations

from fastapi import APIRouter, Body, Request
from fastapi.responses import StreamingResponse

from .dependencies import IdentityDep, ServicesDep

router = APIRouter()


@router.post("/v1/chat/completions")
async def chat_completions(
    request: Request,
    identity: IdentityDep,
    services: ServicesDep,
    payload: dict = Body(...),
):
    services.metrics.entry_requests.inc()
    if payload.get("stream") is True:
        result = await services.relay.start_stream(payload, identity)
        return StreamingResponse(
            services.relay.stream_events(result, identity),
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache",
                "X-Accel-Buffering": "no",
            },
        )
    return await services.relay.chat_non_stream(payload, identity)
