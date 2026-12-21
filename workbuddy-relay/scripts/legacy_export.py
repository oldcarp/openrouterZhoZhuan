from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.legacy_etl import export_legacy  # noqa: E402


def main() -> int:
    parser = argparse.ArgumentParser(
        description="只读导出旧 Java WorkBuddy Relay 数据库（SQLite 或 PostgreSQL）"
    )
    parser.add_argument(
        "--source",
        required=True,
        help="旧 SQLite 文件路径，或 postgresql:// 连接串（SQLite 以只读 URI 打开）",
    )
    parser.add_argument(
        "--output", required=True, help="导出目录（写入 manifest.json 与 data/*.jsonl）"
    )
    parser.add_argument("--timezone", default="Asia/Shanghai", help="旧 LocalDateTime 解释时区")
    args = parser.parse_args()
    try:
        manifest = export_legacy(args.source, Path(args.output), timezone_name=args.timezone)
    except Exception as exc:
        print(f"legacy export failed: {exc}", file=sys.stderr)
        return 1
    present = [name for name, item in manifest["tables"].items() if item["present"]]
    total_rows = sum(int(item["rowCount"]) for item in manifest["tables"].values())
    summary = {
        "ok": True,
        "output": str(Path(args.output).resolve()),
        "presentTables": len(present),
        "absentTables": len(manifest["tables"]) - len(present),
        "totalRows": total_rows,
        "ignoredSourceTables": manifest.get("ignoredSourceTables", []),
    }
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
