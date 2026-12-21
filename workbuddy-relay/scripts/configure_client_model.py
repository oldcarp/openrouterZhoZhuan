#!/usr/bin/env python3
"""为 WorkBuddy 客户端配置「中转 · Auto」自定义模型（支持多设备）。

WorkBuddy 发布域名的分享校验要求每个请求都带 sharecode；客户端自定义模型
URL 缺 sharecode 会被平台边缘直接返回 403「链接不完整」。本脚本把
sharecode 与中转 Key 一起写入 models.json 的模型 URL，并自动备份原文件。

脚本不会打印 Key/sharecode，也不会把密钥写入日志或备份文件名。
"""

from __future__ import annotations

import argparse
import getpass
import json
import os
import shutil
import sys
import time
from pathlib import Path
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

MODEL_ID = "wb-relay-auto"
MODEL_NAME = "中转 · Auto"
DEFAULT_BASE_URL = "https://openrouter-relay-54907.app.workbuddy.host/v1"
DEFAULT_ENTRY: dict[str, Any] = {
    "id": MODEL_ID,
    "name": MODEL_NAME,
    "vendor": "Custom",
    "supportsToolCall": True,
    "supportsImages": True,
    "supportsReasoning": True,
    "useCustomProtocol": False,
    "maxInputTokens": 131072,
    "maxOutputTokens": 32768,
}


def parse_share(raw: str) -> tuple[str | None, str]:
    value = (raw or "").strip()
    if not value:
        raise ValueError("缺少分享链接或 sharecode")
    if "://" in value:
        parts = urlsplit(value)
        query = dict(parse_qsl(parts.query, keep_blank_values=False))
        sharecode = str(query.get("sharecode") or "").strip()
        if not sharecode:
            raise ValueError("分享链接中缺少 sharecode 参数")
        base = urlunsplit((parts.scheme, parts.netloc, "/v1", "", ""))
        return base, sharecode
    return None, value


def normalize_base(raw: str) -> str:
    parts = urlsplit(raw.strip())
    if parts.scheme not in ("http", "https") or not parts.netloc:
        raise ValueError("base URL 必须是 http/https 地址")
    path = parts.path.rstrip("/")
    if not path:
        path = "/v1"
    return urlunsplit((parts.scheme, parts.netloc, path, "", ""))


def build_url(base: str, key: str, sharecode: str) -> str:
    parts = urlsplit(base)
    pairs = [
        (k, v)
        for k, v in parse_qsl(parts.query, keep_blank_values=True)
        if k not in ("key", "sharecode")
    ]
    pairs.append(("key", key))
    pairs.append(("sharecode", sharecode))
    return urlunsplit((parts.scheme, parts.netloc, parts.path, urlencode(pairs), ""))


def mask_url(url: str) -> str:
    parts = urlsplit(url)
    pairs = []
    for key, value in parse_qsl(parts.query, keep_blank_values=True):
        if key in ("key", "sharecode"):
            pairs.append(f"{key}=<redacted>")
        else:
            pairs.append(f"{key}={value}")
    return urlunsplit((parts.scheme, parts.netloc, parts.path, "&".join(pairs), ""))


def find_monitor_dir(explicit: str | None) -> Path | None:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit).expanduser())
    env_dir = os.environ.get("RELAY_MONITOR_DIR", "").strip()
    if env_dir:
        candidates.append(Path(env_dir).expanduser())
    for parent in Path(__file__).resolve().parents:
        candidates.append(parent / "relay-infra" / "monitor")
    for candidate in candidates:
        if (candidate / "share.txt").is_file() and (
            candidate / "workbuddy_client_creds.json"
        ).is_file():
            return candidate
    return None


def resolve_models_file(explicit: str | None) -> Path:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit).expanduser())
    env_file = os.environ.get("WORKBUDDY_MODELS_FILE", "").strip()
    if env_file:
        candidates.append(Path(env_file).expanduser())
    candidates.append(Path.home() / ".workbuddy" / "models.json")
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(
        "找不到 models.json，请用 --models-file 指定路径（例如 ~/.workbuddy/models.json）"
    )


def resolve_share(args: argparse.Namespace, monitor: Path | None) -> tuple[str | None, str]:
    if args.share_link:
        return parse_share(args.share_link)
    env_link = os.environ.get("RELAY_WORKBUDDY_SHARE_LINK", "").strip()
    if env_link:
        return parse_share(env_link)
    if monitor is not None:
        share_text = (monitor / "share.txt").read_text(encoding="utf-8").strip()
        if share_text:
            return parse_share(share_text.splitlines()[0])
    raw = input("请粘贴 WorkBuddy 应用完整分享链接（含 sharecode）：").strip()
    return parse_share(raw)


def resolve_key(args: argparse.Namespace, monitor: Path | None) -> str:
    env_key = os.environ.get(args.api_key_env, "").strip()
    if env_key:
        return env_key
    if args.api_key_file:
        return Path(args.api_key_file).expanduser().read_text(encoding="utf-8").strip()
    if monitor is not None:
        creds = json.loads((monitor / "workbuddy_client_creds.json").read_text(encoding="utf-8"))
        api_key = str(creds.get("apiKey") or "").strip()
        if api_key:
            return api_key
    return getpass.getpass("请输入中转专用 API Key（不回显）：").strip()


def make_backup(models_file: Path) -> Path:
    backup_dir = models_file.parent / "backups"
    backup_dir.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    backup = backup_dir / f"models.json.bak-{stamp}"
    counter = 1
    while backup.exists():
        backup = backup_dir / f"models.json.bak-{stamp}-{counter}"
        counter += 1
    shutil.copy2(models_file, backup)
    return backup


def find_entry(models: list[dict[str, Any]], model_id: str, model_name: str, host: str):
    for index, model in enumerate(models):
        if isinstance(model, dict) and model.get("id") == model_id:
            return index
    for index, model in enumerate(models):
        if isinstance(model, dict) and model.get("name") == model_name:
            return index
    for index, model in enumerate(models):
        if not isinstance(model, dict):
            continue
        try:
            parts = urlsplit(str(model.get("url") or ""))
        except Exception:
            continue
        if parts.netloc == host and parts.path.rstrip("/") == "/v1":
            return index
    return None


def configure(args: argparse.Namespace) -> int:
    models_file = resolve_models_file(args.models_file)
    monitor = find_monitor_dir(args.monitor_dir)
    link_base, sharecode = resolve_share(args, monitor)
    key = resolve_key(args, monitor)
    if not key:
        raise ValueError("API Key 不能为空")
    base = normalize_base(args.base_url or link_base or DEFAULT_BASE_URL)
    new_url = build_url(base, key, sharecode)

    raw = models_file.read_text(encoding="utf-8")
    models = json.loads(raw)
    if not isinstance(models, list):
        raise ValueError("models.json 顶层必须是数组")

    host = urlsplit(base).netloc
    index = find_entry(models, args.model_id, args.model_name, host)
    changed = False
    if index is None:
        entry = {**DEFAULT_ENTRY, "id": args.model_id, "name": args.model_name}
        entry["url"] = new_url
        entry["apiKey"] = key
        models.append(entry)
        action = "新增模型"
        changed = True
    else:
        entry = models[index]
        action = "更新模型"
        if entry.get("url") != new_url:
            entry["url"] = new_url
            changed = True
        if entry.get("apiKey") != key:
            entry["apiKey"] = key
            changed = True
        if not entry.get("id"):
            entry["id"] = MODEL_ID
            changed = True
        if not entry.get("name"):
            entry["name"] = MODEL_NAME
            changed = True

    if args.dry_run:
        print(f"[dry-run] 将{action}：{entry.get('id')} ({entry.get('name')})")
        print(f"[dry-run] URL：{mask_url(new_url)}")
        print("[dry-run] 未写入任何文件")
        return 0

    if not changed:
        print(f"已是最新配置，无需修改：{models_file}")
        print(f"模型：{entry.get('id')} ({entry.get('name')})")
        print(f"URL：{mask_url(new_url)}")
        print("如客户端仍报 403，请完全退出 WorkBuddy（含托盘）后重新打开。")
        return 0

    backup = make_backup(models_file)
    indent = 2 if "\n  " in raw or not raw.strip() else 4
    newline = "\n" if raw.endswith("\n") else ""
    output = json.dumps(models, ensure_ascii=False, indent=indent) + newline
    temp_file = models_file.with_name(models_file.name + ".tmp")
    temp_file.write_text(output, encoding="utf-8")
    os.replace(temp_file, models_file)

    print(f"{action}成功：{models_file}")
    print(f"模型：{entry.get('id')} ({entry.get('name')})")
    print(f"URL：{mask_url(new_url)}（已包含 key 与 sharecode）")
    print(f"原配置备份：{backup}")
    print("请完全退出 WorkBuddy（含托盘）后重新打开，再新建会话选择「中转 · Auto」。")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="为 WorkBuddy 客户端写入带 sharecode+key 的中转自定义模型配置"
    )
    parser.add_argument(
        "--models-file", help="models.json 绝对路径（默认 ~/.workbuddy/models.json）"
    )
    parser.add_argument("--monitor-dir", help="relay-infra/monitor 目录（读取 share.txt 与凭据）")
    parser.add_argument("--share-link", help="WorkBuddy 应用完整分享链接（含 sharecode）")
    parser.add_argument(
        "--base-url", help="中转 API 基地址（默认由分享链接推导为 https://host/v1）"
    )
    parser.add_argument("--api-key-file", help="保存中转 Key 的文本文件")
    parser.add_argument(
        "--api-key-env",
        default="RELAY_WORKBUDDY_CLIENT_KEY",
        help="读取 Key 的环境变量名（默认 RELAY_WORKBUDDY_CLIENT_KEY）",
    )
    parser.add_argument("--model-id", default=MODEL_ID, help="模型 ID（默认 wb-relay-auto）")
    parser.add_argument("--model-name", default=MODEL_NAME, help="模型显示名（默认 中转 · Auto）")
    parser.add_argument("--dry-run", action="store_true", help="只显示将写入的脱敏配置，不修改文件")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return configure(args)
    except (ValueError, FileNotFoundError, json.JSONDecodeError, OSError) as exc:
        print(f"配置失败：{exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
