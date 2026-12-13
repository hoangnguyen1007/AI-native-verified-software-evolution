package com.evolution.analysis.assessment.v2;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Unit & contract tests for WP4.2 QMOOD 11-property model and Non-Regression Guard. */
class QmoodQualityModelTest {

    @Test
    void computesDeterministic11PropertiesAnd6AttributesAndHandlesEmptyInput() {
        var empty = QmoodQualityModel.compute(List.of(), 0, 100.0);
        assertEquals(0.0, empty.properties().dsc());
        assertEquals(0.0, empty.attributes().understandability());

        var classes = List.of(
                new QmoodQualityModel.ClassMetricProfile("com.acme.OrderService", 0, 4, 4, 2, 0.75, 2, 0, 6, 0, 3, 6, true),
                new QmoodQualityModel.ClassMetricProfile("com.acme.BillingHelper", 1, 2, 2, 1, 0.85, 1, 2, 6, 1, 2, 4, false));
        var snap1 = QmoodQualityModel.compute(classes, 0, 88.5);
        var snap2 = QmoodQualityModel.compute(List.of(classes.get(1), classes.get(0)), 0, 88.5);

        assertEquals(snap1.digest(), snap2.digest(), "I2: QMOOD snapshot must be order-independent & bit-identical");
        assertEquals(2.0, snap1.properties().dsc());
        assertEquals(1.0, snap1.properties().noh());
        assertEquals(1.0, snap1.properties().dam());
        assertEquals(11, snap1.properties().toView().size());
        assertEquals(6, snap1.attributes().toView().size());
    }

    @Test
    void blocksRefAgentStyleUnderstandabilityRegressionAndSccCycleIncrease() {
        var before = QmoodQualityModel.compute(List.of(
                new QmoodQualityModel.ClassMetricProfile("com.acme.Core", 0, 3, 3, 2, 0.80, 1, 0, 5, 0, 3, 5, false)),
                1, 82.0);
        // Simulate RefAgent over-fragmentation exploding class count, coupling & method count (-14%+ Understandability drop)
        var degradedAfter = QmoodQualityModel.compute(List.of(
                new QmoodQualityModel.ClassMetricProfile("com.acme.Core", 2, 1, 4, 7, 0.25, 4, 2, 14, 4, 6, 12, false),
                new QmoodQualityModel.ClassMetricProfile("com.acme.CoreHelper1", 2, 0, 3, 6, 0.20, 3, 2, 10, 3, 5, 8, false),
                new QmoodQualityModel.ClassMetricProfile("com.acme.CoreHelper2", 2, 0, 3, 6, 0.20, 3, 2, 10, 3, 5, 8, false)),
                2, 74.0);

        var guard = QmoodQualityModel.evaluateNonRegression(before, degradedAfter);
        assertFalse(guard.passed());
        assertTrue(guard.understandabilityDeltaPercent() < QmoodQualityModel.DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT);
        assertTrue(guard.violations().stream().anyMatch(v -> v.startsWith("QMOOD_UNDERSTANDABILITY_REGRESSION")));
        assertTrue(guard.violations().stream().anyMatch(v -> v.startsWith("SCC_CYCLE_REGRESSION")));

        // Clean decomposition improving cohesion & reducing coupling + keeping SCC non-increasing passes
        var cleanAfter = QmoodQualityModel.compute(List.of(
                new QmoodQualityModel.ClassMetricProfile("com.acme.Core", 0, 3, 3, 1, 0.92, 1, 0, 4, 0, 3, 4, false)),
                0, 91.0);
        var okGuard = QmoodQualityModel.evaluateNonRegression(before, cleanAfter);
        assertTrue(okGuard.passed(), () -> "Expected pass, got: " + okGuard.violations());
        assertTrue(okGuard.understandabilityDeltaPercent() >= QmoodQualityModel.DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT);
    }

    @Test
    void fromGraphContextComputesOrderIndependentDccAndServiceReportsRealTarjanSccCounts() {
        var snap = new com.evolution.analysis.contract.identity.SnapshotIdentity("snapshot:sha256:" + "1".repeat(64));
        String ctxId = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("ctx", List.of("qmood-test"));
        String tA = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("type", List.of("com.acme.A"));
        String tB = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("type", List.of("com.acme.B"));
        String mA = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.A#m"));
        String mB = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.B#m"));
        var ctxEv = com.evolution.analysis.graph.GraphEvidence.capture(
                "analysis.manifest", java.util.Map.of("context", ctxId));
        var nodeAEv = com.evolution.analysis.graph.GraphEvidence.capture(
                "java.declaration", java.util.Map.of("entity", java.util.Map.of("qualifiedName", "com.acme.A")));
        var nodeBEv = com.evolution.analysis.graph.GraphEvidence.capture(
                "java.declaration", java.util.Map.of("entity", java.util.Map.of("qualifiedName", "com.acme.B")));
        var ctx = new com.evolution.analysis.graph.KnowledgeGraph.Context(ctxId, snap, java.util.Optional.empty(), ctxEv.identity());
        var nA = new com.evolution.analysis.graph.KnowledgeGraph.Node(tA, ctxId, "TYPE", List.of(nodeAEv.identity()));
        var nB = new com.evolution.analysis.graph.KnowledgeGraph.Node(tB, ctxId, "TYPE", List.of(nodeBEv.identity()));
        var mANode = new com.evolution.analysis.graph.KnowledgeGraph.Node(mA, ctxId, "METHOD", List.of(nodeAEv.identity()));
        var mBNode = new com.evolution.analysis.graph.KnowledgeGraph.Node(mB, ctxId, "METHOD", List.of(nodeBEv.identity()));
        var callEdge = new com.evolution.analysis.graph.KnowledgeGraph.Edge(
                com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("edge", List.of("call", mA, mB)),
                ctxId, "java.calls", mA,
                new com.evolution.analysis.graph.KnowledgeGraph.Target(
                        com.evolution.analysis.graph.KnowledgeGraph.TargetState.RESOLVED, List.of(mB), java.util.Optional.empty()),
                List.of(nodeAEv.identity()), java.util.Optional.empty());
        var declA = new com.evolution.analysis.graph.KnowledgeGraph.Edge(
                com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("edge", List.of("decl", tA, mA)),
                ctxId, "graph.declares", tA,
                new com.evolution.analysis.graph.KnowledgeGraph.Target(
                        com.evolution.analysis.graph.KnowledgeGraph.TargetState.RESOLVED, List.of(mA), java.util.Optional.empty()),
                List.of(nodeAEv.identity()), java.util.Optional.empty());
        var declB = new com.evolution.analysis.graph.KnowledgeGraph.Edge(
                com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("edge", List.of("decl", tB, mB)),
                ctxId, "graph.declares", tB,
                new com.evolution.analysis.graph.KnowledgeGraph.Target(
                        com.evolution.analysis.graph.KnowledgeGraph.TargetState.RESOLVED, List.of(mB), java.util.Optional.empty()),
                List.of(nodeBEv.identity()), java.util.Optional.empty());
        // Put java.calls BEFORE graph.declares to verify two-pass coupling calculation
        var g1 = new com.evolution.analysis.graph.KnowledgeGraph(
                snap, List.of(ctx), List.of(nA, nB, mANode, mBNode), List.of(callEdge, declA, declB), List.of(ctxEv, nodeAEv, nodeBEv));
        var g2 = new com.evolution.analysis.graph.KnowledgeGraph(
                snap, List.of(ctx), List.of(nA, nB, mANode, mBNode), List.of(declA, declB, callEdge), List.of(ctxEv, nodeAEv, nodeBEv));

        var q1 = QmoodQualityModel.fromGraphContext(g1, ctxId, 0, 90.0);
        var q2 = QmoodQualityModel.fromGraphContext(g2, ctxId, 0, 90.0);
        assertEquals(0.5, q1.properties().dcc(), "Type tA couples to tB across member call mA->mB (mean DCC=1/2=0.5)");
        assertEquals(q1.digest(), q2.digest(), "I2: QMOOD DCC must be independent of edge ordering");

        // Verify ArchitectureAssessmentV2Service.assessQmood & buildMetricsOnlyBrief report REAL Tarjan SCC counts > 0 on a cyclic graph
        var cyclicFx = new ArchitectureAssessmentV2ServiceTest.GraphBuilder();
        cyclicFx.type("com.acme.a", "Alpha", "CLASS", false, 4);
        cyclicFx.type("com.acme.b", "Beta", "CLASS", false, 4);
        cyclicFx.edge("Alpha", "Beta");
        cyclicFx.edge("Beta", "Alpha");
        var queries = new com.evolution.analysis.query.ArchitectureQueryService(cyclicFx.graph());
        var svc = new ArchitectureAssessmentV2Service();
        var qmoodCyclic = svc.assessQmood(queries, cyclicFx.context);
        var briefCyclic = svc.buildMetricsOnlyBrief(queries, cyclicFx.context);
        assertTrue(qmoodCyclic.sccCycleCount() >= 2,
                "Cyclic Alpha<->Beta across 2 packages must report real Tarjan package+type SCC cycles >= 2, got " + qmoodCyclic.sccCycleCount());
        assertEquals(qmoodCyclic.sccCycleCount(), briefCyclic.sccCycleCount());
        assertTrue(briefCyclic.meanCoupling() > 0.0, "Mean coupling must be positive on cyclic graph");
    }

    @Test
    void fromGraphContextComputesRealDamCamCisMfaAndNopFromDeclarationEvidence() {
        var snap = new com.evolution.analysis.contract.identity.SnapshotIdentity("snapshot:sha256:" + "2".repeat(64));
        String ctxId = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("ctx", List.of("qmood-real-ast"));
        String baseId = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("type", List.of("com.acme.Base"));
        String subId = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("type", List.of("com.acme.Sub"));
        String baseM1 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.Base#compute"));
        String baseM2 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.Base#inheritedOnly"));
        String subF1 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("field", List.of("com.acme.Sub#secret"));
        String subF2 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("field", List.of("com.acme.Sub#exposed"));
        String subM1 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.Sub#compute"));
        String subM2 = com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("method", List.of("com.acme.Sub#helper"));

        var ctxEv = com.evolution.analysis.graph.GraphEvidence.capture("analysis.manifest", java.util.Map.of("context", ctxId));
        var baseEv = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Base"), "spelling", "public class Base {}"));
        var subEv = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Sub"), "spelling", "public class Sub extends Base {}"));
        var bm1Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Base#compute",
                        "canonicalName", "java:v1:[\"method\",[\"type\",\"com.acme\",\"Base\"],\"compute\",[\"String\"]]"),
                "spelling", "public abstract String compute(String x);"));
        var bm2Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Base#inheritedOnly",
                        "canonicalName", "java:v1:[\"method\",[\"type\",\"com.acme\",\"Base\"],\"inheritedOnly\",[\"int\"]]"),
                "spelling", "private void inheritedOnly(int count) {}"));
        var sf1Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Sub#secret"), "spelling", "private final Base secret = null;"));
        var sf2Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Sub#exposed"), "spelling", "public int exposed = 2;"));
        var sm1Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Sub#compute",
                        "canonicalName", "java:v1:[\"method\",[\"type\",\"com.acme\",\"Sub\"],\"compute\",[\"String\"]]"),
                "spelling", "@Override public String compute(String x) { return x; }"));
        var sm2Ev = com.evolution.analysis.graph.GraphEvidence.capture("java.declaration", java.util.Map.of(
                "entity", java.util.Map.of("qualifiedName", "com.acme.Sub#helper",
                        "canonicalName", "java:v1:[\"method\",[\"type\",\"com.acme\",\"Sub\"],\"helper\",[\"Long\"]]"),
                "spelling", "private int helper(Long id) { return 0; }"));

        var ctx = new com.evolution.analysis.graph.KnowledgeGraph.Context(ctxId, snap, java.util.Optional.empty(), ctxEv.identity());
        var nodes = List.of(
                new com.evolution.analysis.graph.KnowledgeGraph.Node(baseId, ctxId, "CLASS", List.of(baseEv.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(subId, ctxId, "CLASS", List.of(subEv.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(baseM1, ctxId, "METHOD", List.of(bm1Ev.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(baseM2, ctxId, "METHOD", List.of(bm2Ev.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(subF1, ctxId, "FIELD", List.of(sf1Ev.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(subF2, ctxId, "FIELD", List.of(sf2Ev.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(subM1, ctxId, "METHOD", List.of(sm1Ev.identity())),
                new com.evolution.analysis.graph.KnowledgeGraph.Node(subM2, ctxId, "METHOD", List.of(sm2Ev.identity())));
        var edges = List.of(
                declEdge(ctxId, baseId, baseM1, baseEv),
                declEdge(ctxId, baseId, baseM2, baseEv),
                declEdge(ctxId, subId, subF1, subEv),
                declEdge(ctxId, subId, subF2, subEv),
                declEdge(ctxId, subId, subM1, subEv),
                declEdge(ctxId, subId, subM2, subEv),
                new com.evolution.analysis.graph.KnowledgeGraph.Edge(
                        com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("edge", List.of("ext", subId, baseId)),
                        ctxId, "java.extends", subId,
                        new com.evolution.analysis.graph.KnowledgeGraph.Target(
                                com.evolution.analysis.graph.KnowledgeGraph.TargetState.RESOLVED, List.of(baseId), java.util.Optional.empty()),
                        List.of(subEv.identity()), java.util.Optional.empty()));
        var g = new com.evolution.analysis.graph.KnowledgeGraph(
                snap, List.of(ctx), nodes, edges, List.of(ctxEv, baseEv, subEv, bm1Ev, bm2Ev, sf1Ev, sf2Ev, sm1Ev, sm2Ev));

        var q = QmoodQualityModel.fromGraphContext(g, ctxId, 0, 90.0);
        // DAM: Base has 0 fields (-> 1.0), Sub has 1 private & 1 public (-> 0.5) => mean DAM = 0.75
        assertEquals(0.75, q.properties().dam(), 1e-4);
        // CIS: Base has 1 public (compute), Sub has 1 public (compute) => mean CIS = 1.0
        assertEquals(1.0, q.properties().cis(), 1e-4);
        // CAM: Base has 2 disjoint params in 2 methods -> 2 / (2*2) = 0.5; Sub has 2 disjoint params -> 0.5 => mean CAM = 0.5
        assertEquals(0.5, q.properties().cam(), 1e-4);
        // NOP: Base has 1 abstract, Sub has 1 @Override => mean NOP = 1.0
        assertEquals(1.0, q.properties().nop(), 1e-4);
        // MFA: Base has 0 inherited (0), Sub has 1 inherited out of (2 + 1) = 0.3333 => mean MFA = 0.1667
        assertEquals(0.1667, q.properties().mfa(), 1e-3);
        // MOA: Base has 0 fields (0), Sub has 1 project-typed field (Base) & 1 primitive (int) => mean MOA = 0.5
        assertEquals(0.5, q.properties().moa(), 1e-4);
    }

    private static com.evolution.analysis.graph.KnowledgeGraph.Edge declEdge(
            String ctxId, String owner, String member, com.evolution.analysis.graph.GraphEvidence ev) {
        return new com.evolution.analysis.graph.KnowledgeGraph.Edge(
                com.evolution.analysis.graph.KnowledgeGraph.derivedIdentity("edge", List.of("decl", owner, member)),
                ctxId, "graph.declares", owner,
                new com.evolution.analysis.graph.KnowledgeGraph.Target(
                        com.evolution.analysis.graph.KnowledgeGraph.TargetState.RESOLVED, List.of(member), java.util.Optional.empty()),
                List.of(ev.identity()), java.util.Optional.empty());
    }
}
