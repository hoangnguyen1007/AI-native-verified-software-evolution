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

## SuperPlan v2 Statistical Ledger & Waves 1–3 (`U1.1–U3.2`, P0 — `2026-11-29`)

- **Statistical Evaluator (`§4.1`):** `stats_publication_evaluator.py` (`47/47` PASS: Wilcoxon, Holm–Bonferroni, Cliff's $\delta$); [Ledger](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) (`17/17` `microSecEnD`: `conn_f1` $p_{\text{adj}}=6.104\times10^{-5}$, $\delta=+0.9516$; `17/17` SHA-256).
- **Wave 1 (`5ee4c2b`, `U1.1–U1.6`, `171/171` `T3`, `0` `I5`):** Projected `#SAT` (`SlicedDdnnfCompiler`); `BytecodeAutoConfigScanner` & `ConeOfInfluenceSlicer`; `SpringProxyTrapDetector` & `ConfigDataIngestion`; 30-bit GCD PB + RoundingSat (`IncrementalCdclReasoner`); `FailCloseResilienceAnalyzer` & `DeclarativeTopologyProjection`; Go/Cargo workspaces; `ClosedLoopRepairOrchestrator` & `AstRefactoringPurityVerifier`.
- **Wave 2 (`c24b6fd`, `U2.1–U2.3`, `107/107` + `24/24` `T3`, `33/33` Node, `0` `I5`):** `SYNTAX_FAST` & `TOPOLOGY_FAST`; stat-verified JDK/platform caches, lazy ASM bytecode stubs, `KindIndexedTreeMap`, SQLite WAL/batch indexing (`CapturedSearchIndex`/`SqliteEvolutionIndex`); `TrustTier.SYNTHETIC_GENERATED_PASSIVE` + `PassiveGeneratedStubSynthesizer` (Lombok/MapStruct/Proto/OpenAPI).
- **Wave 3 (`U3.1–U3.2` — Working Tree Verified, `176/176` `T3`, `51/51` Node `T1`, `0` `I5`):**
  - `U3.1`: Persistent `TacitMemoryStore` (`${EVO_STATE_DIR}/tacit-memory.db`) + `GET/POST/DELETE /tacit-memory`; `RuntimeDriftOverlayExtractor` (OTel, Actuator JSON, Prometheus text, Ripple CSV) + REST ingest; `CanonicalGraphBuilder` `SPRING_PROXY_TRAP` persistence & `GraphProjectionStore.valuesByKind` fix; `Wave3QueryHelpers` + REST & MCP **`28` tools / `8` `evo://` resources** (`spring_truth_regions`, `spring_proxy_traps`, `fail_close_cascade`, `pre_edit_config_gate`, `runtime_drift_diff`, `evo://tacit-memory`); `RepairVerificationReport`/`RepairJobStore` `qmoodDelta`/`astPurity`/`fourGateEvaluation`/OpenRewrite provenance; `openapi.yaml`, `verify-demo.py`, `docs/mcp-quickstart.md`, `web/model.js` synced.
  - `U3.2`: Pure Vanilla Web UI (`wave3-workbench.{js,css}`, `app.js`, `graph-canvas.js`, `repair-studio.js`, `evolution.{html,js}`, `index.html`): Projected `#SAT` exposure heatmap & Proxy Trap inspector, Fail-Close cascade + Runtime Drift Cytoscape overlay, 4-Gate + `PreEditConfigGate` widget in Repair Studio, top-level `Evolution Diff` & `Cross-Service Bridges` tabs + offline SVG trend chart, interactive `GraphComposeQuery` builder & quarantined `TacitMemoryStore` manager.

## REPOSITORY REALITY & EXACT NEXT TASK

- **Reactor (`8` modules, JDK `21`, Maven `3.9.16`):** `analyzer`, `analyzer-maven`, `analyzer-filesystem`, `analyzer-execution`, `analyzer-javaparser`, `analyzer-treesitter` (`16` langs), `backend` (OpenRewrite `8.87.7`, MCP `2025-11-25` **`28/8`**, Vanilla Web UI `51/51` Node), `cli` (frozen). Fast `T0–T4`: [docs/testing.md](testing.md). Historical `G-1..G7/M8.4..M11` CLOSED ([ADR-011](decisions/ADR-011-full-pipeline-demo.md)).
- **Next Task:** Rebuild Docker/boot JARs (`evo-workbench.jar`, `evo-workbench-online:latest`) if packaging release artifacts, or authorize commit & push (`c24b6fd..Wave 3`) + proceed to **Wave 4** from [2026-11-29 Upgrade Proposal](research/2026-11-29-Evo-Final-Deep-Research-And-Comprehensive-Upgrade-Proposal.md).
