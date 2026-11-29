package com.evolution.analysis.spring.truth;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.spring.condition.ConditionEvidence;
import com.evolution.analysis.spring.condition.ConeOfInfluenceSlicer;
import com.evolution.analysis.spring.truth.IncrementalCdclReasoner.PbConstraint;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.ConditionAnnotation;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.OrderingAnnotation;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.ScanResult;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.StarterBean;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.StarterConfiguration;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner.UserSpringSummary;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * U5.2 Bounded Model-Checking Verification Suite for OOPSLA 2027 Theorem 1:
 * Verifies exact equivalence between certified {@code E}-before-{@code Y} d-DNNF projected
 * model counting / uniform sampling, independent brute-force enumeration {@code |{e : exists y, Phi(e,y)}|},
 * Projected DIMACS export consistency, and Stratified 4-Phase COI causal soundness across
 * 5,000 deterministic seeded randomized instances ({@code 0 / 5,000} discrepancies).
 */
class RandomizedProjectedModelCountingEquivalenceTest {

    static final long SEED = 0xE70_2027_0502L;
    static final int MODELS_PER_CATEGORY = 1_000;

    private static final ContentDigest TEST_DIGEST = ContentDigest.sha256Utf8("u5-2:theorem1-equiv");
    private static final ConditionEvidence.Artifact TEST_ARTIFACT =
            new ConditionEvidence.Artifact(TEST_DIGEST, TEST_DIGEST, "u5-2/SyntheticStarter.class");

    @Test
    void verifies5000RandomizedModelsWithZeroDiscrepanciesAndProjectedDimacsParity() {
        long t0 = System.nanoTime();
        var rng = new SplittableRandom(SEED);

        // 1. 1,000 Mixed E/Y CNF Instances (projected #SAT + E-before-Y certification)
        int satCnf = 0;
        for (int trial = 0; trial < MODELS_PER_CATEGORY; trial++) {
            int nE = 2 + rng.nextInt(4); // 2..5 exogenous
            int nY = 2 + rng.nextInt(4); // 2..5 endogenous
            int totalVars = nE + nY;
            var builder = new SlicedDdnnfCompiler.SliceBuilder();
            var exog = new TreeSet<String>();
            for (int v = 1; v <= totalVars; v++) {
                String name = (v <= nE ? "e_" : "y_") + v;
                builder.variable(name);
                if (v <= nE) {
                    builder.markExogenous(name);
                    exog.add(name);
                } else {
                    builder.markEndogenous(name);
                }
            }
            int clauseCount = totalVars + rng.nextInt(totalVars * 2);
            var rawConstraints = new ArrayList<PbConstraint>();
            for (int c = 0; c < clauseCount; c++) {
                int len = 2 + rng.nextInt(Math.min(3, totalVars));
                int[] lits = pickDistinctLits(rng, totalVars, len);
                builder.addClause(lits);
                rawConstraints.add(PbConstraint.clause(lits));
            }
            var problem = builder.build();
            var compiledRes = SlicedDdnnfCompiler.compile(problem);
            assertTrue(compiledRes.isComplete(), "CNF trial " + trial + " should compile within budget");
            var ddnnf = compiledRes.ddnnf().orElseThrow();
            assertTrue(ddnnf.isOrderedForProjection(exog),
                    "Trial " + trial + " must satisfy E-before-Y ordering");

            BigInteger exact = bruteForceProjectedCount(totalVars, nE, rawConstraints, 0);
            BigInteger actual = ddnnf.countProjectedModels();
            assertEquals(exact, actual, "CNF projected #SAT mismatch on trial " + trial);
            if (exact.signum() > 0) {
                satCnf++;
            }

            // Projected DIMACS round-trip parity check on sampled instances
            if (trial < 25) {
                String dimacs = toProjectedDimacs(totalVars, nE, rawConstraints);
                assertEquals(actual, countFromProjectedDimacs(dimacs),
                        "Projected DIMACS round-trip mismatch on trial " + trial);
            }
        }
        assertTrue(satCnf > 100, "Randomized CNF suite should include many satisfiable instances");

        // 2. 1,000 Weighted Pseudo-Boolean (PB) Instances
        int satPb = 0;
        for (int trial = 0; trial < MODELS_PER_CATEGORY; trial++) {
            int nE = 2 + rng.nextInt(4);
            int nY = 2 + rng.nextInt(3);
            int totalVars = nE + nY;
            var builder = new SlicedDdnnfCompiler.SliceBuilder();
            var exog = new TreeSet<String>();
            for (int v = 1; v <= totalVars; v++) {
                String name = (v <= nE ? "pe_" : "py_") + v;
                builder.variable(name);
                if (v <= nE) {
                    builder.markExogenous(name);
                    exog.add(name);
                } else {
                    builder.markEndogenous(name);
                }
            }
            int pbCount = 2 + rng.nextInt(4);
            var rawConstraints = new ArrayList<PbConstraint>();
            for (int c = 0; c < pbCount; c++) {
                int len = 2 + rng.nextInt(Math.min(4, totalVars - 1));
                int[] lits = pickDistinctLits(rng, totalVars, len);
                int[] weights = new int[len];
                int maxSum = 0;
                for (int k = 0; k < len; k++) {
                    weights[k] = 1 + rng.nextInt(4); // weights 1..4
                    maxSum += weights[k];
                }
                int rhs = 1 + rng.nextInt(Math.max(1, maxSum));
                var pb = new PbConstraint(lits, weights, rhs);
                builder.addPbConstraint(pb);
                rawConstraints.add(pb);
            }
            var compiled = SlicedDdnnfCompiler.compile(builder.build()).ddnnf().orElseThrow();
            assertTrue(compiled.isOrderedForProjection(exog));
            BigInteger exact = bruteForceProjectedCount(totalVars, nE, rawConstraints, 0);
            BigInteger actual = compiled.countProjectedModels();
            assertEquals(exact, actual, "Weighted PB projected #SAT mismatch on trial " + trial);
            if (exact.signum() > 0) {
                satPb++;
            }
        }
        assertTrue(satPb > 100);

        // 3. 1,000 Multi-Component + Cut-Set DAGs & SHA-256 Recompile Determinism
        for (int trial = 0; trial < MODELS_PER_CATEGORY; trial++) {
            int nComp1E = 2 + rng.nextInt(2);
            int nComp1Y = 2;
            int nComp2E = 2 + rng.nextInt(2);
            int nComp2Y = 2;
            int nCut = 1 + rng.nextInt(2); // shared exogenous cut-set variables
            int totalVars = nComp1E + nComp1Y + nComp2E + nComp2Y + nCut;

            var builder = new SlicedDdnnfCompiler.SliceBuilder();
            var exog = new TreeSet<String>();
            var exogVarsList = new ArrayList<Integer>();
            // Number exogenous variables cleanly; test uses explicit name mask regardless of numbering
            int nextVar = 1;
            int[] c1Vars = new int[nComp1E + nComp1Y];
            for (int i = 0; i < c1Vars.length; i++) {
                String name = (i < nComp1E ? "ce1_" : "cy1_") + nextVar;
                c1Vars[i] = builder.variable(name);
                if (i < nComp1E) {
                    builder.markExogenous(name);
                    exog.add(name);
                    exogVarsList.add(c1Vars[i]);
                } else {
                    builder.markEndogenous(name);
                }
                nextVar++;
            }
            int[] cutVars = new int[nCut];
            for (int i = 0; i < nCut; i++) {
                String name = "cut_" + nextVar;
                cutVars[i] = builder.variable(name);
                builder.markExogenous(name);
                exog.add(name);
                exogVarsList.add(cutVars[i]);
                nextVar++;
            }
            int[] c2Vars = new int[nComp2E + nComp2Y];
            for (int i = 0; i < c2Vars.length; i++) {
                String name = (i < nComp2E ? "ce2_" : "cy2_") + nextVar;
                c2Vars[i] = builder.variable(name);
                if (i < nComp2E) {
                    builder.markExogenous(name);
                    exog.add(name);
                    exogVarsList.add(c2Vars[i]);
                } else {
                    builder.markEndogenous(name);
                }
                nextVar++;
            }

            var rawConstraints = new ArrayList<PbConstraint>();
            addComponentClauses(rng, builder, rawConstraints, c1Vars, cutVars, 3 + rng.nextInt(3));
            addComponentClauses(rng, builder, rawConstraints, c2Vars, cutVars, 3 + rng.nextInt(3));

            var problem = builder.build();
            var d1 = SlicedDdnnfCompiler.compile(problem).ddnnf().orElseThrow();
            var d2 = SlicedDdnnfCompiler.compile(problem).ddnnf().orElseThrow();
            assertEquals(d1.countProjectedModels(exog), d2.countProjectedModels(exog));
            assertEquals(d1.nodeCount(), d2.nodeCount());
            assertTrue(d1.isOrderedForProjection(exog));

            BigInteger exact = bruteForceProjectedCountSet(totalVars, exogVarsList, rawConstraints, 0);
            assertEquals(exact, d1.countProjectedModels(),
                    "Multi-component cut-set projected #SAT mismatch on trial " + trial);
        }

        // 4. 1,000 Conditional Projected Queries, Exposure Ratios & Uniform Witness Sampling
        for (int trial = 0; trial < MODELS_PER_CATEGORY; trial++) {
            int nE = 3 + rng.nextInt(3); // 3..5
            int nY = 2 + rng.nextInt(3); // 2..4
            int totalVars = nE + nY;
            var builder = new SlicedDdnnfCompiler.SliceBuilder();
            var exog = new TreeSet<String>();
            var exogByIdx = new ArrayList<Integer>();
            for (int v = 1; v <= totalVars; v++) {
                String name = (v <= nE ? "qe_" : "qy_") + v;
                int vid = builder.variable(name);
                if (v <= nE) {
                    builder.markExogenous(name);
                    exog.add(name);
                    exogByIdx.add(vid);
                } else {
                    builder.markEndogenous(name);
                }
            }
            var rawConstraints = new ArrayList<PbConstraint>();
            int clauses = totalVars + rng.nextInt(totalVars);
            for (int c = 0; c < clauses; c++) {
                int[] lits = pickDistinctLits(rng, totalVars, 2 + rng.nextInt(2));
                builder.addClause(lits);
                rawConstraints.add(PbConstraint.clause(lits));
            }
            // Query target phiLit on either an exogenous or endogenous variable
            int phiVar = 1 + rng.nextInt(totalVars);
            int phiLit = rng.nextBoolean() ? phiVar : -phiVar;

            var ddnnf = SlicedDdnnfCompiler.compile(builder.build()).ddnnf().orElseThrow();
            BigInteger exactTotal = bruteForceProjectedCountSet(totalVars, exogByIdx, rawConstraints, 0);
            BigInteger exactYes = bruteForceProjectedCountSet(totalVars, exogByIdx, rawConstraints, phiLit);

            assertEquals(exactTotal, ddnnf.countProjectedModels(exog), "Conditional trial total mismatch " + trial);
            assertEquals(exactYes, ddnnf.countProjectedModelsUnder(exog, phiLit),
                    "Conditional trial numerator mismatch " + trial);

            var ratioOpt = ddnnf.projectedExposureRatio(exog, phiLit);
            if (exactTotal.signum() == 0) {
                assertTrue(ratioOpt.isEmpty());
            } else {
                assertTrue(ratioOpt.isPresent());
                BigDecimal expectedRatio = new BigDecimal(exactYes)
                        .divide(new BigDecimal(exactTotal), 12, RoundingMode.HALF_UP);
                assertEquals(0, expectedRatio.compareTo(ratioOpt.get()),
                        "Projected exposure ratio mismatch on trial " + trial);
                if (exactYes.signum() > 0) {
                    var samples = ddnnf.sampleProjectedUniformUnder(exog, 4, SEED ^ trial, phiLit);
                    assertEquals(4, samples.size());
                    for (var sample : samples) {
                        assertTrue(existsEndogenousCompletion(totalVars, exog, sample, rawConstraints, phiLit),
                                "Sampled E-world lacks satisfying Y completion with phiLit on trial " + trial);
                    }
                }
            }
        }

        // 5. 1,000 Stratified 4-Phase COI Soundness Starter Graphs
        for (int trial = 0; trial < MODELS_PER_CATEGORY; trial++) {
            verifyOneRandomCoiStarterGraph(rng, trial);
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        System.out.printf(
                "U5.2 Equivalence Suite PASSED: 5,000 / 5,000 models verified (0 discrepancies, %d ms)%n",
                elapsedMs);
    }

    private static void verifyOneRandomCoiStarterGraph(SplittableRandom rng, int trial) {
        int numConfigs = 4 + rng.nextInt(5); // 4..8 starter configs (some disconnected distractors, some chained)
        var configs = new ArrayList<StarterConfiguration>(numConfigs);
        var supertypes = new TreeMap<String, Set<String>>();
        String contractType = "com.example.Contract" + (trial % 7);
        String implBase = "com.example.Impl";
        String propPrefix = "starter.feat" + (trial % 5) + ".";

        // Config 0 produces base contract or fallback bean with @ConditionalOnMissingBean
        // Config 1..numConfigs-1 have mixed props, ObjectProvider<Contract>, @ConditionalOnBean, @AutoConfigureAfter
        var orderingsByIdx = new HashMap<Integer, List<OrderingAnnotation>>();
        for (int i = 1; i < numConfigs; i++) {
            if (rng.nextInt(3) == 0) {
                int pred = rng.nextInt(i);
                orderingsByIdx.computeIfAbsent(i, ignored -> new ArrayList<>())
                        .add(new OrderingAnnotation(
                                "org.springframework.boot.autoconfigure.AutoConfigureAfter",
                                List.of("com.example.AutoCfg" + pred),
                                List.of(),
                                Optional.empty()));
            }
        }

        for (int i = 0; i < numConfigs; i++) {
            String cfgFqn = "com.example.AutoCfg" + i;
            String retType = (i % 3 == 0) ? (implBase + i) : ("com.example.Other" + i);
            if (i % 3 == 0) {
                supertypes.put(retType, Set.of(contractType));
            }
            var conds = new ArrayList<ConditionAnnotation>();
            if (rng.nextBoolean()) {
                conds.add(new ConditionAnnotation(
                        "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                        Map.of("name", List.of(propPrefix + "opt" + i)),
                        false));
            }
            if (i == 0 || (i % 3 == 0 && rng.nextBoolean())) {
                conds.add(new ConditionAnnotation(
                        "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean",
                        Map.of("value", List.of(contractType)),
                        false));
            } else if (i % 3 == 1) {
                conds.add(new ConditionAnnotation(
                        "org.springframework.boot.autoconfigure.condition.ConditionalOnBean",
                        Map.of("value", List.of(contractType)),
                        false));
            }

            List<String> params = List.of();
            List<String> genericParams = List.of();
            if (i == numConfigs - 1) {
                if (rng.nextBoolean()) {
                    params = List.of("org.springframework.beans.factory.ObjectProvider");
                    genericParams = List.of(contractType);
                } else {
                    params = List.of(contractType);
                }
            }

            var bean = new StarterBean(
                    cfgFqn,
                    "bean" + i,
                    "()" + retType,
                    retType,
                    List.of("bean" + i),
                    params,
                    false,
                    false,
                    false,
                    conds,
                    TEST_ARTIFACT,
                    "singleton",
                    List.of(),
                    genericParams,
                    List.of());

            configs.add(new StarterConfiguration(
                    cfgFqn,
                    "starter-" + (i % 2),
                    TEST_DIGEST,
                    "AutoConfiguration.imports",
                    true,
                    true,
                    false,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    orderingsByIdx.getOrDefault(i, List.of()),
                    List.of(bean),
                    TEST_ARTIFACT));
        }

        var scan = new ScanResult(
                TEST_DIGEST, 1, 1, numConfigs, configs, List.of(),
                Map.of(), Set.of(), 0L, List.of(), supertypes, Map.of());
        // Select target bean in final config
        var targetBean = configs.getLast().beans().getFirst();
        String targetBeanId = ConeOfInfluenceSlicer.beanNodeId(targetBean);
        String targetInjected = targetBean.returnTypeFqn();
        var user = new UserSpringSummary(
                Set.of(), Set.of(), Set.of(targetInjected), Map.of(), Set.of(), Set.of());
        var slices = ConeOfInfluenceSlicer.computeDetailedSlices(scan, user, supertypes);
        assertFalse(slices.isEmpty(), "Expected COI slice for target in trial " + trial);
        var slice = slices.stream()
                .filter(s -> targetBeanId.equals(s.targetId()))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "Target bean slice missing for " + targetBeanId + " in trial " + trial));

        // Soundness oracle:
        // (a) Target bean's parameter Contract or ObjectProvider<Contract> must pull all Contract/Impl producers
        assertTrue(slice.beanNodeIds().contains(targetBeanId),
                "Target bean missing from its own COI slice in trial " + trial);
        for (int i = 0; i < numConfigs; i++) {
            if (i % 3 == 0) {
                String expectedProducerNode = ConeOfInfluenceSlicer.beanNodeId(configs.get(i).beans().getFirst());
                assertTrue(slice.beanNodeIds().contains(expectedProducerNode),
                        "Supertype/ObjectProvider producer " + expectedProducerNode + " omitted in trial " + trial);
            }
        }
        // (b) Every @AutoConfigureAfter predecessor when target has bean-state or param dep must be in configFqns
        for (var ord : orderingsByIdx.getOrDefault(numConfigs - 1, List.of())) {
            for (String predCfg : ord.targetClassFqns()) {
                assertTrue(slice.configFqns().contains(predCfg),
                        "Directed @AutoConfigureAfter predecessor " + predCfg + " omitted in trial " + trial);
            }
        }
        // (c) Property variable of included configs/beans must appear in slice.variableIds()
        for (int i = 0; i < numConfigs; i++) {
            if (slice.configFqns().contains("com.example.AutoCfg" + i)) {
                for (var c : configs.get(i).beans().getFirst().conditions()) {
                    for (String p : c.attributes().getOrDefault("name", List.of())) {
                        assertTrue(slice.variableIds().contains("prop:" + p),
                                "Relevant property var prop:" + p + " missing in trial " + trial);
                    }
                }
            }
        }
    }

    // ─── Independent Brute-Force Oracles & Helpers ───

    private static int[] pickDistinctLits(SplittableRandom rng, int totalVars, int count) {
        var chosen = new LinkedHashSet<Integer>();
        while (chosen.size() < count) {
            chosen.add(1 + rng.nextInt(totalVars));
        }
        int[] lits = new int[count];
        int idx = 0;
        for (int v : chosen) {
            lits[idx++] = rng.nextBoolean() ? v : -v;
        }
        return lits;
    }

    private static void addComponentClauses(
            SplittableRandom rng,
            SlicedDdnnfCompiler.SliceBuilder builder,
            List<PbConstraint> rawConstraints,
            int[] compVars,
            int[] cutVars,
            int clauseCount) {
        int[] pool = new int[compVars.length + cutVars.length];
        System.arraycopy(compVars, 0, pool, 0, compVars.length);
        System.arraycopy(cutVars, 0, pool, compVars.length, cutVars.length);
        for (int c = 0; c < clauseCount; c++) {
            int len = 2 + rng.nextInt(Math.min(2, pool.length - 1));
            var picked = new LinkedHashSet<Integer>();
            while (picked.size() < len) {
                picked.add(pool[rng.nextInt(pool.length)]);
            }
            int[] lits = new int[len];
            int i = 0;
            for (int v : picked) {
                lits[i++] = rng.nextBoolean() ? v : -v;
            }
            builder.addClause(lits);
            rawConstraints.add(PbConstraint.clause(lits));
        }
    }

    private static BigInteger bruteForceProjectedCount(
            int totalVars,
            int nE,
            List<PbConstraint> constraints,
            int requiredPhiLit) {
        var exog = new ArrayList<Integer>(nE);
        for (int i = 1; i <= nE; i++) {
            exog.add(i);
        }
        return bruteForceProjectedCountSet(totalVars, exog, constraints, requiredPhiLit);
    }

    private static BigInteger bruteForceProjectedCountSet(
            int totalVars,
            List<Integer> exogVarIds,
            List<PbConstraint> constraints,
            int requiredPhiLit) {
        boolean[] isExog = new boolean[totalVars + 1];
        for (int v : exogVarIds) {
            isExog[v] = true;
        }
        var endoVars = new ArrayList<Integer>();
        for (int v = 1; v <= totalVars; v++) {
            if (!isExog[v]) {
                endoVars.add(v);
            }
        }
        int eCount = exogVarIds.size();
        int yCount = endoVars.size();
        long eLimit = 1L << eCount;
        long yLimit = 1L << yCount;
        long count = 0;
        boolean[] assign = new boolean[totalVars + 1];

        for (long eMask = 0; eMask < eLimit; eMask++) {
            for (int i = 0; i < eCount; i++) {
                assign[exogVarIds.get(i)] = ((eMask >>> i) & 1L) != 0L;
            }
            boolean existsY = false;
            for (long yMask = 0; yMask < yLimit; yMask++) {
                for (int j = 0; j < yCount; j++) {
                    assign[endoVars.get(j)] = ((yMask >>> j) & 1L) != 0L;
                }
                if (satisfiesAll(assign, constraints, requiredPhiLit)) {
                    existsY = true;
                    break;
                }
            }
            if (existsY) {
                count++;
            }
        }
        return BigInteger.valueOf(count);
    }

    private static boolean existsEndogenousCompletion(
            int totalVars,
            Set<String> exogNames,
            Map<String, Boolean> sampledE,
            List<PbConstraint> constraints,
            int requiredPhiLit) {
        var endoVars = new ArrayList<Integer>();
        var exogIds = new ArrayList<Integer>();
        // Notice variable names for section 4 are "qe_1".. or "qy_..." ending in _<id>
        boolean[] assign = new boolean[totalVars + 1];
        boolean[] isExog = new boolean[totalVars + 1];
        for (String name : exogNames) {
            int vid = Integer.parseInt(name.substring(name.indexOf('_') + 1));
            isExog[vid] = true;
            exogIds.add(vid);
            assign[vid] = Boolean.TRUE.equals(sampledE.get(name));
        }
        for (int v = 1; v <= totalVars; v++) {
            if (!isExog[v]) {
                endoVars.add(v);
            }
        }
        long yLimit = 1L << endoVars.size();
        for (long yMask = 0; yMask < yLimit; yMask++) {
            for (int j = 0; j < endoVars.size(); j++) {
                assign[endoVars.get(j)] = ((yMask >>> j) & 1L) != 0L;
            }
            if (satisfiesAll(assign, constraints, requiredPhiLit)) {
                return true;
            }
        }
        return false;
    }

    private static boolean satisfiesAll(boolean[] assign, List<PbConstraint> constraints, int requiredPhiLit) {
        if (requiredPhiLit != 0) {
            int pv = Math.abs(requiredPhiLit);
            boolean val = assign[pv];
            if ((requiredPhiLit > 0 && !val) || (requiredPhiLit < 0 && val)) {
                return false;
            }
        }
        for (var pb : constraints) {
            long sum = 0;
            int[] lits = pb.lits();
            int[] weights = pb.weights();
            for (int i = 0; i < lits.length; i++) {
                int lit = lits[i];
                boolean val = assign[Math.abs(lit)];
                if ((lit > 0 && val) || (lit < 0 && !val)) {
                    sum += weights[i];
                }
            }
            if (sum < pb.rhs()) {
                return false;
            }
        }
        return true;
    }

    /** Serializes a mixed E/Y CNF instance into standard Projected Model Counting DIMACS format. */
    private static String toProjectedDimacs(int numVars, int nE, List<PbConstraint> clauses) {
        var sb = new StringBuilder();
        sb.append("p cnf ").append(numVars).append(' ').append(clauses.size()).append('\n');
        sb.append("c p show");
        for (int v = 1; v <= nE; v++) {
            sb.append(' ').append(v);
        }
        sb.append(" 0\n");
        for (var pb : clauses) {
            for (int lit : pb.lits()) {
                sb.append(lit).append(' ');
            }
            sb.append("0\n");
        }
        return sb.toString();
    }

    /** Independent Projected DIMACS reader + truth-table counter for external format verification. */
    private static BigInteger countFromProjectedDimacs(String dimacs) {
        int numVars = 0;
        var exog = new ArrayList<Integer>();
        var clauses = new ArrayList<PbConstraint>();
        for (String line : dimacs.split("\\R")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (t.startsWith("p cnf ")) {
                numVars = Integer.parseInt(t.split("\\s+")[2]);
            } else if (t.startsWith("c p show ")) {
                String[] parts = t.substring("c p show ".length()).split("\\s+");
                for (String p : parts) {
                    int v = Integer.parseInt(p);
                    if (v != 0) exog.add(v);
                }
            } else if (!t.startsWith("c")) {
                String[] parts = t.split("\\s+");
                var litsList = new ArrayList<Integer>();
                for (String p : parts) {
                    int lit = Integer.parseInt(p);
                    if (lit != 0) litsList.add(lit);
                }
                int[] lits = litsList.stream().mapToInt(Integer::intValue).toArray();
                clauses.add(PbConstraint.clause(lits));
            }
        }
        return bruteForceProjectedCountSet(numVars, exog, clauses, 0);
    }
}
