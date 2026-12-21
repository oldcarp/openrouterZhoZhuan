from __future__ import annotations

import ipaddress
from typing import Annotated

from fastapi import Depends, Request

from ..auth import Identity
from ..errors import ApiError
from ..services import Services


def get_services(request: Request) -> Services:
    return request.app.state.services


ServicesDep = Annotated[Services, Depends(get_services)]


def credential_from_request(request: Request, services: Services) -> str | None:
    # WorkBuddy 平台网关会覆盖 Authorization 并改写 X-API-Key；显式兼容头优先，
    # 其次查询参数 key（客户端可把 key 固定在 URL 查询串里绕过网关改写），最后才是
    # 可能被改写的 X-API-Key / Authorization。
    for header in ("x-relay-api-key", "x-goog-api-key"):
        value = request.headers.get(header)
        if value and value.strip():
            return "Bearer " + value.strip()
    query_key = request.query_params.get("key")
    if query_key and query_key.strip():
        return "Bearer " + query_key.strip()
    for header in ("x-api-key", "api-key"):
        value = request.headers.get(header)
        if value and value.strip():
            return "Bearer " + value.strip()
    authorization = request.headers.get("authorization")
    if authorization and authorization.strip():
        return authorization.strip()
    compat = services.settings
    if (
        compat.relay_compat_anonymous_loopback
        and compat.relay_compat_local_token.strip()
        and request.url.path.startswith("/api/")
        and _is_loopback_client(request)
    ):
        return "Bearer " + compat.relay_compat_local_token.strip()
    return None


def get_identity(request: Request, services: ServicesDep) -> Identity:
    identity = services.auth.authenticate(credential_from_request(request, services))
    services.rate_limiter.check_authenticated(request, identity)
    return identity


IdentityDep = Annotated[Identity, Depends(get_identity)]


def require_admin(identity: IdentityDep) -> Identity:
    if identity.role.upper() != "ADMIN":
        raise ApiError.forbidden("需要管理员权限")
    return identity


AdminDep = Annotated[Identity, Depends(require_admin)]


def _is_loopback_client(request: Request) -> bool:
    host = request.client.host if request.client else ""
    try:
        if not ipaddress.ip_address(host).is_loopback:
            return False
    except ValueError:
        return False
    forwarded = request.headers.get("x-forwarded-for")
    if forwarded:
        first = forwarded.split(",")[0].strip()
        try:
            if not ipaddress.ip_address(first).is_loopback:
                return False
        except ValueError:
            return False
    return True
