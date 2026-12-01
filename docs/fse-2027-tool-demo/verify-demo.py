#!/usr/bin/env python3
"""Turnkey live 5-step verification script for the FSE 2027 Evo Workbench Tool Demo."""

from __future__ import annotations

import argparse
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

DEMO_DIR = Path(__file__).resolve().parent
DEFAULT_FIXTURE = DEMO_DIR / "fixture-spring-demo"
DEFAULT_JAR = DEMO_DIR.parent.parent / "backend" / "target" / "evo-workbench.jar"


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def discover_java_home() -> str:
    env_home = os.environ.get("JAVA_HOME", "").strip()
    if env_home and Path(env_home).is_dir():
        return env_home
    java_bin = shutil.which("java")
    if java_bin:
        return str(Path(java_bin).resolve().parent.parent)
    raise RuntimeError("JAVA_HOME is not set and `java` was not found on PATH.")


def http_json(
    url: str,
    *,
    method: str = "GET",
    payload: dict | None = None,
    headers: dict[str, str] | None = None,
    timeout: float = 15.0,
) -> tuple[int, dict]:
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, method=method)
    if payload is not None:
        req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, json.loads(raw) if raw.strip() else {}
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"raw": body}
        return exc.code, parsed


def mcp_post(
    mcp_url: str,
    payload: dict,
    origin: str,
    session_id: str | None = None,
) -> tuple[int, dict, str | None]:
    req = urllib.request.Request(
        mcp_url,
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
    )
    req.add_header("Content-Type", "application/json")
    req.add_header("Accept", "application/json, text/event-stream")
    req.add_header("Origin", origin)
    if session_id:
        req.add_header("Mcp-Session-Id", session_id)
    try:
        with urllib.request.urlopen(req, timeout=20.0) as resp:
            raw = resp.read().decode("utf-8")
            new_sid = resp.headers.get("Mcp-Session-Id") or session_id
            if raw.lstrip().startswith("data:"):
                lines = [line[5:].strip() for line in raw.splitlines() if line.startswith("data:")]
                return resp.status, json.loads(lines[-1]), new_sid
            return resp.status, json.loads(raw), new_sid
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"raw": body}
        return exc.code, parsed, session_id


def wait_until_healthy(base_url: str, proc: subprocess.Popen | None = None, timeout_sec: float = 45.0) -> dict:
    deadline = time.monotonic() + timeout_sec
    last_err = ""
    while time.monotonic() < deadline:
        if proc is not None and proc.poll() is not None:
            raise RuntimeError(f"Workbench process exited early with code {proc.returncode}")
        try:
            code, doc = http_json(f"{base_url}/api/v1/health", timeout=2.5)
            data = doc.get("data", doc)
            if code == 200 and data.get("status") == "ok":
                return data
        except Exception as exc:
            last_err = str(exc)
        time.sleep(0.5)
    raise RuntimeError(f"Workbench health check timed out on {base_url}: {last_err}")


def verify_mcp_core(base: str) -> tuple[str, list[str]]:
    mcp_url = f"{base}/mcp"
    bad_code, bad_doc, _ = mcp_post(
        mcp_url,
        {"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
        origin="https://evil.example",
    )
    assert bad_code == 403, f"Expected 403 FORBIDDEN_ORIGIN, got {bad_code}: {bad_doc}"
    assert bad_doc.get("error", {}).get("code") == "FORBIDDEN_ORIGIN", f"Unexpected error body: {bad_doc}"

    init_code, init_doc, sid = mcp_post(
        mcp_url,
        {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "initialize",
            "params": {
                "protocolVersion": "2025-11-25",
                "capabilities": {},
                "clientInfo": {"name": "fse2027-demo-verifier", "version": "2.0"},
            },
        },
        origin=base,
    )
    assert init_code == 200 and sid, f"MCP initialize failed: code={init_code}, sid={sid}, body={init_doc}"
    assert init_doc["result"]["protocolVersion"] == "2025-11-25"

    _, tools_doc, _ = mcp_post(mcp_url, {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}}, origin=base, session_id=sid)
    tools = tools_doc["result"]["tools"]
    assert len(tools) == 28, f"Expected 28 MCP tools, got {len(tools)}"
    tool_names = [t["name"] for t in tools]

    _, res_doc, _ = mcp_post(mcp_url, {"jsonrpc": "2.0", "id": 3, "method": "resources/list", "params": {}}, origin=base, session_id=sid)
    resources = res_doc["result"]["resources"]
    assert len(resources) == 8, f"Expected 8 MCP resources, got {len(resources)}"

    _, prompt_doc, _ = mcp_post(mcp_url, {"jsonrpc": "2.0", "id": 4, "method": "prompts/list", "params": {}}, origin=base, session_id=sid)
    prompts = prompt_doc["result"]["prompts"]
    assert len(prompts) == 3, f"Expected 3 MCP prompts, got {len(prompts)}"

    _, schema_doc, _ = mcp_post(
        mcp_url,
        {"jsonrpc": "2.0", "id": 5, "method": "resources/read", "params": {"uri": "evo://schema"}},
        origin=base,
        session_id=sid,
    )
    contents = schema_doc.get("result", {}).get("contents", [])
    assert contents and contents[0].get("text"), f"Empty evo://schema resource: {schema_doc}"
    return sid, tool_names


def verify_live_workbench(base_url: str, *, expect_online: bool = False, local_checkout_probe: Path | None = None) -> dict:
    base = base_url.rstrip("/")
    health_code, health_doc = http_json(f"{base}/api/v1/health")
    health_data = health_doc.get("data", health_doc)
    assert health_code == 200 and health_data.get("status") == "ok", f"Unexpected health: {health_doc}"
    assert health_data.get("mcpProtocolVersion") == "2025-11-25", f"Unexpected MCP protocol: {health_data}"
    if expect_online:
        assert health_data.get("onlineMode") is True, f"Expected onlineMode=true: {health_data}"

    cap_code, cap_doc = http_json(f"{base}/api/v1")
    cap_data = cap_doc.get("data", cap_doc)
    assert cap_code == 200, f"Unexpected /api/v1 status: {cap_code}"
    assert cap_data.get("repairRecipeCount") == 30, f"Expected 30 repair recipes: {cap_data.get('repairRecipeCount')}"

    local_blocked_code = None
    if expect_online and local_checkout_probe is not None:
        blk_code, blk_doc = http_json(
            f"{base}/api/v1/analysis/connections",
            method="POST",
            payload={"source": str(local_checkout_probe)},
        )
        assert blk_code == 403, f"Expected 403 blocking local path in online mode, got {blk_code}: {blk_doc}"
        assert blk_doc.get("error", {}).get("code") == "LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE", f"Unexpected local block code: {blk_doc}"
        local_blocked_code = blk_code

    _, tool_names = verify_mcp_core(base)
    return {
        "status": "PASS",
        "mode": "online" if expect_online else "workbench",
        "health": health_data.get("status"),
        "onlineMode": health_data.get("onlineMode"),
        "localCheckoutBlockedHttpStatus": local_blocked_code,
        "mcpProtocolVersion": "2025-11-25",
        "repairRecipeCount": cap_data.get("repairRecipeCount"),
        "forbiddenOriginHttpStatus": 403,
        "mcpToolCount": len(tool_names),
        "mcpResourceCount": 8,
        "mcpPromptCount": 3,
    }


def submit_and_wait_job(base: str, setup_id: str, projection_profile: str, mode: str = "FULL") -> dict:
    post_code, post_doc = http_json(
        f"{base}/api/v1/analysis/jobs",
        method="POST",
        payload={
            "setup": setup_id,
            "idempotencyKey": f"fse2027-{projection_profile}-{uuid.uuid4().hex[:12]}",
            "mode": mode,
            "projectionProfile": projection_profile,
        },
    )
    assert post_code in (200, 202), f"Job submit failed ({projection_profile}): code={post_code}, body={post_doc}"
    job = post_doc["data"]
    job_id = job["id"]

    last_state = None
    last_stage = None
    deadline = time.monotonic() + 120.0
    while time.monotonic() < deadline:
        g_code, g_doc = http_json(f"{base}/api/v1/analysis/jobs/{job_id}")
        assert g_code == 200, f"Job poll failed: {g_code}, {g_doc}"
        view = g_doc["data"]
        last_state = view.get("state")
        last_stage = view.get("stage")
        if last_state in ("SUCCEEDED", "PARTIAL") and view.get("result") is not None:
            return view
        if last_state in ("FAILED", "CANCELLED", "TIMED_OUT", "EMPTY"):
            raise RuntimeError(f"Job {job_id} ended in {last_state}: {view.get('error')}")
        time.sleep(0.25)
    raise RuntimeError(f"Timed out waiting for job {job_id} ({projection_profile}, state={last_state}, stage={last_stage})")


def parse_mcp_json_text(rpc_doc: dict) -> dict:
    content = rpc_doc.get("result", {}).get("content", [])
    if content and isinstance(content[0], dict) and content[0].get("text"):
        parsed = json.loads(content[0]["text"])
        if isinstance(parsed, dict) and isinstance(parsed.get("data"), dict):
            return parsed["data"]
        return parsed if isinstance(parsed, dict) else {}
    return {}


def verify_five_step_walkthrough(base_url: str, *, expect_populated_cache: bool = False) -> dict:
    base = base_url.rstrip("/")

    # Step 1: Health, Capabilities (30 recipes), and MCP 2025-11-25 handshake + origin guard
    base_summary = verify_live_workbench(base, expect_online=False)
    sid, tool_names = verify_mcp_core(base)
    assert "spring_truth_regions" in tool_names
    assert "pre_edit_config_gate" in tool_names
    assert "repair_options" in tool_names

    # Step 2: Submit passive strict vs dfd-export jobs (FULL mode) on bundled fixture & export SARIF 2.1.0
    setup_code, setup_doc = http_json(f"{base}/api/v1/analysis/setups")
    assert setup_code == 200, f"Expected 200 /api/v1/analysis/setups, got {setup_code}"
    setups = setup_doc["data"]["items"]
    assert setups, f"No analysis setups configured: {setup_doc}"
    setup_id = setups[0]["id"]

    strict_job = submit_and_wait_job(base, setup_id, "strict", mode="FULL")
    dfd_job = submit_and_wait_job(base, setup_id, "dfd-export", mode="FULL")
    strict_res = strict_job["result"]
    dfd_res = dfd_job["result"]
    assert strict_res["snapshot"] == dfd_res["snapshot"], (
        f"Snapshot identity drifted across strict vs dfd-export: {strict_res['snapshot']} vs {dfd_res['snapshot']}"
    )
    graph_id = strict_res["graph"]
    assert graph_id, f"Missing graph digest in strict result: {strict_res}"

    sarif_code, sarif_doc = http_json(f"{base}/api/v1/analysis/jobs/{strict_job['id']}/sarif")
    sarif_payload = sarif_doc.get("data", sarif_doc) if isinstance(sarif_doc, dict) else {}
    assert sarif_code == 200 and sarif_payload.get("version") == "2.1.0", f"Invalid SARIF response: {sarif_code} {sarif_doc}"
    assert isinstance(sarif_payload.get("runs"), list) and len(sarif_payload["runs"]) == 1
    sarif_results = sarif_payload["runs"][0].get("results", [])

    # Step 3: Live MCP tool `spring_truth_regions`
    mcp_url = f"{base}/mcp"
    tr_code, tr_doc, _ = mcp_post(
        mcp_url,
        {
            "jsonrpc": "2.0",
            "id": 10,
            "method": "tools/call",
            "params": {
                "name": "spring_truth_regions",
                "arguments": {"graph": graph_id, "limit": 50},
            },
        },
        origin=base,
        session_id=sid,
    )
    assert tr_code == 200 and not tr_doc.get("result", {}).get("isError", False), f"spring_truth_regions failed: {tr_doc}"
    tr_payload = parse_mcp_json_text(tr_doc)
    tr_summary = tr_payload.get("summary", {})
    tr_regions = tr_payload.get("regions", [])
    assert tr_summary.get("totalRegions", 0) > 0, f"Expected non-zero Spring truth regions in FULL mode: {tr_payload}"
    has_witness = any(bool(r.get("minimalWitness")) for r in tr_regions)
    assert tr_summary.get("mayCount", 0) >= 1, (
        f"Expected at least one conditional MAY Spring truth region (not all UNKNOWN): {tr_summary}"
    )
    assert has_witness, f"Expected at least one minimalWitness in Spring truth regions: {tr_regions[:3]}"
    assert len(sarif_results) >= 1, f"Expected >= 1 SARIF 2.1.0 finding on fixture-spring-demo: {sarif_payload}"

    # Step 4: Live MCP tool `pre_edit_config_gate`
    gate_code, gate_doc, _ = mcp_post(
        mcp_url,
        {
            "jsonrpc": "2.0",
            "id": 11,
            "method": "tools/call",
            "params": {
                "name": "pre_edit_config_gate",
                "arguments": {
                    "graph": graph_id,
                    "taskPrompt": "Disable nullable fallback gateway via routing.fallback.enabled property",
                },
            },
        },
        origin=base,
        session_id=sid,
    )
    assert gate_code == 200 and not gate_doc.get("result", {}).get("isError", False), f"pre_edit_config_gate failed: {gate_doc}"
    gate_payload = parse_mcp_json_text(gate_doc)
    assert gate_payload.get("decision") == "CONFIG_ONLY_RESOLUTION", f"Unexpected pre_edit_config_gate payload: {gate_payload}"

    # Step 5: Verify Coverage & Repair Studio surface (30 built-in recipes + repair_options tool)
    cov_code, cov_doc = http_json(f"{base}/api/v1/analysis/jobs/{strict_job['id']}/coverage")
    assert cov_code == 200 and "totalGaps" in cov_doc["data"], f"Coverage check failed: {cov_code} {cov_doc}"

    # Step 6: End-to-end ad-hoc AST repair proposal + passive fail-CLOSED verification report
    graph_code, graph_doc = http_json(f"{base}/api/v1/graphs/{graph_id}")
    assert graph_code == 200, f"Expected 200 /api/v1/graphs/{graph_id}, got {graph_code}: {graph_doc}"
    contexts = graph_doc.get("data", {}).get("contexts", [])
    assert contexts, f"Missing contexts in graph {graph_id}: {graph_doc}"
    context_id = contexts[0]["identity"]

    prop_code, prop_doc = http_json(
        f"{base}/api/v1/graphs/{graph_id}/repair-proposal/ad-hoc",
        method="POST",
        payload={
            "context": context_id,
            "title": "Convert field injection to constructor injection in OrderRoutingService",
            "targetPaths": ["src/main/java/com/acme/demo/OrderRoutingService.java"],
            "targetSymbols": ["com.acme.demo.OrderRoutingService"],
            "strategy": "RECIPE",
            "recipe": "java.convert-field-injection-to-constructor",
        },
    )
    assert prop_code == 200, f"Ad-hoc repair proposal failed: code={prop_code}, body={prop_doc}"
    prop_data = prop_doc.get("data", prop_doc)
    assert prop_data.get("status") == "PROPOSED", f"Expected PROPOSED repair outcome: {prop_data}"
    proposal_obj = prop_data.get("proposal") or {}
    proposal_id = proposal_obj.get("identity", "")
    assert proposal_id, f"Missing proposal identity in repair outcome: {prop_data}"
    candidate_patch = (proposal_obj.get("candidate") or {}).get("patch", "")
    assert "AuditReceiptSink" in candidate_patch, f"Expected AuditReceiptSink constructor param in patch: {candidate_patch}"
    assert "-    @Autowired" in candidate_patch, f"Expected removed @Autowired field annotation in patch: {candidate_patch}"

    ver_post_code, ver_post_doc = http_json(
        f"{base}/api/v1/repairs/{proposal_id}/verify",
        method="POST",
        payload={"graph": graph_id, "runIsolated": False, "closedLoop": False},
    )
    assert ver_post_code in (200, 202), f"Repair verify submit failed: code={ver_post_code}, body={ver_post_doc}"
    repair_job = ver_post_doc.get("data", ver_post_doc)
    repair_job_id = repair_job["id"]

    repair_deadline = time.monotonic() + 60.0
    final_repair_job = None
    while time.monotonic() < repair_deadline:
        rg_code, rg_doc = http_json(f"{base}/api/v1/repairs/jobs/{repair_job_id}")
        assert rg_code == 200, f"Repair job poll failed: {rg_code} {rg_doc}"
        rj = rg_doc.get("data", rg_doc)
        if rj.get("terminal") or rj.get("stage") in ("REPORT_READY", "FAILED", "CANCELLED"):
            final_repair_job = rj
            break
        time.sleep(0.2)
    assert final_repair_job is not None, f"Timed out polling repair job {repair_job_id}"
    assert final_repair_job.get("stage") == "REPORT_READY" and final_repair_job.get("status") == "COMPLETED", (
        f"Expected REPORT_READY/COMPLETED repair job: {final_repair_job}"
    )

    rep = final_repair_job.get("report")
    assert isinstance(rep, dict), f"Missing repair verification report: {final_repair_job}"
    assert rep.get("verdict") == "UNVERIFIED", f"Expected fail-CLOSED UNVERIFIED without sandbox: {rep}"
    assert rep.get("trustLabel") == "PASSIVE_REANALYSIS_ONLY", f"Expected PASSIVE_REANALYSIS_ONLY: {rep}"
    provenance = rep.get("provenance") or {}
    assert provenance.get("candidateGraph"), f"Missing provenance.candidateGraph: {rep}"
    assert rep.get("springPreservation") is not None, f"Missing springPreservation: {rep}"
    assert rep.get("astPurity") is not None, f"Missing astPurity: {rep}"
    assert rep.get("qmoodDelta") is not None, f"Missing qmoodDelta: {rep}"
    four_gate = rep.get("fourGateEvaluation")
    assert isinstance(four_gate, dict) and four_gate.get("allGatesPassed") is False, (
        f"Expected fourGateEvaluation.allGatesPassed=False without sandbox proof: {rep}"
    )

    return {
        **base_summary,
        "walkthroughStepsVerified": 6,
        "analysisMode": "FULL",
        "snapshotDigest": strict_res["snapshot"],
        "strictGraphDigest": strict_res["graph"],
        "dfdExportGraphDigest": dfd_res["graph"],
        "sarifVersion": sarif_payload["version"],
        "sarifResultCount": len(sarif_results),
        "springTruthRegionsCalled": True,
        "springTruthSummary": tr_summary,
        "hasMinimalWitness": has_witness,
        "preEditConfigGateCalled": True,
        "preEditConfigGateDecision": gate_payload.get("decision"),
        "coverageCompletion": cov_doc["data"]["completion"],
        "totalGaps": cov_doc["data"]["totalGaps"],
        "repairProposalStatus": prop_data.get("status"),
        "repairRecipeId": "java.convert-field-injection-to-constructor",
        "repairVerdict": rep.get("verdict"),
        "repairTrustLabel": rep.get("trustLabel"),
        "repairCandidateGraph": provenance.get("candidateGraph"),
        "repairHasFourGateEvaluation": rep.get("fourGateEvaluation") is not None,
        "repairHasAstPurity": rep.get("astPurity") is not None,
        "repairHasQmoodDelta": rep.get("qmoodDelta") is not None,
        "repairHasSpringPreservation": rep.get("springPreservation") is not None,
    }


def resolve_maven_cache(explicit_cache: Path | None, tmp_path: Path) -> tuple[Path, bool]:
    if explicit_cache is not None:
        if explicit_cache.is_dir():
            return explicit_cache.resolve(), (explicit_cache / "org" / "springframework").is_dir()
        explicit_cache.mkdir(parents=True, exist_ok=True)
        return explicit_cache.resolve(), False
    host_m2 = Path.home() / ".m2" / "repository"
    if (host_m2 / "org" / "springframework" / "boot" / "spring-boot-autoconfigure").is_dir():
        return host_m2.resolve(), True
    fallback = tmp_path / "m2"
    fallback.mkdir()
    return fallback, False


def run_jar_walkthrough(jar_path: Path, fixture_dir: Path, port: int, maven_cache: Path | None = None) -> dict:
    if not jar_path.is_file():
        raise FileNotFoundError(f"Workbench JAR not found: {jar_path}")
    if not fixture_dir.is_dir():
        raise FileNotFoundError(f"Fixture directory not found: {fixture_dir}")
    java_home = discover_java_home()
    java_exe = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    with tempfile.TemporaryDirectory(prefix="evo-fse-demo-") as tmp:
        tmp_path = Path(tmp)
        m2_dir, populated_cache = resolve_maven_cache(maven_cache, tmp_path)
        state_dir = tmp_path / "state"
        state_dir.mkdir()
        cmd = [
            java_exe,
            "-Xmx2g",
            "-jar",
            str(jar_path),
            str(fixture_dir),
            "https://example.test/fse2027-demo.git",
            java_home,
            "21",
            str(m2_dir),
            str(state_dir),
            "--host",
            "127.0.0.1",
            "--port",
            str(port),
        ]
        log_path = tmp_path / "workbench-jar.log"
        with log_path.open("w", encoding="utf-8") as log_file:
            proc = subprocess.Popen(cmd, stdout=log_file, stderr=subprocess.STDOUT, text=True)
            try:
                base_url = f"http://127.0.0.1:{port}"
                wait_until_healthy(base_url, proc=proc, timeout_sec=45.0)
                out = verify_five_step_walkthrough(base_url, expect_populated_cache=populated_cache)
                out["mavenCachePopulated"] = populated_cache
                return out
            except Exception as exc:
                tail = ""
                if log_path.is_file():
                    tail = "\n--- workbench-jar.log (tail) ---\n" + log_path.read_text(encoding="utf-8", errors="replace")[-3000:]
                raise RuntimeError(f"{exc}{tail}") from exc
            finally:
                proc.terminate()
                try:
                    proc.wait(timeout=8.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=5.0)


def run_jar_online_guard(jar_path: Path, fixture_dir: Path, port: int) -> dict:
    if not jar_path.is_file():
        raise FileNotFoundError(f"Workbench JAR not found: {jar_path}")
    java_home = discover_java_home()
    java_exe = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    with tempfile.TemporaryDirectory(prefix="evo-fse-online-") as tmp:
        tmp_path = Path(tmp)
        m2_dir = tmp_path / "m2"
        state_dir = tmp_path / "state"
        m2_dir.mkdir()
        state_dir.mkdir()
        cmd = [
            java_exe,
            "-Xmx1g",
            "-jar",
            str(jar_path),
            "--online",
            "--host",
            "127.0.0.1",
            "--port",
            str(port),
            "--state-dir",
            str(state_dir),
            "--maven-cache",
            str(m2_dir),
            "--jdk",
            java_home,
            "--release",
            "21",
        ]
        log_path = tmp_path / "workbench-online.log"
        with log_path.open("w", encoding="utf-8") as log_file:
            proc = subprocess.Popen(cmd, stdout=log_file, stderr=subprocess.STDOUT, text=True)
            try:
                base_url = f"http://127.0.0.1:{port}"
                wait_until_healthy(base_url, proc=proc, timeout_sec=45.0)
                return verify_live_workbench(base_url, expect_online=True, local_checkout_probe=fixture_dir)
            finally:
                proc.terminate()
                try:
                    proc.wait(timeout=8.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=5.0)


def run_docker_demo(image: str, port: int) -> dict:
    container_name = "evo-fse2027-demo-verify"
    subprocess.run(["docker", "rm", "-f", container_name], capture_output=True)
    subprocess.check_output(
        [
            "docker", "run", "-d",
            "--name", container_name,
            "-p", f"127.0.0.1:{port}:8080",
            "-e", "EVO_ONLINE_MODE=true",
            image,
        ],
        text=True,
    )
    try:
        base_url = f"http://127.0.0.1:{port}"
        wait_until_healthy(base_url, proc=None, timeout_sec=45.0)
        summary = verify_live_workbench(base_url, expect_online=True, local_checkout_probe=DEFAULT_FIXTURE)
        summary["imageId"] = subprocess.check_output(
            ["docker", "image", "inspect", "--format", "{{.Id}}", image], text=True
        ).strip()
        return summary
    finally:
        subprocess.run(["docker", "rm", "-f", container_name], capture_output=True)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Verify FSE 2027 Evo Workbench Demo (all 5 walkthrough steps).")
    parser.add_argument("--mode", choices=["docker", "jar", "jar-online"], default="jar", help="Execution mode")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR, help="Path to shaded evo-workbench.jar")
    parser.add_argument("--fixture", type=Path, default=DEFAULT_FIXTURE, help="Path to Spring demo fixture directory")
    parser.add_argument("--image", default="evo-workbench-online:latest", help="Docker image tag for --mode docker")
    parser.add_argument("--port", type=int, default=0, help="Loopback port (0 selects a free ephemeral port)")
    parser.add_argument("--maven-cache", type=Path, default=None, help="Read-only Maven repository cache (defaults to ~/.m2/repository if present)")
    parser.add_argument("--base-url", default="", help="Optional running server URL (skips container/JAR launch)")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if args.base_url:
        summary = verify_live_workbench(args.base_url)
        print(json.dumps(summary, indent=2))
        return 0

    port = args.port if args.port > 0 else find_free_port()
    if args.mode == "jar":
        summary = run_jar_walkthrough(args.jar.resolve(), args.fixture.resolve(), port, args.maven_cache)
    elif args.mode == "jar-online":
        summary = run_jar_online_guard(args.jar.resolve(), args.fixture.resolve(), port)
    else:
        summary = run_docker_demo(args.image, port)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
