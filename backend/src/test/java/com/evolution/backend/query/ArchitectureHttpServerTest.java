package com.evolution.backend.query;

import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.graph.GraphManifest;
import com.evolution.analysis.graph.GraphStore;
import com.evolution.analysis.graph.InMemoryGraphStore;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.graph.GraphJson;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.evolution.backend.query.ArchitectureQueryApiTest.*;

class ArchitectureHttpServerTest {
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private HttpResponse<String> send(ArchitectureHttpServer server,String method,String route,String media,String body,String... headers) throws Exception {
        var request=HttpRequest.newBuilder(server.uri().resolve(route)).timeout(Duration.ofSeconds(5));
        if (media!=null) request.header("Content-Type",media);
        for(int i=0;i<headers.length;i+=2) request.header(headers[i],headers[i+1]);
        return client.send(request.method(method,HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
    @Test void actualHttpPreservesCanonicalResponseAndDiscoveryAndSecurityHeaders() throws Exception {
        var f=new QueryFixture().node("a").node("b").edge("a","b"); var r=f.request();
        var verifiedGraphs = f.store();
        var api = new ArchitectureQueryApi(new GraphStore() {
            public void save(KnowledgeGraph graph, BooleanSupplier cancelled) { verifiedGraphs.save(graph, cancelled); }
            public Optional<KnowledgeGraph> load(ContentDigest id) { return verifiedGraphs.load(id); }
            public Optional<GraphManifest> manifest(ContentDigest id) {
                throw new IllegalStateException("Graph discovery does not need a semantic replay digest");
            }
        });
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start();
            String input=CanonicalJson.write(Map.of("request",r));
            var result=send(server,"POST",route(r,"summary"),"application/json; charset=UTF-8",input);
            assertEquals(200,result.statusCode());
            assertArrayEquals(api.handle("POST",route(r,"summary"),"application/json",input.getBytes(StandardCharsets.UTF_8),() -> false).body(),result.body().getBytes(StandardCharsets.UTF_8));
            assertEquals("application/json; charset=utf-8",result.headers().firstValue("Content-Type").orElseThrow());
            assertEquals("no-store",result.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("nosniff",result.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertTrue(result.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(200,send(server,"GET","/api/v1",null,"").statusCode());
            var graph=send(server,"GET","/api/v1/graphs/"+r.graph().value(),null,"");
            assertEquals(200, graph.statusCode());
            var data=GraphJson.object(GraphJson.object(GraphJson.read(graph.body(),GraphJson.Limits.defaults())).get("data"));
            assertEquals(r.graph().value(),data.get("graph")); assertEquals(1,GraphJson.array(data.get("contexts")).size());
            assertEquals(200,send(server,"GET","/api/v1",null,"","Origin",server.uri().toString()).statusCode());
        }
    }
    @Test void specificJsonExclusionOverridesAnAcceptWildcard() throws Exception {
        var api=new ArchitectureQueryApi(new QueryFixture().store());
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start();
            assertEquals(406,send(server,"GET","/api/v1",null,"","Accept","application/json;q=0, */*;q=1").statusCode());
        }
    }
    @Test void unsafeOriginsMethodsEncodingsQueriesAndMediaAreRejectedOverHttp() throws Exception {
        var f=new QueryFixture().node("a"); var r=f.request(); var api=new ArchitectureQueryApi(f.store());
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start();
            String input=CanonicalJson.write(Map.of("request",r));
            assertEquals(403,send(server,"GET","/api/v1",null,"","Origin","https://evil.test").statusCode());
            assertEquals(403,send(server,"GET","/api/v1",null,"","Origin","null").statusCode());
            assertEquals(406,send(server,"GET","/api/v1",null,"","Accept","text/html").statusCode());
            assertEquals(415,send(server,"POST",route(r,"summary"),"application/json",input,"Content-Encoding","gzip").statusCode());
            assertEquals(415,send(server,"POST",route(r,"summary"),"text/plain",input).statusCode());
            assertEquals(400,send(server,"GET","/api/v1?unmodeled=value",null,"").statusCode());
            assertEquals(400,send(server,"GET","/api/v1",null,"{}").statusCode());
            var method=send(server,"GET",route(r,"summary"),null,"");
            assertEquals(405,method.statusCode()); assertEquals("POST",method.headers().firstValue("Allow").orElseThrow());
            var head=send(server,"HEAD","/api/v1",null,""); assertEquals(405,head.statusCode()); assertTrue(head.body().isEmpty());
            // A raw socket permits a forged Host control without changing JVM-global HttpClient restrictions.
            try(var socket=new Socket("127.0.0.1",server.uri().getPort())) {
                socket.setSoTimeout(2000);
                socket.getOutputStream().write("GET /api/v1 HTTP/1.1\r\nHost: attacker.test\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                assertTrue(new String(socket.getInputStream().readNBytes(32),StandardCharsets.US_ASCII).startsWith("HTTP/1.1 403"));
            }
        }
    }
    @Test void actualHttpRequestLimitAndServerCloseAreEnforced() throws Exception {
        var f=new QueryFixture().node("a"); var api=new ArchitectureQueryApi(f.store(),new PublishedReports(),new ApiLimits(1024,4096,32,1000,1,5000));
        URI address;
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start(); address=server.uri();
            assertEquals(413,send(server,"POST",route(f.request(),"summary"),"application/json"," ".repeat(1025)).statusCode());
        }
        assertThrows(java.io.IOException.class,() -> client.send(HttpRequest.newBuilder(address.resolve("/api/v1")).timeout(Duration.ofSeconds(2)).build(),HttpResponse.BodyHandlers.discarding()));
    }
    @Test void stalledRequestBodyIsClosedAtTheOperationalDeadline() throws Exception {
        var api=new ArchitectureQueryApi(new QueryFixture().store(),new PublishedReports(),new ApiLimits(1024,4096,32,1000,1,100));
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start();
            try(var socket=new Socket("127.0.0.1",server.uri().getPort())) {
                socket.setSoTimeout(2000);
                String head="POST /api/v1/graphs/"+com.evolution.analysis.contract.common.ContentDigest.sha256Utf8("anything").value()+"/queries/summary HTTP/1.1\r\nHost: 127.0.0.1:"+server.uri().getPort()+"\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n";
                socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
                assertEquals(-1,socket.getInputStream().read());
            }
            // The stopped body reader released its request slot.
            assertEquals(200,send(server,"GET","/api/v1",null,"").statusCode());
        }
    }
    @Test void staticWebAssetsAreServedForNonApiRoutes() throws Exception {
        var api=new ArchitectureQueryApi(new QueryFixture().store());
        try(var server=new ArchitectureHttpServer(api,0)) {
            server.start();
            var index=send(server,"GET","/",null,"");
            assertEquals(200,index.statusCode());
            assertEquals("text/html; charset=utf-8",index.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(index.body().contains("Evo Architecture Workbench"));
            assertTrue(index.body().contains("<meta name=\"description\""));
            assertTrue(index.body().contains("https://github.com/hoangnguyen1007/AI-native-verified-software-evolution"));
            assertEquals("strict-origin-when-cross-origin",
                    index.headers().firstValue("Referrer-Policy").orElseThrow());
            var csp=index.headers().firstValue("Content-Security-Policy").orElseThrow();
            assertTrue(csp.contains("script-src 'self'")); assertTrue(csp.contains("connect-src 'self'"));
            assertFalse(csp.contains("https:")); assertFalse(index.body().contains("onclick="));
            assertFalse(index.body().contains("fonts.googleapis.com"));
            assertFalse(index.body().contains("cytoscape-3.30.2.min.js"));
            for (var asset : List.of("/styles.css","/app.js","/model.js","/architecture-chat.js","/architecture-chat.css",
                    "/onboarding-tour.js","/onboarding-tour.css","/vendor/cytoscape-3.30.2.min.js")) {
                assertEquals(200,send(server,"GET",asset,null,"").statusCode(),asset);
                var head=send(server,"HEAD",asset,null,""); assertEquals(200,head.statusCode()); assertTrue(head.body().isEmpty());
            }

            var logo=send(server,"GET","/logo.svg",null,"");
            assertEquals(200,logo.statusCode());
            assertEquals("image/svg+xml",logo.headers().firstValue("Content-Type").orElseThrow());

            for (var family : List.of("newsreader", "source-sans-3")) {
                for (var subset : List.of("latin", "vietnamese")) {
                    var font = send(server, "HEAD", "/fonts/" + family + "-" + subset + ".woff2", null, "");
                    assertEquals(200, font.statusCode());
                    assertEquals("font/woff2", font.headers().firstValue("Content-Type").orElseThrow());
                }
            }

            var missing=send(server,"GET","/non-existent-file.xyz",null,"");
            assertEquals(404,missing.statusCode());

            var postRoot=send(server,"POST","/","text/plain","hello");
            assertEquals(405,postRoot.statusCode());
            assertEquals("GET, HEAD",postRoot.headers().firstValue("Allow").orElseThrow());
        }
    }

    @Test void cspAllowsGitHubAvatarsOnlyWhenOAuthOrMultiUserEnabled() throws Exception {
        var store = new QueryFixture().store();
        var transport = (com.evolution.backend.github.GitHubRestClient.Transport) (u, m, h, b, c) ->
                new com.evolution.backend.github.GitHubRestClient.RawResponse(404, Map.of(), new byte[0]);
        try (var sessions = new com.evolution.backend.auth.UserSessionStore()) {
            // Single-operator mode without OAuth client ID keeps strict zero-https: CSP
            var localCfg = new com.evolution.backend.auth.GitHubOAuthService.Config(
                    false, "", "", "github.com", com.evolution.backend.auth.GitHubOAuthService.DEFAULT_SCOPES,
                    false, Optional.empty(), Optional.empty(), Optional.empty());
            var localAuth = new com.evolution.backend.auth.AuthHttpApi(
                    new com.evolution.backend.auth.GitHubOAuthService(localCfg, sessions, transport),
                    null, ApiLimits.defaults());
            try (var server = new ArchitectureHttpServer(
                    ArchitectureQueryApi.withAuth(new ArchitectureQueryApi(store), localAuth), 0)) {
                server.start();
                String csp = send(server, "GET", "/", null, "").headers().firstValue("Content-Security-Policy").orElseThrow();
                assertFalse(csp.contains("https:"), "Local offline mode must not allow https: origins in CSP: " + csp);
                assertTrue(csp.contains("img-src 'self' data:;"));
            }

            // Multi-user mode explicitly allows GitHub avatars in img-src while keeping script-src/connect-src strictly 'self'
            var multiCfg = new com.evolution.backend.auth.GitHubOAuthService.Config(
                    true, "", "", "github.com", com.evolution.backend.auth.GitHubOAuthService.DEFAULT_SCOPES,
                    false, Optional.empty(), Optional.empty(), Optional.empty());
            var multiAuth = new com.evolution.backend.auth.AuthHttpApi(
                    new com.evolution.backend.auth.GitHubOAuthService(multiCfg, sessions, transport),
                    null, ApiLimits.defaults());
            try (var server = new ArchitectureHttpServer(
                    ArchitectureQueryApi.withAuth(new ArchitectureQueryApi(store), multiAuth), 0)) {
                server.start();
                String csp = send(server, "GET", "/", null, "").headers().firstValue("Content-Security-Policy").orElseThrow();
                assertTrue(csp.contains("img-src 'self' data: https://avatars.githubusercontent.com;"), csp);
                assertTrue(csp.contains("script-src 'self'"));
                assertTrue(csp.contains("connect-src 'self'"));
            }
        }
    }
    @Test void staticAssetsAndControlRoutesStayResponsiveWhileGraphSlotsAreOccupied() throws Exception {
        var f = new QueryFixture().node("a");
        var slowStore = new GraphStore() {
            final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(2);
            final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            public void save(KnowledgeGraph graph, BooleanSupplier cancelled) { f.store().save(graph, cancelled); }
            public Optional<KnowledgeGraph> load(ContentDigest id) {
                entered.countDown();
                try { release.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                return f.store().load(id);
            }
        };
        var api = new ArchitectureQueryApi(slowStore, new PublishedReports(), new ApiLimits(65_536, 16_777_216, 32, 100_000, 4, 10_000));
        try (var server = new ArchitectureHttpServer(api, 0)) {
            server.start();
            var r = f.request();
            String input = CanonicalJson.write(Map.of("request", r));
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var f1 = pool.submit(() -> send(server, "POST", route(r, "summary"), "application/json", input));
                var f2 = pool.submit(() -> send(server, "POST", route(r, "summary"), "application/json", input));
                assertTrue(slowStore.entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(200, send(server, "GET", "/app.js", null, "").statusCode());
                assertEquals(200, send(server, "GET", "/api/v1", null, "").statusCode());
                slowStore.release.countDown();
                assertEquals(200, f1.get(5, java.util.concurrent.TimeUnit.SECONDS).statusCode());
                assertEquals(200, f2.get(5, java.util.concurrent.TimeUnit.SECONDS).statusCode());
            } finally {
                slowStore.release.countDown();
                pool.shutdownNow();
            }
        }
    }

    @Test void bindHostTrustProxyHeadersAndWorkbenchLaunchOptionsSupportLocalAndPaasDeploy() {
        assertEquals("127.0.0.1", ArchitectureHttpServer.bindHostFromEnvironment(k -> null, k -> null));
        assertEquals("0.0.0.0", ArchitectureHttpServer.bindHostFromEnvironment(
                Map.of("EVO_BIND_HOST", "0.0.0.0")::get, k -> null));
        assertEquals("127.0.0.1", ArchitectureHttpServer.bindHostFromEnvironment(
                Map.of("EVO_BIND_HOST", "0.0.0.0")::get,
                Map.of("evo.http.bindHost", "127.0.0.1")::get));

        assertFalse(ArchitectureHttpServer.trustProxyHeadersFromEnvironment(k -> null, k -> null));
        assertTrue(ArchitectureHttpServer.trustProxyHeadersFromEnvironment(
                Map.of("EVO_TRUST_PROXY_HEADERS", "true")::get, k -> null));
        assertTrue(ArchitectureHttpServer.trustProxyHeadersFromEnvironment(
                Map.of("EVO_TRUST_PROXY_HEADERS", "1")::get, k -> null));
        assertFalse(ArchitectureHttpServer.trustProxyHeadersFromEnvironment(
                Map.of("EVO_TRUST_PROXY_HEADERS", "true")::get,
                Map.of("evo.http.trustProxyHeaders", "false")::get));

        String[] baseArgs = {"src", "urn:evo:demo:app", "jdk", "21", "m2", "store"};
        var defaults = com.evolution.backend.analysis.WorkbenchApiMain.parseLaunchOptions(baseArgs, k -> null, k -> null);
        assertEquals("127.0.0.1", defaults.bindHost());
        assertEquals(8080, defaults.port());
        assertEquals("urn:evo:demo:app", defaults.coordinate());
        assertEquals(21, defaults.release());

        var paas = com.evolution.backend.analysis.WorkbenchApiMain.parseLaunchOptions(
                baseArgs, Map.of("EVO_BIND_HOST", "0.0.0.0", "PORT", "9091")::get, k -> null);
        assertEquals("0.0.0.0", paas.bindHost());
        assertEquals(9091, paas.port());

        String[] flagArgs = {"--host", "0.0.0.0", "--port=9443", "src", "urn:evo:demo:app", "jdk", "21", "m2", "store"};
        var explicitFlags = com.evolution.backend.analysis.WorkbenchApiMain.parseLaunchOptions(
                flagArgs, Map.of("PORT", "9091")::get, k -> null);
        assertEquals("0.0.0.0", explicitFlags.bindHost());
        assertEquals(9443, explicitFlags.port());
        assertEquals("urn:evo:demo:app", explicitFlags.coordinate());
        assertEquals(21, explicitFlags.release());
    }

    @Test void cloudflareTunnelForwardedProtoHostPreservesSameOriginAndBlocksForeignOrigin() throws Exception {
        var f = new QueryFixture().node("a").node("b").edge("a", "b");
        var api = new ArchitectureQueryApi(f.store(), new PublishedReports(), ApiLimits.defaults());
        try (var server = new ArchitectureHttpServer(api, "127.0.0.1", 0, 15_000L, true)) {
            server.start();
            int port = server.uri().getPort();

            String sameOriginResp = rawHttpGet(port, "/api/v1/health",
                    "Host: demo-evo.trycloudflare.com\r\n"
                            + "X-Forwarded-Proto: https\r\n"
                            + "Origin: https://demo-evo.trycloudflare.com\r\n");
            assertTrue(sameOriginResp.startsWith("HTTP/1.1 200 "), sameOriginResp);

            String foreignOriginResp = rawHttpGet(port, "/api/v1/health",
                    "Host: demo-evo.trycloudflare.com\r\n"
                            + "X-Forwarded-Proto: https\r\n"
                            + "Origin: https://evil.example\r\n");
            assertTrue(foreignOriginResp.startsWith("HTTP/1.1 403 "), foreignOriginResp);
            assertTrue(foreignOriginResp.contains("FORBIDDEN_ORIGIN"), foreignOriginResp);

            String missingProtoResp = rawHttpGet(port, "/api/v1/health",
                    "Host: demo-evo.trycloudflare.com\r\n");
            assertTrue(missingProtoResp.startsWith("HTTP/1.1 403 "), missingProtoResp);
            assertTrue(missingProtoResp.contains("FORBIDDEN_ORIGIN"), missingProtoResp);
        }
    }

    @Test void submitAnalysisJobWithRefAcceptsAnalysisProfileAliasAndRejectsConflicts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmpDir) throws Exception {
        var repoDir = java.nio.file.Files.createDirectory(tmpDir.resolve("sample-repo"));
        java.nio.file.Files.writeString(repoDir.resolve("README.md"), "# Sample\n");
        var store = new InMemoryGraphStore();
        var reports = new PublishedReports();
        var jobs = new com.evolution.backend.analysis.AnalysisJobs(
                List.of(), store, reports, new com.evolution.backend.analysis.AnalysisJobs.Limits(1, 1, 4, 30_000, 100));
        var connections = new com.evolution.backend.analysis.RepositoryConnections(
                jobs, java.nio.file.Path.of(System.getProperty("java.home")), 21,
                tmpDir.resolve("m2"), tmpDir.resolve("state"), Optional.empty());
        var conn = connections.connect(repoDir.toString(), Optional.empty());
        var api = new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs, connections);
        try {
            var okResp = api.handle("POST", "/api/v1/analysis/jobs", "application/json",
                    CanonicalJson.write(Map.of(
                            "setup", conn.setup(),
                            "idempotencyKey", "alias-key-1",
                            "mode", "FAST_ARCHITECTURE",
                            "analysisProfile", "FAST_ARCHITECTURE",
                            "projectionProfile", "strict")).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(202, okResp.status(), () -> new String(okResp.body(), StandardCharsets.UTF_8));

            var conflictResp = api.handle("POST", "/api/v1/analysis/jobs", "application/json",
                    CanonicalJson.write(Map.of(
                            "setup", conn.setup(),
                            "idempotencyKey", "conflict-key-2",
                            "mode", "FULL",
                            "analysisProfile", "FAST_ARCHITECTURE",
                            "projectionProfile", "strict")).getBytes(StandardCharsets.UTF_8),
                    () -> false);
            assertEquals(400, conflictResp.status(), () -> new String(conflictResp.body(), StandardCharsets.UTF_8));
            assertTrue(new String(conflictResp.body(), StandardCharsets.UTF_8).contains("INVALID_REQUEST"));
        } finally {
            jobs.close();
        }
    }

    @Test void mcpAllowsTrustedProxyOriginAndStaticAssetsServeGzipAndEtag() throws Exception {
        var f = new QueryFixture().node("a").node("b").edge("a", "b");
        var api = new ArchitectureQueryApi(f.store(), new PublishedReports(), ApiLimits.defaults());
        try (var server = new ArchitectureHttpServer(api, "127.0.0.1", 0, 15_000L, true)) {
            server.start();
            int port = server.uri().getPort();

            String mcpInitBody = CanonicalJson.write(Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-11-25",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "wave-a-test", "version", "1.0"))));
            String proxyMcpOk = rawHttpPost(port, "/mcp",
                    "Host: evoarch.tech\r\n"
                            + "X-Forwarded-Proto: https\r\n"
                            + "Origin: https://evoarch.tech\r\n"
                            + "Accept: application/json, text/event-stream\r\n"
                            + "Content-Type: application/json\r\n",
                    mcpInitBody);
            assertTrue(proxyMcpOk.startsWith("HTTP/1.1 200 "), proxyMcpOk);

            String proxyMcpEvil = rawHttpPost(port, "/mcp",
                    "Host: evoarch.tech\r\n"
                            + "X-Forwarded-Proto: https\r\n"
                            + "Origin: https://evil.example\r\n"
                            + "Accept: application/json, text/event-stream\r\n"
                            + "Content-Type: application/json\r\n",
                    mcpInitBody);
            assertTrue(proxyMcpEvil.startsWith("HTTP/1.1 403 "), proxyMcpEvil);
            assertTrue(proxyMcpEvil.contains("FORBIDDEN_ORIGIN"), proxyMcpEvil);

            var staticReq = HttpRequest.newBuilder(server.uri().resolve("/model.js"))
                    .header("Accept-Encoding", "gzip")
                    .GET().build();
            var staticResp = client.send(staticReq, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, staticResp.statusCode());
            assertEquals("gzip", staticResp.headers().firstValue("Content-Encoding").orElse(""));
            String etag = staticResp.headers().firstValue("ETag").orElseThrow();
            assertEquals("public, max-age=300, must-revalidate",
                    staticResp.headers().firstValue("Cache-Control").orElse(""));
            try (var gzis = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(staticResp.body()))) {
                String js = new String(gzis.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(js.contains("formatPlainSpringCondition"));
            }

            var notModifiedReq = HttpRequest.newBuilder(server.uri().resolve("/model.js"))
                    .header("If-None-Match", etag)
                    .GET().build();
            var notModifiedResp = client.send(notModifiedReq, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(304, notModifiedResp.statusCode());
            assertEquals(0, notModifiedResp.body().length);

            var jsonGzipReq = HttpRequest.newBuilder(server.uri().resolve("/api/v1"))
                    .header("Accept-Encoding", "gzip")
                    .GET().build();
            var jsonGzipResp = client.send(jsonGzipReq, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, jsonGzipResp.statusCode());
            assertEquals("no-store", jsonGzipResp.headers().firstValue("Cache-Control").orElse(""));
            assertEquals("gzip", jsonGzipResp.headers().firstValue("Content-Encoding").orElse(""));
            try (var gzis = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(jsonGzipResp.body()))) {
                String json = new String(gzis.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(json.contains("\"apiVersion\""));
            }
        }
    }

    private static String rawHttpPost(int port, String path, String headers, String body) throws Exception {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            String req = "POST " + path + " HTTP/1.1\r\n" + headers
                    + "Content-Length: " + bodyBytes.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(bodyBytes);
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test void onlineModeHardeningAndRedosAndGeminiStartupWorkSafely(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmpDir) throws Exception {
        // 1. GeminiNativeAdapter must build ArchitectureChatModel without throwing IllegalArgumentException
        var geminiEnv = Map.of(
                "EVO_ARCH_CHAT_PROVIDER", "gemini",
                "EVO_ARCH_CHAT_ENDPOINT", "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash",
                "EVO_ARCH_CHAT_MODEL", "gemini-2.5-flash",
                "EVO_ARCH_CHAT_API_KEY", "AIza-test-dummy-key",
                "EVO_ARCH_CHAT_ALLOW_REMOTE", "true");
        var geminiRegistry = com.evolution.backend.query.llm.LlmConfigRegistry.fromLookups(
                k -> null, geminiEnv::get);
        var geminiApi = ArchitectureQueryApi.withLlmRegistry(
                new ArchitectureQueryApi(new QueryFixture().store(), new PublishedReports(), ApiLimits.defaults()),
                geminiRegistry);
        assertNotNull(geminiApi);

        // 2. CapturedFileIndex ReDoS guard aborts catastrophic backtracking cleanly
        var repo = com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate("https://example.test/redos.git");
        var snap = com.evolution.analysis.contract.identity.SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("redos-snap"));
        var snapEv = com.evolution.analysis.graph.GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        byte[] evilBytes = ("a".repeat(160) + "!").getBytes(StandardCharsets.UTF_8);
        var fileEv = com.evolution.analysis.graph.GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", "src/Evil.java", "contentDigest", ContentDigest.sha256(evilBytes).value()),
                "size", evilBytes.length,
                "bytesBase64", Base64.getEncoder().encodeToString(evilBytes)));
        var srcGraph = new KnowledgeGraph(snap,
                List.of(new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity())),
                List.of(new KnowledgeGraph.Node(KnowledgeGraph.derivedIdentity("source-doc", List.of("src/Evil.java")),
                        snap.value(), "SOURCE_DOCUMENT", List.of(fileEv.identity()))),
                List.of(),
                List.of(snapEv, fileEv));
        var index = CapturedFileIndex.forGraph(srcGraph);
        var searchRes = index.search(srcGraph, "(a+a+)+b", true, null, null, 10,
                () -> com.evolution.analysis.query.ArchitectureQuery.StopReason.NONE);
        assertTrue(searchRes.truncated(), "Catastrophic backtracking regex must hit op budget and truncate cleanly");
        assertTrue(searchRes.matches().isEmpty());

        // 3. --online mode security hardening: blocks sandbox, strips /mcp/setup paths, requires auth on /mcp,
        //    blocks anonymous /auth/github/setup, and assigns MEMBER (not ADMIN) to first web registrant.
        var store = new InMemoryGraphStore();
        var reports = new PublishedReports();
        var jobs = new com.evolution.backend.analysis.AnalysisJobs(
                List.of(), store, reports, new com.evolution.backend.analysis.AnalysisJobs.Limits(1, 1, 4, 30_000, 100));
        var onlineConns = new com.evolution.backend.analysis.RepositoryConnections(
                jobs, java.nio.file.Path.of(System.getProperty("java.home")), 21,
                tmpDir.resolve("m2"), tmpDir.resolve("state"), Optional.empty(),
                "git", new com.evolution.analysis.filesystem.GitHostPolicy(), Optional.empty(), true);
        try (var accountStore = new com.evolution.backend.auth.UserAccountStore(tmpDir.resolve("accounts.db"));
             var sessionStore = new com.evolution.backend.auth.UserSessionStore()) {
            var oauthCfg = new com.evolution.backend.auth.GitHubOAuthService.Config(
                    false, "", "", "github.com",
                    com.evolution.backend.auth.GitHubOAuthService.DEFAULT_SCOPES, false,
                    Optional.empty(), Optional.empty(), Optional.empty());
            var tokenBroker = new com.evolution.backend.github.GitHubTokenBroker(k -> null, h -> Optional.empty());
            com.evolution.backend.github.GitHubRestClient.Transport noopTransport =
                    (uri, method, headers, body, cancelled) -> new com.evolution.backend.github.GitHubRestClient.RawResponse(404, Map.of(), new byte[0]);
            var rest = new com.evolution.backend.github.GitHubRestClient(
                    tokenBroker, noopTransport, URI.create("https://api.github.com"));
            var oauth = new com.evolution.backend.auth.GitHubOAuthService(
                    oauthCfg, sessionStore, noopTransport, null, accountStore);
            var authApi = new com.evolution.backend.auth.AuthHttpApi(oauth, rest, ApiLimits.defaults())
                    .withOnlineMode(true);
            var onlineApi = ArchitectureQueryApi.withAuth(
                    new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs, onlineConns), authApi);

            try (var server = new ArchitectureHttpServer(onlineApi, 0)) {
                server.start();

                var htmlResp = send(server, "GET", "/", null, "");
                assertEquals(200, htmlResp.statusCode());
                assertEquals("no-cache", htmlResp.headers().firstValue("Cache-Control").orElse(""));

                var sandboxGet = send(server, "GET", "/api/v1/repairs/sandbox/setup", null, "");
                assertEquals(403, sandboxGet.statusCode(), sandboxGet.body());
                assertTrue(sandboxGet.body().contains("ONLINE_MODE_FORBIDDEN"), sandboxGet.body());

                var sandboxProbe = send(server, "POST", "/api/v1/repairs/sandbox/probe", "application/json", "{}");
                assertEquals(403, sandboxProbe.statusCode(), sandboxProbe.body());
                assertTrue(sandboxProbe.body().contains("ONLINE_MODE_FORBIDDEN"), sandboxProbe.body());

                var applyPreview = send(server, "POST",
                        "/api/v1/repairs/sha256:0000000000000000000000000000000000000000000000000000000000000000/apply/preview",
                        "application/json", "{}");
                assertEquals(403, applyPreview.statusCode(), applyPreview.body());
                assertTrue(applyPreview.body().contains("ONLINE_MODE_FORBIDDEN"), applyPreview.body());

                var applyConfirm = send(server, "POST",
                        "/api/v1/repairs/sha256:0000000000000000000000000000000000000000000000000000000000000000/apply/confirm",
                        "application/json", "{}");
                assertEquals(403, applyConfirm.statusCode(), applyConfirm.body());
                assertTrue(applyConfirm.body().contains("ONLINE_MODE_FORBIDDEN"), applyConfirm.body());

                var mcpSetup = send(server, "GET", "/api/v1/mcp/setup", null, "");
                assertEquals(200, mcpSetup.statusCode(), mcpSetup.body());
                assertFalse(mcpSetup.body().contains("resolvedJarPath"), mcpSetup.body());
                assertFalse(mcpSetup.body().contains("storeDir"), mcpSetup.body());
                assertFalse(mcpSetup.body().contains("\"stdio\""), mcpSetup.body());

                var unauthMcp = send(server, "POST", "/mcp", "application/json",
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
                        "Accept", "application/json, text/event-stream");
                assertEquals(401, unauthMcp.statusCode(), unauthMcp.body());

                var anonGhSetup = send(server, "POST", "/api/v1/auth/github/setup", "application/json",
                        "{\"clientId\":\"abc\"}");
                assertEquals(401, anonGhSetup.statusCode(), anonGhSetup.body());

                var unauthScip = send(server, "POST",
                        "/api/v1/graphs/sha256:0000000000000000000000000000000000000000000000000000000000000000/scip/ingest",
                        "application/json", "{}");
                assertEquals(401, unauthScip.statusCode(), unauthScip.body());
                assertTrue(unauthScip.body().contains("AUTH_REQUIRED"), unauthScip.body());

                var firstReg = send(server, "POST", "/api/v1/auth/register", "application/json",
                        "{\"email\":\"visitor@example.com\",\"password\":\"Str0ngDemoPass!\"}");
                assertEquals(201, firstReg.statusCode(), firstReg.body());
                assertTrue(firstReg.body().contains("\"role\":\"MEMBER\""), firstReg.body());
                assertFalse(firstReg.body().contains("\"role\":\"ADMIN\""), firstReg.body());
            }
        } finally {
            jobs.close();
        }
    }

    @Test void p1CiWorkflowMcpPromptAndTimeoutResilienceGuardWorkCorrectly() {
        var wf = com.evolution.backend.github.GitHubCiWorkflowGenerator.generate(null, "main", true, 80);
        assertTrue(wf.yaml().contains("scan ."), wf.yaml());
        assertTrue(wf.yaml().contains("arch-score --json"), wf.yaml());
        assertTrue(wf.yaml().contains("export sarif --out .evo-out/evo-architecture.sarif"), wf.yaml());
        assertFalse(wf.yaml().contains("--source "), wf.yaml());
        assertFalse(wf.yaml().contains("--sarif-out"), wf.yaml());

        var prompt = com.evolution.backend.query.mcp.McpToolDispatcher.getPrompt(
                Map.of("name", "audit-pr-cascading-risk"));
        assertTrue(String.valueOf(prompt).contains("get_architecture_score"), String.valueOf(prompt));

        var repo = com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate("https://example.test/timeout.git");
        var docId = com.evolution.analysis.contract.identity.SourceDocumentIdentity.from(repo, "src/Svc.java");
        var d = ContentDigest.sha256Utf8("svc");

        String safeOptionalAndThreadLocal = """
                package com.acme;
                import java.util.Optional;
                public class Svc {
                    private final ThreadLocal<String> tl = new ThreadLocal<>();
                    public String read(Optional<String> opt) {
                        String a = opt.get();
                        String b = tl.get();
                        return a + b;
                    }
                }
                """;
        var safeFile = new RepairSource.File("src/Svc.java", d, d, safeOptionalAndThreadLocal, true, ".",
                com.evolution.analysis.contract.source.SourceClassification.MAIN, List.of(new FindingDiagnosis.Citation(d, "ctx", d, "src", "src/Svc.java",
                new com.evolution.analysis.contract.source.SourceSpan(docId, 5, 1, 9, 5), d)));
        var safeOut = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE,
                safeFile,
                JavaRepairSyntax.parse(safeOptionalAndThreadLocal, JavaRepairSyntax.defaultProfile()));
        assertTrue(safeOut.isEmpty(), "Optional.get() and ThreadLocal.get() must never become timed Future.get(): " + safeOut);

        String futureCode = """
                package com.acme;
                import java.util.concurrent.CompletableFuture;
                public class Svc {
                    public String fetch(CompletableFuture<String> future) throws Exception {
                        return future.get();
                    }
                }
                """;
        var futureFile = new RepairSource.File("src/Svc.java", d, d, futureCode, true, ".",
                com.evolution.analysis.contract.source.SourceClassification.MAIN, List.of(new FindingDiagnosis.Citation(d, "ctx", d, "src", "src/Svc.java",
                new com.evolution.analysis.contract.source.SourceSpan(docId, 4, 1, 6, 5), d)));
        var futureOut = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE,
                futureFile,
                JavaRepairSyntax.parse(futureCode, JavaRepairSyntax.defaultProfile()));
        assertFalse(futureOut.isEmpty(), "CompletableFuture.get() must receive bounded timeout");
        assertTrue(futureOut.getFirst().contains("future.get(3L, TimeUnit.SECONDS)"), futureOut.getFirst());
    }

    @Test void hstsIsAddedForTrustedHttpsProxyAndPublicDemoProtectsConnectedRepos(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        var f = new QueryFixture().node("a");
        var baseApi = new ArchitectureQueryApi(f.store());
        try (var server = new ArchitectureHttpServer(baseApi, "127.0.0.1", 0, 15_000L, true)) {
            server.start();
            String raw = rawHttpGet(server.uri().getPort(), "/",
                    "Host: demo.example.test\r\nX-Forwarded-Proto: https\r\n");
            String rawLower = raw.toLowerCase(Locale.ROOT);
            assertTrue(rawLower.contains("strict-transport-security: max-age=31536000"), raw);
            assertTrue(rawLower.contains("referrer-policy: strict-origin-when-cross-origin"), raw);
        }

        var store = new InMemoryGraphStore();
        var reports = new PublishedReports();
        try (var jobs = new com.evolution.backend.analysis.AnalysisJobs(
                List.of(), store, reports,
                new com.evolution.backend.analysis.AnalysisJobs.Limits(1, 2, 8, 60_000, 100))) {
            var connections = new com.evolution.backend.analysis.RepositoryConnections(
                    jobs, java.nio.file.Path.of(System.getProperty("java.home")), 21,
                    tempDir.resolve("cache"), tempDir.resolve("conn"), Optional.empty(), "git",
                    new com.evolution.analysis.filesystem.GitHostPolicy(), Optional.empty(), true);
            var protectedApi = ArchitectureQueryApi.withProtectConnectedRepositories(
                    new ArchitectureQueryApi(store, reports, ApiLimits.defaults(), jobs, connections),
                    true);
            var capsResp = protectedApi.handle("GET", "/api/v1", null, new byte[0], () -> false);
            assertEquals(200, capsResp.status());
            String capsBody = new String(capsResp.body(), StandardCharsets.UTF_8);
            assertTrue(capsBody.contains("\"protectConnectedRepositories\":true"), capsBody);

            var delResp = protectedApi.handle("DELETE", "/api/v1/analysis/connections/demo", null, new byte[0], () -> false);
            assertEquals(403, delResp.status());
            assertTrue(new String(delResp.body(), StandardCharsets.UTF_8).contains("DEMO_REPO_PROTECTED"));
        }
    }

    private static String rawHttpGet(int port, String path, String headers) throws Exception {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            String req = "GET " + path + " HTTP/1.1\r\n" + headers + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
