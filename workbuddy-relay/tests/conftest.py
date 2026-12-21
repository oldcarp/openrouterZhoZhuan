from __future__ import annotations

from copy import deepcopy
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app
from app.provider.openrouter import UpstreamError


class FakeStream:
    def __init__(self, lines: list[str]) -> None:
        self.lines = list(lines)
        self.closed = False

    async def aiter_lines(self):
        try:
            for line in self.lines:
                yield line
        finally:
            await self.aclose()

    async def probe(self, model_id: str) -> bool:
        self.probe_calls.append(model_id)
        if self.probe_results:
            return self.probe_results.pop(0)
        return True

    async def aclose(self) -> None:
        self.closed = True


class FakeProvider:
    def __init__(
        self,
        models: list[dict] | None = None,
        chat_queue: list[dict | Exception] | None = None,
        stream_queue: list[list[str] | Exception] | None = None,
        probe_results: list[bool] | None = None,
    ) -> None:
        self.models = models or []
        self.chat_queue = list(chat_queue or [])
        self.stream_queue = list(stream_queue or [])
        self.probe_results = list(probe_results or [])
        self.chat_calls: list[tuple[str, dict]] = []
        self.stream_calls: list[tuple[str, dict]] = []
        self.probe_calls: list[str] = []
        self.closed = False

    async def fetch_models(self) -> list[dict]:
        return deepcopy(self.models)

    async def chat(self, model_id: str, payload: dict) -> dict:
        self.chat_calls.append((model_id, deepcopy(payload)))
        if not self.chat_queue:
            raise AssertionError("unexpected chat call")
        value = self.chat_queue.pop(0)
        if isinstance(value, Exception):
            raise value
        return deepcopy(value)

    async def start_stream(self, model_id: str, payload: dict) -> FakeStream:
        self.stream_calls.append((model_id, deepcopy(payload)))
        if not self.stream_queue:
            raise AssertionError("unexpected stream call")
        value = self.stream_queue.pop(0)
        if isinstance(value, Exception):
            raise value
        return FakeStream(value)

    async def probe(self, model_id: str) -> bool:
        self.probe_calls.append(model_id)
        if self.probe_results:
            return self.probe_results.pop(0)
        return True

    async def aclose(self) -> None:
        self.closed = True


def make_settings(tmp_path: Path, **overrides) -> Settings:
    values = {
        "runtime_mode": "test",
        "data_dir": tmp_path,
        "relay_daily_model_check_enabled": False,
        "relay_background_tasks_enabled": False,
        "relay_rate_limit_ip_rpm": 1000,
        "relay_rate_limit_global_rpm": 1000,
        "relay_429_backoff_ms": 0,
        "relay_admin_username": "admin",
    }
    values.update(overrides)
    return Settings(**values)


@pytest.fixture(autouse=True)
def isolate_working_directory(monkeypatch, tmp_path: Path) -> None:
    # 避免开发机上的 .env 影响测试配置解析
    monkeypatch.chdir(tmp_path)


@pytest.fixture
def client_factory(tmp_path: Path):
    clients: list[TestClient] = []

    def factory(
        provider: FakeProvider | None = None, **overrides
    ) -> tuple[TestClient, Settings, FakeProvider]:
        fake = provider or FakeProvider()
        settings = make_settings(tmp_path, **overrides)
        app = create_app(settings, provider=fake)
        client = TestClient(app)
        client.__enter__()
        clients.append(client)
        return client, settings, fake

    yield factory
    for client in clients:
        client.__exit__(None, None, None)


def register_user(
    client: TestClient, username: str = "admin", password: str = "password123"
) -> str:
    response = client.post(
        "/v1/auth/register",
        json={
            "username": username,
            "email": f"{username}@example.test",
            "password": password,
        },
    )
    assert response.status_code == 200, response.text
    return response.json()["apiKey"]


def auth_headers(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def refresh_model(model_id: str = "z-ai/glm-5.3:free", **extra) -> dict:
    value = {
        "id": model_id,
        "name": model_id,
        "context_length": 131072,
        "architecture": {"input_modalities": ["text"]},
        "supported_parameters": ["tools", "reasoning", "temperature", "max_tokens"],
        "pricing": {"prompt": "0", "completion": "0"},
    }
    value.update(extra)
    return value


def upstream_response(model: str = "upstream-model", content: str = "ok") -> dict:
    return {
        "id": "chatcmpl-test",
        "object": "chat.completion",
        "model": model,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": content},
                "finish_reason": "stop",
            }
        ],
        "usage": {"prompt_tokens": 5, "completion_tokens": 3, "total_tokens": 8},
    }


def region_error() -> UpstreamError:
    return UpstreamError(403, "region_blocked", "模型区域限制")
