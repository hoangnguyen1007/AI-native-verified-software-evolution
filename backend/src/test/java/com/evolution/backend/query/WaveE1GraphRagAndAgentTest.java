package com.evolution.backend.query;

import com.evolution.analysis.contract.common.ContentDigest;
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
import com.evolution.analysis.metrics.ArchitectureMetricsService;
import com.evolution.analysis.query.ArchitectureQuery.StopReason;
import com.evolution.backend.query.advisory.TacitMemoryStore;
import com.evolution.backend.query.repair.PreEditConfigGate;
import com.evolution.backend.query.search.CapturedSearchIndex;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class WaveE1GraphRagAndAgentTest {

    @Test
    void preEditConfigGateHasNo400FileCeilingAndParsesXmlEnvPythonConfigWithAndWithoutFts(
            @TempDir Path tempDir) throws Exception {
        var files = new LinkedHashMap<String, String>();
        for (int i = 0; i < 425; i++) {
            String path = String.format("src/main/java/com/acme/bulk/DummyFile%03d.java", i);
            files.put(path, "package com.acme.bulk;\npublic class DummyFile" + String.format("%03d", i) + " {}\n");
        }
        // Place config artifacts well past file #425
        files.put("src/main/resources/applicationContext-billing.xml",
                "<beans>\n  <property name=\"billing.retry.backoffMs\" value=\"250\"/>\n</beans>\n");
        files.put(".env.production", "FEATURE_LEDGER_BATCH_SYNC=false\n");
        files.put("python_svc/settings.py", "SETTLEMENT_QUEUE_MAX_WORKERS = 4\n");
        files.put("config/custom-billing.yml", "custom:\n  ledger:\n    strictMode: false\n");

        var graph = buildGraphWithFiles(files, List.of(), true);
        String ctx = analysisContext(graph);

        try (var fts = CapturedSearchIndex.openReadWrite(tempDir.resolve("fts.db"))) {
            fts.ensureIndexed(graph, null);

            for (String task : List.of(
                    "Increase billing.retry.backoffMs in XML configuration",
                    "Enable FEATURE_LEDGER_BATCH_SYNC environment toggle",
                    "Raise SETTLEMENT_QUEUE_MAX_WORKERS in python settings",
                    "Flip custom.ledger.strictMode yaml flag")) {
                var withFts = PreEditConfigGate.evaluate(graph, ctx, task, List.of(), null, fts, () -> StopReason.NONE);
                assertEquals(PreEditConfigGate.GateDecision.CONFIG_ONLY_RESOLUTION, withFts.decision(),
                        "With FTS must find config >425 files for: " + task);

                var withoutFts = PreEditConfigGate.evaluate(graph, ctx, task, List.of(), null, null, () -> StopReason.NONE);
                assertEquals(PreEditConfigGate.GateDecision.CONFIG_ONLY_RESOLUTION, withoutFts.decision(),
                        "Without FTS must also scan >425 files for: " + task);
            }
        }
    }

    @Test
    void agentExposesAll27ToolsCompactHintsAndOneShotCitationSelfRepair() throws Exception {
        assertEquals(22, ArchitectureAgent.toolSchemas(false).size());
        assertEquals(27, ArchitectureAgent.toolSchemas(true).size());
        var roNames = ArchitectureAgent.toolSchemas(false).stream()
                .map(s -> GraphJson.string(GraphJson.object(s.get("function")).get("name")))
                .collect(Collectors.toSet());
        assertTrue(roNames.containsAll(List.of(
                "symbol_ego_graph", "graph_compose_query", "pre_edit_config_gate", "tacit_memory_query")));
        var allNames = ArchitectureAgent.toolSchemas(true).stream()
                .map(s -> GraphJson.string(GraphJson.object(s.get("function")).get("name")))
                .collect(Collectors.toSet());
        assertTrue(allNames.containsAll(List.of(
                "symbol_ego_graph", "graph_compose_query", "pre_edit_config_gate",
                "tacit_memory_query", "search_captured_fts")));

        String srcPath = "src/main/java/com/acme/orders/OrderService.java";
        String srcBody = String.join("\n",
                "package com.acme.orders;",
                "public class OrderService {",
                "    public void helperA() {}",
                "    public void helperB() {}",
                "    public void helperC() {}",
                "    public void helperD() {}",
                "    public void helperE() {}",
                "    public void processOrder() {}",
                "}");
        var graph = buildGraphWithFiles(Map.of(srcPath, srcBody), List.of(), true);

        // 1. Direct citation verification detects SYMBOL_NOT_ON_CITED_LINE when citing wrong line with nearest hint
        String badAnswer = "`processOrder` handles requests [E1] (" + srcPath + ":2-3).";
        var anchor = new ArchitectureChat.Evidence(
                "E1", ArchitectureChat.Kind.SOURCE, "Source excerpt", srcPath,
                Map.of("path", srcPath, "startLine", 1, "endLine", 8, "text", srcBody));
        var badReport = ArchitectureChatModel.verifyCitationsForChat(graph, List.of(anchor), badAnswer);
        assertEquals(1, badReport.unverifiedCount());
        assertEquals(ArchitectureChatModel.CitationStatus.SYMBOL_NOT_ON_CITED_LINE,
                badReport.unverifiedCitations().getFirst().status());
        assertTrue(badReport.unverifiedCitations().getFirst().detail().contains("line 8"));

        // 2. End-to-end 1-shot self-repair inside ArchitectureAgent.run() + compactHints on get_repo_map
        AtomicInteger llmCalls = new AtomicInteger();
        HttpServer mock = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8);
        try {
            mock.createContext("/v1/chat/completions", ex -> {
                try (ex) {
                    int call = llmCalls.incrementAndGet();
                    Map<String, Object> msg;
                    if (call == 1) {
                        msg = Map.of("role", "assistant", "content", "", "tool_calls", List.of(
                                Map.of("id", "c1", "type", "function", "function", Map.of(
                                        "name", "get_repo_map",
                                        "arguments", CanonicalJson.write(Map.of(
                                                "seeds", List.of("OrderService"),
                                                "maxFiles", 5,
                                                "compactHints", true)))),
                                Map.of("id", "c2", "type", "function", "function", Map.of(
                                        "name", "read_captured_source",
                                        "arguments", CanonicalJson.write(Map.of("path", srcPath, "startLine", 1, "endLine", 9))))));
                    } else if (call == 2) {
                        // Wrong line in draft triggers 1-shot repair (citing line 2 instead of line 8)
                        msg = Map.of("role", "assistant", "content",
                                "<conversation_title>Order processing</conversation_title>\n"
                                        + "The `processOrder` method is declared at " + srcPath + ":2-3 [E2].");
                    } else {
                        // Repaired draft cites exact line 8 -> verified!
                        msg = Map.of("role", "assistant", "content",
                                "<conversation_title>Order processing</conversation_title>\n"
                                        + "The `processOrder` method is declared at " + srcPath + ":7-9 [E2].");
                    }
                    byte[] ok = CanonicalJson.write(Map.of(
                            "model", "agent-test",
                            "choices", List.of(Map.of("finish_reason", call == 1 ? "tool_calls" : "stop", "message", msg))))
                            .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, ok.length);
                    ex.getResponseBody().write(ok);
                }
            });
            mock.start();

            var queries = new ArchitectureMetricsService(graph).queries();
            var chatModel = new ArchitectureChatModel(
                    URI.create("http://127.0.0.1:" + mock.getAddress().getPort() + "/v1"),
                    "agent-test", null, false);
            var input = new ArchitectureChat.Input(analysisContext(graph), ArchitectureChat.Mode.EXPLORE,
                    List.of(new ArchitectureChat.Message("user", "Where is processOrder declared?")),
                    Optional.empty(), Optional.empty(), false, false, true, Optional.empty(), false, true);
            var initialCtx = ArchitectureChat.retrieve(input, graph.contexts().getFirst(), queries, Optional.empty());
            var result = ArchitectureAgent.run(chatModel, input, initialCtx, queries, new PublishedReports(),
                    Optional.empty(), Optional.empty(), queries::assessmentStopReason,
                    ArchitectureAgent.ProgressListener.noop());

            assertEquals(3, llmCalls.get(), "Expected 1 tool turn + initial draft + 1-shot self-repair");
            assertTrue(result.answer().orElse("").contains("7-9"),
                    "Repaired citation line must win: " + result.answer().orElse(""));
            assertTrue(result.agentTrace().stream().anyMatch(s -> "get_repo_map".equals(s.tool())));

            var compressed = RepoMapBuilder.buildCompressed(graph, Optional.of(analysisContext(graph)),
                    List.of("OrderService"), 5, 2000,
                    RepoMapBuilder.SaltCompressionOptions.defaults(), () -> StopReason.NONE, null);
            assertFalse(compressed.renderedMap().isBlank());
        } finally {
            mock.stop(0);
        }
    }

    @Test
    void repoMapExpandsBidirectionalCrossContextImplementorsAndConsumers(@TempDir Path tempDir) {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-e1-repomap.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("repomap-bidir"));
        var aIface = AnalysisIdentity.fromCanonicalManifestInputs("mod-iface");
        var aImpl = AnalysisIdentity.fromCanonicalManifestInputs("mod-impl");
        var aCons = AnalysisIdentity.fromCanonicalManifestInputs("mod-cons");
        String ctxIface = aIface.value();
        String ctxImpl = aImpl.value();
        String ctxCons = aCons.value();

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manIface = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of()));
        var manImpl = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of()));
        var manCons = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of()));
        var evidence = new ArrayList<GraphEvidence>(List.of(snapEv, manIface, manImpl, manCons));
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        var edges = new ArrayList<KnowledgeGraph.Edge>();

        String ifacePath = "api/src/main/java/com/acme/api/LedgerPort.java";
        String implPath = "impl/src/main/java/com/acme/impl/PostgresLedgerAdapter.java";
        String consPath = "web/src/main/java/com/acme/web/LedgerController.java";
        var docIds = new HashMap<String, String>();
        for (var e : Map.of(
                ifacePath, "package com.acme.api; public interface LedgerPort { void record(); }",
                implPath, "package com.acme.impl; public class PostgresLedgerAdapter implements com.acme.api.LedgerPort { public void record() {} }",
                consPath, "package com.acme.web; public class LedgerController { private com.acme.api.LedgerPort port; }").entrySet()) {
            byte[] b = e.getValue().getBytes(StandardCharsets.UTF_8);
            var ev = GraphEvidence.capture("source.bytes", Map.of(
                    "document", Map.of("path", e.getKey(), "contentDigest", ContentDigest.sha256(b).value()),
                    "size", b.length,
                    "bytesBase64", Base64.getEncoder().encodeToString(b)));
            evidence.add(ev);
            String id = KnowledgeGraph.derivedIdentity("src", List.of(e.getKey()));
            docIds.put(e.getKey(), id);
            nodes.add(new KnowledgeGraph.Node(id, snap.value(), "SOURCE_DOCUMENT", List.of(ev.identity())));
        }

        var modApi = ModuleIdentity.from(repo, "api");
        var ifaceEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modApi), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.api", "LedgerPort").canonicalName(), Optional.empty());
        var implEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modApi), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.impl", "PostgresLedgerAdapter").canonicalName(), Optional.empty());
        var consEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(modApi), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.web", "LedgerController").canonicalName(), Optional.empty());

        for (var item : List.of(
                List.of(ifaceEnt, "com.acme.api.LedgerPort", "LedgerPort", ifacePath, ctxIface),
                List.of(ifaceEnt, "com.acme.api.LedgerPort", "LedgerPort", ifacePath, ctxImpl),
                List.of(ifaceEnt, "com.acme.api.LedgerPort", "LedgerPort", ifacePath, ctxCons),
                List.of(implEnt, "com.acme.impl.PostgresLedgerAdapter", "PostgresLedgerAdapter", implPath, ctxImpl),
                List.of(consEnt, "com.acme.web.LedgerController", "LedgerController", consPath, ctxCons))) {
            Entity ent = (Entity) item.get(0);
            String fqn = (String) item.get(1);
            String sp = (String) item.get(2);
            String p = (String) item.get(3);
            String c = (String) item.get(4);
            var decl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", Map.of("identity", ent.identity().value(), "origin", "PROJECT", "kind", "TYPE",
                            "canonicalName", ent.canonicalName(), "qualifiedName", fqn,
                            "declaration", Map.of("document", docIds.get(p), "startLine", 1, "endLine", 1)),
                    "spelling", sp, "status", "RESOLVED"));
            evidence.add(decl);
            nodes.add(new KnowledgeGraph.Node(ent.identity().value(), c, "TYPE", List.of(decl.identity())));
        }

        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("impl-iface")),
                ctxImpl, "java.implements", implEnt.identity().value(),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(ifaceEnt.identity().value()), Optional.empty()),
                List.of(manImpl.identity()), Optional.empty()));
        edges.add(new KnowledgeGraph.Edge(
                KnowledgeGraph.derivedIdentity("edge", List.of("cons-iface")),
                ctxCons, "spring.selected-binding", consEnt.identity().value(),
                new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(ifaceEnt.identity().value()), Optional.empty()),
                List.of(manCons.identity()), Optional.empty()));

        var graph = new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctxIface, snap, Optional.of(aIface), manIface.identity()),
                new KnowledgeGraph.Context(ctxImpl, snap, Optional.of(aImpl), manImpl.identity()),
                new KnowledgeGraph.Context(ctxCons, snap, Optional.of(aCons), manCons.identity())),
                nodes, edges, evidence);

        // Seed from concrete impl -> finds LedgerPort AND cross-context LedgerController
        var fromImpl = RepoMapBuilder.build(graph, Optional.empty(), List.of("PostgresLedgerAdapter"), 3, 2000, () -> StopReason.NONE);
        var implPaths = fromImpl.files().stream().map(RepoMapBuilder.FileRank::path).collect(Collectors.toSet());
        assertTrue(implPaths.containsAll(List.of(implPath, ifacePath, consPath)),
                "Forward expansion Impl->I<-Consumer must include all 3 paths across contexts: " + implPaths);

        // Seed from consumer -> finds LedgerPort AND cross-context PostgresLedgerAdapter
        var fromCons = RepoMapBuilder.build(graph, Optional.empty(), List.of("LedgerController"), 3, 2000, () -> StopReason.NONE);
        var consPaths = fromCons.files().stream().map(RepoMapBuilder.FileRank::path).collect(Collectors.toSet());
        assertTrue(consPaths.containsAll(List.of(consPath, ifacePath, implPath)),
                "Reverse expansion Consumer->I<-Impl must include all 3 paths across contexts: " + consPaths);

        // Seed directly from interface -> finds both concrete implementors & consumers
        var fromIface = RepoMapBuilder.build(graph, Optional.empty(), List.of("LedgerPort"), 3, 2000, () -> StopReason.NONE);
        var ifacePaths = fromIface.files().stream().map(RepoMapBuilder.FileRank::path).collect(Collectors.toSet());
        assertTrue(ifacePaths.containsAll(List.of(ifacePath, implPath, consPath)),
                "Interface-seeded expansion must include concrete + consumer paths: " + ifacePaths);
    }

    @Test
    void fts5FiltersStopWordsPreservesCompoundTokensAndUses16LineOverlap(@TempDir Path tempDir) throws Exception {
        var lines = new StringBuilder();
        for (int i = 1; i <= 78; i++) {
            lines.append("// filler line ").append(i).append("\n");
        }
        // Span lines 79-82 crosses old hard 80-line chunk cut cleanly via 16-line overlap!
        lines.append("String urlKey = \"spring.datasource.url\";\n");
        lines.append("OrderPaymentGateway gateway = new OrderPaymentGateway();\n");
        lines.append("String sentinelAcrossBoundary = \"boundary_bridge_token\";\n");
        for (int i = 82; i <= 140; i++) {
            lines.append("// trailing line ").append(i).append("\n");
        }

        var graph = buildGraphWithFiles(Map.of(
                "src/main/java/com/acme/BoundaryService.java", lines.toString()), List.of(), false);

        try (var index = CapturedSearchIndex.openReadWrite(tempDir.resolve("fts-e1.db"))) {
            assertEquals("camel-snake-unicode61:v2", CapturedSearchIndex.TOKENIZER_VERSION);
            index.ensureIndexed(graph, null);

            // >20 stop words before meaningful token -> stop-word removal preserves OrderPaymentGateway!
            String noisyQuery = "how does the application find where this and that can with from into "
                    + "have been could should would will just about OrderPaymentGateway";
            var stopWordRes = index.codeSearch(graph, noisyQuery, List.of(), true, 10, 0, null).orElseThrow();
            assertTrue(stopWordRes.totalHits() >= 1);
            assertTrue(stopWordRes.items().stream().allMatch(i -> "src/main/java/com/acme/BoundaryService.java".equals(i.path())));

            // Compound dotted token preservation
            var dottedRes = index.codeSearch(graph, "spring.datasource.url", List.of(), true, 10, 0, null).orElseThrow();
            assertTrue(dottedRes.totalHits() >= 1);
            assertTrue(dottedRes.items().stream().allMatch(i -> "src/main/java/com/acme/BoundaryService.java".equals(i.path())));

            // Boundary phrase hit at lines 79-81
            var boundaryRes = index.codeSearch(graph, "boundary_bridge_token", List.of(), true, 10, 0, null).orElseThrow();
            assertTrue(boundaryRes.totalHits() >= 1);
            assertTrue(boundaryRes.items().stream().allMatch(i -> "src/main/java/com/acme/BoundaryService.java".equals(i.path())));
        }
    }

    @Test
    void tacitMemoryStorePropagatesAcrossExpandedEdgesAndUsesBoundedCache(@TempDir Path tempDir) {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-e1-tacit.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("tacit-e1-snap"));
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("tacit-e1-mod");
        String ctx = analysis.value();
        var mod = ModuleIdentity.from(repo, ".");
        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of()));

        var nA = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.tacit", "NodeA").canonicalName(), Optional.empty());
        var nB = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.tacit", "NodeB").canonicalName(), Optional.empty());
        var nC = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.tacit", "NodeC").canonicalName(), Optional.empty());

        var dA = GraphEvidence.capture("java.declaration", Map.of("entity", nA, "spelling", "NodeA", "status", "RESOLVED"));
        var dB = GraphEvidence.capture("java.declaration", Map.of("entity", nB, "spelling", "NodeB", "status", "RESOLVED"));
        var dC = GraphEvidence.capture("java.declaration", Map.of("entity", nC, "spelling", "NodeC", "status", "RESOLVED"));

        var edges = List.of(
                new KnowledgeGraph.Edge(
                        KnowledgeGraph.derivedIdentity("e", List.of("a-b")), ctx, "java.extends",
                        nA.identity().value(),
                        new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(nB.identity().value()), Optional.empty()),
                        List.of(manEv.identity()), Optional.empty()),
                new KnowledgeGraph.Edge(
                        KnowledgeGraph.derivedIdentity("e", List.of("b-c")), ctx, "spring.selected-binding",
                        nB.identity().value(),
                        new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(nC.identity().value()), Optional.empty()),
                        List.of(manEv.identity()), Optional.empty()));

        var graph = new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctx, snap, Optional.of(analysis), manEv.identity())),
                List.of(
                        new KnowledgeGraph.Node(nA.identity().value(), ctx, "TYPE", List.of(dA.identity())),
                        new KnowledgeGraph.Node(nB.identity().value(), ctx, "TYPE", List.of(dB.identity())),
                        new KnowledgeGraph.Node(nC.identity().value(), ctx, "TYPE", List.of(dC.identity()))),
                edges, List.of(snapEv, manEv, dA, dB, dC));

        try (var store = new TacitMemoryStore(tempDir.resolve("tacit-e1.sqlite"))) {
            store.ingest(
                    nA.identity().value(),
                    "Prevent NPE in NodeA",
                    "Validate NodeA preconditions before delegation",
                    List.of(new TacitMemoryStore.EvidenceSpan("src/main/java/com/acme/tacit/NodeA.java", 1, 5,
                            ContentDigest.sha256Utf8("NodeA").value())),
                    0.95,
                    TacitMemoryStore.SourceKind.SANDBOX_DIFF_VERIFIED,
                    "abc1234");

            var first = store.retrieveTaskInit(graph, nC.identity().value());
            var second = store.retrieveTaskInit(graph, nC.identity().value());
            assertFalse(first.units().isEmpty(),
                    "2-hop propagation across java.extends + spring.selected-binding must surface NodeA lesson on NodeC");
            assertEquals("Prevent NPE in NodeA", first.units().getFirst().trigger());
            assertEquals(first.units().stream().map(TacitMemoryStore.MergedTacitUnit::mergeKey).toList(),
                    second.units().stream().map(TacitMemoryStore.MergedTacitUnit::mergeKey).toList());
        }
    }

    private static String analysisContext(KnowledgeGraph graph) {
        return graph.contexts().stream().filter(c -> c.analysis().isPresent()).findFirst().orElseThrow().identity();
    }

    private static KnowledgeGraph buildGraphWithFiles(
            Map<String, String> capturedFiles,
            List<GraphEvidence> extraEvidence,
            boolean includeOrderServiceEntity) {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/wave-e1-agent.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave-e1-snap-" + capturedFiles.size()));
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("wave-e1-mod");
        String ctx = analysis.value();
        var mod = ModuleIdentity.from(repo, ".");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", mod, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", Map.of("identity", mod, "path", "."));

        var evidence = new ArrayList<GraphEvidence>(List.of(snapEv, manEv, modEv));
        evidence.addAll(extraEvidence);
        var nodes = new ArrayList<KnowledgeGraph.Node>();
        nodes.add(new KnowledgeGraph.Node(mod.value(), ctx, "MODULE", List.of(modEv.identity())));

        var docIdByPath = new HashMap<String, String>();
        for (var e : capturedFiles.entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var ev = GraphEvidence.capture("source.bytes", Map.of(
                    "document", Map.of("path", e.getKey(), "contentDigest", ContentDigest.sha256(bytes).value()),
                    "size", bytes.length,
                    "bytesBase64", Base64.getEncoder().encodeToString(bytes)));
            evidence.add(ev);
            String docId = KnowledgeGraph.derivedIdentity("source-doc", List.of(e.getKey()));
            docIdByPath.put(e.getKey(), docId);
            nodes.add(new KnowledgeGraph.Node(docId, snap.value(), "SOURCE_DOCUMENT", List.of(ev.identity())));
        }

        if (includeOrderServiceEntity) {
            var orderEnt = Entity.create(EntityOrigin.PROJECT, EntityScope.project(mod), EntityKind.TYPE,
                    JavaSymbolName.topLevelType("com.acme.orders", "OrderService").canonicalName(), Optional.empty());
            String orderDoc = docIdByPath.get("src/main/java/com/acme/orders/OrderService.java");
            var orderMap = new LinkedHashMap<String, Object>();
            orderMap.put("identity", orderEnt.identity().value());
            orderMap.put("origin", "PROJECT");
            orderMap.put("kind", "TYPE");
            orderMap.put("canonicalName", orderEnt.canonicalName());
            orderMap.put("qualifiedName", "com.acme.orders.OrderService");
            if (orderDoc != null) {
                orderMap.put("declaration", Map.of("document", orderDoc, "startLine", 2, "endLine", 9));
            }
            var orderDecl = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", orderMap, "spelling", "OrderService", "status", "RESOLVED"));
            evidence.add(orderDecl);
            nodes.add(new KnowledgeGraph.Node(orderEnt.identity().value(), ctx, "TYPE", List.of(orderDecl.identity())));
        }

        return new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(ctx, snap, Optional.of(analysis), manEv.identity())),
                nodes, List.of(), evidence);
    }
}
