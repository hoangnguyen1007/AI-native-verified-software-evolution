package com.evolution.backend.query;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.AnalysisIdentity;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.EntityKind;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.graph.*;
import com.evolution.analysis.metrics.ArchitectureMetricsService;
import com.evolution.analysis.query.ArchitectureQuery;
import com.evolution.backend.auth.AuthenticatedUser;
import com.evolution.backend.auth.RequestContext;
import com.evolution.backend.query.advisory.TacitMemoryStore;
import com.evolution.backend.query.mcp.McpToolDispatcher;
import com.evolution.backend.query.repair.RepairJobStore;
import com.evolution.backend.query.repair.RepairVerificationJobs;
import com.evolution.backend.query.repair.RepairVerificationReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end integration tests for Wave 3 (U3.1):
 * <ul>
 *   <li>Persistent {@link TacitMemoryStore} REST CRUD + quarantine ({@code canonicalLeakage = 0})</li>
 *   <li>Multi-format {@code RuntimeDriftOverlayExtractor} REST routes ({@code /projects/{id}/runtime-drift} &amp; {@code /graphs/{graph}/runtime-drift}) across OTel JSON, Actuator JSON, Prometheus text, and Ripple CSV</li>
 *   <li>Scientific engine REST queries: {@code spring-truth-regions}, {@code spring-proxy-traps}, {@code fail-close-cascade}, {@code pre-edit-config-gate}</li>
 *   <li>4-Gate {@link RepairVerificationReport} JSON serialization ({@code qmoodDelta}, {@code astPurity}, {@code fourGateEvaluation}, OpenRewrite provenance)</li>
 *   <li>MCP dispatcher upgrade: 28 tools + 8 resources + enriched {@code evo://spring-summary} + {@code evo://tacit-memory}</li>
 * </ul>
 */
final class Wave3LastMileChasmTest {

    @TempDir
    Path temp;

    private static final GraphJson.Limits LIMITS = new GraphJson.Limits(16 * 1024 * 1024, 64, 250_000);

    @Test
    void tacitMemoryCrudAndRuntimeDriftFourFormatsViaRest(@TempDir Path dir) throws Exception {
        FixturePack fx = buildPolyglotAndSpringFixtureGraph();
        KnowledgeGraph graph = fx.graph();
        var graphStore = new InMemoryGraphStore();
        graphStore.save(graph, () -> false);
        var reports = new PublishedReports();

        try (var tacitStore = new TacitMemoryStore(dir.resolve("tacit-memory.db"))) {
            var baseApi = new ArchitectureQueryApi(graphStore, reports, ApiLimits.defaults());
            var api = ArchitectureQueryApi.withTacitMemoryStore(baseApi, tacitStore);
            String g = graph.identity().value();

            // 1. Capabilities flag check
            var capsResp = api.handle("GET", "/api/v1", null, new byte[0], () -> false);
            assertEquals(200, capsResp.status());
            var capsData = parseDataMap(capsResp.body());
            assertEquals(Boolean.TRUE, capsData.get("tacitMemoryEnabled"));
            assertEquals(Boolean.TRUE, capsData.get("runtimeDriftEnabled"));
            assertEquals(Boolean.TRUE, capsData.get("wave3EnginesEnabled"));

            // 2. Reject unverified freeform LLM hypothesis AND client-forged SANDBOX_DIFF_VERIFIED on ingest (400)
            var badIngest = api.handle("POST", "/api/v1/graphs/" + g + "/tacit-memory",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "action", "ingest",
                            "skgEntityId", fx.gwNodeId(),
                            "trigger", "timeout retry",
                            "content", "guess without proof",
                            "sourceKind", "FREEFORM_LLM_UNVERIFIED")).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(400, badIngest.status());

            var forgedSandboxIngest = api.handle("POST", "/api/v1/graphs/" + g + "/tacit-memory",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "action", "ingest",
                            "skgEntityId", fx.gwNodeId(),
                            "trigger", "timeout retry",
                            "content", "client forged verified receipt",
                            "sourceKind", "SANDBOX_DIFF_VERIFIED")).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(400, forgedSandboxIngest.status());

            // 3. Ingest passive unit, verify -> confidence increases (beta = 0.8), list & delete
            var ingestResp = api.handle("POST", "/api/v1/graphs/" + g + "/tacit-memory",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "action", "ingest",
                            "skgEntityId", fx.gwNodeId(),
                            "trigger", "downstream timeout",
                            "content", "Always keep fallback open; secret=ghp_1234567890abcdef1234567890abcdef123456",
                            "sourceKind", "PASSIVE_GIT_ADR",
                            "confidence", new java.math.BigDecimal("0.90"))).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(201, ingestResp.status());
            var ingestData = parseDataMap(ingestResp.body());
            assertEquals(Boolean.TRUE, ingestData.get("quarantined"));
            assertEquals("ADVISORY_UNVERIFIED", ingestData.get("canonicalTrustTier"));
            @SuppressWarnings("unchecked")
            var unit = (Map<String, Object>) ingestData.get("unit");
            String unitId = String.valueOf(unit.get("unitId"));
            assertFalse(unitId.isBlank());
            assertFalse(String.valueOf(unit.get("content")).contains("ghp_1234567890"),
                    "Secrets must be redacted before persisting in SQLite");
            assertTrue(((Number) unit.get("confidence")).doubleValue() <= 0.65 + 1e-9);

            var verifyResp = api.handle("POST", "/api/v1/graphs/" + g + "/tacit-memory",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "action", "verify",
                            "unitId", unitId,
                            "resolved", true,
                            "commitSha", "abc123def")).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, verifyResp.status());
            var verifyData = parseDataMap(verifyResp.body());
            @SuppressWarnings("unchecked")
            var verifiedUnit = (Map<String, Object>) verifyData.get("unit");
            assertTrue(((Number) verifiedUnit.get("confidence")).doubleValue() > 0.70);

            var listResp = api.handle("GET", "/api/v1/graphs/" + g + "/tacit-memory", null, new byte[0], () -> false);
            assertEquals(200, listResp.status());
            var listData = parseDataMap(listResp.body());
            assertEquals(1, ((Number) listData.get("totalUnits")).intValue());

            // 4. Runtime drift across all 4 formats
            // Format A: Ripple CSV via /api/v1/projects/{id}/runtime-drift
            var csvResp = api.handle("POST", "/api/v1/projects/" + g + "/runtime-drift",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "format", "RIPPLE_CSV",
                            "payload", "src,dst,weight\napi-gateway,order-service,12\norder-service,audit-service,5\n"))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, csvResp.status());
            var csvData = parseDataMap(csvResp.body());
            assertEquals("RUNTIME_OBSERVED", csvData.get("trust"));
            assertEquals("ADVISORY_UNVERIFIED", csvData.get("canonicalTrustTier"));
            assertEquals(Boolean.TRUE, csvData.get("quarantined"));
            assertEquals(0, ((Number) csvData.get("canonicalLeakage")).intValue());

            // Format B: OTel Service Map JSON
            var otelResp = api.handle("POST", "/api/v1/graphs/" + g + "/runtime-drift",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "format", "OTEL_SERVICE_MAP_JSON",
                            "payload", "[{\"parent\":\"api-gateway\",\"child\":\"order-service\",\"callCount\":14},"
                                    + "{\"parent\":\"order-service\",\"child\":\"shadow-ledger\",\"callCount\":3}]"))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, otelResp.status());
            assertEquals("OTEL_SERVICE_MAP_JSON", parseDataMap(otelResp.body()).get("inputFormat"));

            // Format C: Spring Boot Actuator JSON
            var actResp = api.handle("POST", "/api/v1/graphs/" + g + "/runtime-drift",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "format", "ACTUATOR_JSON",
                            "payload", "{\"exchanges\":[{\"service\":\"api-gateway\",\"targetService\":\"order-service\",\"count\":9}]}"))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, actResp.status());
            assertEquals("ACTUATOR_JSON", parseDataMap(actResp.body()).get("inputFormat"));

            // Format D: Prometheus exposition text
            var promResp = api.handle("POST", "/api/v1/graphs/" + g + "/runtime-drift",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "format", "PROMETHEUS_TEXT",
                            "payload", "http_client_requests_seconds_count{service=\"order-service\",peer_service=\"billing-service\"} 42\n"))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, promResp.status());
            assertEquals("PROMETHEUS_TEXT", parseDataMap(promResp.body()).get("inputFormat"));

            // Delete tacit unit cleanly via REST DELETE
            var delResp = api.handle("DELETE", "/api/v1/graphs/" + g + "/tacit-memory/" + unitId,
                    null, new byte[0], () -> false);
            assertEquals(200, delResp.status());
            assertEquals(Boolean.TRUE, parseDataMap(delResp.body()).get("deleted"));
        }
    }

    @Test
    void scientificEngineEndpointsAndMcp28Tools8ResourcesWorkEndToEnd(@TempDir Path dir) throws Exception {
        FixturePack fx = buildPolyglotAndSpringFixtureGraph();
        KnowledgeGraph graph = fx.graph();
        var graphStore = new InMemoryGraphStore();
        graphStore.save(graph, () -> false);
        var reports = new PublishedReports();

        try (var tacitStore = new TacitMemoryStore(dir.resolve("tacit-mcp.db"))) {
            tacitStore.ingest("com.acme.OrderService", "self invocation",
                    "Use ObjectProvider or helper bean instead of this.saveTx()", List.of(),
                    0.85, TacitMemoryStore.SourceKind.SANDBOX_DIFF_VERIFIED, "deadbeef");

            var baseApi = new ArchitectureQueryApi(graphStore, reports, ApiLimits.defaults());
            var api = ArchitectureQueryApi.withTacitMemoryStore(baseApi, tacitStore);
            String g = graph.identity().value();

            // 1. REST: spring-truth-regions
            var truthResp = api.handle("POST", "/api/v1/graphs/" + g + "/queries/spring-truth-regions",
                    "application/json", "{}".getBytes(StandardCharsets.UTF_8), () -> false);
            assertEquals(200, truthResp.status());
            var truthData = parseDataMap(truthResp.body());
            assertEquals("evo.spring-truth-regions:v1", truthData.get("schema"));
            @SuppressWarnings("unchecked")
            var truthSummary = (Map<String, Object>) truthData.get("summary");
            assertEquals(2, ((Number) truthSummary.get("totalRegions")).intValue());
            assertEquals(1, ((Number) truthSummary.get("mayCount")).intValue());
            assertEquals(1, ((Number) truthSummary.get("mustCount")).intValue());
            assertNotNull(truthSummary.get("averageMayExposureRatio"));

            // 2. REST: spring-proxy-traps
            var trapResp = api.handle("POST", "/api/v1/graphs/" + g + "/queries/spring-proxy-traps",
                    "application/json", "{}".getBytes(StandardCharsets.UTF_8), () -> false);
            assertEquals(200, trapResp.status());
            var trapData = parseDataMap(trapResp.body());
            assertEquals("evo.spring-proxy-traps:v1", trapData.get("schema"));
            assertTrue(((Number) trapData.get("totalFindings")).intValue() >= 2,
                    "Expected self-invocation bypass + CGLIB private/final trap: " + trapData);

            // 3. REST: fail-close-cascade
            var cascadeResp = api.handle("POST", "/api/v1/graphs/" + g + "/queries/fail-close-cascade",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "maxHops", 4,
                            "retryMultipliers", Map.of("api-gateway", 3, "order-service", 3)))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, cascadeResp.status());
            var cascadeData = parseDataMap(cascadeResp.body());
            assertEquals("evo.fail-close-cascade:v1", cascadeData.get("schema"));

            // 4. REST: pre-edit-config-gate (triggers CONFIG_ONLY_RESOLUTION!)
            var gateResp = api.handle("POST", "/api/v1/graphs/" + g + "/queries/pre-edit-config-gate",
                    "application/json",
                    CanonicalJson.write(Map.of(
                            "taskPrompt", "Adjust features checkout timeout enabled property application configuration"))
                            .getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(200, gateResp.status());
            var gateData = parseDataMap(gateResp.body());
            assertEquals("CONFIG_ONLY_RESOLUTION", gateData.get("decision"));
            assertEquals(Boolean.TRUE, gateData.get("blocksCodePatch"));

            // 5. MCP JSON-RPC: 28 tools + 8 resources + calls
            var activeCtx = new RequestContext.ActiveRequest(
                    Optional.empty(), AuthenticatedUser.localOperator(), false, false, null);
            var backend = McpToolDispatcher.directBackend(api, activeCtx, "http://127.0.0.1", () -> false);
            var defGraph = new AtomicReference<>(g);
            var defCtx = new AtomicReference<>(fx.springCtx());
            var initFlag = new AtomicBoolean(true);

            var toolsList = McpToolDispatcher.handleJsonRpc(
                    Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list", "params", Map.of()),
                    backend, defGraph, defCtx, false, initFlag, true);
            @SuppressWarnings("unchecked")
            var tools = (List<Map<String, Object>>) ((Map<String, Object>) toolsList.responseBody().get("result")).get("tools");
            assertEquals(28, tools.size());

            var resList = McpToolDispatcher.handleJsonRpc(
                    Map.of("jsonrpc", "2.0", "id", 2, "method", "resources/list", "params", Map.of()),
                    backend, defGraph, defCtx, false, initFlag, true);
            @SuppressWarnings("unchecked")
            var resources = (List<Map<String, Object>>) ((Map<String, Object>) resList.responseBody().get("result")).get("resources");
            assertEquals(8, resources.size());

            for (var toolCall : List.of(
                    Map.of("name", "spring_truth_regions", "arguments", Map.of("graph", g)),
                    Map.of("name", "spring_proxy_traps", "arguments", Map.of("graph", g)),
                    Map.of("name", "fail_close_cascade", "arguments", Map.of("graph", g, "maxHops", 3)),
                    Map.of("name", "pre_edit_config_gate", "arguments", Map.of("graph", g, "taskPrompt", "enable features checkout timeout")),
                    Map.of("name", "runtime_drift_diff", "arguments", Map.of("graph", g, "payload", "src,dst\na,b\n", "format", "RIPPLE_CSV")))) {
                var callRes = McpToolDispatcher.handleJsonRpc(
                        Map.of("jsonrpc", "2.0", "id", 10, "method", "tools/call", "params", toolCall),
                        backend, defGraph, defCtx, false, initFlag, true);
                @SuppressWarnings("unchecked")
                var resultMap = (Map<String, Object>) callRes.responseBody().get("result");
                assertEquals(Boolean.FALSE, resultMap.get("isError"), "MCP tool failed: " + toolCall + " -> " + resultMap);
            }

            // Enriched evo://spring-summary & new evo://tacit-memory
            var springSummary = McpToolDispatcher.handleJsonRpc(
                    Map.of("jsonrpc", "2.0", "id", 20, "method", "resources/read",
                            "params", Map.of("uri", "evo://spring-summary")),
                    backend, defGraph, defCtx, false, initFlag, true);
            String springText = extractFirstResourceText(springSummary.responseBody());
            assertTrue(springText.contains("truthRegions"));
            assertTrue(springText.contains("proxyTraps"));

            var tacitRes = McpToolDispatcher.handleJsonRpc(
                    Map.of("jsonrpc", "2.0", "id", 21, "method", "resources/read",
                            "params", Map.of("uri", "evo://tacit-memory")),
                    backend, defGraph, defCtx, false, initFlag, true);
            String tacitText = extractFirstResourceText(tacitRes.responseBody());
            assertTrue(tacitText.contains("ADVISORY_UNVERIFIED"));
            assertTrue(tacitText.contains("OrderService"));
        }
    }

    @Test
    void repairVerificationReportAndJobApiExposeFourGateEvaluationQmoodAndAstPurity(@TempDir Path dir) throws Exception {
        var baseFixture = new QueryFixture().node("ServiceA").node("ServiceB");
        addDependsEdge(baseFixture, "ServiceA", "ServiceB");
        addDependsEdge(baseFixture, "ServiceB", "ServiceA");
        var candFixture = new QueryFixture().node("ServiceA").node("ServiceB");
        addDependsEdge(candFixture, "ServiceA", "ServiceB");

        var baseGraph = baseFixture.graph();
        var candGraph = candFixture.graph();
        var baseQueries = new ArchitectureMetricsService(baseGraph).queries();
        var candQueries = new ArchitectureMetricsService(candGraph).queries();

        var beforeDigest = ContentDigest.sha256Utf8("class ServiceB { ServiceA a; }");
        var afterDigest = ContentDigest.sha256Utf8("class ServiceB {}");
        String patch = RepairPatch.file("src/ServiceB.java", "class ServiceB { ServiceA a; }\n", "class ServiceB {}\n");
        var pin = new FindingDiagnosis.Pin(baseGraph.snapshot(), Optional.empty(), baseGraph.identity(),
                baseFixture.context, beforeDigest, beforeDigest, beforeDigest);
        var proof = new FindingDiagnosis.Proof(new VersionedIdentifier("no-cycles", "1"),
                ArchitectureQuery.Scope.TYPE, QueryFixture.id("ServiceB"), QueryFixture.id("ServiceA"), "ServiceB -> ServiceA",
                List.of("graph.depends-on"), ArchitectureQuery.Classification.MUST, beforeDigest);
        var candidate = new CapturedRepair.Candidate(pin, beforeDigest, proof, List.of(),
                CapturedRepair.Strategy.RECIPE,
                Optional.of(new JavaRepairRecipes.Spec(
                        JavaRepairRecipes.Recipe.EXTRACT_METHOD_SAFE.id(), "1", "OpenRewrite extract method")),
                Optional.empty(), Optional.empty(),
                List.of(new CapturedRepair.Edit("src/ServiceB.java", beforeDigest, afterDigest, beforeDigest, List.of())),
                List.of(), ContentDigest.sha256Utf8(patch), patch, "UNVERIFIED");
        var proposal = new CapturedRepair.Proposal(CanonicalJson.sha256(List.of(CapturedRepair.VERSION, candidate)), candidate);
        var plan = new CapturedRepairVerification.Plan(
                proposal.identity(), candidate.patchDigest(), beforeDigest, beforeDigest,
                new CapturedRepairVerification.TreeSummary(baseGraph.snapshot(), 2),
                new CapturedRepairVerification.TreeSummary(candGraph.snapshot(), 2),
                new CapturedRepairVerification.TreeSummary(baseGraph.snapshot(), 2),
                List.of(new CapturedRepairVerification.EditPin("src/ServiceB.java", beforeDigest, afterDigest)),
                List.of("app"), List.of("baseline-and-patch", "candidate-compile", "candidate-test"));
        var isolated = new CapturedRepairVerification.IsolatedProof(
                beforeDigest, beforeDigest, beforeDigest, "maven", List.of("app"),
                0, 0, 12, 0, 0, beforeDigest, 8, List.of("candidate.compile", "candidate.test"),
                "QEMU_IN_DOCKER", List.of(), "");
        var verif = new CapturedRepairVerification.Result(
                CapturedRepairVerification.VERSION, CapturedRepairVerification.Verdict.VERIFIED,
                proposal.identity(), plan.identity(), plan,
                List.of(new CapturedRepairVerification.Check("isolated-build-and-test",
                        CapturedRepairVerification.Status.PASSED, "ISOLATED_VM_BUILD_AND_TESTS_PASSED", Optional.of(beforeDigest))),
                Optional.empty(), Optional.empty(), Optional.of(isolated), patch);

        var report = RepairVerificationReport.build(proposal, verif, baseGraph, Optional.of(candGraph),
                Optional.empty(), Optional.empty(), baseQueries, Optional.of(candQueries));
        assertTrue(report.qmoodDelta().isPresent());
        assertTrue(report.astPurity().isPresent());
        assertTrue(report.fourGateEvaluation().isPresent());
        var fg = report.fourGateEvaluation().orElseThrow();
        assertNotNull(fg.get("compileAndTests"));
        assertNotNull(fg.get("springPreservation"));
        assertNotNull(fg.get("astPurity"));
        assertNotNull(fg.get("qmoodGuard"));
        assertNotNull(fg.get("allGatesPassed"));
        assertTrue(report.provenance().openRewriteVersion().isPresent());

        // Persist in SQLite RepairJobStore & read back via REST GET /api/v1/repairs/jobs/{jobId}
        var graphStore = new InMemoryGraphStore();
        graphStore.save(baseGraph, () -> false);
        var reports = new PublishedReports();
        try (var jobStore = new RepairJobStore(dir.resolve("repair-jobs.db"));
                var repairJobs = new RepairVerificationJobs(1, jobStore)) {
            var jobView = repairJobs.submit(AuthenticatedUser.LOCAL_USER_ID, proposal.identity(), (progress, cancelled) -> {
                progress.stage(RepairVerificationJobs.Stage.IMPACT_SCORING, "Scoring impact");
                return new RepairVerificationJobs.ExecutionOutcome(null, report);
            });
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
            while (System.currentTimeMillis() < deadline) {
                if (repairJobs.get(AuthenticatedUser.LOCAL_USER_ID, jobView.jobId()).orElseThrow().terminal()) {
                    break;
                }
                Thread.sleep(20);
            }
            var api = ArchitectureQueryApi.withRepairVerificationJobs(
                    new ArchitectureQueryApi(graphStore, reports, ApiLimits.defaults()), repairJobs);
            var jobResp = api.handle("GET", "/api/v1/repairs/jobs/" + jobView.jobId(), null, new byte[0], () -> false);
            assertEquals(200, jobResp.status());
            var jobData = parseDataMap(jobResp.body());
            assertNotNull(jobData.get("qmoodDelta"));
            assertNotNull(jobData.get("astPurity"));
            assertNotNull(jobData.get("fourGateEvaluation"));
            @SuppressWarnings("unchecked")
            var prov = (Map<String, Object>) jobData.get("provenance");
            assertNotNull(prov.get("openRewriteVersion"));
            assertNotNull(prov.get("openRewriteLstVerified"));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseDataMap(byte[] body) {
        var root = GraphJson.object(GraphJson.read(new String(body, StandardCharsets.UTF_8), LIMITS));
        return (Map<String, Object>) root.get("data");
    }

    @SuppressWarnings("unchecked")
    private static String extractFirstResourceText(Map<String, Object> rpcBody) {
        var res = (Map<String, Object>) rpcBody.get("result");
        var contents = (List<Map<String, Object>>) res.get("contents");
        return String.valueOf(contents.getFirst().get("text"));
    }

    private record FixturePack(KnowledgeGraph graph, String springCtx, String polyCtx, String gwNodeId) {}

    private static FixturePack buildPolyglotAndSpringFixtureGraph() {
        var repo = new RepositoryIdentity("repository:" + ContentDigest.sha256Utf8("wave3-repo").value());
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave3-snap-1"));
        String rootCtx = snap.value();
        String springCtxId = ContentDigest.sha256Utf8("ctx-spring").value();
        String polyCtxId = ContentDigest.sha256Utf8("ctx-poly").value();
        String springCtx = "spring-context:" + springCtxId;
        String polyCtx = "polyglot:" + polyCtxId;

        var evidence = new ArrayList<GraphEvidence>();
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        var edges = new ArrayList<KnowledgeGraph.Edge>();

        GraphEvidence snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        ContentDigest snapEvId = snapEv.identity();
        evidence.add(snapEv);

        String appYml = "features:\n  checkout:\n    timeout:\n      enabled: true\n";
        String orderJava = """
                package com.acme;
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;
                @Service
                public class OrderService {
                    public void submit() {
                        saveTx();
                    }
                    @Transactional
                    public void saveTx() {}
                    @Transactional
                    private void secretInternal() {}
                }
                """;
        GraphEvidence ymlEv = GraphEvidence.capture("source.bytes",
                Map.of(
                        "document", Map.of("path", "src/main/resources/application.yml"),
                        "digest", ContentDigest.sha256Utf8(appYml).value(),
                        "bytesBase64", Base64.getEncoder().encodeToString(appYml.getBytes(StandardCharsets.UTF_8))));
        evidence.add(ymlEv);
        nodes.add(new KnowledgeGraph.Node(id("doc-yml"), rootCtx, "SOURCE_DOCUMENT", List.of(ymlEv.identity())));

        GraphEvidence javaEv = GraphEvidence.capture("source.bytes",
                Map.of(
                        "document", Map.of("path", "src/main/java/com/acme/OrderService.java"),
                        "digest", ContentDigest.sha256Utf8(orderJava).value(),
                        "bytesBase64", Base64.getEncoder().encodeToString(orderJava.getBytes(StandardCharsets.UTF_8))));
        evidence.add(javaEv);
        nodes.add(new KnowledgeGraph.Node(id("doc-java"), rootCtx, "SOURCE_DOCUMENT", List.of(javaEv.identity())));

        // Spring TRUTH_REGION (1 MAY with 0.50 ratio & 1 MUST) + WITNESS
        String mayRegId = id("region-may");
        GraphEvidence mayRegionEv = GraphEvidence.capture("spring.symbolic-region",
                Map.of(
                        "encoding", "symbolic-dag-m4u.2-v1",
                        "region", Map.of(
                                "fact", Map.of("identity", id("fact-timeout")),
                                "classification", "MAY",
                                "mayExposureRatio", new java.math.BigDecimal("0.50"),
                                "validWorldCount", 4,
                                "predicate", "#{${features.checkout.threads} >= 2}")));
        evidence.add(mayRegionEv);
        nodes.add(new KnowledgeGraph.Node(mayRegId, springCtx, "TRUTH_REGION", List.of(mayRegionEv.identity())));

        String mustRegId = id("region-must");
        GraphEvidence mustRegionEv = GraphEvidence.capture("spring.symbolic-region",
                Map.of(
                        "encoding", "symbolic-dag-m4u.2-v1",
                        "region", Map.of(
                                "fact", Map.of("identity", id("fact-core")),
                                "classification", "MUST",
                                "validWorldCount", 4,
                                "predicate", "@ConditionalOnClass(OrderService)")));
        evidence.add(mustRegionEv);
        nodes.add(new KnowledgeGraph.Node(mustRegId, springCtx, "TRUTH_REGION", List.of(mustRegionEv.identity())));

        GraphEvidence witnessEv = GraphEvidence.capture("spring.witness",
                Map.of(
                        "factRegionIdentity", mayRegId,
                        "expected", "TRUE",
                        "assignment", Map.of("features.checkout.threads", "4")));
        evidence.add(witnessEv);
        nodes.add(new KnowledgeGraph.Node(id("witness-may"), springCtx, "CONFIGURATION_WITNESS", List.of(witnessEv.identity())));

        // Polyglot service architecture for RuntimeDriftOverlayExtractor & FailCloseResilienceAnalyzer
        GraphEvidence svcEv = GraphEvidence.capture("polyglot.service-arch", Map.of("schema", "polyglot.service-arch:v1", "edges", 1));
        evidence.add(svcEv);
        GraphEvidence gwEv = GraphEvidence.capture("polyglot.build-component", Map.of("id", "api-gateway", "directory", "api-gateway"));
        evidence.add(gwEv);
        GraphEvidence ordEv = GraphEvidence.capture("polyglot.build-component", Map.of("id", "order-service", "directory", "order-service"));
        evidence.add(ordEv);
        GraphEvidence callEv = GraphEvidence.capture("polyglot.service-call", Map.of("sourceService", "api-gateway", "targetService", "order-service"));
        evidence.add(callEv);

        String gwId = id("svc-gw");
        String ordId = id("svc-ord");
        String epGwId = id("ep-gw");
        nodes.add(new KnowledgeGraph.Node(gwId, polyCtx, "BUILD_COMPONENT", List.of(gwEv.identity())));
        nodes.add(new KnowledgeGraph.Node(ordId, polyCtx, "BUILD_COMPONENT", List.of(ordEv.identity())));
        nodes.add(new KnowledgeGraph.Node(epGwId, polyCtx, "ENDPOINT", List.of(svcEv.identity())));
        edges.add(new KnowledgeGraph.Edge(
                id("edge-gw-order"), polyCtx, "CALLS_SERVICE",
                gwId,
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(ordId), Optional.empty()),
                List.of(callEv.identity()), Optional.empty()));

        var graph = new KnowledgeGraph(
                snap,
                List.of(
                        new KnowledgeGraph.Context(rootCtx, snap, Optional.empty(), snapEvId),
                        new KnowledgeGraph.Context(springCtx, snap,
                                Optional.of(new AnalysisIdentity("analysis:" + ContentDigest.sha256Utf8("spring-a").value())),
                                snapEvId),
                        new KnowledgeGraph.Context(polyCtx, snap,
                                Optional.of(new AnalysisIdentity("analysis:" + ContentDigest.sha256Utf8("poly-a").value())),
                                snapEvId)),
                nodes,
                edges,
                evidence);
        return new FixturePack(graph, springCtx, polyCtx, gwId);
    }

    private static String id(String name) {
        return ContentDigest.sha256Utf8(name).value();
    }

    private static final class QueryFixture {
        private final RepositoryIdentity repo = new RepositoryIdentity(
                "repository:" + ContentDigest.sha256Utf8("qmood-repo").value());
        private final SnapshotIdentity snapshot = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("qmood-snap"));
        private final String context = id("ctx-java");
        private final GraphEvidence baseEvidence = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snapshot));
        private final ContentDigest baseEv = baseEvidence.identity();
        private final List<KnowledgeGraph.Node> nodes = new ArrayList<>();
        private final List<KnowledgeGraph.Edge> edges = new ArrayList<>();
        private final List<GraphEvidence> evidence = new ArrayList<>();

        QueryFixture() {
            evidence.add(baseEvidence);
        }

        static String id(String name) {
            return ContentDigest.sha256Utf8(name).value();
        }

        QueryFixture node(String name) {
            String nodeId = id(name);
            var ev = GraphEvidence.capture("java.declaration",
                    Map.of(
                            "entity", Map.of("identity", nodeId, "kind", EntityKind.TYPE.name(),
                                    "origin", "PROJECT", "canonicalName", "com.acme." + name),
                            "spelling", name));
            evidence.add(ev);
            nodes.add(new KnowledgeGraph.Node(nodeId, context, EntityKind.TYPE.name(), List.of(ev.identity())));
            return this;
        }

        void addEdge(String from, String to) {
            var ev = GraphEvidence.capture("java.dependency", Map.of("from", from, "to", to));
            evidence.add(ev);
            edges.add(new KnowledgeGraph.Edge(id("e:" + from + "->" + to), context, "graph.depends-on",
                    id(from),
                    new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(id(to)), Optional.empty()),
                    List.of(ev.identity()), Optional.empty()));
        }

        KnowledgeGraph graph() {
            return new KnowledgeGraph(
                    snapshot,
                    List.of(new KnowledgeGraph.Context(snapshot.value(), snapshot, Optional.empty(), baseEv),
                            new KnowledgeGraph.Context(context, snapshot,
                                    Optional.of(new AnalysisIdentity("analysis:" + ContentDigest.sha256Utf8("java-a").value())),
                                    baseEv)),
                    nodes,
                    edges,
                    evidence);
        }
    }

    @Test
    void wave3TruthRegionPreservesIncompleteUnknownBigIntegerCountsHonestSpelAndSymbolicTraceWitnesses() {
        var repo = new RepositoryIdentity("repository:" + id("contract-repo"));
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("contract-snap"));
        String rootCtx = snap.value();
        String springCtx = "spring:" + id("contract-spring");
        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var evidence = new ArrayList<GraphEvidence>();
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        evidence.add(snapEv);

        // 1. Incomplete explicit region: 1 trueWorld, 0 falseWorlds, enumerationComplete=false -> MUST stay UNKNOWN!
        String incId = id("region-incomplete");
        var incEv = GraphEvidence.capture("spring.explicit-region", Map.of(
                "encoding", "explicit-worlds-m4d-v1",
                "region", Map.of(
                        "fact", Map.of("identity", id("fact-incomplete")),
                        "trueWorlds", List.of("w1"),
                        "falseWorlds", List.of(),
                        "unknownWorlds", List.of(),
                        "feasibility", Map.of(
                                "status", "FEASIBLE",
                                "enumerationComplete", false,
                                "feasibleWorlds", 1,
                                "unknownFeasibilityWorlds", 0,
                                "declaredAssignments", 8),
                        "classification", "UNKNOWN")));
        evidence.add(incEv);
        nodes.add(new KnowledgeGraph.Node(incId, springCtx, "TRUTH_REGION", List.of(incEv.identity())));

        // 2. Symbolic region with BigInteger > Long.MAX_VALUE (2^70) + non-numeric SpEL + symbolic-trace witness
        var hugeCount = java.math.BigInteger.ONE.shiftLeft(70);
        String trueFormulaId = id("formula-true-70");
        String symId = id("region-huge");
        var symEv = GraphEvidence.capture("spring.symbolic-region", Map.of(
                "encoding", "symbolic-dag-m4u.2-v1",
                "region", Map.of(
                        "fact", Map.of("identity", id("fact-huge")),
                        "trueRegion", trueFormulaId,
                        "falseRegion", id("formula-false-70"),
                        "classification", "MAY",
                        "mayExposureRatio", new java.math.BigDecimal("0.25"),
                        "validWorldCount", hugeCount,
                        "predicate", "#{systemProperties['mode'] == 'prod'} // spelHelperBean")));
        evidence.add(symEv);
        nodes.add(new KnowledgeGraph.Node(symId, springCtx, "TRUTH_REGION", List.of(symEv.identity())));

        // Symbolic trace matching trueFormulaId
        var traceEv = GraphEvidence.capture("spring.symbolic-trace", Map.of(
                "region", trueFormulaId,
                "replayed", true,
                "representative", Map.of(
                        "baseline", List.of(Map.of(
                                "variable", Map.of("name", "routing.fallback.enabled"),
                                "value", Map.of("value", "true"))))));
        evidence.add(traceEv);

        var graph = new KnowledgeGraph(
                snap,
                List.of(
                        new KnowledgeGraph.Context(rootCtx, snap, Optional.empty(), snapEv.identity()),
                        new KnowledgeGraph.Context(springCtx, snap,
                                Optional.of(new AnalysisIdentity("analysis:" + id("contract-analysis"))),
                                snapEv.identity())),
                nodes,
                List.of(),
                evidence);

        var view = Wave3QueryHelpers.buildSpringTruthRegionsView(graph, springCtx, null, 25);
        @SuppressWarnings("unchecked")
        var regions = (List<Map<String, Object>>) view.get("regions");
        assertEquals(2, regions.size());

        var incRow = regions.stream().filter(r -> incId.equals(r.get("identity"))).findFirst().orElseThrow();
        assertEquals("UNKNOWN", incRow.get("truth"), "Incomplete enumeration must never be promoted to MUST");
        assertEquals(Boolean.FALSE, incRow.get("enumerationComplete"));
        assertNull(incRow.get("mayExposureRatio"), "UNKNOWN incomplete region must not emit exposure ratio");

        var symRow = regions.stream().filter(r -> symId.equals(r.get("identity"))).findFirst().orElseThrow();
        assertEquals("MAY", symRow.get("truth"));
        assertEquals(hugeCount, symRow.get("validWorldCount"), "Exact BigInteger must not be truncated to long");
        assertEquals(hugeCount.toString(), symRow.get("validWorldCountExact"));
        assertEquals(Boolean.TRUE, symRow.get("spelExpression"));
        assertEquals(Boolean.FALSE, symRow.get("spelPbLowered"),
                "Non-numeric SpEL and identifier containing 'spel' must not be marked spelPbLowered");
        @SuppressWarnings("unchecked")
        var minimalWitness = (Map<String, Object>) symRow.get("minimalWitness");
        assertNotNull(minimalWitness, "Symbolic trace should populate minimalWitness");
        @SuppressWarnings("unchecked")
        var assign = (Map<String, Object>) minimalWitness.get("assignment");
        assertEquals("true", assign.get("routing.fallback.enabled"));
    }

    @Test
    void wave3QueryHelpersEmitI3TruncationMetadataWhenPassiveScanExceeds128Files() {
        var repo = new RepositoryIdentity("repository:" + id("trunc-repo"));
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("trunc-snap"));
        var rootCtx = snap.value();
        var evidence = new ArrayList<GraphEvidence>();
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        evidence.add(snapEv);
        for (int i = 0; i < 130; i++) {
            String path = "src/main/java/com/acme/Svc" + i + ".java";
            String src = "package com.acme;\nimport org.springframework.stereotype.Service;\n@Service\npublic class Svc" + i + " {}\n";
            var ev = GraphEvidence.capture("source.bytes", Map.of(
                    "document", Map.of(
                            "path", path,
                            "digest", ContentDigest.sha256Utf8(src).value()),
                    "bytesBase64", Base64.getEncoder().encodeToString(src.getBytes(StandardCharsets.UTF_8))));
            evidence.add(ev);
            nodes.add(new KnowledgeGraph.Node(id("doc-" + i), rootCtx, "SOURCE_DOCUMENT", List.of(ev.identity())));
        }
        var graph = new KnowledgeGraph(
                snap,
                List.of(new KnowledgeGraph.Context(rootCtx, snap, Optional.empty(), snapEv.identity())),
                nodes,
                List.of(),
                evidence);

        var trapsView = Wave3QueryHelpers.buildSpringProxyTrapsView(graph, null, null, 200);
        assertEquals(Boolean.TRUE, trapsView.get("truncated"));
        assertEquals(Boolean.TRUE, trapsView.get("scanTruncated"));
        assertEquals(128, trapsView.get("scannedFiles"));
        assertEquals(130, trapsView.get("totalCandidateFiles"));
        @SuppressWarnings("unchecked")
        var gaps = (List<Map<String, Object>>) trapsView.get("capabilityGaps");
        assertEquals(1, gaps.size());
        assertEquals("PASSIVE_SOURCE_SCAN_LIMIT", gaps.getFirst().get("reasonCode"));
    }

    private static void addDependsEdge(QueryFixture fx, String from, String to) {
        fx.addEdge(from, to);
    }
}
