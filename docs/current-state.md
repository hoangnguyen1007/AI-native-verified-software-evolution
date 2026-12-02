# Current State

**Reconciled:** `2026-12-02` | **Baseline:** `main` (`fff2cf8` Waves A–E + **Wave F `F1–F3` COMPLETE**, pushed to `origin/main`). Binary provenance frozen across Wave F: `evo-workbench.jar` (`6013A2B1...`), Docker `evo-workbench-online:latest` (`08f940f8...`).
**Archive:** M-1..Batch 11 verbatim log (`516 KB`, `1,708` lines) in [current-state-history-2026-11.md](archive/current-state-history-2026-11.md).

## Active Dual-Track Snapshot (2026-12-02)

- **Wave F (`F1–F3` Complete, Committed & Pushed on `main` — [Big Update Plan](evo-big-update-plan-2026-12.md)):**
  - **`F1` Harness Fixes:** Patched `5` defects across `benchmarks/e0-publication-suite/` (`anti_overfitting_audit.py`, `env_provenance.py`, `run_online_microsecend_benchmark.py`, `run_comprehension_checklist_benchmark.py`, `run_phase5_statistical_ledger.py`); `52/52` Python suite PASS; `I5` audit **`0` leaks across `819` files** (`97+9` rules, `56` single-app GT terms).
  - **`F2` Empirical Measurements (`fff2cf8`):**
    - `17/17 microSecEnD` (Docker WSL2, `17/17` SHA-256 parity): `TOPOLOGY_FAST [dfd]` `2.46 s` Cold (`CONN uF1 = 0.9163`), `FULL [strict]` `22.29 s` Cold (`ENDP uF1 = 0.8449` / `mF1 = 0.8651`, ahead of `RAD 0.7895` & `code2DFD 0.6641`; `code2DFD` leads `COMP 0.9753`). Paired `conn_f1` Wilcoxon–Holm $p_{\text{adj}}=2.44\times 10^{-4}$, Cliff's $\delta = +0.9377$.
    - *Online Boutique* (`FULL strict`): **`0.9600` Comp / `0.9143` Conn (`16/16` recall)** (`SYNTAX_FAST` `n=5` `2.38 s`). *TeaStore* (`FULL`): **`48` EPs (`28+20`)**, `8+1` dedup (`queries/evidence` redacts `jaxrs`/`servlet` route metadata). *Zero-Touch Blind Holdout*: `sock-shop` (`0.6522` F1, `15/15` R), `robot-shop` (`0.7586` Comp / `0.8000` Conn).
    - `n=5` 3-Way (`100%` SHA-256): *PetClinic* `FAST` `2.87/0.78/1.23 s`, `FULL` `24.21/3.40/9.69 s`; *Shopizer* `FAST` `13.79 s` in-place / `20.96 s` 3-Way (`FULL` `360.75 s`); *ThingsBoard* (`1.95M` LOC, `-Xmx6g`): `SYNTAX_FAST` `194.51/24.23 s` (`0` OOM), `TOPOLOGY_FAST Warm` failed `ANALYSIS_FAILED`.
    - `T4` Spring Oracles: **`152/415` Boot 3.4 configs** (`494/494` exact, `0/0`), **`5,000/5,000` `#SAT`** (`2,622 ms`), Boot 3.5 COI **`27.91 ms`**. `JavaParser 3.28.2` vs `OpenRewrite 8.87.7` (`PetClinic 100%/97.73%/50.91%`, Generic `7/7` Config B). **`Multi-JDK 8/11/17/21` `4/4` PASS**, `verify-demo.py` (`jar` + `jar-online`) **`6/6` PASS** (`30` recipes, `MCP 28/8/3`).
  - **`F3` Publication Assets:** Regenerated `fig1–fig4` (`docs/assets/evo-report/`), updated [Phase 5 Ledger](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) and [Comparative Evaluation Report](evo-comparative-evaluation-report.md), exported `15`-page [PDF Report](evo-comparative-evaluation-report.pdf) (`0` contract/LaTeX leaks).
- **Waves A–E Committed (`1ca4a82`..`fff2cf8`, Pushed on `main`):** Web Workbench (`214.6 KB` gzip, Auth/PBKDF2/rate-limit, SQLite WAL `ConnectionCatalog`, `ComposeGraphIndex <50ms`), `EVOGBIN2` Merkle, `Projected #SAT`, `Fail-CLOSED` 4-Gate + `30` recipes, `MCP 2025-11-25` (`28/8/3`). `cli/target/evo.jar` frozen.

## SOTA Algorithmic Breakthroughs (`Đột phá 1–5`)

| Breakthrough | Landed Production Code & Mechanism | Verified Acceptance Evidence |
|---|---|---|
| **`Đột phá 1` (Projected `#SAT`)** | `SlicedDdnnfCompiler` (`withExogenousVariables`, `countProjectedModels`, `projectedExposureRatio` `#∃Y. Φ(E,Y)`) | `5,000/5,000` models exact (`2,622 ms`), exact Boot ratio |
| **`Đột phá 2` (Proxy SAT)** | `SpringProxyTrapDetector.detectVariabilityAware`, `RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP` | Disambiguates JDK vs CGLIB proxies |
| **`Đột phá 3` (2-Sided SpEL & Binary PB)** | `ConditionEvidenceLowering.parseSpelNumericThreshold` + `lowerSpelNumericThresholdBinaryWeightedToPb` | `>=90%` vs CNF + `Boot 3.5 COI 27.91 ms` |
| **`Đột phá 4` (Transitive Blast Radius)** | `FailCloseResilienceAnalyzer.analyzeTransitiveBlastRadius` (`TransitiveCascadeChain`, `ServiceBlastRadius`) | `4`-svc cascade (`depth=3`, `9x` storm) unit verified |
| **`Đột phá 5` (Hybrid OpenRewrite)** | `OpenRewriteCompoundRecipes.applyParameterizedHybrid` + `ClosedLoopRepairOrchestrator`; `strip_internal_evo_markers` | `AST Purity` + `Multi-JDK 4/4` (`baseFail=1->0`) PASS |

## REPOSITORY REALITY & EXACT NEXT TASK

- **Reactor (`8` modules, JDK `21`, Maven `3.9.16`):** `analyzer`, `analyzer-maven`, `analyzer-filesystem`, `analyzer-execution`, `analyzer-javaparser`, `analyzer-treesitter`, `backend` (`30` recipes, `MCP 28/8/3`, Vanilla Web UI), `cli` (frozen). Fast `T0–T4`: [docs/testing.md](testing.md).
- **Next Task & External-Only Gates:** Clean `main` synced with `origin/main`. External gates remain: (1) physical `Ubuntu 24.04 LTS` (`n >= 5`); (2) paid-LLM `45-Q`/`RepoProbe`/`SWE-Refactor 1,099`/`GitBug-Java`; (3) full `415`-cfg `Boot 3.4` + `Micans`/`MeCheck 70`/`ArchStudio`/`DeathStarBench`; (4) `U5.3` study (`n=12–20`), plus fixing `describeEvidence` `jaxrs`/`servlet` whitelist and `ThingsBoard TOPOLOGY_FAST Warm` in a future Java pass.
