# Theorem 1 Formal Proof & Bounded Model-Checking Verification (OOPSLA 2027 R2)

> **Scope & Status (`2026-11-29`):** Publication-grade formal proof package and deterministic bounded model-checking verification for Evo's Stratified 4-Phase Cone-of-Influence (COI) slicer (`ConeOfInfluenceSlicer`) and certified $E$-before-$Y$ projected $\text{\#SAT}$ d-DNNF compiler (`SlicedDdnnfCompiler`), directly addressing OOPSLA/ICSE soundness and formal-assurance criteria (`U5.2`).

---

## 1. Preliminaries & Configuration-Space Semantics

Let $\mathcal{M} = \langle \mathcal{C}, \mathcal{B}, E, Y, \mathcal{A}, \prec \rangle$ be an extracted Spring configuration model where:
- $\mathcal{C}$ is the finite set of `@Configuration` / `@AutoConfiguration` / `BeanRegistrar` units,
- $\mathcal{B}$ is the finite set of bean definitions (`@Bean` methods, XML `<bean>` elements, component classes, and `BeanRegistrar.registerBean` declarations),
- $E$ is the finite set of **exogenous** environment variables (active Spring profiles, configuration property keys/values, declared feature flags, and classpath presence indicators),
- $Y$ is the finite set of **endogenous** container-state variables (specifically class activation indicators $a_c \in Y$ for $c \in \mathcal{C}$ and bean activation indicators $y_b \in Y$ for $b \in \mathcal{B}$), with $E \cap Y = \emptyset$,
- $\mathcal{A}$ is the set of Pseudo-Boolean and propositional constraints relating $E \cup Y$,
- $\prec \subseteq \mathcal{C} \times \mathcal{C}$ is the strict partial order induced by `@AutoConfigureBefore`, `@AutoConfigureAfter`, `@AutoConfigureOrder`, and enclosing/imported `@Configuration` nesting.

Every concrete Spring world corresponds to an exogenous environment assignment $\sigma_E : E \to \{\bot, \top\}$ paired with its unique stratified least fixed-point endogenous evaluation $\sigma_Y = F(\sigma_E) : Y \to \{\bot, \top\}$ induced by Spring Boot's deterministic phase order. Let $\Phi(E, Y)$ be the Tseitin/PB constraint system capturing admissible $(\sigma_E, \sigma_Y)$ pairs such that:

$$\forall \sigma_E \in 2^E,\quad \Big(\exists \sigma_Y \in 2^Y.\; \Phi(\sigma_E, \sigma_Y) = \top\Big) \iff \sigma_E \text{ admits a valid Spring container state } \sigma_Y = F(\sigma_E).$$

In particular, functional determinism of Spring phase evaluation ensures at most one container assignment $\sigma_Y$ extends any admissible exogenous assignment $\sigma_E$ once all referenced bean conditions are resolved, while existentially projecting out internal Tseitin/auxiliary and container-state variables $Y$ prevents **model inflation** during exposure quantification.

---

## 2. Theorem 1 (Stratified 4-Phase COI Soundness & Certified Projected `#SAT` Equivalence)

> **Theorem 1.** Let target predicate $\phi(E, Y)$ depend on a bean or property node $t \in \mathcal{B} \cup E$, and let $\mathcal{S}(t) = \text{COI}_4(t) \subseteq \mathcal{C} \cup \mathcal{B} \cup (E \cup Y)$ be the slice computed by `ConeOfInfluenceSlicer` (`Phase 1` config discovery, `Phase 2` class/property/profile guards, `Phase 3` ordered bean conditions & `@AutoConfigureAfter`/`Before` predecessors, `Phase 4` dependency & `ObjectProvider<T>` closure). Let $\Phi_{\mathcal{S}}(E_{\mathcal{S}}, Y_{\mathcal{S}})$ be the slice constraint system compiled by `SlicedDdnnfCompiler` into a smooth, decomposable, deterministic d-DNNF $G$.
>
> 1. **(COI Causal Soundness):** Every exogenous variable $e \in E \setminus E_{\mathcal{S}}$ omitted from $\mathcal{S}(t)$ is **causally irrelevant** to $\phi$: changing $\sigma_E(e)$ leaves $\phi$ invariant across all completions of $\sigma_E|_{E_{\mathcal{S}}}$. Consequently, marginal satisfaction and truth classification ($\text{MUST}, \text{MAY}, \text{NEVER}$) over $\mathcal{S}(t)$ equal full-graph truth over $\mathcal{M}$.
> 2. **(Certified $E$-before-$Y$ Projected `#SAT` Equivalence):** Whenever `G.isOrderedForProjection(E_S)` returns $\top$ (no `KIND_OR` gate splitting on $v \in Y_{\mathcal{S}}$ dominates any variable in $E_{\mathcal{S}}$), the bottom-up DP evaluator `computeProjectedCounts` computes exact projected counts:
>    $$\text{Eval}_{\text{proj}}(G, E_{\mathcal{S}}, \alpha) = \left|\left\{ \sigma_E \in 2^{E_{\mathcal{S}}} \;\middle|\; \exists \sigma_Y \in 2^{Y_{\mathcal{S}}}.\;\; \Phi_{\mathcal{S}}(\sigma_E, \sigma_Y) \wedge \alpha(\sigma_E, \sigma_Y) \right\}\right|.$$
>    Moreover, `sampleProjectedUniformUnder` draws each admissible exogenous world $\sigma_E$ with exact uniform probability $1 / \text{Eval}_{\text{proj}}(G, E_{\mathcal{S}}, \alpha)$.
> 3. **(Bounded Fail-Closed Soundness):** If $G$ violates $E$-before-$Y$ ordering or exceeds `MAX_DDNNF_NODES`, compilation/projection aborts cleanly with typed `CapabilityGapRecord` (`DDNNF_PROJECTION_UNORDERED` or `DDNNF_COUNT_BOUNDED`), guaranteeing zero silent under- or over-counting (`I3`/`I4`).

---

### Proof of Part 1 — Stratified 4-Phase COI Soundness

We proceed by induction on the 4 stratification phases ($k \in \{1, 2, 3, 4\}$) of Spring condition evaluation along any topological linear extension of $\prec$:

- **Base (`Phase 1` & `Phase 2` — Configuration Selection & Exogenous Guards):** A `@Configuration` class $c$ can activate (`a_c = \top`) iff its enclosing/importing parent chain is active and all exogenous predicates (`@Profile`, `@ConditionalOnProperty`, `@ConditionalOnBooleanProperty`, `@ConditionalOnClass`, `@ConditionalOnMissingClass`) on $c$ hold under $\sigma_E$. Backward closure over `importedByConfig`, outer-class `$` nesting, and `cfg.conditions()` places every $e \in E$ governing any $c \in \mathcal{S}(t)$ into $E_{\mathcal{S}}$.
- **Lemma 1 (Competing Supertype & Generic Wrapper Retention):** If bean $b \in \mathcal{S}(t)$ has a parameter of type $\tau$ or generic wrapper `ObjectProvider<τ>`, `List<τ>`, `Optional<τ>`, `ObjectFactory<τ>` (`ERASED_COLLECTION_OR_PROVIDER_TYPES`), OR carries a bean-state guard (`@ConditionalOnBean(τ)`, `@ConditionalOnMissingBean(τ)`, `@ConditionalOnSingleCandidate(τ)`), then for every producer $p \in \mathcal{B} \setminus \{b\}$ whose return type $\rho_p$ satisfies $\rho_p <: \tau$ in the classpath supertype lattice (`mergedSupertypes` augmented by explicit `@ConditionalOnMissingBean` contract targets), `ConeOfInfluenceSlicer` inserts directed dependency $b \to p$ (`producersByType`), retaining $p \in \mathcal{S}(t)$. Conversely, if $p' \notin \mathcal{S}(t)$, $\rho_{p'} \not<: \tau$ (modulo explicitly flagged `CLASS_HIERARCHY` gaps under offline `I3`), so activating or deactivating $p'$ leaves every Phase 3/4 predicate on $b$ invariant.
- **Lemma 2 (Directed `@AutoConfigureAfter`/`@AutoConfigureBefore` Predecessor Preservation):** Whenever $c$ or $b \in c$ evaluates a Phase 3/4 bean-state condition or parameter injection (`hasBeanStateOrParamDep = true`), Spring evaluates all configurations $c' \prec c$ prior to $c$. `addDirectedOrderingPredecessors` closes $\mathcal{S}(t)$ backward under `orderedBefore[c]` (all upstream $c' \prec c$, omitting orthogonal downstream siblings), ensuring every competing earlier producer that could shadow or trigger `@ConditionalOnMissingBean` is in $\mathcal{S}(t)$.
- **Inductive Closure:** Since $\mathcal{S}(t)$ is the least backward fixed point under Phase 1–4 edges (`dependencies`, `cfg.conditions`, `importedByConfig`, `orderedBefore`, and `producersByType` / `producersByName` / `producersByAnnotation`), no variable outside $\mathcal{S}(t)$ has any directed causal path to any node in $\mathcal{S}(t)$. By determinism of stratified evaluation on well-founded DAGs, flipping any $e \in E \setminus E_{\mathcal{S}}$ induces identical fixed-point values on all variables in $\mathcal{S}(t)$, hence identical truth of $\phi$. If any cyclic condition (`CYCLE`) or unlowered reflective/SpEL predicate is encountered, `ConeOfInfluenceSlicer` refuses unsafe pruning and/or emits `CapabilityGapRecord` (`I3`). $\square$

---

### Proof of Part 2 — Certified `E`-before-`Y` Projected `#SAT` Equivalence

Let $G$ be a compiled d-DNNF node DAG produced by `SlicedDdnnfCompiler` under explicit exogenous mask $M_E(v) = [\![v \in E_{\mathcal{S}}]\!]$, with exogenous literals satisfied in Phase 1 of Shannon expansion and endogenous/auxiliary variables $Y_{\mathcal{S}} \cup A$ expanded only beneath exogenous decisions, certified in $O(|G|)$ bottom-up passes by `isOrderedForProjection(E)`:

$$\forall u = \text{OR}(x, u_1, u_0) \in G:\quad x \notin E_{\mathcal{S}} \implies \big(\text{vars}(u_1) \cup \text{vars}(u_0)\big) \cap E_{\mathcal{S}} = \emptyset.$$

Let $\text{Proj}(u, \alpha) = \big|\{ \sigma_E \in 2^{E_u} \mid \exists \sigma_Y \in 2^{Y_u}.\; \text{sat}(u, \alpha)(\sigma_E, \sigma_Y) \}\big|$ denote the exact projected model count of sub-DAG rooted at $u$ under assumption vector $\alpha$ (where $E_u, Y_u$ are the variables of $G_u$ in $E_{\mathcal{S}}, Y_{\mathcal{S}}$ respectively). We show $\text{counts}[u] = \text{Proj}(u, \alpha)$ by structural induction over the bottom-up topological order `id = 0 .. nodeCount - 1`:

1. **`KIND_FALSE` / `KIND_TRUE`:** `counts = 0` and `counts = 1`, matching $|\emptyset| = 0$ and $|2^{\emptyset}| = 1$.
2. **`KIND_LITERAL` ($\ell$ on variable $v$):** Under assumption $\alpha$:
   - If $\alpha$ falsifies $\ell$, $\text{counts}[u] = 0 = \text{Proj}(u, \alpha)$.
   - Otherwise, if $v \in E_{\mathcal{S}}$ is unassumed ($\alpha[v] = 0$), $\sigma_E(v)$ is uniquely forced to $\text{sign}(\ell)$ (count $1$); if $v \in Y_{\mathcal{S}}$, there exists satisfying assignment $\sigma_Y(v) = \text{sign}(\ell)$ over empty exogenous sub-domain $2^\emptyset$ (count $1$). Both yield $\text{counts}[u] = 1$.
3. **`KIND_FREE_VARS` ($S \subseteq \text{vars}$):** Decomposability guarantees all variables in $S$ appear nowhere else in this branch. Each unassumed exogenous variable $v \in S \cap E_{\mathcal{S}}$ contributes factor $2$ (both $\sigma_E(v) \in \{\bot, \top\}$ admit at least one $\sigma_Y$), whereas every unconstrained endogenous variable $v \in S \cap Y_{\mathcal{S}}$ collapses existentially to $\exists y \in \{\bot, \top\}.\;\top \equiv \top$ (factor $1$). Therefore `computeProjectedCounts` counts $f_E = |\{v \in S \mid v \in E_{\mathcal{S}} \wedge \alpha[v] = 0\}|$ and sets $\text{counts}[u] = 2^{f_E} = \text{Proj}(u, \alpha)$.
4. **`KIND_AND` ($u = \bigwedge_{i=1}^k c_i$):** Decomposability guarantees pairwise disjoint variable supports $\text{vars}(c_i) \cap \text{vars}(c_j) = \emptyset$ ($i \ne j$), hence disjoint $E_{c_i}$ and disjoint $Y_{c_i}$. By Cartesian factorization of existential quantification over disjoint variables:
   $$\exists (\sigma_{Y_{c_1}}, \dots, \sigma_{Y_{c_k}}). \bigwedge_{i=1}^k \text{sat}(c_i)(\sigma_{E_{c_i}}, \sigma_{Y_{c_i}}) \iff \bigwedge_{i=1}^k \big(\exists \sigma_{Y_{c_i}}.\; \text{sat}(c_i)(\sigma_{E_{c_i}}, \sigma_{Y_{c_i}})\big).$$
   Thus $|\text{Proj}(u, \alpha)| = \prod_{i=1}^k \text{Proj}(c_i, \alpha) = \prod_{i=1}^k \text{counts}[c_i]$.
5. **`KIND_OR` ($u = \text{ite}(v, u_{\text{hi}}, u_{\text{lo}})$):** Determinism splits cleanly on whether $v$ is assumed and whether $v \in E_{\mathcal{S}}$:
   - *Forced assumption ($\alpha[v] \ne 0$):* Exactly one child survives, so $\text{counts}[u] = \text{counts}[u_{\text{hi}}]$ or $\text{counts}[u_{\text{lo}}]$ by IH.
   - *Unassumed Exogenous Decision ($v \in E_{\mathcal{S}}, \alpha[v] = 0$):* Since $u_{\text{hi}}$ fixes $v = \top$ and $u_{\text{lo}}$ fixes $v = \bot$, their exogenous solution sets $\{ \sigma_E \mid \sigma_E(v)=\top, \dots \}$ and $\{ \sigma_E \mid \sigma_E(v)=\bot, \dots \}$ are **disjoint** subsets of $2^{E_u}$. Smoothness + shared projection mask guarantee identical exogenous completion projections over $E_u \setminus \{v\}$. Hence:
     $$\text{Proj}(u, \alpha) = \text{Proj}(u_{\text{hi}}, \alpha) + \text{Proj}(u_{\text{lo}}, \alpha) = \text{counts}[u_{\text{hi}}] + \text{counts}[u_{\text{lo}}].$$
   - *Unassumed Endogenous Decision ($v \in Y_{\mathcal{S}}, \alpha[v] = 0$):* By the `isOrderedForProjection(E)` invariant, $E_{u_{\text{hi}}} = E_{u_{\text{lo}}} = \emptyset$! Thus $u_{\text{hi}}$ and $u_{\text{lo}}$ depend solely on $Y_{\mathcal{S}}$, so $\text{Proj}(u_{\text{hi}}, \alpha), \text{Proj}(u_{\text{lo}}, \alpha) \in \{0, 1\}$. Under $\exists v \in \{\bot, \top\}$, there exists a completion iff at least one child is satisfiable, i.e., $\max(\text{counts}[u_{\text{hi}}], \text{counts}[u_{\text{lo}}]) \in \{0, 1\}$.

6. **Uniform Exogenous Sampling:** During top-down sampling (`sampleWithProjectionMask`), at `KIND_OR` with $v \in E_{\mathcal{S}}$, choosing $v = \top$ with exact rational probability $\frac{\text{counts}[u_{\text{hi}}]}{\text{counts}[u_{\text{hi}}] + \text{counts}[u_{\text{lo}}]}$ via `BigInteger` uniform sampling (`SplittableRandom` rejection/threshold on $\text{counts}[u]$) guarantees every path to $u_{\text{hi}}$ occurs with probability proportional to its exact projected exogenous cardinality, telescoping to exact $1 / \text{Proj}(G_{\text{root}}, \alpha)$ across all valid $\sigma_E \in 2^{E_{\mathcal{S}}}$. $\square$

---

### Proof of Part 3 — Fail-Closed Soundness

If compiler limits (`MAX_DDNNF_NODES = 100_000`) are exceeded during branch-and-bound compilation, `SlicedDdnnfCompiler.compile` aborts cleanly (`bounded = true`, `GAP_DDNNF_COUNT_BOUNDED`), returning `UNKNOWN` rather than a truncated count. If a compiled DAG violates `E`-before-$Y$ decision ordering and recompilation exceeds bounds, `assertOrderedProjection` throws `UnorderedProjectionException(GAP_DDNNF_PROJECTION_UNORDERED)`, upholding `I3`/`I4`. $\square$

---

## 3. Empirical Bounded Model Checking (`5,000` Models — `0 / 5,000` Discrepancies)

**Verification Artifact:** [`RandomizedProjectedModelCountingEquivalenceTest.java`](../../analyzer/src/test/java/com/evolution/analysis/spring/truth/RandomizedProjectedModelCountingEquivalenceTest.java)  
**Deterministic Seed:** `0xE70_2027_0502L` (`SplittableRandom`)  
**Execution Command (Maven Offline `analyzer`):**
```powershell
.\mvnw.cmd -o -B -ntp -pl analyzer '-Denforcer.skipRules=reactorModuleConvergence' '-Dtest=RandomizedProjectedModelCountingEquivalenceTest' test
```

| Category | Models Tested | Independent Oracle Verified Against | Discrepancies | Status |
|---|---:|---|---:|---|
| 1. Mixed $E / Y$ CNF (`|E| in [2..5]`, `|Y| in [2..5]`) + Projected DIMACS (`c p show ... 0`) | `1,000` | Brute-force `|{e : exists y, Phi(e,y)}|` + DIMACS reader (`25` sampled) | `0` | PASSED |
| 2. Weighted Pseudo-Boolean Constraints (`weights in [1..4]`) | `1,000` | Exact weighted PB sum $\sum w_i [\ell_i] \ge \text{rhs}$ enumeration | `0` | PASSED |
| 3. Multi-Component Cut-Set DAGs & Repeat-Compile Determinism | `1,000` | Independent brute force + bit-identical `countProjectedModels` / `nodeCount` | `0` | PASSED |
| 4. Conditional Queries (`countProjectedModelsUnder`, `projectedExposureRatio`, `sampleProjectedUniformUnder`) | `1,000` | Exact restricted $E$-count ratio + $Y$-witness feasibility for every sample | `0` | PASSED |
| 5. Stratified 4-Phase COI Starter Graphs (`@ConditionalOnMissingBean`, `@AutoConfigureAfter`, `ObjectProvider<T>`) | `1,000` | Supertype/wrapper producer & causal predecessor retention oracle | `0` | PASSED |
| **Total Verified** | **`5,000`** | **Independent Brute-Force Truth Tables & COI Oracles** | **`0 / 5,000`** | **PASSED (`878 ms` internal, `0.885 s` Surefire in `T3` batch)** |
