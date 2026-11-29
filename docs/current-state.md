# Current State

**Reconciled:** `2026-11-29` | **Baseline:** `main` **Toàn bộ `Phases 0–4` (`WP0.1–WP4.4`, `25/25` WPs) + 5 SOTA Algorithmic Breakthroughs (`Đột phá 1–5`) `CLOSED / COMPLETE`** (`140/140` 9-module Maven + `29/29` `T4` Oracles + `22/22` `analyzer-execution` Python + `47/47` `e0-publication-suite` Python + `49/49` Web UI Node + `6/6` `I5` `0` leaks + **4/4 Live Multi-JDK `8/11/17/21` Docker matrix** + live *Shopizer* / *PetClinic* `100%` SHA-256 parity).  
**Archive:** M-1..Batch 11 verbatim log (`516 KB`, `1,708` lines) in [current-state-history-2026-11.md](archive/current-state-history-2026-11.md).

## Active Dual-Track Snapshot (2026-11-29)

- **Track A — Product:** **CONFIRMED override (2026-11-27):** primary product is the **Online Web App Workbench** (`backend/src/main/resources/web/`, Streamable HTTP MCP `2025-11-25` **`23` tools / `7` `evo://` resources**, `403 FORBIDDEN_ORIGIN`, SKG-RTS Repair Studio **`22`** recipes; rebuilt `evo-workbench.jar` `73.96 MB`, `evo.jar` `75.11 MB`, `evo-workbench-online:latest` `f0de059b1d1f`; [FSE 2027 Tool Demo](fse-2027-tool-demo/README.md) `verify-demo.py` PASS + `paper/main.tex` & `references.bib` polished). [Full-pipeline demo](roadmap.md#full-pipeline-demo) preserved; `cli/target/evo.jar` frozen for new features.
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

- **Phase 4 (`2263fcb..fffbfc0`):** `WP4.1` `JavaMethodSlicer.sliceFailingTest` (SDG + `CollectionContainerSummary` + AST Skeleton + `AffectedTestSelector` `missedTestRate == 0.0`); `WP4.2` `QmoodQualityModel` (`Understandability >= -2.0%` + SCC) & `ClosedLoopRepairOrchestrator` (`APR 5x3`, `Ref <=12`, Oscillation Guard, 4-Gate); `WP4.3` Dual-Gate `AstRefactoringPurityVerifier` (`100%` hollow-stub catch) + `6` OpenRewrite compound recipes (`22` total) + quarantined `RefactoringExemplarStore`; `WP4.4` Java 8–21 `ClassDependencyCensus`, **4/4 Live Multi-JDK `8/11/17/21` Docker matrix PASS (`21.41–25.62 s`)**, `--m2-readonly-mount`, XXE-hardened JaCoCo (`UNKNOWN_UNTESTED`), 3-Layer Certification; `T4` Oracles (`29/29`, `309` worlds, `0` false MUST/NEVER), *Shopizer* `88.14/5.03 s` & *PetClinic* 3-Way (`100%` SHA-256).
- **Phase 3 (`47a16a8`, `180/180` Maven + `42/42` Python):** `--mode=syntax-fast`, `InterfaceConsumerExpand`, `k=1` Ego, `GraphComposeQuery`, MCP #23/`evo://` #7, `TacitMemoryStore`, `PreEditConfigGate`, `EVOGBIN2` (`45.27x` vs JSON).
- **Phase 2 (`ae6a474`, `164/164` Maven + `37/37` Python):** XML/`getBean()`/`@Aspect`, `MetadataConsistencyRulePack` + `ClasspathTypeLookup`, PB-CDCL + pure-Java d-DNNF (`542/542`, `376.4 ms`, Thm-1 `1,000/1,000`), SALT `88.80%` compression.
- **Phase 1 (`3daf3e7`, `169/169` Maven + `25/25` Python):** AMQP + `k=2` + Gateway DSL + blind `Micans`/`DeathStarBench` manifests, `FailCloseResilienceAnalyzer`, 3-tier concordance, Leiden + SemRef, `PolyglotScopeGraphResolver`.
- **Phase 0 (`bdc838d`, `217/217` Maven):** `cdcl-2wl-1uip-v2`, `ConeOfInfluenceSlicer`, `E5-v3`, chunked *Shopizer*, `cartservice 3->1`, `TeaStore 28->7`, EMSE Raw/Collapsed GT (`B1–B6` closed).

## SuperPlan v2 Phần 4–5 — Statistical Engine & Campaign Ledger (`EXP-1..7`, `AB-01..10`, `M1..M4`)

- **CORE A\*/Q1 Statistical Evaluator (`§4.1`):** `benchmarks/e0-publication-suite/stats_publication_evaluator.py` (`47/47` suite tests PASS: Wilcoxon exact DP + tie-corrected, Holm–Bonferroni, Cliff's $\delta$ SSAR bands, SemRef `RDP`, Spearman $\rho$, Judge `StdDev`/`Range`).
- **Real-Artifact Paired Audit & Closed-Denominator Ledger:** [Phase5-Statistical-Evaluation-And-Campaign-Ledger.md](research/Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) (`17/17` `microSecEnD` `dfd-export` vs `strict`: `conn_f1` Holm $p_{\text{adj}} = 6.104 \times 10^{-5}$, Cliff's $\delta = +0.9516$ `large`; `comp_f1` $p_{\text{adj}} = 0.004969$, $\delta = +0.4533$ `medium`; `17/17` SHA-256 parity).

## Wave 1 Soundness Hardening (`U1.1–U1.6`, P0 — `2026-11-29`)

[Upgrade Proposal](research/2026-11-29-Evo-Final-Deep-Research-And-Comprehensive-Upgrade-Proposal.md) (`171/171` `T3`: `analyzer` `109/109`, `analyzer-javaparser` `4/4`, `analyzer-treesitter` `11/11`, `backend` `47/47`; `cli` `test-compile` PASS; `0` `I5` leaks):

- **`U1.1–U1.2`:** `SlicedDdnnfCompiler` ordered-projection check/auto-recompile, projected sampling, `long[]` overflow-safe PB; `BytecodeAutoConfigScanner` & `ConeOfInfluenceSlicer` generic wrapper unwrapping + header supertype/annotation closure.
- **`U1.3–U1.4`:** `SpringProxyTrapDetector` SAT `inferProxyModeTruth` (`ConfigDataIngestion.Result` wired in `SourceToSpringPlan`/`UniversalIngestionPipeline`), strict DI filter, overload-safe methods; `ConditionEvidenceLowering` 30-bit GCD PB + recursive SpEL/`Duration` + `PbLoweringContext`; `IncrementalCdclReasoner` level-aware `explainPbReason` & RoundingSat cutting-planes.
- **`U1.5–U1.6`:** `FailCloseResilienceAnalyzer` `MISSING_CALLER_ERROR_SUMMARY`, target-checked `SummaryLookup`, 4-arg `CascadeCertainty`; `DeclarativeTopologyProjection` tokenized brokers + `selectStreamConsumerBroker`; `PolyglotScopeGraphResolver` Go `replace`/Cargo workspace inheritance; `ClosedLoopRepairOrchestrator` fail-closed 4-gate + APR loop + LCS diff; `OpenRewriteCompoundRecipes` AST/LPP/`throws`/overload guard; `AstRefactoringPurityVerifier` semantic-inertness hollow-stub + type-scoped/header/init checks.

## REPOSITORY REALITY & EXACT NEXT TASK

- **Reactor (`8` modules, JDK `21`, Maven `3.9.16`):** `analyzer`, `analyzer-maven`, `analyzer-filesystem`, `analyzer-execution`, `analyzer-javaparser`, `analyzer-treesitter` (`16` langs), `backend` (OpenRewrite `8.87.7`, MCP `2025-11-25` **`23/7`**, Vanilla Web UI `49/49` Node), `cli` (frozen). Fast `T0–T4`: [docs/testing.md](testing.md). Historical `G-1..G7/M8.4..M11` CLOSED ([ADR-011](decisions/ADR-011-full-pipeline-demo.md)).
- **Next Task:** Wave 2 (`U2.1–U2.7` from [2026-11-29 Upgrade Proposal](research/2026-11-29-Evo-Final-Deep-Research-And-Comprehensive-Upgrade-Proposal.md)) or full `T4` publication validation (`EXP-1..7`).
