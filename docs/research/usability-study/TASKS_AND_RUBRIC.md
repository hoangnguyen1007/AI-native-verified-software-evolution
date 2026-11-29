# Usability Study Tasks, Objective Rubrics & Instruments (`U5.3`)

## 1. Benchmark Tasks (35 Minutes Maximum Each)

### Task A — Conditional Auto-Configuration Bean Shadowing & Property Conflict
**Scenario:** A multi-starter Spring Boot application fails intermittently in `staging` with `NoUniqueBeanDefinitionException` on `PaymentRouter` when `payments.v2.enabled=true` is combined with a legacy starter that relies on `@ConditionalOnMissingBean` and `@AutoConfigureAfter`. Under `dev` and `prod`, startup succeeds.
**Required Deliverables:**
1. Identify the **exact colliding `@Configuration` / `@Bean` pair** and ordering interaction (`AutoConfigureAfter` / condition order). (25 pts)
2. Specify the **minimal falsifying configuration assignment** (concrete properties + active profile combination where ambiguity occurs, and why `dev`/`prod` mask it). (25 pts)
3. Determine the truth status (`ALWAYS` / `CONDITIONAL` / `NEVER`) of downstream `CheckoutFacade` bean activation. (25 pts)
4. Propose a **minimal non-breaking fix** without altering unrelated profiles. (25 pts)

### Task B — Cross-Layer Blast Radius & JSpecify Null-Safety / Profile Migration
**Scenario:** An engineering team plans to deprecate legacy property `billing.legacy.mode` across two communicating Spring services (consumer Feign client + provider `@RestController` + `@NullMarked` package with `@Nullable @Bean` fallback under a non-`prod` profile).
**Required Deliverables:**
1. Enumerate **all affected beans/endpoints** under removing or flipping `billing.legacy.mode` across profiles. (25 pts)
2. Identify the **cross-service or cross-DI hazard** (Feign HTTP verb/path drift or `@Nullable @Bean` injected into `@NullMarked` required site) and exact triggering configuration witness. (25 pts)
3. Distinguish **guaranteed (`MUST`)** breakage from **conditional (`MAY`)** breakage. (25 pts)
4. Specify exact **guard/mitigation steps** keeping all non-target worlds invariant. (25 pts)

---

## 2. Objective Scoring Rubric (`0–100` Points per Task)

| Criterion | Full Credit (`25`) | Partial Credit (`10–20`) | Zero Credit (`0`) |
|---|---|---|---|
| **C1. Exact Root Component** | Exact class, method, and annotation/property identified | Correct class or family identified, missed second interacting bean | Wrong component or ungrounded guess |
| **C2. Minimal Witness** | Minimal satisfying + failing assignment of profiles & properties | Incomplete key list or redundant unrelated properties | Missing witness or factually invalid config |
| **C3. Modal Classification** | Correctly separates universal (`MUST`) from world-dependent (`MAY`) | Conflates `MAY` with `MUST` once with partial nuance | Treats one sampled runtime profile as universal truth |
| **C4. Safe Remediation** | Targeted fix with zero collateral regression on sibling profiles | Fixes symptom but introduces ambiguity in another profile | Fix breaks build or misses root cause |

**Timed-Out Rule:** Participants reaching `35.0` minutes stop cleanly; `completion_time_min = 35.0`, and partial rubric points earned up to that point are scored.

---

## 3. Standardized Instruments

### A. Brooke System Usability Scale (SUS — Administered for Evo Workbench)
Rate 1 (*Strongly Disagree*) to 5 (*Strongly Agree*):
1. I think that I would like to use Evo Workbench frequently for Spring diagnostics.
2. I found Evo Workbench unnecessarily complex. *(reverse)*
3. I thought Evo Workbench was easy to use.
4. I think that I would need the support of a technical person to be able to use Evo Workbench. *(reverse)*
5. I found the various functions in Evo Workbench (truth badges, witnesses, COI slices) well integrated.
6. I thought there was too much inconsistency in Evo Workbench. *(reverse)*
7. I would imagine that most Java/Spring developers would learn to use Evo Workbench very quickly.
8. I found Evo Workbench very cumbersome to use. *(reverse)*
9. I felt very confident using the diagnostic evidence presented by Evo Workbench.
10. I needed to learn a lot of things before I could get going with Evo Workbench. *(reverse)*

**Scoring Formula:**
$$\text{SUS} = 2.5 \times \left(\sum_{k \in \{1,3,5,7,9\}} (q_k - 1) + \sum_{k \in \{2,4,6,8,10\}} (5 - q_k)\right) \in [0, 100]$$

### B. Raw NASA-TLX Workload Index (Administered After Each Period, `0–100` Scale)
Each 0–100 slider (steps of 5): **Mental Demand**, **Physical Demand**, **Temporal Demand**, **Performance** *(0 = Perfect, 100 = Failure)*, **Effort**, **Frustration**. Raw TLX score = arithmetic mean of the 6 subscales.

---

## 4. Canonical Participant Data CSV Schema (`participants.csv`)

One row per **participant** (wide paired format validated strictly by `analyze_usability_study.py`):

```csv
participant_id,sequence,years_experience,baseline_task,evo_task,baseline_accuracy,evo_accuracy,baseline_time_min,evo_time_min,baseline_tlx_mental,baseline_tlx_physical,baseline_tlx_temporal,baseline_tlx_performance,baseline_tlx_effort,baseline_tlx_frustration,evo_tlx_mental,evo_tlx_physical,evo_tlx_temporal,evo_tlx_performance,evo_tlx_effort,evo_tlx_frustration,sus_q1,sus_q2,sus_q3,sus_q4,sus_q5,sus_q6,sus_q7,sus_q8,sus_q9,sus_q10
```

Validation rules enforced by `analyze_usability_study.py`:
- `sequence in {"AB", "BA"}`; balanced Latin square checks `baseline_task != evo_task` (`A` vs `B`).
- `accuracy in [0, 100]`; `time_min in (0, 35]`; TLX subscales in `[0, 100]`; SUS items integer `1..5`.
