"""Reproducible inputs, atomic outputs and job telemetry for benchmark runners."""

from __future__ import annotations

import hashlib
import json
import re
import subprocess
import tempfile
from pathlib import Path


def sha256_file(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def git_text(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(root), *args], text=True).strip()


def git_identity(root: Path, ref: str = "HEAD") -> dict:
    return {
        "commit": git_text(root, "rev-parse", "--verify", f"{ref}^{{commit}}"),
        "tree": git_text(root, "rev-parse", "--verify", f"{ref}^{{tree}}"),
    }


def harness_identity(entrypoint: Path, *dependencies: str) -> dict:
    root = entrypoint.resolve().parents[2]
    return {
        **git_identity(root),
        "workspace_dirty": bool(git_text(root, "status", "--porcelain", "--untracked-files=normal")),
        "files_sha256": {path.name: sha256_file(path) for path in
                         (entrypoint, Path(__file__), *(entrypoint.with_name(n) for n in dependencies))},
    }


def write_json(path: Path, payload: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as stream:
        tmp = Path(stream.name)
        try:
            json.dump(payload, stream, indent=2)
            stream.write("\n")
        except BaseException:
            stream.close()
            tmp.unlink()
            raise
    try:
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)


def load_measurement_output(path: Path, manifest: dict) -> dict:
    if not path.exists():
        return {}
    output = json.loads(path.read_text(encoding="utf-8"))
    if output.get("measurement_manifest") != manifest:
        raise ValueError(f"Incompatible measurement manifest in {path}; choose a fresh output location")
    return output


def read_job_telemetry(get_json, job_id: str) -> dict:
    """Read the same endpoint as the three-way runner, with explicit missing-data states."""
    path = f"/api/v1/analysis/jobs/{job_id}/telemetry"
    try:
        response = get_json(path)
        telemetry = response.get("data", response)
        if not isinstance(telemetry, dict) or telemetry.get("jobId") != job_id:
            return {"status": "MISSING", "code": "TELEMETRY_INVALID_RESPONSE"}
        raw_stages = telemetry.get("stageMillis")
        stage_ms = {key: value for key, value in raw_stages.items()
                    if type(value) in (int, float) and value >= 0} if isinstance(raw_stages, dict) else {}
        total_ms = telemetry.get("totalElapsedMillis")
        valid_total = type(total_ms) in (int, float) and total_ms >= 0
        queued_ms = stage_ms.get("QUEUED")
        worker_ms = None
        if valid_total and queued_ms is not None and queued_ms <= total_ms:
            worker_ms = total_ms - queued_ms
        elif valid_total and total_ms == 0:
            worker_ms = 0
        reused = telemetry.get("reused", False)
        if not valid_total:
            status, code = "INCOMPLETE", "SERVER_TIME_MISSING"
        elif reused and not (set(stage_ms) - {"QUEUED"}):
            status, code = "NOT_APPLICABLE", "JOB_REUSED"
        elif not (set(stage_ms) - {"QUEUED"}):
            status, code = "INCOMPLETE", "STAGE_TIMINGS_MISSING"
        elif worker_ms is None:
            status, code = "INCOMPLETE", "QUEUE_TIME_MISSING_OR_INVALID"
        else:
            status, code = "COMPLETE", None
        return {
            "status": status, "code": code, "worker_ms": worker_ms,
            "server_elapsed_ms": total_ms if valid_total else None, "queued_ms": queued_ms,
            "stage_ms": stage_ms, "stages": telemetry.get("stages"), "reused": reused,
            "cache_metrics": telemetry.get("cacheMetrics"), "incremental": telemetry.get("incremental"),
            "acquisition_summary": telemetry.get("acquisitionSummary"),
        }
    except Exception as exc:
        return {"status": "MISSING", "code": "TELEMETRY_REQUEST_FAILED", "error_type": type(exc).__name__}


def same_result(left: dict, right: dict) -> bool:
    return (bool(left.get("snapshot") and left.get("graph"))
            and left.get("snapshot") == right.get("snapshot")
            and left.get("graph") == right.get("graph"))


def is_git_oid(value: object) -> bool:
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", value) is not None
