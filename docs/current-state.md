# Current State

**Reconciled:** `2026-11-29` | **Baseline:** `main` **Toàn bộ `Phases 0–4` (`WP0.1–WP4.4`, `25/25` WPs) + 5 SOTA Algorithmic Breakthroughs (`Đột phá 1–5`) `CLOSED / COMPLETE`** (`140/140` 9-module Maven + `29/29` `T4` Oracles + `22/22` `analyzer-execution` Python + `47/47` `e0-publication-suite` Python + `49/49` Web UI Node + `6/6` `I5` `0` leaks + **4/4 Live Multi-JDK `8/11/17/21` Docker matrix** + live *Shopizer* / *PetClinic* `100%` SHA-256 parity).  
**Archive:** M-1..Batch 11 verbatim log (`516 KB`, `1,708` lines) in [current-state-history-2026-11.md](archive/current-state-history-2026-11.md).

## Active Dual-Track Snapshot (2026-11-29)

- **Track A — Product:** **CONFIRMED override (2026-11-27):** primary product is the **Online Web App Workbench** (`backend/src/main/resources/web/`, Streamable HTTP MCP `2025-11-25` **`28` tools / `8` `evo://` resources**, `403 FORBIDDEN_ORIGIN`, SKG-RTS Repair Studio **`22`** recipes; prior images `evo-workbench.jar` `73.96 MB`, `evo.jar` `75.11 MB`, Docker `evo-workbench-online:latest` `f0de059b1d1f`; [FSE 2027 Tool Demo](fse-2027-tool-demo/README.md) `verify-demo.py` synced to `28/8` + `paper/main.tex` & `references.bib`). [Full-pipeline demo](roadmap.md#full-pipeline-demo) preserved; `cli/target/evo.jar` frozen for new features.
- **Track B — CORE A*/Q1 Research:** 19-paper SOTA library ([docs/paper/README.md](paper/README.md), [catalog.json](paper/catalog.json)), [19-Paper Synthesis](research/sota-19-paper-deep-synthesis.md), [Comparative Report v7](evo-comparative-evaluation-report.md), [SuperPlan v2 Statistical Ledger](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md), [SuperPlan v2](evo-sota-superplan-v2.md) (**Phases 0–4 `25/25` WPs + `Đột phá 1–5` COMPLETE**).

## SOTA Algorithmic Breakthroughs (`Đột phá 1–5` — `2026-11-29`)

| Breakthrough | Landed Production Code & Mechanism | Verified Acceptance Evidence |
|---|---|---|
| **`Đột phá 1` (Projected `#SAT`)** | `SlicedDdnnfCompiler` (`withExogenousVariables`, `countProjectedModels`, `projectedExposureRatio` `#∃Y. Φ(E,Y)`) + `EncodedStarterSat.exogenousVariables()` | `SlicedDdnnfCompilerTest`: `0` endogenous inflation, exact `1/6` Boot ratio |
| **`Đột phá 2` (Proxy SAT)** | `SpringProxyTrapDetector.detectVariabilityAware` (`MUST_CGLIB`/`MUST_JDK_PROXY`/`MAY_BOTH_MODES`), `RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP` | `SpringAopMetadataExtractorTest`: disambiguates JDK vs CGLIB proxies |
| **`Đột phá 3` (2-Sided SpEL & Binary PB)** | `ConditionEvidenceLowering.parseSpelNumericThreshold` (2-sided normalization) + `lowerSpelNumericThresholdBinaryWeightedToPb` (`IntDomainBounds`) | `IncrementalCdclAndCoiSlicerTest`: `>=90%` vs CNF + exact OOB checks |
| **`Đột phá 4` (Transitive Blast Radius)** | `FailCloseResilienceAnalyzer.analyzeTransitiveBlastRadius` (`TransitiveCascadeChain`, `ServiceBlastRadius`, multiplicative retry storm) | `FailCloseResilienceAnalyzerTest`: 4-svc cascade (`depth=3`, `9x` storm) |
| **`Đột phá 5` (Hybrid OpenRewrite)** | `OpenRewriteCompoundRecipes.parseParameterDescriptor`/`applyParameterizedHybrid` + `ClosedLoopRepairOrchestrator.tryHybridParameterizedRecipe`; `strip_internal_evo_markers` | `AstRefactoringPurityVerifierTest` + `test_comprehension_checklist.py` |

## Phase 4 (`WP4.1–WP4.4`) & Phases 0–3 (`25/25` WPs `CLOSED / COMPLETE`)

- **Phase 4 (`2263fcb..fffbfc0`):** `WP4.1` `JavaMethodSlicer` (`missedTestRate == 0.0`); `WP4.2` `QmoodQualityModel` & `ClosedLoopRepairOrchestrator` (`APR 5x3`, `Ref <=12`, 4-Gate); `WP4.3` `AstRefactoringPurityVerifier` + `6` OpenRewrite recipes (`22` total) + `RefactoringExemplarStore`; `WP4.4` Java 8–21 `ClassDependencyCensus`, **4/4 Live Multi-JDK `8/11/17/21` Docker matrix PASS (`21.41–25.62 s`)**, JaCoCo (`UNKNOWN_UNTESTED`); `T4` (`29/29`), *Shopizer* `88.14/5.03 s` & *PetClinic* 3-Way (`100%` SHA-256).
- **Phases 0–3 (`bdc838d..47a16a8`):** `--mode=syntax-fast`, `InterfaceConsumerExpand`, `k=1` Ego, `GraphComposeQuery`, MCP `23/7`, `TacitMemoryStore`, `EVOGBIN2` (`45.27x`), PB-CDCL + d-DNNF (`542/542`), `PolyglotScopeGraphResolver`, `cdcl-2wl-1uip-v2`, *Cart* `3->1`, *TeaStore* `28->7`, `B1–B6` closed.

## SuperPlan v2 Statistical Ledger & Waves 1–6 (`U1.1–U6.1`, `2026-11-29`)

- **Statistical Evaluator (`§4.1`):** `stats_publication_evaluator.py` (`47/47` PASS); [Ledger](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) (`17/17` `microSecEnD`: `conn_f1` $p_{\text{adj}}=6.104\times10^{-5}$, $\delta=+0.9516$).
- **Waves 1–3 (`5ee4c2b..b844c32`):** `U1` (`171/171` `T3`, Projected `#SAT`, COI, Proxy, PB/RoundingSat, FailClose, Go/Cargo, Repair); `U2` (`107/107`+`24/24` `T3`, `33/33` Node, `SYNTAX_FAST`, lazy ASM/SQLite WAL, `SYNTHETIC_GENERATED_PASSIVE`); `U3` (`176/176` `T3`, `51/51` Node, `TacitMemoryStore`, `RuntimeDriftOverlay`, MCP `28/8`, `wave3-workbench`).
- **Wave 4 (`U4.1–U4.3`, `37/37` `T3`, `35/35` Node, `43` web assets, `0` `I5`):** `SarifExporter`, `GitHubWebhookHandler`/Automation (`<!-- evo-architecture-pr-gate -->`), GH Action/GHCR; MCP `2025-11-25` `28/8/3` (`prompts`, `resources/subscribe`, `/mcp` SSE, `.well-known/oauth-protected-resource`); `EVO_MAX_SSE_CLIENTS=64`, loopback Compose, `VIEWER`/RBAC, `OidcSsoConfig`, WAL reader pool, `esbuild` bundle.
- **Wave 5 (`U5.1–U5.3`, `50/50` `T3` `analyzer+backend`, `4/4` Python, `0` `I5`):**
  - `U5.1`: Spring 7 `SpringBeanRegistrarExtractor` (source + ASM9 in `BytecodeAutoConfigScanner`) + `JSpecifyNullSafetyAnalyzer` (Rule 7 in `MetadataConsistencyRulePack` & `SarifExporter`, `3/3` `Spring7BeanRegistrarAndJSpecifyTest`).
  - `U5.2`: `RandomizedProjectedModelCountingEquivalenceTest` (`5,000/5,000` seeded models + Projected DIMACS parity, `0` discrepancies, `878 ms`) + [Theorem 1 Formal Proof](research/OOPSLA-2027-Theorem1-Formal-Proof-And-Model-Checking.md).
  - `U5.3`: [Protocol](research/usability-study/PROTOCOL.md), [Tasks/Rubric](research/usability-study/TASKS_AND_RUBRIC.md), `analyze_usability_study.py` + `4/4` tests (`--dry-run-demo` stamped `DRY_RUN_PROTOCOL_VALIDATION`; human trials `n=12–20` await recruitment).
- **Wave 6 (`U6.1–U6.2` COMPLETE Local Scope):**
  - `U6.1`: FSE 2027 [main.tex](fse-2027-tool-demo/paper/main.tex) (`4+1` ACM `sigconf`) & `24`-ref [references.bib](fse-2027-tool-demo/paper/references.bib); `fixture-spring-demo/` (`OrderRoutingService`), walkthrough/artifact docs, `verify-demo.py` (`5/5` steps + `--mode jar-online` `403`, `3/3` tests).
  - `U6.2` ([Ledger](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md#5-post-wave-5-live-local-benchmark-campaign-u62-2026-11-29-n--5-windows-11-host)): `T4` Oracles & Theorem 1 **`54/54`** (`309` synthetic + `59` Boot 3.4 worlds, `falseMust=0`, `falseNever=0`, `5,000/5,000` equiv); `47/47` `e0-publication-suite`; `anti_overfitting_audit` **`803` files / `0` leaks**; live `n=5` (`SYNTAX_FAST`, `100%` SHA-256, Windows 11): *PetClinic* `933/555/915/950 ms`, *Shopizer* `8,460 ms` Cold (`10.4x` vs `88.14 s`), *Online Boutique* `1,581 ms` Cold.

## REPOSITORY REALITY & EXACT NEXT TASK

- **Reactor (`8` modules, JDK `21`, Maven `3.9.16`):** `analyzer`, `analyzer-maven`, `analyzer-filesystem`, `analyzer-execution`, `analyzer-javaparser`, `analyzer-treesitter` (`16` langs), `backend` (OpenRewrite `8.87.7`, MCP `2025-11-25` **`28/8/3`**, Vanilla Web UI `35/35` Node), `cli` (frozen). Fast `T0–T4`: [docs/testing.md](testing.md). Historical `G-1..G7/M8.4..M11` CLOSED ([ADR-011](decisions/ADR-011-full-pipeline-demo.md)).
- **Next Task:** **All `Waves 1–6` code & local executable tasks CLOSED.** External-only gates remaining: bare-metal Ubuntu 24.04 LTS (`n >= 5`) timing re-run, external benchmark corpora/LLM API runs (`EXP-2..7`), optional LaTeX PDF + screencast recording, and human `U5.3` recruitment (`n=12–20`).
