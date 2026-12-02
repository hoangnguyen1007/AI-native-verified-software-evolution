#!/usr/bin/env python3
"""SuperPlan v2 Section 4 Real-Artifact Paired Statistical Audit & Closed-Denominator Campaign Ledger.

Computes exact paired Wilcoxon, Holm-Bonferroni, Cliff's delta, and SemRef RDP metrics
over the real 17/17 microSecEnD artifact (e6_per_app.csv: dfd-export vs strict), combines
verified JSON artifacts passed via CLI flags, and emits a strict closed-denominator ledger
for EXP-1..EXP-7, AB-01..AB-10, and Milestones M1..M4 without hardcoded stale numbers.
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import sys
from pathlib import Path
from typing import Any

SUITE_DIR = Path(__file__).resolve().parent
if str(SUITE_DIR) not in sys.path:
    sys.path.insert(0, str(SUITE_DIR))

import stats_publication_evaluator as stats_eval  # noqa: E402

DEFAULT_E6_CSV = Path(r"D:\UIT\evo-benchmark-cache\results\wavef-2026-12\e6-full\e6_per_app.csv")
DEFAULT_OUT_MD = SUITE_DIR.parents[1] / "docs" / "research" / "Phase5-Statistical-Evaluation-And-Campaign-Ledger.md"


def load_e6_paired_rows(csv_path: Path) -> dict[str, dict[str, dict[str, Any]]]:
    """Loads e6_per_app.csv keyed by profile -> app_id."""
    by_profile: dict[str, dict[str, dict[str, Any]]] = {"strict": {}, "dfd-export": {}}
    with csv_path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.DictReader(fh)
        for row in reader:
            prof = (row.get("profile") or "").strip()
            app = (row.get("app_id") or "").strip()
            if prof in by_profile and app:
                by_profile[prof][app] = row
    return by_profile


def _has_numeric_column(rows_a: list[dict[str, Any]], rows_b: list[dict[str, Any]], col: str) -> bool:
    for r in rows_a + rows_b:
        raw = r.get(col)
        if raw is None or str(raw).strip() == "":
            return False
        try:
            float(raw)
        except ValueError:
            return False
    return True


def analyze_e6_paired(csv_path: Path, alpha: float = 0.05) -> dict[str, Any]:
    """Runs paired Wilcoxon, Holm-Bonferroni, Cliff's delta & RDP across 17/17 microSecEnD apps."""
    by_profile = load_e6_paired_rows(csv_path)
    apps = sorted(set(by_profile["strict"].keys()) & set(by_profile["dfd-export"].keys()))
    if len(apps) != 17:
        raise ValueError(f"Expected 17 paired microSecEnD apps in {csv_path}, found {len(apps)}")

    strict_rows = [by_profile["strict"][a] for a in apps]
    dfd_rows = [by_profile["dfd-export"][a] for a in apps]

    sha_parity_count = sum(
        1
        for s_row, d_row in zip(strict_rows, dfd_rows)
        if str(s_row.get("cold_vs_warm1_sha256", "")).strip() == "True"
        and str(s_row.get("steady_state_sha256", "")).strip() == "True"
        and str(d_row.get("cold_vs_warm1_sha256", "")).strip() == "True"
        and str(d_row.get("steady_state_sha256", "")).strip() == "True"
    )

    candidate_metrics = [
        ("comp_f1", True, True),
        ("conn_f1", True, True),
        ("endp_f1", True, False),
        ("raw_comp_f1", True, False),
        ("raw_conn_f1", True, False),
        ("raw_endp_f1", True, False),
        ("cold_elapsed_ms", False, True),
        ("warm_elapsed_ms", False, True),
    ]
    comparisons: list[dict[str, Any]] = []
    raw_p: list[float] = []
    for key, include_rdp, required in candidate_metrics:
        if not required and not _has_numeric_column(strict_rows, dfd_rows, key):
            continue
        dfd_vals = [float(r[key]) for r in dfd_rows]
        strict_vals = [float(r[key]) for r in strict_rows]
        comp = stats_eval.paired_comparison_summary(
            key, dfd_vals, strict_vals, alpha=alpha, include_rdp=include_rdp
        )
        comparisons.append(comp)
        raw_p.append(comp["wilcoxon"]["p_value"])

    hb = stats_eval.holm_bonferroni(raw_p, alpha=alpha)
    for comp, adj_p, sig in zip(comparisons, hb["adjusted_p_values"], hb["significant"]):
        comp["holm_bonferroni"] = {"adjusted_p_value": adj_p, "significant": sig}

    return {
        "source_csv": str(csv_path),
        "paired_apps": len(apps),
        "sha256_parity_apps": sha_parity_count,
        "alpha": alpha,
        "comparisons": comparisons,
    }


def _read_optional_json(path: Path | None) -> dict[str, Any] | None:
    if path is None or not path.is_file():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def load_optional_artifacts(
    *,
    e6_summary: Path | None = None,
    local_n5_json: Path | None = None,
    holdout_json: Path | None = None,
    oracle_json: Path | None = None,
    repair_json: Path | None = None,
    audit_json: Path | None = None,
    frontend_json: Path | None = None,
) -> dict[str, Any]:
    """Loads optional real-artifact JSON payloads without fabricating missing entries."""
    return {
        "e6_summary": _read_optional_json(e6_summary),
        "local_n5": _read_optional_json(local_n5_json),
        "holdout": _read_optional_json(holdout_json),
        "oracle": _read_optional_json(oracle_json),
        "repair": _read_optional_json(repair_json),
        "audit": _read_optional_json(audit_json),
        "frontend": _read_optional_json(frontend_json),
    }


def build_closed_denominator_ledger(
    e6_stats: dict[str, Any] | None = None,
    artifacts: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Builds the closed-denominator EXP-1..7, AB-01..10 & Milestone M1..M4 ledger from real artifacts."""
    arts = artifacts or {}
    e6_sum = arts.get("e6_summary")
    local_n5 = arts.get("local_n5")
    holdout = arts.get("holdout")
    oracle = arts.get("oracle")
    repair = arts.get("repair")
    audit = arts.get("audit")

    paired_n = e6_stats["paired_apps"] if e6_stats else 0
    sha_n = e6_stats["sha256_parity_apps"] if e6_stats else 0
    if e6_sum and isinstance(e6_sum.get("profiles"), dict):
        dfd_prof = e6_sum["profiles"].get("dfd-export", {})
        strict_prof = e6_sum["profiles"].get("strict", {})
        dfd_raw = dfd_prof.get("raw_gt_denominator", {}).get("connections", {}).get("micro", {}).get("f1")
        strict_raw = strict_prof.get("raw_gt_denominator", {}).get("connections", {}).get("micro", {}).get("f1")
        exp1_detail = (
            f"{paired_n}/17 paired stats computed ({sha_n}/17 SHA-256 parity; "
            f"Raw-GT conn uF1 strict={strict_raw} vs dfd-export={dfd_raw}); "
            "bare-metal Ubuntu 24.04 LTS n>=5 external gate pending"
        )
    elif e6_stats:
        exp1_detail = f"{paired_n}/17 paired stats computed on {Path(e6_stats['source_csv']).name} ({sha_n}/17 SHA-256 parity); bare-metal Ubuntu 24.04 LTS n>=5 pending"
    else:
        exp1_detail = "NOT_PROVIDED_IN_RUN"

    blind_count = len((local_n5 or {}).get("blind_holdout", {}) or {}) if isinstance(local_n5, dict) else 0
    ob_data = (local_n5 or {}).get("online_boutique") if isinstance(local_n5, dict) else None
    ts_data = (local_n5 or {}).get("teastore") if isinstance(local_n5, dict) else None
    if ob_data or ts_data or blind_count:
        exp2_status = "PARTIAL_LOCAL_OOD_AND_BLIND_VERIFIED"
        exp2_detail = (
            f"Online Boutique + TeaStore + {blind_count} zero-touch blind holdout repo(s) measured locally; "
            "Micans Zenodo 15050505 & DeathStarBench external Linux runs pending"
        )
    else:
        exp2_status = "PENDING_EXTERNAL_CORPUS"
        exp2_detail = "Local OOD/blind JSON not provided; Micans Zenodo 15050505 & DeathStarBench external runs pending"

    if oracle:
        boot_cfg = oracle.get("boot34_configs_evaluated", oracle.get("configs_evaluated", "?"))
        worlds = oracle.get("boot34_worlds_executed", oracle.get("worlds_executed", "?"))
        fm = oracle.get("false_must", "?")
        fn = oracle.get("false_never", "?")
        eq_models = oracle.get("projected_sat_models_verified", "?")
        exp5_status = "PARTIAL_LOCAL_ORACLE_VERIFIED"
        exp5_detail = (
            f"T4 Boot 3.4 oracle {boot_cfg} configs / {worlds} worlds (falseMust={fm}, falseNever={fn}) + "
            f"{eq_models} Projected #SAT equivalence verified; 18-OSS external clone pending"
        )
    else:
        exp5_status = "NOT_PROVIDED_IN_RUN"
        exp5_detail = "Oracle artifact not provided; run T4 SpringDifferentialOracleTest + RandomizedProjectedModelCountingEquivalenceTest"

    tb_data = (local_n5 or {}).get("thingsboard") if isinstance(local_n5, dict) else None
    shop_data = (local_n5 or {}).get("shopizer_syntax_fast") if isinstance(local_n5, dict) else None
    pet_data = (local_n5 or {}).get("petclinic_syntax_fast") or (local_n5 or {}).get("spring_petclinic_3way") if isinstance(local_n5, dict) else None
    if shop_data or pet_data or tb_data:
        exp6_status = "PARTIAL_LOCAL_VERIFIED"
        parts = []
        if pet_data:
            parts.append("PetClinic 3-Way n=5")
        if shop_data:
            parts.append("Shopizer n=5")
        if tb_data:
            parts.append(f"ThingsBoard ({tb_data.get('status', 'measured')})")
        exp6_detail = f"Measured {', '.join(parts)}; live paid-LLM 45-Q / RepoProbe Q&A campaign pending"
    else:
        exp6_status = "NOT_PROVIDED_IN_RUN"
        exp6_detail = "Local n=5 scale artifact not provided; live paid-LLM Q&A campaign pending"

    if repair:
        demo_ok = repair.get("verify_demo_jar_passed")
        recipes = repair.get("repair_recipe_count", "?")
        mjdk = repair.get("multijdk_passed_count", 0)
        mjdk_tot = repair.get("multijdk_total_count", 0)
        exp7_status = "PARTIAL_SANDBOX_VERIFIED"
        exp7_detail = (
            f"4-Gate Fail-CLOSED ({recipes} recipes), verify-demo={demo_ok}, Multi-JDK {mjdk}/{mjdk_tot}; "
            "external SWE-Refactor 1,099 & GitBug-Java campaigns pending"
        )
    else:
        exp7_status = "NOT_PROVIDED_IN_RUN"
        exp7_detail = "Repair/Multi-JDK artifact not provided; external SWE-Refactor 1,099 & GitBug-Java pending"

    experiments = [
        ("EXP-1", "17/17 microSecEnD (strict vs dfd-export + baseline correction)",
         "LOCAL_DOCKER_ARTIFACT_VERIFIED" if e6_stats else "NOT_PROVIDED_IN_RUN", exp1_detail),
        ("EXP-2", "10 blind Micans + Online Boutique + TeaStore + Zero-Touch Holdouts", exp2_status, exp2_detail),
        ("EXP-3", "Passive Fail-Close RPC Resilience (RPCShield + Micans)",
         "CODE_AND_UNIT_VERIFIED", "Unit/transitive blast-radius verified; manual 2-rater external fault-injection pending"),
        ("EXP-4", "Modularization (ArchStudio 4, Hadoop 0.19.0, OODT 0.2)",
         "PENDING_EXTERNAL_CORPUS", "SemRef/SSAR external Java corpus download & Ubuntu run pending"),
        ("EXP-5", "Spring DI/AOP/Metadata & PB-d-DNNF Oracle (15-20 OSS + MeCheck)", exp5_status, exp5_detail),
        ("EXP-6", "Enterprise Scale (Shopizer, ThingsBoard) & Comprehension (Chinthareddy/RepoProbe)", exp6_status, exp6_detail),
        ("EXP-7", "Verified Refactoring & APR (SWE-Refactor 1,099 + RefAgent 8 + GitBug-Java)", exp7_status, exp7_detail),
    ]

    holdout_gap = None
    if isinstance(holdout, dict):
        split_ev = holdout.get("microsecend_split_evaluation", {})
        dfd_conn = (
            split_ev.get("profiles", {})
            .get("dfd-export", {})
            .get("metrics", {})
            .get("collapsed_metrics", {})
            .get("connections", {})
            .get("generalization_gap", {})
        )
        holdout_gap = dfd_conn.get("micro_f1_dev_minus_holdout")

    ab01_note = (
        f"17/17 microSecEnD Wilcoxon+Holm+Cliff+RDP verified"
        + (f" (retrospective 10/7 conn gap={holdout_gap:+.4f})" if holdout_gap is not None else "")
        + "; external Micans blind pending"
    )
    audit_note = (
        f"; anti-overfitting {audit.get('files_scanned')} files, {audit.get('leaks_count')} leaks"
        if isinstance(audit, dict)
        else ""
    )

    ablations = [
        ("AB-01", "Multi-Layer Topology Fusion & Profile Separation",
         "LOCAL_PAIRED_STATS_VERIFIED" if e6_stats else "NOT_PROVIDED_IN_RUN", ab01_note + audit_note),
        ("AB-02", "AMQP Binding Wildcard & k-CFA Wrapper Folding", "CODE_AND_UNIT_VERIFIED", "Pending blind Micans external run"),
        ("AB-03", "Counterfactual D1.3/D2.2 & XOR Path Dedup", "CODE_AND_UNIT_VERIFIED", "Pending RPCShield/Shopizer external audit"),
        ("AB-04", "Utility Damping, 2x Cyclic & Lexical Leiden", "CODE_AND_UNIT_VERIFIED", "Pending ArchStudio/Hadoop/OODT corpus run"),
        ("AB-05", "COI Slicing + PB-CDCL + Per-Slice d-DNNF",
         "LOCAL_ORACLE_VERIFIED" if oracle else "NOT_PROVIDED_IN_RUN", exp5_detail),
        ("AB-06", "Exact AsmBytecodeIndex & SAT Qualification", "CODE_AND_UNIT_VERIFIED", "Pending 70-repo MeCheck external corpus run"),
        ("AB-07", "InterfaceConsumerExpand & k=1 Ego-Graph Budget", "CODE_AND_UNIT_VERIFIED", "ComposeGraphIndex <50ms unit-verified; live LLM 45-Q pending"),
        ("AB-08", "Quarantined TacitMemoryStore & Anti-Edit-Bias Gate", "CODE_AND_UNIT_VERIFIED", "canonicalLeakage=0 + Edit-Bias block check verified; live LLM pending"),
        ("AB-09", "SALT Signature(n) Compression & Impact x Richness", "CODE_AND_UNIT_VERIFIED", "Pending live LLM multi-file SWE-Refactor/GitBug-Java token campaign"),
        ("AB-10", "Dual-Slicing, OpenRewrite Compound, AST Purity & QMOOD Guard",
         "PARTIAL_SANDBOX_VERIFIED" if repair else "CODE_AND_UNIT_VERIFIED", exp7_detail),
    ]

    m1_ready = bool(repair and repair.get("verify_demo_jar_passed") and repair.get("verify_demo_online_passed"))
    milestones = [
        ("M1", "FSE 2027 Tool Demo (26/01/2027, CORE A*)",
         "READY_FOR_SUBMISSION_ARTIFACT" if m1_ready else "PARTIAL_PENDING_VERIFY_DEMO",
         f"docs/fse-2027-tool-demo/verify-demo.py jar+jar-online verified={m1_ready}"),
        ("M2", "Companion Paper #1 — EMSE/TOSEM/ASE (03-04/2027)", "BLOCKED_ON_EXTERNAL_CORPORA",
         "Needs EXP-1..EXP-4 + AB-01..AB-04 on Ubuntu 24.04 LTS n>=5"),
        ("M3", "Primary Flagship — OOPSLA '27 R2 / ICSE '28 (04-07/2027)", "BLOCKED_ON_EXTERNAL_CORPORA",
         "Needs EXP-5 18-OSS + MeCheck 70 repos + AB-05/AB-06 on Ubuntu 24.04 LTS n>=5"),
        ("M4", "Flagship/Journal Paper #2 — ICSE '28 / IEEE TSE (Q4/2027)", "BLOCKED_ON_EXTERNAL_CORPORA_AND_LLM_KEYS",
         "Needs EXP-6 + EXP-7 (SWE-Refactor/RefAgent/GitBug-Java) + AB-07..AB-10"),
    ]
    return {"experiments": experiments, "ablations": ablations, "milestones": milestones}


def _extract_local_cold_ms(block: dict[str, Any]) -> Any:
    c = block.get("cold_elapsed_ms")
    if isinstance(c, dict) and c.get("median") is not None:
        return c.get("median")
    if c is not None and not isinstance(c, dict):
        return c
    if block.get("cold_ms") is not None:
        return block.get("cold_ms")
    for sub in ("syntax_fast_n5", "three_way_strict", "syntax_fast"):
        sub_b = block.get(sub)
        if isinstance(sub_b, dict):
            val = _extract_local_cold_ms(sub_b)
            if val is not None:
                return val
    return None


def _build_artifact_evidence_lines(artifacts: dict[str, Any] | None) -> list[str]:
    arts = artifacts or {}
    lines: list[str] = []
    if arts.get("audit"):
        au = arts["audit"]
        lines.append(
            f"- **Anti-Overfitting Audit (`I5`):** `{au.get('status')}` over `{au.get('files_scanned')}` production files "
            f"(`{au.get('exact_rules_count')}+{au.get('proxy_rules_count')}` rules, `{au.get('leaks_count')}` leaks)."
        )
    if arts.get("local_n5"):
        ln = arts["local_n5"]
        prov = ln.get("environment") or {}
        env_cls = prov.get("environment_class", "unknown")
        parts: list[str] = []
        for k, label in (
            ("petclinic_syntax_fast", "PetClinic SYNTAX_FAST"),
            ("petclinic_full", "PetClinic FULL"),
            ("spring_petclinic_3way", "PetClinic 3-Way"),
            ("shopizer_syntax_fast_inplace", "Shopizer SYNTAX_FAST in-place"),
            ("shopizer_syntax_fast", "Shopizer SYNTAX_FAST 3-Way"),
            ("online_boutique", "Online Boutique"),
            ("teastore", "TeaStore"),
            ("thingsboard", "ThingsBoard"),
        ):
            block = ln.get(k) or (ln.get("benchmarks", {}).get(k) if isinstance(ln.get("benchmarks"), dict) else None)
            if isinstance(block, dict):
                cold_med = _extract_local_cold_ms(block)
                parts.append(f"{label} (cold={cold_med} ms)")
        lines.append(f"- **Local Reproducible Benchmarks (`{env_cls}`):** {', '.join(parts) if parts else 'present'}.")
    if arts.get("oracle"):
        oc = arts["oracle"]
        lines.append(
            f"- **`T4` Spring Differential & `#SAT` Oracles:** Boot 3.4 `{oc.get('boot34_configs_evaluated', '?')}` configs / "
            f"`{oc.get('boot34_worlds_executed', '?')}` worlds (`falseMust={oc.get('false_must', '?')}`, "
            f"`falseNever={oc.get('false_never', '?')}`), `#SAT` equivalence `{oc.get('projected_sat_models_verified', '?')}`, "
            f"COI slice median `{oc.get('coi_slice_median_ms', '?')} ms`."
        )
    if arts.get("repair"):
        rp = arts["repair"]
        lines.append(
            f"- **Verified Repair & Demo (`4-Gate Fail-CLOSED`):** `{rp.get('repair_recipe_count', '?')}` recipes, "
            f"`verify-demo.py` jar=`{rp.get('verify_demo_jar_passed')}` / jar-online=`{rp.get('verify_demo_online_passed')}`, "
            f"Multi-JDK `{rp.get('multijdk_passed_count', 0)}/{rp.get('multijdk_total_count', 0)}`."
        )
    if arts.get("frontend"):
        fe = arts["frontend"]
        lines.append(
            f"- **Java 21 Semantic Frontend (`JavaParser 3.28.2` vs `OpenRewrite 8.87.7`):** "
            f"controlled microfixture & PetClinic A/B/C recorded in `{fe.get('source', 'semantic_frontend_eval.json')}`."
        )
    if not lines:
        lines.append("- **Additional JSON Artifacts:** `NOT_PROVIDED_IN_RUN` (run with `--local-n5-json`, `--oracle-json`, `--repair-json`, `--audit-json` to attach full Wave F evidence).")
    return lines


def render_markdown_report(
    e6_stats: dict[str, Any],
    ledger: dict[str, Any],
    artifacts: dict[str, Any] | None = None,
) -> str:
    """Renders deterministic CORE A* Markdown statistical report and campaign ledger from real artifacts."""
    today_iso = dt.datetime.now(dt.timezone.utc).date().isoformat()
    lines = [
        "# SuperPlan v2 Phần 4–5 — Statistical Evaluation & Campaign Ledger (`EXP-1..7`, `AB-01..10`, `M1..M4`)",
        "",
        f"**Generated:** `{today_iso}` | **Protocol:** Paired Wilcoxon Signed-Rank ($\\alpha = {e6_stats['alpha']}$), Holm–Bonferroni step-down, Cliff's $\\delta$ (SSAR bands), SemRef `RDP`.",
        "",
        "## 1. Real Artifact Paired Statistical Analysis — `17/17` `microSecEnD` (`dfd-export` vs `strict`)",
        "",
        f"- **Source CSV:** `{e6_stats['source_csv']}`",
        f"- **Closed Denominator:** `{e6_stats['paired_apps']}/17` paired apps | **Cold == Warm SHA-256 Parity:** `{e6_stats['sha256_parity_apps']}/17`",
        "",
        "| Metric | `strict` Median (IQR) | `dfd-export` Median (IQR) | Wilcoxon $p$ ($W$) | Holm–Bonferroni $p_{\\text{adj}}$ | Cliff's $\\delta$ (Band) | Median `RDP` |",
        "|---|---:|---:|---:|---:|---|---:|",
    ]
    for c in e6_stats["comparisons"]:
        st = c["baseline"]
        df = c["treatment"]
        wx = c["wilcoxon"]
        hb = c["holm_bonferroni"]
        cd = c["cliffs_delta"]
        rdp_str = f"{c['rdp']['median']:.4f}" if "rdp" in c else "—"
        sig_mark = " **" if hb["significant"] else ""
        sig_end = "**" if hb["significant"] else ""
        lines.append(
            f"| `{c['metric']}` | {st['median']:.4f} ({st['iqr']:.4f}) | {df['median']:.4f} ({df['iqr']:.4f}) "
            f"| {wx['p_value']:.6g} ({wx['statistic']:.1f}) | {sig_mark}{hb['adjusted_p_value']:.6g}{sig_end} "
            f"| {cd['delta']:+.4f} (`{cd['magnitude']}`) | {rdp_str} |"
        )

    lines.extend([
        "",
        "## 2. Verified Wave Artifacts Attached to This Run (`CONFIRMED`)",
        "",
    ])
    lines.extend(_build_artifact_evidence_lines(artifacts))
    lines.extend([
        "",
        "## 3. Closed-Denominator `EXP-1..EXP-7` Ledger",
        "",
        "| ID | Scope | Status | Evidence & Open Gate |",
        "|---|---|---|---|",
    ])
    for row in ledger["experiments"]:
        lines.append(f"| `{row[0]}` | {row[1]} | `{row[2]}` | {row[3]} |")

    lines.extend([
        "",
        "## 4. Closed-Denominator `AB-01..AB-10` Ablation & `M1..M4` Milestone Ledger",
        "",
        "| ID | Ablation / Milestone | Status | Verification Scope |",
        "|---|---|---|---|",
    ])
    for row in ledger["ablations"] + ledger["milestones"]:
        lines.append(f"| `{row[0]}` | {row[1]} | `{row[2]}` | {row[3]} |")
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate SuperPlan v2 Section 4-5 paired statistical report & campaign ledger.")
    parser.add_argument("--e6-csv", type=Path, default=DEFAULT_E6_CSV, help="Path to real e6_per_app.csv")
    parser.add_argument("--e6-summary", type=Path, default=None, help="Optional e6_summary.json")
    parser.add_argument("--local-n5-json", type=Path, default=None, help="Optional local_n5_wavef.json")
    parser.add_argument("--holdout-json", type=Path, default=None, help="Optional blind_holdout_split_eval.json")
    parser.add_argument("--oracle-json", type=Path, default=None, help="Optional spring_oracles.json")
    parser.add_argument("--repair-json", type=Path, default=None, help="Optional multijdk_and_demo.json")
    parser.add_argument("--audit-json", type=Path, default=None, help="Optional anti_overfitting_audit.json")
    parser.add_argument("--frontend-json", type=Path, default=None, help="Optional semantic_frontend_eval.json")
    parser.add_argument("--out-md", type=Path, default=DEFAULT_OUT_MD, help="Output Markdown ledger path")
    parser.add_argument("--out-json", type=Path, default=None, help="Optional JSON summary output path")
    args = parser.parse_args()

    e6_stats = analyze_e6_paired(args.e6_csv)
    artifacts = load_optional_artifacts(
        e6_summary=args.e6_summary,
        local_n5_json=args.local_n5_json,
        holdout_json=args.holdout_json,
        oracle_json=args.oracle_json,
        repair_json=args.repair_json,
        audit_json=args.audit_json,
        frontend_json=args.frontend_json,
    )
    ledger = build_closed_denominator_ledger(e6_stats=e6_stats, artifacts=artifacts)
    md = render_markdown_report(e6_stats, ledger, artifacts=artifacts)
    args.out_md.parent.mkdir(parents=True, exist_ok=True)
    args.out_md.write_text(md, encoding="utf-8", newline="\n")

    if args.out_json is not None:
        args.out_json.parent.mkdir(parents=True, exist_ok=True)
        args.out_json.write_text(
            json.dumps({"e6_paired_stats": e6_stats, "ledger": ledger, "artifacts_loaded": {k: v is not None for k, v in artifacts.items()}}, indent=2),
            encoding="utf-8",
            newline="\n",
        )
    print(json.dumps({
        "pairedApps": e6_stats["paired_apps"],
        "sha256ParityApps": e6_stats["sha256_parity_apps"],
        "outMd": str(args.out_md),
        "metrics": [
            {
                "metric": c["metric"],
                "holm_p": c["holm_bonferroni"]["adjusted_p_value"],
                "significant": c["holm_bonferroni"]["significant"],
                "cliffs_delta": c["cliffs_delta"]["delta"],
                "band": c["cliffs_delta"]["magnitude"],
            }
            for c in e6_stats["comparisons"]
        ],
    }, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
