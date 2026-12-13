package com.evolution.analysis.spring.truth;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.spring.condition.*;
import java.util.*;

/** Pure Java symbolic backend delegating to the clean-room Incremental CDCL solver. */
public enum SatConfigurationReasoner implements ConfigurationReasoner {
    INSTANCE;
    @Override public SymbolicConfiguration.Answer solve(SymbolicConfiguration.Query query) {
        return IncrementalCdclReasoner.INSTANCE.solve(query);
    }
    @Override public VersionedIdentifier policy() { return IncrementalCdclReasoner.POLICY; }

    @Override
    public FiniteConfigurationEvaluation.Result enumerate(
            ConditionModel m,
            ConditionExpression.Semantics s,
            FiniteConfigurationEvaluation.Limits l) {
        return FiniteConfigurationEvaluation.evaluate(m, s, l);
    }

    @Override
    public Satisfiability satisfiability(Region region) {
        Objects.requireNonNull(region, "region");
        if (region.members().isEmpty()) {
            return region.complete() ? Satisfiability.UNSATISFIABLE : Satisfiability.UNKNOWN;
        }
        var session = new IncrementalCdclReasoner.Session(SymbolicConfiguration.Limits.defaults());
        var lits = encodeWorldUniverse(session, region.universe());
        int[] memberLits = new int[region.members().size()];
        int i = 0;
        for (WorldKey wk : region.members()) {
            memberLits[i++] = lits.get(wk);
        }
        session.addBlockingClause(memberLits);
        var ans = session.solveIncremental(ContentDigest.sha256Utf8(CanonicalJson.write(List.of("sat", region.members().size()))));
        if (ans.status() == Satisfiability.SATISFIABLE) {
            return Satisfiability.SATISFIABLE;
        }
        if (ans.status() == Satisfiability.UNSATISFIABLE) {
            return region.complete() ? Satisfiability.UNSATISFIABLE : Satisfiability.UNKNOWN;
        }
        return Satisfiability.UNKNOWN;
    }

    @Override
    public Optional<WorldKey> witness(Region region) {
        Objects.requireNonNull(region, "region");
        if (region.members().isEmpty()) {
            return Optional.empty();
        }
        var session = new IncrementalCdclReasoner.Session(SymbolicConfiguration.Limits.defaults());
        var lits = encodeWorldUniverse(session, region.universe());
        int[] memberLits = new int[region.members().size()];
        int i = 0;
        for (WorldKey wk : region.members()) {
            memberLits[i++] = lits.get(wk);
        }
        session.addBlockingClause(memberLits);
        var ans = session.solveIncremental(ContentDigest.sha256Utf8(CanonicalJson.write(List.of("witness", region.members().size()))));
        if (ans.status() != Satisfiability.SATISFIABLE) {
            return Optional.empty();
        }
        for (WorldKey wk : region.members()) {
            if (Boolean.TRUE.equals(ans.witness().get(worldVarName(wk)))) {
                return Optional.of(wk);
            }
        }
        return Optional.empty();
    }

    @Override
    public LogicalValue implies(Region antecedent, Region consequent) {
        Objects.requireNonNull(antecedent, "antecedent");
        Objects.requireNonNull(consequent, "consequent");
        var union = new TreeSet<>(antecedent.universe());
        union.addAll(consequent.universe());
        if (union.isEmpty()) {
            return antecedent.complete() && consequent.complete()
                    && antecedent.universe().equals(consequent.universe()) ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
        }
        var session = new IncrementalCdclReasoner.Session(SymbolicConfiguration.Limits.defaults());
        var lits = encodeWorldUniverse(session, union);
        var antFormula = worldDisjunction(antecedent.members());
        var conUnivFormula = worldDisjunction(consequent.universe());
        var conFormula = worldDisjunction(consequent.members());
        var counterexample = SymbolicConfiguration.and(
                antFormula, conUnivFormula, SymbolicConfiguration.not(conFormula));
        session.addRoot(counterexample);
        var ans = session.solveIncremental(ContentDigest.sha256Utf8("implies:" + lits.size()));
        if (ans.status() == Satisfiability.SATISFIABLE) {
            return LogicalValue.FALSE;
        }
        if (ans.status() == Satisfiability.UNKNOWN) {
            return LogicalValue.UNKNOWN;
        }
        return antecedent.complete() && consequent.complete()
                && antecedent.universe().equals(consequent.universe()) ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
    }

    @Override
    public LogicalValue equivalent(Region left, Region right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        var union = new TreeSet<>(left.universe());
        union.addAll(right.universe());
        if (union.isEmpty()) {
            return left.complete() && right.complete()
                    && left.universe().equals(right.universe()) ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
        }
        var session = new IncrementalCdclReasoner.Session(SymbolicConfiguration.Limits.defaults());
        var lits = encodeWorldUniverse(session, union);
        var leftExpr = worldDisjunction(left.members());
        var leftUniv = worldDisjunction(left.universe());
        var rightExpr = worldDisjunction(right.members());
        var rightUniv = worldDisjunction(right.universe());
        var diff = SymbolicConfiguration.or(
                SymbolicConfiguration.and(leftExpr, rightUniv, SymbolicConfiguration.not(rightExpr)),
                SymbolicConfiguration.and(rightExpr, leftUniv, SymbolicConfiguration.not(leftExpr)));
        session.addRoot(diff);
        var ans = session.solveIncremental(ContentDigest.sha256Utf8("equivalent:" + lits.size()));
        if (ans.status() == Satisfiability.SATISFIABLE) {
            return LogicalValue.FALSE;
        }
        if (ans.status() == Satisfiability.UNKNOWN) {
            return LogicalValue.UNKNOWN;
        }
        return left.complete() && right.complete()
                && left.universe().equals(right.universe()) ? LogicalValue.TRUE : LogicalValue.UNKNOWN;
    }

    private static Map<WorldKey, Integer> encodeWorldUniverse(
            IncrementalCdclReasoner.Session session,
            Set<WorldKey> universe) {
        var lits = new LinkedHashMap<WorldKey, Integer>(universe.size() * 2);
        int[] all = new int[universe.size()];
        int i = 0;
        for (WorldKey wk : universe) {
            int lit = session.newVariable(worldVarName(wk));
            lits.put(wk, lit);
            all[i++] = lit;
        }
        if (all.length == 1) {
            session.addBlockingClause(all[0]);
        } else if (all.length > 1) {
            session.addExactly1(all);
        }
        return lits;
    }

    private static SymbolicConfiguration.Formula worldDisjunction(Set<WorldKey> worlds) {
        if (worlds.isEmpty()) {
            return SymbolicConfiguration.FALSE;
        }
        var items = new ArrayList<SymbolicConfiguration.Formula>(worlds.size());
        for (WorldKey wk : worlds) {
            items.add(SymbolicConfiguration.variable(worldVarName(wk)));
        }
        return SymbolicConfiguration.or(items);
    }

    private static String worldVarName(WorldKey wk) {
        return "world:" + wk.value();
    }
}
