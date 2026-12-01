package com.evolution.backend.query;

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
import com.evolution.analysis.filesystem.GitHostPolicy;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.evolution.analysis.graph.*;
import com.evolution.backend.analysis.AnalysisJobs;
import com.evolution.backend.analysis.AnalysisMode;
import com.evolution.backend.analysis.RepositoryConnections;
import com.evolution.backend.auth.*;
import com.evolution.backend.github.*;
import com.evolution.backend.query.mcp.McpToolDispatcher;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end integration & contract tests for Wave 4 ({@code U4.1–U4.3}):
 * <ul>
 *   <li>{@code U4.1}: Comprehensive SARIF 2.1.0 ({@code GET /api/v1/analysis/jobs/{id}/sarif}),
 *       GitHub Webhook PR Gate automation ({@code pull_request} + {@code /evo analyze|repair}), and Markdown comment formatting.</li>
 *   <li>{@code U4.2}: Complete MCP {@code 2025-11-25} ({@code prompts/list}, {@code prompts/get},
 *       {@code resources/subscribe}, live {@code GET /mcp} SSE notifications on job completion,
 *       {@code /.well-known/oauth-protected-resource}, and {@code 401 WWW-Authenticate}).</li>
 *   <li>{@code U4.3}: Configurable SSE limits ({@code 64/32}), {@code VIEWER} RBAC enforcement,
 *       Project/Team RBAC memberships, OIDC SSO public metadata, and concurrent SQLite WAL reads.</li>
 * </ul>
 */
final class Wave4EnterpriseMcpAndCiTest {

    private static final GraphJson.Limits LIMITS = new GraphJson.Limits(16 * 1024 * 1024, 64, 250_000);

    @Test
    void u41ComprehensiveSarifExportAndJobSarifEndpoint(@TempDir Path dir) throws Exception {
        KnowledgeGraph graph = buildWave4FixtureGraph();
        var store = new InMemoryGraphStore();
        store.save(graph, () -> false);
        var reports = new PublishedReports();

        // Deterministic comprehensive SARIF 2.1.0 directly from SarifExporter
        var first = SarifExporter.exportComprehensive(graph, Optional.empty());
        var second = SarifExporter.exportComprehensive(graph, Optional.empty());
        assertEquals(first.sarifDigest(), second.sarifDigest(), "SARIF export must be SHA-256 deterministic (I2)");
        assertTrue(first.resultCount() >= 2, "Expected proxy trap + metadata consistency results: " + first.json());
        var parsedSarif = GraphJson.object(GraphJson.read(first.json(), LIMITS));
        assertEquals("2.1.0", parsedSarif.get("version"));
        assertTrue(first.json().contains("evo.spring.proxy-trap"), first.json());
        assertTrue(first.json().contains("evo.spring.metadata-consistency"), first.json());

        // Finished analysis job exposes GET /api/v1/analysis/jobs/{id}/sarif?download=1
        var repoId = RepositoryIdentity.fromCanonicalCoordinate("https://github.com/acme/u41-demo");
        var reg = new AnalysisJobs.Registration(
                new AnalysisJobs.Setup("setup-u41", repoId, 21, false, Optional.empty(), Optional.empty()),
                control -> new AnalysisJobs.Outcome(
                        AnalysisJobs.Completion.COMPLETE,
                        Optional.of(graph), List.of(), List.of(), Optional.empty(), Optional.empty()));
        try (var jobs = new AnalysisJobs(List.of(reg), store, reports, AnalysisJobs.Limits.defaults())) {
            var sub = jobs.submit("setup-u41", "idem-sarif-1", false, AnalysisMode.FAST_ARCHITECTURE,
                    Optional.empty(), Optional.of("strict"));
            UUID jobId = UUID.fromString(sub.job().id());
            awaitTerminal(jobs, jobId);

            var api = new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs);
            try (var server = new ArchitectureHttpServer(api, 0)) {
                server.start();
                String root = server.uri().toString();
                var http = HttpClient.newHttpClient();
                var resp = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/api/v1/analysis/jobs/" + jobId + "/sarif?download=1"))
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, resp.statusCode(), resp.body());
                assertTrue(resp.headers().firstValue("Content-Type").orElse("").contains("application/sarif+json"));
                assertEquals(first.sarifDigest().value(), resp.headers().firstValue("X-Evo-Sarif-Digest").orElse(""));
                assertTrue(resp.headers().firstValue("Content-Disposition").orElse("").contains("evo-architecture.sarif"));
            }
        }

        // Verify GitHub composite action fixes: .result.rule.severity (not .header.severity), multi-report, pagination
        Path actionPath = java.nio.file.Files.isRegularFile(Path.of(".github/actions/evo-architecture-gate/action.yml"))
                ? Path.of(".github/actions/evo-architecture-gate/action.yml")
                : Path.of("../.github/actions/evo-architecture-gate/action.yml");
        String actionYaml = java.nio.file.Files.readString(actionPath);
        assertTrue(actionYaml.contains(".result.rule.severity"), "Action must query .result.rule.severity");
        assertTrue(actionYaml.contains(".data.result.reports[]"), "Action must iterate all reports");
        assertTrue(actionYaml.contains(".data.continuation"), "Action must paginate findings");
        assertFalse(actionYaml.contains("reports[0]"), "Action must not hardcode only reports[0]");
    }

    @Test
    void u41WebhookAutomationTriggersOnPrAndChatOpsAndPostsIdempotentComment(@TempDir Path dir) throws Exception {
        KnowledgeGraph graph = buildWave4FixtureGraph();
        var store = new InMemoryGraphStore();
        store.save(graph, () -> false);
        var reports = new PublishedReports();

        // Pure formatter check
        var summary = new GitHubWebhookAutomationService.PrGateSummary(
                "acme/demo-service", 42, "abcdef1234567890", "FAST_ARCHITECTURE",
                graph.identity().value(), Optional.of(new BigDecimal("84.50")),
                Optional.of(new BigDecimal("+1.25")), 1, 2, 1, 1, 1,
                true, "spring.aop.proxy-target-class @ application.yml:2", 3, "/evo repair");
        String md = GitHubWebhookAutomationService.formatPrGateComment(summary);
        assertTrue(md.contains(GitHubWebhookAutomationService.PR_GATE_MARKER));
        assertTrue(md.contains("84.50"));
        assertTrue(md.contains("+1.25"));
        assertTrue(md.contains("CONFIG_ONLY_RESOLUTION"));
        assertTrue(md.contains("/evo repair"));

        // Mock GitHub API server capturing PR comment creation
        var postedBody = new AtomicReference<String>("");
        HttpServer ghMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        ghMock.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            byte[] reqBytes = ex.getRequestBody().readAllBytes();
            if ("GET".equals(method) && path.endsWith("/issues/42/comments")) {
                byte[] out = "[]".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, out.length);
                ex.getResponseBody().write(out);
            } else if ("POST".equals(method) && path.endsWith("/issues/42/comments")) {
                postedBody.set(new String(reqBytes, StandardCharsets.UTF_8));
                byte[] out = "{\"id\":9001,\"html_url\":\"https://github.com/acme/demo-service/pull/42#issuecomment-9001\"}"
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(201, out.length);
                ex.getResponseBody().write(out);
            } else {
                ex.sendResponseHeaders(404, -1);
            }
            ex.close();
        });
        ghMock.start();

        var ghRepo = RepositoryIdentity.fromCanonicalCoordinate("https://github.com/acme/demo-service");
        var ghReg = new AnalysisJobs.Registration(
                new AnalysisJobs.Setup("gh-setup", ghRepo, 21, false, Optional.empty(), Optional.empty()),
                control -> new AnalysisJobs.Outcome(
                        AnalysisJobs.Completion.COMPLETE,
                        Optional.of(graph), List.of(), List.of(), Optional.empty(), Optional.empty()));
        try (var tokens = new GitHubTokenBroker(
                     k -> "EVO_GITHUB_TOKEN".equals(k) ? "gho_test_token_12345" : null,
                     h -> Optional.empty());
             var jobs = new AnalysisJobs(List.of(ghReg), store, reports, AnalysisJobs.Limits.defaults())) {
            var hostPolicy = new GitHostPolicy(Set.of("github.com"), Map.of(), java.net.InetAddress::getAllByName,
                    tokens.readOnlyGitCredentials());
            var ghHttp = HttpClient.newHttpClient();
            GitHubRestClient.Transport testTransport = (uri, method, hdrs, reqBytes, cancelled) -> {
                var req = HttpRequest.newBuilder(uri);
                hdrs.forEach(req::header);
                var pub = reqBytes == null || reqBytes.length == 0
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(reqBytes);
                req.method(method, pub);
                try {
                    var resp = ghHttp.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
                    var flatHeaders = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
                    resp.headers().map().forEach((k, v) -> {
                        if (v != null && !v.isEmpty()) flatHeaders.put(k, v.getFirst());
                    });
                    return new GitHubRestClient.RawResponse(resp.statusCode(), flatHeaders, resp.body());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(ie);
                }
            };
            var restClient = new GitHubRestClient(tokens,
                    testTransport,
                    URI.create("http://127.0.0.1:" + ghMock.getAddress().getPort()));
            var connections = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21,
                    dir.resolve("m2"), dir.resolve("store"), Optional.empty(), "git", hostPolicy, Optional.empty(), true);

            try (var automation = new GitHubWebhookAutomationService(
                    jobs, connections, store, restClient, null, AnalysisMode.FAST_ARCHITECTURE, true)) {
                String secret = "whsec-u41-secret";
                var handler = new GitHubWebhookHandler(Optional.of(secret), true)
                        .withAutomationTrigger(automation);

                byte[] prPayload = CanonicalJson.write(Map.of(
                        "action", "opened",
                        "number", 42,
                        "repository", Map.of("full_name", "acme/demo-service",
                                "clone_url", "https://github.com/acme/demo-service.git"),
                        "pull_request", Map.of(
                                "number", 42,
                                "head", Map.of("sha", "deadbeef1234", "ref", "feat/u41"),
                                "base", Map.of("ref", "main"))))
                        .getBytes(StandardCharsets.UTF_8);
                String sig = GitHubWebhookHandler.computeSignature(secret.getBytes(StandardCharsets.UTF_8), prPayload);
                var prRes = handler.handleDelivery("pull_request", "del-pr-42", sig, prPayload);
                assertEquals(202, prRes.httpStatus());
                assertEquals("QUEUED_PR_ANALYSIS", prRes.code());
                assertTrue(prRes.payload().containsKey("automation"), () -> "Missing automation block: " + prRes.payload());

                var future = automation.lastTaskFuture().orElseThrow();
                var autoResult = future.get(30, TimeUnit.SECONDS);
                assertEquals("COMPLETED", autoResult.get("status"), () -> "Automation result: " + autoResult);
                assertEquals(Boolean.TRUE, autoResult.get("commentPosted"), () -> "Auto result: " + autoResult);
                assertTrue(postedBody.get().contains(GitHubWebhookAutomationService.PR_GATE_MARKER), postedBody.get());

                // ChatOps /evo repair trigger
                byte[] commentPayload = CanonicalJson.write(Map.of(
                        "action", "created",
                        "repository", Map.of("full_name", "acme/demo-service",
                                "clone_url", "https://github.com/acme/demo-service.git"),
                        "issue", Map.of("number", 42, "pull_request", Map.of("url", "https://api.github.com/repos/acme/demo-service/pulls/42")),
                        "comment", Map.of("body", "/evo repair"),
                        "sender", Map.of("login", "alice", "type", "User")))
                        .getBytes(StandardCharsets.UTF_8);
                String sig2 = GitHubWebhookHandler.computeSignature(secret.getBytes(StandardCharsets.UTF_8), commentPayload);
                var chatRes = handler.handleDelivery("issue_comment", "del-chat-42", sig2, commentPayload);
                assertEquals(200, chatRes.httpStatus());
                assertEquals("/evo repair", chatRes.payload().get("chatOpsCommand"));
                assertTrue(chatRes.payload().containsKey("automation"));
                automation.lastTaskFuture().orElseThrow().get(30, TimeUnit.SECONDS);
            }
        } finally {
            ghMock.stop(0);
        }
    }

    @Test
    void u42McpPromptsResourceSubscribeLiveSseAndOAuthDiscovery(@TempDir Path dir) throws Exception {
        KnowledgeGraph graph = buildWave4FixtureGraph();
        var store = new InMemoryGraphStore();
        store.save(graph, () -> false);
        var reports = new PublishedReports();

        var u42Repo = RepositoryIdentity.fromCanonicalCoordinate("https://github.com/acme/u42-demo");
        var u42Reg = new AnalysisJobs.Registration(
                new AnalysisJobs.Setup("setup-u42", u42Repo, 21, false, Optional.empty(), Optional.empty()),
                control -> new AnalysisJobs.Outcome(
                        AnalysisJobs.Completion.COMPLETE,
                        Optional.of(graph), List.of(), List.of(), Optional.empty(), Optional.empty()));
        var oauthStore = new GitHubOAuthConfigStore(dir.resolve("auth"), k -> null);
        try (var jobs = new AnalysisJobs(List.of(u42Reg), store, reports, AnalysisJobs.Limits.defaults());
             var accountStore = new UserAccountStore(dir.resolve("accounts.db"));
             var sessionStore = new UserSessionStore(Optional.empty(), Optional.empty());
             var tokens = new GitHubTokenBroker()) {

            var oauthConfig = new GitHubOAuthService.Config(
                    true, "", "", "github.com", GitHubOAuthService.DEFAULT_SCOPES,
                    false, Optional.empty(), Optional.empty(), Optional.empty());
            var hostPolicy = new GitHostPolicy(Set.of("github.com"), Map.of(), java.net.InetAddress::getAllByName,
                    tokens.readOnlyGitCredentials());
            var rest = new GitHubRestClient(tokens, GitHubRestClient.createPinnedTransport(hostPolicy), URI.create("http://127.0.0.1:9"));
            var oauthSvc = new GitHubOAuthService(oauthConfig, sessionStore,
                    GitHubRestClient.createPinnedTransport(hostPolicy), oauthStore, accountStore);
            var oidcCfg = new AuthHttpApi.OidcSsoConfig(true, "https://idp.example.com/realms/evo",
                    "evo-mcp-client", "evo-api", "Okta / Keycloak", List.of("openid", "profile"));
            var authApi = new AuthHttpApi(oauthSvc, rest, ApiLimits.defaults(), () -> false, oidcCfg);

            var api = ArchitectureQueryApi.withAuth(
                    new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs),
                    authApi);

            try (var server = new ArchitectureHttpServer(api, 0)) {
                server.start();
                String root = server.uri().toString();
                var http = HttpClient.newHttpClient();

                // 1. OAuth 2.1 Protected Resource discovery (public, RFC 9728)
                var metaResp = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/.well-known/oauth-protected-resource"))
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, metaResp.statusCode(), metaResp.body());
                var meta = GraphJson.object(GraphJson.read(metaResp.body(), LIMITS));
                assertEquals(root + "/mcp", meta.get("resource"));
                assertEquals(List.of("https://idp.example.com/realms/evo"), meta.get("authorization_servers"));
                assertEquals("2025-11-25", meta.get("mcp_protocol_version"));

                // 2. Unauthenticated POST /mcp emits 401 + WWW-Authenticate bearer resource_metadata
                var unauthMcp = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(401, unauthMcp.statusCode());
                assertTrue(unauthMcp.headers().firstValue("WWW-Authenticate").orElse("")
                        .contains("resource_metadata=\"" + root + "/.well-known/oauth-protected-resource\""),
                        () -> "Headers: " + unauthMcp.headers().map());

                // Register admin and mint mcp:read PAT
                var adminAcc = accountStore.register("admin@u42.dev", "adminu42", Optional.of("Admin U42"),
                        "StrongPass!123".toCharArray());
                String pat = accountStore.createPersonalAccessToken(
                        adminAcc.userId(), "mcp-sse-pat", List.of("mcp:read"), Optional.of(30)).plaintextToken();

                // 3. /api/v1/mcp/setup reports promptCount=3 & sseSupported=true
                var setupResp = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/mcp/setup"))
                        .header("Authorization", "Bearer " + pat)
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, setupResp.statusCode(), setupResp.body());
                var setupData = GraphJson.object(GraphJson.object(GraphJson.read(setupResp.body(), LIMITS)).get("data"));
                assertEquals(3, ((Number) setupData.get("promptCount")).intValue());
                assertEquals(Boolean.TRUE, setupData.get("sseSupported"));

                // 4. Initialize MCP session -> prompts/list, prompts/get, resources/subscribe
                var initResp = postMcpAuth(http, root, null, pat,
                        Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize"));
                assertEquals(200, initResp.statusCode(), initResp.body());
                String sessionId = initResp.headers().firstValue("Mcp-Session-Id").orElseThrow();
                var initRes = GraphJson.object(GraphJson.object(GraphJson.read(initResp.body(), LIMITS)).get("result"));
                var caps = GraphJson.object(initRes.get("capabilities"));
                assertEquals(Boolean.TRUE, GraphJson.object(caps.get("resources")).get("subscribe"));
                assertTrue(caps.containsKey("prompts"));

                var promptsList = postMcpAuth(http, root, sessionId, pat,
                        Map.of("jsonrpc", "2.0", "id", 2, "method", "prompts/list"));
                var prompts = GraphJson.array(GraphJson.object(
                        GraphJson.object(GraphJson.read(promptsList.body(), LIMITS)).get("result")).get("prompts"));
                assertEquals(3, prompts.size());

                var promptGet = postMcpAuth(http, root, sessionId, pat,
                        Map.of("jsonrpc", "2.0", "id", 3, "method", "prompts/get",
                                "params", Map.of("name", "pre-edit-architecture-check",
                                        "arguments", Map.of("taskPrompt", "fix proxy trap"))));
                var promptRes = GraphJson.object(
                        GraphJson.object(GraphJson.read(promptGet.body(), LIMITS)).get("result"));
                assertTrue(promptRes.toString().contains("pre_edit_config_gate"));

                var badPrompt = postMcpAuth(http, root, sessionId, pat,
                        Map.of("jsonrpc", "2.0", "id", 4, "method", "prompts/get",
                                "params", Map.of("name", "pre-edit-architecture-check", "arguments", Map.of())));
                assertTrue(badPrompt.body().contains("-32602"), badPrompt.body());

                var subResp = postMcpAuth(http, root, sessionId, pat,
                        Map.of("jsonrpc", "2.0", "id", 5, "method", "resources/subscribe",
                                "params", Map.of("uri", "evo://score-v2")));
                assertEquals(200, subResp.statusCode(), subResp.body());
                assertFalse(subResp.body().contains("\"error\""), subResp.body());

                // 5. Open live GET /mcp SSE stream & trigger job completion -> receives notifications/resources/updated
                var sseResp = http.send(HttpRequest.newBuilder(URI.create(root + "/mcp"))
                        .header("Accept", "text/event-stream")
                        .header("Authorization", "Bearer " + pat)
                        .header("Mcp-Session-Id", sessionId)
                        .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                assertEquals(200, sseResp.statusCode());
                try (var reader = new BufferedReader(new InputStreamReader(sseResp.body(), StandardCharsets.UTF_8))) {
                    // Initial ": connected" comment
                    assertEquals(": connected", reader.readLine());
                    // Trigger job completion -> terminal listener pushes notifications/resources/updated
                    var jobSub = jobs.submit("setup-u42", "idem-sse-1", false, AnalysisMode.FAST_ARCHITECTURE,
                            Optional.empty(), Optional.of("strict"));
                    awaitTerminal(jobs, UUID.fromString(jobSub.job().id()));

                    String seenData = null;
                    long deadline = System.currentTimeMillis() + 5_000L;
                    while (System.currentTimeMillis() < deadline) {
                        String line = reader.readLine();
                        if (line == null) break;
                        if (line.startsWith("data: ") && line.contains("notifications/resources/updated")) {
                            seenData = line;
                            break;
                        }
                    }
                    assertNotNull(seenData, "Expected live notifications/resources/updated on GET /mcp SSE");
                    assertTrue(seenData.contains("evo://score-v2"), seenData);
                }
            }
        }
    }

    @Test
    void u43EnterpriseRbacViewerProjectMembershipsSseLimitsOidcAndWalConcurrency(@TempDir Path dir) throws Exception {
        // 1. Configurable SSE client limits
        assertEquals(64, ArchitectureHttpServer.maxSseClientsFromEnvironment(k -> null, k -> null));
        assertEquals(32, ArchitectureHttpServer.maxChatSseClientsFromEnvironment(k -> null, k -> null));
        assertEquals(128, ArchitectureHttpServer.maxSseClientsFromEnvironment(
                k -> "EVO_MAX_SSE_CLIENTS".equals(k) ? "128" : null, k -> null));
        assertEquals(512, ArchitectureHttpServer.maxSseClientsFromEnvironment(
                k -> "EVO_MAX_SSE_CLIENTS".equals(k) ? "9999" : null, k -> null));

        KnowledgeGraph graph = buildWave4FixtureGraph();
        var store = new InMemoryGraphStore();
        store.save(graph, () -> false);
        var reports = new PublishedReports();

        var oauthStore = new GitHubOAuthConfigStore(dir.resolve("auth"), k -> null);
        try (var accountStore = new UserAccountStore(dir.resolve("accounts.db"));
             var sessionStore = new UserSessionStore(Optional.empty(), Optional.empty());
             var tokens = new GitHubTokenBroker();
             var jobs = new AnalysisJobs(List.of(), store, reports, AnalysisJobs.Limits.defaults())) {

            var admin = accountStore.register("admin@u43.dev", "admin43", Optional.of("Admin 43"), "StrongPass!123".toCharArray());
            var viewer = accountStore.register("viewer@u43.dev", "viewer43", Optional.of("Viewer 43"), "StrongPass!456".toCharArray());
            viewer = accountStore.updateRoleAndStatus(viewer.userId(), UserAccountStore.ROLE_VIEWER, Optional.empty());
            assertTrue(viewer.isViewer());
            assertFalse(viewer.canWrite());

            // VIEWER cannot mint api:write PAT
            final String viewerId = viewer.userId();
            var patEx = assertThrows(UserAccountStore.AccountException.class, () ->
                    accountStore.createPersonalAccessToken(viewerId, "bad-write", List.of("api:write"), Optional.of(10)));
            assertEquals("INSUFFICIENT_ROLE", patEx.code());

            // Concurrent WAL reads across 8 threads
            var pool = Executors.newFixedThreadPool(8);
            try {
                var tasks = new ArrayList<Callable<Boolean>>();
                for (int i = 0; i < 40; i++) {
                    tasks.add(() -> accountStore.findById(viewerId).map(UserAccountStore.Account::isViewer).orElse(false)
                            && accountStore.listUsers().size() == 2);
                }
                for (Future<Boolean> f : pool.invokeAll(tasks)) {
                    assertTrue(f.get(10, TimeUnit.SECONDS));
                }
            } finally {
                pool.shutdownNow();
            }

            // Live HTTP server RBAC, project memberships, and OIDC public config
            var oauthConfig = new GitHubOAuthService.Config(
                    true, "", "", "github.com", GitHubOAuthService.DEFAULT_SCOPES,
                    false, Optional.empty(), Optional.empty(), Optional.empty());
            var hostPolicy = new GitHostPolicy(Set.of("github.com"), Map.of(), java.net.InetAddress::getAllByName,
                    tokens.readOnlyGitCredentials());
            var rest = new GitHubRestClient(tokens, GitHubRestClient.createPinnedTransport(hostPolicy), URI.create("http://127.0.0.1:9"));
            var oauthSvc = new GitHubOAuthService(oauthConfig, sessionStore,
                    GitHubRestClient.createPinnedTransport(hostPolicy), oauthStore, accountStore);
            var oidcCfg = new AuthHttpApi.OidcSsoConfig(true, "https://sso.acme.test", "evo-web",
                    "evo-workbench", "Acme Corp SSO", List.of("openid", "email"));
            var authApi = new AuthHttpApi(oauthSvc, rest, ApiLimits.defaults(), () -> false, oidcCfg);

            var api = ArchitectureQueryApi.withAuth(
                    new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs),
                    authApi);

            try (var server = new ArchitectureHttpServer(api, 0)) {
                server.start();
                assertEquals(64, server.maxSseClients());
                assertEquals(32, server.maxChatSseClients());
                String root = server.uri().toString();
                var http = HttpClient.newHttpClient();

                // OIDC public metadata in /api/v1/auth/config
                var cfgResp = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/auth/config"))
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, cfgResp.statusCode(), cfgResp.body());
                var cfgData = GraphJson.object(GraphJson.object(GraphJson.read(cfgResp.body(), LIMITS)).get("data"));
                var oidcMap = GraphJson.object(cfgData.get("oidc"));
                assertEquals(Boolean.TRUE, oidcMap.get("enabled"));
                assertEquals("https://sso.acme.test", oidcMap.get("issuer"));

                // Sign in as Admin & Viewer
                String adminCookie;
                String adminCsrf;
                {
                    var login = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/auth/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                                    "identifier", "admin43", "password", "StrongPass!123"))))
                            .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, login.statusCode(), login.body());
                    adminCookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
                    adminCsrf = GraphJson.string(GraphJson.object(GraphJson.object(
                            GraphJson.read(login.body(), LIMITS)).get("data")).get("csrfToken"));
                }

                String viewerCookie;
                String viewerCsrf;
                {
                    var login = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/auth/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                                    "identifier", "viewer43", "password", "StrongPass!456"))))
                            .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, login.statusCode(), login.body());
                    viewerCookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
                    viewerCsrf = GraphJson.string(GraphJson.object(GraphJson.object(
                            GraphJson.read(login.body(), LIMITS)).get("data")).get("csrfToken"));
                }

                // VIEWER can read graphs & jobs, but cannot mutate (403 VIEWER_READ_ONLY)
                var viewerGetGraph = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/api/v1/graphs/" + graph.identity().value()))
                        .header("Cookie", viewerCookie)
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, viewerGetGraph.statusCode(), viewerGetGraph.body());

                var viewerSubmitJob = http.send(HttpRequest.newBuilder(URI.create(root + "/api/v1/analysis/jobs"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", viewerCookie)
                        .header("X-Evo-CSRF", viewerCsrf)
                        .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                                "setup", "s1", "idempotencyKey", "k1"))))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, viewerSubmitJob.statusCode(), viewerSubmitJob.body());
                assertTrue(viewerSubmitJob.body().contains("VIEWER_READ_ONLY"), viewerSubmitJob.body());

                // Admin grants Project/Team RBAC membership to Viewer; Viewer can read project roster; Admin revokes
                var grantResp = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/api/v1/auth/projects/checkout-svc/members"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", adminCookie)
                        .header("X-Evo-CSRF", adminCsrf)
                        .POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(Map.of(
                                "userId", viewerId, "teamName", "platform-arch", "role", "VIEWER"))))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, grantResp.statusCode(), grantResp.body());

                var rosterResp = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/api/v1/auth/projects/checkout-svc/members"))
                        .header("Cookie", viewerCookie)
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, rosterResp.statusCode(), rosterResp.body());
                assertTrue(rosterResp.body().contains("platform-arch"), rosterResp.body());

                var revokeResp = http.send(HttpRequest.newBuilder(
                                URI.create(root + "/api/v1/auth/projects/checkout-svc/members/" + viewerId))
                        .header("Cookie", adminCookie)
                        .header("X-Evo-CSRF", adminCsrf)
                        .DELETE().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, revokeResp.statusCode(), revokeResp.body());
                assertTrue(revokeResp.body().contains("\"removed\":true"), revokeResp.body());
            }
        }
    }

    @Test
    void sarifExporterEvaluatesPassiveJSpecifyRule7FromCapturedSourceBytes() {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://github.com/acme/jspecify-sarif");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("jspecify-rev1"));
        var analysisId = AnalysisIdentity.fromCanonicalManifestInputs("jspecify-mod");
        String ctxId = analysisId.value();
        var module = ModuleIdentity.from(repo, ".");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", module, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", Map.of("identity", module, "path", "."));
        var pkgInfoSrc = """
                @org.jspecify.annotations.NullMarked
                package com.acme.demo;
                """;
        var configSrc = """
                package com.acme.demo;
                import org.jspecify.annotations.Nullable;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                @Configuration
                public class SinkConfig {
                    @Bean
                    public @Nullable String auditSink() { return null; }
                }
                """;
        var consumerSrc = """
                package com.acme.demo;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;
                @Service
                public class AuditConsumer {
                    private final int retries = 3;

                    @Autowired
                    private String auditSink;
                }
                """;
        var pkgEv = GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "src/main/java/com/acme/demo/package-info.java", "language", "java"),
                "bytesBase64", Base64.getEncoder().encodeToString(pkgInfoSrc.getBytes(StandardCharsets.UTF_8))));
        var cfgEv = GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "src/main/java/com/acme/demo/SinkConfig.java", "language", "java"),
                "bytesBase64", Base64.getEncoder().encodeToString(configSrc.getBytes(StandardCharsets.UTF_8))));
        byte[] consBytes = consumerSrc.getBytes(StandardCharsets.UTF_8);
        var consContentEv = GraphEvidence.capture("source.content", Map.of(
                "contentDigest", ContentDigest.sha256(consBytes).value(),
                "size", consBytes.length,
                "bytesBase64", Base64.getEncoder().encodeToString(consBytes)));
        var consEv = GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "src/main/java/com/acme/demo/AuditConsumer.java", "language", "java"),
                "contentDigest", ContentDigest.sha256(consBytes).value(),
                "contentEvidence", consContentEv.identity().value()));

        var graph = new KnowledgeGraph(
                snap,
                List.of(
                        new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                        new KnowledgeGraph.Context(ctxId, snap, Optional.of(analysisId), manEv.identity())),
                List.of(new KnowledgeGraph.Node(module.value(), ctxId, "MODULE", List.of(modEv.identity()))),
                List.of(),
                List.of(snapEv, manEv, modEv, pkgEv, cfgEv, consContentEv, consEv));

        var exported = SarifExporter.exportComprehensive(graph, List.of());
        assertTrue(exported.resultCount() >= 1, () -> "Expected >=1 JSpecify Rule 7 SARIF finding: " + exported.json());
        assertTrue(exported.json().contains("evo.spring.jspecify-null-safety"), exported.json());
    }

    private static HttpResponse<String> postMcpAuth(
            HttpClient http,
            String root,
            String sessionId,
            String bearerPat,
            Map<String, Object> body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(root + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearerPat);
        if (sessionId != null) {
            b.header("Mcp-Session-Id", sessionId);
        }
        return http.send(b.POST(HttpRequest.BodyPublishers.ofString(CanonicalJson.write(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void awaitTerminal(AnalysisJobs jobs, UUID jobId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            var v = jobs.get(jobId);
            if (AnalysisJobs.terminal(v.state())) {
                return;
            }
            Thread.sleep(50L);
        }
        fail("Analysis job did not terminate within 15s: " + jobId);
    }

    private static KnowledgeGraph buildWave4FixtureGraph() {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://github.com/acme/wave4-fixture");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("wave4-rev1"));
        var analysisId = AnalysisIdentity.fromCanonicalManifestInputs("wave4-mod");
        String ctxId = analysisId.value();
        var module = ModuleIdentity.from(repo, ".");

        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of(Map.of("identity", module, "path", "."))));
        var modEv = GraphEvidence.capture("module.descriptor", Map.of("identity", module, "path", "."));

        var pkg = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module), EntityKind.PACKAGE,
                JavaSymbolName.packageName("com.acme").canonicalName(), Optional.empty());
        var pkgEv = GraphEvidence.capture("java.declaration", Map.of("entity", pkg, "spelling", "com.acme", "status", "RESOLVED"));
        var type = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module), EntityKind.TYPE,
                JavaSymbolName.topLevelType("com.acme", "OrderService").canonicalName(), Optional.empty());
        var typeEv = GraphEvidence.capture("java.declaration", Map.of("entity", type, "spelling", "OrderService", "status", "RESOLVED"));
        var shapeEv = GraphEvidence.capture("java.type-shape", Map.of("type", type.identity().value(), "kind", "CLASS", "abstractType", false));

        var proxyEv = GraphEvidence.capture("spring.proxy-trap", Map.of(
                "ruleId", "RULE_SELF_INVOCATION_BYPASS",
                "severity", "WARNING",
                "beanClassFqn", "com.acme.OrderService",
                "callerMethod", "placeOrder",
                "targetMethod", "saveAudit",
                "sourceFile", "src/main/java/com/acme/OrderService.java",
                "line", 28,
                "message", "Self-invocation bypasses @Transactional proxy",
                "triggers", List.of("Transactional"),
                "trustTier", "SPRING_SAT"));
        var metaEv = GraphEvidence.capture("spring.metadata-consistency", Map.of(
                "ruleId", "RULE_METADATA_DEPRECATED_KEY",
                "severity", "WARNING",
                "sourceFile", "src/main/resources/application.yml",
                "line", 4,
                "message", "Property server.max-http-header-size is deprecated"));

        return new KnowledgeGraph(
                snap,
                List.of(
                        new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                        new KnowledgeGraph.Context(ctxId, snap, Optional.of(analysisId), manEv.identity())),
                List.of(
                        new KnowledgeGraph.Node(module.value(), ctxId, "MODULE", List.of(modEv.identity())),
                        new KnowledgeGraph.Node(pkg.identity().value(), ctxId, "PACKAGE", List.of(pkgEv.identity())),
                        new KnowledgeGraph.Node(type.identity().value(), ctxId, "TYPE", List.of(typeEv.identity(), shapeEv.identity())),
                        new KnowledgeGraph.Node(ContentDigest.sha256Utf8("proxy-trap-1").value(), ctxId, "SPRING_PROXY_TRAP", List.of(proxyEv.identity()))),
                List.of(new KnowledgeGraph.Edge(
                        KnowledgeGraph.derivedIdentity("contains", List.of(pkg.identity().value(), type.identity().value())),
                        ctxId, "graph.contains", pkg.identity().value(),
                        new KnowledgeGraph.Target(KnowledgeGraph.TargetState.RESOLVED, List.of(type.identity().value()), Optional.empty()),
                        List.of(typeEv.identity()), Optional.empty())),
                List.of(snapEv, manEv, modEv, pkgEv, typeEv, shapeEv, proxyEv, metaEv));
    }
}
