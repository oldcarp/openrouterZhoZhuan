from __future__ import annotations

import asyncio

from sqlalchemy import delete

from app.db import MODELS
from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    register_user,
)


def _fail_fetch():
    async def fail_fetch() -> list[dict]:
        raise UpstreamError(504, "timeout", "上游模型刷新超时")

    return fail_fetch


def test_refresh_failure_keeps_existing_catalog_and_availability(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/alpha:free"),
            refresh_model("vendor/new:free"),
        ],
        probe_results=[True] * 6,
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    headers = auth_headers(register_user(client))
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    services = client.app.state.services
    checked = asyncio.run(services.maintenance.daily_model_check(provider))
    assert checked["available"] == 2
    assert services.models.find("vendor/new:free")["china_available"] is True

    # 已有目录时刷新失败：保留现有目录与当日可用性，不再回退成默认 2 个 GLM
    provider.fetch_models = _fail_fetch()
    refreshed = client.post("/v1/models/refresh", headers=headers)
    assert refreshed.status_code == 200
    assert refreshed.json()["model_count"] == 2
    assert services.models.find("z-ai/alpha:free")["china_available"] is True
    assert services.models.find("vendor/new:free")["china_available"] is True
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/alpha:free", "vendor/new:free"}

    # 刷新成功时保留不可用模型的 health_score=0（不被默认值 100 覆盖）
    services.models.update_health("vendor/new:free", 0.0, available=False)
    provider.fetch_models = FakeProvider(models=provider.models).fetch_models
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    preserved = services.models.find("vendor/new:free")
    assert preserved["china_available"] is False
    assert preserved["health_score"] == 0.0


def test_daily_check_all_probes_failed_retains_previous_and_requests_retry(
    client_factory,
) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/alpha:free"),
            refresh_model("vendor/new:free"),
        ],
        probe_results=[True] * 6,
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    headers = auth_headers(register_user(client))
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    services = client.app.state.services
    first = asyncio.run(services.maintenance.daily_model_check(provider))
    assert first["available"] == 2 and first["retryNeeded"] is False

    provider.probe_results = [False] * 6
    failed = asyncio.run(services.maintenance.daily_model_check(provider))
    assert failed["available"] == 0 and failed["retryNeeded"] is True
    assert failed["retainedAvailable"] == 2
    assert services.models.find("z-ai/alpha:free")["china_available"] is True
    assert services.models.find("vendor/new:free")["china_available"] is True
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/alpha:free", "vendor/new:free"}

    # 全失败后的恢复重试：每模型仅探测 1 次；恢复成功后退出重试
    calls_before = len(provider.probe_calls)
    recovered = asyncio.run(services.maintenance.daily_model_check(provider, retry=True))
    assert recovered["retry"] is True
    assert recovered["probes"] == 2
    assert recovered["available"] == 2 and recovered["retryNeeded"] is False
    assert provider.probe_calls[calls_before:] == ["z-ai/alpha:free", "vendor/new:free"]


def test_refresh_failure_on_empty_catalog_falls_back_to_defaults(client_factory) -> None:
    provider = FakeProvider()
    client, _, _ = client_factory(provider)
    services = client.app.state.services
    with services.models.database.engine.begin() as conn:
        conn.execute(delete(MODELS))
    provider.fetch_models = _fail_fetch()
    refreshed = asyncio.run(services.models.refresh(provider))
    assert {model["id"] for model in refreshed} == {
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
    }
