from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts" / "configure_client_model.py"
HOST = "https://openrouter-relay-54907.app.workbuddy.host"
SECRET_KEY = "TEST-SECRET-KEY-123456"
SECRET_SHARE = "TESTSHARE99"


def run_script(args: list[str], env: dict[str, str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(SCRIPT), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        env=env,
        timeout=30,
        check=False,
    )


def test_configure_client_model_updates_existing_backs_up_and_redacts(tmp_path: Path) -> None:
    models_file = tmp_path / "models.json"
    original = [
        {
            "id": "wb-relay-auto",
            "name": "中转 · Auto",
            "vendor": "Custom",
            "url": f"{HOST}/v1?key=OLD",
            "apiKey": "OLD",
            "supportsToolCall": True,
            "supportsImages": True,
            "supportsReasoning": True,
            "useCustomProtocol": False,
            "maxInputTokens": 131072,
            "maxOutputTokens": 32768,
        }
    ]
    models_file.write_text(json.dumps(original, ensure_ascii=False, indent=2), encoding="utf-8")
    env = {
        **os.environ,
        "RELAY_WORKBUDDY_CLIENT_KEY": SECRET_KEY,
    }
    env.pop("RELAY_WORKBUDDY_SHARE_LINK", None)
    result = run_script(
        [
            "--models-file",
            str(models_file),
            "--share-link",
            f"{HOST}/?sharecode={SECRET_SHARE}",
        ],
        env,
    )
    assert result.returncode == 0, result.stderr
    output = result.stdout + result.stderr
    assert SECRET_KEY not in output
    assert SECRET_SHARE not in output
    assert "<redacted>" in result.stdout

    data = json.loads(models_file.read_text(encoding="utf-8"))
    assert len(data) == 1
    model = data[0]
    assert model["apiKey"] == SECRET_KEY
    parts = urlsplit(model["url"])
    assert f"{parts.scheme}://{parts.netloc}" == HOST
    assert parts.path == "/v1"
    query = parse_qs(parts.query)
    assert query == {"key": [SECRET_KEY], "sharecode": [SECRET_SHARE]}
    assert model["maxOutputTokens"] == 32768

    backups = list((tmp_path / "backups").glob("models.json.bak-*"))
    assert len(backups) == 1
    assert json.loads(backups[0].read_text(encoding="utf-8")) == original

    second = run_script(
        [
            "--models-file",
            str(models_file),
            "--share-link",
            f"{HOST}/?sharecode={SECRET_SHARE}",
        ],
        env,
    )
    assert second.returncode == 0
    assert "无需修改" in second.stdout
    assert SECRET_KEY not in second.stdout
    assert len(list((tmp_path / "backups").glob("models.json.bak-*"))) == 1


def test_configure_client_model_adds_missing_entry_from_monitor_dir(tmp_path: Path) -> None:
    models_file = tmp_path / "models.json"
    models_file.write_text("[]\n", encoding="utf-8")
    monitor_dir = tmp_path / "monitor"
    monitor_dir.mkdir()
    (monitor_dir / "share.txt").write_text(
        f"{HOST}/?sharecode={SECRET_SHARE}\n", encoding="utf-8"
    )
    (monitor_dir / "workbuddy_client_creds.json").write_text(
        json.dumps({"apiKey": SECRET_KEY, "username": "workbuddy-client"}, ensure_ascii=False),
        encoding="utf-8",
    )
    env = {**os.environ}
    env.pop("RELAY_WORKBUDDY_CLIENT_KEY", None)
    env.pop("RELAY_WORKBUDDY_SHARE_LINK", None)
    result = run_script(
        [
            "--models-file",
            str(models_file),
            "--monitor-dir",
            str(monitor_dir),
        ],
        env,
    )
    assert result.returncode == 0, result.stderr
    assert SECRET_KEY not in result.stdout + result.stderr
    assert SECRET_SHARE not in result.stdout + result.stderr

    data = json.loads(models_file.read_text(encoding="utf-8"))
    assert len(data) == 1
    model = data[0]
    assert model["id"] == "wb-relay-auto"
    assert model["name"] == "中转 · Auto"
    assert model["vendor"] == "Custom"
    assert model["useCustomProtocol"] is False
    assert model["supportsToolCall"] is True
    assert model["apiKey"] == SECRET_KEY
    query = parse_qs(urlsplit(model["url"]).query)
    assert query == {"key": [SECRET_KEY], "sharecode": [SECRET_SHARE]}
    assert len(list((tmp_path / "backups").glob("models.json.bak-*"))) == 1
