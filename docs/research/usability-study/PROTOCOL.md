# Practitioner Usability Study Protocol (`U5.3`): Evo Workbench vs. Conventional Tooling

> **Status (`2026-11-29`):** Study protocol, instruments, rubric, and statistical analysis pipeline are implemented and unit-tested (`test_analyze_usability_study.py`). **Human participant sessions (`n = 12–20`) have NOT yet been executed**; the `--dry-run-demo` output of `analyze_usability_study.py` is explicitly stamped synthetic validation data only and MUST NOT be reported as human study results.

## 1. Research Questions & Hypotheses

We evaluate whether passive, SAT-backed configuration-space verification and evidence-linked graph exploration in the **Evo Online Workbench** improve practitioner diagnostic accuracy, speed, and cognitive load when analyzing conditional Spring Boot architectural defects compared against conventional IDE/ripgrep/log-inspection workflows.

| ID | Null Hypothesis ($H_{0}$) | Alternative Hypothesis ($H_{1}$) | Primary Endpoint |
|---|---|---|---|
| **H1** | No difference in diagnostic accuracy between Evo and Baseline | Evo yields higher root-cause + counterexample accuracy (0–100 rubric) | Paired accuracy score |
| **H2** | No difference in time-to-root-cause | Evo reduces completion time (minutes, capped at 35 min/task) | Paired elapsed minutes |
| **H3** | Evo usability $\le 68$ (Bangor/Sauro industry benchmark) | Mean Brooke SUS $> 68.0$ | 10-item Brooke SUS (0–100) |
| **H4** | No difference in perceived cognitive workload | Evo lowers raw NASA-TLX workload (0–100) | 6-subscale NASA-TLX |

## 2. Experimental Design (2×2 Within-Subject Crossover)

- **Design:** Balanced 2×2 Latin-square within-subject crossover eliminating inter-participant skill variance while balancing task difficulty and learning/fatigue effects.
- **Target Sample Size:** $n = 12\text{–}20$ experienced Java/Spring Boot engineers ($\ge 2$ years production Spring/Spring Boot experience; target $n = 16$, yielding $80\%$ power at $\alpha = 0.05$ for paired effect size $d_z \ge 0.75$).
- **Random Assignment (`Sequence AB` vs `Sequence BA`):**
  - **Sequence AB ($n/2$):** Period 1 = Task A with **Baseline (IDE + CLI search, no Evo)** $\rightarrow$ 10-min washout $\rightarrow$ Period 2 = Task B with **Evo Workbench**.
  - **Sequence BA ($n/2$):** Period 1 = Task A with **Evo Workbench** $\rightarrow$ 10-min washout $\rightarrow$ Period 2 = Task B with **Baseline**.

```text
Participant ──► Randomize ──┬──► Sequence AB: [Period 1: Task A + Baseline] ─► [10m Washout] ─► [Period 2: Task B + Evo]
                            └──► Sequence BA: [Period 1: Task A + Evo]      ─► [10m Washout] ─► [Period 2: Task B + Baseline]
```

## 3. Procedure & Environment Standardization

1. **Pre-Study Consent & Demographics (5 min):** Pseudonymous participant ID (`P01..P20`), years with Java/Spring Boot, microservices count, frequency of `ConditionEvaluationReport` debugging. No PII stored alongside metrics.
2. **Baseline Familiarization & Evo Quick-Start (10 min):** Identical 5-minute walkthrough of the **baseline** workspace (VS Code / IntelliJ IDEA / `rg` / Spring Boot Actuator sample docs — zero Evo) and a 5-minute standardized walkthrough of **Evo Workbench** (truth badges `MUST`/`MAY`/`NEVER`/`UNKNOWN`, counterexample witness inspector, COI slice view, passive rules), strictly on an unrelated toy fixture.
3. **Period 1 (max 35 min):** Think-aloud optional; screen + timestamped answer submission recorded. Moderator follows standardized hint refusal script (clarify question wording only; never hint root cause).
4. **Post-Period 1 Instruments (3 min):** NASA-TLX 6-item rating immediately after Period 1.
5. **Washout (10 min):** Scheduled break away from code to mitigate fatigue/carryover.
6. **Period 2 (max 35 min):** Cross-over condition on the second task.
7. **Post-Period 2 Instruments & Debrief (7 min):** NASA-TLX for Period 2, Brooke SUS 10-item questionnaire for Evo Workbench, plus structured semi-structured debrief (2 positive, 2 friction points, trust-badge comprehension check).

## 4. Statistical Analysis Plan (`analyze_usability_study.py`)

Because developer completion times and ordinal/bounded rubric scores frequently depart from normality at $n = 12\text{–}20$:
- **Inferential tests:** Two-sided paired **Wilcoxon signed-rank test** (`exact` / normal approximation with tie correction) on paired accuracy differences and completion time differences ($\alpha = 0.05$).
- **Effect sizes:** **Cliff's delta** ($\delta \in [-1, 1]$) for non-parametric dominance and **paired Cohen's $d_z$** for standardized mean difference.
- **Carryover & period diagnostics:** Mann–Whitney / two-sample check comparing `AB` vs `BA` period sums ($Y_{i1} + Y_{i2}$) per Wellek & Blettner crossover guidelines; if significant carryover ($p < 0.10$), report Period-1-only between-subject contrast alongside full crossover results.
- **Usability benchmark:** Mean Brooke SUS compared descriptively against $68.0$ (average) and $80.3$ (Grade A threshold), reporting median, IQR, mean, SD, and 95% bootstrap/t confidence interval.

## 5. Ethics, Anonymization & Threats to Validity

- **Ethics & Voluntary Participation:** Participants receive informed consent explaining anonymous pseudonymized IDs, right to withdraw at any time without penalty, and no performance evaluation tied to employment or course grades.
- **Construct Validity:** Tasks A and B are calibrated to comparable Spring Boot conditional complexity (both require multi-file conditional/profile tracing where naive grep fails or misleads).
- **Internal Validity (Tool Novelty / Hawthorne Effect):** Mitigated via within-subject crossover, identical 5-minute warmups, and objective rubric scoring blinded to condition where possible.
- **External Validity:** Closed-book anonymized industrial/OSS-inspired multi-module Spring Boot repositories; generalizable to backend JVM microservice practitioners rather than greenfield frontend developers.
