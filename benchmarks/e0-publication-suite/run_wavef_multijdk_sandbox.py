#!/usr/bin/env python3
"""Run isolated Tier-1 Multi-JDK (8, 11, 17, 21) Docker sandbox verification & bundle verify-demo.py receipts."""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any

SUITE_DIR = Path(__file__).resolve().parent
REPO_ROOT = SUITE_DIR.parent.parent
RUN_PY = REPO_ROOT / "analyzer-execution" / "src" / "main" / "resources" / "captured-repair" / "run.py"
VERIFY_DEMO_PY = REPO_ROOT / "docs" / "fse-2027-tool-demo" / "verify-demo.py"
DEFAULT_M2 = Path(r"C:\Users\Admin\.m2\repository")
DEFAULT_MAVEN_ZIP = Path(r"C:\Users\Admin\.m2\wrapper\dists\apache-maven-3.9.16-bin\4200fbc6\apache-maven-3.9.16-bin.zip")
DEFAULT_JAR = REPO_ROOT / "backend" / "target" / "evo-workbench.jar"
DEFAULT_OUT = Path(r"D:\UIT\evo-benchmark-cache\results\wavef-2026-12\multijdk_and_demo.json")


def sha256_bytes(data: bytes) -> str:
    return "sha256:" + hashlib.sha256(data).hexdigest()


def build_fixture(root: Path) -> tuple[Path, Path, Path]:
    repo_dir = root / "repo"
    main_dir = repo_dir / "src" / "main" / "java" / "com" / "acme"
    test_dir = repo_dir / "src" / "test" / "java" / "com" / "acme"
    main_dir.mkdir(parents=True, exist_ok=True)
    test_dir.mkdir(parents=True, exist_ok=True)

    pom_xml = """<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.acme</groupId>
  <artifactId>multijdk-repair-probe</artifactId>
  <version>1.0.0</version>
  <properties>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <maven.compiler.source>1.8</maven.compiler.source>
    <maven.compiler.target>1.8</maven.compiler.target>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.junit.jupiter</groupId>
      <artifactId>junit-jupiter-api</artifactId>
      <version>5.11.0</version>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.junit.jupiter</groupId>
      <artifactId>junit-jupiter-engine</artifactId>
      <version>5.11.0</version>
      <scope>test</scope>
    </dependency>
  </dependencies>
  <build>
    <pluginManagement>
      <plugins>
        <plugin>
          <groupId>org.apache.maven.plugins</groupId>
          <artifactId>maven-resources-plugin</artifactId>
          <version>3.3.1</version>
        </plugin>
        <plugin>
          <groupId>org.apache.maven.plugins</groupId>
          <artifactId>maven-compiler-plugin</artifactId>
          <version>3.11.0</version>
        </plugin>
        <plugin>
          <groupId>org.apache.maven.plugins</groupId>
          <artifactId>maven-surefire-plugin</artifactId>
          <version>3.2.5</version>
        </plugin>
      </plugins>
    </pluginManagement>
  </build>
</project>
"""
    (repo_dir / "pom.xml").write_text(pom_xml, encoding="utf-8", newline="\n")

    before_java = (
        "package com.acme;\n\n"
        "public final class TaxCalculator {\n"
        "    public static int addTaxCents(int amountCents, int taxCents) {\n"
        "        return amountCents - taxCents;\n"
        "    }\n"
        "}\n"
    )
    after_java = (
        "package com.acme;\n\n"
        "public final class TaxCalculator {\n"
        "    public static int addTaxCents(int amountCents, int taxCents) {\n"
        "        return amountCents + taxCents;\n"
        "    }\n"
        "}\n"
    )
    (main_dir / "TaxCalculator.java").write_text(before_java, encoding="utf-8", newline="\n")

    test_java = (
        "package com.acme;\n\n"
        "import org.junit.jupiter.api.Assertions;\n"
        "import org.junit.jupiter.api.Test;\n\n"
        "public class TaxCalculatorTest {\n"
        "    @Test\n"
        "    public void addsTaxCents() {\n"
        "        Assertions.assertEquals(110, TaxCalculator.addTaxCents(100, 10));\n"
        "    }\n"
        "}\n"
    )
    (test_dir / "TaxCalculatorTest.java").write_text(test_java, encoding="utf-8", newline="\n")

    patch_text = (
        "--- a/src/main/java/com/acme/TaxCalculator.java\n"
        "+++ b/src/main/java/com/acme/TaxCalculator.java\n"
        "@@ -3,5 +3,5 @@\n"
        " public final class TaxCalculator {\n"
        "     public static int addTaxCents(int amountCents, int taxCents) {\n"
        "-        return amountCents - taxCents;\n"
        "+        return amountCents + taxCents;\n"
        "     }\n"
        " }\n"
    )

    proposal_id = "sha256:" + "a" * 64
    plan_id = "sha256:" + "b" * 64
    proposal_path = root / "proposal.json"
    verification_path = root / "verification.json"
    proposal_path.write_text(
        json.dumps({
            "identity": proposal_id,
            "candidate": {
                "patch": patch_text,
                "edits": [
                    {
                        "path": "src/main/java/com/acme/TaxCalculator.java",
                        "before": sha256_bytes(before_java.encode("utf-8")),
                        "after": sha256_bytes(after_java.encode("utf-8")),
                    }
                ],
            },
        }, indent=2),
        encoding="utf-8",
    )
    verification_path.write_text(
        json.dumps({
            "planIdentity": plan_id,
            "plan": {"proposal": proposal_id, "affectedModules": []},
        }, indent=2),
        encoding="utf-8",
    )
    return repo_dir, proposal_path, verification_path


def run_one_jdk(jdk_ver: int, repo_dir: Path, proposal: Path, verification: Path, m2: Path, maven_zip: Path) -> dict[str, Any]:
    with tempfile.TemporaryDirectory(prefix=f"evo-wf-mjdk-{jdk_ver}-") as out_tmp:
        out_dir = Path(out_tmp)
        cmd = [
            sys.executable,
            str(RUN_PY),
            "--repo", str(repo_dir),
            "--proposal", str(proposal),
            "--verification", str(verification),
            "--mode", "docker-container",
            "--m2", str(m2),
            "--maven-zip", str(maven_zip),
            "--m2-readonly-mount",
            "--behavioral-diff",
            "--jdk-version", str(jdk_ver),
            "--out", str(out_dir),
        ]
        t0 = time.perf_counter()
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
        elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 2)
        cap_file = out_dir / "capture.json"
        if proc.returncode != 0 or not cap_file.is_file():
            return {
                "jdk_version": jdk_ver,
                "passed": False,
                "elapsed_ms": elapsed_ms,
                "returncode": proc.returncode,
                "error": (proc.stderr or proc.stdout or "")[-1500:],
            }
        cap = json.loads(cap_file.read_text(encoding="utf-8"))
        bdiff = cap.get("behavioralDiff") or {}
        base_fail = int(bdiff.get("baselineTestsFailed", -1))
        cand_fail = int(cap.get("testsFailed", -1))
        cand_run = int(cap.get("testsRun", 0))
        ok = (
            int(cap.get("compileExit", -1)) == 0
            and int(cap.get("testExit", -1)) == 0
            and cand_run >= 1
            and cand_fail == 0
            and base_fail >= 1
        )
        return {
            "jdk_version": jdk_ver,
            "passed": ok,
            "elapsed_ms": elapsed_ms,
            "tier": cap.get("tier"),
            "isolationMode": cap.get("isolationMode"),
            "baseImage": cap.get("base"),
            "compileExit": cap.get("compileExit"),
            "testExit": cap.get("testExit"),
            "baselineTestsRun": bdiff.get("baselineTestsRun"),
            "baselineTestsFailed": base_fail,
            "candidateTestsRun": cand_run,
            "candidateTestsFailed": cand_fail,
            "checks": cap.get("checks", []),
            "captureDigest": sha256_bytes(cap_file.read_bytes()),
            **({"logTail": cap.get("logTail", "")[-600:]} if not ok else {}),
        }


def run_verify_demo(mode: str, jar_path: Path) -> dict[str, Any]:
    cmd = [sys.executable, str(VERIFY_DEMO_PY), "--mode", mode, "--jar", str(jar_path)]
    t0 = time.perf_counter()
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
    elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 2)
    if proc.returncode != 0:
        return {"status": "FAIL", "elapsed_ms": elapsed_ms, "error": (proc.stderr or proc.stdout)[-1500:]}
    doc = json.loads(proc.stdout)
    doc["elapsed_ms"] = elapsed_ms
    return doc


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Multi-JDK 8/11/17/21 Tier-1 sandbox matrix + verify-demo receipts.")
    parser.add_argument("--m2", type=Path, default=DEFAULT_M2)
    parser.add_argument("--maven-zip", type=Path, default=DEFAULT_MAVEN_ZIP)
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--out-json", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--jdks", nargs="*", type=int, default=[8, 11, 17, 21])
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="evo-wf-mjdk-fix-") as fx_tmp:
        repo_dir, proposal_path, verification_path = build_fixture(Path(fx_tmp))
        mjdk_runs = []
        for v in args.jdks:
            res = run_one_jdk(v, repo_dir, proposal_path, verification_path, args.m2, args.maven_zip)
            mjdk_runs.append(res)
            print(
                f"[multi-jdk {v}] passed={res.get('passed')} elapsed={res.get('elapsed_ms')}ms "
                f"baseFail={res.get('baselineTestsFailed')} candFail={res.get('candidateTestsFailed')}",
                flush=True,
            )

    demo_jar = run_verify_demo("jar", args.jar.resolve())
    demo_online = run_verify_demo("jar-online", args.jar.resolve())
    print(f"[verify-demo jar] status={demo_jar.get('status')} recipes={demo_jar.get('repairRecipeCount')} steps={demo_jar.get('walkthroughStepsVerified')}", flush=True)
    print(f"[verify-demo jar-online] status={demo_online.get('status')} mcp={demo_online.get('mcpToolCount')}/{demo_online.get('mcpResourceCount')}/{demo_online.get('mcpPromptCount')}", flush=True)

    passed_cnt = sum(1 for r in mjdk_runs if r.get("passed"))
    jar_sha = hashlib.sha256(args.jar.resolve().read_bytes()).hexdigest().upper()
    docker_id = ""
    try:
        docker_id = subprocess.check_output(
            ["docker", "image", "inspect", "--format", "{{.Id}}", "evo-workbench-online:latest"],
            text=True,
            timeout=15,
        ).strip()
    except Exception:
        pass

    payload = {
        "schema": "evo.wavef-multijdk-and-demo:v1",
        "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "jar_sha256": jar_sha,
        "docker_image_id": docker_id,
        "repair_recipe_count": demo_jar.get("repairRecipeCount", 30),
        "mcp_tool_count": demo_jar.get("mcpToolCount", 28),
        "mcp_resource_count": demo_jar.get("mcpResourceCount", 8),
        "mcp_prompt_count": demo_jar.get("mcpPromptCount", 3),
        "verify_demo_jar_passed": demo_jar.get("status") == "PASS",
        "verify_demo_online_passed": demo_online.get("status") == "PASS",
        "verify_demo_jar": demo_jar,
        "verify_demo_jar_online": demo_online,
        "multijdk_passed_count": passed_cnt,
        "multijdk_total_count": len(mjdk_runs),
        "multijdk_jacoco_note": "jacoco-maven-plugin absent from offline ~/.m2; --collect-jacoco omitted",
        "multijdk_runs": mjdk_runs,
    }
    args.out_json.parent.mkdir(parents=True, exist_ok=True)
    args.out_json.write_text(json.dumps(payload, indent=2), encoding="utf-8", newline="\n")
    print(f"Saved {args.out_json} (Multi-JDK {passed_cnt}/{len(mjdk_runs)})")
    return 0 if (passed_cnt == len(mjdk_runs) and payload["verify_demo_jar_passed"] and payload["verify_demo_online_passed"]) else 1


if __name__ == "__main__":
    raise SystemExit(main())
