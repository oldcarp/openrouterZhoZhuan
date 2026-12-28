from __future__ import annotations

from tests.conftest import FakeProvider, auth_headers, register_user, upstream_response


def test_import_curated_models_applies_at_runtime_and_orders_by_tier(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[upstream_response(content="ok")],
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    payload = {
        "source": "openrouter-model-scout",
        "replace": True,
        "models": [
            {
                "id": "recursive/flint-v1.1:free",
                "tier": "S",
                "name": "Flint 1.1",
                "contextLength": 262144,
                "inputModalities": ["text"],
                "supportedParameters": ["tools", "reasoning"],
                "tools": True,
                "reasoning": True,
                "modality": "text",
            },
            {
                "id": "nvidia/nemotron-3.5-lightning:free",
                "tier": "A",
                "name": "Lightning",
                "contextLength": 1000000,
                "inputModalities": ["text"],
                "supportedParameters": ["tools"],
                "tools": True,
                "reasoning": False,
                "modality": "text",
            },
            {
                "id": "liquid/lfm-3-1.7b:free",
                "tier": "C",
                "name": "Liquid",
                "contextLength": 262144,
                "inputModalities": ["text"],
                "supportedParameters": ["tools"],
                "tools": True,
                "reasoning": True,
                "modality": "text",
            },
        ],
    }
    imported = client.post("/v1/admin/models/import", headers=admin, json=payload)
    assert imported.status_code == 200, imported.text
    assert imported.json()["model_count"] == 3

    catalog = client.get("/v1/admin/models", headers=admin).json()
    by_id = {item["id"]: item for item in catalog}
    assert set(by_id) == {
        "recursive/flint-v1.1:free",
        "nvidia/nemotron-3.5-lightning:free",
        "liquid/lfm-3-1.7b:free",
    }
    assert by_id["recursive/flint-v1.1:free"]["tier"] == "S"
    assert by_id["recursive/flint-v1.1:free"]["priority"] == "0"
    assert by_id["nvidia/nemotron-3.5-lightning:free"]["priority"] == "10"
    assert by_id["liquid/lfm-3-1.7b:free"]["priority"] == "30"
    assert all(item["chinaAvailable"] and item["healthScore"] == 100.0 for item in catalog)

    listed = client.get("/v1/models", headers=admin).json()["data"]
    assert [item["id"] for item in listed] == [
        "recursive/flint-v1.1:free",
        "nvidia/nemotron-3.5-lightning:free",
        "liquid/lfm-3-1.7b:free",
    ]

    explained = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin,
        params={"pool": "text", "tokenEstimate": 4000, "tools": "true"},
    )
    assert explained.status_code == 200
    assert explained.json()["selectedModel"] == "recursive/flint-v1.1:free"

    chat = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={"model": "auto", "messages": [{"role": "user", "content": "hi"}]},
    )
    assert chat.status_code == 200
    assert provider.chat_calls[0][0] == "recursive/flint-v1.1:free"

    # 高梯队模型运行中失败被置 0 后，自动落到下一梯队
    services = client.app.state.services
    services.models.update_health("recursive/flint-v1.1:free", 0.0)
    fallback = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin,
        params={"pool": "text", "tokenEstimate": 4000, "tools": "true"},
    ).json()
    assert fallback["selectedModel"] == "nvidia/nemotron-3.5-lightning:free"


def test_import_curated_models_rejects_non_free_or_empty(client_factory) -> None:
    client, _, _ = client_factory()
    admin = auth_headers(register_user(client, "admin"))
    non_free = client.post(
        "/v1/admin/models/import",
        headers=admin,
        json={
            "models": [
                {
                    "id": "openai/gpt-5.5",
                    "tier": "S",
                }
            ]
        },
    )
    assert non_free.status_code == 400
    assert "免费模型" in non_free.json()["message"]

    bad_tier = client.post(
        "/v1/admin/models/import",
        headers=admin,
        json={"models": [{"id": "recursive/flint-v1.1:free", "tier": "Z"}]},
    )
    assert bad_tier.status_code == 400

    empty = client.post("/v1/admin/models/import", headers=admin, json={"models": []})
    assert empty.status_code == 400


def test_import_overlapping_model_ids_replaces_cleanly(client_factory) -> None:
    provider = FakeProvider(models=[{"id": "z-ai/glm-5.3:free"}])
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    assert client.post("/v1/models/refresh", headers=admin).status_code == 200
    imported = client.post(
        "/v1/admin/models/import",
        headers=admin,
        json={
            "replace": True,
            "models": [{"id": "z-ai/glm-5.3:free", "tier": "S"}],
        },
    )
    assert imported.status_code == 200, imported.text
    assert imported.json()["model_count"] == 1
    catalog = client.get("/v1/admin/models", headers=admin).json()
    assert [item["id"] for item in catalog] == ["z-ai/glm-5.3:free"]
    assert catalog[0]["tier"] == "S"
