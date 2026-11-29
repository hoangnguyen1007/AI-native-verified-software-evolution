#!/usr/bin/env python3
"""Deterministic FSE 2027 Tool Demo artifact packager with SHA-256 checksums."""

from __future__ import annotations

import argparse
import hashlib
import shutil
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

DEMO_DIR = Path(__file__).resolve().parent
REPO_ROOT = DEMO_DIR.parent.parent
DEFAULT_OUT_DIR = REPO_ROOT / "backend" / "target" / "fse-2027-artifact"

FIXED_ZIP_TIMESTAMP = (2026, 11, 29, 0, 0, 0)


def collect_artifact_files() -> list[Path]:
    files: list[Path] = []
    for path in sorted(DEMO_DIR.rglob("*")):
        if not path.is_file():
            continue
        if "__pycache__" in path.parts or path.suffix == ".pyc":
            continue
        files.append(path)
    return files


def build_artifact_bundle(out_dir: Path) -> tuple[Path, Path, int]:
    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / "evo-fse2027-tool-demo-artifact.zip"
    sums_path = out_dir / "SHA256SUMS.txt"

    files = collect_artifact_files()
    checksum_lines: list[str] = []
    with ZipFile(zip_path, "w", compression=ZIP_DEFLATED) as zf:
        for file_path in files:
            rel = file_path.relative_to(DEMO_DIR).as_posix()
            raw = file_path.read_bytes()
            digest = hashlib.sha256(raw).hexdigest()
            checksum_lines.append(f"{digest}  {rel}")
            info = ZipInfo(filename=f"evo-fse2027-artifact/{rel}", date_time=FIXED_ZIP_TIMESTAMP)
            info.external_attr = 0o644 << 16
            zf.writestr(info, raw)

    zip_digest = hashlib.sha256(zip_path.read_bytes()).hexdigest()
    checksum_lines.append(f"{zip_digest}  {zip_path.name}")
    sums_path.write_text("\n".join(checksum_lines) + "\n", encoding="utf-8")
    return zip_path, sums_path, len(files)


def main() -> int:
    parser = argparse.ArgumentParser(description="Package FSE 2027 Tool Demo artifact reproducibly.")
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="Output directory outside Git")
    args = parser.parse_args()
    zip_path, sums_path, count = build_artifact_bundle(args.out_dir.resolve())
    print(f"Packaged {count} artifact files -> {zip_path} ({zip_path.stat().st_size} bytes)")
    print(f"SHA-256 manifest -> {sums_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
