from __future__ import annotations

import sqlite3
import tempfile
from datetime import datetime
from pathlib import Path

from fastapi import APIRouter
from fastapi.responses import FileResponse
from starlette.background import BackgroundTask

from ..errors import ApiError
from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/backup")


def _sqlite_path(services: ServicesDep) -> Path:
    url = services.settings.sqlalchemy_url()
    if not url.startswith("sqlite:///"):
        raise ApiError.bad_request("当前使用外部数据库，请使用数据库自带的备份工具")
    return Path(url[len("sqlite:///") :])


def _remove_tree(directory: str) -> None:
    target = Path(directory)
    for child in target.glob("*"):
        try:
            child.unlink()
        except OSError:
            pass
    try:
        target.rmdir()
    except OSError:
        pass


@router.get("/sqlite")
def download_sqlite_backup(identity: AdminDep, services: ServicesDep) -> FileResponse:
    """在线生成一份一致性 SQLite 快照并下载，供沙箱外保存（WB-09 备份出沙箱）。"""
    source = _sqlite_path(services)
    if not source.exists():
        raise ApiError.not_found("SQLite 数据库文件不存在")
    work_dir = tempfile.mkdtemp(prefix="relay-backup-")
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    file_name = f"relay-{stamp}.db"
    target = Path(work_dir) / file_name
    src_conn = sqlite3.connect(str(source), timeout=10)
    try:
        dst_conn = sqlite3.connect(str(target))
        try:
            src_conn.backup(dst_conn)
            check = dst_conn.execute("PRAGMA integrity_check").fetchone()
            if not check or str(check[0]).lower() != "ok":
                raise ApiError(500, "backup_failed", "SQLite 备份完整性校验失败")
        finally:
            dst_conn.close()
    except ApiError:
        _remove_tree(work_dir)
        raise
    except sqlite3.Error as exc:
        _remove_tree(work_dir)
        raise ApiError(500, "backup_failed", "SQLite 在线备份失败") from exc
    finally:
        src_conn.close()
    size = target.stat().st_size
    services.audit.record(
        identity,
        "backup.download",
        "SQLITE_BACKUP",
        file_name,
        {"sizeBytes": size},
    )
    return FileResponse(
        path=str(target),
        media_type="application/octet-stream",
        filename=file_name,
        background=BackgroundTask(_remove_tree, work_dir),
    )
