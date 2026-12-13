package com.evolution.analysis.spring.truth;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.spring.condition.*;
import java.util.*;

/**
 * Clean-room pure-Java incremental CDCL SAT solver using 2-Watched-Literals,
 * 1-UIP conflict clause learning, non-chronological backjumping, exact
 * assumption-level tracking, phase saving, deterministic VSIDS binary max-heap,
 * Luby restarts, and LBD learned-clause reduction (0 external dependencies).
 */
public enum IncrementalCdclReasoner implements ConfigurationReasoner {
    INSTANCE;

    public static final VersionedIdentifier POLICY =
            new VersionedIdentifier("spring.configuration-reasoner", "cdcl-2wl-1uip-v2");

    private static final class Limit extends RuntimeException {}

    @Override
    public SymbolicConfiguration.Answer solve(SymbolicConfiguration.Query query) {
        Objects.requireNonNull(query, "query");
        var session = new Session(query.limits());
        try {
            if (query.formula().depth() > query.limits().maxDepth()) {
                throw new Limit();
            }
            session.addRoot(query.formula());
            var answer = session.solveIncremental(query.identity());
            if (answer.status() == Satisfiability.SATISFIABLE && !query.formula().evaluate(answer.witness())) {
                throw new IllegalStateException("CDCL witness failed Boolean DAG replay");
            }
            return answer;
        } catch (Limit exceeded) {
            return new SymbolicConfiguration.Answer(
                    query.identity(), Satisfiability.UNKNOWN, Map.of(), session.steps(), Optional.of("SOLVER_LIMIT"));
        }
    }

    @Override
    public VersionedIdentifier policy() {
        return POLICY;
    }

    @Override
    public FiniteConfigurationEvaluation.Result enumerate(
            ConditionModel m, ConditionExpression.Semantics s, FiniteConfigurationEvaluation.Limits l) {
        return FiniteConfigurationEvaluation.evaluate(m, s, l);
    }

    @Override
    public Satisfiability satisfiability(Region r) {
        if (!r.members().isEmpty()) {
            return Satisfiability.SATISFIABLE;
        }
        return r.complete() ? Satisfiability.UNSATISFIABLE : Satisfiability.UNKNOWN;
    }

    @Override
    public Optional<WorldKey> witness(Region r) {
        return r.members().stream().min(Comparator.naturalOrder());
    }

    @Override
    public LogicalValue implies(Region a, Region b) {
        var counterexamples = new TreeSet<>(a.members());
        counterexamples.retainAll(b.universe());
        counterexamples.removeAll(b.members());
        if (!counterexamples.isEmpty()) {
            return LogicalValue.FALSE;
        }
        return a.complete() && b.complete() && a.universe().equals(b.universe())
                ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
    }

    @Override
    public LogicalValue equivalent(Region a, Region b) {
        var leftTrueRightFalse = new TreeSet<>(a.members());
        leftTrueRightFalse.retainAll(b.universe());
        leftTrueRightFalse.removeAll(b.members());
        var rightTrueLeftFalse = new TreeSet<>(b.members());
        rightTrueLeftFalse.retainAll(a.universe());
        rightTrueLeftFalse.removeAll(a.members());
        if (!leftTrueRightFalse.isEmpty() || !rightTrueLeftFalse.isEmpty()) {
            return LogicalValue.FALSE;
        }
        return a.complete() && b.complete() && a.universe().equals(b.universe())
                ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
    }

    /**
     * 0-based Luby restart sequence: {@code 1, 1, 2, 1, 1, 2, 4, 1, 1, 2, 1, 1, 2, 4, 8, ...}.
     */
    public static int luby(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Negative Luby index: " + index);
        }
        int i = index;
        int size = 1;
        int seq = 0;
        while (size < i + 1 && seq < 29) {
            seq++;
            size = 2 * size + 1;
        }
        while (size - 1 != i) {
            size = (size - 1) >>> 1;
            seq--;
            if (i >= size) {
                i -= size;
            }
        }
        return 1 << seq;
    }

    /**
     * Native linear Pseudo-Boolean constraint {@code sum(weights[i] * lits[i]) >= rhs}
     * where each {@code lits[i] != 0} is a signed DIMACS literal ({@code +v} for {@code x_v = 1},
     * {@code -v} for {@code x_v = 0}) and {@code weights[i], rhs} are integers.
     */
    public static final class PbConstraint {
        private final int[] lits;
        private final int[] weights;
        private final int rhs;

        public PbConstraint(int[] lits, int[] weights, int rhs) {
            Objects.requireNonNull(lits, "lits");
            Objects.requireNonNull(weights, "weights");
            if (lits.length != weights.length) {
                throw new IllegalArgumentException(
                        "PB literals/weights length mismatch: " + lits.length + " vs " + weights.length);
            }
            for (int lit : lits) {
                if (lit == 0) {
                    throw new IllegalArgumentException("PB constraint literal must be non-zero");
                }
            }
            this.lits = Arrays.copyOf(lits, lits.length);
            this.weights = Arrays.copyOf(weights, weights.length);
            this.rhs = rhs;
        }

        public int[] lits() {
            return Arrays.copyOf(lits, lits.length);
        }

        public int[] weights() {
            return Arrays.copyOf(weights, weights.length);
        }

        public int rhs() {
            return rhs;
        }

        public int literalCount() {
            return lits.length;
        }

        /** Standard Boolean clause {@code lits[0] | lits[1] | ... >= 1}. */
        public static PbConstraint clause(int... lits) {
            return atLeastK(lits, 1);
        }

        /** Cardinality constraint {@code sum(lits[i]) >= k}. */
        public static PbConstraint atLeastK(int[] lits, int k) {
            Objects.requireNonNull(lits, "lits");
            int[] w = new int[lits.length];
            Arrays.fill(w, 1);
            return new PbConstraint(lits, w, k);
        }

        /** Cardinality constraint {@code sum(lits[i]) <= k}, normalized as {@code sum(-lits[i]) >= n - k}. */
        public static PbConstraint atMostK(int[] lits, int k) {
            Objects.requireNonNull(lits, "lits");
            int[] neg = new int[lits.length];
            int[] w = new int[lits.length];
            for (int i = 0; i < lits.length; i++) {
                if (lits[i] == 0) {
                    throw new IllegalArgumentException("PB constraint literal must be non-zero");
                }
                neg[i] = -lits[i];
                w[i] = 1;
            }
            return new PbConstraint(neg, w, lits.length - k);
        }

        /** Cardinality constraint {@code sum(lits[i]) <= 1}. */
        public static PbConstraint atMost1(int[] lits) {
            return atMostK(lits, 1);
        }

        /** Exact-cardinality pair {@code sum(lits[i]) == k} ({@code AtLeastK} + {@code AtMostK}). */
        public static List<PbConstraint> exactlyK(int[] lits, int k) {
            return List.of(atLeastK(lits, k), atMostK(lits, k));
        }

        /** Native {@code Exactly1} constraint pair ({@code sum(lits[i]) >= 1} and {@code sum(-lits[i]) >= n - 1}). */
        public static List<PbConstraint> exactly1(int[] lits) {
            return exactlyK(lits, 1);
        }

        /** Evaluates this PB constraint directly against a 1-indexed Boolean value array ({@code values[v]}). */
        public boolean evaluate(boolean[] varValues) {
            long sum = 0L;
            for (int i = 0; i < lits.length; i++) {
                int lit = lits[i];
                int v = Math.abs(lit);
                boolean litTrue = lit > 0 ? varValues[v] : !varValues[v];
                if (litTrue) {
                    sum += weights[i];
                }
            }
            return sum >= rhs;
        }

        /**
         * Canonical normalized positive-weight form with distinct variables sorted by
         * {@code (weight desc, lit asc)}, coefficient-saturated at {@code rhs}.
         */
        NormalizedPb normalize() {
            // Accumulate signed coefficients on positive variables: sum(coef[v] * x_v) >= adjRhs
            var coefByVar = new TreeMap<Integer, Long>();
            long adjRhs = rhs;
            for (int i = 0; i < lits.length; i++) {
                long w = weights[i];
                if (w == 0L) {
                    continue;
                }
                int lit = lits[i];
                int v = Math.abs(lit);
                if (lit > 0) {
                    coefByVar.merge(v, w, Long::sum);
                } else {
                    // w * (1 - x_v) = w - w * x_v -> subtract w from rhs, add -w to x_v
                    adjRhs -= w;
                    coefByVar.merge(v, -w, Long::sum);
                }
            }
            int nonZero = 0;
            for (long c : coefByVar.values()) {
                if (c != 0L) {
                    nonZero++;
                }
            }
            int[] normLits = new int[nonZero];
            long[] normWeights = new long[nonZero];
            int idx = 0;
            for (var entry : coefByVar.entrySet()) {
                int v = entry.getKey();
                long c = entry.getValue();
                if (c > 0L) {
                    normLits[idx] = v;
                    normWeights[idx] = c;
                    idx++;
                } else if (c < 0L) {
                    // -|c| * x_v = |c| * (1 - x_v) - |c| -> flip literal to -v and add |c| to rhs
                    long absC = -c;
                    adjRhs += absC;
                    normLits[idx] = -v;
                    normWeights[idx] = absC;
                    idx++;
                }
            }
            if (adjRhs <= 0L) {
                return NormalizedPb.TAUTOLOGY;
            }
            // Coefficient saturation: cap each weight at adjRhs (logically equivalent for sum >= adjRhs)
            long maxSum = 0L;
            int[] satWeights = new int[nonZero];
            for (int i = 0; i < nonZero; i++) {
                long w = Math.min(normWeights[i], adjRhs);
                if (w > Integer.MAX_VALUE) {
                    throw new ArithmeticException("Normalized PB weight exceeds int range: " + w);
                }
                satWeights[i] = (int) w;
                maxSum += w;
            }
            if (maxSum < adjRhs) {
                return NormalizedPb.CONFLICT;
            }
            // Deterministic sort: weight descending, then literal ascending
            Integer[] order = new Integer[nonZero];
            for (int i = 0; i < nonZero; i++) {
                order[i] = i;
            }
            Arrays.sort(order, (a, b) -> {
                int cmp = Integer.compare(satWeights[b], satWeights[a]);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(normLits[a], normLits[b]);
            });
            int[] sortedLits = new int[nonZero];
            int[] sortedWeights = new int[nonZero];
            for (int i = 0; i < nonZero; i++) {
                int oi = order[i];
                sortedLits[i] = normLits[oi];
                sortedWeights[i] = satWeights[oi];
            }
            return new NormalizedPb(sortedLits, sortedWeights, adjRhs, maxSum, false, false);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PbConstraint other)) return false;
            return rhs == other.rhs && Arrays.equals(lits, other.lits) && Arrays.equals(weights, other.weights);
        }

        @Override
        public int hashCode() {
            int result = Integer.hashCode(rhs);
            result = 31 * result + Arrays.hashCode(lits);
            result = 31 * result + Arrays.hashCode(weights);
            return result;
        }

        @Override
        public String toString() {
            return "PbConstraint[lits=" + Arrays.toString(lits)
                    + ", weights=" + Arrays.toString(weights) + ", rhs=" + rhs + "]";
        }
    }

    static final class NormalizedPb {
        static final NormalizedPb TAUTOLOGY = new NormalizedPb(new int[0], new int[0], 0L, 0L, true, false);
        static final NormalizedPb CONFLICT = new NormalizedPb(new int[0], new int[0], 1L, 0L, false, true);

        final int[] lits;
        final int[] weights;
        final long rhs;
        final long maxSum;
        final boolean tautology;
        final boolean conflict;

        NormalizedPb(int[] lits, int[] weights, long rhs, long maxSum, boolean tautology, boolean conflict) {
            this.lits = lits;
            this.weights = weights;
            this.rhs = rhs;
            this.maxSum = maxSum;
            this.tautology = tautology;
            this.conflict = conflict;
        }
    }

    private static final class IntList {
        int[] data = new int[4];
        int size;

        void add(int val) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = val;
        }

        int get(int idx) {
            return data[idx];
        }

        int size() {
            return size;
        }

        void removeAtSwap(int idx) {
            int last = --size;
            if (idx < last) {
                data[idx] = data[last];
            }
        }
    }

    /**
     * Reusable incremental CDCL session supporting one-time Tseitin encoding of Boolean DAGs,
     * repeated blocking clause additions, assumption-based solving, deterministic VSIDS max-heap
     * branching, Luby restarts, and LBD learned-clause reduction.
     */
    public static final class Session {
        private static final double VSIDS_DECAY = 0.95;
        private static final double VSIDS_RESCALE_LIMIT = 1e100;
        private static final double CLAUSE_DECAY = 0.999;
        private static final double CLAUSE_RESCALE_LIMIT = 1e20;
        private static final int LUBY_RESTART_BASE = 100;
        private static final int INITIAL_LEARNT_BUDGET = 200;
        private static final int LEARNT_BUDGET_INCREMENT = 100;
        private static final int GLUE_LBD_LIMIT = 2;

        private static final class InternalPb {
            final int[] lits;
            final int[] weights;
            final long rhs;
            final long maxSum;
            long slackMax;
            boolean learnt;
            int lbd;
            double activity;

            InternalPb(int[] lits, int[] weights, long rhs, long maxSum) {
                this.lits = lits;
                this.weights = weights;
                this.rhs = rhs;
                this.maxSum = maxSum;
                this.slackMax = maxSum;
            }
        }

        private final SymbolicConfiguration.Limits limits;
        private final Map<ContentDigest, Integer> ids = new HashMap<>();
        private final Map<String, Integer> variables = new TreeMap<>();
        private final List<int[]> clauses = new ArrayList<>();
        private final List<InternalPb> pbConstraints = new ArrayList<>();

        private int clauseCapacity = 128;
        private boolean[] clauseLearnt = new boolean[clauseCapacity];
        private int[] clauseLbd = new int[clauseCapacity];
        private double[] clauseActivity = new double[clauseCapacity];
        private int permanentCount;
        private int permanentLitCount;
        private int pbLitCount;
        private int learntCount;
        private int learntBudget = INITIAL_LEARNT_BUDGET;
        private double clauseInc = 1.0;
        private int learntPbCount;
        private int learntPbBudget = INITIAL_LEARNT_BUDGET;
        private double pbInc = 1.0;

        private int numVars;
        private int capacity = 64;
        private byte[] values = new byte[capacity + 1];
        private byte[] savedPhase = new byte[capacity + 1];
        private int[] level = new int[capacity + 1];
        private int[] reason = new int[capacity + 1];
        private int[] trailPos = new int[capacity + 1];
        private double[] activity = new double[capacity + 1];
        private boolean[] seenMark = new boolean[capacity + 1];
        private int[] lbdStamp = new int[capacity + 1];
        private int lbdEpoch;
        private IntList[] watches = new IntList[(capacity + 1) * 2];
        private IntList[] pbWatchIds = new IntList[(capacity + 1) * 2];
        private IntList[] pbWatchWeights = new IntList[(capacity + 1) * 2];

        // Deterministic binary max-heap over variables 1..numVars (tie-break by smallest var index)
        private int[] heap = new int[capacity + 1];
        private int[] heapPos = new int[capacity + 1];
        private int heapSize;

        private int[] trail = new int[capacity + 1];
        private int trailSize;
        private int qHead;
        private int[] trailLim = new int[capacity + 1];
        private int decisionLevel;

        private double varInc = 1.0;
        private long steps;
        private long totalConflicts;
        private int totalRestarts;
        private int totalClauseReductions;
        private int totalPrunedClauses;
        private int permanentPbCount;
        private boolean topLevelUnsat;

        public Session(SymbolicConfiguration.Limits limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
            Arrays.fill(savedPhase, (byte) -1);
            Arrays.fill(reason, -1);
            Arrays.fill(trailPos, -1);
            Arrays.fill(heapPos, -1);
            for (int i = 0; i < watches.length; i++) {
                watches[i] = new IntList();
                pbWatchIds[i] = new IntList();
                pbWatchWeights[i] = new IntList();
            }
        }

        public long steps() {
            return steps;
        }

        public int variableCount() {
            return numVars;
        }

        public int pbConstraintCount() {
            return permanentPbCount;
        }

        public int learntPbCount() {
            return learntPbCount;
        }

        public int pbLiteralCount() {
            return pbLitCount;
        }

        public int permanentClauseCount() {
            return permanentCount;
        }

        public int permanentClauseLiteralCount() {
            return permanentLitCount;
        }

        public long conflicts() {
            return totalConflicts;
        }

        public int restarts() {
            return totalRestarts;
        }

        public int learnedClauseReductions() {
            return totalClauseReductions;
        }

        public int prunedLearnedClauses() {
            return totalPrunedClauses;
        }

        public int learntClauseCount() {
            return learntCount;
        }

        public int glueClauseCount() {
            int count = 0;
            int n = clauses.size();
            for (int i = 0; i < n; i++) {
                if (clauseLearnt[i] && clauseLbd[i] <= GLUE_LBD_LIMIT) {
                    count++;
                }
            }
            return count;
        }

        private void step() {
            if (steps >= limits.maxSteps()) {
                throw new Limit();
            }
            steps++;
        }

        private void ensureCapacity(int neededVars) {
            if (neededVars <= capacity) {
                return;
            }
            int oldCap = capacity;
            while (capacity < neededVars) {
                capacity *= 2;
            }
            int oldSavedLen = savedPhase.length;
            values = Arrays.copyOf(values, capacity + 1);
            savedPhase = Arrays.copyOf(savedPhase, capacity + 1);
            Arrays.fill(savedPhase, oldSavedLen, savedPhase.length, (byte) -1);
            level = Arrays.copyOf(level, capacity + 1);
            int oldReasonLen = reason.length;
            reason = Arrays.copyOf(reason, capacity + 1);
            Arrays.fill(reason, oldReasonLen, reason.length, -1);
            int oldTrailPosLen = trailPos.length;
            trailPos = Arrays.copyOf(trailPos, capacity + 1);
            Arrays.fill(trailPos, oldTrailPosLen, trailPos.length, -1);
            activity = Arrays.copyOf(activity, capacity + 1);
            seenMark = Arrays.copyOf(seenMark, capacity + 1);
            lbdStamp = Arrays.copyOf(lbdStamp, capacity + 1);
            heap = Arrays.copyOf(heap, capacity + 1);
            int oldHeapPosLen = heapPos.length;
            heapPos = Arrays.copyOf(heapPos, capacity + 1);
            Arrays.fill(heapPos, oldHeapPosLen, heapPos.length, -1);
            trail = Arrays.copyOf(trail, capacity + 1);
            trailLim = Arrays.copyOf(trailLim, capacity + 1);

            int oldWatchLen = (oldCap + 1) * 2;
            int newWatchLen = (capacity + 1) * 2;
            watches = Arrays.copyOf(watches, newWatchLen);
            pbWatchIds = Arrays.copyOf(pbWatchIds, newWatchLen);
            pbWatchWeights = Arrays.copyOf(pbWatchWeights, newWatchLen);
            for (int i = oldWatchLen; i < newWatchLen; i++) {
                watches[i] = new IntList();
                pbWatchIds[i] = new IntList();
                pbWatchWeights[i] = new IntList();
            }
        }

        private void ensureClauseCapacity(int neededClauses) {
            if (neededClauses <= clauseCapacity) {
                return;
            }
            while (clauseCapacity < neededClauses) {
                clauseCapacity *= 2;
            }
            clauseLearnt = Arrays.copyOf(clauseLearnt, clauseCapacity);
            clauseLbd = Arrays.copyOf(clauseLbd, clauseCapacity);
            clauseActivity = Arrays.copyOf(clauseActivity, clauseCapacity);
        }

        private boolean higherPriority(int varA, int varB) {
            double scoreA = activity[varA];
            double scoreB = activity[varB];
            if (scoreA != scoreB) {
                return scoreA > scoreB;
            }
            return varA < varB;
        }

        private void heapInsert(int v) {
            if (heapPos[v] != -1) {
                return;
            }
            int idx = heapSize++;
            heap[idx] = v;
            heapPos[v] = idx;
            heapSiftUp(idx);
        }

        private void heapSiftUp(int idx) {
            int v = heap[idx];
            while (idx > 0) {
                int parent = (idx - 1) >>> 1;
                int pv = heap[parent];
                if (!higherPriority(v, pv)) {
                    break;
                }
                heap[idx] = pv;
                heapPos[pv] = idx;
                idx = parent;
            }
            heap[idx] = v;
            heapPos[v] = idx;
        }

        private void heapSiftDown(int idx) {
            int v = heap[idx];
            while (true) {
                int left = (idx << 1) + 1;
                if (left >= heapSize) {
                    break;
                }
                int right = left + 1;
                int best = (right < heapSize && higherPriority(heap[right], heap[left])) ? right : left;
                int bv = heap[best];
                if (!higherPriority(bv, v)) {
                    break;
                }
                heap[idx] = bv;
                heapPos[bv] = idx;
                idx = best;
            }
            heap[idx] = v;
            heapPos[v] = idx;
        }

        private int heapPopMax() {
            int top = heap[0];
            heapPos[top] = -1;
            heapSize--;
            if (heapSize > 0) {
                int last = heap[heapSize];
                heap[0] = last;
                heapPos[last] = 0;
                heapSiftDown(0);
            }
            return top;
        }

        private void heapRebuild() {
            for (int i = (heapSize >>> 1) - 1; i >= 0; i--) {
                heapSiftDown(i);
            }
        }

        private static int litIdx(int lit) {
            return (Math.abs(lit) << 1) | (lit > 0 ? 0 : 1);
        }

        private int litValue(int lit) {
            byte v = values[Math.abs(lit)];
            if (v == 0) {
                return 0;
            }
            return (lit > 0) ? v : -v;
        }

        private int newVar() {
            numVars++;
            ensureCapacity(numVars);
            heapPos[numVars] = -1;
            heapInsert(numVars);
            return numVars;
        }

        public int newAuxiliaryVar() {
            return newVar();
        }

        public int newVariable(String name) {
            Objects.requireNonNull(name, "name");
            Integer existing = variables.get(name);
            if (existing != null) {
                return existing;
            }
            var formula = SymbolicConfiguration.variable(name);
            return encodeInternal(formula, 0);
        }

        public int variableLit(String name) {
            return variables.getOrDefault(Objects.requireNonNull(name, "name"), 0);
        }

        public int encode(SymbolicConfiguration.Formula formula) {
            return encodeInternal(formula, 0);
        }

        public void addRoot(SymbolicConfiguration.Formula formula) {
            backtrackTo(0);
            int root = encodeInternal(formula, 0);
            addPermanentClause(new int[] { root });
        }

        public void addBlockingClause(int... literals) {
            backtrackTo(0);
            addPermanentClause(literals);
        }

        /**
         * Adds a native linear Pseudo-Boolean constraint {@code sum(w_i * lit_i) >= rhs}
         * enforced via Chai-Kuehlmann PB-BCP alongside 2-WL Boolean clauses.
         */
        public void addPbConstraint(PbConstraint constraint) {
            Objects.requireNonNull(constraint, "constraint");
            backtrackTo(0);
            if (topLevelUnsat) {
                return;
            }
            if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                if (learntCount > 0) {
                    reduceLearnedClauses();
                }
                if (learntPbCount > 0) {
                    reduceLearnedPbConstraints();
                }
                if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                    throw new Limit();
                }
            }
            NormalizedPb norm = constraint.normalize();
            if (norm.tautology) {
                return;
            }
            if (norm.conflict) {
                topLevelUnsat = true;
                return;
            }
            int maxVar = 0;
            for (int lit : norm.lits) {
                int v = Math.abs(lit);
                if (v > maxVar) {
                    maxVar = v;
                }
            }
            while (numVars < maxVar) {
                newVar();
            }

            // Simplify against any level-0 unit assignments already on the trail
            long adjRhs = norm.rhs;
            int[] remLits = new int[norm.lits.length];
            int[] remWeights = new int[norm.weights.length];
            int count = 0;
            for (int i = 0; i < norm.lits.length; i++) {
                int lit = norm.lits[i];
                int w = norm.weights[i];
                int lv = litValue(lit);
                if (lv == 1) {
                    adjRhs -= w;
                } else if (lv == 0) {
                    remLits[count] = lit;
                    remWeights[count] = w;
                    count++;
                }
            }
            if (adjRhs <= 0L) {
                return;
            }
            long maxSum = 0L;
            for (int i = 0; i < count; i++) {
                int satW = (int) Math.min(remWeights[i], adjRhs);
                remWeights[i] = satW;
                maxSum += satW;
            }
            if (maxSum < adjRhs) {
                topLevelUnsat = true;
                return;
            }
            if (count == 1) {
                if (!enqueue(remLits[0], -1)) {
                    topLevelUnsat = true;
                }
                return;
            }

            // Re-sort descending by saturated weight, tie-break lit asc
            Integer[] order = new Integer[count];
            for (int i = 0; i < count; i++) {
                order[i] = i;
            }
            Arrays.sort(order, (a, b) -> {
                int cmp = Integer.compare(remWeights[b], remWeights[a]);
                return cmp != 0 ? cmp : Integer.compare(remLits[a], remLits[b]);
            });
            int[] finalLits = new int[count];
            int[] finalWeights = new int[count];
            for (int i = 0; i < count; i++) {
                int oi = order[i];
                finalLits[i] = remLits[oi];
                finalWeights[i] = remWeights[oi];
            }

            int pbIdx = pbConstraints.size();
            var pb = new InternalPb(finalLits, finalWeights, adjRhs, maxSum);
            pbConstraints.add(pb);
            permanentPbCount++;
            pbLitCount += count;
            for (int i = 0; i < count; i++) {
                int watchSlot = litIdx(finalLits[i]);
                pbWatchIds[watchSlot].add(pbIdx);
                pbWatchWeights[watchSlot].add(finalWeights[i]);
            }

            // Immediate level-0 Chai-Kuehlmann unit forcing if slackMax - w_j < rhs
            long margin = pb.slackMax - pb.rhs;
            for (int i = 0; i < count && finalWeights[i] > margin; i++) {
                if (litValue(finalLits[i]) == 0 && !enqueue(finalLits[i], -1)) {
                    topLevelUnsat = true;
                    return;
                }
            }
        }

        public void addAtLeastK(int k, int... lits) {
            addPbConstraint(PbConstraint.atLeastK(lits, k));
        }

        public void addAtMostK(int k, int... lits) {
            addPbConstraint(PbConstraint.atMostK(lits, k));
        }

        public void addExactly1(int... lits) {
            for (var pb : PbConstraint.exactly1(lits)) {
                addPbConstraint(pb);
            }
        }

        public void addExactlyK(int k, int... lits) {
            for (var pb : PbConstraint.exactlyK(lits, k)) {
                addPbConstraint(pb);
            }
        }

        private int encodeInternal(SymbolicConfiguration.Formula formula, int depth) {
            step();
            var known = ids.get(formula.identity());
            if (known != null) {
                return known;
            }
            if (depth >= limits.maxDepth() || ids.size() >= limits.maxNodes()) {
                throw new Limit();
            }
            int id = newVar();
            ids.put(formula.identity(), id);
            var children = formula.children();
            int[] childLits = new int[children.size()];
            for (int i = 0; i < children.size(); i++) {
                childLits[i] = encodeInternal(children.get(i), depth + 1);
            }
            switch (formula.operator()) {
                case TRUE -> addPermanentClause(new int[] { id });
                case FALSE -> addPermanentClause(new int[] { -id });
                case VARIABLE -> {
                    variables.put(formula.variable(), id);
                    activity[id] += 1.0;
                    if (heapPos[id] >= 0) {
                        heapSiftUp(heapPos[id]);
                    }
                }
                case NOT -> {
                    addPermanentClause(new int[] { -id, -childLits[0] });
                    addPermanentClause(new int[] { id, childLits[0] });
                }
                case AND, OR -> {
                    boolean isAnd = formula.operator() == SymbolicConfiguration.Operator.AND;
                    int[] longClause = new int[childLits.length + 1];
                    longClause[0] = isAnd ? id : -id;
                    for (int i = 0; i < childLits.length; i++) {
                        addPermanentClause(new int[] { isAnd ? -id : id, isAnd ? childLits[i] : -childLits[i] });
                        longClause[i + 1] = isAnd ? -childLits[i] : childLits[i];
                    }
                    addPermanentClause(longClause);
                }
            }
            return id;
        }

        private int addClauseInternal(int[] normalized, boolean learnt, int lbd) {
            int cIdx = clauses.size();
            ensureClauseCapacity(cIdx + 1);
            clauses.add(normalized);
            clauseLearnt[cIdx] = learnt;
            clauseLbd[cIdx] = lbd;
            clauseActivity[cIdx] = learnt ? clauseInc : 0.0;
            if (learnt) {
                learntCount++;
            } else {
                permanentCount++;
                permanentLitCount += normalized.length;
            }
            watches[litIdx(normalized[0])].add(cIdx);
            watches[litIdx(normalized[1])].add(cIdx);
            return cIdx;
        }

        private void addPermanentClause(int[] raw) {
            if (topLevelUnsat) {
                return;
            }
            if (clauses.size() >= limits.maxClauses()) {
                if (learntCount > 0) {
                    reduceLearnedClauses();
                }
                if (clauses.size() >= limits.maxClauses()) {
                    throw new Limit();
                }
            }
            // Normalize: deduplicate, drop false@level0, detect satisfied@level0 and tautology
            int[] tmp = new int[raw.length];
            int count = 0;
            for (int lit : raw) {
                if (lit == 0) {
                    continue;
                }
                int val = litValue(lit);
                if (val == 1) {
                    return;
                }
                if (val == -1) {
                    continue;
                }
                boolean dup = false;
                for (int j = 0; j < count; j++) {
                    if (tmp[j] == lit) {
                        dup = true;
                        break;
                    }
                    if (tmp[j] == -lit) {
                        return; // Tautology
                    }
                }
                if (!dup) {
                    tmp[count++] = lit;
                }
            }
            if (count == 0) {
                topLevelUnsat = true;
                return;
            }
            if (count == 1) {
                if (!enqueue(tmp[0], -1)) {
                    topLevelUnsat = true;
                }
                return;
            }
            int[] normalized = Arrays.copyOf(tmp, count);
            addClauseInternal(normalized, false, 0);
        }

        public SymbolicConfiguration.Answer solveIncremental(ContentDigest queryId, int... assumptions) {
            backtrackTo(0);
            try {
                if (topLevelUnsat) {
                    return new SymbolicConfiguration.Answer(
                            queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                }
                int topConflict = propagate();
                if (topConflict != -1) {
                    topLevelUnsat = true;
                    return new SymbolicConfiguration.Answer(
                            queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                }

                // Exact assumption-level tracking: assumptionDecisionLevel[i] records the exact
                // decision level active once assumptions[i] is placed (monotonically non-decreasing).
                // maxAssumptionDecisionLevel advances ONLY when curVal == 0 actually opens a new level.
                int[] assumptionDecisionLevel = new int[assumptions.length];
                int assumptionPtr = 0;
                int maxAssumptionDecisionLevel = 0;

                int conflictsSinceRestart = 0;
                int restartIndex = 0;
                int nextRestartLimit = LUBY_RESTART_BASE * luby(0);

                while (true) {
                    int confl = propagate();
                    if (confl != -1) {
                        totalConflicts++;
                        conflictsSinceRestart++;
                        if (decisionLevel == 0) {
                            topLevelUnsat = true;
                            return new SymbolicConfiguration.Answer(
                                    queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                        }
                        if (decisionLevel <= maxAssumptionDecisionLevel) {
                            // Every decision level 1..decisionLevel was opened by an active assumption;
                            // no free search decisions exist on the trail -> UNSAT under assumptions.
                            return new SymbolicConfiguration.Answer(
                                    queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                        }
                        if (confl < 0 || (!pbConstraints.isEmpty() && hasPbReasonAtDecisionLevel())) {
                            PbConflictOutcome pbOutcome = analyzePbConflict(confl);
                            if (pbOutcome != null) {
                                int btLevel = pbOutcome.btLevel();
                                backtrackTo(btLevel);
                                if (btLevel < maxAssumptionDecisionLevel) {
                                    while (assumptionPtr > 0 && assumptionDecisionLevel[assumptionPtr - 1] > btLevel) {
                                        assumptionPtr--;
                                    }
                                    maxAssumptionDecisionLevel = assumptionPtr == 0
                                            ? 0
                                            : assumptionDecisionLevel[assumptionPtr - 1];
                                }
                                if (pbOutcome.unsatAtBtLevel()) {
                                    if (btLevel == 0) {
                                        topLevelUnsat = true;
                                    }
                                    return new SymbolicConfiguration.Answer(
                                            queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                                }
                                if (pbOutcome.isClausal()) {
                                    int[] cl = pbOutcome.lits();
                                    if (cl.length == 1) {
                                        if (!enqueue(cl[0], -1)) {
                                            if (btLevel == 0) topLevelUnsat = true;
                                            return new SymbolicConfiguration.Answer(
                                                    queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                                        }
                                    } else {
                                        if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                                            reduceLearnedClauses();
                                            reduceLearnedPbConstraints();
                                            if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                                                throw new Limit();
                                            }
                                        }
                                        int newIdx = addClauseInternal(cl, true, computeLbd(cl));
                                        enqueue(cl[0], newIdx);
                                    }
                                } else {
                                    if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                                        reduceLearnedClauses();
                                        reduceLearnedPbConstraints();
                                        if (clauses.size() + pbConstraints.size() >= limits.maxClauses()) {
                                            throw new Limit();
                                        }
                                    }
                                    int pbIdx = addLearnedPbAtCurrentTrail(
                                            pbOutcome.lits(), pbOutcome.weights(), pbOutcome.rhs());
                                    if (!enqueue(pbOutcome.assertLit(), -(pbIdx + 2))) {
                                        if (btLevel == 0) topLevelUnsat = true;
                                        return new SymbolicConfiguration.Answer(
                                                queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                                    }
                                }
                                decayActivities();
                                continue;
                            }
                        }
                        int[] outMeta = new int[2]; // [0] = btLevel, [1] = lbd
                        int[] learned = analyzeConflict(confl, outMeta);
                        int btLevel = outMeta[0];
                        int lbd = outMeta[1];
                        backtrackTo(btLevel);
                        if (btLevel < maxAssumptionDecisionLevel) {
                            while (assumptionPtr > 0 && assumptionDecisionLevel[assumptionPtr - 1] > btLevel) {
                                assumptionPtr--;
                            }
                            maxAssumptionDecisionLevel = assumptionPtr == 0
                                    ? 0
                                    : assumptionDecisionLevel[assumptionPtr - 1];
                        }
                        if (learned.length == 1) {
                            if (!enqueue(learned[0], -1)) {
                                topLevelUnsat = true;
                                return new SymbolicConfiguration.Answer(
                                        queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                            }
                        } else {
                            if (clauses.size() >= limits.maxClauses()) {
                                reduceLearnedClauses();
                                if (clauses.size() >= limits.maxClauses()) {
                                    throw new Limit();
                                }
                            }
                            int newIdx = addClauseInternal(learned, true, lbd);
                            enqueue(learned[0], newIdx);
                        }
                        continue;
                    }

                    // Propagate any pending assumptions first
                    if (assumptionPtr < assumptions.length) {
                        int nextLit = assumptions[assumptionPtr];
                        int v = Math.abs(nextLit);
                        if (v == 0 || v > numVars) {
                            throw new IllegalArgumentException("Unknown assumption literal: " + nextLit);
                        }
                        int curVal = litValue(nextLit);
                        if (curVal == -1) {
                            return new SymbolicConfiguration.Answer(
                                    queryId, Satisfiability.UNSATISFIABLE, Map.of(), steps, Optional.empty());
                        }
                        if (curVal == 0) {
                            newDecisionLevel();
                            enqueue(nextLit, -1);
                            maxAssumptionDecisionLevel = decisionLevel;
                        }
                        assumptionDecisionLevel[assumptionPtr] = decisionLevel;
                        assumptionPtr++;
                        continue;
                    }

                    // Luby restart: backtrack to maxAssumptionDecisionLevel, preserving phase saving
                    // and keeping all active assumption levels intact.
                    if (conflictsSinceRestart >= nextRestartLimit) {
                        conflictsSinceRestart = 0;
                        restartIndex++;
                        totalRestarts++;
                        nextRestartLimit = LUBY_RESTART_BASE * luby(restartIndex);
                        if (decisionLevel > maxAssumptionDecisionLevel) {
                            backtrackTo(maxAssumptionDecisionLevel);
                        }
                    }

                    // LBD learned-clause and PB reduction when learnts exceed budget (retaining glue LBD <= 2 & reasons)
                    if (learntCount > learntBudget) {
                        reduceLearnedClauses();
                    }
                    if (learntPbCount > learntPbBudget) {
                        reduceLearnedPbConstraints();
                    }

                    // Pick next free decision variable via deterministic VSIDS binary max-heap
                    int nextVar = pickBranchVar();
                    if (nextVar == 0) {
                        var witness = new TreeMap<String, Boolean>();
                        variables.forEach((name, id) -> witness.put(name, values[id] == 1));
                        return new SymbolicConfiguration.Answer(
                                queryId, Satisfiability.SATISFIABLE, witness, steps, Optional.empty());
                    }
                    newDecisionLevel();
                    int decisionLit = savedPhase[nextVar] == 1 ? nextVar : -nextVar;
                    enqueue(decisionLit, -1);
                }
            } catch (Limit exceeded) {
                return new SymbolicConfiguration.Answer(
                        queryId, Satisfiability.UNKNOWN, Map.of(), steps, Optional.of("SOLVER_LIMIT"));
            } finally {
                backtrackTo(0);
            }
        }

        private void newDecisionLevel() {
            trailLim[decisionLevel++] = trailSize;
        }

        private void backtrackTo(int targetLevel) {
            while (decisionLevel > targetLevel) {
                int start = trailLim[--decisionLevel];
                for (int c = trailSize - 1; c >= start; c--) {
                    int lit = trail[c];
                    int v = Math.abs(lit);
                    int falseIdx = litIdx(-lit);
                    IntList pbIds = pbWatchIds[falseIdx];
                    IntList pbWs = pbWatchWeights[falseIdx];
                    for (int k = 0; k < pbIds.size; k++) {
                        pbConstraints.get(pbIds.data[k]).slackMax += pbWs.data[k];
                    }
                    savedPhase[v] = values[v];
                    values[v] = 0;
                    reason[v] = -1;
                    trailPos[v] = -1;
                    level[v] = 0;
                    heapInsert(v);
                }
                trailSize = start;
                qHead = start;
            }
        }

        private boolean enqueue(int lit, int reasonRef) {
            int v = Math.abs(lit);
            byte sign = (byte) (lit > 0 ? 1 : -1);
            if (values[v] != 0) {
                return values[v] == sign;
            }
            values[v] = sign;
            level[v] = decisionLevel;
            reason[v] = reasonRef;
            trailPos[v] = trailSize;
            trail[trailSize++] = lit;
            int falseIdx = litIdx(-lit);
            IntList pbIds = pbWatchIds[falseIdx];
            IntList pbWs = pbWatchWeights[falseIdx];
            for (int k = 0; k < pbIds.size; k++) {
                pbConstraints.get(pbIds.data[k]).slackMax -= pbWs.data[k];
            }
            return true;
        }

        private int propagate() {
            while (qHead < trailSize) {
                step();
                int p = trail[qHead++];
                int falseLit = -p;
                int watchIdx = litIdx(falseLit);
                IntList ws = watches[watchIdx];
                int i = 0;
                while (i < ws.size()) {
                    step();
                    int cIdx = ws.get(i);
                    int[] c = clauses.get(cIdx);
                    if (c[0] == falseLit) {
                        c[0] = c[1];
                        c[1] = falseLit;
                    }
                    int first = c[0];
                    if (litValue(first) == 1) {
                        i++;
                        continue;
                    }
                    boolean foundReplacement = false;
                    for (int k = 2; k < c.length; k++) {
                        step();
                        if (litValue(c[k]) != -1) {
                            c[1] = c[k];
                            c[k] = falseLit;
                            ws.removeAtSwap(i);
                            watches[litIdx(c[1])].add(cIdx);
                            foundReplacement = true;
                            break;
                        }
                    }
                    if (foundReplacement) {
                        continue;
                    }
                    i++;
                    if (litValue(first) == -1) {
                        return cIdx;
                    }
                    enqueue(first, cIdx);
                }

                // Chai-Kuehlmann PB-BCP over native Pseudo-Boolean constraints watching falseLit
                IntList pbWs = pbWatchIds[watchIdx];
                for (int b = 0; b < pbWs.size; b++) {
                    step();
                    int pbIdx = pbWs.data[b];
                    InternalPb pb = pbConstraints.get(pbIdx);
                    long slack = pb.slackMax;
                    if (slack < pb.rhs) {
                        return -(pbIdx + 2);
                    }
                    long margin = slack - pb.rhs;
                    if (pb.weights[0] > margin) {
                        int[] pbLits = pb.lits;
                        int[] pbWeights = pb.weights;
                        for (int j = 0; j < pbLits.length && pbWeights[j] > margin; j++) {
                            step();
                            int l = pbLits[j];
                            if (litValue(l) == 0) {
                                enqueue(l, -(pbIdx + 2));
                            }
                        }
                    }
                }
            }
            return -1;
        }

        private int[] explainPbReason(int pbIdx, int impliedLit) {
            InternalPb pb = pbConstraints.get(pbIdx);
            int[] pbLits = pb.lits;
            if (pb.learnt) {
                bumpPbActivity(pb);
                int updatedLbd = computeLbd(pbLits);
                if (updatedLbd < pb.lbd) {
                    pb.lbd = updatedLbd;
                }
            }
            int[] pbWeights = pb.weights;
            long need;
            int tLimit;
            if (impliedLit == 0) {
                need = pb.maxSum - pb.rhs + 1L;
                tLimit = Integer.MAX_VALUE;
            } else {
                int wImplied = 0;
                for (int i = 0; i < pbLits.length; i++) {
                    if (pbLits[i] == impliedLit) {
                        wImplied = pbWeights[i];
                        break;
                    }
                }
                if (wImplied == 0) {
                    throw new IllegalStateException("PB reason missing implied literal " + impliedLit);
                }
                need = pb.maxSum - wImplied - pb.rhs + 1L;
                tLimit = trailPos[Math.abs(impliedLit)];
            }
            long acc = 0L;
            // Pass 1: absorb level-0 falsified literals first (zero cost in learned clause)
            for (int i = 0; i < pbLits.length; i++) {
                int lit = pbLits[i];
                if (lit == impliedLit) {
                    continue;
                }
                int v = Math.abs(lit);
                if (litValue(lit) == -1 && trailPos[v] < tLimit && level[v] == 0) {
                    acc += pbWeights[i];
                }
            }
            // Pass 2: collect minimal sufficient higher-level falsified literals, prioritizing:
            //   1) already-seen literals (zero new LBD/vars),
            //   2) lower decision levels (level < decisionLevel, ascending level, desc weight),
            //   3) current decision level (desc weight).
            int[] candIdx = new int[pbLits.length];
            int candCount = 0;
            for (int i = 0; i < pbLits.length; i++) {
                int lit = pbLits[i];
                if (lit == impliedLit) {
                    continue;
                }
                int v = Math.abs(lit);
                if (litValue(lit) == -1 && trailPos[v] < tLimit && level[v] > 0) {
                    candIdx[candCount++] = i;
                }
            }
            // Sort candidate indices by (seenMark desc, atDecisionLevel asc, level asc, weight desc, trailPos asc)
            Integer[] sorted = new Integer[candCount];
            for (int i = 0; i < candCount; i++) sorted[i] = candIdx[i];
            Arrays.sort(sorted, (ia, ib) -> {
                int la = pbLits[ia];
                int lb = pbLits[ib];
                int va = Math.abs(la);
                int vb = Math.abs(lb);
                boolean sa = seenMark[va];
                boolean sb = seenMark[vb];
                if (sa != sb) return sa ? -1 : 1;
                boolean da = level[va] == decisionLevel;
                boolean db = level[vb] == decisionLevel;
                if (da != db) return da ? 1 : -1;
                if (!da) {
                    int lvlCmp = Integer.compare(level[va], level[vb]);
                    if (lvlCmp != 0) return lvlCmp;
                }
                int wCmp = Integer.compare(pbWeights[ib], pbWeights[ia]);
                return wCmp != 0 ? wCmp : Integer.compare(trailPos[va], trailPos[vb]);
            });
            int[] buf = new int[candCount];
            int count = 0;
            for (int k = 0; k < candCount && acc < need; k++) {
                int idx = sorted[k];
                buf[count++] = pbLits[idx];
                acc += pbWeights[idx];
            }
            if (acc < need) {
                throw new IllegalStateException("PB reason slack underflow: acc=" + acc + " need=" + need);
            }
            return Arrays.copyOf(buf, count);
        }

        private record PbConflictOutcome(
                int btLevel,
                boolean unsatAtBtLevel,
                boolean isClausal,
                int assertLit,
                int[] lits,
                int[] weights,
                long rhs) {}

        private int addLearnedPbAtCurrentTrail(int[] lits, int[] weights, long rhs) {
            long maxSum = 0L;
            for (int w : weights) {
                maxSum += w;
            }
            int pbIdx = pbConstraints.size();
            var pb = new InternalPb(lits, weights, rhs, maxSum);
            pb.learnt = true;
            pb.lbd = computeLbd(lits);
            pb.activity = pbInc;
            learntPbCount++;
            long slack = maxSum;
            for (int i = 0; i < lits.length; i++) {
                if (litValue(lits[i]) == -1) {
                    slack -= weights[i];
                }
            }
            pb.slackMax = slack;
            pbConstraints.add(pb);
            for (int i = 0; i < lits.length; i++) {
                int watchSlot = litIdx(lits[i]);
                pbWatchIds[watchSlot].add(pbIdx);
                pbWatchWeights[watchSlot].add(weights[i]);
            }
            return pbIdx;
        }

        private boolean hasPbReasonAtDecisionLevel() {
            if (decisionLevel <= 0) {
                return false;
            }
            int start = trailLim[decisionLevel - 1];
            for (int t = start; t < trailSize; t++) {
                if (reason[Math.abs(trail[t])] < -1) {
                    return true;
                }
            }
            return false;
        }

        /**
         * RoundingSat-style PB cutting-planes conflict analyzer (weaken + divide + cancel + saturate + GCD).
         * Handles both PB conflicts and Boolean clause conflicts with PB propagation reasons on the trail.
         * Returns {@code null} on overflow or non-asserting decision-level termination to fall back cleanly
         * to level-aware clausal 1-UIP {@link #analyzeConflict}.
         */
        private PbConflictOutcome analyzePbConflict(int conflictRef) {
            // Signed variable coefficients: sum(coeff[v] * x_v) >= signedRhs
            var coeff = new HashMap<Integer, Long>(16);
            long signedRhs;
            if (conflictRef >= 0) {
                int[] cl = clauses.get(conflictRef);
                if (clauseLearnt[conflictRef]) {
                    bumpClauseActivity(conflictRef);
                    int updatedLbd = computeLbd(cl);
                    if (updatedLbd < clauseLbd[conflictRef]) {
                        clauseLbd[conflictRef] = updatedLbd;
                    }
                }
                coeff = new HashMap<>(cl.length * 2);
                signedRhs = 1L;
                for (int lit : cl) {
                    if (lit > 0) {
                        coeff.merge(lit, 1L, Long::sum);
                    } else {
                        coeff.merge(-lit, -1L, Long::sum);
                        signedRhs -= 1L;
                    }
                }
            } else {
                int initPbIdx = -(conflictRef + 2);
                InternalPb initPb = pbConstraints.get(initPbIdx);
                if (initPb.learnt) {
                    bumpPbActivity(initPb);
                    int updatedLbd = computeLbd(initPb.lits);
                    if (updatedLbd < initPb.lbd) {
                        initPb.lbd = updatedLbd;
                    }
                }
                coeff = new HashMap<>(initPb.lits.length * 2);
                signedRhs = initPb.rhs;
                for (int i = 0; i < initPb.lits.length; i++) {
                    int lit = initPb.lits[i];
                    long w = initPb.weights[i];
                    if (lit > 0) {
                        coeff.merge(lit, w, Long::sum);
                    } else {
                        coeff.merge(-lit, -w, Long::sum);
                        signedRhs -= w;
                    }
                }
            }

            int trailIdx = trailSize - 1;
            int maxResSteps = 128;
            for (int resStep = 0; resStep < maxResSteps; resStep++) {
                step();
                // Normalize/saturate/GCD-reduce current PB constraint C
                long adjRhs = signedRhs;
                long maxSum = 0L;
                for (var e : coeff.entrySet()) {
                    long c = e.getValue();
                    if (c < 0L) {
                        adjRhs += (-c);
                    }
                    maxSum += Math.abs(c);
                }
                if (adjRhs <= 0L) {
                    return null; // Should never happen for conflicting C
                }
                // Saturate & GCD-divide in normalized positive-literal form
                long g = 0L;
                for (var it = coeff.entrySet().iterator(); it.hasNext(); ) {
                    var e = it.next();
                    long absC = Math.abs(e.getValue());
                    if (absC == 0L) {
                        it.remove();
                        continue;
                    }
                    long sat = Math.min(absC, adjRhs);
                    if (sat != absC) {
                        long diff = absC - sat;
                        if (e.getValue() < 0L) {
                            signedRhs += diff;
                        }
                        e.setValue(e.getValue() > 0L ? sat : -sat);
                    }
                    g = gcdLong(g, sat);
                }
                // Recompute adjRhs & maxSum accurately after saturation
                adjRhs = signedRhs;
                for (var e : coeff.entrySet()) {
                    if (e.getValue() < 0L) {
                        adjRhs += (-e.getValue());
                    }
                }
                if (g > 1L) {
                    long newAdjRhs = Math.ceilDiv(adjRhs, g);
                    long newSignedRhs = newAdjRhs;
                    for (var e : coeff.entrySet()) {
                        long div = e.getValue() > 0L ? (e.getValue() / g) : -(Math.abs(e.getValue()) / g);
                        e.setValue(div);
                        if (div < 0L) {
                            newSignedRhs -= (-div);
                        }
                    }
                    signedRhs = newSignedRhs;
                    adjRhs = newAdjRhs;
                }

                // Check maxSum and safe int bounds
                maxSum = 0L;
                for (long c : coeff.values()) {
                    long absC = Math.abs(c);
                    if (absC > Integer.MAX_VALUE / 4) {
                        return null;
                    }
                    maxSum += absC;
                }
                if (maxSum < adjRhs) {
                    return new PbConflictOutcome(0, true, true, 0, new int[0], new int[0], 1L);
                }

                // Check if C is asserting at btLevel (highest level < decisionLevel among falsified literals)
                int btLevel = 0;
                long falsifiedBelowDecision = 0L;
                long falsifiedAll = 0L;
                int bestAssertLit = 0;
                long bestAssertWeight = -1L;
                int decisionLevelFalsifiedCount = 0;

                for (var e : coeff.entrySet()) {
                    int v = e.getKey();
                    long c = e.getValue();
                    int lit = c > 0L ? v : -v;
                    long w = Math.abs(c);
                    int lv = litValue(lit);
                    if (lv == -1) {
                        falsifiedAll += w;
                        int lvl = level[v];
                        if (lvl < decisionLevel) {
                            falsifiedBelowDecision += w;
                            if (lvl > btLevel) {
                                btLevel = lvl;
                            }
                        } else {
                            decisionLevelFalsifiedCount++;
                            if (w > bestAssertWeight) {
                                bestAssertWeight = w;
                                bestAssertLit = lit;
                            }
                        }
                    } else if (lv == 0 && level[v] == 0) {
                        // unassigned
                    }
                }

                if (maxSum - falsifiedAll >= adjRhs) {
                    // Constraint is no longer conflicting on current trail -> abort to clausal 1-UIP
                    return null;
                }

                long slackAtBt = maxSum - falsifiedBelowDecision;
                if (slackAtBt < adjRhs) {
                    // Already conflicting at btLevel (e.g. btLevel <= maxAssumptionDecisionLevel)!
                    return new PbConflictOutcome(btLevel, true, true, 0, new int[0], new int[0], 1L);
                }
                if (decisionLevelFalsifiedCount >= 1 && bestAssertWeight > slackAtBt - adjRhs) {
                    // Asserting at btLevel! Build sorted InternalPb or clause
                    int count = coeff.size();
                    int[] outLits = new int[count];
                    int[] outWeights = new int[count];
                    int idx = 0;
                    boolean allWeightOne = (adjRhs == 1L);
                    for (var e : coeff.entrySet()) {
                        long c = e.getValue();
                        int w = (int) Math.abs(c);
                        outLits[idx] = c > 0L ? e.getKey() : -e.getKey();
                        outWeights[idx] = w;
                        if (w != 1) allWeightOne = false;
                        idx++;
                    }
                    // Sort descending by weight, placing bestAssertLit at index 0 for clausal compatibility
                    Integer[] order = new Integer[count];
                    for (int i = 0; i < count; i++) order[i] = i;
                    final int assertL = bestAssertLit;
                    final long finalAdjRhs = adjRhs;
                    Arrays.sort(order, (a, b) -> {
                        if (finalAdjRhs == 1L) {
                            if (outLits[a] == assertL) return -1;
                            if (outLits[b] == assertL) return 1;
                        }
                        int cmp = Integer.compare(outWeights[b], outWeights[a]);
                        return cmp != 0 ? cmp : Integer.compare(outLits[a], outLits[b]);
                    });
                    int[] sortedLits = new int[count];
                    int[] sortedW = new int[count];
                    for (int i = 0; i < count; i++) {
                        sortedLits[i] = outLits[order[i]];
                        sortedW[i] = outWeights[order[i]];
                    }
                    if (allWeightOne && adjRhs == 1L) {
                        if (sortedLits.length > 2) {
                            int maxPos = 1;
                            int maxLvl = -1;
                            for (int i = 1; i < sortedLits.length; i++) {
                                int lvl = level[Math.abs(sortedLits[i])];
                                if (lvl > maxLvl) {
                                    maxLvl = lvl;
                                    maxPos = i;
                                }
                            }
                            if (maxPos != 1) {
                                int tmp = sortedLits[1];
                                sortedLits[1] = sortedLits[maxPos];
                                sortedLits[maxPos] = tmp;
                            }
                        }
                        return new PbConflictOutcome(btLevel, false, true, sortedLits[0], sortedLits, sortedW, 1L);
                    }
                    return new PbConflictOutcome(btLevel, false, false, bestAssertLit, sortedLits, sortedW, adjRhs);
                }

                // Find latest falsified literal p at decisionLevel on trail whose negation -p appears in C
                int p = 0;
                while (trailIdx >= 0) {
                    int cand = trail[trailIdx--];
                    int cv = Math.abs(cand);
                    if (level[cv] < decisionLevel) {
                        return null; // Reached below decisionLevel without becoming asserting
                    }
                    long cVal = coeff.getOrDefault(cv, 0L);
                    // cand = +cv => falsified literal in C is -cv (cVal < 0); cand = -cv => +cv (cVal > 0)
                    if ((cand > 0 && cVal < 0L) || (cand < 0 && cVal > 0L)) {
                        p = cand;
                        break;
                    }
                }
                if (p == 0) {
                    return null;
                }
                int pv = Math.abs(p);
                int cRef = reason[pv];
                if (cRef == -1) {
                    return null; // Hit decision literal without asserting
                }
                long wC = Math.abs(coeff.get(pv));
                bumpActivity(pv);

                // Load reason R for +p and perform RoundingSat weaken + divide by w_R
                int[] rLits;
                int[] rWeights;
                long rRhs;
                if (cRef >= 0) {
                    int[] cl = clauses.get(cRef);
                    rLits = cl;
                    rWeights = new int[cl.length];
                    Arrays.fill(rWeights, 1);
                    rRhs = 1L;
                } else {
                    InternalPb rPb = pbConstraints.get(-(cRef + 2));
                    if (rPb.learnt) {
                        bumpPbActivity(rPb);
                        int updatedLbd = computeLbd(rPb.lits);
                        if (updatedLbd < rPb.lbd) {
                            rPb.lbd = updatedLbd;
                        }
                    }
                    rLits = rPb.lits;
                    rWeights = rPb.weights;
                    rRhs = rPb.rhs;
                }

                long wR = 0L;
                for (int i = 0; i < rLits.length; i++) {
                    if (rLits[i] == p) {
                        wR = rWeights[i];
                        break;
                    }
                }
                if (wR <= 0L) {
                    return null;
                }

                // Weaken all non-pivot literals not already falsified strictly before p on the trail
                // (preserving the conflict invariant across the trail prefix before p), then divide by wR.
                int pTrailPos = trailPos[pv];
                long divRhs = rRhs;
                var scaledR = new HashMap<Integer, Long>(rLits.length * 2);
                long divSignedRhs;
                if (wR == 1L) {
                    divSignedRhs = divRhs;
                    for (int i = 0; i < rLits.length; i++) {
                        int lit = rLits[i];
                        long w = rWeights[i];
                        if (lit > 0) {
                            scaledR.merge(lit, w, Long::sum);
                        } else {
                            scaledR.merge(-lit, -w, Long::sum);
                            divSignedRhs -= w;
                        }
                    }
                } else {
                    long adjRRhs = rRhs;
                    for (int i = 0; i < rLits.length; i++) {
                        int lit = rLits[i];
                        long w = rWeights[i];
                        boolean falsifiedBeforeP = litValue(lit) == -1 && trailPos[Math.abs(lit)] < pTrailPos;
                        if (lit != p && !falsifiedBeforeP) {
                            long rem = w % wR;
                            w -= rem;
                            adjRRhs -= rem;
                        }
                    }
                    if (adjRRhs <= 0L) {
                        return null;
                    }
                    divRhs = Math.ceilDiv(adjRRhs, wR);
                    divSignedRhs = divRhs;
                    for (int i = 0; i < rLits.length; i++) {
                        int lit = rLits[i];
                        long w = rWeights[i];
                        boolean falsifiedBeforeP = litValue(lit) == -1 && trailPos[Math.abs(lit)] < pTrailPos;
                        if (lit != p && !falsifiedBeforeP) {
                            w -= (w % wR);
                        }
                        if (w <= 0L) continue;
                        long dw = Math.ceilDiv(w, wR);
                        if (lit > 0) {
                            scaledR.merge(lit, dw, Long::sum);
                        } else {
                            scaledR.merge(-lit, -dw, Long::sum);
                            divSignedRhs -= dw;
                        }
                    }
                }

                // Add wC * R' into C (p cancels automatically: coeff[pv] goes to 0)
                try {
                    signedRhs = Math.addExact(signedRhs, Math.multiplyExact(wC, divSignedRhs));
                    for (var re : scaledR.entrySet()) {
                        long delta = Math.multiplyExact(wC, re.getValue());
                        long next = Math.addExact(coeff.getOrDefault(re.getKey(), 0L), delta);
                        if (next == 0L) {
                            coeff.remove(re.getKey());
                        } else {
                            coeff.put(re.getKey(), next);
                        }
                    }
                } catch (ArithmeticException overflow) {
                    return null;
                }
            }
            return null;
        }

        private static long gcdLong(long a, long b) {
            while (b != 0L) {
                long t = a % b;
                a = b;
                b = t;
            }
            return a;
        }

        private int computeLbd(int[] clause) {
            if (++lbdEpoch == Integer.MAX_VALUE) {
                Arrays.fill(lbdStamp, 0);
                lbdEpoch = 1;
            }
            int lbd = 0;
            for (int lit : clause) {
                int lvl = level[Math.abs(lit)];
                if (lvl > 0 && lbdStamp[lvl] != lbdEpoch) {
                    lbdStamp[lvl] = lbdEpoch;
                    lbd++;
                }
            }
            return lbd;
        }

        private int[] analyzeConflict(int conflictRef, int[] outMeta) {
            int cRef = conflictRef;
            int p = 0;
            int counter = 0;
            int trailIdx = trailSize - 1;
            var learned = new ArrayList<Integer>(8);
            learned.add(0); // slot 0 reserved for 1-UIP literal

            do {
                step();
                if (cRef >= 0) {
                    int[] c = clauses.get(cRef);
                    if (clauseLearnt[cRef]) {
                        bumpClauseActivity(cRef);
                        int updatedLbd = computeLbd(c);
                        if (updatedLbd < clauseLbd[cRef]) {
                            clauseLbd[cRef] = updatedLbd;
                        }
                    }
                    int start = (p == 0) ? 0 : 1;
                    for (int j = start; j < c.length; j++) {
                        int lit = c[j];
                        int v = Math.abs(lit);
                        int lvl = level[v];
                        if (!seenMark[v] && lvl > 0) {
                            bumpActivity(v);
                            seenMark[v] = true;
                            if (lvl == decisionLevel) {
                                counter++;
                            } else {
                                learned.add(lit);
                            }
                        }
                    }
                } else {
                    int pbIdx = -(cRef + 2);
                    int[] pbReason = explainPbReason(pbIdx, p);
                    for (int lit : pbReason) {
                        int v = Math.abs(lit);
                        int lvl = level[v];
                        if (!seenMark[v] && lvl > 0) {
                            bumpActivity(v);
                            seenMark[v] = true;
                            if (lvl == decisionLevel) {
                                counter++;
                            } else {
                                learned.add(lit);
                            }
                        }
                    }
                }
                while (trailIdx >= 0 && !seenMark[Math.abs(trail[trailIdx])]) {
                    trailIdx--;
                }
                if (trailIdx < 0) {
                    break;
                }
                p = trail[trailIdx--];
                int pv = Math.abs(p);
                seenMark[pv] = false;
                counter--;
                cRef = reason[pv];
            } while (counter > 0 && cRef != -1);

            learned.set(0, -p);
            int[] out = new int[learned.size()];
            int btLevel = 0;
            int maxPos = 1;
            for (int i = 0; i < learned.size(); i++) {
                int l = learned.get(i);
                out[i] = l;
                seenMark[Math.abs(l)] = false;
                if (i >= 1) {
                    int lvl = level[Math.abs(l)];
                    if (lvl > btLevel) {
                        btLevel = lvl;
                        maxPos = i;
                    }
                }
            }
            if (out.length > 2 && maxPos != 1) {
                int tmp = out[1];
                out[1] = out[maxPos];
                out[maxPos] = tmp;
            }
            int lbd = computeLbd(out);
            decayActivities();
            outMeta[0] = btLevel;
            outMeta[1] = lbd;
            return out;
        }

        private void decayActivities() {
            varInc /= VSIDS_DECAY;
            if (varInc > VSIDS_RESCALE_LIMIT) {
                rescaleActivity();
            }
            clauseInc /= CLAUSE_DECAY;
            if (clauseInc > CLAUSE_RESCALE_LIMIT) {
                rescaleClauseActivity();
            }
            pbInc /= CLAUSE_DECAY;
            if (pbInc > CLAUSE_RESCALE_LIMIT) {
                rescalePbActivity();
            }
        }

        private void bumpPbActivity(InternalPb pb) {
            pb.activity += pbInc;
            if (pb.activity > CLAUSE_RESCALE_LIMIT) {
                rescalePbActivity();
            }
        }

        private void rescalePbActivity() {
            double inv = 1.0 / CLAUSE_RESCALE_LIMIT;
            for (InternalPb pb : pbConstraints) {
                if (pb.learnt) {
                    pb.activity *= inv;
                }
            }
            pbInc *= inv;
        }

        private void reduceLearnedPbConstraints() {
            int oldCount = pbConstraints.size();
            boolean[] locked = new boolean[oldCount];
            for (int t = 0; t < trailSize; t++) {
                int r = reason[Math.abs(trail[t])];
                if (r < -1) {
                    int pbIdx = -(r + 2);
                    if (pbIdx >= 0 && pbIdx < oldCount) {
                        locked[pbIdx] = true;
                    }
                }
            }

            int candCount = 0;
            for (int i = 0; i < oldCount; i++) {
                step();
                InternalPb pb = pbConstraints.get(i);
                if (pb.learnt && pb.lbd > GLUE_LBD_LIMIT && !locked[i]) {
                    candCount++;
                }
            }
            if (candCount == 0) {
                learntPbBudget = Math.max(learntPbBudget, learntPbCount) + LEARNT_BUDGET_INCREMENT;
                return;
            }

            Integer[] candidates = new Integer[candCount];
            int ci = 0;
            for (int i = 0; i < oldCount; i++) {
                InternalPb pb = pbConstraints.get(i);
                if (pb.learnt && pb.lbd > GLUE_LBD_LIMIT && !locked[i]) {
                    candidates[ci++] = i;
                }
            }
            Arrays.sort(candidates, (a, b) -> {
                InternalPb pa = pbConstraints.get(a);
                InternalPb pb = pbConstraints.get(b);
                int cmp = Integer.compare(pb.lbd, pa.lbd);
                if (cmp != 0) return cmp;
                cmp = Integer.compare(pb.lits.length, pa.lits.length);
                if (cmp != 0) return cmp;
                cmp = Double.compare(pa.activity, pb.activity);
                if (cmp != 0) return cmp;
                return Integer.compare(a, b);
            });

            int toRemove = Math.max(1, candCount / 2);
            boolean[] remove = new boolean[oldCount];
            for (int i = 0; i < toRemove; i++) {
                remove[candidates[i]] = true;
            }

            int[] oldToNew = new int[oldCount];
            Arrays.fill(oldToNew, -1);
            int newCount = 0;
            for (int oldIdx = 0; oldIdx < oldCount; oldIdx++) {
                if (remove[oldIdx]) {
                    continue;
                }
                oldToNew[oldIdx] = newCount;
                if (newCount != oldIdx) {
                    pbConstraints.set(newCount, pbConstraints.get(oldIdx));
                }
                newCount++;
            }
            pbConstraints.subList(newCount, oldCount).clear();
            learntPbCount -= toRemove;
            totalPrunedClauses += toRemove;

            for (int v = 1; v <= numVars; v++) {
                int r = reason[v];
                if (r < -1) {
                    int oldPbIdx = -(r + 2);
                    int mapped = oldToNew[oldPbIdx];
                    if (mapped < 0) {
                        throw new IllegalStateException("Removed locked reason PB constraint " + oldPbIdx);
                    }
                    reason[v] = -(mapped + 2);
                }
            }

            int watchLen = (numVars + 1) * 2;
            for (int w = 2; w < watchLen; w++) {
                IntList idsList = pbWatchIds[w];
                IntList weightsList = pbWatchWeights[w];
                int write = 0;
                for (int r = 0; r < idsList.size; r++) {
                    int mapped = oldToNew[idsList.data[r]];
                    if (mapped >= 0) {
                        idsList.data[write] = mapped;
                        weightsList.data[write] = weightsList.data[r];
                        write++;
                    }
                }
                idsList.size = write;
                weightsList.size = write;
            }

            learntPbBudget = Math.max(learntPbBudget, learntPbCount) + LEARNT_BUDGET_INCREMENT;
        }

        private void reduceLearnedClauses() {
            int oldCount = clauses.size();
            boolean[] locked = new boolean[oldCount];
            for (int t = 0; t < trailSize; t++) {
                int r = reason[Math.abs(trail[t])];
                if (r >= 0) {
                    locked[r] = true;
                }
            }

            int candCount = 0;
            for (int i = 0; i < oldCount; i++) {
                step();
                if (clauseLearnt[i] && clauseLbd[i] > GLUE_LBD_LIMIT && !locked[i]) {
                    candCount++;
                }
            }
            totalClauseReductions++;
            if (candCount == 0) {
                learntBudget = Math.max(learntBudget, learntCount) + LEARNT_BUDGET_INCREMENT;
                return;
            }

            Integer[] candidates = new Integer[candCount];
            int ci = 0;
            for (int i = 0; i < oldCount; i++) {
                if (clauseLearnt[i] && clauseLbd[i] > GLUE_LBD_LIMIT && !locked[i]) {
                    candidates[ci++] = i;
                }
            }
            // Deterministic total order: prune worst (highest LBD, longest, lowest activity, lowest index) first
            Arrays.sort(candidates, (a, b) -> {
                int ia = a;
                int ib = b;
                int cmp = Integer.compare(clauseLbd[ib], clauseLbd[ia]);
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Integer.compare(clauses.get(ib).length, clauses.get(ia).length);
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(clauseActivity[ia], clauseActivity[ib]);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(ia, ib);
            });

            int toRemove = Math.max(1, candCount / 2);
            boolean[] remove = new boolean[oldCount];
            for (int i = 0; i < toRemove; i++) {
                remove[candidates[i]] = true;
            }

            int[] oldToNew = new int[oldCount];
            Arrays.fill(oldToNew, -1);
            int newCount = 0;
            for (int oldIdx = 0; oldIdx < oldCount; oldIdx++) {
                if (remove[oldIdx]) {
                    continue;
                }
                oldToNew[oldIdx] = newCount;
                if (newCount != oldIdx) {
                    clauses.set(newCount, clauses.get(oldIdx));
                    clauseLearnt[newCount] = clauseLearnt[oldIdx];
                    clauseLbd[newCount] = clauseLbd[oldIdx];
                    clauseActivity[newCount] = clauseActivity[oldIdx];
                }
                newCount++;
            }
            clauses.subList(newCount, oldCount).clear();
            learntCount -= toRemove;
            totalPrunedClauses += toRemove;

            for (int v = 1; v <= numVars; v++) {
                int r = reason[v];
                if (r >= 0) {
                    int mapped = oldToNew[r];
                    if (mapped < 0) {
                        throw new IllegalStateException("Removed locked reason clause " + r);
                    }
                    reason[v] = mapped;
                }
            }

            int watchLen = (numVars + 1) * 2;
            for (int w = 2; w < watchLen; w++) {
                IntList ws = watches[w];
                int write = 0;
                for (int r = 0; r < ws.size; r++) {
                    int mapped = oldToNew[ws.data[r]];
                    if (mapped >= 0) {
                        ws.data[write++] = mapped;
                    }
                }
                ws.size = write;
            }

            learntBudget = Math.max(learntBudget, learntCount) + LEARNT_BUDGET_INCREMENT;
        }

        private void bumpActivity(int v) {
            activity[v] += varInc;
            if (activity[v] > VSIDS_RESCALE_LIMIT) {
                rescaleActivity();
            } else if (heapPos[v] >= 0) {
                heapSiftUp(heapPos[v]);
            }
        }

        private void rescaleActivity() {
            double inv = 1.0 / VSIDS_RESCALE_LIMIT;
            for (int i = 1; i <= numVars; i++) {
                activity[i] *= inv;
            }
            varInc *= inv;
            heapRebuild();
        }

        private void bumpClauseActivity(int cIdx) {
            clauseActivity[cIdx] += clauseInc;
            if (clauseActivity[cIdx] > CLAUSE_RESCALE_LIMIT) {
                rescaleClauseActivity();
            }
        }

        private void rescaleClauseActivity() {
            double inv = 1.0 / CLAUSE_RESCALE_LIMIT;
            int n = clauses.size();
            for (int i = 0; i < n; i++) {
                if (clauseLearnt[i]) {
                    clauseActivity[i] *= inv;
                }
            }
            clauseInc *= inv;
        }

        private int pickBranchVar() {
            while (heapSize > 0) {
                step();
                int v = heapPopMax();
                if (values[v] == 0) {
                    return v;
                }
            }
            return 0;
        }
    }
}
