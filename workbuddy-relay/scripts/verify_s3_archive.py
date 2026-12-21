from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import httpx

ROOT = Path(__file__).resolve().parents[1]


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def _wait_ready(client: httpx.Client, proc: subprocess.Popen, timeout: float = 40.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if proc.poll() is not None:
            raise RuntimeError("relay exited before becoming ready")
        try:
            response = client.get("/actuator/health", timeout=2.0)
            if response.status_code == 200 and response.json().get("status") == "UP":
                return
        except Exception:
            pass
        time.sleep(1.5)
    raise TimeoutError("relay did not become ready")


def _local_object_path(storage_dir: Path, bucket: str, object_key: str) -> Path:
    direct = storage_dir / bucket / object_key
    if direct.is_file():
        return direct
    matches = list((storage_dir / bucket).rglob(Path(object_key).name))
    if matches:
        return matches[0]
    return direct


def verify_s3(
    *,
    endpoint: str,
    region: str,
    bucket: str,
    prefix: str,
    access_key: str,
    secret_key: str,
    session_token: str = "",
    path_style: bool = True,
    storage_dir: Path | None = None,
    output: Path | None = None,
) -> dict[str, Any]:
    if not endpoint.strip() or not bucket.strip() or not access_key or not secret_key:
        raise ValueError("endpoint/bucket/access-key/secret-key 不能为空")
    work_dir = Path(tempfile.mkdtemp(prefix="relay-s3-verify-"))
    port = _free_port()
    base = f"http://127.0.0.1:{port}"
    env = {
        "PATH": os.environ.get("PATH", ""),
        "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
        "TEMP": os.environ.get("TEMP", str(work_dir)),
        "TMP": os.environ.get("TMP", str(work_dir)),
        "PYTHONPATH": str(ROOT),
        "PYTHONIOENCODING": "utf-8",
        "PORT": str(port),
        "RELAY_RUNTIME_MODE": "production",
        "OPENROUTER_API_KEY": "sk-or-v1-" + "s" * 32,
        "RELAY_ADMIN_USERNAME": "admin",
        "DATA_DIR": str(work_dir / "data"),
        "RELAY_ALLOW_SQLITE_PRODUCTION": "true",
        "RELAY_GOVERNANCE_ARCHIVE_MODE": "s3",
        "GOVERNANCE_S3_ENDPOINT": endpoint.strip(),
        "GOVERNANCE_S3_REGION": region.strip() or "us-east-1",
        "GOVERNANCE_S3_BUCKET": bucket.strip(),
        "GOVERNANCE_S3_PREFIX": prefix.strip().strip("/"),
        "GOVERNANCE_S3_ACCESS_KEY": access_key,
        "GOVERNANCE_S3_SECRET_KEY": secret_key,
        "GOVERNANCE_S3_SESSION_TOKEN": session_token,
        "RELAY_GOVERNANCE_S3_PATH_STYLE": "true" if path_style else "false",
        "RELAY_RATE_LIMIT_IP_RPM": "1000",
        "RELAY_RATE_LIMIT_GLOBAL_RPM": "1000",
        "RELAY_BACKGROUND_TASKS_ENABLED": "false",
        "LOG_LEVEL": "INFO",
    }
    log_path = work_dir / "relay.log"
    log_handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(
        [sys.executable, "-m", "app"],
        cwd=str(work_dir),
        env=env,
        stdout=log_handle,
        stderr=subprocess.STDOUT,
    )
    checks: dict[str, Any] = {}
    details: dict[str, Any] = {}
    try:
        with httpx.Client(base_url=base, timeout=60.0, trust_env=False) as client:
            _wait_ready(client, proc)
            register = client.post(
                "/v1/auth/register",
                json={
                    "username": "admin",
                    "email": "admin@s3verify.test",
                    "password": "S3Verify-" + secrets_token(),
                },
            )
            # 使用固定口令避免忘记，但仍不写入报告
            if register.status_code != 200:
                # 若同名用户已存在（一般不会），重置为全新临时目录不会发生
                raise RuntimeError(f"register failed: {register.status_code}")
            key = register.json()["apiKey"]
            headers = {"x-relay-api-key": key}
            checks["service_started_production_s3_mode"] = True

            def create_snapshot() -> dict[str, Any]:
                response = client.post("/v1/admin/governance/snapshots", headers=headers)
                if response.status_code != 200:
                    raise RuntimeError(
                        f"snapshot create failed: {response.status_code} {response.text[:200]}"
                    )
                return response.json()

            first = create_snapshot()
            archive_location = str(first.get("archiveLocation") or "")
            details["firstSnapshot"] = {
                "id": first.get("id"),
                "archiveStatus": first.get("archiveStatus"),
                "archiveTarget": first.get("archiveTarget"),
                "archiveLocation": archive_location,
                "payloadHash": first.get("payloadHash"),
                "payloadSizeBytes": first.get("payloadSizeBytes"),
            }
            checks["snapshot_archived_to_s3"] = (
                first.get("archiveStatus") == "ARCHIVED"
                and first.get("archiveTarget") == "S3"
                and archive_location.startswith(f"s3://{bucket}/")
                and (prefix.strip("/") in archive_location)
            )

            objects = client.get("/v1/admin/governance/archive-objects", headers=headers).json()
            target_obj = next(
                (item for item in objects if item.get("snapshotId") == first.get("id")), None
            )
            if target_obj is None:
                raise RuntimeError("S3 archive object row not found")
            details["object"] = {
                "id": target_obj.get("id"),
                "target": target_obj.get("target"),
                "bucket": target_obj.get("bucket"),
                "objectKey": target_obj.get("objectKey"),
                "sizeBytes": target_obj.get("sizeBytes"),
            }
            checks["archive_object_registered"] = target_obj.get("target") == "S3" and str(
                target_obj.get("objectKey", "")
            ).startswith(prefix.strip("/") + "/")

            verify = client.post(
                f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify",
                headers=headers,
            ).json()
            checks["s3_verify_verified"] = (
                verify.get("status") == "VERIFIED"
                and verify.get("checksumMatches") is True
                and verify.get("sizeMatches") is True
            )
            restore_verify = client.post(
                f"/v1/admin/governance/archive-objects/{target_obj['id']}/restore-verify",
                headers=headers,
            ).json()
            checks["s3_restore_verify_verified"] = (
                restore_verify.get("status") == "VERIFIED"
                and restore_verify.get("restoreVerified") is True
            )
            details["verify"] = {
                "verifyStatus": verify.get("status"),
                "restoreStatus": restore_verify.get("status"),
                "restoreVerified": restore_verify.get("restoreVerified"),
            }

            # 下载 payload 与 S3 归档对象内容哈希一致
            download = client.get(
                f"/v1/admin/governance/snapshots/{first['id']}/download", headers=headers
            )
            checks["snapshot_download_hash_matches"] = (
                download.status_code == 200
                and hashlib.sha256(download.content).hexdigest() == first.get("payloadHash")
            )

            second = create_snapshot()
            objects = client.get("/v1/admin/governance/archive-objects", headers=headers).json()
            checks["second_snapshot_archived"] = (
                second.get("archiveStatus") == "ARCHIVED" and len(objects) >= 2
            )
            batch = client.post(
                "/v1/admin/governance/archive-objects/verify-batch?limit=10", headers=headers
            ).json()
            checks["s3_verify_batch_all_verified"] = len(batch) >= 2 and all(
                item.get("status") == "VERIFIED" for item in batch
            )
            stats = client.get("/v1/admin/governance/archive-objects/stats", headers=headers).json()
            details["stats"] = {
                "totalObjects": stats.get("totalObjects"),
                "byTarget": stats.get("byTarget"),
                "byVerificationStatus": stats.get("byVerificationStatus"),
            }
            checks["s3_stats_consistent"] = (
                int((stats.get("byTarget") or {}).get("S3", 0)) >= 2
                and int((stats.get("byVerificationStatus") or {}).get("VERIFIED", 0)) >= 2
            )
            lifecycle = client.get(
                "/v1/admin/governance/archive-objects/lifecycle-policy", headers=headers
            ).json()
            details["lifecycle"] = {
                "archiveMode": lifecycle.get("archiveMode"),
                "s3LifecycleEnabled": lifecycle.get("s3LifecycleEnabled"),
                "s3RuleId": lifecycle.get("s3RuleId"),
                "retentionDays": lifecycle.get("retentionDays"),
            }
            checks["s3_lifecycle_policy"] = (
                lifecycle.get("archiveMode") == "s3" and lifecycle.get("s3LifecycleEnabled") is True
            )

            # 本机 S3 服务可通过 storage_dir 做篡改/删除恢复演练（云目标跳过）
            if storage_dir is not None:
                object_key = str(target_obj["objectKey"])
                file_path = _local_object_path(storage_dir, bucket, object_key)
                if not file_path.is_file():
                    raise RuntimeError(f"local S3 object file not found: {file_path}")
                original = file_path.read_bytes()
                checks["local_s3_object_created"] = len(original) == int(
                    first.get("payloadSizeBytes") or 0
                )
                tamper_statuses: dict[str, Any] = {}
                file_path.write_bytes(b"tampered-" + original)
                time.sleep(1.5)
                corrupted = client.post(
                    f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify",
                    headers=headers,
                ).json()

                def _summary(item: dict[str, Any]) -> dict[str, Any]:
                    return {
                        "status": item.get("status"),
                        "error": item.get("error"),
                        "actualSizeBytes": item.get("actualSizeBytes"),
                        "expectedSizeBytes": item.get("expectedSizeBytes"),
                    }

                tamper_statuses["afterCorrupt"] = _summary(corrupted)
                checks["s3_tamper_detected_corrupted"] = (
                    corrupted.get("status") == "CORRUPTED"
                    and corrupted.get("checksumMatches") is False
                )
                file_path.write_bytes(original)
                time.sleep(1.5)
                restored = client.post(
                    f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify",
                    headers=headers,
                ).json()
                tamper_statuses["afterRestore"] = _summary(restored)
                checks["s3_tamper_restore_verified"] = restored.get("status") == "VERIFIED"
                file_path.unlink()
                time.sleep(1.5)
                missing = client.post(
                    f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify",
                    headers=headers,
                ).json()
                tamper_statuses["afterDelete"] = _summary(missing)
                checks["s3_missing_detected"] = missing.get("status") == "MISSING"
                file_path.parent.mkdir(parents=True, exist_ok=True)
                file_path.write_bytes(original)
                time.sleep(1.5)
                final_verify = client.post(
                    f"/v1/admin/governance/archive-objects/{target_obj['id']}/restore-verify",
                    headers=headers,
                ).json()
                tamper_statuses["afterFinalRestore"] = _summary(final_verify)
                checks["s3_final_restore_verify"] = (
                    final_verify.get("status") == "VERIFIED"
                    and final_verify.get("restoreVerified") is True
                )
                details["tamperDrill"] = {
                    "objectFile": str(file_path),
                    "statuses": tamper_statuses,
                    "steps": ["CORRUPTED", "VERIFIED", "MISSING", "VERIFIED"],
                }
            failed = [name for name, value in checks.items() if not value]
            report = {
                "format": "workbuddy-relay-s3-verify",
                "formatVersion": 1,
                "generatedAt": datetime.now(UTC).isoformat(timespec="seconds"),
                "endpoint": endpoint,
                "region": region,
                "bucket": bucket,
                "prefix": prefix,
                "pathStyle": path_style,
                "storageDirProvided": storage_dir is not None,
                "checks": checks,
                "details": details,
                "failedChecks": failed,
                "passed": not failed,
            }
            if output is not None:
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_text(
                    json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                    encoding="utf-8",
                )
            return report
    finally:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=10)
        log_handle.close()
        shutil.rmtree(work_dir, ignore_errors=True)


def secrets_token() -> str:
    import secrets

    return secrets.token_urlsafe(8)


def main() -> int:
    parser = argparse.ArgumentParser(description="真实 S3/S3 兼容目标治理快照归档验证")
    parser.add_argument("--endpoint", required=True)
    parser.add_argument("--region", default="us-east-1")
    parser.add_argument("--bucket", required=True)
    parser.add_argument("--prefix", default="governance/snapshots")
    parser.add_argument("--access-key", required=True)
    parser.add_argument("--secret-key", required=True)
    parser.add_argument("--session-token", default="")
    parser.add_argument("--no-path-style", action="store_true")
    parser.add_argument(
        "--storage-dir", default="", help="本机 S3 兼容服务的数据根目录（用于篡改/删除演练）"
    )
    parser.add_argument("--output", default="")
    args = parser.parse_args()
    try:
        report = verify_s3(
            endpoint=args.endpoint,
            region=args.region,
            bucket=args.bucket,
            prefix=args.prefix,
            access_key=args.access_key,
            secret_key=args.secret_key,
            session_token=args.session_token,
            path_style=not args.no_path_style,
            storage_dir=Path(args.storage_dir) if args.storage_dir else None,
            output=Path(args.output) if args.output else None,
        )
    except Exception as exc:
        print(f"s3 verify failed: {exc}", file=sys.stderr)
        return 1
    summary = {
        "passed": report["passed"],
        "failedChecks": report["failedChecks"],
        "checks": report["checks"],
        "details": report["details"],
    }
    print(json.dumps(summary, ensure_ascii=False))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
