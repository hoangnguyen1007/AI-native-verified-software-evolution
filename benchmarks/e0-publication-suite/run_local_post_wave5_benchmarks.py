#!/usr/bin/env python3
"""Post-Wave-5 live n=5 local benchmark runner against evo-workbench.jar.

Measures exact Cold, Warm NO_CHANGE, Warm 1-File Edit (PetClinic 3-Way), and
strict vs dfd-export profile parity across cached repositories with 100% SHA-256
verification and honest Windows host / non-Ubuntu-LTS provenance tagging.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path
from typing import Any

SUITE_DIR = Path(__file__).resolve().parent
if str(SUITE_DIR) not in sys.path:
    sys.path.insert(0, str(SUITE_DIR))

import env_provenance  # noqa: E402
from run_three_way_benchmark import compute_distribution_stats  # noqa: E402

REPO_ROOT = SUITE_DIR.parent.parent
DEFAULT_JAR = REPO_ROOT / "backend" / "target" / "evo-workbench.jar"
EDIT_MARKER = "private int evoBenchEditMarker() { return 1; }"


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def discover_java_home() -> str:
    env_home = os.environ.get("JAVA_HOME", "").strip()
    if env_home and Path(env_home).is_dir():
        return env_home
    java_bin = shutil.which("java")
    if java_bin:
        return str(Path(java_bin).resolve().parent.parent)
    raise RuntimeError("JAVA_HOME unavailable")


def http_json(url: str, *, method: str = "GET", payload: dict | None = None, timeout: float = 20.0) -> tuple[int, dict]:
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, method=method)
    if payload is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, json.loads(raw) if raw.strip() else {}
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        return exc.code, json.loads(body) if body.strip().startswith("{") else {"raw": body}


def start_workbench(jar_path: Path, repo_dir: Path, coordinate: str, m2_dir: Path, state_dir: Path, log_path: Path, port: int):
    java_home = discover_java_home()
    java_exe = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    cmd = [
        java_exe,
        "-Xms256m",
        "-Xmx2g",
        "-jar",
        str(jar_path),
        str(repo_dir),
        coordinate,
        java_home,
        "21",
        str(m2_dir),
        str(state_dir),
        "--host",
        "127.0.0.1",
        "--port",
        str(port),
    ]
    log_handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(cmd, stdout=log_handle, stderr=subprocess.STDOUT, text=True)
    base_url = f"http://127.0.0.1:{port}"
    deadline = time.monotonic() + 60.0
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            log_handle.close()
            raise RuntimeError(f"Workbench exited early ({proc.returncode}): {log_path.read_text(errors='replace')[-1500:]}")
        try:
            code, doc = http_json(f"{base_url}/api/v1/health", timeout=2.5)
            data = doc.get("data", doc)
            if code == 200 and data.get("status") == "ok":
                return proc, log_handle, base_url
        except Exception:
            pass
        time.sleep(0.3)
    proc.terminate()
    log_handle.close()
    raise RuntimeError(f"Health timeout for {repo_dir}")


def stop_workbench(proc: subprocess.Popen, log_handle) -> None:
    try:
        proc.terminate()
        try:
            proc.wait(timeout=8.0)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=5.0)
    finally:
        log_handle.close()


def run_job(base_url: str, *, mode: str = "SYNTAX_FAST", profile: str = "strict", force: bool = False, timeout_s: float = 180.0) -> dict[str, Any]:
    _, setup_doc = http_json(f"{base_url}/api/v1/analysis/setups")
    setup_id = setup_doc["data"]["items"][0]["id"]
    t0 = time.perf_counter()
    code, post_doc = http_json(
        f"{base_url}/api/v1/analysis/jobs",
        method="POST",
        payload={
            "setup": setup_id,
            "idempotencyKey": f"u62-{mode.lower()}-{profile}-{uuid.uuid4().hex[:10]}",
            "mode": mode,
            "projectionProfile": profile,
            "force": force,
        },
    )
    if code not in (200, 202):
        raise RuntimeError(f"Submit failed: {code} {post_doc}")
    job_id = post_doc["data"]["id"]
    deadline = time.monotonic() + timeout_s
    last_view: dict[str, Any] = {}
    while time.monotonic() < deadline:
        g_code, g_doc = http_json(f"{base_url}/api/v1/analysis/jobs/{job_id}")
        if g_code != 200:
            raise RuntimeError(f"Poll failed: {g_code} {g_doc}")
        view = g_doc["data"]
        last_view = view
        state = view.get("state")
        if state in ("SUCCEEDED", "PARTIAL") and view.get("result") is not None:
            wall_ms = (time.perf_counter() - t0) * 1000.0
            res = view["result"]
            return {
                "state": state,
                "wallMs": round(wall_ms, 2),
                "elapsedMillis": float(view.get("elapsedMillis", wall_ms)),
                "snapshot": res["snapshot"],
                "graph": res["graph"],
                "gapCount": res["gapCount"],
                "reuseDecision": view.get("reuseDecision"),
            }
        if state in ("FAILED", "CANCELLED", "TIMED_OUT", "EMPTY"):
            raise RuntimeError(f"Job {job_id} failed: {state} {view.get('error')}")
        time.sleep(0.2)
    raise RuntimeError(f"Job {job_id} timed out after {timeout_s}s: {last_view.get('state')}/{last_view.get('stage')}")


def insert_java_edit_marker(java_file: Path) -> None:
    text = java_file.read_text(encoding="utf-8")
    if EDIT_MARKER in text:
        return
    idx = text.rfind("}")
    if idx < 0:
        raise RuntimeError(f"Cannot find closing brace in {java_file}")
    updated = text[:idx] + f"\n    {EDIT_MARKER}\n" + text[idx:]
    java_file.write_text(updated, encoding="utf-8")


def bench_petclinic_3way(jar_path: Path, src_repo: Path, repeats: int) -> dict[str, Any]:
    edit_rel = "src/main/java/org/springframework/samples/petclinic/owner/OwnerController.java"
    cold_ms, warm_ms, edit_ms, cold_edit_ms = [], [], [], []
    parity_ok = 0
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-u62-pet-{i}-") as tmp:
            tpath = Path(tmp)
            repo_copy = tpath / "repo"
            shutil.copytree(src_repo, repo_copy, ignore=shutil.ignore_patterns(".git", "target", ".idea", ".mvn"))
            m2 = tpath / "m2"
            st1 = tpath / "state1"
            st2 = tpath / "state2"
            for d in (m2, st1, st2):
                d.mkdir()
            proc, lh, base = start_workbench(jar_path, repo_copy, "https://example.test/spring-petclinic.git", m2, st1, tpath / "s1.log", find_free_port())
            try:
                cold = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False)
                warm = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True)
                insert_java_edit_marker(repo_copy / edit_rel)
                warm_edit = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True)
            finally:
                stop_workbench(proc, lh)

            proc2, lh2, base2 = start_workbench(jar_path, repo_copy, "https://example.test/spring-petclinic.git", m2, st2, tpath / "s2.log", find_free_port())
            try:
                cold_edit = run_job(base2, mode="SYNTAX_FAST", profile="strict", force=False)
            finally:
                stop_workbench(proc2, lh2)

            assert cold["snapshot"] == warm["snapshot"] and cold["graph"] == warm["graph"], "Cold != Warm"
            assert warm_edit["snapshot"] != cold["snapshot"], "Edit failed to update snapshot"
            assert warm_edit["snapshot"] == cold_edit["snapshot"] and warm_edit["graph"] == cold_edit["graph"], "Warm Edit != Cold Edit"
            parity_ok += 1
            cold_ms.append(cold["elapsedMillis"])
            warm_ms.append(warm["elapsedMillis"])
            edit_ms.append(warm_edit["elapsedMillis"])
            cold_edit_ms.append(cold_edit["elapsedMillis"])
            print(f"[petclinic {i+1}/{repeats}] cold={cold['elapsedMillis']}ms warm={warm['elapsedMillis']}ms edit={warm_edit['elapsedMillis']}ms cold_edit={cold_edit['elapsedMillis']}ms parity=OK", flush=True)

    return {
        "repo": "spring-petclinic",
        "mode": "SYNTAX_FAST",
        "profile": "strict",
        "repeats": repeats,
        "sha256_3way_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "warm_1file_edit_elapsed_ms": compute_distribution_stats(edit_ms),
        "cold_edited_elapsed_ms": compute_distribution_stats(cold_edit_ms),
        "raw_runs": {"cold_ms": cold_ms, "warm_ms": warm_ms, "warm_edit_ms": edit_ms, "cold_edited_ms": cold_edit_ms},
    }


def bench_repo_cold_warm(jar_path: Path, label: str, src_repo: Path, coord: str, repeats: int, *, check_dfd: bool = False) -> dict[str, Any]:
    cold_ms, warm_ms, dfd_ms = [], [], []
    parity_ok = 0
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-u62-{label}-{i}-") as tmp:
            tpath = Path(tmp)
            m2 = tpath / "m2"
            st = tpath / "state"
            m2.mkdir()
            st.mkdir()
            proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port())
            try:
                cold = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False)
                warm = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True)
                assert cold["snapshot"] == warm["snapshot"] and cold["graph"] == warm["graph"], f"{label} Cold != Warm"
                row_msg = f"[{label} {i+1}/{repeats}] cold={cold['elapsedMillis']}ms warm={warm['elapsedMillis']}ms gaps={cold['gapCount']}"
                if check_dfd:
                    dfd = run_job(base, mode="SYNTAX_FAST", profile="dfd-export", force=True)
                    assert dfd["snapshot"] == cold["snapshot"], f"{label} strict vs dfd snapshot mismatch"
                    dfd_ms.append(dfd["elapsedMillis"])
                    row_msg += f" dfd={dfd['elapsedMillis']}ms"
                parity_ok += 1
                cold_ms.append(cold["elapsedMillis"])
                warm_ms.append(warm["elapsedMillis"])
                print(row_msg + " parity=OK", flush=True)
            finally:
                stop_workbench(proc, lh)

    out: dict[str, Any] = {
        "repo": label,
        "mode": "SYNTAX_FAST",
        "repeats": repeats,
        "sha256_cold_warm_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "raw_runs": {"cold_ms": cold_ms, "warm_ms": warm_ms},
    }
    if check_dfd:
        out["dfd_export_elapsed_ms"] = compute_distribution_stats(dfd_ms)
        out["raw_runs"]["dfd_ms"] = dfd_ms
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description="Run post-Wave-5 n=5 local benchmarks on cached repos.")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--cache-repos", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\repos"))
    parser.add_argument("--out-json", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\results\wave6-u62\post_wave5_local_n5.json"))
    parser.add_argument("--repeats", type=int, default=5)
    args = parser.parse_args()

    jar_path = args.jar.resolve()
    head_sha = subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], cwd=REPO_ROOT, text=True).strip()
    prov = env_provenance.collect_environment_provenance(execution_target="local-jar", docker_image="")

    results = {
        "schema": "evo.post-wave5-local-n5:v1",
        "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "git_head": head_sha,
        "jar_path": str(jar_path),
        "repeats": args.repeats,
        "environment": prov,
        "benchmarks": {
            "spring_petclinic_3way": bench_petclinic_3way(jar_path, args.cache_repos / "spring-petclinic", args.repeats),
            "shopizer_syntax_fast": bench_repo_cold_warm(jar_path, "shopizer", args.cache_repos / "shopizer", "https://example.test/shopizer.git", args.repeats),
            "microservices_demo_polyglot": bench_repo_cold_warm(jar_path, "microservices-demo", args.cache_repos / "microservices-demo", "https://example.test/microservices-demo.git", args.repeats, check_dfd=True),
        },
    }
    args.out_json.parent.mkdir(parents=True, exist_ok=True)
    args.out_json.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(f"Saved post-Wave-5 benchmark report -> {args.out_json}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
