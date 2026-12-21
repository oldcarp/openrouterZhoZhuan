from __future__ import annotations

from tests.conftest import auth_headers, register_user


def test_home_page_is_friendly_and_hides_secrets(client_factory) -> None:
    client, _, _ = client_factory()
    token = register_user(client, "admin")
    response = client.get("/")
    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("text/html")
    assert "default-src 'none'" in response.headers["content-security-policy"]
    assert response.headers["x-content-type-options"] == "nosniff"
    body = response.text
    assert "WorkBuddy Relay" in body
    assert "/docs" in body and "/openapi.json" in body
    assert "x-relay-api-key" in body
    assert "Authorization" in body
    assert "YOUR_API_KEY" in body
    assert token not in body
    assert "sharecode=" not in body
    docs = client.get("/docs")
    assert docs.status_code == 200
    assert "swagger" in docs.text.lower()
    # 首页公开只读，不需要鉴权；登录与模型接口行为不变
    assert client.get("/v1/models").status_code == 401
    assert client.get("/v1/models", headers=auth_headers(token)).status_code == 200
