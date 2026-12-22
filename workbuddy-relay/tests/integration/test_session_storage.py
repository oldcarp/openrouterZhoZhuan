from __future__ import annotations

import json

from tests.conftest import auth_headers, register_user, upstream_response


def _post_chat(client, headers, payload):
    return client.post("/v1/chat/completions", headers=headers, json=payload)


def test_implicit_session_snapshot_is_compacted_but_upstream_history_intact(
    client_factory,
) -> None:
    from tests.conftest import FakeProvider

    provider = FakeProvider(chat_queue=[upstream_response(content="answer-one")])
    client, _, _ = client_factory(
        provider,
        relay_session_implicit_max_messages=3,
        relay_session_implicit_max_bytes=2000,
    )
    headers = auth_headers(register_user(client))
    history = [
        {
            "role": "user" if index % 2 == 0 else "assistant",
            "content": f"old-{index}-" + ("数" * 80),
        }
        for index in range(10)
    ]
    response = _post_chat(
        client,
        headers,
        {"model": "auto", "messages": history},
    )
    assert response.status_code == 200, response.text
    # 本次上游请求不受快照压缩影响
    assert len(provider.chat_calls[0][1]["messages"]) == 10
    session_id = response.json()["x_relay"]["session_id"]
    stored = client.get(f"/v1/sessions/{session_id}", headers=headers).json()
    assert stored["messageCount"] <= 3
    assert len(stored["messages"]) <= 3
    assert stored["messages"][-1]["content"] == "answer-one"
    assert all("old-0-" not in str(m.get("content")) for m in stored["messages"])
    encoded = json.dumps(stored["messages"], ensure_ascii=False)
    assert len(encoded.encode("utf-8")) <= 2000


def test_conversation_hint_reuses_session_and_isolates_users(client_factory) -> None:
    from tests.conftest import FakeProvider

    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="first"),
            upstream_response(content="second"),
            upstream_response(content="bob-answer"),
        ]
    )
    client, _, _ = client_factory(provider)
    alice = auth_headers(register_user(client, "alice"))
    bob = auth_headers(register_user(client, "bob"))

    first = _post_chat(
        client,
        alice,
        {
            "model": "auto",
            "prompt_cache_key": "conv-abc-123",
            "messages": [{"role": "user", "content": "hi"}],
        },
    )
    assert first.status_code == 200, first.text
    session_id = first.json()["x_relay"]["session_id"]
    assert session_id.startswith("s-")

    second = _post_chat(
        client,
        alice,
        {
            "model": "auto",
            "prompt_cache_key": "conv-abc-123",
            "messages": [
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": "first"},
                {"role": "user", "content": "next"},
            ],
        },
    )
    assert second.status_code == 200, second.text
    assert second.json()["x_relay"]["session_id"] == session_id
    sessions = client.get("/v1/sessions", headers=alice).json()
    assert [item["id"] for item in sessions] == [session_id]
    stored = client.get(f"/v1/sessions/{session_id}", headers=alice).json()
    assert stored["messages"][-1]["content"] == "second"
    assert stored["messageCount"] == 4

    bob_reply = _post_chat(
        client,
        bob,
        {
            "model": "auto",
            "prompt_cache_key": "conv-abc-123",
            "messages": [{"role": "user", "content": "hi"}],
        },
    )
    assert bob_reply.status_code == 200, bob_reply.text
    bob_session = bob_reply.json()["x_relay"]["session_id"]
    assert bob_session != session_id
    assert client.get(f"/v1/sessions/{session_id}", headers=bob).status_code == 404


def test_explicit_session_snapshot_respects_max_messages(client_factory) -> None:
    from tests.conftest import FakeProvider

    provider = FakeProvider(chat_queue=[upstream_response(content="ok")])
    client, _, _ = client_factory(provider, relay_session_max_messages=3)
    headers = auth_headers(register_user(client))
    response = _post_chat(
        client,
        headers,
        {
            "model": "auto",
            "session_id": "s-explicit-cap",
            "messages": [
                {"role": "user", "content": f"m-{index}"} for index in range(6)
            ],
        },
    )
    assert response.status_code == 200, response.text
    assert len(provider.chat_calls[0][1]["messages"]) == 6
    stored = client.get("/v1/sessions/s-explicit-cap", headers=headers).json()
    assert stored["messageCount"] == 3
    assert stored["messages"][-1]["content"] == "ok"
