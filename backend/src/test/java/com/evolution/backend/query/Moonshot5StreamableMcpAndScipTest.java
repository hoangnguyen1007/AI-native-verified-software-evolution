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
import com.evolution.analysis.execution.scip.ScipProtobufReader;
import com.evolution.analysis.execution.scip.ScipProtobufReader.Document;
import com.evolution.analysis.execution.scip.ScipProtobufReader.Metadata;
import com.evolution.analysis.execution.scip.ScipProtobufReader.Occurrence;
import com.evolution.analysis.execution.scip.ScipProtobufReader.Relationship;
import com.evolution.analysis.execution.scip.ScipProtobufReader.ScipIndex;
import com.evolution.analysis.execution.scip.ScipProtobufReader.SymbolInformation;
import com.evolution.analysis.execution.scip.ScipProtobufReader.ToolInfo;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.InMemoryGraphStore;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.backend.analysis.AnalysisJobs;
import com.evolution.backend.analysis.RepositoryConnections;
import com.evolution.backend.auth.AuthHttpApi;
import com.evolution.backend.auth.GitHubOAuthConfigStore;
import com.evolution.backend.auth.GitHubOAuthService;
import com.evolution.backend.auth.UserAccountStore;
import com.evolution.backend.auth.UserSessionStore;
import com.evolution.analysis.filesystem.GitHostPolicy;
import com.evolution.backend.github.GitHubRestClient;
import com.evolution.backend.github.GitHubTokenBroker;
import com.evolution.backend.github.GitHubWebhookHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Moonshot #5 Integration Tests:
 * <ul>
 *   <li>Streamable HTTP {@code POST|GET|DELETE /mcp} (MCP {@code 2025-11-25}) + Anti-DNS-Rebinding Origin guard + {@code Mcp-Session-Id} + Multi-user PAT &amp; CSRF</li>
 *   <li>Enhanced {@code GET /api/v1/mcp/setup} ({@code streamableHttpUrl}, {@code clients}, {@code toolCount=23}, {@code resourceCount=7})</li>
 *   <li>{@code POST /api/v1/graphs/{graph}/scip/ingest} (binary {@code index.scip} -> {@code COMPILER} upgrades, 0 canonical digest drift, SHA-256 verification, {@code api:write} PAT guard)</li>
 * </ul>
 */
class Moonshot5StreamableMcpAndScipTest {

    private record MultiUserFixture(
            ArchitectureHttpServer server,
            String root,
            String graphId,
            String contextId,
            UserSession cookieSessionBob,
            UserSession cookieSessionAlice,
            String bobMcpReadPat,
            String bobApiReadPat,
            String aliceApiWritePat,
            AutoCloseable resources) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            server.close();
            resources.close();
        }
    }

    private record UserSession(String cookie, String csrf) {}

    @Test
    void streamableHttpMcpFullLifecycleOriginGuardAndSessionTermination(@TempDir Path tempDir) throws Exception {
        var fx = buildSingleGraphWithJob(tempDir);
        var api = new ArchitectureQueryApi(fx.store(), fx.reports(), ApiLimits.defaults(), fx.jobs());
        try (var jobs = fx.jobs();
             var server = new ArchitectureHttpServer(api, 0)) {
            server.start();
            String root = server.uri().toString();
            var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

            // 1. POST /mcp initialize -> 200 + Mcp-Session-Id header + 2025-11-25 capabilities
            var initResp = postMcp(http, root, null, null, Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-11-25",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "moonshot5-test", "version", "1.0"))));
            assertEquals(200, initResp.statusCode(), initResp.body());
            String sessionId = initResp.headers().firstValue("Mcp-Session-Id").orElse("");
            assertFalse(sessionId.isBlank(), "initialize must emit Mcp-Session-Id header");
            var initJson = parseJson(initResp.body());
            var initResult = GraphJson.object(initJson.get("result"));
            assertEquals("2025-11-25", initResult.get("protocolVersion"));
            assertEquals("evo-workbench", GraphJson.object(initResult.get("serverInfo")).get("name"));
            assertTrue(GraphJson.object(initResult.get("capabilities")).containsKey("tools"));
            assertTrue(GraphJson.object(initResult.get("capabilities")).containsKey("resources"));

            // 2. notifications/initialized -> 202 Accepted (empty body)
            var notifResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0",
                    "method", "notifications/initialized"));
            assertEquals(202, notifResp.statusCode(), notifResp.body());
            assertTrue(notifResp.body().isEmpty());

            // 3. ping -> 200
            var pingResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 2, "method", "ping", "params", Map.of()));
            assertEquals(200, pingResp.statusCode());
            assertTrue(GraphJson.object(parseJson(pingResp.body()).get("result")).isEmpty());

            // 4. tools/list -> read-only tools including WP3.1 symbol_ego_graph & WP3.2 graph_compose_query
            var toolsResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 3, "method", "tools/list", "params", Map.of()));
            assertEquals(200, toolsResp.statusCode());
            var toolsList = GraphJson.array(GraphJson.object(parseJson(toolsResp.body()).get("result")).get("tools"));
            assertEquals(com.evolution.backend.query.mcp.McpToolDispatcher.TOOL_COUNT, toolsList.size());
            assertTrue(toolsList.stream().map(t -> GraphJson.string(GraphJson.object(t).get("name")))
                    .anyMatch("symbol_ego_graph"::equals), "tools/list must expose symbol_ego_graph");
            assertTrue(toolsList.stream().map(t -> GraphJson.string(GraphJson.object(t).get("name")))
                    .anyMatch("graph_compose_query"::equals), "tools/list must expose graph_compose_query");

            // 5. tools/call graph_get + vertical_trace + unlisted operation rejection (-32602)
            var callGraphGet = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 4, "method", "tools/call",
                    "params", Map.of("name", "graph_get", "arguments", Map.of("graph", fx.graphId()))));
            assertEquals(200, callGraphGet.statusCode());
            var graphGetRes = GraphJson.object(parseJson(callGraphGet.body()).get("result"));
            assertEquals(false, graphGetRes.get("isError"), () -> "graph_get failed: " + graphGetRes);
            assertTrue(graphGetRes.get("content").toString().contains(fx.graphId()));

            var callVerticalTrace = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 41, "method", "tools/call",
                    "params", Map.of("name", "vertical_trace",
                            "arguments", Map.of("graph", fx.graphId(), "seed", "OrderService"))));
            assertEquals(200, callVerticalTrace.statusCode());
            var vtRes = GraphJson.object(parseJson(callVerticalTrace.body()).get("result"));
            assertEquals(false, vtRes.get("isError"), () -> "vertical_trace failed: " + vtRes);
            String vtBody = GraphJson.string(GraphJson.object(GraphJson.array(vtRes.get("content")).getFirst()).get("text"));
            assertTrue(vtBody.contains("\"callPathFlamegraph\""), () -> "vertical_trace must expose callPathFlamegraph: " + vtBody);
            assertTrue(vtBody.contains("\"resilienceVerdict\""), () -> "vertical_trace must expose resilienceVerdict: " + vtBody);

            // 5b. tools/call symbol_ego_graph (k=1 FLATTENED_1HOP <=2500 tok + k=2 Table 4 SIGNATURE_COMPRESSED_2HOP guardrail)
            var callEgo1 = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 42, "method", "tools/call",
                    "params", Map.of("name", "symbol_ego_graph",
                            "arguments", Map.of("graph", fx.graphId(), "searchTerm", "OrderService", "hops", 1))));
            assertEquals(200, callEgo1.statusCode());
            var ego1Res = GraphJson.object(parseJson(callEgo1.body()).get("result"));
            assertEquals(false, ego1Res.get("isError"), () -> "symbol_ego_graph k=1 failed: " + ego1Res);
            var ego1Data = GraphJson.object(parseJson(GraphJson.string(GraphJson.object(
                    GraphJson.array(ego1Res.get("content")).getFirst()).get("text"))).get("data"));
            assertEquals("FLATTENED_1HOP", ego1Data.get("mode"));
            assertEquals(false, ego1Data.get("guardrailApplied"));
            assertTrue(((Number) ego1Data.get("estimatedTokens")).intValue() <= 2_500);

            var callEgo2 = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 43, "method", "tools/call",
                    "params", Map.of("name", "symbol_ego_graph",
                            "arguments", Map.of("graph", fx.graphId(), "searchTerm", "OrderService", "hops", 2))));
            assertEquals(200, callEgo2.statusCode());
            var ego2Res = GraphJson.object(parseJson(callEgo2.body()).get("result"));
            assertEquals(false, ego2Res.get("isError"), () -> "symbol_ego_graph k=2 failed: " + ego2Res);
            var ego2Data = GraphJson.object(parseJson(GraphJson.string(GraphJson.object(
                    GraphJson.array(ego2Res.get("content")).getFirst()).get("text"))).get("data"));
            assertEquals("SIGNATURE_COMPRESSED_2HOP", ego2Data.get("mode"));
            assertEquals(true, ego2Data.get("guardrailApplied"));

            var callRejected = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 5, "method", "tools/call",
                    "params", Map.of("name", "graph_query",
                            "arguments", Map.of("graph", fx.graphId(), "context", fx.contextId(), "operation", "delete"))));
            assertEquals(200, callRejected.statusCode());
            assertEquals(-32602, ((Number) GraphJson.object(parseJson(callRejected.body()).get("error")).get("code")).intValue());

            // 6. resources/list (7 including evo://schema) & resources/read (evo://score-v2 + evo://schema)
            var resListResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 6, "method", "resources/list", "params", Map.of()));
            assertEquals(200, resListResp.statusCode());
            var resources = GraphJson.array(GraphJson.object(parseJson(resListResp.body()).get("result")).get("resources"));
            assertEquals(com.evolution.backend.query.mcp.McpToolDispatcher.RESOURCE_COUNT, resources.size());
            assertTrue(resources.stream().map(r -> GraphJson.string(GraphJson.object(r).get("uri")))
                    .anyMatch("evo://schema"::equals), "resources/list must expose evo://schema");

            var resReadResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 7, "method", "resources/read",
                    "params", Map.of("uri", "evo://score-v2")));
            assertEquals(200, resReadResp.statusCode());
            var contents = GraphJson.array(GraphJson.object(parseJson(resReadResp.body()).get("result")).get("contents"));
            String scoreText = GraphJson.string(GraphJson.object(contents.getFirst()).get("text"));
            assertTrue(scoreText.contains("architecture.score-formula"), scoreText);

            var schemaReadResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 71, "method", "resources/read",
                    "params", Map.of("uri", "evo://schema")));
            assertEquals(200, schemaReadResp.statusCode());
            String schemaText = GraphJson.string(GraphJson.object(
                    GraphJson.array(GraphJson.object(parseJson(schemaReadResp.body()).get("result")).get("contents")).getFirst()).get("text"));
            assertTrue(schemaText.contains("evo-schema:v1"), schemaText);
            assertTrue(schemaText.contains("nodeKinds"), schemaText);
            assertTrue(schemaText.contains("edgeKinds"), schemaText);
            assertTrue(schemaText.contains("trustTiers"), schemaText);

            var graphSchemaReadResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 72, "method", "resources/read",
                    "params", Map.of("uri", "evo://graphs/" + fx.graphId() + "/schema")));
            assertEquals(200, graphSchemaReadResp.statusCode());
            String graphSchemaText = GraphJson.string(GraphJson.object(
                    GraphJson.array(GraphJson.object(parseJson(graphSchemaReadResp.body()).get("result")).get("contents")).getFirst()).get("text"));
            assertEquals(schemaText, graphSchemaText, "evo://graphs/{id}/schema must match evo://schema deterministically");

            // 6b. tools/call graph_compose_query valid execution & strict schema validation rejections
            var composeOkResp = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 73, "method", "tools/call",
                    "params", Map.of("name", "graph_compose_query", "arguments", Map.of(
                            "graph", fx.graphId(),
                            "matchNodes", List.of(
                                    Map.of("alias", "pkg", "kind", "PACKAGE"),
                                    Map.of("alias", "svc", "kind", "TYPE", "namePattern", "*Service")),
                            "matchEdges", List.of(
                                    Map.of("from", "pkg", "to", "svc", "edgeKinds", List.of("graph.contains"), "minHops", 1, "maxHops", 2)),
                            "filters", List.of(
                                    Map.of("alias", "svc", "field", "fqn", "op", "PREFIX", "value", "com.acme.")),
                            "returnFields", List.of("id", "fqn", "kind", "trustTier", "span", "pointerRef"),
                            "limit", 10))));
            assertEquals(200, composeOkResp.statusCode(), composeOkResp.body());
            var composeRes = GraphJson.object(parseJson(composeOkResp.body()).get("result"));
            assertEquals(false, composeRes.get("isError"), () -> "graph_compose_query failed: " + composeRes);
            String composeText = GraphJson.string(GraphJson.object(GraphJson.array(composeRes.get("content")).getFirst()).get("text"));
            assertTrue(composeText.contains("graph-compose-query:v1"), composeText);
            assertTrue(composeText.contains("com.acme.orders.OrderService"), composeText);
            assertTrue(composeText.contains("\"pointerRef\""), composeText);

            var composeBadHops = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 74, "method", "tools/call",
                    "params", Map.of("name", "graph_compose_query", "arguments", Map.of(
                            "graph", fx.graphId(),
                            "matchNodes", List.of(Map.of("alias", "a"), Map.of("alias", "b")),
                            "matchEdges", List.of(Map.of("from", "a", "to", "b", "minHops", 1, "maxHops", 5))))));
            assertEquals(200, composeBadHops.statusCode());
            var badHopsRes = GraphJson.object(parseJson(composeBadHops.body()).get("result"));
            assertEquals(true, badHopsRes.get("isError"));
            assertTrue(badHopsRes.get("content").toString().contains("INVALID_HOP_BOUNDS"), badHopsRes.toString());

            var composeBadRegex = postMcp(http, root, sessionId, null, Map.of(
                    "jsonrpc", "2.0", "id", 75, "method", "tools/call",
                    "params", Map.of("name", "graph_compose_query", "arguments", Map.of(
                            "graph", fx.graphId(),
                            "matchNodes", List.of(Map.of("alias", "a")),
                            "filters", List.of(Map.of("alias", "a", "field", "fqn", "op", "REGEX_BOUNDED", "value", "(a+)+"))))));
            assertEquals(200, composeBadRegex.statusCode());
            var badRegexRes = GraphJson.object(parseJson(composeBadRegex.body()).get("result"));
            assertEquals(true, badRegexRes.get("isError"));
            assertTrue(badRegexRes.get("content").toString().contains("UNSAFE_REGEX_PATTERN"), badRegexRes.toString());

            // 6c. Verify llm-redact:v2 pre-redaction on graph_compose_query preserves pointerRef while stripping secrets
            String syntheticSecret = String.join("", "gh", "p_", "A1B2C3D4E5F6G7H8I9J0K1L2M3N4O5P6Q7R8");
            String pointerSample = "src/main/java/com/acme/OrderService.java:14-48@a1b2c3d4e5f6";
            com.evolution.backend.query.mcp.McpToolDispatcher.ApiBackend secretStub = (m, p, body) ->
                    new com.evolution.backend.query.mcp.McpToolDispatcher.BackendResponse(200, CanonicalJson.write(Map.of(
                            "schema", "graph-compose-query:v1",
                            "matches", List.of(Map.of(
                                    "entityId", "entity:sha256:" + "a".repeat(64),
                                    "bindings", Map.of("n", Map.of(
                                            "fqn", "com.acme.Leak " + syntheticSecret,
                                            "pointerRef", pointerSample)))))));
            var redactedCall = com.evolution.backend.query.mcp.McpToolDispatcher.callTool(
                    Map.of("name", "graph_compose_query", "arguments", Map.of(
                            "graph", fx.graphId(),
                            "matchNodes", List.of(Map.of("alias", "n")))),
                    secretStub,
                    new java.util.concurrent.atomic.AtomicReference<>(fx.graphId()),
                    new java.util.concurrent.atomic.AtomicReference<>(fx.contextId()));
            assertEquals(false, redactedCall.get("isError"));
            String redactedText = GraphJson.string(GraphJson.object(GraphJson.array(redactedCall.get("content")).getFirst()).get("text"));
            assertFalse(redactedText.contains(syntheticSecret), "llm-redact:v2 must strip secrets from graph_compose_query output");
            assertTrue(redactedText.contains(pointerSample), "llm-redact:v2 must preserve pointerRef format: " + redactedText);

            // 7. GET /mcp with text/event-stream -> 200 SSE stream; non-SSE Accept -> 406; PUT /mcp -> 405 with Allow: GET, POST, DELETE
            var getMcp = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                    .header("Accept", "text/event-stream")
                    .header("Mcp-Session-Id", sessionId)
                    .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, getMcp.statusCode());
            assertTrue(getMcp.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
            getMcp.body().close();

            var getMcpJson = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                    .header("Accept", "application/json")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(406, getMcpJson.statusCode(), getMcpJson.body());

            var putMcp = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                    .PUT(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, putMcp.statusCode(), putMcp.body());
            assertEquals("GET, POST, DELETE", putMcp.headers().firstValue("Allow").orElse(""));

            // 8. Anti-DNS-Rebinding Origin Guard on /mcp
            assertEquals(200, postMcp(http, root, sessionId, "http://127.0.0.1:5173",
                    Map.of("jsonrpc", "2.0", "id", 8, "method", "ping")).statusCode());
            assertEquals(200, postMcp(http, root, sessionId, "http://localhost:3000",
                    Map.of("jsonrpc", "2.0", "id", 9, "method", "ping")).statusCode());
            assertEquals(200, postMcp(http, root, sessionId, "http://[::1]:4321",
                    Map.of("jsonrpc", "2.0", "id", 10, "method", "ping")).statusCode());

            for (String evilOrigin : List.of("https://evil.example", "http://evil.example:8080", "null", "https://127.0.0.1:8080")) {
                var blocked = postMcp(http, root, sessionId, evilOrigin,
                        Map.of("jsonrpc", "2.0", "id", 11, "method", "ping"));
                assertEquals(403, blocked.statusCode(), "Must reject Origin=" + evilOrigin + ": " + blocked.body());
                assertTrue(blocked.body().contains("FORBIDDEN_ORIGIN"), blocked.body());
            }

            // 9. DELETE /mcp terminates Mcp-Session-Id -> 200, subsequent use -> 404
            var delResp = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                    .header("Mcp-Session-Id", sessionId)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, delResp.statusCode(), delResp.body());
            assertEquals(true, parseJson(delResp.body()).get("terminated"));

            var afterDelete = postMcp(http, root, sessionId, null,
                    Map.of("jsonrpc", "2.0", "id", 12, "method", "ping"));
            assertEquals(404, afterDelete.statusCode(), afterDelete.body());
        }
    }

    @Test
    void multiUserMcpEnforcesAuthPatScopesCsrfAndEnhancedMcpSetup(@TempDir Path tempDir) throws Exception {
        try (var fx = startMultiUserServer(tempDir)) {
            var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

            // 1. Unauthenticated POST /mcp -> 401 AUTH_REQUIRED
            var unauth = postMcp(http, fx.root(), null, null,
                    Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of()));
            assertEquals(401, unauth.statusCode(), unauth.body());
            assertTrue(unauth.body().contains("AUTH_REQUIRED"));

            // 2. Cookie-authenticated POST /mcp without X-Evo-CSRF -> 403 CSRF_TOKEN_INVALID
            var noCsrf = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Cookie", fx.cookieSessionBob().cookie())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 2, "method", "ping"))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, noCsrf.statusCode(), noCsrf.body());
            assertTrue(noCsrf.body().contains("CSRF_TOKEN_INVALID"));

            // 3. Cookie-authenticated POST /mcp WITH X-Evo-CSRF -> 200
            var withCsrf = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Cookie", fx.cookieSessionBob().cookie())
                    .header("X-Evo-CSRF", fx.cookieSessionBob().csrf())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 3, "method", "initialize", "params", Map.of()))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, withCsrf.statusCode(), withCsrf.body());
            String bobCookieSession = withCsrf.headers().firstValue("Mcp-Session-Id").orElseThrow();

            // 4. Alice cannot DELETE Bob's Mcp-Session-Id (403 ACCESS_DENIED)
            var crossDel = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Cookie", fx.cookieSessionAlice().cookie())
                    .header("X-Evo-CSRF", fx.cookieSessionAlice().csrf())
                    .header("Mcp-Session-Id", bobCookieSession)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, crossDel.statusCode(), crossDel.body());

            // 5. Bearer PAT with mcp:read (NO CSRF header!) -> 200 across initialize, tools/list, tools/call, DELETE /mcp
            var patInit = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 4, "method", "initialize", "params", Map.of()))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patInit.statusCode(), patInit.body());
            String patSessionId = patInit.headers().firstValue("Mcp-Session-Id").orElseThrow();

            var patTools = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .header("Mcp-Session-Id", patSessionId)
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 5, "method", "tools/call",
                                    "params", Map.of("name", "graph_get", "arguments", Map.of("graph", fx.graphId()))))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patTools.statusCode(), patTools.body());
            assertEquals(false, GraphJson.object(parseJson(patTools.body()).get("result")).get("isError"));

            var patCompose = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .header("Mcp-Session-Id", patSessionId)
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 51, "method", "tools/call",
                                    "params", Map.of("name", "graph_compose_query",
                                            "arguments", Map.of("graph", fx.graphId(),
                                                    "matchNodes", List.of(Map.of("alias", "n", "kind", "TYPE")),
                                                    "limit", 10))))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patCompose.statusCode(), patCompose.body());
            assertEquals(false, GraphJson.object(parseJson(patCompose.body()).get("result")).get("isError"));

            var patSchema = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .header("Mcp-Session-Id", patSessionId)
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(
                            Map.of("jsonrpc", "2.0", "id", 52, "method", "resources/read",
                                    "params", Map.of("uri", "evo://graphs/" + fx.graphId() + "/schema")))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patSchema.statusCode(), patSchema.body());
            assertTrue(patSchema.body().contains("evo-schema:v1"), patSchema.body());
            assertTrue(patSchema.body().contains("nodeKinds"), patSchema.body());

            var patDel = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/mcp"))
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .header("Mcp-Session-Id", patSessionId)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patDel.statusCode(), patDel.body());

            // 6. Enhanced GET /api/v1/mcp/setup fields consumed by web/mcp-scip-hub.js
            var setupResp = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/api/v1/mcp/setup"))
                    .header("Authorization", "Bearer " + fx.bobMcpReadPat())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, setupResp.statusCode(), setupResp.body());
            var setupData = GraphJson.object(parseJson(setupResp.body()).get("data"));
            assertEquals(fx.root() + "/mcp", setupData.get("streamableHttpUrl"));
            assertEquals("2025-11-25", setupData.get("protocolVersion"));
            assertEquals(com.evolution.backend.query.mcp.McpToolDispatcher.TOOL_COUNT, ((Number) setupData.get("toolCount")).intValue());
            assertEquals(com.evolution.backend.query.mcp.McpToolDispatcher.RESOURCE_COUNT, ((Number) setupData.get("resourceCount")).intValue());
            assertEquals(true, setupData.get("patRequired"));
            assertTrue(setupData.containsKey("workbenchProxyConfig"));
            assertTrue(setupData.containsKey("directOfflineConfig"));

            var clients = GraphJson.object(setupData.get("clients"));
            assertEquals(Set.of("antigravity", "cursor", "claude", "vscode", "stdio", "offlineStore"), clients.keySet());
            assertTrue(clients.get("antigravity").toString().contains(fx.root() + "/mcp"));
            assertTrue(clients.get("cursor").toString().contains("Authorization"));
            assertTrue(clients.get("vscode").toString().contains("servers"));
        }
    }

    @Test
    void scipIngestEndpointVerifiesSha256UpgradesToCompilerEnforcesWritePatAndPreservesGraphDigest(@TempDir Path tempDir) throws Exception {
        byte[] scipBytes = buildSampleScipArchive();
        String validBase64 = Base64.getEncoder().encodeToString(scipBytes);
        ContentDigest expectedSha = ContentDigest.sha256(scipBytes);
        String wrongSha = ContentDigest.sha256Utf8("tampered").value();

        try (var fx = startMultiUserServer(tempDir)) {
            var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
            String ingestUrl = fx.root() + "/api/v1/graphs/" + fx.graphId() + "/scip/ingest";

            // 1. Unauthenticated -> 401 AUTH_REQUIRED
            var unauth = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of("scipBase64", validBase64))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauth.statusCode(), unauth.body());

            // 2. Read-only PATs (mcp:read & api:read) -> 403 INSUFFICIENT_TOKEN_SCOPE
            for (String roPat : List.of(fx.bobMcpReadPat(), fx.bobApiReadPat())) {
                var denied = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + roPat)
                        .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of("scipBase64", validBase64))))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, denied.statusCode(), denied.body());
                assertTrue(denied.body().contains("INSUFFICIENT_TOKEN_SCOPE"), denied.body());
            }

            // 3. Cookie without CSRF -> 403 CSRF_TOKEN_INVALID
            var noCsrf = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .header("Cookie", fx.cookieSessionAlice().cookie())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of("scipBase64", validBase64))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, noCsrf.statusCode(), noCsrf.body());

            // 4. Read canonical graph snapshot BEFORE SCIP ingest
            var graphBefore = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/api/v1/graphs/" + fx.graphId()))
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, graphBefore.statusCode());

            // 5. Valid binary index.scip with api:write PAT -> 200 COMPILER upgrades (accepts bare 64-hex expectedSha256 too!)
            var okResp = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                            "scipBase64", validBase64,
                            "expectedSha256", expectedSha.value().substring("sha256:".length()),
                            "sourceLabel", "ci-scip-polyglot"))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okResp.statusCode(), okResp.body());
            var data = GraphJson.object(parseJson(okResp.body()).get("data"));
            assertEquals(expectedSha.value(), data.get("artifactSha256"));
            assertEquals("scip-multi", data.get("toolName"));
            assertEquals("0.5.0", data.get("toolVersion"));
            assertEquals(2, ((Number) data.get("documentCount")).intValue());
            assertEquals(2, ((Number) data.get("symbolCount")).intValue());
            assertEquals(2, ((Number) data.get("upgradedToCompilerCount")).intValue());
            assertEquals(4, ((Number) data.get("occurrenceCount")).intValue());
            assertEquals(0, ((Number) data.get("ambiguousDefinitionCount")).intValue());
            assertEquals("COMPILER", data.get("trustTier"));
            assertFalse(GraphJson.array(data.get("coverageGaps")).isEmpty());
            var samples = GraphJson.array(data.get("samples"));
            assertEquals(2, samples.size());
            assertEquals("COMPILER", GraphJson.object(samples.getFirst()).get("trustTier"));

            // 6. Zero canonical KnowledgeGraph drift after SCIP ingest
            var graphAfter = http.send(HttpRequest.newBuilder(URI.create(fx.root() + "/api/v1/graphs/" + fx.graphId()))
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, graphAfter.statusCode());
            assertEquals(graphBefore.body(), graphAfter.body(), "SCIP ingest must not mutate canonical graph or discovery");

            // 7. Tampered expectedSha256 -> 400 SCIP_SHA256_MISMATCH
            var mismatch = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                            "scipBase64", validBase64,
                            "expectedSha256", wrongSha))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, mismatch.statusCode(), mismatch.body());
            assertTrue(mismatch.body().contains("SCIP_SHA256_MISMATCH"), mismatch.body());

            // 8. Invalid base64 & corrupt .scip bytes -> 400
            var badB64 = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                            "scipBase64", "not-valid-base64!!!"))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badB64.statusCode(), badB64.body());

            String corruptB64 = Base64.getEncoder().encodeToString("not-a-protobuf-scip".getBytes(StandardCharsets.UTF_8));
            var corruptScip = http.send(HttpRequest.newBuilder(URI.create(ingestUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fx.aliceApiWritePat())
                    .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                            "scipBase64", corruptB64))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, corruptScip.statusCode(), corruptScip.body());
        }
    }

    // -------------------------------------------------------------------------
    // Helpers & Fixtures (Zero raw secret token prefixes)
    // -------------------------------------------------------------------------

    private static HttpResponse<String> postMcp(HttpClient http, String root, String sessionId,
                                                String origin, Map<String, Object> body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(root + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream");
        if (sessionId != null && !sessionId.isBlank()) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        if (origin != null) {
            builder.header("Origin", origin);
        }
        return http.send(
                builder.POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> parseJson(String raw) {
        return GraphJson.object(GraphJson.read(raw, GraphJson.Limits.defaults()));
    }

    private static byte[] buildSampleScipArchive() {
        String tsSym = "scip-typescript npm web-app 1.0.0 src/`OrderClient.ts`/OrderClient#submit().";
        String pySym = "scip-python pypi billing 1.0.0 billing/LedgerService#post().";
        String extSym = "scip-npm npm axios 1.7.0 AxiosInstance#post().";

        Document tsDoc = new Document(
                "typescript",
                "web/OrderClient.ts",
                List.of(
                        new Occurrence(List.of(4, 2, 8), tsSym, ScipProtobufReader.ROLE_DEFINITION, 0, List.of()),
                        new Occurrence(List.of(6, 10, 14), extSym, 0, 0, List.of())),
                List.of(new SymbolInformation(tsSym, List.of(), List.of(), 6, "OrderClient.submit",
                        Optional.empty(), "")),
                0);
        Document pyDoc = new Document(
                "python",
                "billing/ledger.py",
                List.of(
                        new Occurrence(List.of(10, 4, 8), pySym, ScipProtobufReader.ROLE_DEFINITION, 0, List.of()),
                        new Occurrence(List.of(15, 8, 14), tsSym, 0, 0, List.of())),
                List.of(new SymbolInformation(pySym, List.of(),
                        List.of(new Relationship(tsSym, true, false, false, false)),
                        6, "LedgerService.post", Optional.empty(), "")),
                0);
        return ScipProtobufReader.encodeIndex(new ScipIndex(
                new Metadata(1, new ToolInfo("scip-multi", "0.5.0", List.of()), "file:///workspace", 1),
                List.of(tsDoc, pyDoc),
                List.of()));
    }

    private record SingleFixture(
            InMemoryGraphStore store,
            PublishedReports reports,
            AnalysisJobs jobs,
            String graphId,
            String contextId) {}

    private static SingleFixture buildSingleGraphWithJob(Path tempDir) throws Exception {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/moonshot5.git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("moonshot5-snap"));
        var analysisId = AnalysisIdentity.fromCanonicalManifestInputs("moonshot5-mod");
        String ctxId = analysisId.value();
        var module = ModuleIdentity.from(repo, ".");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", module, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", Map.of("identity", module, "path", "."));

        var pkg = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module), EntityKind.PACKAGE,
                JavaSymbolName.packageName("com.acme.orders").canonicalName(), Optional.empty());
        var pkgEv = GraphEvidence.capture("java.declaration", Map.of("entity", pkg, "spelling", "com.acme.orders", "status", "RESOLVED"));
        var type = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme.orders", "OrderService").canonicalName(), Optional.empty());
        var typeEv = GraphEvidence.capture("java.declaration", Map.of("entity", type, "spelling", "OrderService", "status", "RESOLVED"));
        var shapeEv = GraphEvidence.capture("java.type-shape", Map.of("type", type.identity().value(), "kind", "CLASS", "abstractType", false));

        var graph = new KnowledgeGraph(snap,
                List.of(
                        new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                        new KnowledgeGraph.Context(ctxId, snap, Optional.of(analysisId), manEv.identity())),
                List.of(
                        new KnowledgeGraph.Node(module.value(), ctxId, "MODULE", List.of(modEv.identity())),
                        new KnowledgeGraph.Node(pkg.identity().value(), ctxId, "PACKAGE", List.of(pkgEv.identity())),
                        new KnowledgeGraph.Node(type.identity().value(), ctxId, "TYPE", List.of(typeEv.identity(), shapeEv.identity()))),
                List.of(new KnowledgeGraph.Edge(
                        KnowledgeGraph.derivedIdentity("contains", List.of(pkg.identity().value(), type.identity().value())),
                        ctxId, "graph.contains", pkg.identity().value(),
                        new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(type.identity().value()), Optional.empty()),
                        List.of(typeEv.identity()), Optional.empty())),
                List.of(snapEv, manEv, modEv, pkgEv, typeEv, shapeEv));

        var store = new InMemoryGraphStore();
        store.save(graph);
        var reports = new PublishedReports();
        var reg = new AnalysisJobs.Registration(
                new AnalysisJobs.Setup("m5-repo", repo, 21, false, Optional.empty(), Optional.empty()),
                control -> new AnalysisJobs.Outcome(
                        AnalysisJobs.Completion.COMPLETE,
                        Optional.of(graph), List.of(), List.of(), Optional.empty(), Optional.empty()));
        var jobs = new AnalysisJobs(List.of(reg), store, reports, AnalysisJobs.Limits.defaults());
        var submitted = jobs.submit("m5-repo", "m5-init");
        long deadline = System.currentTimeMillis() + 5_000L;
        UUID jobUuid = UUID.fromString(submitted.job().id());
        while (System.currentTimeMillis() < deadline) {
            var cur = jobs.get(jobUuid);
            if (cur.state() == AnalysisJobs.State.SUCCEEDED) {
                break;
            }
            Thread.sleep(20L);
        }
        return new SingleFixture(store, reports, jobs, graph.identity().value(), ctxId);
    }

    private static MultiUserFixture startMultiUserServer(Path tempDir) throws Exception {
        Path authDir = Files.createDirectories(tempDir.resolve("auth"));
        Path storeDir = Files.createDirectories(tempDir.resolve("store"));
        var cfgStore = new GitHubOAuthConfigStore(authDir, k -> null);
        var fx = buildSingleGraphWithJob(tempDir);

        var accountStore = new UserAccountStore(authDir.resolve("accounts.db"));
        var sessionStore = new UserSessionStore(Optional.of(tempDir.resolve("auth-sessions.enc")),
                Optional.of(cfgStore.masterKeyBytes()));
        var broker = new GitHubTokenBroker(k -> null, h -> Optional.empty());
        broker.setMultiUserMode(true);
        var oauthCfg = new GitHubOAuthService.Config(
                true, "", "", "github.com", GitHubOAuthService.DEFAULT_SCOPES,
                false, Optional.empty(), Optional.empty(), Optional.empty());
        var webhooks = new GitHubWebhookHandler(Optional.empty(), false);
        var rest = new GitHubRestClient(broker, new GitHostPolicy());
        var oauth = new GitHubOAuthService(oauthCfg, sessionStore,
                (uri, method, headers, body, cancel) -> new GitHubRestClient.RawResponse(
                        404, Map.of(), "{}".getBytes(StandardCharsets.UTF_8)),
                cfgStore, accountStore);
        var authApi = new AuthHttpApi(oauth, rest, ApiLimits.defaults(), webhooks::isConfigured);
        var connections = new RepositoryConnections(fx.jobs(), Path.of(System.getProperty("java.home")), 21,
                tempDir.resolve("m2"), storeDir, Optional.empty(), "git", new GitHostPolicy());
        var api = ArchitectureQueryApi.withStoreDirectory(
                ArchitectureQueryApi.withAuth(
                        new ArchitectureQueryApi(fx.store(), fx.reports(), ApiLimits.defaults(), fx.jobs(), connections),
                        authApi),
                storeDir);
        var server = new ArchitectureHttpServer(api, 0);
        server.start();
        String root = server.uri().toString();
        var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

        UserSession alice = registerUser(http, root, "alice@m5.dev", "alice", "Alice Admin", "StrongPass!123");
        UserSession bob = registerUser(http, root, "bob@m5.dev", "bob", "Bob Member", "StrongPass!456");

        String bobMcpRead = mintPat(http, root, bob, "bob-mcp-read", List.of("mcp:read"));
        String bobApiRead = mintPat(http, root, bob, "bob-api-read", List.of("api:read"));
        String aliceApiWrite = mintPat(http, root, alice, "alice-api-write", List.of("api:read", "api:write"));

        AutoCloseable closer = () -> {
            fx.jobs().close();
            broker.close();
            sessionStore.close();
            accountStore.close();
        };
        return new MultiUserFixture(server, root, fx.graphId(), fx.contextId(),
                bob, alice, bobMcpRead, bobApiRead, aliceApiWrite, closer);
    }

    private static UserSession registerUser(HttpClient http, String root, String email,
                                            String username, String displayName, String password) throws Exception {
        var resp = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/auth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                        "email", email,
                        "username", username,
                        "displayName", displayName,
                        "password", password))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, resp.statusCode(), resp.body());
        String cookie = resp.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var data = GraphJson.object(parseJson(resp.body()).get("data"));
        String csrf = GraphJson.string(data.get("csrfToken"));
        return new UserSession(cookie, csrf);
    }

    private static String mintPat(HttpClient http, String root, UserSession session,
                                  String label, List<String> scopes) throws Exception {
        var resp = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/auth/tokens"))
                .header("Content-Type", "application/json")
                .header("Cookie", session.cookie())
                .header("X-Evo-CSRF", session.csrf())
                .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                        "label", label,
                        "scopes", scopes,
                        "expiresInDays", 30))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, resp.statusCode(), resp.body());
        var data = GraphJson.object(parseJson(resp.body()).get("data"));
        return GraphJson.string(data.get("token"));
    }

    @Test
    void mcpIncludeTacitMemoryAttachesQuarantinedPraxisEq9AnnotationsWithoutMutatingGraph(@TempDir Path tempDir)
            throws Exception {
        var fx = buildSingleGraphWithJob(tempDir);
        var graphBefore = fx.store().load(new ContentDigest(fx.graphId())).orElseThrow();
        String targetEntityId = graphBefore.nodes(fx.contextId()).stream()
                .filter(n -> "TYPE".equals(n.kind()))
                .findFirst().orElseThrow().identity();

        try (var jobs = fx.jobs();
             var tacitStore = com.evolution.backend.query.advisory.TacitMemoryStore.inMemory()) {
            tacitStore.ingest(
                    targetEntityId,
                    "When modifying service entry points",
                    "Preserve idempotency headers and verify retry backoff bounds",
                    List.of(new com.evolution.backend.query.advisory.TacitMemoryStore.EvidenceSpan(
                            "src/main/java/com/acme/OrderService.java", 1, 5,
                            ContentDigest.sha256Utf8("order-service-v1").value())),
                    0.88,
                    com.evolution.backend.query.advisory.TacitMemoryStore.SourceKind.SANDBOX_DIFF_VERIFIED,
                    "rev-tacit-1");

            var api = ArchitectureQueryApi.withTacitMemoryStore(
                    new ArchitectureQueryApi(fx.store(), fx.reports(), ApiLimits.defaults(), jobs),
                    tacitStore);
            try (var server = new ArchitectureHttpServer(api, 0)) {
                server.start();
                String root = server.uri().toString();
                var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

                // 1. symbol_ego_graph with include_tacit_memory=true attaches quarantined ADVISORY_TACIT annotations
                var egoResp = postMcp(http, root, null, null, Map.of(
                        "jsonrpc", "2.0", "id", 81, "method", "tools/call",
                        "params", Map.of("name", "symbol_ego_graph",
                                "arguments", Map.of(
                                        "graph", fx.graphId(),
                                        "symbolId", targetEntityId,
                                        "hops", 1,
                                        "include_tacit_memory", true))));
                assertEquals(200, egoResp.statusCode());
                var egoRes = GraphJson.object(parseJson(egoResp.body()).get("result"));
                assertEquals(false, egoRes.get("isError"), () -> "ego tacit failed: " + egoRes);
                var egoData = GraphJson.object(parseJson(GraphJson.string(GraphJson.object(
                        GraphJson.array(egoRes.get("content")).getFirst()).get("text"))).get("data"));
                assertTrue(egoData.containsKey("advisoryTacitMemory"), () -> "Missing advisoryTacitMemory: " + egoData);
                var egoTacit = GraphJson.object(egoData.get("advisoryTacitMemory"));
                assertEquals("ADVISORY_TACIT", egoTacit.get("trustTier"));
                assertEquals(true, egoTacit.get("quarantined"));
                assertTrue(((Number) egoTacit.get("annotationCount")).intValue() >= 1);

                // 2. graph_compose_query with include_tacit_memory=true strips transport toggle before strict AST validation & attaches Eq. 9 annotations
                var composeResp = postMcp(http, root, null, null, Map.of(
                        "jsonrpc", "2.0", "id", 82, "method", "tools/call",
                        "params", Map.of("name", "graph_compose_query",
                                "arguments", Map.of(
                                        "graph", fx.graphId(),
                                        "matchNodes", List.of(Map.of("alias", "n0", "kind", "TYPE")),
                                        "limit", 10,
                                        "include_tacit_memory", true))));
                assertEquals(200, composeResp.statusCode());
                var composeRes = GraphJson.object(parseJson(composeResp.body()).get("result"));
                assertEquals(false, composeRes.get("isError"), () -> "compose tacit failed: " + composeRes);
                var composeData = GraphJson.object(parseJson(GraphJson.string(GraphJson.object(
                        GraphJson.array(composeRes.get("content")).getFirst()).get("text"))).get("data"));
                assertTrue(composeData.containsKey("advisoryTacitMemory"), () -> "Missing advisoryTacitMemory: " + composeData);
                var composeTacit = GraphJson.object(composeData.get("advisoryTacitMemory"));
                assertEquals("ADVISORY_TACIT", composeTacit.get("trustTier"));
                assertEquals(true, composeTacit.get("quarantined"));
                assertTrue(((Number) composeTacit.get("annotationCount")).intValue() >= 1);

                // Canonical graph digest must remain bit-identical (canonicalLeakage = 0)
                var graphAfter = fx.store().load(new ContentDigest(fx.graphId())).orElseThrow();
                assertEquals(graphBefore.identity(), graphAfter.identity());
            }
        }
    }
}
