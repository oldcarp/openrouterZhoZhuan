from __future__ import annotations

from starlette.requests import Request

from app.config import Settings
from app.db import Database
from app.metrics import RelayMetrics
from app.rate_limit import RateLimiter


def _request(remote: str, forwarded: str) -> Request:
    return Request(
        {
            "type": "http",
            "method": "GET",
            "path": "/v1/models",
            "client": (remote, 1234),
            "headers": [(b"x-forwarded-for", forwarded.encode("ascii"))],
            "query_string": b"",
            "scheme": "http",
            "server": ("testserver", 80),
        }
    )


def test_client_ip_ignores_untrusted_forwarded_header(tmp_path) -> None:
    settings = Settings(
        runtime_mode="test",
        data_dir=tmp_path,
        trust_proxy=False,
    )
    limiter = RateLimiter(
        Database("sqlite:///" + str(tmp_path / "rl.db")), settings, RelayMetrics()
    )
    assert limiter.client_ip(_request("203.0.113.8", "198.51.100.9")) == "203.0.113.8"


def test_client_ip_accepts_forwarded_header_only_from_trusted_proxy(tmp_path) -> None:
    settings = Settings(
        runtime_mode="test",
        data_dir=tmp_path,
        trust_proxy=True,
        trusted_proxy_cidrs="10.0.0.0/8",
    )
    limiter = RateLimiter(
        Database("sqlite:///" + str(tmp_path / "rl2.db")), settings, RelayMetrics()
    )
    assert limiter.client_ip(_request("203.0.113.8", "198.51.100.9")) == "203.0.113.8"
    settings.trusted_proxy_cidrs = "203.0.113.0/24"
    assert limiter.client_ip(_request("203.0.113.8", "198.51.100.9")) == "198.51.100.9"


def test_client_ip_walks_forwarded_chain_right_to_left(tmp_path) -> None:
    settings = Settings(
        runtime_mode="test",
        data_dir=tmp_path,
        trust_proxy=True,
        trusted_proxy_cidrs="10.0.0.0/8,154.8.143.0/24",
    )
    limiter = RateLimiter(
        Database("sqlite:///" + str(tmp_path / "rl3.db")), settings, RelayMetrics()
    )
    chain = "1.2.3.4, 58.19.0.60, 154.8.143.144, 10.137.124.98"
    assert limiter.client_ip(_request("10.137.124.98", chain)) == "58.19.0.60"
