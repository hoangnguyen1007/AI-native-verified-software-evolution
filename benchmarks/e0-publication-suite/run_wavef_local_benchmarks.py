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


def run_job(
    base_url: str,
    *,
    mode: str = "SYNTAX_FAST",
    profile: str = "strict",
    force: bool = False,
    timeout_s: float = 300.0,
) -> dict[str, Any]:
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
                "stageMillis": view.get("stageMillis", {}),
                "graphSummary": res.get("graphSummary") or {},
            }
        if state in ("FAILED", "CANCELLED", "TIMED_OUT", "EMPTY"):
            raise RuntimeError(f"Job {job_id} failed: {state} {view.get('error')}")
        time.sleep(0.2)
    try:
        http_json(f"{base_url}/api/v1/analysis/jobs/{job_id}/cancel", method="POST", payload={})
    except Exception:
        pass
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
    cold_ms, warm_ms, edit_ms, cold_edit_ms = [], [], [], []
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
            proc, lh, base = start_workbench(jar_path, repo_copy, coord, m2, st1, tpath / "s1.log", find_free_port(), xmx=xmx)
            try:
                cold = run_job(base, mode=mode, profile=profile, force=False, timeout_s=timeout_s)
                warm = run_job(base, mode=mode, profile=profile, force=True, timeout_s=timeout_s)
                insert_java_edit_marker(repo_copy / edit_rel)
                warm_edit = run_job(base, mode=mode, profile=profile, force=True, timeout_s=timeout_s)
            finally:
                stop_workbench(proc, lh)

            proc2, lh2, base2 = start_workbench(jar_path, repo_copy, coord, m2, st2, tpath / "s2.log", find_free_port(), xmx=xmx)
            try:
                cold_edit = run_job(base2, mode=mode, profile=profile, force=False, timeout_s=timeout_s)
            finally:
                stop_workbench(proc2, lh2)

            if cold["snapshot"] != warm["snapshot"] or cold["graph"] != warm["graph"]:
                raise AssertionError(f"{repo_label}/{mode} Cold != Warm NO_CHANGE")
            if warm_edit["snapshot"] == cold["snapshot"]:
                raise AssertionError(f"{repo_label}/{mode} Edit did not change snapshot")
            if warm_edit["snapshot"] != cold_edit["snapshot"] or warm_edit["graph"] != cold_edit["graph"]:
                raise AssertionError(f"{repo_label}/{mode} Warm 1-File Edit != Cold Edited")
            parity_ok += 1
            last_gaps = cold["gapCount"]
            cold_ms.append(cold["elapsedMillis"])
            warm_ms.append(warm["elapsedMillis"])
            edit_ms.append(warm_edit["elapsedMillis"])
            cold_edit_ms.append(cold_edit["elapsedMillis"])
            print(
                f"[{repo_label} {mode} {i+1}/{repeats}] cold={cold['elapsedMillis']:.0f}ms "
                f"warm={warm['elapsedMillis']:.0f}ms edit={warm_edit['elapsedMillis']:.0f}ms "
                f"cold_edit={cold_edit['elapsedMillis']:.0f}ms gaps={last_gaps} parity=OK",
                flush=True,
            )

    return {
        "repo": repo_label,
        "mode": mode,
        "profile": profile,
        "repeats": repeats,
        "gap_count": last_gaps,
        "sha256_3way_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "warm_1file_edit_elapsed_ms": compute_distribution_stats(edit_ms),
        "cold_edited_elapsed_ms": compute_distribution_stats(cold_edit_ms),
        "raw_runs": {
            "cold_ms": cold_ms,
            "warm_ms": warm_ms,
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
    return {
        "build_components": sorted(set(build_comps)),
        "infra_components": sorted(set(infra_comps)),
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
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-wf-ob-fast-{i}-") as tmp:
            tpath = Path(tmp)
            m2, st = tpath / "m2", tpath / "state"
            m2.mkdir()
            st.mkdir()
            proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
            try:
                c = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False)
                w = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True)
                d = run_job(base, mode="SYNTAX_FAST", profile="dfd-export", force=True)
                assert c["snapshot"] == w["snapshot"] == d["snapshot"] and c["graph"] == w["graph"]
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
                cold = run_job(base, mode="FULL", profile=prof, force=(prof != "strict"), timeout_s=300.0)
                warm = run_job(base, mode="FULL", profile=prof, force=True, timeout_s=300.0)
                assert cold["graph"] == warm["graph"], f"Online Boutique FULL {prof} Cold!=Warm"
                ext = extract_graph_components_and_edges(base, cold["graph"], cold["snapshot"])
                comp_score = evaluate_blind_holdout.score_online_boutique_components(
                    ext["build_components"], ext["infra_components"], split_doc
                )
                conn_score = micro.compute_prf(ext["edge_pairs"], ONLINE_BOUTIQUE_GT_EDGES_16)
                full_scores[prof] = {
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
        "syntax_fast_n5": {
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
    g_meta = micro.http_json(base_url, "GET", f"/api/v1/graphs/{graph_id}", timeout_s=30).get("data", {})
    contexts = [c for c in (g_meta.get("contexts") or []) if isinstance(c, dict)]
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
    seen_identities: set[str] = set()
    for ctx in contexts:
        cid = str(ctx.get("identity") or "")
        if not cid or cid == snapshot_id:
            continue
        ss = str(ctx.get("sourceSet") or "").upper()
        if ss in ("TEST", "GENERATED_TEST"):
            continue
        if str(ctx.get("kind") or "") != "java" and str(ctx.get("family") or "") != "analysis.manifest":
            continue
        ep_items = micro.fetch_paged(base_url, graph_id, "entities", {
            **base_req,
            "context": cid,
            "population": {"nodeKinds": ["ENDPOINT"]},
        })
        mod_label = str(ctx.get("modulePath") or ctx.get("label") or cid)
        if ep_items:
            per_ctx[mod_label] = per_ctx.get(mod_label, 0) + len(ep_items)
        for ent in ep_items:
            eid = str(ent.get("identity") or "")
            if eid and eid in seen_identities:
                continue
            if eid:
                seen_identities.add(eid)
            total_nodes += 1
            fam = ""
            for ref in ent.get("evidence", []):
                ev_res = micro.http_json(base_url, "POST", f"/api/v1/graphs/{graph_id}/queries/evidence", {
                    "request": {**base_req, "context": cid},
                    "arguments": {"reference": str(ref)},
                })["data"]
                items = ev_res.get("items") or []
                if items:
                    fam = str(items[0].get("family") or "")
                    break
            fam_key = fam or "unknown"
            fam_counts[fam_key] = fam_counts.get(fam_key, 0) + 1
    return {
        "endpoints_total": total_nodes,
        "endpoint_families": fam_counts,
        "endpoints_per_context": per_ctx,
    }


def bench_shopizer_inplace(jar_path: Path, src_repo: Path, repeats: int = 5) -> dict[str, Any]:
    coord = "https://github.com/shopizer-ecommerce/shopizer.git"
    cold_ms, warm_ms = [], []
    parity_ok = 0
    last_gaps = 0
    for i in range(repeats):
        with tempfile.TemporaryDirectory(prefix=f"evo-wf-shop-inplace-{i}-") as tmp:
            tpath = Path(tmp)
            m2, st = tpath / "m2", tpath / "state"
            m2.mkdir()
            st.mkdir()
            proc, lh, base = start_workbench(jar_path, src_repo, coord, m2, st, tpath / "srv.log", find_free_port(), xmx="3g")
            try:
                cold = run_job(base, mode="SYNTAX_FAST", profile="strict", force=False, timeout_s=300.0)
                warm = run_job(base, mode="SYNTAX_FAST", profile="strict", force=True, timeout_s=300.0)
                if cold["snapshot"] != warm["snapshot"] or cold["graph"] != warm["graph"]:
                    raise AssertionError("shopizer_inplace Cold != Warm NO_CHANGE")
                parity_ok += 1
                last_gaps = cold["gapCount"]
                cold_ms.append(cold["elapsedMillis"])
                warm_ms.append(warm["elapsedMillis"])
                print(
                    f"[shopizer SYNTAX_FAST in-place {i+1}/{repeats}] cold={cold['elapsedMillis']:.0f}ms "
                    f"warm={warm['elapsedMillis']:.0f}ms gaps={last_gaps} parity=OK",
                    flush=True,
                )
            finally:
                stop_workbench(proc, lh)
    return {
        "repo": "shopizer",
        "mode": "SYNTAX_FAST",
        "profile": "strict",
        "execution_style": "in_place_no_repo_copy",
        "repeats": repeats,
        "gap_count": last_gaps,
        "sha256_parity": f"{parity_ok}/{repeats}",
        "cold_elapsed_ms": compute_distribution_stats(cold_ms),
        "warm_no_change_elapsed_ms": compute_distribution_stats(warm_ms),
        "raw_runs": {"cold_ms": cold_ms, "warm_ms": warm_ms},
    }


def bench_teastore(
    jar_path: Path,
    src_repo: Path,
    m2_source: Path | None,
    existing_three_way: dict[str, Any] | None = None,
) -> dict[str, Any]:
    coord = "https://github.com/DescartesResearch/TeaStore.git"
    edit_rel = "services/tools.descartes.teastore.registry/src/main/java/tools/descartes/teastore/registry/rest/HeartbeatInfo.java"
    strict_3way = existing_three_way or bench_three_way(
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
                res = run_job(base, mode="FULL", profile=prof, force=(prof != "strict"), timeout_s=300.0)
                ext = extract_graph_components_and_edges(base, res["graph"], res["snapshot"])
                raw_ep = count_raw_endpoints_and_families(base, res["graph"], res["snapshot"])
                profile_stats[prof] = {
                    "elapsed_ms": res["elapsedMillis"],
                    "gap_count": res["gapCount"],
                    "endpoints_total": raw_ep["endpoints_total"],
                    "endpoint_families": raw_ep["endpoint_families"],
                    "endpoints_per_context": raw_ep["endpoints_per_context"],
                    "endpoints_with_unredacted_route_metadata": len(ext["endpoints"]),
                    "evidence_redaction_note": (
                        "ArchitectureQueryService.describeEvidence (line 3932) whitelists spring.endpoint-declaration "
                        "but redacts jaxrs/servlet.endpoint-declaration metadata to {}"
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
    return {"three_way_strict": strict_3way, "profiles": profile_stats}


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
    out: dict[str, Any] = {"repo": name, "coord": coord, "gt_services": sorted(gt_services)}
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
                    cold = run_job(base, mode=mode, profile=prof, force=True, timeout_s=300.0)
                    warm = run_job(base, mode=mode, profile=prof, force=True, timeout_s=300.0)
                    assert cold["graph"] == warm["graph"], f"Blind {name} {mode}/{prof} Cold!=Warm"
                    ext = extract_graph_components_and_edges(base, cold["graph"], cold["snapshot"])
                    pred_services = _norm_service_set(ext["leaf_components"])
                    comp_prf = micro.compute_prf(pred_services, gt_services)
                    entry: dict[str, Any] = {
                        "cold_elapsed_ms": cold["elapsedMillis"],
                        "warm_elapsed_ms": warm["elapsedMillis"],
                        "sha256_match": cold["graph"] == warm["graph"],
                        "gap_count": cold["gapCount"],
                        "pred_services": sorted(pred_services),
                        "component_prf": comp_prf,
                        "edges": ext["edges"],
                    }
                    if gt_edges is not None:
                        entry["connection_prf"] = micro.compute_prf(ext["edge_pairs"], gt_edges)
                    mode_res[prof] = entry
                    print(
                        f"[blind-holdout {name} {mode}/{prof}] cold={cold['elapsedMillis']:.0f}ms warm={warm['elapsedMillis']:.0f}ms "
                        f"comp_F1={comp_prf['f1']:.4f} (TP={comp_prf['tp']},FP={comp_prf['fp']},FN={comp_prf['fn']})",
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
                try:
                    cold = run_job(base, mode=mode, profile="strict", force=(mode != "SYNTAX_FAST"), timeout_s=600.0)
                    warm = run_job(base, mode=mode, profile="strict", force=True, timeout_s=600.0)
                    assert cold["graph"] == warm["graph"], f"ThingsBoard {mode} Cold!=Warm"
                    g_meta = http_json(f"{base}/api/v1/graphs/{cold['graph']}", timeout=60.0)[1].get("data", {})
                    result[mode.lower()] = {
                        "status": cold["state"],
                        "cold_elapsed_ms": cold["elapsedMillis"],
                        "warm_elapsed_ms": warm["elapsedMillis"],
                        "sha256_match": cold["graph"] == warm["graph"],
                        "gap_count": cold["gapCount"],
                        "graph": cold["graph"],
                        "counts": g_meta.get("counts", {}),
                        "stage_millis": cold.get("stageMillis", {}),
                    }
                    print(
                        f"[thingsboard {mode}] status={cold['state']} cold={cold['elapsedMillis']:.0f}ms "
                        f"warm={warm['elapsedMillis']:.0f}ms gaps={cold['gapCount']} counts={g_meta.get('counts', {})}",
                        flush=True,
                    )
                except Exception as exc:
                    result[mode.lower()] = {"status": "ERROR", "error": str(exc)[:400]}
                    print(f"[thingsboard {mode}] ERROR: {exc}", flush=True)
        finally:
            stop_workbench(proc, lh)
    result["status"] = result.get("syntax_fast", {}).get("status", "ERROR")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Wave F local benchmarks and emit structured JSON.")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--cache-repos", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\repos"))
    parser.add_argument("--m2-cache", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\m2-cache"))
    parser.add_argument("--split-file", type=Path, default=SUITE_DIR / "blind_holdout_split.json")
    parser.add_argument("--out-json", type=Path, default=Path(r"D:\UIT\evo-benchmark-cache\results\wavef-2026-12\local_n5_wavef.json"))
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument(
        "--only",
        nargs="*",
        choices=["petclinic", "shopizer", "shopizer_inplace", "online_boutique", "teastore", "blind_holdout", "thingsboard"],
        default=None,
    )
    args = parser.parse_args()

    jar_path = args.jar.resolve()
    head_sha = subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], cwd=REPO_ROOT, text=True).strip()
    prov = env_provenance.collect_environment_provenance(execution_target="local-jar", docker_image="")
    split_doc = json.loads(args.split_file.read_text(encoding="utf-8"))
    selected = set(args.only or ["petclinic", "shopizer", "online_boutique", "teastore", "blind_holdout", "thingsboard"])

    if args.out_json.is_file():
        report = json.loads(args.out_json.read_text(encoding="utf-8"))
    else:
        report = {}
    report.update({
        "schema": "evo.wavef-local-benchmarks:v1",
        "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "git_head": head_sha,
        "jar_path": str(jar_path),
        "repeats": args.repeats,
        "environment": prov,
    })

    def save_report() -> None:
        args.out_json.parent.mkdir(parents=True, exist_ok=True)
        args.out_json.write_text(json.dumps(report, indent=2), encoding="utf-8")

    if "petclinic" in selected:
        pet_edit = "src/main/java/org/springframework/samples/petclinic/owner/OwnerController.java"
        pet_repo = args.cache_repos / "spring-petclinic"
        report["petclinic_syntax_fast"] = bench_three_way(
            jar_path, "petclinic", pet_repo, "https://github.com/spring-projects/spring-petclinic.git",
            pet_edit, mode="SYNTAX_FAST", repeats=args.repeats, xmx="2g",
        )
        save_report()
        report["petclinic_full"] = bench_three_way(
            jar_path, "petclinic", pet_repo, "https://github.com/spring-projects/spring-petclinic.git",
            pet_edit, mode="FULL", repeats=args.repeats, m2_source=args.m2_cache, xmx="3g",
        )
        save_report()

    if "shopizer" in selected:
        shop_repo = args.cache_repos / "shopizer"
        shop_edit = "sm-shop/src/main/java/com/salesmanager/shop/store/api/v1/category/CategoryApi.java"
        report["shopizer_syntax_fast"] = bench_three_way(
            jar_path, "shopizer", shop_repo, "https://github.com/shopizer-ecommerce/shopizer.git",
            shop_edit, mode="SYNTAX_FAST", repeats=args.repeats, xmx="3g",
        )
        save_report()
        report["shopizer_full"] = bench_three_way(
            jar_path, "shopizer", shop_repo, "https://github.com/shopizer-ecommerce/shopizer.git",
            shop_edit, mode="FULL", repeats=1, m2_source=args.m2_cache, xmx="5g", timeout_s=600.0,
        )
        save_report()

    if "shopizer_inplace" in selected:
        report["shopizer_syntax_fast_inplace"] = bench_shopizer_inplace(
            jar_path, args.cache_repos / "shopizer", repeats=args.repeats
        )
        save_report()

    if "online_boutique" in selected:
        report["online_boutique"] = bench_online_boutique(
            jar_path, args.cache_repos / "microservices-demo", args.repeats, split_doc
        )
        save_report()

    if "teastore" in selected:
        existing_ts_3way = (report.get("teastore") or {}).get("three_way_strict")
        report["teastore"] = bench_teastore(
            jar_path, args.cache_repos / "TeaStore", args.m2_cache, existing_three_way=existing_ts_3way
        )
        save_report()

    if "blind_holdout" in selected:
        report["blind_holdout"] = {
            "sock_shop": bench_blind_holdout_repo(
                jar_path, "sock-shop", args.cache_repos / "blind-holdout" / "sock-shop",
                "https://github.com/microservices-demo/microservices-demo.git",
                SOCK_SHOP_GT_SERVICES, None,
            ),
            "robot_shop": bench_blind_holdout_repo(
                jar_path, "robot-shop", args.cache_repos / "blind-holdout" / "robot-shop",
                "https://github.com/instana/robot-shop.git",
                ROBOT_SHOP_GT_SERVICES, ROBOT_SHOP_GT_EDGES,
            ),
        }
        save_report()

    if "thingsboard" in selected:
        report["thingsboard"] = bench_thingsboard(jar_path, args.cache_repos / "thingsboard", args.m2_cache)
        save_report()

    save_report()
    print(f"Saved Wave F local benchmarks -> {args.out_json}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
