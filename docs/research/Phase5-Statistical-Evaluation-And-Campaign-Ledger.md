# SuperPlan v2 Phần 4–5 — Statistical Evaluation & Campaign Ledger (`EXP-1..7`, `AB-01..10`, `M1..M4`)

**Generated:** `2026-12-02` | **Protocol:** Paired Wilcoxon Signed-Rank ($\alpha = 0.05$), Holm–Bonferroni step-down, Cliff's $\delta$ (SSAR bands), SemRef `RDP`.

## 1. Real Artifact Paired Statistical Analysis — `17/17` `microSecEnD` (`dfd-export` vs `strict`)

- **Source CSV:** `D:\UIT\evo-benchmark-cache\results\wavef-2026-12\e6-full\e6_per_app.csv`
- **Closed Denominator:** `17/17` paired apps | **Cold == Warm SHA-256 Parity:** `17/17`

| Metric | `strict` Median (IQR) | `dfd-export` Median (IQR) | Wilcoxon $p$ ($W$) | Holm–Bonferroni $p_{\text{adj}}$ | Cliff's $\delta$ (Band) | Median `RDP` |
|---|---:|---:|---:|---:|---|---:|
| `comp_f1` | 0.9091 (0.0867) | 0.9600 (0.1337) | 0.0134277 (11.0) | 0.0671386 | +0.3010 (`small`) | 0.3592 |
| `conn_f1` | 0.4286 (0.2375) | 0.9310 (0.1320) | 3.052e-05 (1.0) |  **0.00024416** | +0.9377 (`large`) | 0.8577 |
| `endp_f1` | 0.8889 (0.2364) | 0.8889 (0.2364) | 1 (0.0) | 1 | +0.0000 (`negligible`) | 0.0000 |
| `raw_comp_f1` | 0.9091 (0.0687) | 0.9565 (0.1454) | 0.00854492 (12.0) | 0.0512695 | +0.3460 (`medium`) | 0.3639 |
| `raw_conn_f1` | 0.4286 (0.2375) | 0.9310 (0.1328) | 3.052e-05 (1.0) |  **0.00024416** | +0.9377 (`large`) | 0.8577 |
| `raw_endp_f1` | 0.8889 (0.2364) | 0.8889 (0.2364) | 1 (0.0) | 1 | +0.0000 (`negligible`) | 0.0000 |
| `cold_elapsed_ms` | 22288.0000 (36269.5000) | 23051.0000 (37038.0000) | 0.711899 (68.0) | 1 | -0.0242 (`negligible`) | — |
| `warm_elapsed_ms` | 3443.0000 (3641.5000) | 3797.0000 (3628.0000) | 0.889969 (73.0) | 1 | +0.0381 (`negligible`) | — |

## 2. Verified Wave Artifacts Attached to This Run (`CONFIRMED`)

- **Anti-Overfitting Audit (`I5`):** `PASS` over `819` production files (`97+9` rules, `0` leaks).
- **Local Reproducible Benchmarks (`windows-host`):** PetClinic SYNTAX_FAST (cold=2872.0 ms), PetClinic FULL (cold=24212.0 ms), Shopizer SYNTAX_FAST in-place (cold=13793.0 ms), Shopizer SYNTAX_FAST 3-Way (cold=20958.0 ms), Online Boutique (cold=2384.0 ms), TeaStore (cold=48158.0 ms), ThingsBoard (cold=194508.0 ms).
- **`T4` Spring Differential & `#SAT` Oracles:** Boot 3.4 `152` configs / `59` worlds (`falseMust=0`, `falseNever=0`), `#SAT` equivalence `5,000/5,000`, COI slice median `27.91 ms`.
- **Verified Repair & Demo (`4-Gate Fail-CLOSED`):** `30` recipes, `verify-demo.py` jar=`True` / jar-online=`True`, Multi-JDK `4/4`.
- **Java 21 Semantic Frontend (`JavaParser 3.28.2` vs `OpenRewrite 8.87.7`):** controlled microfixture & PetClinic A/B/C recorded in `benchmarks/semantic-frontend-evaluation/results/*.json`.

## 3. Closed-Denominator `EXP-1..EXP-7` Ledger

| ID | Scope | Status | Evidence & Open Gate |
|---|---|---|---|
| `EXP-1` | 17/17 microSecEnD (strict vs dfd-export + baseline correction) | `LOCAL_DOCKER_ARTIFACT_VERIFIED` | 17/17 paired stats computed (17/17 SHA-256 parity; Raw-GT conn uF1 strict=0.4669 vs dfd-export=0.9128); bare-metal Ubuntu 24.04 LTS n>=5 external gate pending |
| `EXP-2` | 10 blind Micans + Online Boutique + TeaStore + Zero-Touch Holdouts | `PARTIAL_LOCAL_OOD_AND_BLIND_VERIFIED` | Online Boutique + TeaStore + 2 zero-touch blind holdout repo(s) measured locally; Micans Zenodo 15050505 & DeathStarBench external Linux runs pending |
| `EXP-3` | Passive Fail-Close RPC Resilience (RPCShield + Micans) | `CODE_AND_UNIT_VERIFIED` | Unit/transitive blast-radius verified; manual 2-rater external fault-injection pending |
| `EXP-4` | Modularization (ArchStudio 4, Hadoop 0.19.0, OODT 0.2) | `PENDING_EXTERNAL_CORPUS` | SemRef/SSAR external Java corpus download & Ubuntu run pending |
| `EXP-5` | Spring DI/AOP/Metadata & PB-d-DNNF Oracle (15-20 OSS + MeCheck) | `PARTIAL_LOCAL_ORACLE_VERIFIED` | T4 Boot 3.4 oracle 152 configs / 59 worlds (falseMust=0, falseNever=0) + 5,000/5,000 Projected #SAT equivalence verified; 18-OSS external clone pending |
| `EXP-6` | Enterprise Scale (Shopizer, ThingsBoard) & Comprehension (Chinthareddy/RepoProbe) | `PARTIAL_LOCAL_VERIFIED` | Measured PetClinic 3-Way n=5, Shopizer n=5, ThingsBoard (PARTIAL); live paid-LLM 45-Q / RepoProbe Q&A campaign pending |
| `EXP-7` | Verified Refactoring & APR (SWE-Refactor 1,099 + RefAgent 8 + GitBug-Java) | `PARTIAL_SANDBOX_VERIFIED` | 4-Gate Fail-CLOSED (30 recipes), verify-demo=True, Multi-JDK 4/4; external SWE-Refactor 1,099 & GitBug-Java campaigns pending |

## 4. Closed-Denominator `AB-01..AB-10` Ablation & `M1..M4` Milestone Ledger

| ID | Ablation / Milestone | Status | Verification Scope |
|---|---|---|---|
| `AB-01` | Multi-Layer Topology Fusion & Profile Separation | `LOCAL_PAIRED_STATS_VERIFIED` | 17/17 microSecEnD Wilcoxon+Holm+Cliff+RDP verified (retrospective 10/7 conn gap=-0.0152); external Micans blind pending; anti-overfitting 819 files, 0 leaks |
| `AB-02` | AMQP Binding Wildcard & k-CFA Wrapper Folding | `CODE_AND_UNIT_VERIFIED` | Pending blind Micans external run |
| `AB-03` | Counterfactual D1.3/D2.2 & XOR Path Dedup | `CODE_AND_UNIT_VERIFIED` | Pending RPCShield/Shopizer external audit |
| `AB-04` | Utility Damping, 2x Cyclic & Lexical Leiden | `CODE_AND_UNIT_VERIFIED` | Pending ArchStudio/Hadoop/OODT corpus run |
| `AB-05` | COI Slicing + PB-CDCL + Per-Slice d-DNNF | `LOCAL_ORACLE_VERIFIED` | T4 Boot 3.4 oracle 152 configs / 59 worlds (falseMust=0, falseNever=0) + 5,000/5,000 Projected #SAT equivalence verified; 18-OSS external clone pending |
| `AB-06` | Exact AsmBytecodeIndex & SAT Qualification | `CODE_AND_UNIT_VERIFIED` | Pending 70-repo MeCheck external corpus run |
| `AB-07` | InterfaceConsumerExpand & k=1 Ego-Graph Budget | `CODE_AND_UNIT_VERIFIED` | ComposeGraphIndex <50ms unit-verified; live LLM 45-Q pending |
| `AB-08` | Quarantined TacitMemoryStore & Anti-Edit-Bias Gate | `CODE_AND_UNIT_VERIFIED` | canonicalLeakage=0 + Edit-Bias block check verified; live LLM pending |
| `AB-09` | SALT Signature(n) Compression & Impact x Richness | `CODE_AND_UNIT_VERIFIED` | Pending live LLM multi-file SWE-Refactor/GitBug-Java token campaign |
| `AB-10` | Dual-Slicing, OpenRewrite Compound, AST Purity & QMOOD Guard | `PARTIAL_SANDBOX_VERIFIED` | 4-Gate Fail-CLOSED (30 recipes), verify-demo=True, Multi-JDK 4/4; external SWE-Refactor 1,099 & GitBug-Java campaigns pending |
| `M1` | FSE 2027 Tool Demo (26/01/2027, CORE A*) | `READY_FOR_SUBMISSION_ARTIFACT` | docs/fse-2027-tool-demo/verify-demo.py jar+jar-online verified=True |
| `M2` | Companion Paper #1 — EMSE/TOSEM/ASE (03-04/2027) | `BLOCKED_ON_EXTERNAL_CORPORA` | Needs EXP-1..EXP-4 + AB-01..AB-04 on Ubuntu 24.04 LTS n>=5 |
| `M3` | Primary Flagship — OOPSLA '27 R2 / ICSE '28 (04-07/2027) | `BLOCKED_ON_EXTERNAL_CORPORA` | Needs EXP-5 18-OSS + MeCheck 70 repos + AB-05/AB-06 on Ubuntu 24.04 LTS n>=5 |
| `M4` | Flagship/Journal Paper #2 — ICSE '28 / IEEE TSE (Q4/2027) | `BLOCKED_ON_EXTERNAL_CORPORA_AND_LLM_KEYS` | Needs EXP-6 + EXP-7 (SWE-Refactor/RefAgent/GitBug-Java) + AB-07..AB-10 |
