#!/usr/bin/env python3
"""Unit tests for SuperPlan v2 Section 4-5 real-artifact statistical pairing & ledger builder."""

from __future__ import annotations

import csv
import sys
import tempfile
import unittest
from pathlib import Path

SUITE_DIR = Path(__file__).resolve().parent
if str(SUITE_DIR) not in sys.path:
    sys.path.insert(0, str(SUITE_DIR))

import run_phase5_statistical_ledger as p5_ledger  # noqa: E402


class Phase5StatisticalLedgerTest(unittest.TestCase):

    def test_analyze_e6_paired_and_render_closed_denominator_ledger(self):
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = Path(tmp) / "e6_per_app.csv"
            out_md = Path(tmp) / "ledger.md"
            with csv_path.open("w", encoding="utf-8", newline="") as fh:
                writer = csv.writer(fh)
                writer.writerow([
                    "profile", "app_id", "status", "completion",
                    "cold_elapsed_ms", "warm_elapsed_ms",
                    "cold_vs_warm1_sha256", "steady_state_sha256",
                    "gap_count", "warm1_gap_count",
                    "comp_tp", "comp_fp", "comp_fn", "comp_p", "comp_r", "comp_f1",
                    "conn_tp", "conn_fp", "conn_fn", "conn_p", "conn_r", "conn_f1",
                ])
                for i in range(17):
                    app = f"org/app-{i:02d}"
                    writer.writerow([
                        "strict", app, "PARTIAL", "PARTIAL",
                        10000 + i * 500, 2000 + i * 100, "True", "True",
                        100, 100, 8, 1, 1, 0.88, 0.88, 0.85, 5, 3, 5, 0.625, 0.5, 0.50 + i * 0.01,
                    ])
                    writer.writerow([
                        "dfd-export", app, "PARTIAL", "PARTIAL",
                        9900 + i * 500, 1980 + i * 100, "True", "True",
                        100, 100, 9, 1, 0, 0.90, 1.0, 0.94, 9, 1, 0, 0.90, 1.0, 0.85 + i * 0.005,
                    ])

            stats = p5_ledger.analyze_e6_paired(csv_path)
            self.assertEqual(17, stats["paired_apps"])
            self.assertEqual(17, stats["sha256_parity_apps"])
            by_metric = {c["metric"]: c for c in stats["comparisons"]}
            self.assertTrue(by_metric["conn_f1"]["holm_bonferroni"]["significant"])
            self.assertEqual("large", by_metric["conn_f1"]["cliffs_delta"]["magnitude"])

            ledger = p5_ledger.build_closed_denominator_ledger()
            self.assertEqual(7, len(ledger["experiments"]))
            self.assertEqual(10, len(ledger["ablations"]))
            self.assertEqual(4, len(ledger["milestones"]))

            md = p5_ledger.render_markdown_report(stats, ledger)
            out_md.write_text(md, encoding="utf-8")
            self.assertIn("`17/17` paired apps", md)
            self.assertIn("`EXP-7`", md)
            self.assertIn("`AB-10`", md)
            self.assertIn("`M1`", md)
            for stale in ("88.141", "21.41", "repairRecipeCount=22", "2026-11-28"):
                self.assertNotIn(stale, md)

    def test_dynamic_endp_pairing_and_artifact_ingestion(self):
        import json

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            csv_path = root / "e6_per_app.csv"
            with csv_path.open("w", encoding="utf-8", newline="") as fh:
                writer = csv.writer(fh)
                writer.writerow([
                    "profile", "app_id", "status", "completion",
                    "cold_elapsed_ms", "warm_elapsed_ms",
                    "cold_vs_warm1_sha256", "steady_state_sha256",
                    "comp_f1", "conn_f1", "endp_f1",
                ])
                for i in range(17):
                    app = f"org/app-{i:02d}"
                    writer.writerow(["strict", app, "PARTIAL", "PARTIAL", 12000 + i * 100, 1500, "True", "True", 0.90, 0.78, 0.88])
                    writer.writerow(["dfd-export", app, "PARTIAL", "PARTIAL", 11800 + i * 100, 1450, "True", "True", 0.98, 0.94, 0.88])

            oracle_json = root / "oracle.json"
            oracle_json.write_text(json.dumps({
                "boot34_configs_evaluated": 120,
                "boot34_worlds_executed": 410,
                "false_must": 0,
                "false_never": 0,
                "projected_sat_models_verified": "5,000/5,000",
                "coi_slice_median_ms": 31.4,
            }), encoding="utf-8")
            repair_json = root / "repair.json"
            repair_json.write_text(json.dumps({
                "repair_recipe_count": 30,
                "verify_demo_jar_passed": True,
                "verify_demo_online_passed": True,
                "multijdk_passed_count": 4,
                "multijdk_total_count": 4,
            }), encoding="utf-8")

            stats = p5_ledger.analyze_e6_paired(csv_path)
            self.assertIn("endp_f1", {c["metric"] for c in stats["comparisons"]})
            arts = p5_ledger.load_optional_artifacts(oracle_json=oracle_json, repair_json=repair_json)
            ledger = p5_ledger.build_closed_denominator_ledger(e6_stats=stats, artifacts=arts)
            md = p5_ledger.render_markdown_report(stats, ledger, artifacts=arts)
            self.assertIn("120 configs / 410 worlds", md)
            self.assertIn("30 recipes", md)
            self.assertIn("READY_FOR_SUBMISSION_ARTIFACT", md)


if __name__ == "__main__":
    unittest.main()
