#!/usr/bin/env python3
"""Unit tests for the U5.3 Practitioner Usability Study statistical pipeline."""

from __future__ import annotations

import csv
import io
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

from analyze_usability_study import (
    DRY_RUN_BANNER,
    REQUIRED_COLUMNS,
    analyze_study,
    build_synthetic_dry_run_rows,
    check_carryover,
    cliffs_delta,
    load_and_validate_csv,
    main,
    paired_cohens_dz,
    render_latex,
    render_markdown,
    score_nasa_tlx,
    score_sus,
    wilcoxon_signed_rank,
)


class UsabilityStudyAnalyzerTest(unittest.TestCase):
    def test_sus_scoring_bounds_and_validation(self) -> None:
        self.assertEqual(score_sus([5, 1, 5, 1, 5, 1, 5, 1, 5, 1]), 100.0)
        self.assertEqual(score_sus([1, 5, 1, 5, 1, 5, 1, 5, 1, 5]), 0.0)
        self.assertEqual(score_sus([3] * 10), 50.0)
        with self.assertRaises(ValueError):
            score_sus([6, 1, 5, 1, 5, 1, 5, 1, 5, 1])
        with self.assertRaises(ValueError):
            score_sus([3] * 9)

    def test_nasa_tlx_and_paired_statistics(self) -> None:
        self.assertAlmostEqual(score_nasa_tlx([40, 20, 50, 30, 60, 40]), 40.0)
        baseline = [50.0, 55.0, 60.0, 52.0, 48.0, 58.0, 62.0, 54.0]
        evo = [85.0, 90.0, 92.0, 88.0, 82.0, 95.0, 90.0, 89.0]
        wil = wilcoxon_signed_rank(baseline, evo)
        self.assertEqual(wil["n_nonzero"], 8)
        self.assertEqual(wil["w_minus"], 0.0)
        self.assertLess(wil["p_value"], 0.01)

        delta = cliffs_delta(baseline, evo)
        self.assertEqual(delta["delta"], 1.0)
        self.assertEqual(delta["magnitude"], "large")

        dz = paired_cohens_dz(baseline, evo)
        self.assertGreater(dz, 3.0)

    def test_carryover_and_csv_schema_validation(self) -> None:
        rows = build_synthetic_dry_run_rows()
        carry = check_carryover(rows)
        self.assertEqual(carry["n_ab"], 8)
        self.assertEqual(carry["n_ba"], 8)
        self.assertIn("significant_carryover_alpha_0_10", carry)

        with tempfile.TemporaryDirectory() as tmp:
            csv_path = Path(tmp) / "participants.csv"
            with csv_path.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=REQUIRED_COLUMNS)
                writer.writeheader()
                for idx, seq, b_task, e_task in [("P01", "AB", "A", "B"), ("P02", "BA", "B", "A")]:
                    writer.writerow({
                        "participant_id": idx,
                        "sequence": seq,
                        "years_experience": "4.0",
                        "baseline_task": b_task,
                        "evo_task": e_task,
                        "baseline_accuracy": "60.0",
                        "evo_accuracy": "90.0",
                        "baseline_time_min": "25.0",
                        "evo_time_min": "12.0",
                        "baseline_tlx_mental": "70",
                        "baseline_tlx_physical": "15",
                        "baseline_tlx_temporal": "65",
                        "baseline_tlx_performance": "55",
                        "baseline_tlx_effort": "75",
                        "baseline_tlx_frustration": "60",
                        "evo_tlx_mental": "35",
                        "evo_tlx_physical": "10",
                        "evo_tlx_temporal": "30",
                        "evo_tlx_performance": "20",
                        "evo_tlx_effort": "35",
                        "evo_tlx_frustration": "20",
                        "sus_q1": "4",
                        "sus_q2": "2",
                        "sus_q3": "5",
                        "sus_q4": "1",
                        "sus_q5": "5",
                        "sus_q6": "2",
                        "sus_q7": "4",
                        "sus_q8": "2",
                        "sus_q9": "5",
                        "sus_q10": "2",
                    })
            loaded = load_and_validate_csv(csv_path)
            self.assertEqual(len(loaded), 2)
            report = analyze_study(loaded, is_dry_run=False)
            self.assertFalse(report["is_dry_run_demo"])
            self.assertGreater(report["brooke_sus"]["mean"], 68.0)

    def test_dry_run_demo_enforces_non_human_disclaimer(self) -> None:
        buf = io.StringIO()
        with redirect_stdout(buf):
            code = main(["--dry-run-demo"])
        self.assertEqual(code, 0)
        out = buf.getvalue()
        self.assertIn(DRY_RUN_BANNER, out)
        rows = build_synthetic_dry_run_rows()
        report = analyze_study(rows, is_dry_run=True)
        self.assertIn(DRY_RUN_BANNER, render_markdown(report))
        self.assertIn(DRY_RUN_BANNER, render_latex(report))


if __name__ == "__main__":
    unittest.main()
