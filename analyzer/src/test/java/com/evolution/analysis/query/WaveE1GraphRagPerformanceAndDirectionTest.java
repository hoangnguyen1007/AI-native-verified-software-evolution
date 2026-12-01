package com.evolution.analysis.query;

import com.evolution.analysis.contract.assessment.AssessmentStatus;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.AnalysisIdentity;
import com.evolution.analysis.contract.identity.EntityScope;
import com.evolution.analysis.contract.identity.ModuleIdentity;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.Entity;
import com.evolution.analysis.contract.semantic.EntityKind;
import com.evolution.analysis.contract.semantic.EntityOrigin;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.contract.source.ModuleDescriptor;
import com.evolution.analysis.contract.source.SourceClassification;
import com.evolution.analysis.contract.source.SourceDocument;
import com.evolution.analysis.contract.source.SourceSpan;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.query.GraphComposeQuery.*;
import com.evolution.analysis.query.SymbolEgoGraphExtractor.Request;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class WaveE1GraphRagPerformanceAndDirectionTest {

    @Test
    void composeQueryExecutesUnder50MsOn50000NodeGraphAndSupportsOutInBothDirections() {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-e1-perf.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave-e1-50k-snap"));
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("wave-e1-50k-mod");
        String ctx = analysis.value();
        var modDesc = ModuleDescriptor.create(repo, "core", ".");
        var modId = modDesc.identity();

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", modId, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", modDesc);
        var evidence = new ArrayList<GraphEvidence>(List.of(snapEv, manEv, modEv));

        var nodes = new ArrayList<KnowledgeGraph.Node>(50_010);
        var edges = new ArrayList<KnowledgeGraph.Edge>(50_010);
        nodes.add(new KnowledgeGraph.Node(modId.value(), ctx, "MODULE", List.of(modEv.identity())));

        var doc = SourceDocument.create(repo, modDesc, "src/main/java/com/acme/Anchor.java",
                ContentDigest.sha256Utf8("class AnchorController {} class AnchorService {} class AnchorRepo {}"),
                SourceClassification.MAIN);
        var docEv = GraphEvidence.capture("source.document", doc);
        evidence.add(docEv);
        nodes.add(new KnowledgeGraph.Node(doc.identity().value(), ctx, "SOURCE_DOCUMENT", List.of(docEv.identity())));

        String[] anchorNames = {"AnchorController", "AnchorService", "AnchorRepo"};
        var anchorIds = new LinkedHashMap<String, String>();
        for (int i = 0; i < anchorNames.length; i++) {
            String name = anchorNames[i];
            var entity = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modId), EntityKind.TYPE,
                    JavaSymbolName.topLevelType("com.acme.anchor", name).canonicalName(),
                    Optional.of(new SourceSpan(doc.identity(), 10 + i * 10, 1, 18 + i * 10, 1)));
            var decl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", entity, "spelling", name, "status", "RESOLVED"));
            evidence.add(decl);
            nodes.add(new KnowledgeGraph.Node(entity.identity().value(), ctx, "TYPE", List.of(decl.identity())));
            anchorIds.put(name, entity.identity().value());
        }
        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("depends", "ctrl-svc")),
                ctx, "graph.depends-on", anchorIds.get("AnchorController"),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(anchorIds.get("AnchorService")), Optional.empty()),
                List.of(manEv.identity()), Optional.empty()));
        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("depends", "svc-repo")),
                ctx, "graph.depends-on", anchorIds.get("AnchorService"),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(anchorIds.get("AnchorRepo")), Optional.empty()),
                List.of(manEv.identity()), Optional.empty()));

        // Shared filler evidence pool to construct 50,000+ nodes quickly while preserving distinct node IDs & kinds
        var sharedFillers = new ArrayList<ContentDigest>(64);
        for (int b = 0; b < 64; b++) {
            var e = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modId), EntityKind.TYPE,
                    JavaSymbolName.topLevelType("com.acme.bulk.b" + b, "BulkTemplate" + b).canonicalName(),
                    Optional.empty());
            var decl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", e, "spelling", "BulkTemplate" + b, "status", "RESOLVED"));
            evidence.add(decl);
            sharedFillers.add(decl.identity());
        }

        String prevId = null;
        for (int i = 0; i < 50_000; i++) {
            String nodeId = KnowledgeGraph.derivedIdentity("bulk-type", List.of(Integer.toString(i)));
            nodes.add(new KnowledgeGraph.Node(nodeId, ctx, "TYPE", List.of(sharedFillers.get(i & 63))));
            if (prevId != null) {
                edges.add(new KnowledgeGraph.Edge(
                        KnowledgeGraph.derivedIdentity("edge", List.of("bulk", Integer.toString(i))),
                        ctx, "graph.depends-on", prevId,
                        new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(nodeId), Optional.empty()),
                        List.of(manEv.identity()), Optional.empty()));
            }
            prevId = nodeId;
        }

        var graph = new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctx, snap, Optional.of(analysis), manEv.identity())),
                nodes, edges, evidence);
        assertTrue(graph.nodes().size() >= 50_000, "Graph must contain >= 50,000 nodes");

        var service = new ArchitectureQueryService(graph);

        // 1. OUT direction (default): AnchorService -> AnchorRepo
        var outQuery = GraphComposeQuery.fromMap(Map.of(
                "matchNodes", List.of(
                        Map.of("alias", "svc", "kind", "TYPE", "namePattern", "com.acme.anchor.AnchorService"),
                        Map.of("alias", "dep", "kind", "TYPE")),
                "matchEdges", List.of(Map.of(
                        "from", "svc", "to", "dep",
                        "edgeKinds", List.of("graph.depends-on"),
                        "minHops", 1, "maxHops", 1,
                        "direction", "OUT"))));
        // Cold warm-up builds ComposeGraphIndex for (graphIdentity, ctx)
        var coldRes = service.composeQuery(graph, outQuery);
        assertEquals(AssessmentStatus.COMPLETE, coldRes.status());
        assertEquals(1, coldRes.matches().size());
        assertEquals("com.acme.anchor.AnchorRepo", coldRes.matches().getFirst().bindings().get("dep").fqn());

        // Measure 5 warm executions against 50,000+ node graph (must stay well below 50 ms)
        long bestNanos = Long.MAX_VALUE;
        for (int run = 0; run < 5; run++) {
            long start = System.nanoTime();
            var warmRes = service.composeQuery(graph, outQuery);
            long elapsed = System.nanoTime() - start;
            bestNanos = Math.min(bestNanos, elapsed);
            assertEquals(1, warmRes.matches().size());
        }
        double bestMs = bestNanos / 1_000_000.0;
        assertTrue(bestMs < 50.0, "Warm composeQuery on >=50k nodes exceeded 50ms budget: " + bestMs + " ms");

        // 2. IN direction: incoming into AnchorService returns AnchorController
        var inQuery = GraphComposeQuery.fromMap(Map.of(
                "matchNodes", List.of(
                        Map.of("alias", "svc", "kind", "TYPE", "namePattern", "com.acme.anchor.AnchorService"),
                        Map.of("alias", "caller", "kind", "TYPE")),
                "matchEdges", List.of(Map.of(
                        "from", "svc", "to", "caller",
                        "edgeKinds", List.of("graph.depends-on"),
                        "minHops", 1, "maxHops", 1,
                        "direction", "IN"))));
        var inRes = service.composeQuery(graph, inQuery);
        assertEquals(1, inRes.matches().size());
        assertEquals("com.acme.anchor.AnchorController", inRes.matches().getFirst().bindings().get("caller").fqn());

        // 3. BOTH direction: 1-hop neighbors around AnchorService returns both AnchorController & AnchorRepo
        var bothQuery = GraphComposeQuery.fromMap(Map.of(
                "matchNodes", List.of(
                        Map.of("alias", "svc", "kind", "TYPE", "namePattern", "com.acme.anchor.AnchorService"),
                        Map.of("alias", "nbr", "kind", "TYPE")),
                "matchEdges", List.of(Map.of(
                        "from", "svc", "to", "nbr",
                        "edgeKinds", List.of("graph.depends-on"),
                        "minHops", 1, "maxHops", 1,
                        "direction", "BOTH"))));
        var bothRes = service.composeQuery(graph, bothQuery);
        var neighborFqns = bothRes.matches().stream()
                .map(m -> m.bindings().get("nbr").fqn())
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("com.acme.anchor.AnchorController", "com.acme.anchor.AnchorRepo"), neighborFqns);

        // 4. Invalid direction throws typed ValidationException
        var badDirEx = assertThrows(ValidationException.class, () -> GraphComposeQuery.fromMap(Map.of(
                "matchNodes", List.of(Map.of("alias", "a"), Map.of("alias", "b")),
                "matchEdges", List.of(Map.of("from", "a", "to", "b", "direction", "SIDEWAYS")))));
        assertEquals(ErrorCode.INVALID_EDGE_DIRECTION, badDirEx.errorCode());
    }

    @Test
    void symbolEgoGraphPrioritizesProjectAndCrossContextWiringBeforeTokenCap() {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-e1-ego.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave-e1-ego-snap"));
        var analysisA = AnalysisIdentity.fromCanonicalManifestInputs("ctx-a");
        var analysisB = AnalysisIdentity.fromCanonicalManifestInputs("ctx-b");
        String ctxA = analysisA.value();
        String ctxB = analysisB.value();
        var modA = ModuleIdentity.from(repo, "api");
        var modB = ModuleIdentity.from(repo, "adapter");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manA = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", modA, "path", "api"))));
        var manB = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", modB, "path", "adapter"))));
        var evidence = new ArrayList<GraphEvidence>(List.of(snapEv, manA, manB));
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        var edges = new ArrayList<KnowledgeGraph.Edge>();

        var centerEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modA), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.api", "CheckoutFacade").canonicalName(), Optional.empty());
        var portEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modA), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.api", "PaymentPort").canonicalName(), Optional.empty());
        var implEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modB), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.adapter", "GatewayPaymentAdapter").canonicalName(), Optional.empty());

        for (var pair : List.of(
                Map.entry(centerEnt, ctxA),
                Map.entry(portEnt, ctxA),
                Map.entry(portEnt, ctxB),
                Map.entry(implEnt, ctxB))) {
            var decl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", pair.getKey(), "spelling", pair.getKey().canonicalName(), "status", "RESOLVED"));
            evidence.add(decl);
            nodes.add(new KnowledgeGraph.Node(pair.getKey().identity().value(), pair.getValue(), "TYPE", List.of(decl.identity())));
        }

        // Cross-context wiring: CheckoutFacade -> PaymentPort (ctxA) and GatewayPaymentAdapter implements PaymentPort (ctxB)
        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("injects", "facade-port")),
                ctxA, "INJECTS", centerEnt.identity().value(),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(portEnt.identity().value()), Optional.empty()),
                List.of(manA.identity()), Optional.empty()));
        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("impl", "adapter-port")),
                ctxB, "IMPLEMENTS", implEnt.identity().value(),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(portEnt.identity().value()), Optional.empty()),
                List.of(manB.identity()), Optional.empty()));

        // Flood 140 third-party DEPENDENCY neighbors around PaymentPort to push toward the 2,500-token budget
        var extScope = EntityScope.external(EntityOrigin.DEPENDENCY,
                "maven:io.thirdparty:sdk:1.0.0", ContentDigest.sha256Utf8("thirdparty-sdk"));
        for (int i = 0; i < 140; i++) {
            var ext = Entity.create(EntityOrigin.DEPENDENCY, extScope, EntityKind.TYPE,
                    JavaSymbolName.topLevelType("io.thirdparty.very.verbose.sdk.pkg" + i,
                            "VeryVerboseThirdPartyTelemetryDescriptorComponent" + i).canonicalName(),
                    Optional.empty());
            var decl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", ext, "spelling", "VeryVerboseThirdPartyTelemetryDescriptorComponent" + i, "status", "RESOLVED"));
            evidence.add(decl);
            nodes.add(new KnowledgeGraph.Node(ext.identity().value(), ctxA, "TYPE", List.of(decl.identity())));
            edges.add(new KnowledgeGraph.Edge(
                    KnowledgeGraph.derivedIdentity("edge", List.of("ext", Integer.toString(i))),
                    ctxA, "graph.depends-on", portEnt.identity().value(),
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(ext.identity().value()), Optional.empty()),
                    List.of(manA.identity()), Optional.empty()));
        }

        var graph = new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctxA, snap, Optional.of(analysisA), manA.identity()),
                new KnowledgeGraph.Context(ctxB, snap, Optional.of(analysisB), manB.identity())),
                nodes, edges, evidence);

        var extractor = new SymbolEgoGraphExtractor();
        var ego = extractor.extract(graph, Request.bySearchTerm("PaymentPort"));
        assertTrue(ego.found());
        assertTrue(ego.estimatedTokens() <= SymbolEgoGraphExtractor.HARD_MAX_TOKENS,
                "Must stay within token cap, got " + ego.estimatedTokens());

        var fqns = ego.nodes().stream().map(SymbolEgoGraphExtractor.EgoNode::fqn).collect(java.util.stream.Collectors.toSet());
        assertTrue(fqns.contains("com.acme.api.PaymentPort"));
        assertTrue(fqns.contains("com.acme.api.CheckoutFacade"), "PROJECT consumer must be retained ahead of external noise");
        assertTrue(fqns.contains("com.acme.adapter.GatewayPaymentAdapter"),
                "Cross-context PROJECT implementor must be retained: " + fqns);
    }
}
