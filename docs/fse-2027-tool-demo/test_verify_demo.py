#!/usr/bin/env python3
"""Unit tests for the FSE 2027 Tool Demo paper, fixture, and verify-demo script."""

from __future__ import annotations

import importlib.util
import re
import unittest
from pathlib import Path

DEMO_DIR = Path(__file__).resolve().parent
PAPER_TEX = DEMO_DIR / "paper" / "main.tex"
REFS_BIB = DEMO_DIR / "paper" / "references.bib"
FIXTURE_DIR = DEMO_DIR / "fixture-spring-demo"
VERIFY_PY = DEMO_DIR / "verify-demo.py"


def load_verify_demo_module():
    spec = importlib.util.spec_from_file_location("verify_demo", VERIFY_PY)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class Fse2027DemoPackageTest(unittest.TestCase):
    def test_bibtex_keys_match_latex_citations_one_to_one(self) -> None:
        bib_text = REFS_BIB.read_text(encoding="utf-8")
        tex_text = PAPER_TEX.read_text(encoding="utf-8")

        bib_keys = set(re.findall(r"@\w+\s*\{\s*([^,\s]+)\s*,", bib_text))
        self.assertGreaterEqual(len(bib_keys), 24, f"Expected >= 24 BibTeX entries, got {len(bib_keys)}")

        cited_keys: set[str] = set()
        for group in re.findall(r"\\cite[a-zA-Z]*\{([^}]+)\}", tex_text):
            for key in group.split(","):
                clean = key.strip()
                if clean:
                    cited_keys.add(clean)

        missing_in_bib = cited_keys - bib_keys
        uncited_in_tex = bib_keys - cited_keys
        self.assertEqual(missing_in_bib, set(), f"Missing BibTeX keys: {missing_in_bib}")
        self.assertEqual(uncited_in_tex, set(), f"Uncited BibTeX entries: {uncited_in_tex}")

    def test_bundled_fixture_contains_spring_and_jspecify_sources(self) -> None:
        expected_files = [
            FIXTURE_DIR / "pom.xml",
            FIXTURE_DIR / "src" / "main" / "resources" / "application.yml",
            FIXTURE_DIR / "src" / "main" / "resources" / "application-fallback.yml",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "package-info.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "PaymentRoutingConfig.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "FallbackPaymentGateway.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "PrimaryPaymentGateway.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "AuditReceiptSink.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "OrderRoutingService.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "OrderRoutingController.java",
            FIXTURE_DIR / "src" / "main" / "java" / "com" / "acme" / "demo" / "DemoBeanRegistrar.java",
        ]
        for path in expected_files:
            self.assertTrue(path.is_file(), f"Missing fixture file: {path}")

        pom_src = expected_files[0].read_text(encoding="utf-8")
        self.assertIn("<artifactId>fse2027-demo</artifactId>", pom_src)
        self.assertIn("<proc>none</proc>", pom_src)
        registrar_src = expected_files[-1].read_text(encoding="utf-8")
        self.assertIn("implements BeanRegistrar", registrar_src)
        pkg_src = expected_files[3].read_text(encoding="utf-8")
        self.assertIn("NullMarked", pkg_src)

    def test_verify_demo_cli_modes_parse_cleanly(self) -> None:
        mod = load_verify_demo_module()
        args_jar = mod.parse_args(["--mode", "jar", "--port", "18080"])
        self.assertEqual(args_jar.mode, "jar")
        self.assertEqual(args_jar.port, 18080)

        args_online = mod.parse_args(["--mode", "jar-online"])
        self.assertEqual(args_online.mode, "jar-online")
        self.assertEqual(args_online.port, 0)

        args_docker = mod.parse_args(["--mode", "docker", "--image", "evo-workbench-online:latest"])
        self.assertEqual(args_docker.mode, "docker")


if __name__ == "__main__":
    unittest.main()
