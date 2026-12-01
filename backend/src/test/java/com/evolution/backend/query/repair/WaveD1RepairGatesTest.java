package com.evolution.backend.query.repair;

import com.evolution.analysis.metrics.ArchitectureMetricsService;
import com.evolution.analysis.assessment.v2.QmoodQualityModel;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.AnalysisIdentity;
import com.evolution.analysis.contract.identity.EntityScope;
import com.evolution.analysis.contract.identity.ModuleIdentity;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.Entity;
import com.evolution.analysis.contract.semantic.EntityKind;
import com.evolution.analysis.contract.semantic.EntityOrigin;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.query.ArchitectureQuery;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.backend.query.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class WaveD1RepairGatesTest {

    @Test
    void failClosedFourGateRejectsHollowStubUnknownUntestedAndUntruthfulOpenRewriteLabel() {
        String beforeSrc = String.join("\n",
                "package com.acme;",
                "public class ServiceB {",
                "    public String format(String in) {",
                "        return in.trim().toUpperCase();",
                "    }",
                "}",
                "");
        String validAfterSrc = String.join("\n",
                "package com.acme;",
                "public class ServiceB {",
                "    public String format(String in) {",
                "        String cleaned = sanitize(in);",
                "        return cleaned.toUpperCase();",
                "    }",
                "    private String sanitize(String in) {",
                "        return in == null ? \"\" : in.trim();",
                "    }",
                "}",
                "");
        String hollowAfterSrc = String.join("\n",
                "package com.acme;",
                "public class ServiceB {",
                "    public String format(String in) {",
                "        return null;",
                "    }",
                "}",
                "");

        var baseGraph = buildGraph(Map.of("src/ServiceB.java", beforeSrc));
        var candGraph = buildGraph(Map.of("src/ServiceB.java", validAfterSrc));
        var baseQueries = new ArchitectureMetricsService(baseGraph).queries();
        var candQueries = new ArchitectureMetricsService(candGraph).queries();
        String ctx = analysisCtx(baseGraph);

        var equivBehav = Optional.of(new BehavioralDiffService.BehavioralDiffReport(
                BehavioralDiffService.BehavioralVerdict.EQUIVALENT_ON_BOUNDED_CHECKS,
                1, 1, 0, 1, 0, 0, 0, 0,
                Optional.of(new java.math.BigDecimal("100.0")),
                List.of(), ContentDigest.sha256Utf8("behav-ok"), "OK"));
        var untestedBehav = Optional.of(new BehavioralDiffService.BehavioralDiffReport(
                BehavioralDiffService.BehavioralVerdict.UNKNOWN_UNTESTED,
                0, 0, 0, 0, 0, 0, 0, 0,
                Optional.empty(),
                List.of(), ContentDigest.sha256Utf8("behav-untested"), "UNTESTED"));

        // 1. Valid real patch + EQUIVALENT behavioral + TextPatch recipe -> passes gates EXCEPT openRewriteLstVerified == false
        String validPatch = RepairPatch.file("src/ServiceB.java", beforeSrc, validAfterSrc);
        var textRecipeProposal = makeProposal(baseGraph, ctx, "src/ServiceB.java", validPatch,
                JavaRepairRecipes.Recipe.PRIVATE_FIELD.id());
        var verifOk = makeVerif(textRecipeProposal, baseGraph, candGraph, true);
        var reportValid = RepairVerificationReport.build(
                textRecipeProposal, verifOk, baseGraph, Optional.of(candGraph),
                Optional.empty(), Optional.empty(), baseQueries, Optional.of(candQueries),
                equivBehav, Optional.empty(), List.of());

        assertFalse(reportValid.provenance().openRewriteLstVerified().orElse(true),
                "TextPatch javac recipe must NEVER be tagged openRewriteLstVerified=true");
        assertTrue(Boolean.TRUE.equals(reportValid.astPurity().orElseThrow().get("passed")));
        assertTrue(Boolean.TRUE.equals(reportValid.fourGateEvaluation().orElseThrow().get("allGatesPassed")),
                "All 4 gates must pass when sandbox, EQUIVALENT, real non-hollow AST, and QMOOD pass: "
                        + reportValid.fourGateEvaluation());

        // 2. UNKNOWN_UNTESTED must FAIL CLOSED allGatesPassed
        var reportUntested = RepairVerificationReport.build(
                textRecipeProposal, verifOk, baseGraph, Optional.of(candGraph),
                Optional.empty(), Optional.empty(), baseQueries, Optional.of(candQueries),
                untestedBehav, Optional.empty(), List.of());
        assertFalse(Boolean.TRUE.equals(reportUntested.fourGateEvaluation().orElseThrow().get("allGatesPassed")),
                "UNKNOWN_UNTESTED must NEVER pass 4-Gate evaluation");

        // 3. 2-line hollow stub (return null;) must FAIL astPurity & allGatesPassed even if sandbox passed!
        String hollowPatch = RepairPatch.file("src/ServiceB.java", beforeSrc, hollowAfterSrc);
        var hollowProposal = makeProposal(baseGraph, ctx, "src/ServiceB.java", hollowPatch,
                JavaRepairRecipes.Recipe.EXTRACT_METHOD_SAFE.id());
        var verifHollow = makeVerif(hollowProposal, baseGraph, candGraph, true);
        var reportHollow = RepairVerificationReport.build(
                hollowProposal, verifHollow, baseGraph, Optional.of(candGraph),
                Optional.empty(), Optional.empty(), baseQueries, Optional.of(candQueries),
                equivBehav, Optional.empty(), List.of());
        assertTrue(Boolean.TRUE.equals(reportHollow.astPurity().orElseThrow().get("hollowStubDetected")));
        assertFalse(Boolean.TRUE.equals(reportHollow.astPurity().orElseThrow().get("passed")));
        assertFalse(Boolean.TRUE.equals(reportHollow.fourGateEvaluation().orElseThrow().get("allGatesPassed")));

        // 4. Missing sandbox execution must FAIL CLOSED allGatesPassed
        var verifNoSandbox = makeVerif(textRecipeProposal, baseGraph, candGraph, false);
        var reportNoSandbox = RepairVerificationReport.build(
                textRecipeProposal, verifNoSandbox, baseGraph, Optional.of(candGraph),
                Optional.empty(), Optional.empty(), baseQueries, Optional.of(candQueries),
                equivBehav, Optional.empty(), List.of());
        assertFalse(Boolean.TRUE.equals(reportNoSandbox.fourGateEvaluation().orElseThrow().get("allGatesPassed")),
                "Unexecuted sandbox must FAIL CLOSED allGatesPassed");
    }

    @Test
    void saltSignatureOnlyOmitsFullCalleeBodyAndDualSliceUsesSkgJavaCalls() throws Exception {
        String callerSrc = String.join("\n",
                "package com.acme;",
                "public class OrderService {",
                "    private final HelperCallee helper = new HelperCallee();",
                "    public int run(int x) {",
                "        return helper.secretBodyMethod(x);",
                "    }",
                "}",
                "");
        String calleeSrc = String.join("\n",
                "package com.acme;",
                "public class HelperCallee {",
                "    public int secretBodyMethod(int x) {",
                "        String uniqueSentinelBody = \"SALT_OMIT_BODY_SENTINEL\";",
                "        return x * 42;",
                "    }",
                "}",
                "");
        String testSrc = String.join("\n",
                "package com.acme;",
                "import org.junit.jupiter.api.Test;",
                "class OrderTest {",
                "    @Test",
                "    void testRun() {",
                "        int y = TestHelperBridge.computeExpected();",
                "        org.junit.jupiter.api.Assertions.assertEquals(1, y);",
                "    }",
                "}",
                "");
        String helperTestSrc = String.join("\n",
                "package com.acme;",
                "public class TestHelperBridge {",
                "    public static int computeExpected() {",
                "        return 42;",
                "    }",
                "}",
                "");

        var graph = buildGraphWithCallEdges(
                Map.of(
                        "src/main/java/com/acme/OrderService.java", callerSrc,
                        "src/main/java/com/acme/HelperCallee.java", calleeSrc,
                        "src/test/java/com/acme/OrderTest.java", testSrc,
                        "src/test/java/com/acme/TestHelperBridge.java", helperTestSrc));
        String ctx = analysisCtx(graph);

        // Verify SKG java.calls resolution in RepairContextPlanner.buildDualSliceContext
        var compressed = new RepairContextPlanner.CompressedContext(
                List.of(new RepairContextPlanner.CalleeContext(
                        "callee-id", "HelperCallee#secretBodyMethod",
                        "src/main/java/com/acme/HelperCallee.java",
                        RepairContextPlanner.ContextRenderMode.SIGNATURE_ONLY,
                        "public int secretBodyMethod(int x)", "helper",
                        "public int secretBodyMethod(int x);", true, false, 12, 40)),
                List.of(), 40, 12, 70.0);
        var dual = RepairContextPlanner.buildDualSliceContext(
                graph, ctx, "src/test/java/com/acme/OrderTest.java", 7,
                Map.of("src/main/java/com/acme/OrderService.java", Set.of(5)),
                Optional.empty(), compressed);
        assertTrue(dual.testSlice().isPresent());
        assertTrue(dual.testSlice().orElseThrow().externalDependencies().stream()
                .anyMatch(d -> "SKG_EXTERNAL_HELPER".equals(d.kind())
                        && d.path().contains("TestHelperBridge.java")),
                "Dual slicing must resolve external test helper via SKG java.calls");

        // Verify CapturedRepair SALT enforcement: SIGNATURE_ONLY file body is omitted while calleeSignatures is kept
        AtomicReference<String> capturedRequest = new AtomicReference<>("");
        HttpServer mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/v1/chat/completions", exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            capturedRequest.set(new String(reqBytes, StandardCharsets.UTF_8));
            String respJson = "{\"choices\":[{\"message\":{\"content\":\"{\\\"edits\\\":[]}\"}}]}";
            byte[] out = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        mockServer.start();
        try {
            URI mockUri = URI.create("http://127.0.0.1:" + mockServer.getAddress().getPort() + "/v1/chat/completions");
            var adapter = new com.evolution.backend.query.llm.OpenAiCompatibleAdapter(
                    com.evolution.backend.query.llm.LlmProviderAdapter.ProviderKind.OPENAI_COMPAT,
                    mockUri, "test-model", null, false, 131_072, 2_048, "max_tokens", false,
                    java.time.Duration.ofSeconds(15));
            var model = RepairChatModel.fromAdapter(adapter);
            var repair = new CapturedRepair(model, null, null);
            repair.proposeAdHoc(
                    new CapturedRepair.AdHocRequest(
                            ctx, "Fix OrderService.run", "Delegate properly",
                            List.of("src/main/java/com/acme/OrderService.java"), List.of(),
                            CapturedRepair.Strategy.AI, Optional.empty(), 1),
                    graph, new ArchitectureQueryService(graph),
                    () -> ArchitectureQuery.StopReason.NONE);

            assertFalse(capturedRequest.get().isEmpty(), "Mock LLM should have received SALT prompt");
            assertFalse(capturedRequest.get().contains("SALT_OMIT_BODY_SENTINEL"),
                    "SIGNATURE_ONLY callee full body MUST NOT be transmitted in LLM prompt!");
            assertTrue(capturedRequest.get().contains("calleeSignatures"),
                    "Compact calleeSignatures must still be included in prompt");
        } finally {
            mockServer.stop(0);
        }
    }

    @Test
    void closedLoopOrchestratorBudgetExhaustionEmitsGapAndRollsBack() {
        var snap = SnapshotIdentity.from(
                RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wp42-loop.git"),
                ContentDigest.sha256Utf8("wp42-snap"));
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger rollbacks = new AtomicInteger();
        var cfg = new ClosedLoopRepairOrchestrator.LoopConfig(
                ClosedLoopRepairOrchestrator.LoopMode.ARCHITECTURAL_REFACTORING,
                1, 1, 12, 0, 12, QmoodQualityModel.DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT, false);

        var res = ClosedLoopRepairOrchestrator.execute(
                snap, cfg, Optional.empty(), true,
                (outer, inner, fb) -> {
                    int n = attempts.incrementAndGet();
                    return Optional.of(new ClosedLoopRepairOrchestrator.PatchCandidate(
                            "cand-" + n, ContentDigest.sha256Utf8("patch-" + n), "--- a/X.java\n+++ b/X.java\n+// " + n,
                            false, "", 1, Map.of()));
                },
                null,
                cand -> new ClosedLoopRepairOrchestrator.SandboxRoundOutcome(
                        true, true, 0, 0, List.of(), List.of(),
                        Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()),
                rollbacks::incrementAndGet);

        assertFalse(res.succeeded());
        assertEquals(12, attempts.get());
        assertTrue(res.rollbackTriggered());
        assertEquals(1, rollbacks.get());
        assertTrue(res.capabilityGaps().stream()
                .anyMatch(g -> ClosedLoopRepairOrchestrator.GAP_REPAIR_BUDGET_EXHAUSTED.equals(g.reasonCode())));
    }

    private static KnowledgeGraph buildGraph(Map<String, String> files) {
        return buildGraphWithCallEdges(files);
    }

    private static KnowledgeGraph buildGraphWithCallEdges(Map<String, String> files) {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-d1.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave-d1-" + files.keySet()));
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("wave-d1-mod");
        String ctx = analysis.value();
        var mod = ModuleIdentity.from(repo, ".");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", mod, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", Map.of("identity", mod, "path", "."));

        var evidence = new ArrayList<GraphEvidence>(List.of(snapEv, manEv, modEv));
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        var edges = new ArrayList<KnowledgeGraph.Edge>();
        nodes.add(new KnowledgeGraph.Node(mod.value(), ctx, "MODULE", List.of(modEv.identity())));

        var docIdByPath = new HashMap<String, String>();
        for (var e : files.entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var digest = ContentDigest.sha256(bytes);
            var ev = GraphEvidence.capture("source.bytes", Map.of(
                    "document", Map.of("path", e.getKey(), "contentDigest", digest.value()),
                    "size", bytes.length,
                    "bytesBase64", Base64.getEncoder().encodeToString(bytes)));
            evidence.add(ev);
            String docId = KnowledgeGraph.derivedIdentity("source-doc", List.of(e.getKey()));
            docIdByPath.put(e.getKey(), docId);
            nodes.add(new KnowledgeGraph.Node(docId, snap.value(), "SOURCE_DOCUMENT", List.of(ev.identity())));
        }

        // Add TYPE + METHOD declaration nodes for OrderService, HelperCallee, OrderTest, TestHelperBridge if present
        String orderDoc = docIdByPath.get("src/main/java/com/acme/OrderService.java");
        String helperDoc = docIdByPath.get("src/main/java/com/acme/HelperCallee.java");
        if (orderDoc != null && helperDoc != null) {
            var orderType = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                    JavaSymbolName.topLevelType("com.acme", "OrderService").canonicalName(), Optional.empty());
            var calleeType = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                    JavaSymbolName.topLevelType("com.acme", "HelperCallee").canonicalName(), Optional.empty());
            var mCallee = KnowledgeGraph.derivedIdentity("method", List.of("HelperCallee#secretBodyMethod"));
            var oEv = GraphEvidence.capture("java.declaration", Map.of("entity", Map.of(
                    "identity", orderType.identity().value(), "qualifiedName", "com.acme.OrderService",
                    "name", "OrderService", "declaration", Map.of("document", orderDoc))));
            var cEv = GraphEvidence.capture("java.declaration", Map.of("entity", Map.of(
                    "identity", calleeType.identity().value(), "qualifiedName", "com.acme.HelperCallee",
                    "name", "HelperCallee", "declaration", Map.of("document", helperDoc))));
            var mEv = GraphEvidence.capture("java.declaration", Map.of("entity", Map.of(
                    "identity", mCallee, "qualifiedName", "com.acme.HelperCallee#secretBodyMethod",
                    "canonicalName", "java:v1:[\"method\",[\"type\",\"com.acme\",\"HelperCallee\"],\"secretBodyMethod\",[\"int\"]]",
                    "name", "secretBodyMethod", "declaration", Map.of("document", helperDoc))));
            evidence.addAll(List.of(oEv, cEv, mEv));
            nodes.add(new KnowledgeGraph.Node(orderType.identity().value(), ctx, "TYPE", List.of(oEv.identity())));
            nodes.add(new KnowledgeGraph.Node(calleeType.identity().value(), ctx, "TYPE", List.of(cEv.identity())));
            nodes.add(new KnowledgeGraph.Node(mCallee, ctx, "METHOD", List.of(mEv.identity())));
            edges.add(new KnowledgeGraph.Edge(
                    KnowledgeGraph.derivedIdentity("edge", List.of("decl", calleeType.identity().value(), mCallee)),
                    ctx, "graph.declares", calleeType.identity().value(),
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(mCallee), Optional.empty()),
                    List.of(cEv.identity()), Optional.empty()));
            edges.add(new KnowledgeGraph.Edge(
                    KnowledgeGraph.derivedIdentity("edge", List.of("dep", orderType.identity().value(), calleeType.identity().value())),
                    ctx, "graph.depends-on", orderType.identity().value(),
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(calleeType.identity().value()), Optional.empty()),
                    List.of(oEv.identity()), Optional.empty()));
            edges.add(new KnowledgeGraph.Edge(
                    KnowledgeGraph.derivedIdentity("edge", List.of("calls", orderType.identity().value(), mCallee)),
                    ctx, "java.calls", orderType.identity().value(),
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(mCallee), Optional.empty()),
                    List.of(oEv.identity()), Optional.empty()));
        }

        String testDoc = docIdByPath.get("src/test/java/com/acme/OrderTest.java");
        String bridgeDoc = docIdByPath.get("src/test/java/com/acme/TestHelperBridge.java");
        if (testDoc != null && bridgeDoc != null) {
            var otId = KnowledgeGraph.derivedIdentity("type", List.of("com.acme.OrderTest"));
            var brId = KnowledgeGraph.derivedIdentity("method", List.of("TestHelperBridge#computeExpected"));
            var otEv = GraphEvidence.capture("java.declaration", Map.of("entity", Map.of(
                    "identity", otId, "qualifiedName", "com.acme.OrderTest", "name", "OrderTest",
                    "declaration", Map.of("document", testDoc))));
            var brEv = GraphEvidence.capture("java.declaration", Map.of("entity", Map.of(
                    "identity", brId, "qualifiedName", "com.acme.TestHelperBridge#computeExpected",
                    "name", "computeExpected", "declaration", Map.of("document", bridgeDoc))));
            evidence.addAll(List.of(otEv, brEv));
            nodes.add(new KnowledgeGraph.Node(otId, ctx, "TYPE", List.of(otEv.identity())));
            nodes.add(new KnowledgeGraph.Node(brId, ctx, "METHOD", List.of(brEv.identity())));
            edges.add(new KnowledgeGraph.Edge(
                    KnowledgeGraph.derivedIdentity("edge", List.of("tcalls", otId, brId)),
                    ctx, "java.calls", otId,
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(brId), Optional.empty()),
                    List.of(otEv.identity()), Optional.empty()));
        }

        return new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctx, snap, Optional.of(analysis), manEv.identity())),
                nodes, edges, evidence);
    }

    private static String analysisCtx(KnowledgeGraph g) {
        return g.contexts().stream().filter(c -> c.analysis().isPresent()).findFirst().orElseThrow().identity();
    }

    private static CapturedRepair.Proposal makeProposal(
            KnowledgeGraph baseGraph, String ctx, String path, String patch, String recipeId) {
        var d = ContentDigest.sha256Utf8(patch);
        var pin = new FindingDiagnosis.Pin(baseGraph.snapshot(), Optional.empty(), baseGraph.identity(), ctx, d, d, d);
        var proof = new FindingDiagnosis.Proof(new VersionedIdentifier("test-rule", "1"),
                ArchitectureQuery.Scope.TYPE, path, path, "desc",
                List.of("graph.depends-on"), ArchitectureQuery.Classification.MUST, d);
        var cand = new CapturedRepair.Candidate(pin, d, proof, List.of(), CapturedRepair.Strategy.RECIPE,
                Optional.of(new JavaRepairRecipes.Spec(recipeId, "1", "test")),
                Optional.empty(), Optional.empty(),
                List.of(new CapturedRepair.Edit(path, d, d, d, List.of())),
                List.of(), d, patch, "UNVERIFIED");
        return new CapturedRepair.Proposal(CanonicalJson.sha256(List.of(CapturedRepair.VERSION, cand)), cand);
    }

    private static CapturedRepairVerification.Result makeVerif(
            CapturedRepair.Proposal p, KnowledgeGraph baseGraph, KnowledgeGraph candGraph, boolean ranSandbox) {
        var d = p.candidate().patchDigest();
        var plan = new CapturedRepairVerification.Plan(
                p.identity(), d, d, d,
                new CapturedRepairVerification.TreeSummary(baseGraph.snapshot(), 1),
                new CapturedRepairVerification.TreeSummary(candGraph.snapshot(), 1),
                new CapturedRepairVerification.TreeSummary(baseGraph.snapshot(), 1),
                List.of(), List.of("."), List.of("candidate.compile", "candidate.test"));
        Optional<CapturedRepairVerification.IsolatedProof> iso = ranSandbox
                ? Optional.of(new CapturedRepairVerification.IsolatedProof(
                        d, d, d, "maven", List.of("."), 0, 0, 2, 0, 0, d, 2,
                        List.of("candidate.compile", "candidate.test"), "DOCKER_HARDENED_CONTAINER", List.of(), ""))
                : Optional.empty();
        return new CapturedRepairVerification.Result(
                CapturedRepairVerification.VERSION,
                ranSandbox ? CapturedRepairVerification.Verdict.VERIFIED : CapturedRepairVerification.Verdict.UNVERIFIED,
                p.identity(), plan.identity(), plan,
                ranSandbox ? List.of(new CapturedRepairVerification.Check("isolated-build-and-test",
                        CapturedRepairVerification.Status.PASSED, "PASSED", Optional.of(d))) : List.of(),
                Optional.empty(), Optional.empty(), iso, p.candidate().patch());
    }
}
