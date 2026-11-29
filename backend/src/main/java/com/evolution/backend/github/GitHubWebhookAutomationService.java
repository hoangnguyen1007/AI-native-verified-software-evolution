package com.evolution.backend.github;

import com.evolution.analysis.assessment.v2.ArchitectureAssessmentV2Service;
import com.evolution.analysis.assessment.v2.ArchitectureScoreModelV2;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.graph.GraphStore;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.metrics.ArchitectureMetric;
import com.evolution.analysis.metrics.ArchitectureMetricsService;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.analysis.query.projection.TarjanSccAnalyzer;
import com.evolution.backend.analysis.AnalysisJobs;
import com.evolution.backend.analysis.AnalysisMode;
import com.evolution.backend.analysis.RepositoryConnections;
import com.evolution.backend.query.Wave3QueryHelpers;
import com.evolution.backend.query.repair.PreEditConfigGate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Passive asynchronous GitHub PR-gate automation engine ({@code U4.1}).
 *
 * <p>Triggered by {@link GitHubWebhookHandler} on actionable {@code pull_request} events and
 * human {@code /evo analyze|score|repair} ChatOps commands. Enforces {@code I1} (passive
 * {@code --build=off} analysis only), bounded queue/executor isolation, and idempotent PR
 * comment summaries ({@code <!-- evo-architecture-pr-gate -->}).
 */
public final class GitHubWebhookAutomationService implements GitHubWebhookHandler.AutomationTrigger, AutoCloseable {
    public static final String PR_GATE_MARKER = "<!-- evo-architecture-pr-gate -->";
    private static final int WORKER_THREADS = 2;
    private static final int QUEUE_CAPACITY = 32;
    private static final long JOB_WAIT_TIMEOUT_MS = 180_000L;

    public record PrGateSummary(
            String repository,
            int pullNumber,
            String headSha,
            String analysisMode,
            String graphDigest,
            Optional<BigDecimal> scoreV2,
            Optional<BigDecimal> scoreDelta,
            int sccCycleCount,
            int springMayCount,
            int proxyTrapCount,
            int failCloseChainCount,
            int retryStormCount,
            boolean configOnlyResolution,
            String configOnlyHint,
            int gapCount,
            String chatOpsCommand) {
    }

    private final AnalysisJobs jobs;
    private final RepositoryConnections connections;
    private final GraphStore graphs;
    private final GitHubRestClient restClient;
    private final GitHubPrDiffService prDiffService;
    private final AnalysisMode analysisMode;
    private final boolean autoReplyEnabled;
    private final ExecutorService executor;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<CompletableFuture<Map<String, Object>>> lastTask = new AtomicReference<>();

    public GitHubWebhookAutomationService(
            AnalysisJobs jobs,
            RepositoryConnections connections,
            GraphStore graphs,
            GitHubRestClient restClient,
            GitHubPrDiffService prDiffService,
            AnalysisMode analysisMode,
            boolean autoReplyEnabled) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.connections = Objects.requireNonNull(connections, "connections");
        this.graphs = Objects.requireNonNull(graphs, "graphs");
        this.restClient = restClient;
        this.prDiffService = prDiffService;
        this.analysisMode = analysisMode == null ? AnalysisMode.FAST_ARCHITECTURE : analysisMode;
        this.autoReplyEnabled = autoReplyEnabled;
        this.executor = new ThreadPoolExecutor(
                WORKER_THREADS,
                WORKER_THREADS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "evo-webhook-automation");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static AnalysisMode modeFromEnvironment() {
        return modeFromEnvironment(System::getenv, System::getProperty);
    }

    public static AnalysisMode modeFromEnvironment(Function<String, String> env, Function<String, String> props) {
        String raw = props.apply("evo.github.webhook.analysisMode");
        if (raw == null || raw.isBlank()) {
            raw = env.apply("EVO_WEBHOOK_ANALYSIS_MODE");
        }
        if (raw == null || raw.isBlank()) {
            return AnalysisMode.FAST_ARCHITECTURE;
        }
        try {
            return AnalysisMode.parse(raw.strip());
        } catch (IllegalArgumentException ignored) {
            return AnalysisMode.FAST_ARCHITECTURE;
        }
    }

    @Override
    public Map<String, Object> onAction(GitHubWebhookHandler.WebhookActionEvent event) {
        if (closed.get()) {
            return Map.of("triggered", false, "status", "SERVICE_CLOSED");
        }
        if (event == null || event.pullNumber() <= 0 || event.repository().isBlank()) {
            return Map.of("triggered", false, "status", "SKIPPED_MISSING_PR_CONTEXT");
        }
        var future = new CompletableFuture<Map<String, Object>>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(processEvent(event));
                } catch (RuntimeException ex) {
                    future.complete(Map.of(
                            "triggered", true,
                            "status", "AUTOMATION_FAILED",
                            "error", GitHubTokenBroker.redact(String.valueOf(ex.getMessage()))));
                }
            });
            lastTask.set(future);
            return Map.of(
                    "triggered", true,
                    "status", "QUEUED",
                    "analysisMode", analysisMode.name(),
                    "autoReplyEnabled", autoReplyEnabled,
                    "repository", event.repository(),
                    "pullNumber", event.pullNumber());
        } catch (RejectedExecutionException full) {
            future.cancel(false);
            return Map.of("triggered", false, "status", "QUEUE_FULL");
        }
    }

    public Optional<CompletableFuture<Map<String, Object>>> lastTaskFuture() {
        return Optional.ofNullable(lastTask.get());
    }

    private Map<String, Object> processEvent(GitHubWebhookHandler.WebhookActionEvent event) {
        String setupId = resolveSetupId(event);
        if (setupId == null) {
            return Map.of("triggered", true, "status", "NO_MATCHING_CONNECTION", "repository", event.repository());
        }

        Optional<BigDecimal> baseScore = Optional.empty();
        if (prDiffService != null && !event.headSha().isBlank()) {
            var prev = prDiffService.latestForPull(setupId, event.pullNumber(), event.headSha());
            if (prev.isPresent()) {
                baseScore = graphs.load(prev.orElseThrow().baseGraphId()).flatMap(this::computeOverallScore);
            }
        }

        Optional<String> refOpt = !event.headSha().isBlank()
                ? Optional.of(event.headSha())
                : (!event.headRef().isBlank() ? Optional.of(event.headRef()) : Optional.empty());
        String idempotencyKey = "webhook-" + event.deliveryId();
        var sub = jobs.submit(setupId, idempotencyKey, false, analysisMode, refOpt, Optional.of("strict"));
        UUID jobId = UUID.fromString(sub.job().id());
        AnalysisJobs.View finalView = awaitJobTerminal(jobId);
        if (finalView == null || finalView.result().isEmpty() || finalView.result().orElseThrow().graph().isEmpty()) {
            return Map.of(
                    "triggered", true,
                    "status", "JOB_NO_GRAPH",
                    "jobId", jobId.toString(),
                    "state", finalView == null ? "TIMEOUT" : finalView.state().name());
        }

        var jobRes = finalView.result().orElseThrow();
        ContentDigest graphDigest = jobRes.graph().orElseThrow();
        KnowledgeGraph graph = graphs.load(graphDigest).orElse(null);
        if (graph == null) {
            return Map.of("triggered", true, "status", "GRAPH_UNAVAILABLE", "graphDigest", graphDigest.value());
        }

        PrGateSummary summary = buildSummary(event, graph, jobRes.gapCount(), baseScore);
        String markdown = formatPrGateComment(summary);

        var out = new LinkedHashMap<String, Object>();
        out.put("triggered", true);
        out.put("status", "COMPLETED");
        out.put("jobId", jobId.toString());
        out.put("graphDigest", graphDigest.value());
        out.put("sccCycleCount", summary.sccCycleCount());
        out.put("springMayCount", summary.springMayCount());
        out.put("proxyTrapCount", summary.proxyTrapCount());
        out.put("failCloseChainCount", summary.failCloseChainCount());
        out.put("configOnlyResolution", summary.configOnlyResolution());

        if (autoReplyEnabled && restClient != null) {
            String remoteUrl = connections.remoteUrl(setupId).orElse(event.cloneUrl());
            Optional<GitHubCoordinates.Coordinates> coordsOpt = GitHubCoordinates.tryParse(remoteUrl);
            if (coordsOpt.isPresent()) {
                try {
                    var receipt = restClient.createOrUpdatePrComment(
                            coordsOpt.orElseThrow(),
                            event.pullNumber(),
                            markdown,
                            () -> closed.get() || Thread.currentThread().isInterrupted());
                    out.put("commentPosted", true);
                    out.put("commentId", receipt.id());
                    out.put("commentUpdated", receipt.updated());
                } catch (RuntimeException commentErr) {
                    out.put("commentPosted", false);
                    out.put("commentError", GitHubTokenBroker.redact(String.valueOf(commentErr.getMessage())));
                }
            } else {
                out.put("commentPosted", false);
            }
        } else {
            out.put("commentPosted", false);
        }
        return Collections.unmodifiableMap(out);
    }

    public PrGateSummary buildSummary(
            GitHubWebhookHandler.WebhookActionEvent event,
            KnowledgeGraph graph,
            int gapCount,
            Optional<BigDecimal> baseScoreOpt) {
        Optional<BigDecimal> scoreV2 = computeOverallScore(graph);
        Optional<BigDecimal> scoreDelta = (scoreV2.isPresent() && baseScoreOpt != null && baseScoreOpt.isPresent())
                ? Optional.of(scoreV2.orElseThrow().subtract(baseScoreOpt.orElseThrow()).setScale(2, RoundingMode.HALF_UP))
                : Optional.empty();

        int sccCycles = countSccCycles(graph);
        var truthView = Wave3QueryHelpers.buildSpringTruthRegionsView(graph, null, "MAY", 100);
        int springMayCount = numInt(mapVal(truthView, "summary", "mayCount"), 0);
        var proxyView = Wave3QueryHelpers.buildSpringProxyTrapsView(graph, null, null, 100);
        int proxyTrapCount = numInt(proxyView.get("totalFindings"), 0);
        var cascadeView = Wave3QueryHelpers.buildFailCloseCascadeView(graph, null, 6, Map.of(), 100);
        int failCloseChains = numInt(cascadeView.get("cascadeChainCount"), 0);
        int retryStorms = numInt(cascadeView.get("retryStormChainCount"), 0);

        String prompt = event.chatOpsCommand().orElse("pull request spring configuration check");
        String primaryContext = graph.contexts().isEmpty() ? graph.snapshot().value() : graph.contexts().getFirst().identity();
        var gate = PreEditConfigGate.evaluate(
                graph,
                primaryContext,
                prompt,
                List.of(),
                null,
                () -> (closed.get() || Thread.currentThread().isInterrupted())
                        ? com.evolution.analysis.query.ArchitectureQuery.StopReason.CANCELLED
                        : com.evolution.analysis.query.ArchitectureQuery.StopReason.NONE);
        boolean configOnly = gate.decision() == PreEditConfigGate.GateDecision.CONFIG_ONLY_RESOLUTION;
        String hint = configOnly && !gate.matches().isEmpty()
                ? gate.matches().getFirst().configKey() + " @ " + gate.matches().getFirst().fileLine()
                : "";

        return new PrGateSummary(
                event.repository(),
                event.pullNumber(),
                event.headSha(),
                analysisMode.name(),
                graph.identity().value(),
                scoreV2,
                scoreDelta,
                sccCycles,
                springMayCount,
                proxyTrapCount,
                failCloseChains,
                retryStorms,
                configOnly,
                hint,
                gapCount,
                event.chatOpsCommand().orElse(""));
    }

    /** Formats a deterministic idempotent Markdown PR gate comment ({@code U4.1}). */
    public static String formatPrGateComment(PrGateSummary s) {
        var sb = new StringBuilder();
        sb.append(PR_GATE_MARKER).append('\n');
        sb.append("### Evo Architecture PR Gate (`--build=off` Passive Analysis)\n\n");
        sb.append("- **Repository / PR:** `").append(s.repository()).append("` #").append(s.pullNumber());
        if (!s.headSha().isBlank()) {
            String shortSha = s.headSha().length() > 12 ? s.headSha().substring(0, 12) : s.headSha();
            sb.append(" (`").append(shortSha).append("`)");
        }
        sb.append('\n');
        sb.append("- **Mode & Canonical Graph (`I2`):** `").append(s.analysisMode()).append("` | `").append(s.graphDigest()).append("`\n");
        if (!s.chatOpsCommand().isBlank()) {
            sb.append("- **ChatOps Trigger:** `").append(s.chatOpsCommand()).append("`\n");
        }
        sb.append("\n| Dimension | Result |\n|---|---|\n");
        String scoreText = s.scoreV2().map(v -> v.setScale(2, RoundingMode.HALF_UP).toPlainString()).orElse("N/A");
        if (s.scoreDelta().isPresent()) {
            BigDecimal d = s.scoreDelta().orElseThrow();
            String prefix = d.signum() > 0 ? "+" : "";
            scoreText += " (`" + prefix + d.toPlainString() + "` vs base)";
        }
        sb.append("| **Architecture Health Score v2** | ").append(scoreText).append(" |\n");
        sb.append("| **Dependency SCC Cycles** | `").append(s.sccCycleCount()).append("` |\n");
        sb.append("| **Spring `MAY` Conditional Exposure** | `").append(s.springMayCount()).append("` region(s) |\n");
        sb.append("| **Spring AOP / Proxy Traps** | `").append(s.proxyTrapCount()).append("` finding(s) |\n");
        sb.append("| **Fail-Close Cascades / Retry Storms** | `").append(s.failCloseChainCount())
                .append("` chain(s) / `").append(s.retryStormCount()).append("` storm(s) |\n");
        sb.append("| **Capability Gaps (`I3` Closed Denominator)** | `").append(s.gapCount()).append("` |\n");
        if (s.configOnlyResolution()) {
            sb.append("\n> **PreEditConfigGate (`CONFIG_ONLY_RESOLUTION`):** Existing configuration can resolve this task without source edits");
            if (!s.configOnlyHint().isBlank()) {
                sb.append(" (`").append(s.configOnlyHint()).append("`)");
            }
            sb.append(".\n");
        }
        return sb.toString();
    }

    private String resolveSetupId(GitHubWebhookHandler.WebhookActionEvent event) {
        String repoTarget = event.repository().strip().toLowerCase(Locale.ROOT);
        String httpsUrl = "https://github.com/" + event.repository().strip();
        String httpsUrlGit = httpsUrl.endsWith(".git") ? httpsUrl : httpsUrl + ".git";
        var candidateRepos = new HashSet<com.evolution.analysis.contract.identity.RepositoryIdentity>();
        candidateRepos.add(com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate(httpsUrl));
        candidateRepos.add(com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate(httpsUrlGit));
        if (!event.cloneUrl().isBlank()) {
            String rawClone = event.cloneUrl().strip();
            candidateRepos.add(com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate(rawClone));
            if (rawClone.endsWith(".git")) {
                candidateRepos.add(com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate(
                        rawClone.substring(0, rawClone.length() - 4)));
            }
        }

        for (var conn : connections.list()) {
            Optional<String> url = connections.remoteUrl(conn.setup());
            if (url.isPresent()) {
                var parsed = GitHubCoordinates.tryParse(url.orElseThrow());
                if (parsed.isPresent() && parsed.orElseThrow().fullName().equalsIgnoreCase(repoTarget)) {
                    return conn.setup();
                }
            }
            if (conn.repository() != null && candidateRepos.contains(conn.repository())) {
                return conn.setup();
            }
        }
        for (var setup : jobs.setups()) {
            if (setup.repository() != null && candidateRepos.contains(setup.repository())) {
                return setup.id();
            }
        }
        String candidateUrl = !event.cloneUrl().isBlank() ? event.cloneUrl().strip() : httpsUrl;
        if (candidateUrl.startsWith("https://")) {
            try {
                return connections.connect(candidateUrl, Optional.empty()).setup();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private AnalysisJobs.View awaitJobTerminal(UUID jobId) {
        long deadline = System.currentTimeMillis() + JOB_WAIT_TIMEOUT_MS;
        while (!closed.get() && !Thread.currentThread().isInterrupted() && System.currentTimeMillis() < deadline) {
            AnalysisJobs.View view = jobs.get(jobId);
            if (AnalysisJobs.terminal(view.state())) {
                return view;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return view;
            }
        }
        return jobs.get(jobId);
    }

    private Optional<BigDecimal> computeOverallScore(KnowledgeGraph graph) {
        try {
            var guard = ArchitectureQueryService.operationalGuard(
                    () -> closed.get() || Thread.currentThread().isInterrupted(),
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(20),
                    8_000_000);
            var queries = new ArchitectureMetricsService(graph, ArchitectureMetric.Limits.defaults(), guard,
                    Optional.empty(), List.of()).queries();
            return new ArchitectureAssessmentV2Service()
                    .assessRepository(queries, Map.of(), Optional.empty(), ArchitectureScoreModelV2.standard())
                    .score();
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static int countSccCycles(KnowledgeGraph graph) {
        try {
            var nodes = new LinkedHashSet<String>();
            var edges = new ArrayList<TarjanSccAnalyzer.DirectedEdge>();
            for (var n : graph.nodes()) {
                if ("TYPE".equals(n.kind())) {
                    nodes.add(n.identity());
                }
            }
            for (var e : graph.edges()) {
                if ("graph.depends-on".equals(e.kind())) {
                    for (String targetId : e.target().identities()) {
                        if (!e.source().equals(targetId)) {
                            nodes.add(e.source());
                            nodes.add(targetId);
                            edges.add(new TarjanSccAnalyzer.DirectedEdge(e.source(), targetId, 1));
                        }
                    }
                }
            }
            var scc = TarjanSccAnalyzer.analyze(nodes, edges);
            int cyclic = 0;
            for (var block : scc.blocks()) {
                if (block.cyclic()) cyclic++;
            }
            return cyclic;
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private static Object mapVal(Map<String, Object> root, String k1, String k2) {
        Object sub = root.get(k1);
        return sub instanceof Map<?, ?> m ? m.get(k2) : null;
    }

    private static int numInt(Object val, int fallback) {
        return val instanceof Number n ? n.intValue() : fallback;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            executor.shutdownNow();
        }
    }
}
