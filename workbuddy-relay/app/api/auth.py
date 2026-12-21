from __future__ import annotations

from typing import Annotated, Any

from fastapi import APIRouter, Depends, Request
from pydantic import BaseModel, Field, field_validator

from .dependencies import IdentityDep, ServicesDep

router = APIRouter(prefix="/v1/auth")


class RegisterRequest(BaseModel):
    username: str = Field(min_length=3, max_length=64)
    email: str = Field(min_length=3, max_length=254)
    password: str = Field(min_length=8, max_length=128)

    @field_validator("email")
    @classmethod
    def validate_email(cls, value: str) -> str:
        if "@" not in value or value.startswith("@") or value.endswith("@"):
            raise ValueError("邮箱格式无效")
        return value


class LoginRequest(BaseModel):
    username: str = Field(min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=128)


class CreateKeyRequest(BaseModel):
    name: str = Field(default="新密钥", max_length=128)
    expiresAt: int | None = None
    rateLimitRpm: int = Field(default=0, ge=0, le=100_000)


class ChangePasswordRequest(BaseModel):
    oldPassword: str = Field(min_length=1, max_length=128)
    newPassword: str = Field(min_length=8, max_length=128)


def _public_limit(request: Request, services: ServicesDep) -> None:
    services.rate_limiter.check_public(request)


PublicLimitDep = Annotated[None, Depends(_public_limit)]


@router.post("/register")
def register(
    body: RegisterRequest,
    request: Request,
    services: ServicesDep,
    _: PublicLimitDep,
) -> dict[str, Any]:
    return services.auth.register(body.username, body.email, body.password)


@router.post("/login")
def login(
    body: LoginRequest,
    request: Request,
    services: ServicesDep,
    _: PublicLimitDep,
) -> dict[str, Any]:
    return services.auth.login(body.username, body.password)


@router.post("/password")
def change_password(
    body: ChangePasswordRequest,
    identity: IdentityDep,
    services: ServicesDep,
) -> dict[str, Any]:
    services.auth.change_password(identity.user_id, body.oldPassword, body.newPassword)
    services.audit.record(identity, "user.password.change", "USER", identity.user_id, {})
    return {"changed": True}


@router.post("/keys")
def create_key(
    body: CreateKeyRequest, identity: IdentityDep, services: ServicesDep
) -> dict[str, Any]:
    issued = services.auth.issue_key(
        identity.user_id,
        body.name,
        body.expiresAt,
        body.rateLimitRpm,
    )
    services.audit.record(
        identity,
        "api_key.create",
        "API_KEY",
        issued["apiKeyId"],
        {
            "name": body.name,
            "expiresAt": body.expiresAt,
            "rateLimitRpm": body.rateLimitRpm,
        },
    )
    return issued


@router.get("/keys")
def list_keys(identity: IdentityDep, services: ServicesDep) -> dict[str, Any]:
    items = services.auth.list_keys(identity.user_id)
    return {
        "page": 0,
        "size": len(items),
        "totalElements": len(items),
        "totalPages": 1 if items else 0,
        "items": items,
    }


@router.delete("/keys/{key_id}")
def revoke_key(key_id: str, identity: IdentityDep, services: ServicesDep) -> dict[str, Any]:
    services.auth.revoke_key(identity.user_id, key_id)
    services.audit.record(
        identity,
        "api_key.revoke",
        "API_KEY",
        key_id,
        {"enabled": False},
    )
    return {"id": key_id, "enabled": False}
