#!/usr/bin/env python3
"""Wave F reproducible local benchmark campaign against backend/target/evo-workbench.jar.

Measures:
  1. Spring PetClinic 3-Way Timing (n=5) in both SYNTAX_FAST and FULL (Cold / Warm NC / Warm 1-File Edit / Cold Edited + SHA-256 parity).
  2. Shopizer (n=5 SYNTAX_FAST 3-Way + 1x FULL Cold/Warm).
  3. Online Boutique (GoogleCloudPlatform/microservices-demo: n=5 SYNTAX_FAST + 1x FULL strict & dfd-export + Comp & 16-edge Conn F1).
  4. TeaStore (DescartesResearch/TeaStore: FULL 3-Way strict & dfd-export + service/EP extraction).
  5. Zero-Touch Blind Holdout (sock-shop & robot-shop: passive SYNTAX_FAST & TOPOLOGY_FAST strict & dfd-export + compose service/edge scoring).
  6. Mega-Repo (thingsboard ~1.95M LOC at -Xmx6g: SYNTAX_FAST Cold/Warm + optional TOPOLOGY_FAST).
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tarfile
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
import evaluate_blind_holdout  # noqa: E402
import run_online_microsecend_benchmark as micro  # noqa: E402
from measurement_provenance import (git_identity, harness_identity, read_job_telemetry,
                                    same_result, sha256_file, write_json)  # noqa: E402
from run_three_way_benchmark import compute_distribution_stats  # noqa: E402

REPO_ROOT = SUITE_DIR.parent.parent
DEFAULT_JAR = REPO_ROOT / "backend" / "target" / "evo-workbench.jar"
EDIT_MARKER = "private int evoBenchEditMarker() { return 1; }"

ONLINE_BOUTIQUE_GT_EDGES_16: set[tuple[str, str]] = {
    ("loadgenerator", "frontend"),
    ("frontend", "adservice"),
    ("frontend", "cartservice"),
    ("frontend", "checkoutservice"),
    ("frontend", "currencyservice"),
    ("frontend", "productcatalogservice"),
    ("frontend", "recommendationservice"),
    ("frontend", "shippingservice"),
    ("recommendationservice", "productcatalogservice"),
    ("cartservice", "redis-cart"),
    ("checkoutservice", "cartservice"),
    ("checkoutservice", "currencyservice"),
    ("checkoutservice", "emailservice"),
    ("checkoutservice", "paymentservice"),
    ("checkoutservice", "productcatalogservice"),
    ("checkoutservice", "shippingservice"),
}

ROBOT_SHOP_GT_SERVICES: set[str] = {
    "mongodb", "redis", "rabbitmq", "catalogue", "user", "cart",
    "mysql", "shipping", "ratings", "payment", "dispatch", "web",
}
ROBOT_SHOP_GT_EDGES: set[tuple[str, str]] = {
    ("catalogue", "mongodb"),
    ("user", "mongodb"),
    ("user", "redis"),
    ("cart", "redis"),
    ("shipping", "mysql"),
    ("ratings", "mysql"),
    ("payment", "rabbitmq"),
    ("dispatch", "rabbitmq"),
    ("web", "catalogue"),
    ("web", "user"),
    ("web", "shipping"),
    ("web", "payment"),
}
SOCK_SHOP_GT_SERVICES: set[str] = {
    "front-end", "edge-router", "catalogue", "catalogue-db", "carts", "carts-db",
    "orders", "orders-db", "shipping", "queue-master", "rabbitmq", "payment",
    "user", "user-db", "user-sim",
}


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


def http_json(url: str, *, method: str = "GET", payload: dict | None = None, timeout: float = 60.0) -> tuple[int, dict]:
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    last_err: Exception | None = None
    for attempt in range(4):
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
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError) as exc:
            last_err = exc
            if attempt < 3:
                time.sleep(1.0 + attempt)
                continue
            raise
    raise RuntimeError(f"http_json failed for {url}: {last_err}")


def start_workbench(
    jar_path: Path,
    repo_dir: Path,
    coordinate: str,
    m2_dir: Path,
    state_dir: Path,
    log_path: Path,
    port: int,
    *,
    xmx: str = "2g",
    extra_args: list[str] | None = None,
):
    java_home = discover_java_home()
    java_exe = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    cmd = [
        java_exe,
        "-Xms256m",
        f"-Xmx{xmx}",
        "-XX:+UseG1GC",
        "-Devo.workbench.buildMode=off",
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
    if extra_args:
        cmd.extend(extra_args)
    log_handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(cmd, stdout=log_handle, stderr=subprocess.STDOUT, text=True)
    base_url = f"http://127.0.0.1:{port}"
    deadline = time.monotonic() + 90.0
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            log_handle.close()
            raise RuntimeError(
                f"Workbench exited early ({proc.returncode}): {log_path.read_text(errors='replace')[-1500:]}"
            )
        try:
            code, doc = http_json(f"{base_url}/api/v1/health", timeout=3.0)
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


def create_scratch_warmup_repo(parent: Path) -> Path:
    warm_dir = parent / "jvm-warmup-repo"
    src_dir = warm_dir / "src" / "main" / "java" / "com" / "acme"
    src_dir.mkdir(parents=True, exist_ok=True)
    (warm_dir / "pom.xml").write_text(
        "<project><modelVersion>4.0.0</modelVersion><groupId>com.acme</groupId>"
        "<artifactId>warmup</artifactId><version>1.0.0</version></project>\n",
        encoding="utf-8",
    )
    (src_dir / "WarmupMarker.java").write_text(
        "package com.acme;\npublic final class WarmupMarker { public int ping() { return 1; } }\n",
        encoding="utf-8",
    )
    return warm_dir


def register_local_connection(base_url: str, repo_dir: Path) -> str:
    code, doc = http_json(
        f"{base_url}/api/v1/analysis/connections",
        method="POST",
        payload={"source": str(repo_dir)},
        timeout=30.0,
    )
    if code not in (200, 201):
        raise RuntimeError(f"Connect failed ({code}): {doc}")
    data = doc.get("data", doc)
    conn_id = str(data.get("setup") or data.get("id") or "")
    if not conn_id:
        raise RuntimeError(f"Missing connection id in response: {doc}")
    return conn_id


def run_job(
    base_url: str,
    *,
    mode: str = "SYNTAX_FAST",
    profile: str = "strict",
    force: bool = False,
    timeout_s: float = 300.0,
    setup_id: str | None = None,
) -> dict[str, Any]:
    if not setup_id:
        _, setup_doc = http_json(f"{base_url}/api/v1/analysis/setups")
        setup_id = setup_doc["data"]["items"][0]["id"]
    t0 = time.perf_counter()
    code, post_doc = http_json(
        f"{base_url}/api/v1/analysis/jobs",
        method="POST",
        payload={
            "setup": setup_id,
            "idempotencyKey": f"wf-{mode.lower()}-{profile}-{uuid.uuid4().hex[:10]}",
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
        if state in ("SUCCEEDED", "PARTIAL", "FAILED", "CANCELLED", "TIMED_OUT", "EMPTY"):
            wall_ms = (time.perf_counter() - t0) * 1000.0
            telemetry = read_job_telemetry(get_telemetry_json(base_url), job_id)
            res = view.get("result") or {}
            observation = {
                "job_id": job_id,
                "state": state,
                "mode": mode,
                "profile": profile,
                "force": force,
                "wallMs": round(wall_ms, 2),
                "elapsedMillis": view.get("elapsedMillis"),
                "snapshot": res.get("snapshot"),
                "graph": res.get("graph"),
                "gapCount": res.get("gapCount"),
                "reuseDecision": view.get("reuseDecision"),
                "stageMillis": telemetry.get("stage_ms", {}),
                "telemetry": telemetry,
                "graphSummary": res.get("graphSummary") or {},
            }
            if state in ("SUCCEEDED", "PARTIAL") and observation["graph"] and observation["snapshot"]:
                return observation
            raise JobMeasurementError(f"JOB_{state}", observation)
        time.sleep(0.2)
    try:
        http_json(f"{base_url}/api/v1/analysis/jobs/{job_id}/cancel", method="POST", payload={})
    except Exception:
        pass
    raise JobMeasurementError("JOB_TIMEOUT", {
        "job_id": job_id, "state": last_view.get("state"), "stage": last_view.get("stage"),
        "mode": mode, "profile": profile, "force": force, "wallMs": round((time.perf_counter() - t0) * 1000, 2),
        "telemetry": read_job_telemetry(get_telemetry_json(base_url), job_id),
    })


def get_telemetry_json(base_url: str):
    def get(path: str) -> dict[str, Any]:
        code, data = http_json(f"{base_url}{path}", timeout=30)
        if code != 200:
            raise RuntimeError("Telemetry HTTP request failed")
        return data
    return get


class JobMeasurementError(RuntimeError):
    def __init__(self, code: str, observation: dict[str, Any]):
        super().__init__(code)
        self.observation = observation


def stage_source(src_repo: Path, frozen: dict[str, Any], destination: Path) -> dict[str, Any]:
    destination.mkdir()
    entries = subprocess.check_output(
        ["git", "-C", str(src_repo), "ls-tree", "-r", "-z", frozen["commit"]]
    )
    gitlink_gaps = []
    for entry in entries.split(b"\0"):
        if entry.startswith(b"160000 commit "):
            header, path = entry.split(b"\t", 1)
            gitlink_gaps.append({"code": "SUBMODULE_COMMIT_REQUIRED", "commit": header.split()[2].decode("ascii"),
                                 "path": path.decode("utf-8", errors="replace")})
    archive = destination.parent / (destination.name + ".tar")
    subprocess.run(["git", "-C", str(src_repo), "archive", "--format=tar", "-o", str(archive),
                    frozen["commit"]], check=True)
    try:
        with tarfile.open(archive) as stream:
            stream.extractall(path=destination, filter="data")
        return {"archive_sha256": sha256_file(archive), "gitlink_gaps": gitlink_gaps}
    finally:
        archive.unlink()


def insert_java_edit_marker(java_file: Path) -> None:
    text = java_file.read_text(encoding="utf-8")
    if EDIT_MARKER in text:
        return
    idx = text.rfind("}")
    if idx < 0:
        raise RuntimeError(f"Cannot find closing brace in {java_file}")
    updated = text[:idx] + f"\n    {EDIT_MARKER}\n" + text[idx:]
    java_file.write_text(updated, encoding="utf-8")


def bench_three_way(
    jar_path: Path,
    repo_label: str,
    src_repo: Path,
    coord: str,
    edit_rel: str,
    *,
    mode: str,
    profile: str = "strict",
    repeats: int = 5,
    m2_source: Path | None = None,
    xmx: str = "2g",
    timeout_s: float = 300.0,
) -> dict[str, Any]:
    cold_ms, warm_ms, warm_forced_ms, edit_ms, cold_edit_ms = [], [], [], [], []
    job_runs = []
    parity_ok = 0
    last_gaps = 0
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-wf-{repo_label}-{mode.lower()}-{i}-") as tmp:
            tpath = Path(tmp)
            repo_copy = tpath / "repo"
            shutil.copytree(src_repo, repo_copy, ignore=shutil.ignore_patterns(".git", "target", ".idea", ".mvn"))
            m2 = m2_source if (m2_source is not None and m2_source.is_dir()) else (tpath / "m2")
            st1 = tpath / "state1"
            st2 = tpath / "state2"
            for d in (m2, st1, st2):
                d.mkdir(parents=True, exist_ok=True)
            warm_scratch = create_scratch_warmup_repo(tpath)
            proc, lh, base = start_workbench(jar_path, warm_scratch, "https://example.test/warmup.git", m2, st1, tpath / "s1.log", find_free_port(), xmx=xmx)
            try:
                if mode == "SYNTAX_FAST":
                    run_job(base, mode="SYNTAX_FAST", profile=profile, force=False, timeout_s=60.0)
                target_setup = register_local_connection(base, repo_copy)
                cold = run_job(base, mode=mode, profile=profile, force=False, timeout_s=timeout_s, setup_id=target_setup)
                warm = run_job(base, mode=mode, profile=profile, force=False, timeout_s=timeout_s, setup_id=target_setup)
                warm_forced = run_job(base, mode=mode, profile=profile, force=True, timeout_s=timeout_s, setup_id=target_setup)
                insert_java_edit_marker(repo_copy / edit_rel)
                warm_edit = run_job(base, mode=mode, profile=profile, force=False, timeout_s=timeout_s, setup_id=target_setup)
            finally:
                stop_workbench(proc, lh)

            proc2, lh2, base2 = start_workbench(jar_path, warm_scratch, "https://example.test/warmup.git", m2, st2, tpath / "s2.log", find_free_port(), xmx=xmx)
            try:
                if mode == "SYNTAX_FAST":
                    run_job(base2, mode="SYNTAX_FAST", profile=profile, force=False, timeout_s=60.0)
                target_setup2 = register_local_connection(base2, repo_copy)
                cold_edit = run_job(base2, mode=mode, profile=profile, force=False, timeout_s=timeout_s, setup_id=target_setup2)
            finally:
                stop_workbench(proc2, lh2)

            if not same_result(cold, warm):
                raise AssertionError(f"{repo_label}/{mode} Cold != Warm NO_CHANGE (reuse)")
            if not same_result(cold, warm_forced):
                raise AssertionError(f"{repo_label}/{mode} Cold != Warm Forced Recompute")
            if warm_edit["snapshot"] == cold["snapshot"]:
                raise AssertionError(f"{repo_label}/{mode} Edit did not change snapshot")
            if not same_result(warm_edit, cold_edit):
                raise AssertionError(f"{repo_label}/{mode} Warm 1-File Edit != Cold Edited")
            job_runs.append({
                "cold": cold, "warm_no_change": warm, "warm_forced": warm_forced,
                "warm_1file_edit": warm_edit, "cold_edited": cold_edit,
                "edit": {"path": edit_rel, "sha256": sha256_file(repo_copy / edit_rel)},
            })
            parity_ok += 1
            last_gaps = cold["gapCount"]
            cold_ms.append(cold["elapsedMillis"])
            warm_ms.append(warm["elapsedMillis"])
            warm_forced_ms.append(warm_forced["elapsedMillis"])
            edit_ms.append(warm_edit["elapsedMillis"])
            cold_edit_ms.append(cold_edit["elapsedMillis"])
            print(
                f"[{repo_label} {mode} {i+1}/{repeats}] cold={cold['elapsedMillis']:.0f}ms "
                f"warm_nc={warm['elapsedMillis']:.0f}ms warm_forced={warm_forced['elapsedMillis']:.0f}ms "
                f"edit={warm_edit['elapsedMillis']:.0f}ms cold_edit={cold_edit['elapsedMillis']:.0f}ms "
                f"gaps={last_gaps} parity=OK",
                flush=True,
            )

    return {
        "repo": repo_label,
        "mode": mode,
        "profile": profile,
        "heap": f"-Xmx{xmx}",
        "cache": "separate_workbench_state_for_cold_and_cold_edited",
        "job_runs": job_runs,
        "repeats": repeats,
        "gap_count": last_gaps,
        "sha256_3way_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "warm_forced_recompute_elapsed_ms": compute_distribution_stats(warm_forced_ms),
        "warm_1file_edit_elapsed_ms": compute_distribution_stats(edit_ms),
        "cold_edited_elapsed_ms": compute_distribution_stats(cold_edit_ms),
        "raw_runs": {
            "cold_ms": cold_ms,
            "warm_ms": warm_ms,
            "warm_forced_ms": warm_forced_ms,
            "warm_edit_ms": edit_ms,
            "cold_edited_ms": cold_edit_ms,
        },
    }


def extract_graph_components_and_edges(base_url: str, graph_id: str, snapshot_id: str) -> dict[str, Any]:
    topo = micro.extract_topology_from_graph(base_url, graph_id, snapshot_id)
    build_comps: list[str] = []
    infra_comps: list[str] = []
    ext_actors: list[str] = []
    for c in topo["raw_components"]:
        kind = c["kind"]
        name = c["name"]
        if kind in ("BUILD_COMPONENT", "SERVICE_COMPONENT"):
            build_comps.append(name)
        elif kind == "INFRA_COMPONENT":
            infra_comps.append(name)
        elif kind == "EXTERNAL_ACTOR":
            ext_actors.append(name)
    edges_norm = {
        (micro.norm_strict(e["source"]), micro.norm_strict(e["target"]))
        for e in topo["raw_edges"]
        if micro.norm_strict(e["source"]) and micro.norm_strict(e["target"]) and micro.norm_strict(e["source"]) != micro.norm_strict(e["target"])
    }
    obs_comps: list[str] = []
    obs_base_req = {
        "context": snapshot_id,
        "scope": "ENTITY",
        "projection": "BOUNDED_UNION",
        "direction": "OUTGOING",
        "relationshipKinds": micro.EDGE_KINDS,
        "limits": {
            "maxDepth": 20, "maxSteps": 100000, "maxResults": 50,
            "maxVertices": 100000, "maxEdges": 500000,
        },
    }
    obs_query_kinds = [
        ("INFRA_COMPONENT", {"architecture.infra-component"}),
        ("BUILD_COMPONENT", {"architecture.service-identity"}),
        ("SERVICE_COMPONENT", {"architecture.service-identity"}),
    ]
    for node_kind, fam_set in obs_query_kinds:
        items_of_kind = micro.fetch_paged(base_url, graph_id, "entities", {
            **obs_base_req,
            "population": {"nodeKinds": [node_kind]},
        })
        for ent in items_of_kind:
            cname = str(ent.get("canonicalName") or ent.get("spelling") or "")
            if not cname:
                continue
            for ref in ent.get("evidence", []):
                ev_res = micro.http_json(base_url, "POST", f"/api/v1/graphs/{graph_id}/queries/evidence", {
                    "request": obs_base_req,
                    "arguments": {"reference": str(ref)},
                })["data"]
                items = ev_res.get("items") or []
                if items and items[0].get("family") in fam_set:
                    cat = str((items[0].get("metadata") or {}).get("infraCategory") or "")
                    if cat == "OBSERVABILITY":
                        obs_comps.append(cname)
                    break
    return {
        "collection": topo["collection"],
        "build_components": sorted(set(build_comps)),
        "infra_components": sorted(set(infra_comps)),
        "observability_components": sorted(set(obs_comps)),
        "external_actors": sorted(set(ext_actors)),
        "leaf_components": [c["name"] for c in topo["leaf_components"]],
        "edges": sorted(f"{a} -> {b}" for a, b in edges_norm),
        "edge_pairs": edges_norm,
        "endpoints": topo.get("raw_endpoints", []),
    }


def bench_online_boutique(jar_path: Path, src_repo: Path, repeats: int, split_doc: dict[str, Any]) -> dict[str, Any]:
    coord = "https://github.com/GoogleCloudPlatform/microservices-demo.git"
    fast_cold, fast_warm, fast_dfd = [], [], []
    fast_parity = 0
    fast_jobs = []
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-wf-ob-fast-{i}-") as tmp:
            tpath = Path(tmp)
            m2, st = tpath / "m2", tpath / "state"
            m2.mkdir()
            st.mkdir()
            proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
            try:
                c = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False)
                w = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False)
                d = run_job(base, mode="SYNTAX_FAST", profile="dfd-export", force=False)
                assert same_result(c, w) and c["snapshot"] == d["snapshot"]
                fast_jobs.append({"cold": c, "warm_no_change": w, "dfd": d})
                fast_parity += 1
                fast_cold.append(c["elapsedMillis"])
                fast_warm.append(w["elapsedMillis"])
                fast_dfd.append(d["elapsedMillis"])
                print(f"[online-boutique SYNTAX_FAST {i+1}/{repeats}] cold={c['elapsedMillis']:.0f}ms warm={w['elapsedMillis']:.0f}ms dfd={d['elapsedMillis']:.0f}ms", flush=True)
            finally:
                stop_workbench(proc, lh)

    # Full run (1x) to evaluate component & 16-edge connection accuracy cleanly
    full_scores: dict[str, Any] = {}
    with tempfile.TemporaryDirectory(prefix="evo-wf-ob-full-") as tmp:
        tpath = Path(tmp)
        m2, st = tpath / "m2", tpath / "state"
        m2.mkdir()
        st.mkdir()
        proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
        try:
            for prof in ("strict", "dfd-export"):
                cold = run_job(base, mode="FULL", profile=prof, force=False, timeout_s=300.0)
                warm = run_job(base, mode="FULL", profile=prof, force=False, timeout_s=300.0)
                assert same_result(cold, warm), f"Online Boutique FULL {prof} Cold!=Warm"
                ext = extract_graph_components_and_edges(base, cold["graph"], cold["snapshot"])
                comp_score = evaluate_blind_holdout.score_online_boutique_components(
                    ext["build_components"], ext["infra_components"], split_doc
                )
                conn_score = micro.compute_prf(ext["edge_pairs"], ONLINE_BOUTIQUE_GT_EDGES_16)
                full_scores[prof] = {
                    "job_runs": {"cold": cold, "warm_no_change": warm},
                    "collection": ext["collection"],
                    "elapsed_ms": cold["elapsedMillis"],
                    "warm_elapsed_ms": warm["elapsedMillis"],
                    "sha256_match": cold["graph"] == warm["graph"],
                    "gap_count": cold["gapCount"],
                    "component_score": comp_score,
                    "connection_16_score": conn_score,
                    "edges": ext["edges"],
                }
                print(
                    f"[online-boutique FULL/{prof}] cold={cold['elapsedMillis']:.0f}ms warm={warm['elapsedMillis']:.0f}ms "
                    f"comp_strict_F1={comp_score['strict_leaf_metrics_vs_core_12']['f1']:.4f} "
                    f"comp_uniq_F1={comp_score['unique_set_metrics_vs_core_12']['f1']:.4f} "
                    f"conn_F1={conn_score['f1']:.4f} (TP={conn_score['tp']},FP={conn_score['fp']},FN={conn_score['fn']})",
                    flush=True,
                )
        finally:
            stop_workbench(proc, lh)

    return {
        "repo": "GoogleCloudPlatform/microservices-demo",
        "heap": "-Xmx3g",
        "syntax_fast_n5": {
            "job_runs": fast_jobs,
            "repeats": repeats,
            "sha256_parity": f"{fast_parity}/{repeats}",
            "cold_elapsed_ms": compute_distribution_stats(fast_cold),
            "warm_no_change_elapsed_ms": compute_distribution_stats(fast_warm),
            "dfd_elapsed_ms": compute_distribution_stats(fast_dfd),
            "raw_runs": {"cold_ms": fast_cold, "warm_ms": fast_warm, "dfd_ms": fast_dfd},
        },
        "full": full_scores,
    }


def count_raw_endpoints_and_families(base_url: str, graph_id: str, snapshot_id: str) -> dict[str, Any]:
    errors = []
    try:
        g_meta = micro.http_json(base_url, "GET", f"/api/v1/graphs/{graph_id}", timeout_s=30)["data"]
        contexts = g_meta["contexts"]
        if not isinstance(contexts, list):
            raise ValueError("Invalid graph contexts")
    except Exception as exc:
        contexts = []
        errors.append({"code": "CONTEXT_DISCOVERY_FAILED", "context": snapshot_id, "error_type": type(exc).__name__})
    base_req = {
        "context": snapshot_id,
        "scope": "ENTITY",
        "projection": "BOUNDED_UNION",
        "direction": "OUTGOING",
        "relationshipKinds": micro.EDGE_KINDS,
        "limits": {
            "maxDepth": 20, "maxSteps": 100000, "maxResults": 50,
            "maxVertices": 100000, "maxEdges": 500000,
        },
    }
    fam_counts: dict[str, int] = {}
    per_ctx: dict[str, int] = {}
    total_nodes = 0
    unredacted_count = 0
    seen_identities: set[str] = set()
    expected_contexts = 0
    complete_contexts = 0

    def context_items(cid: str):
        count = 0
        try:
            for entity in micro.fetch_paged(base_url, graph_id, "entities", {
                **base_req, "context": cid, "population": {"nodeKinds": ["ENDPOINT"]},
            }):
                count += 1
                yield entity
        except Exception as exc:
            errors.append({"code": getattr(exc, "code", "QUERY_REQUEST_FAILED"), "operation": "endpoints",
                           "context": cid, "items_read": count, "page": getattr(exc, "page", None)})

    for ctx in contexts:
        cid = str(ctx.get("identity") or "")
        if not cid or cid == snapshot_id:
            continue
        ss = str(ctx.get("sourceSet") or "").upper()
        if ss in ("TEST", "GENERATED_TEST"):
            continue
        if str(ctx.get("kind") or "") != "java" and str(ctx.get("family") or "") != "analysis.manifest":
            continue
        expected_contexts += 1
        before_errors = len(errors)
        mod_label = str(ctx.get("modulePath") or ctx.get("label") or cid)
        for ent in context_items(cid):
            per_ctx[mod_label] = per_ctx.get(mod_label, 0) + 1
            eid = str(ent.get("identity") or "")
            if eid and eid in seen_identities:
                continue
            if eid:
                seen_identities.add(eid)
            total_nodes += 1
            fam = ""
            for ref in ent.get("evidence", []):
                try:
                    ev_res = micro.http_json(base_url, "POST", f"/api/v1/graphs/{graph_id}/queries/evidence", {
                        "request": {**base_req, "context": cid},
                        "arguments": {"reference": str(ref)},
                    })
                    items = micro.query_data(ev_res, 1)["items"]
                except Exception as exc:
                    errors.append({"code": getattr(exc, "code", "QUERY_REQUEST_FAILED"), "operation": "evidence",
                                   "context": cid, "reference": str(ref)})
                    continue
                if items:
                    fam = str(items[0].get("family") or "")
                    if (items[0].get("metadata") or {}).get("route"):
                        unredacted_count += 1
                    break
            fam_key = fam or "unknown"
            fam_counts[fam_key] = fam_counts.get(fam_key, 0) + 1
        complete_contexts += len(errors) == before_errors
    return {
        "endpoints_total": total_nodes,
        "endpoints_with_route_metadata": unredacted_count,
        "endpoint_families": fam_counts,
        "endpoints_per_context": per_ctx,
        "coverage": {"status": "INCOMPLETE" if errors else "COMPLETE",
                     "expected": None if not contexts and errors else expected_contexts,
                     "complete": complete_contexts, "failed": expected_contexts - complete_contexts,
                     "errors": errors},
    }


def bench_shopizer_inplace(jar_path: Path, src_repo: Path, repeats: int = 5) -> dict[str, Any]:
    cold_ms, warm_ms, warm_forced_ms = [], [], []
    parity_ok = 0
    job_runs = []
    last_gaps = 0
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-wf-shop-inplace-{i}-") as tmp:
            tpath = Path(tmp)
            m2, st = tpath / "m2", tpath / "state"
            m2.mkdir()
            st.mkdir()
            warm_scratch = create_scratch_warmup_repo(tpath)
            proc, lh, base = start_workbench(jar_path, warm_scratch, "https://example.test/warmup.git", m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
            try:
                # Warm JVM JIT + Tree-sitter native library on a 1-file scratch repo before Cold target timing.
                run_job(base, mode="SYNTAX_FAST", profile="strict", force=False, timeout_s=60.0)
                target_setup = register_local_connection(base, src_repo)
                cold = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False, timeout_s=300.0, setup_id=target_setup)
                warm = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False, timeout_s=300.0, setup_id=target_setup)
                warm_forced = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True, timeout_s=300.0, setup_id=target_setup)
                if not same_result(cold, warm) or not same_result(cold, warm_forced):
                    raise AssertionError("shopizer_inplace Cold != Warm NO_CHANGE")
                job_runs.append({"cold": cold, "warm_no_change": warm, "warm_forced": warm_forced})
                parity_ok += 1
                last_gaps = cold["gapCount"]
                cold_ms.append(cold["elapsedMillis"])
                warm_ms.append(warm["elapsedMillis"])
                warm_forced_ms.append(warm_forced["elapsedMillis"])
                print(
                    f"[shopizer SYNTAX_FAST in-place {i+1}/{repeats}] cold={cold['elapsedMillis']:.0f}ms "
                    f"warm_nc={warm['elapsedMillis']:.0f}ms warm_forced={warm_forced['elapsedMillis']:.0f}ms "
                    f"gaps={last_gaps} parity=OK",
                    flush=True,
                )
            finally:
                stop_workbench(proc, lh)
    return {
        "repo": "shopizer",
        "mode": "SYNTAX_FAST",
        "profile": "strict",
        "execution_style": "in_place_no_repo_copy",
        "heap": "-Xmx3g",
        "job_runs": job_runs,
        "repeats": repeats,
        "gap_count": last_gaps,
        "sha256_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "warm_forced_recompute_elapsed_ms": compute_distribution_stats(warm_forced_ms),
        "raw_runs": {"cold_ms": cold_ms, "warm_ms": warm_ms, "warm_forced_ms": warm_forced_ms},
    }


def bench_teastore(
    jar_path: Path,
    src_repo: Path,
    m2_source: Path | None,
) -> dict[str, Any]:
    coord = "https://github.com/DescartesResearch/TeaStore.git"
    edit_rel = "services/tools.descartes.teastore.registry/src/main/java/tools/descartes/teastore/registry/rest/HeartbeatInfo.java"
    strict_3way = bench_three_way(
        jar_path, "teastore", src_repo, coord, edit_rel,
        mode="FULL", profile="strict", repeats=1, m2_source=m2_source, xmx="3g", timeout_s=300.0,
    )
    profile_stats: dict[str, Any] = {}
    with tempfile.TemporaryDirectory(prefix="evo-wf-teastore-ep-") as tmp:
        tpath = Path(tmp)
        m2 = m2_source if (m2_source is not None and m2_source.is_dir()) else (tpath / "m2")
        st = tpath / "state"
        m2.mkdir(parents=True, exist_ok=True)
        st.mkdir(parents=True, exist_ok=True)
        proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
        try:
            for prof in ("strict", "dfd-export"):
                res = run_job(base, mode="FULL", profile=prof, force=False, timeout_s=300.0)
                ext = extract_graph_components_and_edges(base, res["graph"], res["snapshot"])
                raw_ep = count_raw_endpoints_and_families(base, res["graph"], res["snapshot"])
                profile_stats[prof] = {
                    "job_runs": {"analysis": res},
                    "collection": ext["collection"],
                    "elapsed_ms": res["elapsedMillis"],
                    "gap_count": res["gapCount"],
                    "endpoints_total": raw_ep["endpoints_total"],
                    "endpoint_families": raw_ep["endpoint_families"],
                    "endpoints_per_context": raw_ep["endpoints_per_context"],
                    "endpoint_inventory_coverage": raw_ep["coverage"],
                    "endpoints_with_unredacted_route_metadata": raw_ep["endpoints_with_route_metadata"],
                    "unique_topology_endpoints": len(ext["endpoints"]),
                    "evidence_redaction_note": (
                        "none"
                        if (raw_ep["endpoints_total"] == 0 or raw_ep["endpoints_with_route_metadata"] == raw_ep["endpoints_total"])
                        else "some endpoint families were redacted by describeEvidence"
                    ),
                    "edges_count": len(ext["edges"]),
                    "build_components_count": len(ext["build_components"]),
                    "infra_components_count": len(ext["infra_components"]),
                }
                print(
                    f"[teastore FULL/{prof}] elapsed={res['elapsedMillis']:.0f}ms endpoints={raw_ep['endpoints_total']} "
                    f"families={raw_ep['endpoint_families']} unredacted_meta={len(ext['endpoints'])} edges={len(ext['edges'])}",
                    flush=True,
                )
        finally:
            stop_workbench(proc, lh)
    return {"three_way_strict": strict_3way, "profiles": profile_stats, "heap": "-Xmx3g"}


def _norm_service_set(names: list[str]) -> set[str]:
    out: set[str] = set()
    for n in names:
        s = micro.norm_strict(n)
        if s and not s.startswith(("maven:", "gradle:", "plain:", "node:")):
            out.add(s)
    return out


def bench_blind_holdout_repo(
    jar_path: Path,
    name: str,
    src_repo: Path,
    coord: str,
    gt_services: set[str],
    gt_edges: set[tuple[str, str]] | None,
) -> dict[str, Any]:
    out: dict[str, Any] = {"repo": name, "coord": coord, "gt_services": sorted(gt_services), "heap": "-Xmx3g"}
    with tempfile.TemporaryDirectory(prefix=f"evo-wf-blind-{name}-") as tmp:
        tpath = Path(tmp)
        m2, st = tpath / "m2", tpath / "state"
        m2.mkdir()
        st.mkdir()
        proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
        try:
            for mode in ("SYNTAX_FAST", "TOPOLOGY_FAST"):
                mode_res: dict[str, Any] = {}
                for prof in ("strict", "dfd-export"):
                    cold = run_job(base, mode=mode, profile=prof, force=False, timeout_s=300.0)
                    warm = run_job(base, mode=mode, profile=prof, force=False, timeout_s=300.0)
                    assert same_result(cold, warm), f"Blind {name} {mode}/{prof} Cold!=Warm"
                    ext = extract_graph_components_and_edges(base, cold["graph"], cold["snapshot"])
                    pred_services_all = _norm_service_set(ext["leaf_components"])
                    obs_set = _norm_service_set(ext.get("observability_components") or [])
                    pred_services_workload = pred_services_all - obs_set
                    comp_prf_all = micro.compute_prf(pred_services_all, gt_services)
                    comp_prf_workload = micro.compute_prf(pred_services_workload, gt_services)
                    entry: dict[str, Any] = {
                        "job_runs": {"cold": cold, "warm_no_change": warm},
                        "collection": ext["collection"],
                        "cold_elapsed_ms": cold["elapsedMillis"],
                        "warm_elapsed_ms": warm["elapsedMillis"],
                        "sha256_match": cold["graph"] == warm["graph"],
                        "gap_count": cold["gapCount"],
                        "pred_services_all": sorted(pred_services_all),
                        "observability_components": sorted(obs_set),
                        "pred_services": sorted(pred_services_workload),
                        "component_prf_all_infra": comp_prf_all,
                        "component_prf": comp_prf_workload,
                        "edges": ext["edges"],
                    }
                    if gt_edges is not None:
                        entry["connection_prf"] = micro.compute_prf(ext["edge_pairs"], gt_edges)
                    mode_res[prof] = entry
                    print(
                        f"[blind-holdout {name} {mode}/{prof}] cold={cold['elapsedMillis']:.0f}ms warm={warm['elapsedMillis']:.0f}ms "
                        f"workload_F1={comp_prf_workload['f1']:.4f} (TP={comp_prf_workload['tp']},FP={comp_prf_workload['fp']},FN={comp_prf_workload['fn']}) "
                        f"all_F1={comp_prf_all['f1']:.4f} obs={len(obs_set)}",
                        flush=True,
                    )
                out[mode.lower()] = mode_res
        finally:
            stop_workbench(proc, lh)
    return out


def bench_thingsboard(jar_path: Path, src_repo: Path, m2_source: Path | None) -> dict[str, Any]:
    coord = "https://github.com/thingsboard/thingsboard.git"
    result: dict[str, Any] = {"repo": "thingsboard/thingsboard", "heap": "-Xmx6g"}
    with tempfile.TemporaryDirectory(prefix="evo-wf-thingsboard-") as tmp:
        tpath = Path(tmp)
        m2 = m2_source if (m2_source is not None and m2_source.is_dir()) else (tpath / "m2")
        st = tpath / "state"
        m2.mkdir(parents=True, exist_ok=True)
        st.mkdir(parents=True, exist_ok=True)
        proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="6g")
        try:
            for mode in ("SYNTAX_FAST", "TOPOLOGY_FAST"):
                job_runs = {}
                try:
                    cold = run_job(base, mode=mode, profile="strict", force=False, timeout_s=600.0)
                    job_runs["cold"] = cold
                    warm = run_job(base, mode=mode, profile="strict", force=False, timeout_s=600.0)
                    job_runs["warm_no_change"] = warm
                    assert same_result(cold, warm), f"ThingsBoard {mode} Cold!=Warm"
                    g_meta = http_json(f"{base}/api/v1/graphs/{cold['graph']}", timeout=60.0)[1].get("data", {})
                    contexts = [c for c in (g_meta.get("contexts") or []) if isinstance(c, dict)]
                    derived_counts = cold.get("graphSummary") or {
                        "contexts": len(contexts),
                        "nodes": sum(int(c.get("nodeCount", 0)) for c in contexts),
                    }
                    result[mode.lower()] = {
                        "status": cold["state"],
                        "cold_elapsed_ms": cold["elapsedMillis"],
                        "warm_elapsed_ms": warm["elapsedMillis"],
                        "sha256_match": cold["graph"] == warm["graph"],
                        "gap_count": cold["gapCount"],
                        "graph": cold["graph"],
                        "snapshot": cold["snapshot"],
                        "job_runs": job_runs,
                        "counts": derived_counts,
                        "stage_millis": cold.get("stageMillis", {}),
                    }
                    print(
                        f"[thingsboard {mode}] status={cold['state']} cold={cold['elapsedMillis']:.0f}ms "
                        f"warm={warm['elapsedMillis']:.0f}ms gaps={cold['gapCount']} counts={derived_counts}",
                        flush=True,
                    )
                except Exception as exc:
                    if isinstance(exc, JobMeasurementError):
                        job_runs["warm_no_change" if "cold" in job_runs else "cold"] = exc.observation
                    code = str(exc) if isinstance(exc, JobMeasurementError) else type(exc).__name__
                    result[mode.lower()] = {"status": "ERROR", "error": code, "job_runs": job_runs}
                    print(f"[thingsboard {mode}] ERROR: {code}", flush=True)
        finally:
            stop_workbench(proc, lh)
    result["status"] = ("ERROR" if any(result[mode]["status"] == "ERROR" for mode in ("syntax_fast", "topology_fast"))
                        else result["syntax_fast"]["status"])
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Wave F local benchmarks and emit structured JSON.")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--cache-repos", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\repos"))
    parser.add_argument("--m2-cache", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\m2-cache"))
    parser.add_argument("--split-file", type=Path, default=SUITE_DIR / "blind_holdout_split.json")
    parser.add_argument("--out-json", type=Path, required=True)
    parser.add_argument("--source-lock", type=Path,
                        help="A previous local result or measurement manifest to reuse its Git commits.")
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument(
        "--only",
        nargs="*",
        choices=["petclinic", "shopizer", "shopizer_inplace", "online_boutique", "teastore", "blind_holdout", "thingsboard"],
        default=None,
    )
    args = parser.parse_args()
    selected = set(args.only or ["petclinic", "shopizer", "online_boutique", "teastore", "blind_holdout", "thingsboard"])
    if args.repeats < 1:
        parser.error("--repeats must be positive")
    if args.out_json.exists():
        parser.error("Output already exists. Select a fresh --out-json to preserve previous measurements.")
    paths = {
        "petclinic": ("spring-petclinic",),
        "shopizer": ("shopizer",),
        "shopizer_inplace": ("shopizer",),
        "online_boutique": ("microservices-demo",),
        "teastore": ("TeaStore",),
        "blind_holdout": ("blind-holdout/sock-shop", "blind-holdout/robot-shop"),
        "thingsboard": ("thingsboard",),
    }
    previous_sources = None
    if args.source_lock:
        previous = json.loads(args.source_lock.read_text(encoding="utf-8"))
        previous_sources = previous.get("measurement_manifest", previous)["sources"]
    sources = {}
    for name in sorted({name for key in selected for name in paths[key]}):
        original = args.cache_repos / name
        expected = previous_sources[name] if previous_sources is not None else None
        identity = git_identity(original, expected["commit"] if expected else "HEAD")
        if expected and identity != expected:
            raise ValueError(f"Git commit/tree mismatch for {name}")
        sources[name] = identity

    jar = args.jar.resolve()
    manifest = {
        "harness": harness_identity(Path(__file__), "run_online_microsecend_benchmark.py",
                                    "run_three_way_benchmark.py", "env_provenance.py", "evaluate_blind_holdout.py"),
        "jar_sha256": sha256_file(jar),
        "sources": sources,
        "split_sha256": sha256_file(args.split_file),
        "selected": sorted(selected),
        "repeats": args.repeats,
        "build_mode": "off",
        "m2_cache": str(args.m2_cache.resolve()) if args.m2_cache.is_dir() else None,
    }
    with tempfile.TemporaryDirectory(prefix="evo-wavef-pinned-") as tmp:
        staging = Path(tmp)
        staged_jar = staging / jar.name
        shutil.copyfile(jar, staged_jar)
        if sha256_file(staged_jar) != manifest["jar_sha256"]:
            raise ValueError("Workbench JAR changed while staging the run binary")
        manifest["source_archives"] = {}
        for name, identity in sources.items():
            destination = staging / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            manifest["source_archives"][name] = stage_source(args.cache_repos / name, identity, destination)
        return execute_selected(args, selected, staging, staged_jar, manifest)


def execute_selected(args, selected: set[str], staged_repos: Path, jar_path: Path, manifest: dict) -> int:
    split_doc = json.loads(args.split_file.read_text(encoding="utf-8"))
    report = {
        "schema": "evo.wavef-local-benchmarks:v2",
        "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "git_head": manifest["harness"]["commit"],
        "jar_path": str(args.jar.resolve()),
        "repeats": args.repeats,
        "environment": env_provenance.collect_environment_provenance(execution_target="local-jar", docker_image=""),
        "measurement_manifest": manifest,
    }
    failed = False

    def measure(key, repo, benchmark, *positional, section=None, **kwargs):
        nonlocal failed
        try:
            result = benchmark(*positional, **kwargs)
            failed |= result.get("status") == "ERROR"
        except Exception as exc:
            failed = True
            result = {"status": "ERROR", "error": type(exc).__name__}
            if isinstance(exc, JobMeasurementError):
                result.update(error=str(exc), failed_job=exc.observation)
            print(f"[{key}] {result['error']}", flush=True)
        result["provenance"] = {"source": manifest["sources"][repo], "jar_sha256": manifest["jar_sha256"],
                                "source_archive": manifest["source_archives"][repo]}
        (report.setdefault(section, {}) if section else report)[key] = result
        write_json(args.out_json, report)

    if "petclinic" in selected:
        pet_edit = "src/main/java/org/springframework/samples/petclinic/owner/OwnerController.java"
        pet_repo = staged_repos / "spring-petclinic"
        measure("petclinic_syntax_fast", "spring-petclinic", bench_three_way,
            jar_path, "petclinic", pet_repo, "https://github.com/spring-projects/spring-petclinic.git",
            pet_edit, mode="SYNTAX_FAST", repeats=args.repeats, xmx="2g",
        )
        measure("petclinic_full", "spring-petclinic", bench_three_way,
            jar_path, "petclinic", pet_repo, "https://github.com/spring-projects/spring-petclinic.git",
            pet_edit, mode="FULL", repeats=args.repeats, m2_source=args.m2_cache, xmx="3g",
        )

    if "shopizer" in selected:
        shop_repo = staged_repos / "shopizer"
        shop_edit = "sm-shop/src/main/java/com/salesmanager/shop/store/api/v1/category/CategoryApi.java"
        measure("shopizer_syntax_fast", "shopizer", bench_three_way,
            jar_path, "shopizer", shop_repo, "https://github.com/shopizer-ecommerce/shopizer.git",
            shop_edit, mode="SYNTAX_FAST", repeats=args.repeats, xmx="3g",
        )
        measure("shopizer_full", "shopizer", bench_three_way,
            jar_path, "shopizer", shop_repo, "https://github.com/shopizer-ecommerce/shopizer.git",
            shop_edit, mode="FULL", repeats=1, m2_source=args.m2_cache, xmx="5g", timeout_s=600.0,
        )

    if "shopizer_inplace" in selected:
        measure("shopizer_syntax_fast_inplace", "shopizer", bench_shopizer_inplace,
            jar_path, staged_repos / "shopizer", repeats=args.repeats
        )

    if "online_boutique" in selected:
        measure("online_boutique", "microservices-demo", bench_online_boutique,
            jar_path, staged_repos / "microservices-demo", args.repeats, split_doc
        )

    if "teastore" in selected:
        measure("teastore", "TeaStore", bench_teastore,
            jar_path, staged_repos / "TeaStore", args.m2_cache
        )

    if "blind_holdout" in selected:
        measure("sock_shop", "blind-holdout/sock-shop", bench_blind_holdout_repo,
                jar_path, "sock-shop", staged_repos / "blind-holdout" / "sock-shop",
                "https://github.com/microservices-demo/microservices-demo.git",
                SOCK_SHOP_GT_SERVICES, None, section="blind_holdout")
        measure("robot_shop", "blind-holdout/robot-shop", bench_blind_holdout_repo,
                jar_path, "robot-shop", staged_repos / "blind-holdout" / "robot-shop",
                "https://github.com/instana/robot-shop.git",
                ROBOT_SHOP_GT_SERVICES, ROBOT_SHOP_GT_EDGES, section="blind_holdout")

    if "thingsboard" in selected:
        measure("thingsboard", "thingsboard", bench_thingsboard, jar_path, staged_repos / "thingsboard", args.m2_cache)

    write_json(args.out_json, report)
    print(f"Saved Wave F local benchmarks -> {args.out_json}")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
