package com.evolution.backend.auth;

import com.evolution.analysis.acquisition.streaming.InventoryEntry;
import com.evolution.analysis.acquisition.streaming.JobJournal;
import com.evolution.analysis.acquisition.streaming.LogicalPath;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.AnalysisIdentity;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.filesystem.FileGraphStore;
import com.evolution.analysis.filesystem.GitHostPolicy;
import com.evolution.analysis.filesystem.PartitionedGraphStore;
import com.evolution.analysis.filesystem.SqliteInventoryStore;
import com.evolution.analysis.filesystem.StreamingContentStore;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.InMemoryGraphStore;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.graph.PartitionedGraphReader;
import com.evolution.backend.analysis.AnalysisJobs;
import com.evolution.backend.analysis.RepositoryConnections;
import com.evolution.backend.analysis.WorkbenchApiMain;
import com.evolution.backend.github.GitHubRestClient;
import com.evolution.backend.github.GitHubTokenBroker;
import com.evolution.backend.github.GitHubWebhookHandler;
import com.evolution.backend.query.ApiLimits;
import com.evolution.backend.query.ArchitectureHttpServer;
import com.evolution.backend.query.ArchitectureQueryApi;
import com.evolution.backend.query.PublishedReports;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class WaveE2MultiUserConcurrencyAndDurabilityTest {

    @Test
    void lockFreePbkdf2AllowsConcurrentReadsAndLoginsWithoutBlocking(@TempDir Path tempDir) throws Exception {
        try (var store = new UserAccountStore(tempDir.resolve("accounts.db"))) {
            var alice = store.register("alice@acme.test", Optional.of("alice"), Optional.of("Alice"),
                    "AlicePass!123".toCharArray());
            store.register("bob@acme.test", Optional.of("bob"), Optional.of("Bob"),
                    "BobPass!123".toCharArray());

            var pool = Executors.newFixedThreadPool(4);
            try {
                var startGate = new CountDownLatch(1);
                var authFutures = new ArrayList<Future<UserAccountStore.Account>>();
                for (int i = 0; i < 4; i++) {
                    final String id = (i % 2 == 0) ? "alice" : "bob";
                    final String pw = (i % 2 == 0) ? "AlicePass!123" : "BobPass!123";
                    authFutures.add(pool.submit(() -> {
                        startGate.await(5, TimeUnit.SECONDS);
                        return store.authenticate(id, pw.toCharArray());
                    }));
                }

                startGate.countDown();
                // Reads & non-blocking queries remain fast even while concurrent 210k PBKDF2 derivations run
                long readStart = System.nanoTime();
                assertTrue(store.hasRegisteredUsers());
                assertTrue(store.findById(alice.userId()).isPresent());
                long readMs = (System.nanoTime() - readStart) / 1_000_000L;
                assertTrue(readMs < 5_000L, "Read path stalled unexpectedly: " + readMs + "ms");

                for (var f : authFutures) {
                    assertNotNull(f.get(15, TimeUnit.SECONDS));
                }

                // Concurrent updateProfile while another authenticate runs
                var authF = pool.submit(() -> store.authenticate("bob", "BobPass!123".toCharArray()));
                var updated = store.updateProfile(alice.userId(), Optional.of("Alice Updated"),
                        Optional.of("AlicePass!123".toCharArray()),
                        Optional.of("AliceNewPass!999".toCharArray()));
                assertEquals("Alice Updated", updated.displayName());
                assertEquals("bob", authF.get(15, TimeUnit.SECONDS).username());
                assertEquals(alice.userId(),
                        store.authenticate("alice", "AliceNewPass!999".toCharArray()).userId());
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void authRateLimiterEnforcesSlidingWindowAndHttp429WithTrustedProxyHeaders(@TempDir Path tempDir) throws Exception {
        // 1. Unit sliding window with deterministic injectable clock
        AtomicLong clock = new AtomicLong(10_000L);
        var limiter = new AuthRateLimiter(1_000L, 3, 2, clock::get);
        assertTrue(limiter.checkIp("192.0.2.10").allowed());
        assertTrue(limiter.checkIp("192.0.2.10").allowed());
        assertTrue(limiter.checkIp("192.0.2.10").allowed());
        var ipBlocked = limiter.checkIp("192.0.2.10");
        assertFalse(ipBlocked.allowed());
        assertTrue(ipBlocked.retryAfterSeconds() >= 1L);

        clock.addAndGet(1_001L);
        assertTrue(limiter.checkIp("192.0.2.10").allowed(), "Sliding window must recover after windowMillis");

        assertTrue(limiter.checkAccount("user@example.test").allowed());
        assertTrue(limiter.checkAccount("USER@example.test").allowed());
        assertFalse(limiter.checkAccount("user@example.test").allowed());

        // 2. End-to-end HTTP 429 + Retry-After + proxy header enforcement
        Path authDir = tempDir.resolve("auth");
        var cfgStore = new GitHubOAuthConfigStore(authDir, k -> null);
        var graphs = new InMemoryGraphStore();
        var reports = new PublishedReports();
        var httpRateLimiter = new AuthRateLimiter(60_000L, 2, 10, System::currentTimeMillis);

        try (var accountStore = new UserAccountStore(authDir.resolve("accounts.db"));
             var sessionStore = new UserSessionStore(Optional.of(tempDir.resolve("sessions.enc")),
                     Optional.of(cfgStore.masterKeyBytes()));
             var broker = new GitHubTokenBroker(k -> null, h -> Optional.empty());
             var jobs = new AnalysisJobs(List.of(), graphs, reports, AnalysisJobs.Limits.defaults())) {
            accountStore.register("alice@acme.test", Optional.of("alice"), Optional.of("Alice"),
                    "AliceStrong!123".toCharArray());
            broker.setMultiUserMode(true);
            var oauthCfg = new GitHubOAuthService.Config(
                    true, "", "", "github.com", GitHubOAuthService.DEFAULT_SCOPES,
                    false, Optional.empty(), Optional.empty(), Optional.empty());
            GitHubRestClient.Transport offlineTransport = (uri, method, headers, body, cancelled) ->
                    new GitHubRestClient.RawResponse(503, Map.of(), new byte[0]);
            var rest = new GitHubRestClient(broker, offlineTransport, URI.create("https://api.github.com"));
            var oauth = new GitHubOAuthService(oauthCfg, sessionStore, offlineTransport, cfgStore, accountStore);
            var authApi = new AuthHttpApi(oauth, rest, ApiLimits.defaults(), () -> false,
                    AuthHttpApi.OidcSsoConfig.fromEnvironment(), httpRateLimiter);
            var connections = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21,
                    tempDir.resolve("m2"), tempDir.resolve("store"), Optional.empty(), "git", new GitHostPolicy());
            var api = ArchitectureQueryApi.withAuth(
                    new ArchitectureQueryApi(graphs, reports, ApiLimits.defaults(), jobs, connections),
                    authApi);

            try (var server = new ArchitectureHttpServer(api, "127.0.0.1", 0, 15_000L, true)) {
                server.start();
                String base = server.uri().toString();
                var client = HttpClient.newHttpClient();

                for (int i = 0; i < 2; i++) {
                    var resp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                                    .header("Content-Type", "application/json")
                                    .header("X-Forwarded-For", "198.51.100.77, 10.0.0.1")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"identifier\":\"alice\",\"password\":\"Wrong!999\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(401, resp.statusCode(), resp.body());
                }

                // 3rd request from same forwarded IP hits 429 RATE_LIMITED with Retry-After header
                var blocked = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                                .header("Content-Type", "application/json")
                                .header("X-Forwarded-For", "198.51.100.77, 10.0.0.1")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"identifier\":\"alice\",\"password\":\"AliceStrong!123\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(429, blocked.statusCode(), blocked.body());
                assertTrue(blocked.body().contains("RATE_LIMITED"));
                assertTrue(blocked.headers().firstValue("Retry-After").isPresent());

                // Different trusted CF-Connecting-IP is not blocked
                var otherIp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                                .header("Content-Type", "application/json")
                                .header("CF-Connecting-IP", "203.0.113.42")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"identifier\":\"alice\",\"password\":\"AliceStrong!123\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, otherIp.statusCode(), otherIp.body());
            }
        }
    }

    @Test
    void concurrencyDefaultsParallelWorkersAndPerUserSetupQuotaIsolateTenants() throws Exception {
        // Raised ApiLimits & AnalysisJobs.Limits defaults
        var jobDefaults = AnalysisJobs.Limits.defaults();
        assertTrue(jobDefaults.workers() >= 2 && jobDefaults.workers() <= 4);
        assertEquals(16, jobDefaults.queued());
        assertEquals(900_000L, jobDefaults.timeoutMillis());

        var customEnv = AnalysisJobs.Limits.fromEnvironment(
                k -> Map.of("EVO_JOB_WORKERS", "3", "EVO_JOB_QUEUED", "20", "EVO_JOB_TIMEOUT_MS", "450000").get(k),
                k -> null);
        assertEquals(3, customEnv.workers());
        assertEquals(20, customEnv.queued());
        assertEquals(450_000L, customEnv.timeoutMillis());

        assertDoesNotThrow(() -> new ApiLimits(65_536, 16_777_216, 32, 100_000, 32, 300_000));
        assertDoesNotThrow(() -> new ApiLimits(65_536, 16_777_216, 32, 100_000, 64, 300_000));
        assertThrows(IllegalArgumentException.class,
                () -> new ApiLimits(65_536, 16_777_216, 32, 100_000, 65, 300_000));

        // 2-worker AnalysisJobs executes two setups simultaneously while holding barrier
        var graphs = new InMemoryGraphStore();
        var reports = new PublishedReports();
        var bothEntered = new CountDownLatch(2);
        var releaseBoth = new CountDownLatch(1);
        var repoA = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/p-a.git");
        var repoB = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/p-b.git");

        AnalysisJobs.Runner barrierRunner = control -> {
            bothEntered.countDown();
            releaseBoth.await(10, TimeUnit.SECONDS);
            return new AnalysisJobs.Outcome(AnalysisJobs.Completion.EMPTY, Optional.empty(), List.of(), List.of(),
                    Optional.empty(), Optional.empty());
        };

        try (var jobs = new AnalysisJobs(List.of(), graphs, reports,
                new AnalysisJobs.Limits(2, 16, 64, 60_000L, 1_000L))) {
            jobs.register(new AnalysisJobs.Registration(
                    new AnalysisJobs.Setup("setup-a", repoA, 21, false, Optional.empty(), Optional.empty()),
                    barrierRunner), "usr_a");
            jobs.register(new AnalysisJobs.Registration(
                    new AnalysisJobs.Setup("setup-b", repoB, 21, false, Optional.empty(), Optional.empty()),
                    barrierRunner), "usr_b");

            jobs.submit("setup-a", "run-a");
            jobs.submit("setup-b", "run-b");
            assertTrue(bothEntered.await(5, TimeUnit.SECONDS), "Two workers must run setups concurrently");
            releaseBoth.countDown();

            // Per-user 32-setup quota: filling usr_a to 32 must NOT block usr_b from registering
            for (int i = 1; i < 32; i++) {
                jobs.register(new AnalysisJobs.Registration(
                        new AnalysisJobs.Setup("quota-a-" + i, repoA, 21, false, Optional.empty(), Optional.empty()),
                        barrierRunner), "usr_a");
            }
            var rejected = assertThrows(AnalysisJobs.Rejected.class, () -> jobs.register(
                    new AnalysisJobs.Registration(
                            new AnalysisJobs.Setup("quota-a-overflow", repoA, 21, false, Optional.empty(), Optional.empty()),
                            barrierRunner),
                    "usr_a"));
            assertEquals("SETUP_CAPACITY", rejected.code());

            assertDoesNotThrow(() -> jobs.register(
                    new AnalysisJobs.Registration(
                            new AnalysisJobs.Setup("quota-b-extra", repoB, 21, false, Optional.empty(), Optional.empty()),
                            barrierRunner),
                    "usr_b"));
        } finally {
            releaseBoth.countDown();
        }
    }

    @Test
    void sqliteConnectionCatalogPersistsPerUserConnectionsAcrossRestartAndMigratesLegacyEntries(@TempDir Path tempDir)
            throws Exception {
        String repoAUrl = "https://github.com/acme/alice-app.git";
        String repoBUrl = "https://github.com/acme/bob-app.git";
        Path legacyRepo = Files.createDirectories(tempDir.resolve("repo-legacy"));
        Path storeRoot = Files.createDirectories(tempDir.resolve("store"));
        Path m2Cache = Files.createDirectories(tempDir.resolve("m2"));

        // Seed legacy SqliteInventoryStore connection entry before opening SQLite ConnectionCatalog
        Path legacyConnDir = storeRoot.resolve("connections");
        var legacyContent = new StreamingContentStore(legacyConnDir.resolve("content"));
        try (var legacyInv = new SqliteInventoryStore(legacyConnDir.resolve("metadata"), legacyContent)) {
            var legacyMap = new LinkedHashMap<String, Object>();
            legacyMap.put("schema", "repository-connection:m8.4-v2");
            legacyMap.put("source", legacyRepo.toString());
            legacyMap.put("policy", null);
            byte[] jsonBytes = CanonicalJson.write(legacyMap).getBytes(StandardCharsets.UTF_8);
            var handle = legacyContent.put(new ByteArrayInputStream(jsonBytes), () -> false);
            legacyInv.entries("connections", List.of(new SqliteInventoryStore.Observation(
                    new InventoryEntry(LogicalPath.utf8("repo-legacy-01"), InventoryEntry.Kind.FILE, "100644",
                            InventoryEntry.Population.UNKNOWN, InventoryEntry.Disposition.ACQUIRED,
                            Optional.of(handle), Optional.empty(), Optional.of("UTF-8"), List.of(), Optional.empty()),
                    "")));
        }

        RequestContext.ActiveRequest aliceCtx = multiUserCtx("usr_alice", "alice");
        RequestContext.ActiveRequest bobCtx = multiUserCtx("usr_bob", "bob");

        String aliceSetupId;
        String bobSetupId;
        // First boot: migrates legacy connection + saves per-user connections for Alice & Bob
        try (var jobs = new AnalysisJobs(List.of(), new InMemoryGraphStore(), new PublishedReports(),
                AnalysisJobs.Limits.defaults())) {
            var conns = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21,
                    m2Cache, storeRoot, Optional.empty());
            assertTrue(Files.isRegularFile(legacyConnDir.resolve("connections.db")),
                    "SQLite connections.db must be initialized on startup");

            var aliceConn = RequestContext.runWith(aliceCtx, () -> conns.connect(repoAUrl, Optional.empty()));
            var bobConn = RequestContext.runWith(bobCtx, () -> conns.connect(repoBUrl, Optional.empty()));
            aliceSetupId = aliceConn.setup();
            bobSetupId = bobConn.setup();
            assertNotEquals(aliceSetupId, bobSetupId);

            assertEquals(List.of(aliceSetupId),
                    RequestContext.runWith(aliceCtx, () -> conns.list().stream().map(RepositoryConnections.Connection::setup).toList()));
            assertEquals(List.of(bobSetupId),
                    RequestContext.runWith(bobCtx, () -> conns.list().stream().map(RepositoryConnections.Connection::setup).toList()));
        }

        // Second boot (simulates restart): both per-user connections & migrated legacy entry survive and stay tenant-isolated
        try (var jobsRestarted = new AnalysisJobs(List.of(), new InMemoryGraphStore(), new PublishedReports(),
                AnalysisJobs.Limits.defaults())) {
            var connsRestarted = new RepositoryConnections(jobsRestarted, Path.of(System.getProperty("java.home")), 21,
                    m2Cache, storeRoot, Optional.empty());

            var aliceList = RequestContext.runWith(aliceCtx, connsRestarted::list);
            var bobList = RequestContext.runWith(bobCtx, connsRestarted::list);
            var localList = connsRestarted.list();

            assertEquals(1, aliceList.size(), "Alice persisted connection must survive restart");
            assertEquals(aliceSetupId, aliceList.getFirst().setup());
            assertEquals(1, bobList.size(), "Bob persisted connection must survive restart");
            assertEquals(bobSetupId, bobList.getFirst().setup());
            assertTrue(localList.stream().anyMatch(c -> "repo-legacy".equals(c.label())),
                    "Migrated legacy connection must be restored for local operator: " + localList);
        }
    }

    @Test
    void lazyGraphPagesPreparesMultipleGraphsConcurrentlyAndWorkbenchGraphsLruHolds8(@TempDir Path tempDir)
            throws Exception {
        var g1 = minimalGraph("g1");
        var g2 = minimalGraph("g2");

        Path pagesDir = tempDir.resolve("pages");
        var pageStore = new PartitionedGraphStore(pagesDir.resolve("graph-pages"));
        var fileWriter = new FileGraphStore(pagesDir, 64_000_000L, GraphJson.StreamLimits.from(GraphJson.Limits.defaults()));
        fileWriter.save(g1);
        fileWriter.save(g2);

        var enteredG1 = new CountDownLatch(1);
        var enteredG2 = new CountDownLatch(1);
        var releaseWorkers = new CountDownLatch(1);

        var lazy = new WorkbenchApiMain.LazyGraphPages(pagesDir, pageStore, id -> {
            if (id.equals(g1.identity())) {
                enteredG1.countDown();
                try {
                    releaseWorkers.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Optional.of(g1);
            }
            if (id.equals(g2.identity())) {
                enteredG2.countDown();
                try {
                    releaseWorkers.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Optional.of(g2);
            }
            return Optional.empty();
        });

        try {
            var reader = lazy.reader(() -> false);
            var p1 = assertThrows(PartitionedGraphReader.IndexPending.class,
                    () -> reader.partitions(g1.identity(), 10, Optional.empty()));
            assertFalse(p1.workerBusy());

            var p2 = assertThrows(PartitionedGraphReader.IndexPending.class,
                    () -> reader.partitions(g2.identity(), 10, Optional.empty()));
            assertFalse(p2.workerBusy(), "Multi-worker LazyGraphPages must accept g2 in parallel without workerBusy=true");

            assertTrue(enteredG1.await(5, TimeUnit.SECONDS));
            assertTrue(enteredG2.await(5, TimeUnit.SECONDS), "g2 preparation must start concurrently while g1 waits");
            releaseWorkers.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                try {
                    var page1 = reader.partitions(g1.identity(), 10, Optional.empty());
                    var page2 = reader.partitions(g2.identity(), 10, Optional.empty());
                    assertNotNull(page1);
                    assertNotNull(page2);
                    break;
                } catch (PartitionedGraphReader.IndexPending ignored) {
                    Thread.sleep(20);
                }
            }
        } finally {
            releaseWorkers.countDown();
            lazy.close();
        }

        // WorkbenchGraphs LRU cache capacity defaults to 8 hot graphs
        assertEquals(8, WorkbenchApiMain.WorkbenchGraphs.DEFAULT_GRAPH_CACHE_SIZE);
        Path lruDir = tempDir.resolve("lru");
        var lruPages = new PartitionedGraphStore(lruDir.resolve("graph-pages"));
        try (var wg = WorkbenchApiMain.createWorkbenchGraphStore(lruDir, lruPages)) {
            var graphs = new ArrayList<KnowledgeGraph>(9);
            for (int i = 0; i < 8; i++) {
                var gi = minimalGraph("lru-" + i);
                graphs.add(gi);
                wg.save(gi);
            }
            for (int i = 0; i < 8; i++) {
                assertTrue(wg.cached(graphs.get(i).identity()).isPresent(),
                        "All 8 graphs must fit in LRU cache: " + i);
            }
            var g8 = minimalGraph("lru-8");
            wg.save(g8);
            assertTrue(wg.cached(g8.identity()).isPresent());
            assertTrue(wg.cached(graphs.get(0).identity()).isEmpty(),
                    "9th graph must evict only the oldest LRU entry while retaining the newest 8");
            for (int i = 1; i < 8; i++) {
                assertTrue(wg.cached(graphs.get(i).identity()).isPresent());
            }
        }
    }

    private static RequestContext.ActiveRequest multiUserCtx(String userId, String username) {
        var user = new AuthenticatedUser(
                userId, username, username, "", username + "@acme.test",
                List.of(), List.of("read:user", "repo"),
                AuthenticatedUser.AuthMethod.LOCAL_PASSWORD, "github.com",
                "csrf-" + userId, System.currentTimeMillis(), 0L);
        return new RequestContext.ActiveRequest(Optional.of("sess-" + userId), user, true, true, h -> Optional.empty());
    }

    private static KnowledgeGraph minimalGraph(String label) {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/" + label + ".git");
        var snap = SnapshotIdentity.from(repo, ContentDigest.sha256Utf8("snap-" + label));
        var analysis = AnalysisIdentity.fromCanonicalManifestInputs("mod-" + label);
        var snapEv = GraphEvidence.capture("repository.snapshot", Map.of("snapshot", snap));
        var manEv = GraphEvidence.capture("analysis.manifest", Map.of("modules", List.of()));
        return new KnowledgeGraph(snap, List.of(
                new KnowledgeGraph.Context(snap.value(), snap, Optional.empty(), snapEv.identity()),
                new KnowledgeGraph.Context(analysis.value(), snap, Optional.of(analysis), manEv.identity())),
                List.of(), List.of(), List.of(snapEv, manEv));
    }
}
