#!/usr/bin/env python3
"""Statistical analysis and validation pipeline for the U5.3 Evo Practitioner Usability Study.

Pure Python 3 standard library implementation (zero external dependencies).
Enforces explicit DRY_RUN_PROTOCOL_VALIDATION labeling whenever --dry-run-demo is used
so synthetic validation output is never mistaken for human participant data.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import statistics
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence

DRY_RUN_BANNER = "DRY_RUN_PROTOCOL_VALIDATION — NOT HUMAN PARTICIPANT DATA"

SUS_THRESHOLD_INDUSTRY = 68.0
MAX_TIME_MINUTES = 35.0
REQUIRED_COLUMNS = [
    "participant_id",
    "sequence",
    "years_experience",
    "baseline_task",
    "evo_task",
    "baseline_accuracy",
    "evo_accuracy",
    "baseline_time_min",
    "evo_time_min",
    "baseline_tlx_mental",
    "baseline_tlx_physical",
    "baseline_tlx_temporal",
    "baseline_tlx_performance",
    "baseline_tlx_effort",
    "baseline_tlx_frustration",
    "evo_tlx_mental",
    "evo_tlx_physical",
    "evo_tlx_temporal",
    "evo_tlx_performance",
    "evo_tlx_effort",
    "evo_tlx_frustration",
    "sus_q1",
    "sus_q2",
    "sus_q3",
    "sus_q4",
    "sus_q5",
    "sus_q6",
    "sus_q7",
    "sus_q8",
    "sus_q9",
    "sus_q10",
]


@dataclass(frozen=True)
class ParticipantRow:
    participant_id: str
    sequence: str
    years_experience: float
    baseline_task: str
    evo_task: str
    baseline_accuracy: float
    evo_accuracy: float
    baseline_time_min: float
    evo_time_min: float
    baseline_tlx: float
    evo_tlx: float
    sus_score: float


def score_sus(items: Sequence[int]) -> float:
    """Compute Brooke (1996) System Usability Scale score on [0, 100]."""
    if len(items) != 10:
        raise ValueError(f"Expected 10 SUS items, got {len(items)}")
    total = 0
    for idx, val in enumerate(items, start=1):
        if isinstance(val, bool) or not isinstance(val, int) or val < 1 or val > 5:
            raise ValueError(f"SUS item q{idx} must be an integer in [1, 5], got {val!r}")
        total += (val - 1) if (idx % 2 == 1) else (5 - val)
    return 2.5 * float(total)


def score_nasa_tlx(subscales: Sequence[float]) -> float:
    """Compute raw NASA-TLX workload index across 6 subscales on [0, 100]."""
    if len(subscales) != 6:
        raise ValueError(f"Expected 6 NASA-TLX subscales, got {len(subscales)}")
    for idx, val in enumerate(subscales, start=1):
        if val < 0.0 or val > 100.0:
            raise ValueError(f"NASA-TLX subscale #{idx} out of [0, 100]: {val}")
    return float(sum(subscales)) / 6.0


def _average_ranks(abs_values: Sequence[float]) -> tuple[list[float], list[int]]:
    """Assign 1-based average ranks for ties; return (ranks, tie_group_sizes)."""
    indexed = sorted(enumerate(abs_values), key=lambda pair: pair[1])
    n = len(indexed)
    ranks = [0.0] * n
    tie_sizes: list[int] = []
    i = 0
    while i < n:
        j = i + 1
        while j < n and indexed[j][1] == indexed[i][1]:
            j += 1
        avg_rank = (i + 1 + j) / 2.0
        for k in range(i, j):
            ranks[indexed[k][0]] = avg_rank
        if j - i > 1:
            tie_sizes.append(j - i)
        i = j
    return ranks, tie_sizes


def wilcoxon_signed_rank(x: Sequence[float], y: Sequence[float]) -> dict[str, float]:
    """Two-sided paired Wilcoxon signed-rank test on d_i = y_i - x_i.

    Uses exact doubled-rank DP enumeration when non-zero |d_i| count n_r <= 20,
    and tie-/continuity-corrected normal approximation for larger samples.
    """
    if len(x) != len(y):
        raise ValueError("Paired sample lengths differ")
    diffs = [float(b) - float(a) for a, b in zip(x, y) if float(b) != float(a)]
    n_r = len(diffs)
    if n_r == 0:
        return {"n_nonzero": 0, "w_plus": 0.0, "w_minus": 0.0, "w_stat": 0.0, "p_value": 1.0}

    ranks, tie_sizes = _average_ranks([abs(d) for d in diffs])
    w_plus = sum(r for d, r in zip(diffs, ranks) if d > 0.0)
    w_minus = sum(r for d, r in zip(diffs, ranks) if d < 0.0)
    w_stat = min(w_plus, w_minus)

    if n_r <= 20:
        # Doubled ranks are integers in 1..2*total
        doubled_ranks = [int(round(2.0 * r)) for r in ranks]
        total_doubled = sum(doubled_ranks)
        dp = [0] * (total_doubled + 1)
        dp[0] = 1
        for dr in doubled_ranks:
            for s in range(total_doubled, dr - 1, -1):
                dp[s] += dp[s - dr]
        obs_doubled = int(round(2.0 * w_stat))
        tail = sum(dp[0 : obs_doubled + 1])
        p_val = min(1.0, (2.0 * tail) / float(1 << n_r))
    else:
        mean_w = n_r * (n_r + 1) / 4.0
        tie_corr = sum(t * (t - 1) * (t + 1) for t in tie_sizes)
        var_w = (n_r * (n_r + 1) * (2 * n_r + 1) - 0.5 * tie_corr) / 24.0
        if var_w <= 0.0:
            p_val = 1.0
        else:
            z = (abs(w_plus - mean_w) - 0.5) / math.sqrt(var_w)
            p_val = math.erfc(max(0.0, z) / math.sqrt(2.0))

    return {
        "n_nonzero": n_r,
        "w_plus": float(w_plus),
        "w_minus": float(w_minus),
        "w_stat": float(w_stat),
        "p_value": float(p_val),
    }


def cliffs_delta(group_a: Sequence[float], group_b: Sequence[float]) -> dict[str, object]:
    """Cliff's non-parametric dominance delta = P(B > A) - P(B < A) in [-1, 1]."""
    if not group_a or not group_b:
        raise ValueError("Non-empty groups required for Cliff's delta")
    greater = 0
    less = 0
    for a in group_a:
        for b in group_b:
            if b > a:
                greater += 1
            elif b < a:
                less += 1
    denom = float(len(group_a) * len(group_b))
    delta = (greater - less) / denom
    abs_d = abs(delta)
    if abs_d < 0.147:
        magnitude = "negligible"
    elif abs_d < 0.33:
        magnitude = "small"
    elif abs_d < 0.474:
        magnitude = "medium"
    else:
        magnitude = "large"
    return {"delta": float(delta), "magnitude": magnitude}


def paired_cohens_dz(x: Sequence[float], y: Sequence[float]) -> float:
    """Paired standardized mean difference d_z = mean(y - x) / sd(y - x)."""
    if len(x) != len(y) or len(x) < 2:
        raise ValueError("At least 2 paired observations required for Cohen's d_z")
    diffs = [float(b) - float(a) for a, b in zip(x, y)]
    sd = statistics.stdev(diffs)
    if sd == 0.0:
        return 0.0
    return statistics.mean(diffs) / sd


def _mann_whitney_u_p(group_a: Sequence[float], group_b: Sequence[float]) -> float:
    """Two-sided normal-approximation Mann-Whitney p-value with tie correction."""
    if not group_a or not group_b:
        return 1.0
    combined = list(group_a) + list(group_b)
    ranks, tie_sizes = _average_ranks(combined)
    n1 = len(group_a)
    n2 = len(group_b)
    r1 = sum(ranks[:n1])
    u1 = r1 - n1 * (n1 + 1) / 2.0
    mean_u = n1 * n2 / 2.0
    n = n1 + n2
    tie_term = sum((t**3 - t) for t in tie_sizes)
    var_u = (n1 * n2 / 12.0) * max(0.0, (n + 1.0) - tie_term / max(1, n * (n - 1)))
    if var_u <= 0.0:
        return 1.0
    z = (abs(u1 - mean_u) - 0.5) / math.sqrt(var_u)
    return float(math.erfc(max(0.0, z) / math.sqrt(2.0)))


def check_carryover(rows: Sequence[ParticipantRow]) -> dict[str, object]:
    """Compare AB vs BA period sums (baseline + evo) per crossover methodology."""
    ab_acc = [r.baseline_accuracy + r.evo_accuracy for r in rows if r.sequence == "AB"]
    ba_acc = [r.baseline_accuracy + r.evo_accuracy for r in rows if r.sequence == "BA"]
    ab_time = [r.baseline_time_min + r.evo_time_min for r in rows if r.sequence == "AB"]
    ba_time = [r.baseline_time_min + r.evo_time_min for r in rows if r.sequence == "BA"]
    p_acc = _mann_whitney_u_p(ab_acc, ba_acc)
    p_time = _mann_whitney_u_p(ab_time, ba_time)
    return {
        "n_ab": len(ab_acc),
        "n_ba": len(ba_acc),
        "accuracy_sum_p_value": p_acc,
        "time_sum_p_value": p_time,
        "significant_carryover_alpha_0_10": (p_acc < 0.10 or p_time < 0.10),
    }


def load_and_validate_csv(path: Path) -> list[ParticipantRow]:
    """Read and validate participant crossover CSV against the canonical U5.3 schema."""
    with path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None:
            raise ValueError("Empty CSV file")
        missing = [c for c in REQUIRED_COLUMNS if c not in reader.fieldnames]
        if missing:
            raise ValueError(f"Missing required CSV columns: {missing}")

        rows: list[ParticipantRow] = []
        seen_ids: set[str] = set()
        for line_no, raw in enumerate(reader, start=2):
            pid = raw["participant_id"].strip()
            if not pid or pid in seen_ids:
                raise ValueError(f"Row {line_no}: duplicate or empty participant_id {pid!r}")
            seen_ids.add(pid)
            seq = raw["sequence"].strip().upper()
            if seq not in {"AB", "BA"}:
                raise ValueError(f"Row {line_no}: invalid sequence {seq!r}")
            b_task = raw["baseline_task"].strip().upper()
            e_task = raw["evo_task"].strip().upper()
            if {b_task, e_task} != {"A", "B"}:
                raise ValueError(f"Row {line_no}: baseline_task and evo_task must cover {{A, B}}")
            years = float(raw["years_experience"])
            if years < 0.0:
                raise ValueError(f"Row {line_no}: negative years_experience")
            b_acc = float(raw["baseline_accuracy"])
            e_acc = float(raw["evo_accuracy"])
            if not (0.0 <= b_acc <= 100.0 and 0.0 <= e_acc <= 100.0):
                raise ValueError(f"Row {line_no}: accuracy must be in [0, 100]")
            b_time = float(raw["baseline_time_min"])
            e_time = float(raw["evo_time_min"])
            if not (0.0 < b_time <= MAX_TIME_MINUTES and 0.0 < e_time <= MAX_TIME_MINUTES):
                raise ValueError(f"Row {line_no}: time_min must be in (0, {MAX_TIME_MINUTES}]")

            b_tlx = score_nasa_tlx([
                float(raw["baseline_tlx_mental"]),
                float(raw["baseline_tlx_physical"]),
                float(raw["baseline_tlx_temporal"]),
                float(raw["baseline_tlx_performance"]),
                float(raw["baseline_tlx_effort"]),
                float(raw["baseline_tlx_frustration"]),
            ])
            e_tlx = score_nasa_tlx([
                float(raw["evo_tlx_mental"]),
                float(raw["evo_tlx_physical"]),
                float(raw["evo_tlx_temporal"]),
                float(raw["evo_tlx_performance"]),
                float(raw["evo_tlx_effort"]),
                float(raw["evo_tlx_frustration"]),
            ])
            sus = score_sus([int(raw[f"sus_q{i}"]) for i in range(1, 11)])
            rows.append(
                ParticipantRow(
                    participant_id=pid,
                    sequence=seq,
                    years_experience=years,
                    baseline_task=b_task,
                    evo_task=e_task,
                    baseline_accuracy=b_acc,
                    evo_accuracy=e_acc,
                    baseline_time_min=b_time,
                    evo_time_min=e_time,
                    baseline_tlx=b_tlx,
                    evo_tlx=e_tlx,
                    sus_score=sus,
                )
            )
    if not rows:
        raise ValueError("CSV contains zero participant rows")
    return rows


def _summary_stats(vals: Sequence[float]) -> dict[str, float]:
    sorted_v = sorted(vals)
    q = statistics.quantiles(sorted_v, n=4) if len(sorted_v) >= 4 else [sorted_v[0], statistics.median(sorted_v), sorted_v[-1]]
    return {
        "mean": float(statistics.mean(vals)),
        "sd": float(statistics.stdev(vals)) if len(vals) >= 2 else 0.0,
        "median": float(statistics.median(vals)),
        "iqr": float(q[2] - q[0]),
    }


def analyze_study(rows: Sequence[ParticipantRow], *, is_dry_run: bool = False) -> dict[str, object]:
    """Run complete paired crossover analysis on validated participant rows."""
    b_acc = [r.baseline_accuracy for r in rows]
    e_acc = [r.evo_accuracy for r in rows]
    b_time = [r.baseline_time_min for r in rows]
    e_time = [r.evo_time_min for r in rows]
    b_tlx = [r.baseline_tlx for r in rows]
    e_tlx = [r.evo_tlx for r in rows]
    sus = [r.sus_score for r in rows]

    sus_mean = statistics.mean(sus)
    sus_sd = statistics.stdev(sus) if len(sus) >= 2 else 0.0
    return {
        "status_label": DRY_RUN_BANNER if is_dry_run else "EMPIRICAL_PARTICIPANT_DATA",
        "is_dry_run_demo": is_dry_run,
        "n_participants": len(rows),
        "years_experience_mean": float(statistics.mean(r.years_experience for r in rows)),
        "accuracy": {
            "baseline": _summary_stats(b_acc),
            "evo": _summary_stats(e_acc),
            "wilcoxon": wilcoxon_signed_rank(b_acc, e_acc),
            "cliffs_delta": cliffs_delta(b_acc, e_acc),
            "paired_cohens_dz": paired_cohens_dz(b_acc, e_acc),
        },
        "completion_time_min": {
            "baseline": _summary_stats(b_time),
            "evo": _summary_stats(e_time),
            "wilcoxon": wilcoxon_signed_rank(b_time, e_time),
            "cliffs_delta": cliffs_delta(b_time, e_time),
            "paired_cohens_dz": paired_cohens_dz(b_time, e_time),
        },
        "nasa_tlx": {
            "baseline": _summary_stats(b_tlx),
            "evo": _summary_stats(e_tlx),
            "wilcoxon": wilcoxon_signed_rank(b_tlx, e_tlx),
            "cliffs_delta": cliffs_delta(b_tlx, e_tlx),
            "paired_cohens_dz": paired_cohens_dz(b_tlx, e_tlx),
        },
        "brooke_sus": {
            **_summary_stats(sus),
            "industry_benchmark": SUS_THRESHOLD_INDUSTRY,
            "exceeds_benchmark": sus_mean > SUS_THRESHOLD_INDUSTRY,
            "margin_over_benchmark": float(sus_mean - SUS_THRESHOLD_INDUSTRY),
            "se": float(sus_sd / math.sqrt(len(sus))),
        },
        "carryover_check": check_carryover(rows),
    }


def render_markdown(report: dict[str, object]) -> str:
    acc = report["accuracy"]
    tm = report["completion_time_min"]
    tlx = report["nasa_tlx"]
    sus = report["brooke_sus"]
    carry = report["carryover_check"]
    banner = f"> **WARNING: {DRY_RUN_BANNER}**\n\n" if report["is_dry_run_demo"] else ""
    lines = [
        f"# U5.3 Practitioner Usability Study Summary (n = {report['n_participants']})",
        "",
        banner.rstrip(),
        "",
        "| Metric | Baseline Mean (SD) | Evo Mean (SD) | Wilcoxon p | Cliff's delta | Paired d_z |",
        "|---|---:|---:|---:|---:|---:|",
        f"| Diagnostic Accuracy (0-100) | {acc['baseline']['mean']:.1f} ({acc['baseline']['sd']:.1f}) | {acc['evo']['mean']:.1f} ({acc['evo']['sd']:.1f}) | {acc['wilcoxon']['p_value']:.4g} | {acc['cliffs_delta']['delta']:.3f} ({acc['cliffs_delta']['magnitude']}) | {acc['paired_cohens_dz']:.2f} |",
        f"| Time to Root Cause (min) | {tm['baseline']['mean']:.1f} ({tm['baseline']['sd']:.1f}) | {tm['evo']['mean']:.1f} ({tm['evo']['sd']:.1f}) | {tm['wilcoxon']['p_value']:.4g} | {tm['cliffs_delta']['delta']:.3f} ({tm['cliffs_delta']['magnitude']}) | {tm['paired_cohens_dz']:.2f} |",
        f"| Raw NASA-TLX Workload (0-100) | {tlx['baseline']['mean']:.1f} ({tlx['baseline']['sd']:.1f}) | {tlx['evo']['mean']:.1f} ({tlx['evo']['sd']:.1f}) | {tlx['wilcoxon']['p_value']:.4g} | {tlx['cliffs_delta']['delta']:.3f} ({tlx['cliffs_delta']['magnitude']}) | {tlx['paired_cohens_dz']:.2f} |",
        "",
        f"- **Brooke SUS (Evo Workbench):** mean `{sus['mean']:.1f}` (SD `{sus['sd']:.1f}`, median `{sus['median']:.1f}`, benchmark `>{sus['industry_benchmark']:.1f}`: `{sus['exceeds_benchmark']}`).",
        f"- **Crossover Carryover Check (`AB` vs `BA` sums):** accuracy `p = {carry['accuracy_sum_p_value']:.4f}`, time `p = {carry['time_sum_p_value']:.4f}`, flagged=`{carry['significant_carryover_alpha_0_10']}`.",
    ]
    return "\n".join(line for line in lines if line != "" or lines)


def render_latex(report: dict[str, object]) -> str:
    acc = report["accuracy"]
    tm = report["completion_time_min"]
    tlx = report["nasa_tlx"]
    sus = report["brooke_sus"]
    header = f"% {DRY_RUN_BANNER}\n" if report["is_dry_run_demo"] else ""
    return (
        header
        + "\\begin{table}[t]\n\\centering\n"
        + f"\\caption{{Practitioner Usability Study ($n={report['n_participants']}$"
        + (" --- Synthetic Dry-Run Only" if report["is_dry_run_demo"] else "")
        + ").}\n"
        + "\\begin{tabular}{lccccc}\n\\toprule\n"
        + "Metric & Baseline & Evo Workbench & $p$-value & Cliff's $\\delta$ & $d_z$ \\\\\n\\midrule\n"
        + f"Accuracy (0--100) & {acc['baseline']['mean']:.1f} $\\pm$ {acc['baseline']['sd']:.1f} & {acc['evo']['mean']:.1f} $\\pm$ {acc['evo']['sd']:.1f} & {acc['wilcoxon']['p_value']:.4g} & {acc['cliffs_delta']['delta']:.3f} & {acc['paired_cohens_dz']:.2f} \\\\\n"
        + f"Time (min) & {tm['baseline']['mean']:.1f} $\\pm$ {tm['baseline']['sd']:.1f} & {tm['evo']['mean']:.1f} $\\pm$ {tm['evo']['sd']:.1f} & {tm['wilcoxon']['p_value']:.4g} & {tm['cliffs_delta']['delta']:.3f} & {tm['paired_cohens_dz']:.2f} \\\\\n"
        + f"NASA-TLX (0--100) & {tlx['baseline']['mean']:.1f} $\\pm$ {tlx['baseline']['sd']:.1f} & {tlx['evo']['mean']:.1f} $\\pm$ {tlx['evo']['sd']:.1f} & {tlx['wilcoxon']['p_value']:.4g} & {tlx['cliffs_delta']['delta']:.3f} & {tlx['paired_cohens_dz']:.2f} \\\\\n"
        + "\\midrule\n"
        + f"Brooke SUS (Evo) & \\multicolumn{{5}}{{c}}{{Mean {sus['mean']:.1f} $\\pm$ {sus['sd']:.1f} (median {sus['median']:.1f}, vs.\\ 68.0 benchmark)}} \\\\\n"
        + "\\bottomrule\n\\end{tabular}\n\\end{table}\n"
    )


def build_synthetic_dry_run_rows() -> list[ParticipantRow]:
    """Deterministic 16-participant Latin-square fixture strictly for pipeline validation."""
    rows: list[ParticipantRow] = []
    sus_good = [4, 2, 5, 1, 5, 2, 4, 2, 4, 2]  # SUS = 82.5
    sus_high = [5, 1, 5, 2, 5, 1, 5, 1, 5, 2]  # SUS = 92.5
    for idx in range(16):
        seq = "AB" if idx % 2 == 0 else "BA"
        b_task = "A" if seq == "AB" else "B"
        e_task = "B" if seq == "AB" else "A"
        sus_vec = sus_good if idx % 3 else sus_high
        rows.append(
            ParticipantRow(
                participant_id=f"DRYRUN-P{idx + 1:02d}",
                sequence=seq,
                years_experience=3.0 + (idx % 6),
                baseline_task=b_task,
                evo_task=e_task,
                baseline_accuracy=55.0 + (idx % 4) * 5.0,
                evo_accuracy=85.0 + (idx % 3) * 5.0,
                baseline_time_min=26.0 + (idx % 5) * 1.5,
                evo_time_min=13.5 + (idx % 4) * 1.2,
                baseline_tlx=62.0 + (idx % 5) * 2.0,
                evo_tlx=34.0 + (idx % 4) * 2.0,
                sus_score=score_sus(sus_vec),
            )
        )
    return rows


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Analyze U5.3 Evo Practitioner Usability Study CSV")
    parser.add_argument("--input", type=Path, help="Path to participant CSV file")
    parser.add_argument("--dry-run-demo", action="store_true", help="Run synthetic validation pipeline (not human data)")
    parser.add_argument("--out-dir", type=Path, help="Optional directory to write summary.json/md/tex")
    args = parser.parse_args(argv)

    if args.dry_run_demo:
        rows = build_synthetic_dry_run_rows()
        report = analyze_study(rows, is_dry_run=True)
    elif args.input is not None:
        rows = load_and_validate_csv(args.input)
        report = analyze_study(rows, is_dry_run=False)
    else:
        parser.error("Provide --input <participants.csv> or --dry-run-demo")
        return 2

    md = render_markdown(report)
    tex = render_latex(report)
    print(md)
    print()
    print(tex)
    if args.out_dir is not None:
        args.out_dir.mkdir(parents=True, exist_ok=True)
        (args.out_dir / "summary.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        (args.out_dir / "summary.md").write_text(md + "\n", encoding="utf-8")
        (args.out_dir / "table_usability.tex").write_text(tex, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
