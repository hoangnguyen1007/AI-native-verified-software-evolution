package com.evolution.backend.analysis;

import com.evolution.analysis.acquisition.streaming.*;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.source.RepositorySnapshot;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.filesystem.*;
import com.evolution.analysis.graph.*;
import com.evolution.analysis.ingestion.RepositoryInputs;
import com.evolution.analysis.polyglot.*;
import com.evolution.analysis.readiness.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PolyglotScanTest {
    @TempDir
    Path directory;

    @Test
    void grpcClientsJoinProtobufContractsAndServerHandlersThroughDiskPublication() throws Exception {
        Path source = Files.createDirectory(directory.resolve("rpc-source"));
        Files.writeString(source.resolve("cart.proto"),
                "syntax=\"proto3\"; package shop; message Req {} message Reply {} service CartService { rpc GetCart(Req) returns (Reply); } service AdService { rpc GetAds(Req) returns (Reply); }");
        Files.writeString(source.resolve("client.go"),
                "package main\nfunc f(){ pb.NewCartServiceClient(conn).GetCart(ctx, req); pb.NewAdServiceClient(conn).GetAds(ctx, req); ordinary.GetCart(req) }");
        Files.writeString(source.resolve("JavaServer.java"),
                "class Ads extends shop.AdServiceGrpc.AdServiceImplBase { @Override public void getAds(Req r, StreamObserver<Reply> out) {} }");
        Files.writeString(source.resolve("server.py"),
                "import demo_pb2_grpc\nclass Cart(demo_pb2_grpc.CartServiceServicer):\n    def GetCart(self, request, context):\n        return Reply()\n");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:grpc-scan");
        try (var intake = new RepositoryIntake(directory.resolve("rpc-intake"))) {
            intake.localComplete(source, "rpc",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("rpc", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("rpc", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("rpc-work"), () -> false);
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var pages = new PartitionedGraphStore(directory.resolve("rpc-pages"));
            var snapshots = directory.resolve("rpc-snapshots");
            var published = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(2, graph.edges().stream().filter(e -> e.kind().equals("polyglot.grpc-service-call.candidate"))
                    .count());
            assertEquals(2, graph.edges().stream().filter(e -> e.kind().equals("INVOKES_RPC")).count());
            assertEquals(2,
                    graph.edges().stream().filter(e -> e.kind().equals("polyglot.grpc-contract.candidate")).count());
            assertEquals(2,
                    graph.edges().stream().filter(e -> e.kind().equals("polyglot.grpc-implements.candidate")).count());
            assertEquals(4, published.gapReasons().get("GRPC_ROUTING_EVIDENCE_MISSING"));
            assertEquals(graph.nodes().stream().filter(n -> n.kind().equals("CAPABILITY_GAP"))
                    .map(KnowledgeGraph.Node::identity).distinct().count(), published.gaps());
            assertEquals(graph.nodes().stream().filter(n -> n.kind().equals("CAPABILITY_GAP")).count(),
                    published.gapNodes());
            assertTrue(graph.evidence().stream().anyMatch(e -> e.family().equals("evidence.gap")
                    && e.canonicalJson().contains("GRPC_ROUTING_EVIDENCE_MISSING")));
            assertTrue(graph.evidence().stream().filter(e -> e.family().equals("polyglot.grpc-source-match"))
                    .allMatch(e -> e.canonicalJson().contains("\"runtimeObserved\":false")));
            assertTrue(
                    graph.evidence().stream()
                            .filter(e -> e.family().equals("polyglot.source-syntax")
                                    && e.canonicalJson().contains("\"rowType\":\"FACT\""))
                            .allMatch(e -> e.canonicalJson().contains("source.tree-sitter:m8.4-semantic-wrapper-v6")
                                    || e.canonicalJson().contains("source.javaparser-grpc:m8.4-v1")),
                    "Capture uses the actual frontend version, including incremental SDK changes");
            assertTrue(new PartitionedGraphStore(directory.resolve("rpc-pages"))
                    .partition(published.graph(), snapshot.identity().value()).isPresent());
            assertEquals(published.graph(), pages
                    .build(input, snapshots, () -> false, store -> scan.project(result, store, () -> false)).graph());
        }
    }

    @Test
    void ordinaryScanPublishesUriCandidateLinksToGoAndFrontendRoutesWithTypedUnknowns() throws Exception {
        Path source = Files.createDirectory(directory.resolve("http-source"));
        Files.writeString(source.resolve("client.ts"),
                "fetch('/pets/42'); axios.get('/cart'); fetch('/pets/42', {method:'POST'}); fetch('/api/pets/42');");
        Files.writeString(source.resolve("server.js"), "app.get('/pets/:id', handler);");
        Files.writeString(source.resolve("main.go"),
                "package main\nfunc register() { http.HandleFunc(\"/cart\", handler) }");
        Files.writeString(source.resolve("client.py"), "import requests\nrequests.get('/pets/42')\n");
        Files.writeString(source.resolve("client.go"), "package main\nfunc request() { http.Get(\"/pets/42\") }");
        Files.writeString(source.resolve("Client.cs"), "class Client { void F(){ client.GetAsync(\"/pets/42\"); } }");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:http-scan");
        try (var intake = new RepositoryIntake(directory.resolve("http-intake"))) {
            intake.local(source, "http", new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()),
                    () -> false);
            var readiness = intake.readiness("http", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("http", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("http-work"), () -> false);
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var pages = new PartitionedGraphStore(directory.resolve("http-pages"));
            var snapshots = directory.resolve("http-snapshots");
            var published = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(5,
                    graph.edges().stream().filter(e -> e.kind().equals("polyglot.service-call.candidate")).count());
            assertEquals(5, graph.edges().stream().filter(e -> e.kind().equals("CALLS_SERVICE")).count());
            assertTrue(graph.edges().stream().noneMatch(e -> e.kind().equals("polyglot.service-call")));
            assertEquals(7,
                    graph.evidence().stream().filter(e -> e.family().equals("polyglot.http-uri-match")).count());
            assertEquals(2, graph.evidence().stream().filter(
                    e -> e.family().equals("evidence.gap") && e.canonicalJson().contains("HTTP_URI_NO_CANDIDATE"))
                    .count());
            assertEquals(published.graph(), pages
                    .build(input, snapshots, () -> false, store -> scan.project(result, store, () -> false)).graph());
        }
    }

    @Test
    void protobufDeclarationsAndRpcReachTheCanonicalGraphWithoutSyntheticStubs() throws Exception {
        Path source = Files.createDirectory(directory.resolve("proto-source"));
        Files.writeString(source.resolve("shop.proto"),
                "syntax=\"proto3\";package shop; message Request {string id=1;} message Reply {} service Store {rpc Lookup(Request) returns(Reply);rpc Remote(.external.Request) returns(Reply);}");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:proto-scan");
        try (var intake = new RepositoryIntake(directory.resolve("proto-intake"))) {
            intake.localComplete(source, "proto",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("proto", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("proto", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("proto-work"), () -> false);
            assertEquals(1, result.syntax().parsed());
            assertEquals(1, result.languages().get("protobuf"));
            assertTrue(result.gaps().stream().anyMatch(g -> g.reasonCode().equals("PROTOBUF_GENERATOR_REQUIRED")));
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var snapshots = directory.resolve("proto-snapshots");
            var pages = new PartitionedGraphStore(directory.resolve("proto-pages"));
            var publication = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(publication.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(2, graph.nodes().stream().filter(n -> n.kind().equals("PROTOBUF_MESSAGE")).count());
            assertEquals(1, graph.nodes().stream().filter(n -> n.kind().equals("PROTOBUF_SERVICE")).count());
            assertEquals(2, graph.nodes().stream().filter(n -> n.kind().equals("PROTOBUF_RPC_METHOD")).count());
            assertTrue(graph.edges().stream().anyMatch(e -> e.kind().equals("syntax.rpc-method")));
            var references = graph.edges().stream()
                    .filter(e -> e.kind().startsWith("protobuf.rpc-") && e.kind().endsWith(".candidate")).toList();
            assertEquals(4, references.size());
            assertEquals(1, references.stream().filter(e -> e.target().state() == KnowledgeGraph.TargetState.UNRESOLVED)
                    .count());
            assertTrue(graph.evidence().stream().anyMatch(e -> e.family().equals("evidence.gap")
                    && e.canonicalJson().contains("PROTOBUF_SCHEMA_TYPE_UNRESOLVED")));
            assertTrue(graph.edges().stream().noneMatch(e -> e.kind().equals("java.calls")));
            assertEquals(publication.graph(), pages
                    .build(input, snapshots, () -> false, store -> scan.project(result, store, () -> false)).graph());
        }
    }

    @Test
    void anUnavailableOptionalGrammarKeepsItsOutcomeWithoutDuplicatingTheNativeObligation() throws Exception {
        Path source = Files.createDirectory(directory.resolve("groovy-source"));
        Files.writeString(source.resolve("App.groovy"), "class App { def run() { work() } }");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:groovy-obligation");
        try (var intake = new RepositoryIntake(directory.resolve("groovy-intake"))) {
            var captured = intake.localComplete(source, "groovy",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("groovy", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var result = new PolyglotScan().run("groovy", intake, readiness,
                    EvidenceContext
                            .forSnapshot(SnapshotIdentity.from(repo, captured.manifest().orElseThrow().inventory())),
                    Optional.empty(), directory.resolve("work"), () -> false);
            assertEquals(Map.of("groovy", 1L), result.uncovered());
            assertEquals(1, result.gaps().size());
            assertEquals("NATIVE_CONTEXT_REQUIRED", result.gaps().getFirst().reasonCode());
            assertEquals(1, result.syntax().failures().get("groovy:SYNTAX_GRAMMAR_UNAVAILABLE"));
            try (var rows = result.tables().open(result.syntax().records(), () -> false)) {
                assertEquals("SYNTAX_GRAMMAR_UNAVAILABLE", rows.next().fields().get("status"));
                assertNull(rows.next());
            }
        }
    }

    @Test
    void allNativeLanguagesRemainInInventoryAndGraphWithoutInventingSemanticCoverage() throws Exception {
        Path source = Files.createDirectory(directory.resolve("source"));
        for (var file : Map
                .of("go/main.go", "package main\nfunc main() {}", "python/app.py", "print('fixture')", "dotnet/App.cs",
                        "class App {}", "node/app.js", "function run() {}", "java/App.java", "class App {}")
                .entrySet()) {
            Path path = source.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        Files.writeString(source.resolve("go/go.mod"), "module fixture\ngo 1.23\n");
        Files.writeString(source.resolve("python/pyproject.toml"), "[project]\nname='fixture'\nversion='1'\n");
        Files.writeString(source.resolve("dotnet/App.csproj"),
                "<Project Sdk=\"Microsoft.NET.Sdk\"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>");
        Files.writeString(source.resolve("node/package.json"), "{\"name\":\"fixture\",\"version\":\"1.0.0\"}");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:scan-polyglot");
        try (var intake = new RepositoryIntake(directory.resolve("intake"))) {
            var captured = intake.local(source, "revision",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("revision", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var context = EvidenceContext.forSnapshot(snapshot.identity());
            var scan = new PolyglotScan();
            var result = scan.run("revision", intake, readiness, context, Optional.empty(), directory.resolve("work"),
                    () -> false);
            assertEquals(Map.of("go", 1L, "python", 1L, "csharp", 1L, "javascript", 1L, "java", 1L),
                    result.languages());
            assertEquals(4, result.gaps().size());
            assertEquals(0, result.nativeObservationRows());
            assertEquals(4, result.syntax().parsed());
            assertEquals(1, result.syntax().categories().get("python:CALL"));
            assertTrue(result.syntax().failures().isEmpty());
            assertEquals(captured.manifest().orElseThrow().entries(), result.inventory().entries().rows());
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var published = new PartitionedGraphStore(directory.resolve("pages")).build(input,
                    directory.resolve("snapshots"), () -> false, store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    directory.resolve("snapshots/" + published.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(result.inventory().entries().rows(),
                    graph.nodes().stream().filter(n -> n.kind().equals("INVENTORY_ENTRY")).count());
            assertEquals(readiness.modules().size(),
                    graph.nodes().stream().filter(n -> n.kind().equals("BUILD_COMPONENT")).count());
            assertEquals(1, graph.nodes().stream().filter(n -> n.kind().equals("CALL_SITE")).count());
            assertTrue(graph.edges().stream().anyMatch(e -> e.kind().equals("syntax.call")));
            assertTrue(graph.edges().stream().noneMatch(e -> e.kind().equals("java.calls")));
            assertTrue(graph.evidence().stream().anyMatch(
                    e -> e.family().equals("polyglot.inventory-entry") && e.canonicalJson().contains("python")));
            assertEquals(published.graph(),
                    new PartitionedGraphStore(directory.resolve("pages")).build(input, directory.resolve("snapshots"),
                            () -> false, store -> scan.project(result, store, () -> false)).graph());
            var fallbackContext = EvidenceContext
                    .forSnapshot(SnapshotIdentity.from(repo, result.inventory().inventory()));
            var fallback = scan.run("revision", intake, readiness, fallbackContext, Optional.empty(),
                    directory.resolve("work"), () -> false);
            var raw = new PartitionedGraphStore(directory.resolve("raw-pages")).build(
                    fallbackContext.snapshotIdentity(), directory.resolve("raw-snapshots"), () -> false,
                    store -> scan.projectInventoryRoot(fallback, store, () -> false));
            var partial = FileGraphStore.readSnapshot(
                    directory.resolve("raw-snapshots/" + raw.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(result.inventory().entries().rows(),
                    partial.nodes().stream().filter(n -> n.kind().equals("INVENTORY_ENTRY")).count());
            assertTrue(partial.evidence().stream().anyMatch(e -> e.family().equals("evidence.gap")
                    && e.canonicalJson().contains("JAVA_COMPATIBILITY_WORKER_REQUIRED")));
            assertTrue(partial.edges().stream().anyMatch(e -> e.kind().equals("syntax.call")));
            assertTrue(partial.contexts().stream().allMatch(c -> c.analysis().isEmpty()));
        }
    }

    @Test
    void capturedProviderRowsAreAttachedWithSourceBindingAndProducerTrust() throws Exception {
        Path source = Files.createDirectory(directory.resolve("source"));
        Files.writeString(source.resolve("main.go"), "package main\nfunc main() {}\n");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:native-scan-protocol");
        var policy = ContentDigest.sha256Utf8("operator policy");
        try (var intake = new RepositoryIntake(directory.resolve("intake"))) {
            intake.local(source, "revision", new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()),
                    () -> false);
            var readiness = intake.readiness("revision", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var context = EvidenceContext.forSnapshot(snapshot.identity());
            var content = new StreamingContentStore(directory.resolve("native/cas"));
            var tables = new SemanticTables(content, 65536);
            var inventory = new PolyglotInventory().scan("revision", intake.inventory(), intake.content(), tables,
                    () -> false);
            var empty = tables.write(SemanticTables.Kind.DOCUMENT, Collections.emptyIterator(), () -> false);
            var census = tables.write(SemanticTables.Kind.CENSUS, Collections.emptyIterator(), () -> false);
            var resolution = content.put(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)), () -> false);
            var prototype = new LanguageSemanticRequest(context, inventory.inventory(), "root", "main", "main",
                    "default", "go", "1.23", empty, census, resolution,
                    new VersionedIdentifier("authored.protocol", "1"), ContentDigest.sha256Utf8("tool"), policy,
                    ContentDigest.sha256Utf8("work"));
            var bytes = Files.readAllBytes(source.resolve("main.go"));
            var captured = content.put(new ByteArrayInputStream(bytes), () -> false);
            var documents = tables.write(SemanticTables.Kind.DOCUMENT,
                    List.of(new SemanticTables.Row(SemanticTables.Kind.DOCUMENT, "main.go", prototype.scope(),
                            Map.of("content", captured))).iterator(),
                    () -> false);
            var questions = new ArrayList<SemanticTables.Row>();
            var facts = new ArrayList<SemanticTables.Row>();
            for (String category : LanguageProfile.requiredCategories()) {
                var question = new SemanticTables.Row(SemanticTables.Kind.CENSUS, category, prototype.scope(),
                        Map.of("category", category, "document", "main.go"));
                questions.add(question);
                var fields = new TreeMap<String, Object>();
                fields.put("obligation", question.identity().value());
                fields.put("status",
                        Set.of("A01", "A04", "A06", "A11", "A12").contains(category) ? "RESOLVED" : "NOT_APPLICABLE");
                fields.put("targets", List.of());
                if (category.equals("A06")) {
                    String target = ContentDigest.sha256Utf8("captured native callee signature").value();
                    fields.put("targets", List.of(target));
                    fields.put("caller", ContentDigest.sha256Utf8("captured native caller signature").value());
                    fields.put("symbols", List.of(Map.of("id", target, "signature", "func work()", "name", "work",
                            "kind", "FUNCTION", "origin", "PROJECT")));
                }
                if (category.equals("A04")) {
                    fields.put("targets", List.of(ContentDigest.sha256Utf8("native type").value()));
                    fields.put("symbols", List.of(Map.of("name", "incomplete optional symbol")));
                    fields.put("caller", "invalid optional caller");
                }
                facts.add(new SemanticTables.Row(SemanticTables.Kind.OBSERVATION, category, prototype.scope(), fields));
            }
            var request = new LanguageSemanticRequest(context, inventory.inventory(), prototype.root(),
                    prototype.module(), prototype.sourceSet(), prototype.variant(), prototype.language(),
                    prototype.dialect(), documents,
                    tables.write(SemanticTables.Kind.CENSUS, questions.iterator(), () -> false), resolution,
                    prototype.provider(), prototype.tool(), policy, prototype.workPolicy());
            var observations = tables.write(SemanticTables.Kind.OBSERVATION, facts.iterator(), () -> false);
            var coordinator = new SemanticContextCoordinator(content, tables);
            var plan = coordinator.plan(context, inventory,
                    List.of(new SemanticContextCoordinator.Selection("native", request)).iterator(), policy,
                    () -> false);
            var root = coordinator.run(plan, r -> Optional.of((input, cancel) -> observations), r -> Map.of(), Map.of(),
                    Set.of(), () -> policy, c -> {
                    }, () -> false);
            new SemanticPublicationStore(directory.resolve("native/publications"), content, tables).commit(plan, root,
                    Optional.empty(), () -> policy, () -> false);
            var loaded = PolyglotScan.load(directory.resolve("native"), plan.identity(), policy, Optional.empty(),
                    () -> false);
            var result = new PolyglotScan().run("revision", intake, readiness, context, Optional.of(loaded),
                    directory.resolve("work"), () -> false);
            assertEquals(1, result.nativeContexts());
            assertEquals(1, result.nativeDocuments());
            assertEquals(12, result.nativeObservationRows());
            assertEquals(Map.of(), result.uncovered());
            assertEquals("PRODUCER_ASSERTION", result.summary().get("trust"));
            assertTrue(result.gaps().stream().anyMatch(g -> g.reasonCode().equals("NATIVE_PUBLICATION_PARTIAL")));
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var published = new PartitionedGraphStore(directory.resolve("pages")).build(input,
                    directory.resolve("snapshots"), () -> false,
                    store -> new PolyglotScan().project(result, store, () -> false));
            assertEquals(2, published.contexts().size());
            assertTrue(published.nodes() >= 12);
            var graph = FileGraphStore.readSnapshot(
                    directory.resolve("snapshots/" + published.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            var binding = graph.edges().stream().filter(e -> e.kind().equals("polyglot.asserted.calls")).findFirst()
                    .orElseThrow();
            assertEquals(KnowledgeGraph.TargetState.RESOLVED, binding.target().state());
            assertEquals(List.of(ContentDigest.sha256Utf8("captured native callee signature").value()),
                    binding.target().identities());
            assertTrue(graph.edges().stream().noneMatch(e -> e.kind().equals("polyglot.native.calls")));
            assertTrue(graph.evidence().stream()
                    .anyMatch(e -> e.family().equals("polyglot.native-binding")
                            && e.canonicalJson().contains("\"runtimeObserved\":false")
                            && e.canonicalJson().contains("PRODUCER_ASSERTION")));
            for (String reason : List.of("NATIVE_SYMBOL_METADATA_UNAVAILABLE", "NATIVE_CALLER_METADATA_UNAVAILABLE"))
                assertTrue(graph.evidence().stream().anyMatch(
                        e -> e.family().equals("evidence.gap") && e.canonicalJson().contains(reason)), reason);
            assertThrows(IOException.class, () -> PolyglotScan.load(directory.resolve("native"), plan.identity(),
                    ContentDigest.sha256Utf8("revoked"), Optional.empty(), () -> false));
            Files.writeString(source.resolve("main.go"), "package different\n");
            intake.local(source, "changed", new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()),
                    () -> false);
            var changed = intake.readiness("changed", ReadinessPlanner.Policy.comprehensive(), () -> false);
            assertThrows(IOException.class, () -> new PolyglotScan().run("changed", intake, changed, context,
                    Optional.of(loaded), directory.resolve("work"), () -> false));
        }
    }

    @Test
    void passiveIntraRepositoryLinkerConnectsPythonTypeScriptAndGoDeclarations() throws Exception {
        Path source = Files.createDirectory(directory.resolve("polyglot-links"));
        Files.createDirectories(source.resolve("python/app"));
        Files.writeString(source.resolve("python/app/models.py"),
                "class BaseOrder:\n    pass\n\ndef calculate_tax(amount):\n    return amount\n");
        Files.writeString(source.resolve("python/app/service.py"),
                "from app.models import BaseOrder, calculate_tax\nclass OrderService(BaseOrder):\n    def process(self, total):\n        return calculate_tax(total)\n");
        Files.createDirectories(source.resolve("web/src"));
        Files.writeString(source.resolve("web/src/pricing.ts"),
                "export class BaseWidget {}\nexport function formatCurrency(val: number) { return String(val); }\n");
        Files.writeString(source.resolve("web/src/CartView.tsx"),
                "import { BaseWidget, formatCurrency } from './pricing';\nexport class CartView extends BaseWidget {\n    render() { return formatCurrency(100); }\n}\n");
        Files.createDirectories(source.resolve("go/cart"));
        Files.writeString(source.resolve("go/cart/pricing.go"),
                "package cart\nfunc ComputeDiscount(v int) int { return v }\n");
        Files.writeString(source.resolve("go/cart/handler.go"),
                "package cart\nfunc HandleCheckout() int { return ComputeDiscount(42) }\n");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:polyglot-static-links");
        try (var intake = new RepositoryIntake(directory.resolve("links-intake"))) {
            intake.localComplete(source, "links",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("links", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("links", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("links-work"), () -> false);
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var pages = new PartitionedGraphStore(directory.resolve("links-pages"));
            var snapshots = directory.resolve("links-snapshots");
            var published = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertTrue(graph.edges().stream().filter(e -> e.kind().equals("syntax.imports-declaration")).count() >= 2);
            assertTrue(graph.edges().stream().filter(e -> e.kind().equals("syntax.calls-declaration")).count() >= 3);
            assertTrue(graph.edges().stream().filter(e -> e.kind().equals("syntax.inherits-declaration")).count() >= 2);
            assertTrue(graph.evidence().stream().filter(e -> e.family().equals("polyglot.static-symbol-link"))
                    .allMatch(e -> e.canonicalJson().contains("\"trust\":\"STATIC_SYNTAX_DERIVED\"")
                            && e.canonicalJson().contains("\"runtimeObserved\":false")));
        }
    }

    @Test
    void eventProducersAndConsumersLinkAndRelativeImportsDisambiguateDuplicateSymbols() throws Exception {
        Path source = Files.createDirectory(directory.resolve("event-and-import-source"));
        Files.createDirectories(source.resolve("web/a"));
        Files.createDirectories(source.resolve("web/b"));
        Files.writeString(source.resolve("web/a/helper.ts"), "export function compute() { return 1; }\n");
        Files.writeString(source.resolve("web/b/helper.ts"), "export function compute() { return 2; }\n");
        Files.writeString(source.resolve("web/a/consumer.ts"),
                "import { compute } from './helper';\nexport function run() { eventBus.publish('order.paid', compute()); }\n");
        Files.writeString(source.resolve("worker.py"), "def start():\n    eventBus.subscribe('order.paid', handle)\n");
        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:event-and-imports");
        try (var intake = new RepositoryIntake(directory.resolve("event-intake"))) {
            intake.localComplete(source, "events",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("events", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("events", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("event-work"), () -> false);
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var snapshots = directory.resolve("event-snapshots");
            var published = new PartitionedGraphStore(directory.resolve("event-pages")).build(input, snapshots,
                    () -> false, store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"), 64_000_000,
                    new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertEquals(1, graph.edges().stream().filter(e -> e.kind().equals("PUBLISHES_EVENT")).count());
            assertEquals(1,
                    graph.edges().stream().filter(e -> e.kind().equals("polyglot.event-flow.candidate")).count());
            assertTrue(graph.edges().stream()
                    .filter(e -> e.kind().equals("syntax.imports-declaration"))
                    .anyMatch(e -> e.target().state() == KnowledgeGraph.TargetState.RESOLVED
                            && e.target().identities().size() == 1));
        }
    }

    @Test
    void crossFileInternalWrappersPropagateMultiHopAndRejectGenericNameFalsePositives() throws Exception {
        Path source = Files.createDirectory(directory.resolve("wrapper-polyglot-source"));
        Files.createDirectories(source.resolve("web/sdk"));
        Files.createDirectories(source.resolve("web/services"));
        Files.createDirectories(source.resolve("web/pages"));
        Files.createDirectories(source.resolve("unrelated"));

        Files.writeString(source.resolve("backend.go"),
                "package main\nfunc register() { http.HandleFunc(\"/api/orders/:id\", handler) }\n");
        Files.writeString(source.resolve("web/sdk/httpClient.ts"),
                "const api = axios.create({ baseURL: '/api' });\nexport function internalGet(path: string) { return api.get(path); }\n");
        Files.writeString(source.resolve("web/services/orderApi.ts"),
                "import { internalGet } from '../sdk/httpClient';\nexport function fetchOrder(route: string) { return internalGet(route); }\n");
        Files.writeString(source.resolve("web/pages/checkout.ts"),
                "import { fetchOrder } from '../services/orderApi';\nexport function load() { return fetchOrder('/orders/42'); }\n");

        // Generic unrelated receiver calling .get('/orders/42') must NOT trigger
        // false-positive cross-file wrapper propagation.
        Files.writeString(source.resolve("unrelated/localStore.ts"),
                "export function get(k: string) { return cache.get(k); }\n");
        Files.writeString(source.resolve("unrelated/consumer.ts"),
                "export function readCache(store: any) { return store.get('/unrelated/item'); }\n");

        // Custom Python event bus wrapper + cross-language consumer
        Files.writeString(source.resolve("sdk_bus.py"),
                "bus = KafkaProducer()\ndef emit_domain_event(topic):\n    bus.send(topic, {})\n");
        Files.writeString(source.resolve("worker.py"),
                "from sdk_bus import emit_domain_event\ndef on_checkout():\n    emit_domain_event('order.dispatched')\n");
        Files.writeString(source.resolve("billing.ts"),
                "export function start() { eventBus.subscribe('order.dispatched', handler); }\n");

        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:wrapper-propagation");
        try (var intake = new RepositoryIntake(directory.resolve("wrapper-intake"))) {
            intake.localComplete(source, "wrappers",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("wrappers", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("wrappers", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("wrapper-work"), () -> false);
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var snapshots = directory.resolve("wrapper-snapshots");
            var published = new PartitionedGraphStore(directory.resolve("wrapper-pages")).build(input, snapshots,
                    () -> false, store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));

            assertEquals(1, graph.edges().stream().filter(e -> e.kind().equals("CALLS_SERVICE")).count(),
                    "2-hop custom HTTP SDK wrapper should join /api/orders/:id cleanly");
            assertEquals(1, graph.edges().stream().filter(e -> e.kind().equals("PUBLISHES_EVENT")).count(),
                    "Custom Python Kafka wrapper should join TS event consumer");
            assertTrue(graph.evidence().stream().anyMatch(e -> e.family().equals("polyglot.source-syntax")
                    && e.canonicalJson().contains("CROSS_FILE_WRAPPER_PROPAGATION")
                    && e.canonicalJson().contains("\"runtimeObserved\":false")));
            assertTrue(graph.evidence().stream().filter(e -> e.family().equals("polyglot.http-uri-match"))
                    .noneMatch(e -> e.canonicalJson().contains("/unrelated/item")));
            assertTrue(graph.evidence().stream()
                    .filter(e -> e.family().equals("polyglot.source-syntax")
                            && e.canonicalJson().contains("CROSS_FILE_WRAPPER_PROPAGATION"))
                    .allMatch(e -> e.canonicalJson().contains("\"span\":{")
                            && e.canonicalJson().contains("\"path\":\"")
                            && e.canonicalJson().contains("\"content\":{")),
                    "Propagated wrapper candidates must preserve span, path, and content handle");
        }
    }

    @Test
    void dualHttpAndEventWrapperKeepsBothSpecsAndCrossFileProtobufResolvesImportedMessages() throws Exception {
        Path source = Files.createDirectory(directory.resolve("dual-proto-source"));
        Files.createDirectories(source.resolve("web/sdk"));
        Files.createDirectories(source.resolve("web/pages"));
        Files.createDirectories(source.resolve("proto"));

        // Function wrapping BOTH HTTP and Event calls (different params) must retain both WrapperSpecs!
        Files.writeString(source.resolve("backend.go"),
                "package main\nfunc register() { http.HandleFunc(\"/api/dual/items\", handler) }\n");
        Files.writeString(source.resolve("web/sdk/dualClient.ts"),
                "const api = axios.create({ baseURL: '/api' });\n"
                        + "export function dispatchDual(path: string, topic: string) {\n"
                        + "  api.post(path, {});\n"
                        + "  eventBus.publish(topic, {});\n"
                        + "}\n");
        Files.writeString(source.resolve("web/pages/submit.ts"),
                "import { dispatchDual } from '../sdk/dualClient';\n"
                        + "export function submit() { dispatchDual('/dual/items', 'dual.submitted'); }\n");
        Files.writeString(source.resolve("worker.py"),
                "def start():\n    eventBus.subscribe('dual.submitted', handle)\n");

        // Cross-file Protobuf messages defined in common.proto referenced from orders.proto
        Files.writeString(source.resolve("proto/common.proto"),
                "syntax=\"proto3\"; package shared; message SharedReq { string id = 1; } message SharedReply {}\n");
        Files.writeString(source.resolve("proto/orders.proto"),
                "syntax=\"proto3\"; package svc; import \"common.proto\";\n"
                        + "import \"google/protobuf/descriptor.proto\";\n"
                        + "extend google.protobuf.MethodOptions { optional string audit_label = 51001; }\n"
                        + "service OrderSvc {\n"
                        + "  rpc Place(shared.SharedReq) returns (shared.SharedReply) { option (audit_label) = \"place\"; }\n"
                        + "  rpc External(.absent.UnknownMsg) returns (shared.SharedReply);\n"
                        + "}\n");

        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:dual-and-cross-proto");
        try (var intake = new RepositoryIntake(directory.resolve("dual-intake"))) {
            intake.localComplete(source, "dual",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("dual", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("dual", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("dual-work"), () -> false);
            assertFalse(result.syntax().failures().containsKey("protobuf:SYNTAX_ERROR"));
            assertTrue(result.gaps().stream().anyMatch(g -> g.reasonCode().equals("PROTOBUF_GENERATOR_REQUIRED")));
            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var snapshots = directory.resolve("dual-snapshots");
            var published = new PartitionedGraphStore(directory.resolve("dual-pages")).build(input, snapshots,
                    () -> false, store -> scan.project(result, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));

            assertEquals(1, graph.edges().stream().filter(e -> e.kind().equals("CALLS_SERVICE")).count(),
                    "Dual wrapper should propagate HTTP call");
            assertEquals(1, graph.edges().stream().filter(e -> e.kind().equals("PUBLISHES_EVENT")).count(),
                    "Dual wrapper should also propagate Event publish");

            var protoEdges = graph.edges().stream()
                    .filter(e -> e.kind().startsWith("protobuf.rpc-") && e.kind().endsWith(".candidate")).toList();
            assertEquals(4, protoEdges.size());
            assertEquals(3, protoEdges.stream()
                    .filter(e -> e.target().state() == KnowledgeGraph.TargetState.RESOLVED).count(),
                    "Cross-file shared.SharedReq and shared.SharedReply should resolve cleanly");
            assertEquals(1, protoEdges.stream()
                    .filter(e -> e.target().state() == KnowledgeGraph.TargetState.UNRESOLVED).count(),
                    "Only genuinely absent .absent.UnknownMsg should remain UNRESOLVED");
            assertEquals(1, graph.evidence().stream()
                    .filter(e -> e.family().equals("evidence.gap")
                            && e.canonicalJson().contains("PROTOBUF_SCHEMA_TYPE_UNRESOLVED"))
                    .count());
        }
    }

    @Test
    void declarativeInfraAndParallelPolyglotParsingRemainDeterministic() throws Exception {
        Path source = Files.createDirectory(directory.resolve("infra-parallel-source"));
        Files.writeString(source.resolve("Dockerfile"),
                "FROM eclipse-temurin:21-jre AS runtime\nEXPOSE 8080 8443/tcp\n");
        Files.writeString(source.resolve("docker-compose.yml"),
                "services:\n  api:\n    image: demo/api:1\n    ports:\n      - \"8080:8080\"\n    depends_on:\n      - db\n  db:\n    image: postgres:16\n");
        Files.writeString(source.resolve("openapi.yml"),
                "openapi: 3.0.3\npaths:\n  /orders/{id}:\n    get:\n      summary: Get order\n    post:\n      summary: Update order\n");
        Files.createDirectories(source.resolve("copy"));
        Files.writeString(source.resolve("copy/openapi.yml"),
                "openapi: 3.0.3\npaths:\n  /orders/{id}:\n    get:\n      summary: Get order\n    post:\n      summary: Update order\n");
        Files.writeString(source.resolve("billing-spec.json"),
                "{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"Billing\"},\"paths\":{\"/invoices\":{\"get\":{}}}}");
        Files.writeString(source.resolve("package.json"),
                "{\"name\":\"ordinary-pkg\",\"version\":\"1.0.0\"}");
        Files.writeString(source.resolve("schema.graphql"),
                "type Order { id: ID! }\ntype Query {\n  order(id: ID!): Order\n}\ntype Mutation {\n  createOrder(input: String!): Order\n}\n");
        for (int i = 0; i < 10; i++) {
            Files.writeString(source.resolve("mod" + i + ".ts"),
                    "export function fn" + i + "() { return fetch('/orders/" + i + "'); }\n");
        }

        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:infra-and-parallel");
        Path cacheRoot = Files.createDirectory(directory.resolve("infra-cache"));
        try (var intake = new RepositoryIntake(directory.resolve("infra-intake"))) {
            intake.localComplete(source, "infra",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("infra", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var cold = scan.run("infra", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("infra-work-1"), () -> false, digest -> null, false,
                    path -> false, Optional.of(cacheRoot));
            var warm = scan.run("infra", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("infra-work-2"), () -> false, digest -> null, false,
                    path -> false, Optional.of(cacheRoot));
            var uncached = scan.run("infra", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("infra-work-3"), () -> false, digest -> null, false,
                    path -> false, Optional.empty());

            assertEquals(uncached.syntax().records().identity(), cold.syntax().records().identity(),
                    "Identical OpenAPI files at different paths must produce identical digests across cached/uncached parallel runs");
            assertEquals(cold.syntax().records().identity(), warm.syntax().records().identity(),
                    "Parallel cold and warm cached syntax tables must be bit-for-bit deterministic");
            assertEquals(16L, cold.syntax().parsed(),
                    "10 TS + Dockerfile + docker-compose + 2 openapi.yml + billing-spec.json + schema.graphql (excluding package.json)");
            assertTrue(cold.syntax().cacheMisses() >= 15L);
            assertTrue(warm.syntax().cacheHits() >= 16L);
            assertEquals(2L, cold.syntax().categories().get("dockerfile:INFRA_PORT"));
            assertEquals(2L, cold.syntax().categories().get("docker-compose:DECLARATION"));
            assertEquals(1L, cold.syntax().categories().get("docker-compose:INFRA_DEPENDENCY"));
            assertEquals(5L, cold.syntax().categories().get("openapi:ROUTE_CANDIDATE"));
            assertEquals(2L, cold.syntax().categories().get("graphql:ROUTE_CANDIDATE"));
            assertEquals(3L, cold.syntax().categories().get("graphql:DECLARATION"));

            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), cold.gaps());
            var snapshots = directory.resolve("infra-snapshots");
            var published = new PartitionedGraphStore(directory.resolve("infra-pages")).build(input, snapshots,
                    () -> false, store -> scan.project(cold, store, () -> false));
            var graph = FileGraphStore.readSnapshot(
                    snapshots.resolve(published.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertTrue(graph.edges().stream().anyMatch(e -> e.kind().equals("CALLS_SERVICE")),
                    "TS fetch('/orders/0') should match OpenAPI /orders/{id} route candidate");
        }
    }

    @Test
    void extractsKubernetesGatewayPrometheusGrafanaSpringCloudMessagingAndGapsCleanly() throws Exception {
        Path source = Files.createDirectory(directory.resolve("cloud-native-source"));
        Files.createDirectories(source.resolve("api-gateway/src/main/resources"));
        Files.createDirectories(source.resolve("api-gateway/src/main/java/gw"));
        Files.createDirectories(source.resolve("vets-service/src/main/resources"));
        Files.createDirectories(source.resolve("vets-service/src/main/java/vets"));
        Files.createDirectories(source.resolve("vets-service/src/main/go"));
        Files.createDirectories(source.resolve("deploy"));
        Files.createDirectories(source.resolve("monitoring/grafana/provisioning/datasources"));
        Files.createDirectories(source.resolve("logging/pipeline"));

        // F3 + F4 + F5 Spring Cloud Gateway & Stream YAML
        Files.writeString(source.resolve("api-gateway/src/main/resources/application.yml"), """
                spring:
                  application:
                    name: api-gateway
                  cloud:
                    gateway:
                      routes:
                        - id: vets
                          uri: lb://vets-service
                          predicates:
                            - Path=/api/vet/**
                          filters:
                            - StripPrefix=2
                    stream:
                      bindings:
                        orders-out:
                          destination: vet.visits
                  rabbitmq:
                    host: rabbitmq
                eureka:
                  client:
                    serviceUrl:
                      defaultZone: http://registry:8761/eureka/
                """);
        Files.writeString(source.resolve("api-gateway/src/main/resources/web.js"),
                "export function loadVets() { return fetch('/api/vet/vets'); }\n");
        Files.writeString(source.resolve("api-gateway/src/main/java/gw/GatewayApp.java"), """
                package gw;
                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.cloud.netflix.zuul.EnableZuulProxy;
                import org.springframework.web.bind.annotation.GetMapping;
                @EnableZuulProxy
                @FeignClient(name = "vets-service", path = "/vets")
                interface VetsClient { @GetMapping("") String list(); }
                """);
        Files.writeString(source.resolve("vets-service/src/main/resources/application.properties"), """
                spring.application.name=vets-service
                spring.datasource.url=jdbc:postgresql://postgres:5432/vets
                spring.rabbitmq.host=rabbitmq
                spring.cloud.stream.bindings.visits-in.destination=vet.visits
                """);
        Files.writeString(source.resolve("vets-service/src/main/java/vets/VetsApp.java"), """
                package vets;
                import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
                import org.springframework.amqp.rabbit.annotation.RabbitListener;
                @EnableDiscoveryClient
                public class VetsApp {
                    @RabbitListener(queues = "vet.visits")
                    public void handle(String msg) {}
                }
                """);
        Files.writeString(source.resolve("vets-service/src/main/go/routes.go"),
                "package main\nfunc routes(r *mux.Router) { r.HandleFunc(\"/vets\", listVets).Methods(\"GET\") }\n");
        // F4 Kubernetes Deployment + Service (container-only redis-cache)
        Files.writeString(source.resolve("deploy/k8s.yaml"), """
                apiVersion: apps/v1
                kind: Deployment
                metadata:
                  name: vets-service
                spec:
                  template:
                    spec:
                      containers:
                        - name: server
                          image: demo/vets:1
                          env:
                            - name: REDIS_ADDR
                              value: redis-cart:6379
                ---
                apiVersion: apps/v1
                kind: Deployment
                metadata:
                  name: redis-cart
                spec:
                  template:
                    spec:
                      containers:
                        - name: redis
                          image: redis:alpine
                          ports:
                            - containerPort: 6379
                ---
                apiVersion: v1
                kind: Service
                metadata:
                  name: api-gateway
                spec:
                  type: LoadBalancer
                  ports:
                    - port: 8080
                """);
        // F4 Prometheus & Grafana YAML
        Files.writeString(source.resolve("monitoring/prometheus.yml"), """
                scrape_configs:
                  - job_name: vets
                    metrics_path: /actuator/prometheus
                    static_configs:
                      - targets: ['vets-service:8080']
                """);
        Files.writeString(source.resolve("monitoring/grafana/provisioning/datasources/datasources.yml"), """
                datasources:
                  - name: Prometheus
                    type: prometheus
                    url: http://prometheus:9090
                """);
        // Unsupported non-YAML log config DSL must produce explicit CapabilityGapRecord(UNSUPPORTED_CONFIG_DSL)
        Files.writeString(source.resolve("logging/pipeline/agent.conf"),
                "input { tcp { port => 5000 } }\noutput { elasticsearch { hosts => [\"elasticsearch:9200\"] } }\n");

        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:cloud-native-batch3");
        try (var intake = new RepositoryIntake(directory.resolve("cn-intake"))) {
            intake.localComplete(source, "cn", new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("cn", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var result = scan.run("cn", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("cn-work"), () -> false);
            assertTrue(result.gaps().stream().anyMatch(g -> g.reasonCode().equals("UNSUPPORTED_CONFIG_DSL")),
                    () -> "Unsupported .conf DSL must emit explicit gap: " + result.gaps());

            var input = new CanonicalGraphInput(new RepositoryInputs(snapshot, Map.of()), Optional.empty(),
                    Optional.empty(), List.of(), List.of(), result.gaps());
            var pages = new PartitionedGraphStore(directory.resolve("cn-pages"));
            var snapshots = directory.resolve("cn-snapshots");
            var publishedStrict = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, ServiceArchitectureProjection.ProjectionProfile.STRICT, () -> false));
            var graphStrict = FileGraphStore.readSnapshot(
                    snapshots.resolve(publishedStrict.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));

            assertTrue(graphStrict.nodes().stream().anyMatch(n -> n.kind().equals("INFRA_COMPONENT")));
            assertTrue(graphStrict.nodes().stream().noneMatch(n -> n.kind().equals("EXTERNAL_ACTOR")),
                    "STRICT profile must not emit EXTERNAL_ACTOR");
            assertTrue(graphStrict.edges().stream().anyMatch(e -> e.kind().equals("CALLS_SERVICE")));
            assertTrue(graphStrict.edges().stream().anyMatch(e -> e.kind().equals("EVENT_FLOW")));
            assertTrue(graphStrict.edges().stream().anyMatch(e -> e.kind().equals("PUBLISHES_TO")));
            assertTrue(graphStrict.edges().stream().anyMatch(e -> e.kind().equals("CONSUMES_FROM")));
            assertTrue(graphStrict.evidence().stream().anyMatch(e -> e.canonicalJson().contains("PROMETHEUS_SCRAPE")));
            assertTrue(graphStrict.evidence().stream().anyMatch(e -> e.canonicalJson().contains("GATEWAY_ROUTE")));
            assertTrue(graphStrict.evidence().stream().anyMatch(e -> e.canonicalJson().contains("rewrittenPath")));

            // DFD_EXPORT profile
            var publishedDfd = pages.build(input, snapshots, () -> false,
                    store -> scan.project(result, store, ServiceArchitectureProjection.ProjectionProfile.DFD_EXPORT, () -> false));
            var graphDfd = FileGraphStore.readSnapshot(
                    snapshots.resolve(publishedDfd.graph().value().substring(7) + ".graph.json"),
                    64_000_000, new GraphJson.StreamLimits(64_000_000, 128, 64_000_000));
            assertTrue(graphDfd.nodes().stream().anyMatch(n -> n.kind().equals("EXTERNAL_ACTOR")));
            assertTrue(graphDfd.evidence().stream().anyMatch(e -> e.canonicalJson().contains("DERIVED_DFD_POLICY")));
        }
    }

    @Test
    void testRootIsolationHelmGapProxyLogbackAndStarterFactsIntegrateCleanlyAndDeterministically() throws Exception {
        Path source = Files.createDirectory(directory.resolve("batch10-decl-source"));
        Files.createDirectories(source.resolve("orders/src/main/java/com/demo"));
        Files.createDirectories(source.resolve("orders/src/test/java/com/demo"));
        Files.createDirectories(source.resolve("orders/src/main/resources"));
        Files.createDirectories(source.resolve("orders/src/test/resources"));
        Files.createDirectories(source.resolve("charts/demo/templates"));
        Files.createDirectories(source.resolve("proxy"));
        Files.createDirectories(source.resolve("logging/pipeline"));

        Files.writeString(source.resolve("orders/pom.xml"), """
                <project>
                  <dependencies>
                    <dependency>
                      <groupId>org.springframework.cloud</groupId>
                      <artifactId>spring-cloud-starter-netflix-eureka-client</artifactId>
                    </dependency>
                    <dependency>
                      <groupId>org.springframework.boot</groupId>
                      <artifactId>spring-boot-starter-data-jpa</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """);
        Files.writeString(source.resolve("orders/src/main/java/com/demo/OrderApp.java"), """
                package com.demo;
                import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
                @EnableDiscoveryClient
                public class OrderApp {}
                """);
        // Test-root Java client & Spring config MUST be isolated from production passive topology facts
        Files.writeString(source.resolve("orders/src/test/java/com/demo/OrderIntegrationTest.java"), """
                package com.demo;
                import org.springframework.web.client.RestTemplate;
                public class OrderIntegrationTest {
                    RestTemplate rest = new RestTemplate();
                    void testCall() { rest.getForObject("http://billing-service/test-only", String.class); }
                }
                """);
        Files.writeString(source.resolve("orders/src/test/resources/application.yml"), """
                spring:
                  application:
                    name: test-only-order
                  datasource:
                    url: jdbc:postgresql://test-only-db:5432/test
                """);
        Files.writeString(source.resolve("orders/src/main/resources/logback-spring.xml"), """
                <configuration>
                  <appender name="LOGSTASH" class="net.logstash.logback.appender.LogstashTcpSocketAppender">
                    <destination>logstash:5000</destination>
                  </appender>
                </configuration>
                """);
        Files.writeString(source.resolve("proxy/httpd-vhosts.conf"),
                "ProxyPass /orders http://orders:8080/orders\n");
        Files.writeString(source.resolve("charts/demo/templates/deployment.yaml"), """
                apiVersion: apps/v1
                kind: Deployment
                metadata:
                  name: {{ .Release.Name }}-orders
                spec:
                  template:
                    spec:
                      containers:
                        - name: orders
                          image: demo/orders:1
                """);
        Files.writeString(source.resolve("logging/pipeline/custom.conf"),
                "input { stdin {} }\n");

        var repo = RepositoryIdentity.fromCanonicalCoordinate("urn:test:batch10-decl-scan");
        Path cacheRoot = Files.createDirectory(directory.resolve("batch10-cache"));
        try (var intake = new RepositoryIntake(directory.resolve("batch10-intake"))) {
            intake.localComplete(source, "b10",
                    new StreamingAcquisitionRequest(repo, Optional.empty(), false, List.of()), () -> false);
            var readiness = intake.readiness("b10", ReadinessPlanner.Policy.comprehensive(), () -> false);
            var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, List.of(), List.of());
            var scan = new PolyglotScan();
            var cold = scan.run("b10", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("b10-work-1"), () -> false, digest -> null, false,
                    path -> false, Optional.of(cacheRoot));
            var warm = scan.run("b10", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("b10-work-2"), () -> false, digest -> null, false,
                    path -> false, Optional.of(cacheRoot));
            var uncached = scan.run("b10", intake, readiness, EvidenceContext.forSnapshot(snapshot.identity()),
                    Optional.empty(), directory.resolve("b10-work-3"), () -> false, digest -> null, false,
                    path -> false, Optional.empty());

            assertEquals(uncached.syntax().records().identity(), cold.syntax().records().identity());
            assertEquals(cold.syntax().records().identity(), warm.syntax().records().identity());

            assertTrue(cold.gaps().stream().anyMatch(g -> g.reasonCode().equals("UNRENDERED_HELM_TEMPLATE")),
                    "Helm chart under /templates/ must emit UNRENDERED_HELM_TEMPLATE gap");
            assertTrue(cold.gaps().stream().anyMatch(g -> g.reasonCode().equals("UNSUPPORTED_CONFIG_DSL")),
                    "Non-standard .conf must continue emitting UNSUPPORTED_CONFIG_DSL");
            assertEquals(2L, cold.syntax().categories().get("build-descriptor:INFRA_DEPENDENCY_STARTER"));
            assertEquals(1L, cold.syntax().categories().get("config:INFRA_CONFIG_REF"));
            assertEquals(1L, cold.syntax().categories().get("config:GATEWAY_ROUTE"));

            // Verify zero test-source HTTP calls or test-source config identities leaked into syntax records
            try (var rows = cold.tables().open(cold.syntax().records(), () -> false)) {
                SemanticTables.Row r;
                while ((r = rows.next()) != null) {
                    String json = CanonicalJson.write(r.fields());
                    assertFalse(json.contains("test-only-db"), "src/test/resources config must not leak: " + json);
                    assertFalse(json.contains("/test-only"), "src/test/java HTTP client must not leak: " + json);
                    assertFalse(json.contains(".Release.Name"), "Helm template name must not leak as fact: " + json);
                }
            }
        }
    }
}
