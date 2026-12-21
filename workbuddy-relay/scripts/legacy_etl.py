from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.legacy_etl import import_legacy  # noqa: E402


def main() -> int:
    parser = argparse.ArgumentParser(
        description="将旧 Java 数据库导出导入新版 WorkBuddy Relay 数据库并生成比对报告"
    )
    parser.add_argument("--input", required=True, help="legacy_export.py 生成的导出目录")
    parser.add_argument(
        "--target",
        required=True,
        help="目标 SQLite 文件路径，或 postgresql:// 连接串（需为空库或配合 --replace-existing）",
    )
    parser.add_argument("--dry-run", action="store_true", help="只校验导出与目标冲突，不写入")
    parser.add_argument(
        "--replace-existing",
        action="store_true",
        help="允许清空目标库中的相关表后重新导入（不会修改旧库）",
    )
    parser.add_argument("--report", help="JSON 报告输出路径（省略则打印到标准输出）")
    parser.add_argument("--timezone", help="覆盖导出清单中的旧时间解释时区")
    parser.add_argument(
        "--check-login",
        action="append",
        default=[],
        metavar="USER:PASSWORD",
        help="导入后实际执行一次 BCrypt 登录校验（不会写入报告或日志）",
    )
    parser.add_argument(
        "--check-api-key",
        default="",
        help="导入后实际执行一次 API Key SHA-256 鉴权查询（不会写入报告或日志）",
    )
    parser.add_argument("--snapshot-files-source", help="旧本地归档目录（governance 快照文件）")
    parser.add_argument("--snapshot-files-target", help="新本地归档目录（复制并校验后重写位置）")
    args = parser.parse_args()

    login_check: tuple[str, str] | None = None
    if args.check_login:
        raw_login = args.check_login[0]
        if ":" not in raw_login:
            print("legacy etl failed: --check-login 需为 USER:PASSWORD", file=sys.stderr)
            return 2
        username, password = raw_login.split(":", 1)
        login_check = (username, password)
    try:
        report = import_legacy(
            args.input,
            args.target,
            dry_run=args.dry_run,
            replace_existing=args.replace_existing,
            login_check=login_check,
            api_key_check=args.check_api_key.strip() or None,
            snapshot_files_source=args.snapshot_files_source,
            snapshot_files_target=args.snapshot_files_target,
            timezone_name=args.timezone,
        )
    except Exception as exc:
        print(f"legacy etl failed: {exc}", file=sys.stderr)
        return 1
    rendered = json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    if args.report:
        report_path = Path(args.report)
        report_path.parent.mkdir(parents=True, exist_ok=True)
        report_path.write_text(rendered, encoding="utf-8")
        prefix = "dry-run " if args.dry_run else ""
        print(f"legacy etl {prefix}ok: {report_path} passed={report['passed']}")
    else:
        print(rendered, end="")
    return 0 if report.get("passed") else 1


if __name__ == "__main__":
    raise SystemExit(main())
