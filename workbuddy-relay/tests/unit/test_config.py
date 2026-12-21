from __future__ import annotations

import pytest

from app.config import ConfigurationError, Settings


def test_production_guard_rejects_missing_secret_and_unsafe_defaults() -> None:
    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
    )
    with pytest.raises(ConfigurationError, match="OPENROUTER_API_KEY"):
        invalid.validate_production()

    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_compat_anonymous_loopback=True,
    )
    with pytest.raises(ConfigurationError, match="ANONYMOUS_LOOPBACK"):
        invalid.validate_production()

    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_governance_archive_mode="none",
    )
    with pytest.raises(ConfigurationError, match="ARCHIVE_MODE"):
        invalid.validate_production()


def test_production_guard_accepts_complete_configuration() -> None:
    settings = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="relay-admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_compat_anonymous_loopback=False,
        relay_governance_archive_mode="local",
    )
    settings.validate_production()


def test_production_sqlite_requires_explicit_opt_in(tmp_path) -> None:
    settings = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="relay-admin",
        data_dir=tmp_path,
    )
    with pytest.raises(ConfigurationError, match="DATABASE_URL"):
        settings.validate_production()
    settings.relay_allow_sqlite_production = True
    settings.validate_production()


def test_sqlalchemy_url_normalizes_postgres_prefixes() -> None:
    assert (
        Settings(database_url="postgres://u:p@host/db")
        .sqlalchemy_url()
        .startswith("postgresql+psycopg://")
    )
    assert (
        Settings(database_url="postgresql://u:p@host/db")
        .sqlalchemy_url()
        .startswith("postgresql+psycopg://")
    )
