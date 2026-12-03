#!/usr/bin/env python3
"""Offline builder for pinned Tier-1 Multi-JDK runner images (`evo-tier1-jdk{8,11,17,21}-mvn:pinned`).

Stages pinned base digests from `run.JDK_IMAGE_MATRIX`, local Maven distribution zip,
`ClassDependencyCensus.java`, and optional offline JaCoCo agent/CLI JARs into `Dockerfile.tier1-pinned`
using `--network=none` so Tier-1 repair loops avoid per-run `docker build` overhead (`I1`).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import run as captured_run  # noqa: E402

DEFAULT_MAVEN_ZIP = Path(
    r"C:\Users\Admin\.m2\wrapper\dists\apache-maven-3.9.16-bin\4200fbc6\apache-maven-3.9.16-bin.zip"
)


DEFAULT_JACOCO_DIR = Path(os.environ.get("EVO_JACOCO_DIR", r"D:\UIT\evo-tool-cache\jacoco"))


def find_jacoco_jars(m2_repo: Path | None, jacoco_dir: Path | None) -> tuple[Path | None, Path | None]:
    search_roots = []
    if jacoco_dir is not None and jacoco_dir.is_dir():
        search_roots.append(jacoco_dir)
    elif DEFAULT_JACOCO_DIR.is_dir():
        search_roots.append(DEFAULT_JACOCO_DIR)
    if m2_repo is not None and m2_repo.is_dir():
        jacoco_m2 = m2_repo / "org" / "jacoco"
        if jacoco_m2.is_dir():
            search_roots.append(jacoco_m2)

    agent_jar: Path | None = None
    cli_jar: Path | None = None
    for root in search_roots:
        if agent_jar is None:
            for cand in sorted(root.rglob("*jacoco*agent*runtime*.jar"), reverse=True):
                if cand.is_file() and not cand.is_symlink():
                    agent_jar = cand
                    break
            if agent_jar is None:
                direct = root / "jacocoagent.jar"
                if direct.is_file() and not direct.is_symlink():
                    agent_jar = direct
        if cli_jar is None:
            for cand in sorted(root.rglob("*jacoco*cli*nodeps*.jar"), reverse=True):
                if cand.is_file() and not cand.is_symlink():
                    cli_jar = cand
                    break
            if cli_jar is None:
                direct_cli = root / "jacococli.jar"
                if direct_cli.is_file() and not direct_cli.is_symlink():
                    cli_jar = direct_cli
    return agent_jar, cli_jar


def compute_spec_sha256(
    dockerfile: Path,
    tier1_run_sh: Path,
    census_java: Path,
    base_digest: str,
    maven_zip: Path,
    agent_jar: Path | None,
    cli_jar: Path | None,
) -> str:
    h = hashlib.sha256()
    h.update(b"evo-tier1-pinned:v2\n")
    h.update(base_digest.encode("utf-8") + b"\n")
    for label, p in (
        ("dockerfile", dockerfile),
        ("tier1_run_sh", tier1_run_sh),
        ("census", census_java),
        ("maven_zip", maven_zip),
        ("jacocoagent", agent_jar),
        ("jacococli", cli_jar),
    ):
        h.update(label.encode("utf-8") + b":")
        if p is not None and p.is_file():
            h.update(captured_run.sha256_file(p).encode("utf-8"))
        else:
            h.update(b"absent")
        h.update(b"\n")
    return h.hexdigest()


def ensure_pinned_image(
    docker_bin: list[str],
    jdk_major: int,
    maven_zip: Path,
    agent_jar: Path | None,
    cli_jar: Path | None,
    force: bool = False,
) -> dict[str, object]:
    if jdk_major not in captured_run.JDK_IMAGE_MATRIX:
        raise ValueError(f"Unsupported JDK version: {jdk_major}")
    base_digest = captured_run.JDK_IMAGE_MATRIX[jdk_major]
    tag = f"evo-tier1-jdk{jdk_major}-mvn:pinned"
    dockerfile = SCRIPT_DIR / "Dockerfile.tier1-pinned"
    tier1_run_sh = SCRIPT_DIR / "tier1-run.sh"
    census_java = SCRIPT_DIR / "ClassDependencyCensus.java"
    spec_sha = compute_spec_sha256(dockerfile, tier1_run_sh, census_java, base_digest, maven_zip, agent_jar, cli_jar)
    has_jacoco = bool(agent_jar is not None and agent_jar.is_file())

    if not force:
        try:
            raw = captured_run.docker_cmd(docker_bin, "image", "inspect", tag, timeout=10)
            docs = json.loads(raw)
            if isinstance(docs, list) and len(docs) == 1:
                cfg = docs[0].get("Config") or {}
                labels = cfg.get("Labels") or {}
                if (
                    cfg.get("User") == captured_run.NON_ROOT_USER
                    and labels.get("evo.tier1.base-digest") == base_digest
                    and labels.get("evo.tier1.spec-sha256") == spec_sha
                ):
                    return {
                        "jdk_version": jdk_major,
                        "tag": tag,
                        "image_id": docs[0].get("Id", ""),
                        "status": "UP_TO_DATE",
                        "has_jacoco": labels.get("evo.tier1.has-jacoco") == "true",
                    }
        except Exception:
            pass

    with tempfile.TemporaryDirectory(prefix=f"evo-tier1-build-jdk{jdk_major}-") as tmp:
        ctx = Path(tmp)
        (ctx / "tool-dist").mkdir(parents=True, exist_ok=True)
        shutil.copy2(maven_zip, ctx / "tool-dist" / "maven.zip")
        shutil.copy2(census_java, ctx / "ClassDependencyCensus.java")
        (ctx / "tier1-run.sh").write_bytes(captured_run.normalize_eol(tier1_run_sh.read_text(encoding="utf-8")))
        if agent_jar is not None and agent_jar.is_file():
            shutil.copy2(agent_jar, ctx / "jacocoagent.jar")
        if cli_jar is not None and cli_jar.is_file():
            shutil.copy2(cli_jar, ctx / "jacococli.jar")
        (ctx / "Dockerfile").write_bytes(captured_run.normalize_eol(dockerfile.read_text(encoding="utf-8")))

        cmd = [
            *docker_bin,
            "build",
            "--network=none",
            "--platform=linux/amd64",
            "--pull=false",
            "--build-arg", f"BASE={base_digest}",
            "--build-arg", f"SPEC_SHA256={spec_sha}",
            "--build-arg", f"HAS_JACOCO={'true' if has_jacoco else 'false'}",
            "-t", tag,
            str(ctx),
        ]
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
        if proc.returncode != 0:
            raise RuntimeError(f"Failed building {tag}:\n{proc.stderr or proc.stdout}")
        img_id = captured_run.docker_cmd(docker_bin, "image", "inspect", "--format", "{{.Id}}", tag, timeout=15).strip()
        return {
            "jdk_version": jdk_major,
            "tag": tag,
            "image_id": img_id,
            "status": "BUILT",
            "has_jacoco": has_jacoco,
        }


def main() -> int:
    parser = argparse.ArgumentParser(description="Build offline Tier-1 pinned Multi-JDK runner images.")
    parser.add_argument("--jdks", nargs="*", type=int, default=[8, 11, 17, 21])
    parser.add_argument("--maven-zip", type=Path, default=DEFAULT_MAVEN_ZIP)
    parser.add_argument("--m2", type=Path, default=Path.home() / ".m2" / "repository")
    parser.add_argument("--jacoco-dir", type=Path, default=None)
    parser.add_argument("--docker-context", default=None)
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()

    if not args.maven_zip.is_file() or args.maven_zip.is_symlink():
        raise FileNotFoundError(f"Offline maven zip missing: {args.maven_zip}")

    ctx_explicit = args.docker_context is not None
    effective_ctx = args.docker_context if ctx_explicit else ("desktop-linux" if os.name == "nt" else "")
    docker_bin = captured_run.resolve_windows_docker_bin(effective_ctx, ctx_explicit)
    agent_jar, cli_jar = find_jacoco_jars(args.m2, args.jacoco_dir)

    results = []
    for jdk in args.jdks:
        res = ensure_pinned_image(docker_bin, jdk, args.maven_zip, agent_jar, cli_jar, force=args.force)
        results.append(res)
        print(f"[tier1-pinned jdk{jdk}] status={res['status']} jacoco={res['has_jacoco']} id={res['image_id']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
