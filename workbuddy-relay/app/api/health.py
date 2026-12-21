from __future__ import annotations

import os
import platform
import time

from fastapi import APIRouter
from fastapi.responses import Response

from .dependencies import ServicesDep

router = APIRouter()
STARTED_MONOTONIC = time.monotonic()


def _process_rss_mb() -> float | None:
    try:
        with open("/proc/self/statm", encoding="ascii") as handle:
            fields = handle.read().split()
        pages = int(fields[1])
        return round(pages * os.sysconf("SC_PAGE_SIZE") / (1024 * 1024), 2)
    except (OSError, ValueError, IndexError, AttributeError):
        pass
    if platform.system() != "Windows":
        return None
    try:
        import ctypes
        import ctypes.wintypes as wt

        class _ProcessMemoryCounters(ctypes.Structure):
            _fields_ = [
                ("cb", wt.DWORD),
                ("PageFaultCount", wt.DWORD),
                ("PeakWorkingSetSize", ctypes.c_size_t),
                ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t),
                ("PeakPagefileUsage", ctypes.c_size_t),
            ]

        kernel32 = ctypes.windll.kernel32
        psapi = ctypes.windll.psapi
        handle = kernel32.OpenProcess(0x1000 | 0x0010, False, os.getpid())
        if not handle:
            return None
        try:
            counters = _ProcessMemoryCounters()
            counters.cb = ctypes.sizeof(_ProcessMemoryCounters)
            if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
                return None
            return round(counters.WorkingSetSize / (1024 * 1024), 2)
        finally:
            kernel32.CloseHandle(handle)
    except Exception:
        return None


@router.get("/healthz")
def healthz() -> dict[str, str]:
    return {"status": "UP"}


@router.get("/actuator/health")
def actuator_health() -> dict[str, str]:
    return {"status": "UP"}


@router.get("/actuator/info")
def actuator_info(services: ServicesDep) -> dict:
    return {
        "build": {
            "artifact": "openrouter-relay",
            "name": "workbuddy-relay",
            "version": services.settings.version,
        },
        "runtime": {
            "python": platform.python_version(),
            "implementation": platform.python_implementation(),
            "system": platform.system(),
            "pid": os.getpid(),
            "uptimeSeconds": round(time.monotonic() - STARTED_MONOTONIC, 1),
            "rssMb": _process_rss_mb(),
        },
    }


@router.get("/actuator/prometheus")
def actuator_prometheus(services: ServicesDep) -> Response:
    return Response(
        content=services.metrics.render(),
        media_type=services.metrics.content_type(),
    )
