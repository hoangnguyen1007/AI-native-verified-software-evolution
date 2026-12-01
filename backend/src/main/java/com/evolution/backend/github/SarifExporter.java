package com.evolution.backend.github;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.policy.ArchitecturePolicy;
import com.evolution.analysis.policy.MetadataConsistencyRulePack;
import com.evolution.analysis.policy.PolicyEvaluation;
import com.evolution.analysis.query.ArchitectureQuery;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.backend.query.CapturedFileIndex;
import com.evolution.backend.query.GitHubProvenance;
import com.evolution.backend.query.PublishedReports;
import com.evolution.backend.query.Wave3QueryHelpers;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPOutputStream;

/**
 * Deterministic SARIF 2.1.0 exporter and GitHub Code Scanning ({@code POST /code-scanning/sarifs}) uploader.
 */
public final class SarifExporter {
    public static final String SARIF_SCHEMA = "https://json.schemastore.org/sarif-2.1.0.json";
    public static final String SARIF_VERSION = "2.1.0";
    public static final String TOOL_NAME = "Evo Architecture Intelligence";
    public static final String TOOL_VERSION = "0.1.0";

    public record ExportedSarif(
            String json,
            ContentDigest sarifDigest,
            int ruleCount,
            int resultCount) {
    }

    public record UploadOutcome(
            String sarifId,
            String url,
            int ruleCount,
            int resultCount,
            ContentDigest sarifDigest) {
        public Map<String, Object> toView() {
            var map = new LinkedHashMap<String, Object>();
            map.put("sarifId", sarifId);
            map.put("url", url);
            map.put("ruleCount", ruleCount);
            map.put("resultCount", resultCount);
            map.put("sarifDigest", sarifDigest.value());
            return map;
        }
    }

    private SarifExporter() {
    }

    public static ExportedSarif export(KnowledgeGraph graph, PublishedReports.Report report) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(report, "report");
        return export(graph, report.evaluation(), report.identity());
    }

    public static ExportedSarif export(KnowledgeGraph graph, PolicyEvaluation.Result eval, ContentDigest reportDigest) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(eval, "eval");
        Objects.requireNonNull(reportDigest, "reportDigest");

        var codeowners = GitHubProvenance.CodeownersIndex.fromGraph(graph);
        var evidenceById = new HashMap<ContentDigest, GraphEvidence>();
        for (var ev : graph.evidence()) {
            evidenceById.put(ev.identity(), ev);
        }

        var ruleDescriptors = new LinkedHashMap<String, Map<String, Object>>();
        var results = new ArrayList<Map<String, Object>>();
        var sortedFindings = new ArrayList<PolicyEvaluation.Finding>(eval.findings());
        sortedFindings.sort(Comparator.comparing(f -> f.identity().value()));

        for (var finding : sortedFindings) {
            var header = finding.rule();
            String ruleId = header.id() + "@" + header.version();
            ruleDescriptors.computeIfAbsent(ruleId, id -> {
                var r = new LinkedHashMap<String, Object>();
                r.put("id", id);
                r.put("name", header.id());
                r.put("shortDescription", Map.of("text", "Architecture policy rule " + header.id() + " (" + finding.kind().name() + ")"));
                r.put("defaultConfiguration", Map.of(
                        "level", finding.classification() == ArchitectureQuery.Classification.MUST ? "error" : "warning"));
                r.put("properties", Map.of(
                        "tags", List.of("architecture", "evolution", finding.classification().name().toLowerCase(Locale.ROOT)),
                        "precision", finding.classification() == ArchitectureQuery.Classification.MUST ? "high" : "medium"));
                return r;
            });

            var bundle = finding.bundle();
            String src = bundle.path().isEmpty() ? "" : bundle.path().getFirst();
            String dst = bundle.path().size() > 1 ? bundle.path().getLast() : src;
            String relKind = bundle.relationships().isEmpty() || bundle.relationships().getFirst().kinds().isEmpty()
                    ? header.relationships().iterator().next()
                    : bundle.relationships().getFirst().kinds().getFirst();

            var loc = locateFinding(graph, evidenceById, finding, src);
            var owners = loc.path().isEmpty() ? List.<String>of() : codeowners.ownersOf(loc.path());

            var res = new LinkedHashMap<String, Object>();
            res.put("ruleId", ruleId);
            res.put("level", finding.classification() == ArchitectureQuery.Classification.MUST ? "error" : "warning");
            res.put("message", Map.of("text",
                    "Architecture violation (" + finding.classification().name() + "): "
                            + src + " --[" + relKind + "]--> " + dst));
            if (!loc.path().isEmpty()) {
                var region = new LinkedHashMap<String, Object>();
                region.put("startLine", loc.startLine());
                region.put("endLine", loc.endLine());
                if (loc.startColumn() > 0) {
                    region.put("startColumn", loc.startColumn());
                }
                res.put("locations", List.of(Map.of(
                        "physicalLocation", Map.of(
                                "artifactLocation", Map.of("uri", loc.path()),
                                "region", region))));
            }
            res.put("partialFingerprints", Map.of("evoFindingDigest", finding.identity().value()));
            var props = new LinkedHashMap<String, Object>();
            props.put("classification", finding.classification().name());
            props.put("assessmentStatus", bundle.status().name());
            props.put("source", src);
            props.put("target", dst);
            props.put("relationship", relKind);
            props.put("owners", owners);
            props.put("graphDigest", graph.identity().value());
            props.put("reportDigest", reportDigest.value());
            res.put("properties", props);
            results.add(res);
        }

        var driver = new LinkedHashMap<String, Object>();
        driver.put("name", TOOL_NAME);
        driver.put("version", TOOL_VERSION);
        driver.put("informationUri", "https://github.com/evo-platform/architecture-intelligence");
        driver.put("rules", List.copyOf(ruleDescriptors.values()));

        var run = new LinkedHashMap<String, Object>();
        run.put("tool", Map.of("driver", driver));
        run.put("results", results);
        run.put("properties", Map.of(
                "graphDigest", graph.identity().value(),
                "reportDigest", reportDigest.value(),
                "snapshotId", graph.snapshot().value()));

        var sarif = new LinkedHashMap<String, Object>();
        sarif.put("$schema", SARIF_SCHEMA);
        sarif.put("version", SARIF_VERSION);
        sarif.put("runs", List.of(run));

        String json = CanonicalJson.write(sarif);
        return new ExportedSarif(json, ContentDigest.sha256Utf8(json), ruleDescriptors.size(), results.size());
    }

    /**
     * Produces a comprehensive deterministic SARIF 2.1.0 bundle aggregating policy violations (when present),
     * Spring proxy traps, transitive Fail-Close cascade risks, and metadata-consistency findings ({@code U4.1}).
     */
    public static ExportedSarif exportComprehensive(
            KnowledgeGraph graph,
            Optional<PublishedReports.Report> reportOpt) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(reportOpt, "reportOpt");
        return exportComprehensive(graph, reportOpt.stream().toList());
    }

    /**
     * Produces a comprehensive deterministic SARIF 2.1.0 bundle aggregating policy violations across all
     * published reports (when present), Spring proxy traps, transitive Fail-Close cascade risks, and
     * metadata-consistency findings ({@code U4.1}).
     */
    public static ExportedSarif exportComprehensive(
            KnowledgeGraph graph,
            List<PublishedReports.Report> publishedReports) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(publishedReports, "publishedReports");

        var ruleDescriptors = new LinkedHashMap<String, Map<String, Object>>();
        var results = new ArrayList<Map<String, Object>>();
        var sortedReports = new ArrayList<>(publishedReports);
        sortedReports.sort(Comparator.comparing(r -> r.identity().value()));
        ContentDigest reportDigest = sortedReports.isEmpty()
                ? graph.identity()
                : sortedReports.getFirst().identity();

        for (var report : sortedReports) {
            var base = export(graph, report);
            var parsed = GraphJson.object(GraphJson.read(base.json(),
                    new GraphJson.Limits(16 * 1024 * 1024, 32, 250_000)));
            for (var runObj : GraphJson.array(parsed.get("runs"))) {
                var run = GraphJson.object(runObj);
                var tool = GraphJson.object(run.get("tool"));
                var driver = GraphJson.object(tool.get("driver"));
                if (driver.get("rules") instanceof List<?> rules) {
                    for (Object rObj : rules) {
                        var r = GraphJson.object(rObj);
                        String id = str(r.get("id"));
                        if (!id.isEmpty()) {
                            ruleDescriptors.putIfAbsent(id, new LinkedHashMap<>(r));
                        }
                    }
                }
                if (run.get("results") instanceof List<?> resList) {
                    for (Object resObj : resList) {
                        results.add(new LinkedHashMap<>(GraphJson.object(resObj)));
                    }
                }
            }
        }

        // 1. Spring Proxy Traps
        var proxyView = Wave3QueryHelpers.buildSpringProxyTrapsView(graph, null, null, 200);
        if (proxyView.get("findings") instanceof List<?> proxyFindings && !proxyFindings.isEmpty()) {
            final String proxyRuleId = "evo.spring.proxy-trap";
            ruleDescriptors.putIfAbsent(proxyRuleId, sarifRuleDescriptor(
                    proxyRuleId,
                    "Spring AOP Proxy & Self-Invocation Trap",
                    "Detects CGLIB vs JDK dynamic proxy mismatches and intra-class self-invocation proxy bypasses.",
                    "warning",
                    List.of("architecture", "spring", "proxy-trap"),
                    "high"));
            for (Object item : proxyFindings) {
                var f = GraphJson.object(item);
                String severity = str(f.get("severity")).toUpperCase(Locale.ROOT);
                String level = (severity.contains("ERROR") || severity.contains("MUST") || severity.contains("HIGH"))
                        ? "error" : "warning";
                String beanFqn = str(f.get("beanClassFqn"));
                String caller = str(f.get("callerMethod"));
                String target = str(f.get("targetMethod"));
                String msg = str(f.get("message"));
                String sourceFile = CapturedFileIndex.normalizePath(str(f.get("sourceFile")));
                int line = f.get("line") instanceof Number n ? Math.max(1, n.intValue()) : 1;
                String fpSeed = proxyRuleId + "|" + str(f.get("ruleId")) + "|" + beanFqn + "|" + caller + "->" + target + "|" + sourceFile + ":" + line;

                var res = new LinkedHashMap<String, Object>();
                res.put("ruleId", proxyRuleId);
                res.put("level", level);
                res.put("message", Map.of("text", msg.isEmpty()
                        ? ("Spring proxy trap in " + beanFqn + " (" + caller + " -> " + target + ")")
                        : msg));
                if (!sourceFile.isEmpty()) {
                    res.put("locations", List.of(Map.of(
                            "physicalLocation", Map.of(
                                    "artifactLocation", Map.of("uri", sourceFile),
                                    "region", Map.of("startLine", line, "endLine", line)))));
                }
                res.put("partialFingerprints", Map.of("evoFindingDigest", ContentDigest.sha256Utf8(fpSeed).value()));
                var props = new LinkedHashMap<String, Object>();
                props.put("subRuleId", str(f.get("ruleId")));
                props.put("proxyModeTruth", str(f.get("proxyModeTruth")));
                props.put("beanClassFqn", beanFqn);
                props.put("trustTier", str(f.get("trustTier")));
                props.put("graphDigest", graph.identity().value());
                res.put("properties", props);
                results.add(res);
            }
        }

        // 2. Transitive Fail-Close Cascade & Retry-Storm Chains
        var cascadeView = Wave3QueryHelpers.buildFailCloseCascadeView(graph, null, 6, Map.of(), 200);
        if (cascadeView.get("cascadeChains") instanceof List<?> chains && !chains.isEmpty()) {
            final String cascadeRuleId = "evo.resilience.fail-close-cascade";
            ruleDescriptors.putIfAbsent(cascadeRuleId, sarifRuleDescriptor(
                    cascadeRuleId,
                    "Transitive Fail-Close Cascade & Retry Amplification",
                    "Detects multi-hop fail-close RPC chains and multiplicative retry storms across service boundaries.",
                    "warning",
                    List.of("architecture", "resilience", "fail-close"),
                    "high"));
            for (Object item : chains) {
                var ch = GraphJson.object(item);
                String verdict = str(ch.get("chainVerdict")).toUpperCase(Locale.ROOT);
                boolean storm = Boolean.TRUE.equals(ch.get("retryAmplificationStorm"));
                int mult = ch.get("cumulativeRetryMultiplier") instanceof Number n ? n.intValue() : 1;
                if (!verdict.contains("FAIL_CLOSE") && !storm && mult < 2) {
                    continue;
                }
                String entry = str(ch.get("entryService"));
                String term = str(ch.get("terminalService"));
                String chainStr = String.valueOf(ch.getOrDefault("serviceChain", List.of()));
                String fpSeed = cascadeRuleId + "|" + verdict + "|" + entry + "|" + term + "|" + chainStr;
                var res = new LinkedHashMap<String, Object>();
                res.put("ruleId", cascadeRuleId);
                res.put("level", storm || verdict.equals("FAIL_CLOSE") ? "error" : "warning");
                res.put("message", Map.of("text",
                        "Transitive " + verdict + " cascade from " + entry + " to " + term
                                + " (hops=" + ch.getOrDefault("hopCount", 1)
                                + ", retryMultiplier=" + mult + "x): " + chainStr));
                res.put("partialFingerprints", Map.of("evoFindingDigest", ContentDigest.sha256Utf8(fpSeed).value()));
                var props = new LinkedHashMap<String, Object>();
                props.put("chainVerdict", verdict);
                props.put("hopCount", ch.getOrDefault("hopCount", 1));
                props.put("cumulativeRetryMultiplier", mult);
                props.put("retryAmplificationStorm", storm);
                props.put("certainty", str(ch.get("certainty")));
                props.put("graphDigest", graph.identity().value());
                res.put("properties", props);
                results.add(res);
            }
        }

        // 3. Metadata Consistency Findings (from graph evidence/nodes)
        var metaFindings = collectMetadataConsistencyResults(graph);
        if (!metaFindings.isEmpty()) {
            boolean hasGenericMeta = metaFindings.stream()
                    .anyMatch(r -> "evo.spring.metadata-consistency".equals(r.get("ruleId")));
            boolean hasJSpecify = metaFindings.stream()
                    .anyMatch(r -> "evo.spring.jspecify-null-safety".equals(r.get("ruleId")));
            if (hasGenericMeta) {
                final String metaRuleId = "evo.spring.metadata-consistency";
                ruleDescriptors.putIfAbsent(metaRuleId, sarifRuleDescriptor(
                        metaRuleId,
                        "Spring Configuration Metadata Consistency",
                        "Detects mismatches between Spring configuration metadata, @ConfigurationProperties, and @Value sites.",
                        "warning",
                        List.of("architecture", "spring", "metadata"),
                        "high"));
            }
            if (hasJSpecify) {
                final String jspecifyRuleId = "evo.spring.jspecify-null-safety";
                ruleDescriptors.putIfAbsent(jspecifyRuleId, sarifRuleDescriptor(
                        jspecifyRuleId,
                        "Spring JSpecify Cross-DI Null-Safety",
                        "Detects JSpecify @Nullable @Bean producers wired into @NullMarked / @NonNull Spring DI sites.",
                        "warning",
                        List.of("architecture", "spring", "jspecify", "null-safety"),
                        "high"));
            }
            results.addAll(metaFindings);
        }

        var sortedRules = ruleDescriptors.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList();
        results.sort(Comparator
                .comparing((Map<String, Object> r) -> str(r.get("ruleId")))
                .thenComparing(r -> fingerprintOf(r)));

        var driver = new LinkedHashMap<String, Object>();
        driver.put("name", TOOL_NAME);
        driver.put("version", TOOL_VERSION);
        driver.put("informationUri", "https://github.com/evo-platform/architecture-intelligence");
        driver.put("rules", sortedRules);

        var run = new LinkedHashMap<String, Object>();
        run.put("tool", Map.of("driver", driver));
        run.put("results", List.copyOf(results));
        run.put("properties", Map.of(
                "graphDigest", graph.identity().value(),
                "reportDigest", reportDigest.value(),
                "snapshotId", graph.snapshot().value(),
                "comprehensive", true));

        var sarif = new LinkedHashMap<String, Object>();
        sarif.put("$schema", SARIF_SCHEMA);
        sarif.put("version", SARIF_VERSION);
        sarif.put("runs", List.of(run));

        String json = CanonicalJson.write(sarif);
        return new ExportedSarif(json, ContentDigest.sha256Utf8(json), sortedRules.size(), results.size());
    }

    private static Map<String, Object> sarifRuleDescriptor(
            String id,
            String name,
            String shortDesc,
            String defaultLevel,
            List<String> tags,
            String precision) {
        var r = new LinkedHashMap<String, Object>();
        r.put("id", id);
        r.put("name", name);
        r.put("shortDescription", Map.of("text", shortDesc));
        r.put("defaultConfiguration", Map.of("level", defaultLevel));
        r.put("properties", Map.of("tags", tags, "precision", precision));
        return r;
    }

    private static List<Map<String, Object>> collectMetadataConsistencyResults(KnowledgeGraph graph) {
        var out = new ArrayList<Map<String, Object>>();
        var seen = new HashSet<String>();
        for (var ev : graph.evidence()) {
            String fam = ev.family() == null ? "" : ev.family().toLowerCase(Locale.ROOT);
            boolean isJSpecify = fam.contains("jspecify");
            if (!isJSpecify && !fam.contains("metadata-consistency") && !fam.contains("metadata_consistency")
                    && !fam.contains("spring.metadata")) {
                continue;
            }
            var obj = safeObj(ev.canonicalJson());
            String code = str(obj.getOrDefault("ruleId", obj.getOrDefault("code", fam)));
            if (MetadataConsistencyRulePack.RULE_JSPECIFY_DI_NULL_SAFETY.equalsIgnoreCase(code)) {
                isJSpecify = true;
            }
            String sarifRuleId = isJSpecify ? "evo.spring.jspecify-null-safety" : "evo.spring.metadata-consistency";
            String msg = str(obj.getOrDefault("message", obj.getOrDefault("summary", "Spring metadata consistency finding: " + code)));
            String path = CapturedFileIndex.normalizePath(str(obj.getOrDefault("sourceFile", obj.getOrDefault("path", ""))));
            int line = obj.get("line") instanceof Number n ? Math.max(1, n.intValue()) : 1;
            String fp = ContentDigest.sha256Utf8(sarifRuleId + "|" + ev.identity().value()).value();
            if (!seen.add(fp)) continue;

            var res = new LinkedHashMap<String, Object>();
            res.put("ruleId", sarifRuleId);
            res.put("level", str(obj.get("severity")).toUpperCase(Locale.ROOT).contains("ERROR") ? "error" : "warning");
            res.put("message", Map.of("text", msg));
            if (!path.isEmpty()) {
                res.put("locations", List.of(Map.of(
                        "physicalLocation", Map.of(
                                "artifactLocation", Map.of("uri", path),
                                "region", Map.of("startLine", line, "endLine", line)))));
            }
            res.put("partialFingerprints", Map.of("evoFindingDigest", fp));
            res.put("properties", Map.of(
                    "evidenceFamily", ev.family(),
                    "evidenceDigest", ev.identity().value(),
                    "graphDigest", graph.identity().value()));
            out.add(res);
        }

        if (out.isEmpty()) {
            var service = new ArchitectureQueryService(graph);
            var pack = new MetadataConsistencyRulePack();
            var opts = MetadataConsistencyRulePack.EvaluationOptions.offlineIncomplete();
            var contextIds = graph.contexts().stream()
                    .filter(c -> c.analysis().isPresent())
                    .map(KnowledgeGraph.Context::identity)
                    .toList();
            if (contextIds.isEmpty()) {
                contextIds = graph.contexts().isEmpty()
                        ? List.of("")
                        : List.of(graph.contexts().getFirst().identity());
            }
            for (String ctx : contextIds) {
                var report = pack.evaluatePack(
                        service,
                        ctx,
                        MetadataConsistencyRulePack.ClasspathTypeLookup.emptyComplete(),
                        opts);
                for (var f : report.findings()) {
                    if (f.classification() == ArchitectureQuery.Classification.UNKNOWN) {
                        continue;
                    }
                    boolean isJSpecify = MetadataConsistencyRulePack.RULE_JSPECIFY_DI_NULL_SAFETY.equalsIgnoreCase(f.ruleId());
                    String sarifRuleId = isJSpecify ? "evo.spring.jspecify-null-safety" : "evo.spring.metadata-consistency";
                    String fp = ContentDigest.sha256Utf8(sarifRuleId + "|" + f.identity().value()).value();
                    if (!seen.add(fp)) continue;

                    var res = new LinkedHashMap<String, Object>();
                    res.put("ruleId", sarifRuleId);
                    String level = (f.severity() == ArchitecturePolicy.Severity.ERROR
                            && f.classification() == ArchitectureQuery.Classification.MUST)
                            ? "error"
                            : "warning";
                    res.put("level", level);
                    res.put("message", Map.of("text", f.message()));
                    if (f.sourceFile().isPresent()) {
                        String normPath = CapturedFileIndex.normalizePath(f.sourceFile().orElseThrow());
                        int line = Math.max(1, f.line());
                        res.put("locations", List.of(Map.of(
                                "physicalLocation", Map.of(
                                        "artifactLocation", Map.of("uri", normPath),
                                        "region", Map.of("startLine", line, "endLine", line)))));
                    }
                    res.put("partialFingerprints", Map.of("evoFindingDigest", fp));
                    var props = new LinkedHashMap<String, Object>();
                    props.put("ruleId", f.ruleId());
                    props.put("subCode", f.subCode());
                    props.put("classification", f.classification().name());
                    props.put("trustTier", f.trustTier().name());
                    if (!f.counterexampleWitness().isEmpty()) {
                        props.put("counterexampleWitness", f.counterexampleWitness());
                    }
                    props.put("graphDigest", graph.identity().value());
                    res.put("properties", Collections.unmodifiableMap(props));
                    out.add(res);
                }
            }
        }
        return out;
    }

    private static Map<String, Object> safeObj(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return GraphJson.object(GraphJson.read(json, new GraphJson.Limits(1024 * 1024, 24, 50_000)));
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static String fingerprintOf(Map<String, Object> res) {
        if (res.get("partialFingerprints") instanceof Map<?, ?> m && m.get("evoFindingDigest") instanceof String s) {
            return s;
        }
        return String.valueOf(res.getOrDefault("message", ""));
    }

    private static String str(Object raw) {
        return raw instanceof String s ? s.strip() : "";
    }

    public static String compressGzipBase64(String sarifJson) {
        Objects.requireNonNull(sarifJson, "sarifJson");
        try {
            var baos = new ByteArrayOutputStream();
            try (var gz = new GZIPOutputStream(baos)) {
                gz.write(sarifJson.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException("GZIP compression failed", impossible);
        }
    }

    public static UploadOutcome uploadToGitHub(
            GitHubRestClient restClient,
            GitHubCoordinates.Coordinates coords,
            KnowledgeGraph graph,
            PublishedReports.Report report,
            String commitSha,
            String ref,
            boolean confirmedByUser,
            BooleanSupplier cancelled) {
        if (!confirmedByUser) {
            throw new IllegalArgumentException("EXPLICIT_USER_CONFIRMATION_REQUIRED");
        }
        var exported = export(graph, report);
        String compressed = compressGzipBase64(exported.json());
        var receipt = restClient.uploadSarif(coords, commitSha, ref, compressed, TOOL_NAME, cancelled);
        return new UploadOutcome(
                receipt.id(), receipt.url(), exported.ruleCount(), exported.resultCount(), exported.sarifDigest());
    }

    private record SpanLoc(String path, int startLine, int endLine, int startColumn) {}

    private static SpanLoc locateFinding(
            KnowledgeGraph graph,
            Map<ContentDigest, GraphEvidence> evidenceById,
            PolicyEvaluation.Finding finding,
            String sourceNodeId) {
        for (var se : finding.bundle().sources()) {
            var fromEv = parseSpan(evidenceById.get(se.evidence()));
            if (fromEv != null && !fromEv.path().isEmpty()) {
                var span = se.span();
                return new SpanLoc(fromEv.path(),
                        Math.max(1, span.startLine()),
                        Math.max(span.startLine(), span.endLine()),
                        Math.max(0, span.startColumn()));
            }
        }
        for (var ref : finding.bundle().evidence()) {
            var loc = parseSpan(evidenceById.get(ref.identity()));
            if (loc != null) return loc;
        }
        if (sourceNodeId != null && !sourceNodeId.isBlank()) {
            for (var node : graph.nodes()) {
                if (node.identity().equals(sourceNodeId)) {
                    for (var evId : node.evidence()) {
                        var loc = parseSpan(evidenceById.get(evId));
                        if (loc != null) return loc;
                    }
                }
            }
        }
        return new SpanLoc("", 1, 1, 0);
    }

    private static SpanLoc parseSpan(GraphEvidence ev) {
        if (ev == null) return null;
        try {
            var obj = GraphJson.object(GraphJson.read(ev.canonicalJson(),
                    new GraphJson.Limits(1024 * 1024, 24, 50_000)));
            Object spanObj = obj.get("span");
            if (spanObj instanceof Map<?, ?> m) {
                var span = GraphJson.object(m);
                String path = span.get("path") instanceof String s ? CapturedFileIndex.normalizePath(s) : "";
                int start = span.get("startLine") instanceof Number n ? Math.max(1, n.intValue()) : 1;
                int end = span.get("endLine") instanceof Number n ? Math.max(start, n.intValue()) : start;
                int col = span.get("startColumn") instanceof Number n ? Math.max(0, n.intValue()) : 0;
                if (!path.isEmpty()) return new SpanLoc(path, start, end, col);
            }
            if (obj.get("path") instanceof String p && !p.isBlank()) {
                int start = obj.get("startLine") instanceof Number n ? Math.max(1, n.intValue()) : 1;
                int end = obj.get("endLine") instanceof Number n ? Math.max(start, n.intValue()) : start;
                return new SpanLoc(CapturedFileIndex.normalizePath(p), start, end, 0);
            }
        } catch (RuntimeException ignored) {}
        return null;
    }
}
