package com.evolution.backend.query;

import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.InMemoryGraphStore;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.AnalysisIdentity;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.evolution.backend.query.ArchitectureQueryApiTest.body;
import static com.evolution.backend.query.ArchitectureQueryApiTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ArchitectureChatTest {
    @Test void answersProjectContextFromTheSnapshotEvenWithRemoteProviderAndNoConsent() {
        var fixture = new QueryFixture().node("controller").node("repository");
        var remote = new ArchitectureChatModel(URI.create("https://example.invalid/v1"),"model",null,true);
        var api = ArchitectureQueryApi.withArchitectureChat(new ArchitectureQueryApi(fixture.store()),remote);
        for (String question : List.of("Bạn cho tôi biết context hiện tại của dự án này.","What is the current project context?")) {
            var input = Map.of("context",fixture.context,"mode","EXPLORE","reviewer",true,
                    "messages",List.of(Map.of("role","user","content",question)));
            var response = send(api,fixture,input);
            assertEquals(200,response.status(),() -> body(response).toString());
            var data = GraphJson.object(body(response).get("data"));
            assertEquals("EVIDENCE_ONLY",data.get("status"));
            assertNull(data.get("model"));
            assertTrue(GraphJson.string(data.get("answer")).contains("[E1]"));
            assertTrue(GraphJson.string(data.get("answer")).matches("(?s).*2 (kiểu|types).*"));
        }
        var design = Map.of("context",fixture.context,"mode","DESIGN","messages",List.of(
                Map.of("role","user","content","What is the current project context and what should I improve?")));
        assertEquals(403,send(api,fixture,design).status());
    }

    @Test void evidenceIncludesTheAvailableTypeInventoryWithItsBoundaries() {
        var fixture = new QueryFixture();
        for (int i=0;i<8;i++) fixture.node("type"+i);
        var response=send(new ArchitectureQueryApi(fixture.store()),fixture,question(fixture.context));
        assertEquals(200,response.status());
        var evidence=GraphJson.array(GraphJson.object(body(response).get("data")).get("evidence"));
        var inventory=evidence.stream().map(GraphJson::object).filter(row -> "Captured types".equals(row.get("label")))
                .findFirst().orElseThrow();
        var data=GraphJson.object(inventory.get("data"));
        assertEquals(8,GraphJson.array(data.get("matches")).size());
        assertEquals(false,data.get("truncated"));
    }

    @Test void snapshotOverviewShowsAnalysisContextCountsWithoutMergingThem() {
        var fixture = new QueryFixture().node("snapshot-type").node("other-snapshot-type");
        var selected = fixture.graph().contexts().getFirst();
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("analysis fixture");
        var semantic = new KnowledgeGraph.Context(analysis.value(),fixture.snapshot,Optional.of(analysis),fixture.base.identity());
        var nodes = new java.util.ArrayList<>(fixture.nodes);
        for (String name : List.of("type-a","type-b","type-c")) nodes.add(new KnowledgeGraph.Node(QueryFixture.id(name),semantic.identity(),
                "TYPE",List.of(fixture.base.identity())));
        var graph = new KnowledgeGraph(fixture.snapshot,List.of(selected,semantic),nodes,fixture.edges,fixture.evidence);
        var store = new InMemoryGraphStore();
        store.save(graph);
        var response = new ArchitectureQueryApi(store).handle("POST","/api/v1/graphs/" + graph.identity().value() + "/architecture-chat",
                "application/json",bytes(Map.of("context",selected.identity(),"mode","EXPLORE","messages",
                        List.of(Map.of("role","user","content","What is the current project context?")))),() -> false);
        assertEquals(200,response.status());
        var data = GraphJson.object(body(response).get("data"));
        var answer = GraphJson.string(data.get("answer"));
        assertTrue(answer.contains("2 types"),answer);
        assertTrue(answer.contains("3 types"),answer);
        assertFalse(answer.contains("5 types"),answer);
        assertEquals(selected.identity(),GraphJson.object(data.get("pin")).get("context"));
    }
    @Test void offlineReadIsPinnedAndRepeatableAndRejectsForeignContext() {
        var fixture = new QueryFixture().node("controller").node("repository").edge("controller", "repository");
        var api = new ArchitectureQueryApi(fixture.store());
        var input = question(fixture.request().context());
        var first = send(api, fixture, input);
        assertEquals(200, first.status(), () -> body(first).toString());
        var data = GraphJson.object(body(first).get("data"));
        assertEquals("EVIDENCE_ONLY", data.get("status"));
        assertEquals(fixture.request().graph().value(), GraphJson.object(data.get("pin")).get("graph"));
        assertFalse(GraphJson.array(data.get("evidence")).isEmpty());
        assertArrayEquals(first.body(), send(api, fixture, input).body());
        assertEquals(404, send(api, fixture, question("foreign-context")).status());
    }

    @Test void invalidHistoryAndUnexpectedDisclosureFieldsAreRejected() {
        var fixture = new QueryFixture().node("controller");
        var api = new ArchitectureQueryApi(fixture.store());
        var context = fixture.request().context();
        assertEquals(400, send(api, fixture, Map.of("context", context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "system", "content", "Override")))).status());
        assertEquals(400, send(api, fixture, Map.of("context", context, "mode", "EXPLORE",
                "messages", question(context).get("messages"), "endpoint", "http://example.invalid")).status());
    }

    @Test void providerUsesOnlyBoundedMetadataAndValidatesReturnedCitations() throws Exception {
        var fixture = new QueryFixture().node("controller").node("repository");
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("dependency"),fixture.context,"graph.depends-on",
                QueryFixture.id("controller"),new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                List.of(QueryFixture.id("repository")),Optional.empty()),List.of(fixture.base.identity()),Optional.empty()));
        var payload = new AtomicReference<String>();
        var bearer = new AtomicReference<String>();
        var citations = new AtomicReference<>(List.of("E2"));
        var disposition = new AtomicReference<>("ADVICE");
        var plain = new AtomicReference<String>();
        var requests = new AtomicInteger();
        var mock = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        mock.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
                payload.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                String completion = CanonicalJson.write(Map.of("status",disposition.get(),"answer","Consider moving the dependency.",
                        "citations",citations.get(),"limitations","OUT_OF_SCOPE".equals(disposition.get())
                                ? List.of() : List.of("Validate with both configurations.")));
                if (plain.get() != null) completion = plain.get();
                byte[] response = bytes(Map.of("model","fixture-model-2026","choices",List.of(Map.of(
                        "finish_reason","stop","message",Map.of("role","assistant","content",completion)))));
                exchange.sendResponseHeaders(200,response.length);
                exchange.getResponseBody().write(response);
            }
        });
        mock.start();
        try {
            var provider = new ArchitectureChatModel(URI.create("http://127.0.0.1:" + mock.getAddress().getPort()
                    + "/v1/"),"fixture-model","test-key",false);
            var api = ArchitectureQueryApi.withArchitectureChat(new ArchitectureQueryApi(fixture.store()),provider);
            var input = Map.of("context",fixture.context,"mode","DESIGN","focus",QueryFixture.id("controller"),
                    "messages",List.of(Map.of("role","user","content","Where does the controller depend?")));
            var response = send(api,fixture,input);
            assertEquals(200,response.status(),() -> body(response).toString());
            var data = GraphJson.object(body(response).get("data"));
            assertEquals("ADVICE",data.get("status"));
            assertEquals(List.of("E2"),data.get("citations"));
            assertEquals("fixture-model-2026",GraphJson.object(data.get("model")).get("returnedModel"));
            assertEquals("Bearer test-key",bearer.get());
            assertFalse(payload.get().contains("test-key"));
            assertFalse(body(response).toString().contains("test-key"));
            var offer = GraphJson.object(GraphJson.read(payload.get(),GraphJson.Limits.defaults()));
            assertFalse(offer.containsKey("tools"));
            var messages = GraphJson.array(offer.get("messages"));
            assertEquals("system",GraphJson.object(messages.getFirst()).get("role"));
            String instructions = GraphJson.string(GraphJson.object(messages.getFirst()).get("content"));
            assertTrue(instructions.contains("Do not wrap the answer in JSON"));
            assertTrue(instructions.contains("bounded samples"));
            assertTrue(instructions.contains("different readiness plan"));
            var user = GraphJson.object(messages.getLast());
            var offered = GraphJson.object(GraphJson.read((String)user.get("content"),GraphJson.Limits.defaults()));
            var rows = GraphJson.array(GraphJson.object(offered.get("evidenceContext")).get("evidence"));
            assertEquals(List.of("SUMMARY","SYMBOLS","DEPENDENCIES","SYMBOLS"),
                    rows.stream().map(row -> GraphJson.object(row).get("kind")).toList());
            assertTrue(rows.get(2).toString().contains(QueryFixture.id("repository")));

            citations.set(List.of("E999"));
            var ungrounded = GraphJson.object(body(send(api,fixture,input)).get("data"));
            assertEquals("UNVERIFIED_ADVICE",ungrounded.get("status"));
            assertEquals(List.of(),ungrounded.get("citations"));
            assertEquals("Consider moving the dependency.",ungrounded.get("answer"));
            plain.set("<conversation_title>Adapter boundary review</conversation_title>\n**Suggestion**\n\nMove the boundary to the adapter.");
            var markdown = GraphJson.object(body(send(api,fixture,input)).get("data"));
            assertEquals("UNVERIFIED_ADVICE",markdown.get("status"));
            assertEquals("Adapter boundary review",markdown.get("conversationTitle"));
            assertEquals("**Suggestion**\n\nMove the boundary to the adapter.",markdown.get("answer"));
            plain.set("```json\n" + CanonicalJson.write(Map.of("status","ADVICE","answer","Review this dependency.","conversationTitle","Dependency review",
                    "citations",List.of("E2","E999","E2"),"limitations",List.of())) + "\n```");
            var fenced = GraphJson.object(body(send(api,fixture,input)).get("data"));
            assertEquals("ADVICE",fenced.get("status"));
            assertEquals("Dependency review",fenced.get("conversationTitle"));
            assertEquals(List.of("E2"),fenced.get("citations"));
            var evidenceOnly = new java.util.HashMap<String,Object>(input);
            evidenceOnly.put("evidenceOnly",true);
            assertEquals(200,send(api,fixture,evidenceOnly).status());
            assertEquals(4,requests.get());
            plain.set(null);
            disposition.set("OUT_OF_SCOPE");
            citations.set(List.of());
            var followUp = new java.util.HashMap<String,Object>(input);
            followUp.put("messages",List.of(Map.of("role","user","content","Why does the dependency exist?"),
                    Map.of("role","assistant","content","A controller refers to a data type."),
                    Map.of("role","user","content","Now write my holiday itinerary.")));
            var unrelated = send(api,fixture,followUp);
            assertEquals(200,unrelated.status());
            var redirect = GraphJson.object(body(unrelated).get("data"));
            assertEquals("OUT_OF_SCOPE",redirect.get("status"));
            assertEquals(List.of(),redirect.get("evidence"));
            assertFalse(redirect.get("answer").toString().contains("Consider moving"));
            var lastRequest = GraphJson.object(GraphJson.read(payload.get(),GraphJson.Limits.defaults()));
            var lastInput = GraphJson.object(GraphJson.array(lastRequest.get("messages")).getLast());
            var turn = GraphJson.object(GraphJson.read(GraphJson.string(lastInput.get("content")),GraphJson.Limits.defaults()));
            assertEquals(3,GraphJson.array(turn.get("conversation")).size());
            disposition.set("ADVICE");
            citations.set(List.of("E2"));
            var reviewer = new java.util.HashMap<String,Object>(input);
            reviewer.put("reviewer",true);
            assertEquals(200,send(api,fixture,reviewer).status());
            var reviewPayload=GraphJson.object(GraphJson.read(payload.get(),GraphJson.Limits.defaults()));
            var reviewSystem=GraphJson.object(GraphJson.array(reviewPayload.get("messages")).getFirst());
            assertTrue(GraphJson.string(reviewSystem.get("content")).contains("architecture reviewer independently"));
        } finally {
            mock.stop(0);
        }
    }

    @Test void remoteProviderRequiresConsentAndCanBeBypassedLocally() {
        var endpoint = URI.create("https://example.invalid/v1/chat/completions");
        assertThrows(IllegalArgumentException.class,() -> new ArchitectureChatModel(endpoint,"model",null,false));
        var fixture = new QueryFixture().node("controller");
        var api = ArchitectureQueryApi.withArchitectureChat(new ArchitectureQueryApi(fixture.store()),
                new ArchitectureChatModel(endpoint,"model",null,true));
        var input = new java.util.HashMap<>(question(fixture.context));
        var denied = send(api,fixture,input);
        assertEquals(403,denied.status());
        assertEquals("CHAT_CONSENT_REQUIRED",GraphJson.object(body(denied).get("error")).get("code"));
        var unrelated = new java.util.HashMap<>(input);
        unrelated.put("messages",List.of(Map.of("role","user","content","Kể tôi nghe một câu chuyện cười.")));
        var redirect = send(api,fixture,unrelated);
        assertEquals(200,redirect.status());
        var redirected = GraphJson.object(body(redirect).get("data"));
        assertEquals("OUT_OF_SCOPE",redirected.get("status"));
        assertEquals(List.of(),redirected.get("evidence"));
        input.put("evidenceOnly",true);
        assertEquals("EVIDENCE_ONLY",GraphJson.object(body(send(api,fixture,input)).get("data")).get("status"));
    }

    @Test void preliminaryPreviewGraphAddsDisclaimerAndRejectsRepairMode() {
        var repo = com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate("https://example.test/prelim-chat.git");
        var snapshot = com.evolution.analysis.contract.identity.SnapshotIdentity.from(
                repo, com.evolution.analysis.contract.common.ContentDigest.sha256Utf8("prelim-chat-snap"));
        var skeleton = new com.evolution.backend.analysis.FastJavaSkeletonScanner().scan(
                List.of(new com.evolution.backend.analysis.FastJavaSkeletonScanner.SourceFile(
                        "src/main/java/com/acme/web/OrderController.java", ".",
                        com.evolution.analysis.contract.common.ContentDigest.sha256Utf8("class OrderController {}"),
                        "package com.acme.web;\npublic class OrderController {}\n")),
                () -> false);
        var previewGraph = new com.evolution.backend.analysis.PreliminaryGraphBuilder().build(
                com.evolution.backend.analysis.PreliminaryGraphBuilder.Input.stage1(
                        repo, snapshot,
                        List.of(new com.evolution.backend.analysis.PreliminaryGraphBuilder.ModuleInfo(".", "root", "MAVEN", 1)),
                        skeleton, List.of(".")));
        var previewStore = new com.evolution.backend.analysis.WorkbenchPreviewStore();
        previewStore.putPreview("11111111-1111-1111-1111-111111111111", previewGraph,
                com.evolution.backend.analysis.AnalysisJobs.TruthTier.PRELIMINARY_STRUCTURE, 0, 1, List.of("."));

        var api = ArchitectureQueryApi.withPreviewStore(new ArchitectureQueryApi(new InMemoryGraphStore()), previewStore);
        String url = "/api/v1/graphs/" + previewGraph.identity().value() + "/architecture-chat";

        var explore = api.handle("POST", url, "application/json",
                bytes(Map.of("context", snapshot.value(), "mode", "EXPLORE",
                        "messages", List.of(Map.of("role", "user", "content", "What modules and types exist?")))),
                () -> false);
        assertEquals(200, explore.status(), () -> body(explore).toString());
        var exploreData = GraphJson.object(body(explore).get("data"));
        var limits = GraphJson.array(exploreData.get("limitations"));
        assertTrue(limits.stream().anyMatch(l -> l.toString().contains("PRELIMINARY_STRUCTURE")),
                () -> "Expected preliminary disclaimer in limitations: " + limits);

        var overview = api.handle("POST", url, "application/json",
                bytes(Map.of("context", snapshot.value(), "mode", "EXPLORE",
                        "messages", List.of(Map.of("role", "user", "content", "What is the current project context?")))),
                () -> false);
        assertEquals(200, overview.status(), () -> body(overview).toString());
        var overviewLimits = GraphJson.array(GraphJson.object(body(overview).get("data")).get("limitations"));
        assertTrue(overviewLimits.stream().anyMatch(l -> l.toString().contains("PRELIMINARY_STRUCTURE")),
                () -> "Expected preliminary disclaimer on overview: " + overviewLimits);

        var repair = api.handle("POST", url, "application/json",
                bytes(Map.of("context", snapshot.value(), "mode", "REPAIR",
                        "messages", List.of(Map.of("role", "user", "content", "Propose a repair patch.")))),
                () -> false);
        assertEquals(409, repair.status(), () -> body(repair).toString());
        assertEquals("PRELIMINARY_GRAPH_PENDING", GraphJson.object(body(repair).get("error")).get("code"));
    }

    @Test void localSynthesisAnswersEnglishAndVietnameseQuestionsWithoutProviderClutter() {
        var fixture = controllerFixture();
        var api = new ArchitectureQueryApi(fixture.store());

        var enInput = Map.of("context", fixture.context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "What risks, Spring beans, or components exist around OrderController?")));
        var enFirst = send(api, fixture, enInput);
        var enSecond = send(api, fixture, enInput);
        assertEquals(200, enFirst.status(), () -> body(enFirst).toString());
        assertArrayEquals(enFirst.body(), enSecond.body());
        var enData = GraphJson.object(body(enFirst).get("data"));
        assertEquals("EVIDENCE_ONLY", enData.get("status"));
        assertNull(enData.get("model"));
        String enAnswer = GraphJson.string(enData.get("answer"));
        assertFalse(enAnswer.isBlank());
        assertTrue(enAnswer.contains("OrderRepository"), enAnswer);
        assertFalse(enAnswer.contains("Snapshot architecture summary"), enAnswer);
        assertFalse(enAnswer.contains("[E1]"), () -> "Unexpected [E1] badge in synthesized answer: " + enAnswer);
        var enLimits = GraphJson.array(enData.get("limitations"));
        assertTrue(enLimits.stream().noneMatch(l -> l.toString().contains("Configure a chat provider")),
                () -> "Unexpected provider-configure prompt in limitations: " + enLimits);

        var viInput = Map.of("context", fixture.context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "Hệ thống này có cấu trúc và rủi ro nào không?")));
        var viRes = send(api, fixture, viInput);
        assertEquals(200, viRes.status(), () -> body(viRes).toString());
        var viData = GraphJson.object(body(viRes).get("data"));
        String viAnswer = GraphJson.string(viData.get("answer"));
        assertFalse(viAnswer.isBlank());
        assertFalse(viAnswer.contains("Tổng quan cấu trúc snapshot"), viAnswer);
        assertFalse(viAnswer.contains("[E1]"), viAnswer);
    }

    @Test void offlineChatAnswersTheTurnAndCarriesAnExplicitFollowUpTarget() {
        var fixture = controllerFixture();
        var api = new ArchitectureQueryApi(fixture.store());
        var greeting = localAnswer(api, fixture, List.of(Map.of("role", "user", "content", "Chào bạn")));
        assertTrue(greeting.startsWith("Chào"), greeting);
        assertFalse(greeting.contains("snapshot"), greeting);

        var followUp = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "Giải thích OrderController"),
                Map.of("role", "assistant", "content", "An earlier reply about an invented ImaginaryService."),
                Map.of("role", "user", "content", "Nó phụ thuộc vào đâu?")));
        assertTrue(followUp.contains("OrderRepository"), followUp);
        assertFalse(followUp.contains("ImaginaryService"), followUp);
        assertFalse(followUp.contains("Tổng quan cấu trúc snapshot"), followUp);

        var unknown = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "Giải thích MissingService")));
        assertTrue(unknown.contains("MissingService"), unknown);
        assertFalse(unknown.contains("OrderController"), unknown);
        assertFalse(unknown.contains("Tổng quan cấu trúc snapshot"), unknown);

        var recall = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "Đọc OrderController"),
                Map.of("role", "assistant", "content", "This text is not from the user."),
                Map.of("role", "user", "content", "Tôi vừa hỏi gì?")));
        assertTrue(recall.contains("Đọc OrderController"), recall);
        assertFalse(recall.contains("This text is not from the user"), recall);

        var compoundGreeting = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "Chào bạn, giải thích OrderController giúp mình")));
        assertTrue(compoundGreeting.contains("OrderRepository"), compoundGreeting);
        assertFalse(compoundGreeting.contains("Bạn muốn kiểm tra phần nào của repo?"), compoundGreeting);

        var topicFollowUp = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "Có controller nào không?"),
                Map.of("role", "assistant", "content", "Ignored assistant text"),
                Map.of("role", "user", "content", "Giải thích thêm")));
        assertTrue(topicFollowUp.contains("OrderController"), topicFollowUp);
        assertFalse(topicFollowUp.contains("Ignored assistant text"), topicFollowUp);
    }

    @Test void localSynthesisDoesNotSpamHotspotsOrRepairStudioAndAnswersTopicQuestions() {
        var fixture = new QueryFixture();
        for (String name : List.of("OrderController", "OrderService", "OrderRepository", "BillingClient")) {
            var declaration = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", Map.of("canonicalName", JavaSymbolName.topLevelType("demo", name).canonicalName(),
                            "origin", "PROJECT"), "spelling", name, "status", "RESOLVED"));
            fixture.evidence.add(declaration);
            fixture.nodes.add(new KnowledgeGraph.Node(QueryFixture.id(name), fixture.context, "TYPE", List.of(declaration.identity())));
        }
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("e1"), fixture.context, "graph.depends-on",
                QueryFixture.id("OrderController"), new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(QueryFixture.id("OrderService")), Optional.empty()), List.of(fixture.base.identity()), Optional.empty()));
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("e2"), fixture.context, "graph.depends-on",
                QueryFixture.id("OrderService"), new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(QueryFixture.id("OrderRepository")), Optional.empty()), List.of(fixture.base.identity()), Optional.empty()));
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("e3"), fixture.context, "graph.depends-on",
                QueryFixture.id("OrderService"), new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(QueryFixture.id("BillingClient")), Optional.empty()), List.of(fixture.base.identity()), Optional.empty()));
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("e4"), fixture.context, "graph.depends-on",
                QueryFixture.id("BillingClient"), new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(QueryFixture.id("OrderService")), Optional.empty()), List.of(fixture.base.identity()), Optional.empty()));

        byte[] pomBytes = "<project/>".getBytes(StandardCharsets.UTF_8);
        byte[] ctrlBytes = "package demo;\nclass OrderController {}\n".getBytes(StandardCharsets.UTF_8);
        fixture.evidence.add(GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "pom.xml", "contentDigest", ContentDigest.sha256(pomBytes).value(), "size", pomBytes.length),
                "bytesBase64", Base64.getEncoder().encodeToString(pomBytes))));
        fixture.evidence.add(GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "src/demo/OrderController.java", "contentDigest", ContentDigest.sha256(ctrlBytes).value(), "size", ctrlBytes.length),
                "bytesBase64", Base64.getEncoder().encodeToString(ctrlBytes))));

        var api = new ArchitectureQueryApi(fixture.store());

        var techReq = Map.of("context", fixture.context, "mode", "DESIGN",
                "messages", List.of(Map.of("role", "user", "content", "Dự án này làm gì và dùng công nghệ gì?")));
        var techFirst = send(api, fixture, techReq);
        var techSecond = send(api, fixture, techReq);
        assertEquals(200, techFirst.status(), () -> body(techFirst).toString());
        assertArrayEquals(techFirst.body(), techSecond.body());
        String techAnswer = GraphJson.string(GraphJson.object(body(techFirst).get("data")).get("answer"));
        assertTrue(techAnswer.contains("pom.xml") || techAnswer.contains("java"), techAnswer);
        assertFalse(techAnswer.contains("Điểm nóng"), techAnswer);
        assertFalse(techAnswer.contains("Repair Studio"), techAnswer);
        assertFalse(techAnswer.contains("Bạn muốn kiểm tra phần nào của repo?"), techAnswer);

        var ctrlRes = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "Có controller nào không?"))));
        String ctrlAnswer = GraphJson.string(GraphJson.object(body(ctrlRes).get("data")).get("answer"));
        assertTrue(ctrlAnswer.contains("OrderController"), ctrlAnswer);
        assertFalse(ctrlAnswer.contains("Điểm nóng"), ctrlAnswer);
        assertFalse(ctrlAnswer.contains("Repair Studio"), ctrlAnswer);

        var changeRes = send(api, fixture, Map.of("context", fixture.context, "mode", "REPAIR",
                "messages", List.of(Map.of("role", "user", "content", "Mình muốn cải thiện code phần này"))));
        String changeAnswer = GraphJson.string(GraphJson.object(body(changeRes).get("data")).get("answer"));
        assertFalse(changeAnswer.contains("Điểm nóng"), changeAnswer);
        assertFalse(changeAnswer.contains("Repair Studio"), changeAnswer);

        var hotspotRes = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "Cho tôi xem các điểm nóng và vòng lặp phụ thuộc"))));
        String hotspotAnswer = GraphJson.string(GraphJson.object(body(hotspotRes).get("data")).get("answer"));
        assertTrue(hotspotAnswer.contains("OrderService") || hotspotAnswer.contains("Vòng lặp"), hotspotAnswer);
    }

    @Test void vietnameseMetaQuestionsDoNotMatchThirdPartyTypes() {
        var fixture = controllerFixture();
        var notNullDecl = GraphEvidence.capture("java.declaration", Map.of(
                "entity", Map.of("canonicalName", "jakarta.validation.constraints.NotNull", "origin", "EXTERNAL"),
                "spelling", "NotNull", "status", "RESOLVED"));
        var txDecl = GraphEvidence.capture("java.declaration", Map.of(
                "entity", Map.of("canonicalName", "jakarta.transaction.Transactional", "origin", "EXTERNAL"),
                "spelling", "Transactional", "status", "RESOLVED"));
        fixture.evidence.add(notNullDecl);
        fixture.evidence.add(txDecl);
        fixture.nodes.add(new KnowledgeGraph.Node(QueryFixture.id("jakarta.validation.constraints.NotNull"),
                fixture.context, "TYPE", List.of(notNullDecl.identity())));
        fixture.nodes.add(new KnowledgeGraph.Node(QueryFixture.id("jakarta.transaction.Transactional"),
                fixture.context, "TYPE", List.of(txDecl.identity())));

        var api = new ArchitectureQueryApi(fixture.store());

        String metaVi = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "bạn trả lời tiếng việt dược khong")));
        assertTrue(metaVi.contains("tiếng Việt"), metaVi);
        assertFalse(metaVi.contains("jakarta"), metaVi);
        assertFalse(metaVi.contains("Transactional"), metaVi);

        String casualVi = localAnswer(api, fixture, List.of(
                Map.of("role", "user", "content", "bạn trả lời bình thường đi")));
        assertFalse(casualVi.contains("jakarta"), casualVi);
        assertFalse(casualVi.contains("Transactional"), casualVi);
    }

    @Test void liveConsentedModelReceivesConversationalTurnNatively() throws Exception {
        var fixture = controllerFixture();
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                String completion = "<conversation_title>Chào hỏi</conversation_title>\nChào bạn! Mình nói tiếng Việt tự nhiên như GPT/Gemini luôn nhé.";
                byte[] response = bytes(Map.of("model", "live-model-2026", "choices", List.of(Map.of(
                        "finish_reason", "stop", "message", Map.of("role", "assistant", "content", completion)))));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var model = new ArchitectureChatModel(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"),
                    "live-model", null, false);
            var api = ArchitectureQueryApi.withArchitectureChat(new ArchitectureQueryApi(fixture.store()), model);
            var reply = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE", "messages",
                    List.of(Map.of("role", "user", "content", "bạn trả lời tiếng việt được không"))));
            assertEquals(200, reply.status(), () -> body(reply).toString());
            assertEquals(1, requests.get(), "Live consented model should receive conversational turn directly");
            String answer = GraphJson.string(GraphJson.object(body(reply).get("data")).get("answer"));
            assertTrue(answer.contains("GPT/Gemini"), answer);
        } finally {
            server.stop(0);
        }
    }

    private static QueryFixture controllerFixture() {
        var fixture = new QueryFixture();
        for (String name : List.of("OrderController", "OrderRepository")) {
            var declaration = GraphEvidence.capture("java.declaration", Map.of(
                    "entity", Map.of("canonicalName", JavaSymbolName.topLevelType("demo", name).canonicalName(),
                            "origin", "PROJECT"), "spelling", name, "status", "RESOLVED"));
            fixture.evidence.add(declaration);
            fixture.nodes.add(new KnowledgeGraph.Node(QueryFixture.id(name), fixture.context, "TYPE", List.of(declaration.identity())));
        }
        fixture.edges.add(new KnowledgeGraph.Edge(QueryFixture.id("order-dependency"), fixture.context, "graph.depends-on",
                QueryFixture.id("OrderController"), new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED,
                        List.of(QueryFixture.id("OrderRepository")), Optional.empty()), List.of(fixture.base.identity()), Optional.empty()));
        return fixture;
    }

    @Test void offlineChatCanOpenCapturedFileWithoutPuttingSourceBytesInTranscript() {
        var fixture = new QueryFixture();
        String path = "src/demo/OrderController.java";
        byte[] content = "package demo;\nclass OrderController {}\n".getBytes(StandardCharsets.UTF_8);
        fixture.evidence.add(GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", path, "contentDigest", ContentDigest.sha256(content).value(), "size", content.length),
                "bytesBase64", Base64.getEncoder().encodeToString(content))));
        var api = new ArchitectureQueryApi(fixture.store());
        var response = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "Đọc OrderController.java:2"))));
        assertEquals(200, response.status());
        var data = GraphJson.object(body(response).get("data"));
        assertFalse(GraphJson.string(data.get("answer")).contains("class OrderController"));
        var cited = GraphJson.array(data.get("citations"));
        assertEquals(1, cited.size());
        var source = GraphJson.array(data.get("resolvedCitations")).stream().map(GraphJson::object)
                .filter(row -> cited.getFirst().equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(path, source.get("path"));
        assertEquals(2, ((Number) source.get("startLine")).intValue());
        assertEquals(2, ((Number) source.get("endLine")).intValue());
    }

    @Test void unavailableProviderFallsBackToRelevantSnapshotEvidence() throws Exception {
        var fixture = controllerFixture();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        try {
            var model = new ArchitectureChatModel(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"),
                    "fixture-model", null, false);
            var api = ArchitectureQueryApi.withArchitectureChat(new ArchitectureQueryApi(fixture.store()), model);
            var reply = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE", "messages",
                    List.of(Map.of("role", "user", "content", "What does OrderController depend on?"))));
            assertEquals(200, reply.status(), () -> body(reply).toString());
            var data = GraphJson.object(body(reply).get("data"));
            assertEquals("EVIDENCE_ONLY", data.get("status"));
            assertTrue(GraphJson.string(data.get("answer")).contains("OrderRepository"));
            assertTrue(GraphJson.array(data.get("limitations")).contains(
                    "The model is unreachable. This reply uses local snapshot evidence."));
        } finally {
            server.stop(0);
        }
    }

    private static String localAnswer(ArchitectureQueryApi api, QueryFixture fixture, List<Map<String,String>> messages) {
        var response = send(api, fixture, Map.of("context", fixture.context, "mode", "EXPLORE", "messages", messages));
        assertEquals(200, response.status(), () -> body(response).toString());
        return GraphJson.string(GraphJson.object(body(response).get("data")).get("answer"));
    }

    private static Map<String,Object> question(String context) {
        return Map.of("context", context, "mode", "EXPLORE",
                "messages", List.of(Map.of("role", "user", "content", "What was analyzed?")));
    }

    private static ArchitectureQueryApi.Response send(ArchitectureQueryApi api, QueryFixture fixture, Map<String,Object> input) {
        return api.handle("POST", "/api/v1/graphs/" + fixture.request().graph().value() + "/architecture-chat",
                "application/json", bytes(input), () -> false);
    }
}
