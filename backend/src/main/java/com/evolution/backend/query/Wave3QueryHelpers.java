package com.evolution.backend.query;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.javaparser.slice.JavaMethodSlicer;
import com.evolution.analysis.polyglot.FailCloseResilienceAnalyzer;
import com.evolution.analysis.spring.condition.ConditionEvidenceLowering;
import com.evolution.analysis.spring.universal.SpringAopMetadataExtractor;
import com.evolution.analysis.spring.universal.SpringProxyTrapDetector;
import com.evolution.analysis.treesitter.GoErrorPropagationSummarizer;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ThisExpr;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.*;

/**
 * Passive read-only backend query adapters bridging Wave 3 scientific engines
 * (Projected #SAT Spring truth regions, AOP/CGLIB/JDK proxy traps, and transitive Fail-Close
 * cascade + retry-storm blast radius) to REST &amp; MCP surfaces without mutating canonical
 * {@link KnowledgeGraph} digests ({@code I1–I5}).
 */
public final class Wave3QueryHelpers {

    private static final GraphJson.Limits EVIDENCE_LIMITS = new GraphJson.Limits(2_097_152, 64, 128_000);
    private static final int MAX_PASSIVE_SOURCE_SCAN = 128;
    private static final Set<String> SPRING_PROXY_HINTS = Set.of(
            "@Service", "@Component", "@Repository", "@Controller", "@RestController",
            "@Configuration", "@Transactional", "@Cacheable", "@Async", "@PreAuthorize", "@Aspect");

    private Wave3QueryHelpers() {}

    public static Map<String, Object> buildSpringTruthRegionsView(
            KnowledgeGraph graph,
            String requestedContext,
            String truthFilter,
            int limit) {
        Objects.requireNonNull(graph, "graph");
        var contexts = selectContexts(graph, requestedContext);
        var witnessByRegion = new LinkedHashMap<String, List<Map<String, Object>>>();
        var symbolicTraceByFormula = new LinkedHashMap<String, Map<String, Object>>();
        var symbolicTraceByTrueFact = new LinkedHashMap<String, Map<String, Object>>();
        var symbolicTraceByFalseFact = new LinkedHashMap<String, Map<String, Object>>();
        var conditionByExprOrId = new LinkedHashMap<String, Map<String, Object>>();
        var factById = new LinkedHashMap<String, Map<String, Object>>();
        var candidateById = new LinkedHashMap<String, Map<String, Object>>();
        var regEventToCandidate = new LinkedHashMap<String, String>();
        var candidateToConditionIds = new LinkedHashMap<String, List<String>>();
        var regionToFactId = new LinkedHashMap<String, String>();
        var rawRegions = new ArrayList<Map<String, Object>>();

        for (String ctx : contexts) {
            for (var node : graph.nodes(ctx)) {
                String kind = node.kind();
                switch (kind) {
                    case "CONFIGURATION_WITNESS" -> collectWitness(graph, node, witnessByRegion);
                    case "CONFIGURATION_CONDITION" -> collectCondition(graph, node, conditionByExprOrId);
                    case "CONDITIONAL_FACT" -> collectConditionalFact(graph, node, factById);
                    case "BEAN_DEFINITION_CANDIDATE" -> collectCandidate(graph, node, candidateById);
                    case "REGISTRATION_EVENT" -> collectRegistrationEvent(graph, node, regEventToCandidate);
                    case "TRUTH_REGION" -> collectTruthRegion(graph, ctx, node, rawRegions);
                    default -> {}
                }
            }
            for (var edge : graph.edges(ctx)) {
                if ("spring.has-condition".equals(edge.kind())) {
                    String candId = regEventToCandidate.get(edge.source());
                    if (candId != null && !candId.isEmpty()) {
                        for (String condId : edge.target().identities()) {
                            candidateToConditionIds.computeIfAbsent(candId, k -> new ArrayList<>()).add(condId);
                        }
                    }
                } else if ("spring.has-truth-region".equals(edge.kind())) {
                    for (String tgt : edge.target().identities()) {
                        regionToFactId.putIfAbsent(tgt, edge.source());
                    }
                }
            }
        }
        collectSymbolicTraces(graph, symbolicTraceByFormula, symbolicTraceByTrueFact, symbolicTraceByFalseFact);

        var regions = new ArrayList<Map<String, Object>>();
        int mustCount = 0;
        int mayCount = 0;
        int neverCount = 0;
        int unknownCount = 0;
        int spelPbLoweredCount = 0;
        double mayRatioSum = 0.0;
        int mayRatioSamples = 0;

        for (var r : rawRegions) {
            String truth = str(r.get("truth")).toUpperCase(Locale.ROOT);
            if (!Set.of("MUST", "MAY", "NEVER", "UNKNOWN").contains(truth)) {
                truth = "UNKNOWN";
            }
            switch (truth) {
                case "MUST" -> mustCount++;
                case "MAY" -> mayCount++;
                case "NEVER" -> neverCount++;
                default -> unknownCount++;
            }
            String id = str(r.get("identity"));
            String factId = str(r.get("factId"));
            if (factId.isEmpty()) {
                factId = regionToFactId.getOrDefault(id, "");
            }
            var enriched = new LinkedHashMap<String, Object>(r);
            enriched.put("factId", factId);
            String definitionId = str(r.get("definitionId"));
            if (!factId.isEmpty() && factById.containsKey(factId)) {
                var f = factById.get(factId);
                enriched.put("fact", f);
                if (!str(f.get("definition")).isEmpty()) {
                    definitionId = str(f.get("definition"));
                }
                if (str(enriched.get("predicate")).isEmpty() && !str(f.get("predicate")).isEmpty()) {
                    enriched.put("predicate", str(f.get("predicate")));
                }
                if (str(enriched.get("sourceFile")).isEmpty() && !str(f.get("sourceFile")).isEmpty()) {
                    enriched.put("sourceFile", str(f.get("sourceFile")));
                    enriched.put("startLine", f.get("startLine"));
                }
            }
            if (!definitionId.isEmpty() && candidateById.containsKey(definitionId)) {
                var cand = candidateById.get(definitionId);
                if (!str(cand.get("beanName")).isEmpty()) {
                    enriched.putIfAbsent("beanName", cand.get("beanName"));
                }
                if (!str(cand.get("beanType")).isEmpty()) {
                    enriched.putIfAbsent("beanType", cand.get("beanType"));
                }
            }
            var cond = conditionByExprOrId.get(factId);
            if (cond == null && !definitionId.isEmpty()) {
                var linkedConds = candidateToConditionIds.getOrDefault(definitionId, List.of());
                if (!linkedConds.isEmpty()) {
                    var summaries = new ArrayList<String>();
                    boolean anySpelPb = false;
                    for (String cid : linkedConds) {
                        var c = conditionByExprOrId.get(cid);
                        if (c == null) continue;
                        String p = str(c.get("predicate"));
                        if (!p.isEmpty()) summaries.add(p);
                        if (Boolean.TRUE.equals(c.get("spelPbLowered"))) anySpelPb = true;
                    }
                    if (!summaries.isEmpty() && str(enriched.get("predicate")).isEmpty()) {
                        enriched.put("predicate", String.join(" && ", summaries));
                    }
                    if (anySpelPb) {
                        enriched.put("spelPbLowered", true);
                    }
                }
            } else if (cond != null) {
                if (str(enriched.get("predicate")).isEmpty()) {
                    enriched.put("predicate", cond.getOrDefault("predicate", ""));
                }
                if (Boolean.TRUE.equals(cond.get("spelPbLowered"))) {
                    enriched.put("spelPbLowered", true);
                }
            }
            if (!Boolean.TRUE.equals(enriched.get("spelPbLowered"))) {
                String finalPred = str(enriched.get("predicate"));
                if (!finalPred.isEmpty() && isProvenSpelPbThreshold(finalPred)) {
                    enriched.put("spelPbLowered", true);
                }
            }
            if (Boolean.TRUE.equals(enriched.get("spelPbLowered"))) {
                spelPbLoweredCount++;
            }
            var witnesses = new ArrayList<Map<String, Object>>(witnessByRegion.getOrDefault(id, List.of()));
            if (witnesses.isEmpty()) {
                String trueFormula = str(enriched.get("trueFormula"));
                String falseFormula = str(enriched.get("falseFormula"));
                if (!trueFormula.isEmpty() && symbolicTraceByFormula.containsKey(trueFormula)) {
                    witnesses.add(symbolicTraceByFormula.get(trueFormula));
                }
                if (!falseFormula.isEmpty() && symbolicTraceByFormula.containsKey(falseFormula)) {
                    witnesses.add(symbolicTraceByFormula.get(falseFormula));
                }
                if (witnesses.isEmpty() && !factId.isEmpty()) {
                    if (symbolicTraceByTrueFact.containsKey(factId)) {
                        witnesses.add(symbolicTraceByTrueFact.get(factId));
                    }
                    if (("MAY".equals(truth) || "NEVER".equals(truth))
                            && symbolicTraceByFalseFact.containsKey(factId)) {
                        witnesses.add(symbolicTraceByFalseFact.get(factId));
                    }
                }
            }
            if (!witnesses.isEmpty()) {
                enriched.put("minimalWitness", witnesses.getFirst());
                enriched.put("witnesses", witnesses.size() > 4 ? List.copyOf(witnesses.subList(0, 4)) : List.copyOf(witnesses));
            }
            if ("MAY".equals(truth) && enriched.get("mayExposureRatio") instanceof Number n) {
                mayRatioSum += n.doubleValue();
                mayRatioSamples++;
            }
            if (truthFilter == null || truthFilter.isBlank() || truthFilter.equals(truth)) {
                regions.add(Collections.unmodifiableMap(enriched));
            }
        }

        regions.sort(Comparator
                .comparing((Map<String, Object> m) -> str(m.get("truth")))
                .thenComparing((Map<String, Object> m) -> str(m.get("identity"))));

        var summary = new LinkedHashMap<String, Object>();
        summary.put("totalRegions", rawRegions.size());
        summary.put("matchedRegions", regions.size());
        summary.put("mustCount", mustCount);
        summary.put("mayCount", mayCount);
        summary.put("neverCount", neverCount);
        summary.put("unknownCount", unknownCount);
        summary.put("spelPbLoweredCount", spelPbLoweredCount);
        summary.put("averageMayExposureRatio", mayRatioSamples == 0
                ? null
                : BigDecimal.valueOf(mayRatioSum / mayRatioSamples).setScale(4, RoundingMode.HALF_UP));

        var out = new LinkedHashMap<String, Object>();
        out.put("schema", "evo.spring-truth-regions:v1");
        out.put("trustTier", "SPRING_SAT");
        out.put("graph", graph.identity().value());
        out.put("context", requestedContext != null && !requestedContext.isBlank()
                ? requestedContext
                : (contexts.isEmpty() ? graph.snapshot().value() : contexts.getFirst()));
        out.put("summary", Collections.unmodifiableMap(summary));
        out.put("truncated", regions.size() > limit);
        out.put("regions", regions.size() > limit ? List.copyOf(regions.subList(0, limit)) : List.copyOf(regions));
        return Collections.unmodifiableMap(out);
    }

    public static Map<String, Object> buildSpringProxyTrapsView(
            KnowledgeGraph graph,
            String requestedContext,
            String ruleFilter,
            int limit) {
        Objects.requireNonNull(graph, "graph");
        var contexts = selectContexts(graph, requestedContext);
        var proxyModeTruth = inferProxyModeTruth(graph);

        var persisted = new ArrayList<Map<String, Object>>();
        for (String ctx : contexts) {
            for (var node : graph.nodes(ctx)) {
                if (!"SPRING_PROXY_TRAP".equals(node.kind())) continue;
                for (var ref : node.evidence()) {
                    var ev = graph.evidence(ref).orElse(null);
                    if (ev == null || !"spring.proxy-trap".equals(ev.family())) continue;
                    var obj = parseObj(ev.canonicalJson());
                    if (!obj.isEmpty()) {
                        var row = new LinkedHashMap<String, Object>(obj);
                        row.put("nodeIdentity", node.identity());
                        row.put("context", ctx);
                        row.putIfAbsent("proxyModeTruth", proxyModeTruth.name());
                        persisted.add(Collections.unmodifiableMap(row));
                    }
                }
            }
        }

        String detectionSource = "CANONICAL_GRAPH";
        List<Map<String, Object>> allFindings = persisted;
        PassiveScanResult<List<Map<String, Object>>> passiveScan = null;
        if (allFindings.isEmpty()) {
            detectionSource = "CAPTURED_SOURCE_PASSIVE";
            passiveScan = scanCapturedJavaForProxyTraps(graph, proxyModeTruth);
            allFindings = passiveScan.value();
        }

        var countsByRule = new TreeMap<String, Integer>();
        var filtered = new ArrayList<Map<String, Object>>();
        for (var f : allFindings) {
            String rid = str(f.get("ruleId"));
            if (!rid.isEmpty()) {
                countsByRule.merge(rid, 1, Integer::sum);
            }
            if (ruleFilter == null || ruleFilter.isBlank() || ruleFilter.equalsIgnoreCase(rid)) {
                filtered.add(f);
            }
        }

        var scanGaps = new ArrayList<Map<String, Object>>();
        if (passiveScan != null && passiveScan.truncatedByScanLimit()) {
            scanGaps.add(passiveScanGap("spring-proxy-traps", passiveScan.scannedFiles(), passiveScan.totalCandidateFiles()));
        }
        if (passiveScan != null && !passiveScan.failedPaths().isEmpty()) {
            scanGaps.add(passiveScanParseFailureGap("spring-proxy-traps", passiveScan.failedPaths()));
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("schema", "evo.spring-proxy-traps:v1");
        out.put("trustTier", "SPRING_SAT");
        out.put("graph", graph.identity().value());
        out.put("context", requestedContext != null && !requestedContext.isBlank()
                ? requestedContext
                : (contexts.isEmpty() ? graph.snapshot().value() : contexts.getFirst()));
        out.put("proxyModeTruth", proxyModeTruth.name());
        out.put("source", detectionSource);
        out.put("totalFindings", allFindings.size());
        out.put("matchedFindings", filtered.size());
        out.put("countsByRule", Collections.unmodifiableMap(countsByRule));
        boolean scanTruncated = passiveScan != null && passiveScan.truncatedByScanLimit();
        out.put("truncated", filtered.size() > limit || scanTruncated);
        out.put("scanTruncated", scanTruncated);
        if (passiveScan != null) {
            out.put("scannedFiles", passiveScan.scannedFiles());
            out.put("totalCandidateFiles", passiveScan.totalCandidateFiles());
            out.put("failedFiles", passiveScan.failedPaths().size());
            out.put("scanLimit", MAX_PASSIVE_SOURCE_SCAN);
        }
        out.put("capabilityGaps", List.copyOf(scanGaps));
        out.put("findings", filtered.size() > limit ? List.copyOf(filtered.subList(0, limit)) : List.copyOf(filtered));
        return Collections.unmodifiableMap(out);
    }

    public static Map<String, Object> buildFailCloseCascadeView(
            KnowledgeGraph graph,
            String seedService,
            int maxHops,
            Map<String, Integer> retryMultipliers,
            int limit) {
        Objects.requireNonNull(graph, "graph");
        var callGraph = FailCloseResilienceAnalyzer.extractCallGraph(graph);
        var summaryScan = collectCapturedErrorSummaries(graph);
        var summaries = summaryScan.value();
        var singleHop = FailCloseResilienceAnalyzer.analyze(
                graph, callGraph, summaries, FailCloseResilienceAnalyzer.AnalysisConfig.defaults());
        var blast = FailCloseResilienceAnalyzer.analyzeTransitiveBlastRadius(
                singleHop, callGraph, retryMultipliers, maxHops);

        String seedNorm = seedService == null ? "" : seedService.strip().toLowerCase(Locale.ROOT);
        var blastByService = new TreeMap<String, Object>();
        for (var e : blast.blastRadiusByService().entrySet()) {
            boolean match = seedNorm.isEmpty()
                    || e.getKey().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || e.getValue().transitivelyAffectedUpstreamServices().stream()
                            .anyMatch(s -> s.toLowerCase(Locale.ROOT).contains(seedNorm));
            if (match) {
                blastByService.put(e.getKey(), e.getValue().toView());
            }
        }

        var chains = new ArrayList<Map<String, Object>>();
        int maxObservedHops = 0;
        for (var ch : blast.allCascadeChains()) {
            maxObservedHops = Math.max(maxObservedHops, ch.hopCount());
            boolean match = seedNorm.isEmpty()
                    || ch.entryService().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || ch.terminalService().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || ch.serviceChain().stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).contains(seedNorm));
            if (match && chains.size() < limit) {
                chains.add(ch.toView());
            }
        }

        var retryChains = new ArrayList<Map<String, Object>>();
        for (var ch : blast.retryStormChains()) {
            boolean match = seedNorm.isEmpty()
                    || ch.entryService().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || ch.terminalService().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || ch.serviceChain().stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).contains(seedNorm));
            if (match && retryChains.size() < limit) {
                retryChains.add(ch.toView());
            }
        }

        var pairViews = new ArrayList<Map<String, Object>>();
        int fcCount = 0;
        int foCount = 0;
        int mixedCount = 0;
        int unkCount = 0;
        for (var ps : singleHop.pairSummaries().values()) {
            switch (ps.aggregateVerdict()) {
                case FAIL_CLOSE -> fcCount++;
                case FAIL_OPEN -> foCount++;
                case MIXED_PATHS -> mixedCount++;
                case UNKNOWN -> unkCount++;
            }
            if (seedNorm.isEmpty()
                    || ps.inboundService().toLowerCase(Locale.ROOT).contains(seedNorm)
                    || ps.outboundService().toLowerCase(Locale.ROOT).contains(seedNorm)) {
                if (pairViews.size() < limit) {
                    pairViews.add(ps.toView());
                }
            }
        }

        var singleHopMap = new LinkedHashMap<String, Object>();
        singleHopMap.put("reportDigest", singleHop.graphDigest().value());
        singleHopMap.put("totalPairs", singleHop.pairSummaries().size());
        singleHopMap.put("failClosePairs", fcCount);
        singleHopMap.put("failOpenPairs", foCount);
        singleHopMap.put("mixedPathsPairs", mixedCount);
        singleHopMap.put("unknownPairs", unkCount);
        singleHopMap.put("pairs", List.copyOf(pairViews));
        singleHopMap.put("gapCount", singleHop.gaps().size());
        singleHopMap.put("gaps", singleHop.gaps().stream()
                .limit(50)
                .map(FailCloseResilienceAnalyzer::gapToView)
                .toList());

        var scanGaps = new ArrayList<Map<String, Object>>();
        if (summaryScan.truncatedByScanLimit()) {
            scanGaps.add(passiveScanGap("fail-close-cascade", summaryScan.scannedFiles(), summaryScan.totalCandidateFiles()));
        }
        if (!summaryScan.failedPaths().isEmpty()) {
            scanGaps.add(passiveScanParseFailureGap("fail-close-cascade", summaryScan.failedPaths()));
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("schema", "evo.fail-close-cascade:v1");
        out.put("trustTier", singleHop.trustTier().name());
        out.put("graph", graph.identity().value());
        out.put("seedService", seedService == null ? "" : seedService.strip());
        out.put("maxHopsRequested", maxHops);
        out.put("maxObservedHops", maxObservedHops);
        out.put("reportDigest", blast.reportDigest().value());
        out.put("singleHopReport", Collections.unmodifiableMap(singleHopMap));
        out.put("blastRadiusByService", Collections.unmodifiableMap(blastByService));
        out.put("cascadeChainCount", chains.size());
        out.put("cascadeChains", List.copyOf(chains));
        out.put("retryStormChainCount", retryChains.size());
        out.put("retryStormChains", List.copyOf(retryChains));
        out.put("truncated", summaryScan.truncatedByScanLimit());
        out.put("scanTruncated", summaryScan.truncatedByScanLimit());
        out.put("scannedFiles", summaryScan.scannedFiles());
        out.put("totalCandidateFiles", summaryScan.totalCandidateFiles());
        out.put("failedFiles", summaryScan.failedPaths().size());
        out.put("scanLimit", MAX_PASSIVE_SOURCE_SCAN);
        out.put("capabilityGaps", List.copyOf(scanGaps));
        return Collections.unmodifiableMap(out);
    }

    // -------------------------------------------------------------------------
    // Internal Passive Helpers
    // -------------------------------------------------------------------------

    private static List<String> selectContexts(KnowledgeGraph graph, String requestedContext) {
        if (requestedContext != null && !requestedContext.isBlank()) {
            boolean found = graph.contexts().stream().anyMatch(c -> c.identity().equals(requestedContext));
            return found ? List.of(requestedContext) : List.of(requestedContext);
        }
        var ids = new ArrayList<String>();
        for (var c : graph.contexts()) {
            ids.add(c.identity());
        }
        return ids;
    }

    private static void collectWitness(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            Map<String, List<Map<String, Object>>> witnessByRegion) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"spring.witness".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            String regionId = digestString(obj.get("factRegionIdentity"));
            if (regionId.isEmpty()) continue;
            var view = new LinkedHashMap<String, Object>();
            view.put("witnessIdentity", node.identity());
            view.put("expected", obj.containsKey("expected") ? obj.get("expected") : obj.getOrDefault("expectedTruth", ""));
            Object assignment = obj.get("assignment");
            if (assignment == null) {
                assignment = flattenAssignment(obj.get("deltaAssignment"), obj.get("fullAssignment"));
            }
            if (assignment != null) view.put("assignment", assignment);
            if (obj.containsKey("world")) view.put("world", obj.get("world"));
            witnessByRegion.computeIfAbsent(regionId, k -> new ArrayList<>()).add(Collections.unmodifiableMap(view));
        }
    }

    private static void collectCondition(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            Map<String, Map<String, Object>> conditionById) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"spring.condition".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            String exprText = "";
            boolean spelPb = false;
            if (obj.get("expression") instanceof Map<?, ?> em) {
                exprText = str(em.get("spelling"));
                if (exprText.isEmpty()) exprText = str(em.get("kind"));
                String k = str(em.get("kind")).toUpperCase(Locale.ROOT);
                spelPb = k.contains("PB_LOWERED") || Boolean.TRUE.equals(em.get("spelPbLowered"))
                        || isProvenSpelPbThreshold(exprText);
            }
            var cond = new LinkedHashMap<String, Object>();
            cond.put("identity", node.identity());
            cond.put("predicate", exprText);
            cond.put("spelPbLowered", spelPb);
            conditionById.put(node.identity(), Collections.unmodifiableMap(cond));
        }
    }

    private static void collectCandidate(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            Map<String, Map<String, Object>> candidateById) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"spring.candidate".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            var m = new LinkedHashMap<String, Object>();
            m.put("identity", node.identity());
            if (obj.get("declaredNameKey") instanceof Map<?, ?> names && names.get("primary") instanceof String p) {
                m.put("beanName", p);
            }
            if (obj.get("declaredType") instanceof Map<?, ?> dt && dt.get("qualifiedName") instanceof String qn) {
                m.put("beanType", qn);
            }
            candidateById.put(node.identity(), Collections.unmodifiableMap(m));
        }
    }

    private static void collectRegistrationEvent(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            Map<String, String> regEventToCandidate) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"spring.registration-event".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            String cand = digestString(obj.get("candidate"));
            if (!cand.isEmpty()) {
                regEventToCandidate.put(node.identity(), cand);
            }
        }
    }

    private static void collectSymbolicTraces(
            KnowledgeGraph graph,
            Map<String, Map<String, Object>> traceByFormula,
            Map<String, Map<String, Object>> traceByTrueFact,
            Map<String, Map<String, Object>> traceByFalseFact) {
        for (var ev : graph.evidence()) {
            if (!"spring.symbolic-trace".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            String formulaId = digestString(obj.get("region"));
            if (formulaId.isEmpty()) continue;
            Map<String, Object> assignment = flattenAssignment(null, obj.get("representative"));
            var trueViewMap = new LinkedHashMap<String, Object>();
            trueViewMap.put("formulaDigest", formulaId);
            trueViewMap.put("expected", "TRUE");
            trueViewMap.put("assignment", assignment != null ? assignment : Map.of());
            trueViewMap.put("replayed", Boolean.TRUE.equals(obj.get("replayed")));
            trueViewMap.put("source", "SYMBOLIC_TRACE");
            var unmodTrue = Collections.unmodifiableMap(trueViewMap);

            var falseViewMap = new LinkedHashMap<String, Object>(trueViewMap);
            falseViewMap.put("expected", "FALSE");
            var unmodFalse = Collections.unmodifiableMap(falseViewMap);

            traceByFormula.putIfAbsent(formulaId, unmodTrue);
            indexTraceFacts(obj.get("facts"), unmodTrue, unmodFalse, traceByTrueFact, traceByFalseFact);
            if (obj.get("factPages") instanceof List<?> pages) {
                for (Object pageRef : pages) {
                    String digestStr = digestString(pageRef);
                    if (digestStr.isEmpty()) continue;
                    try {
                        var pageEv = graph.evidence(new ContentDigest(digestStr)).orElse(null);
                        if (pageEv == null) continue;
                        var pageObj = parseObj(pageEv.canonicalJson());
                        indexTraceFacts(pageObj.get("facts"), unmodTrue, unmodFalse, traceByTrueFact, traceByFalseFact);
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
    }

    private static void indexTraceFacts(
            Object factsObj,
            Map<String, Object> trueView,
            Map<String, Object> falseView,
            Map<String, Map<String, Object>> traceByTrueFact,
            Map<String, Map<String, Object>> traceByFalseFact) {
        if (factsObj instanceof Map<?, ?> factsMap) {
            for (var fe : factsMap.entrySet()) {
                String fk = digestString(fe.getKey());
                if (fk.isEmpty() && fe.getKey() != null) fk = String.valueOf(fe.getKey()).strip();
                if (fk.isEmpty()) continue;
                String val = String.valueOf(fe.getValue()).strip().toUpperCase(Locale.ROOT);
                if ("TRUE".equals(val)) {
                    traceByTrueFact.putIfAbsent(fk, trueView);
                } else if ("FALSE".equals(val)) {
                    traceByFalseFact.putIfAbsent(fk, falseView);
                }
            }
        } else if (factsObj instanceof List<?> pairs) {
            for (Object item : pairs) {
                if (!(item instanceof List<?> pair) || pair.size() < 2) continue;
                String fk = digestString(pair.get(0));
                if (fk.isEmpty() && pair.get(0) != null) fk = String.valueOf(pair.get(0)).strip();
                if (fk.isEmpty()) continue;
                String val = String.valueOf(pair.get(1)).strip().toUpperCase(Locale.ROOT);
                if ("TRUE".equals(val)) {
                    traceByTrueFact.putIfAbsent(fk, trueView);
                } else if ("FALSE".equals(val)) {
                    traceByFalseFact.putIfAbsent(fk, falseView);
                }
            }
        }
    }

    private static void collectConditionalFact(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            Map<String, Map<String, Object>> factById) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"spring.fact-key".equals(ev.family())) continue;
            var obj = parseObj(ev.canonicalJson());
            var m = new LinkedHashMap<String, Object>();
            m.put("identity", node.identity());
            m.put("kind", str(obj.get("kind")));
            m.put("bindingOwner", str(obj.get("bindingOwner")));
            String def = digestString(obj.get("definition"));
            if (!def.isEmpty()) m.put("definition", def);
            String tgt = digestString(obj.get("target"));
            if (!tgt.isEmpty()) m.put("target", tgt);
            factById.put(node.identity(), Collections.unmodifiableMap(m));
        }
    }

    private static void collectTruthRegion(
            KnowledgeGraph graph,
            String context,
            KnowledgeGraph.Node node,
            List<Map<String, Object>> out) {
        for (var ref : node.evidence()) {
            var ev = graph.evidence(ref).orElse(null);
            if (ev == null) continue;
            if (!"spring.symbolic-region".equals(ev.family()) && !"spring.explicit-region".equals(ev.family())) {
                continue;
            }
            var obj = parseObj(ev.canonicalJson());
            if (!(obj.get("region") instanceof Map<?, ?> rawReg)) continue;
            var region = GraphJson.object(rawReg);
            var m = new LinkedHashMap<String, Object>();
            m.put("identity", node.identity());
            m.put("context", context);
            m.put("encoding", str(obj.get("encoding")));
            String factId = "";
            if (region.get("fact") instanceof Map<?, ?> fm) {
                factId = digestString(fm.get("identity"));
                if (factId.isEmpty()) {
                    factId = digestString(fm);
                }
                String defId = digestString(fm.get("definition"));
                if (defId.isEmpty()) {
                    defId = digestString(fm.get("target"));
                }
                if (!defId.isEmpty()) {
                    m.put("definitionId", defId);
                }
                if (fm.get("kind") instanceof String fk && !fk.isBlank()) {
                    m.put("factKind", fk.strip());
                }
            } else {
                factId = digestString(region.get("fact"));
            }
            m.put("factId", factId);

            if ("spring.explicit-region".equals(ev.family())) {
                int tCount = sizeOfList(region.get("trueWorlds"));
                int fCount = sizeOfList(region.get("falseWorlds"));
                int uCount = sizeOfList(region.get("unknownWorlds"));
                int total = tCount + fCount + uCount;

                String explicitCls = str(region.get("classification")).toUpperCase(Locale.ROOT);
                boolean hasFeasibilityMap = region.get("feasibility") instanceof Map<?, ?>;
                boolean enumerationComplete = true;
                int unknownFeasibilityWorlds = 0;
                String feasibilityStatus = "";
                if (hasFeasibilityMap) {
                    var feas = GraphJson.object(region.get("feasibility"));
                    feasibilityStatus = str(feas.get("status")).toUpperCase(Locale.ROOT);
                    enumerationComplete = Boolean.TRUE.equals(feas.get("enumerationComplete"));
                    unknownFeasibilityWorlds = feas.get("unknownFeasibilityWorlds") instanceof Number n
                            ? n.intValue() : 0;
                    m.put("enumerationComplete", enumerationComplete);
                    if (!feasibilityStatus.isEmpty()) {
                        m.put("feasibilityStatus", feasibilityStatus);
                    }
                }

                String truth;
                if (hasFeasibilityMap && (!enumerationComplete || unknownFeasibilityWorlds > 0
                        || (!feasibilityStatus.isEmpty() && !"FEASIBLE".equals(feasibilityStatus)))) {
                    truth = "UNKNOWN";
                } else if (Set.of("MUST", "MAY", "NEVER", "UNKNOWN").contains(explicitCls)) {
                    truth = explicitCls;
                } else {
                    truth = uCount > 0 ? "UNKNOWN"
                            : (tCount > 0 && fCount == 0 ? "MUST"
                            : (tCount == 0 && fCount > 0 ? "NEVER" : (tCount > 0 ? "MAY" : "UNKNOWN")));
                }

                m.put("truth", truth);
                m.put("validWorldCount", tCount + fCount);
                m.put("trueWorldCount", tCount);
                m.put("totalWorldCount", total);
                if (!"UNKNOWN".equals(truth)) {
                    m.put("ratioSource", "ENUMERATED_WORLDS");
                    if (total > 0 && "MAY".equals(truth)) {
                        m.put("mayExposureRatio", BigDecimal.valueOf((double) tCount / total).setScale(4, RoundingMode.HALF_UP));
                    } else if ("MUST".equals(truth)) {
                        m.put("mayExposureRatio", BigDecimal.ONE);
                    } else if ("NEVER".equals(truth)) {
                        m.put("mayExposureRatio", BigDecimal.ZERO);
                    }
                }
            } else {
                String cls = str(region.get("classification")).toUpperCase(Locale.ROOT);
                String truth = Set.of("MUST", "MAY", "NEVER", "UNKNOWN").contains(cls) ? cls : "UNKNOWN";
                m.put("truth", truth);
                String trueFormula = digestString(region.get("trueRegion"));
                String falseFormula = digestString(region.get("falseRegion"));
                if (!trueFormula.isEmpty()) m.put("trueFormula", trueFormula);
                if (!falseFormula.isEmpty()) m.put("falseFormula", falseFormula);
                if (region.get("mayExposureRatio") instanceof Number n) {
                    m.put("mayExposureRatio", BigDecimal.valueOf(n.doubleValue()).setScale(4, RoundingMode.HALF_UP));
                    m.put("ratioSource", "PROJECTED_DDNNF");
                } else if ("MUST".equals(truth)) {
                    m.put("mayExposureRatio", BigDecimal.ONE);
                    m.put("ratioSource", "PROJECTED_DDNNF");
                } else if ("NEVER".equals(truth)) {
                    m.put("mayExposureRatio", BigDecimal.ZERO);
                    m.put("ratioSource", "PROJECTED_DDNNF");
                }
                BigInteger exactCount = parseBigInteger(region.get("validWorldCount"));
                if (exactCount != null) {
                    m.put("validWorldCount", exactCount);
                    m.put("totalWorldCount", exactCount);
                    m.put("validWorldCountExact", exactCount.toString());
                }
            }
            String pred = region.get("predicate") instanceof String s ? s : "";
            m.put("predicate", pred);
            boolean explicitSpelPb = Boolean.TRUE.equals(region.get("spelPbLowered"))
                    || Boolean.TRUE.equals(obj.get("spelPbLowered"));
            boolean parsedSpelThreshold = !pred.isEmpty() && isProvenSpelPbThreshold(pred);
            m.put("spelExpression", pred.contains("#{"));
            m.put("spelPbLowered", explicitSpelPb || parsedSpelThreshold);
            out.add(Collections.unmodifiableMap(m));
        }
    }

    private static boolean isProvenSpelPbThreshold(String expression) {
        if (expression == null || expression.isBlank()) {
            return false;
        }
        return ConditionEvidenceLowering.parseSpelNumericThreshold(expression).isPresent();
    }

    private static BigInteger parseBigInteger(Object raw) {
        if (raw == null) return null;
        if (raw instanceof BigInteger bi) return bi;
        if (raw instanceof BigDecimal bd) return bd.toBigInteger();
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte) {
            return BigInteger.valueOf(((Number) raw).longValue());
        }
        if (raw instanceof Number n) {
            return new BigDecimal(n.toString()).toBigInteger();
        }
        if (raw instanceof String s) {
            String trimmed = s.strip();
            if (trimmed.matches("-?\\d+")) {
                return new BigInteger(trimmed);
            }
        }
        return null;
    }

    private static String digestString(Object raw) {
        if (raw instanceof String s) return s.strip();
        if (raw instanceof Map<?, ?> map && map.get("value") instanceof String s) return s.strip();
        return "";
    }

    private static Map<String, Object> flattenAssignment(Object deltaObj, Object fullObj) {
        var flat = new LinkedHashMap<String, Object>();
        if (deltaObj instanceof Map<?, ?> dm) {
            extractBaselinePairs(dm.get("baselineValues"), flat);
            extractSourceChoices(dm.get("sourceChoices"), flat);
        }
        if (flat.isEmpty() && fullObj instanceof Map<?, ?> fm) {
            extractBaselinePairs(fm.get("baseline"), flat);
            extractSourceChoices(fm.get("sourceChoices"), flat);
        }
        return flat.isEmpty() ? null : Collections.unmodifiableMap(flat);
    }

    private static void extractBaselinePairs(Object listObj, Map<String, Object> out) {
        if (listObj instanceof Map<?, ?> mapObj) {
            for (var e : mapObj.entrySet()) {
                String key = extractVarName(e.getKey());
                String val = extractVarValue(e.getValue());
                if (!key.isEmpty()) {
                    out.put(key, val);
                }
            }
            return;
        }
        if (!(listObj instanceof List<?> list)) return;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                String key = extractVarName(m.get("variable"));
                String val = extractVarValue(m.get("value"));
                if (!key.isEmpty()) {
                    out.put(key, val);
                }
            } else if (item instanceof List<?> pair && pair.size() >= 2) {
                String key = extractVarName(pair.get(0));
                String val = extractVarValue(pair.get(1));
                if (!key.isEmpty()) {
                    out.put(key, val);
                }
            }
        }
    }

    private static void extractSourceChoices(Object listObj, Map<String, Object> out) {
        if (!(listObj instanceof List<?> list)) return;
        for (Object item : list) {
            Map<?, ?> m = null;
            if (item instanceof Map<?, ?> directMap) {
                m = directMap;
            } else if (item instanceof List<?> pair && pair.size() >= 2 && pair.get(1) instanceof Map<?, ?> valMap) {
                m = valMap;
            }
            if (m != null && m.get("source") instanceof String s && !s.isBlank()) {
                out.put("profileSource", s);
            }
        }
    }

    private static String extractVarName(Object varObj) {
        if (varObj instanceof String s) return s;
        if (varObj instanceof Map<?, ?> m) {
            String kind = str(m.get("kind")).toUpperCase(Locale.ROOT);
            String name = m.get("name") instanceof String s ? s : "";
            if ("PROFILE".equals(kind) && !name.isEmpty()) {
                return "profile:" + name;
            }
            if (!name.isEmpty()) return name;
            if (m.get("key") instanceof String s) return s;
            if (m.get("property") instanceof String s) return s;
        }
        return "";
    }

    private static String extractVarValue(Object valObj) {
        if (valObj == null) return "";
        if (valObj instanceof String s) return s;
        if (valObj instanceof Boolean || valObj instanceof Number) return String.valueOf(valObj);
        if (valObj instanceof Map<?, ?> m) {
            if (m.get("exact") instanceof String s) return s;
            if (m.get("bool") instanceof Boolean b) return String.valueOf(b);
            if (m.get("webMode") instanceof String s) return s;
            if ("MISSING".equalsIgnoreCase(str(m.get("kind")))) return "<missing>";
            if (m.get("value") instanceof String s) return s;
            if (m.get("literal") instanceof String s) return s;
            if (m.get("kind") instanceof String s) return s;
        }
        return String.valueOf(valObj);
    }

    private static SpringProxyTrapDetector.ProxyModeTruth inferProxyModeTruth(KnowledgeGraph graph) {
        var index = CapturedFileIndex.forGraph(graph);
        Boolean foundSetting = null;
        for (var entry : index.entries()) {
            String lower = entry.path().toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".yml") && !lower.endsWith(".yaml") && !lower.endsWith(".properties")) {
                continue;
            }
            if (!lower.contains("application") && !lower.contains("bootstrap")) continue;
            var read = index.read(graph, entry.path(), 1, 500);
            if (!read.found() || read.content() == null) continue;
            String content = read.content();
            if (content.contains("proxy-target-class")) {
                if (content.matches("(?s).*proxy-target-class\\s*[:=]\\s*false\\b.*")) {
                    return SpringProxyTrapDetector.ProxyModeTruth.MUST_JDK_PROXY;
                }
                if (content.matches("(?s).*proxy-target-class\\s*[:=]\\s*true\\b.*")) {
                    foundSetting = Boolean.TRUE;
                }
            }
        }
        return foundSetting == Boolean.TRUE
                ? SpringProxyTrapDetector.ProxyModeTruth.MUST_CGLIB
                : SpringProxyTrapDetector.ProxyModeTruth.MAY_BOTH_MODES;
    }

    private record PassiveScanResult<T>(
            T value,
            int scannedFiles,
            int totalCandidateFiles,
            boolean truncatedByScanLimit,
            List<String> failedPaths) {
    }

    private static Map<String, Object> passiveScanGap(String surface, int scannedFiles, int totalCandidateFiles) {
        var gap = new LinkedHashMap<String, Object>();
        gap.put("reasonCode", "PASSIVE_SOURCE_SCAN_LIMIT");
        gap.put("category", "OPERATIONAL_BOUND");
        gap.put("surface", surface);
        gap.put("scannedFiles", scannedFiles);
        gap.put("totalCandidateFiles", totalCandidateFiles);
        gap.put("scanLimit", MAX_PASSIVE_SOURCE_SCAN);
        gap.put("message", "Passive fallback scan inspected " + scannedFiles + " of " + totalCandidateFiles
                + " candidate source files (limit " + MAX_PASSIVE_SOURCE_SCAN + "); remaining files were not scanned.");
        return Collections.unmodifiableMap(gap);
    }

    private static Map<String, Object> passiveScanParseFailureGap(String surface, List<String> failedPaths) {
        var gap = new LinkedHashMap<String, Object>();
        gap.put("reasonCode", "PASSIVE_SOURCE_SCAN_PARSE_FAILED");
        gap.put("category", "PARSE_OR_ANALYSIS_FAILURE");
        gap.put("surface", surface);
        gap.put("failedFiles", failedPaths.size());
        gap.put("samplePaths", failedPaths.size() > 10 ? List.copyOf(failedPaths.subList(0, 10)) : List.copyOf(failedPaths));
        gap.put("message", "Passive fallback scan encountered " + failedPaths.size()
                + " unparseable or failing candidate source file(s) in surface " + surface + ".");
        return Collections.unmodifiableMap(gap);
    }

    private static PassiveScanResult<List<Map<String, Object>>> scanCapturedJavaForProxyTraps(
            KnowledgeGraph graph,
            SpringProxyTrapDetector.ProxyModeTruth proxyModeTruth) {
        var index = CapturedFileIndex.forGraph(graph);
        var beanClasses = new ArrayList<SpringProxyTrapDetector.BeanClassInfo>();
        var intraCalls = new ArrayList<SpringProxyTrapDetector.IntraClassCall>();
        var aopAdvices = new ArrayList<SpringAopMetadataExtractor.AdviceDeclaration>();
        var aopPointcuts = new ArrayList<SpringAopMetadataExtractor.PointcutDefinition>();
        var aopTargets = new ArrayList<SpringAopMetadataExtractor.TargetMethodDescriptor>();
        var failedPaths = new ArrayList<String>();
        var parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

        int scanned = 0;
        int totalCandidates = 0;
        for (var entry : index.entries()) {
            if (!"java".equals(entry.language())) continue;
            var read = index.read(graph, entry.path(), 1, 1500);
            if (!read.found() || read.content() == null || !hasSpringProxyHint(read.content())) continue;
            totalCandidates++;
            if (scanned >= MAX_PASSIVE_SOURCE_SCAN) continue;
            scanned++;
            try {
                var parsed = parser.parse(read.content());
                if (parsed.getResult().isEmpty()) {
                    failedPaths.add(entry.path());
                    continue;
                }
                collectProxyCandidates(
                        parsed.getResult().orElseThrow(), entry.path(),
                        beanClasses, intraCalls, aopAdvices, aopPointcuts, aopTargets);
            } catch (RuntimeException ex) {
                failedPaths.add(entry.path() + ":" + ex.getClass().getSimpleName());
            }
        }
        if (beanClasses.isEmpty()) {
            return new PassiveScanResult<>(List.of(), scanned, totalCandidates,
                    totalCandidates > scanned, List.copyOf(failedPaths));
        }
        var aopResult = reconstructAopResultFromGraphOrSource(
                graph, aopAdvices, aopPointcuts, aopTargets);
        var result = SpringProxyTrapDetector.detectVariabilityAware(
                graph.snapshot(),
                beanClasses,
                intraCalls,
                aopResult,
                proxyModeTruth);
        var list = new ArrayList<Map<String, Object>>(result.findings().size());
        for (var finding : result.findings()) {
            var m = new LinkedHashMap<String, Object>(finding.toEvidencePayload());
            m.put("proxyModeTruth", proxyModeTruth.name());
            list.add(Collections.unmodifiableMap(m));
        }
        return new PassiveScanResult<>(Collections.unmodifiableList(list), scanned, totalCandidates,
                totalCandidates > scanned, List.copyOf(failedPaths));
    }

    private static SpringAopMetadataExtractor.Result reconstructAopResultFromGraphOrSource(
            KnowledgeGraph graph,
            List<SpringAopMetadataExtractor.AdviceDeclaration> advices,
            List<SpringAopMetadataExtractor.PointcutDefinition> pointcuts,
            List<SpringAopMetadataExtractor.TargetMethodDescriptor> targets) {
        var adviceEdges = new ArrayList<SpringAopMetadataExtractor.AdviceEdge>();
        var proxiedEdges = new ArrayList<SpringAopMetadataExtractor.ProxiedBeanEdge>();
        for (var ev : graph.evidence()) {
            if (!SpringAopMetadataExtractor.EVIDENCE_FAMILY_AOP_ADVICE.equals(ev.family())) continue;
            var m = parseObj(ev.canonicalJson());
            String edgeType = str(m.get("edgeType"));
            if (SpringAopMetadataExtractor.EDGE_ADVISES_METHOD.equals(edgeType)) {
                try {
                    var kind = SpringAopMetadataExtractor.AdviceKind.valueOf(str(m.get("adviceKind")));
                    int order = m.get("order") instanceof Number n ? n.intValue() : Integer.MAX_VALUE;
                    int line = m.get("line") instanceof Number n ? n.intValue() : 1;
                    adviceEdges.add(new SpringAopMetadataExtractor.AdviceEdge(
                            str(m.get("aspectClass")), str(m.get("adviceMethod")), kind, order,
                            str(m.get("pointcut")), str(m.get("targetClass")), str(m.get("targetMethod")),
                            str(m.get("sourceFile")), line,
                            com.evolution.analysis.contract.semantic.TrustTier.SOURCE_SYNTAX));
                } catch (IllegalArgumentException ignored) {}
            } else if (SpringAopMetadataExtractor.EDGE_PROXIED_BY_ASPECT.equals(edgeType)) {
                int order = m.get("order") instanceof Number n ? n.intValue() : Integer.MAX_VALUE;
                var kinds = new ArrayList<SpringAopMetadataExtractor.AdviceKind>();
                if (m.get("adviceKinds") instanceof List<?> rawKinds) {
                    for (Object k : rawKinds) {
                        try {
                            kinds.add(SpringAopMetadataExtractor.AdviceKind.valueOf(String.valueOf(k)));
                        } catch (IllegalArgumentException ignored) {}
                    }
                }
                proxiedEdges.add(new SpringAopMetadataExtractor.ProxiedBeanEdge(
                        str(m.get("targetClass")), str(m.get("aspectClass")), order, kinds,
                        com.evolution.analysis.contract.semantic.TrustTier.SOURCE_SYNTAX));
            }
        }
        if (!adviceEdges.isEmpty() || !proxiedEdges.isEmpty()) {
            return new SpringAopMetadataExtractor.Result(
                    graph.identity(), List.copyOf(advices), List.copyOf(pointcuts),
                    adviceEdges, proxiedEdges, List.of());
        }
        if (!advices.isEmpty() || !pointcuts.isEmpty()) {
            return SpringAopMetadataExtractor.match(graph.snapshot(), advices, pointcuts, targets);
        }
        return SpringAopMetadataExtractor.Result.empty();
    }

    private static void collectProxyCandidates(
            CompilationUnit cu,
            String path,
            List<SpringProxyTrapDetector.BeanClassInfo> beanClasses,
            List<SpringProxyTrapDetector.IntraClassCall> intraCalls,
            List<SpringAopMetadataExtractor.AdviceDeclaration> aopAdvices,
            List<SpringAopMetadataExtractor.PointcutDefinition> aopPointcuts,
            List<SpringAopMetadataExtractor.TargetMethodDescriptor> aopTargets) {
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        for (var cls : cu.findAll(ClassOrInterfaceDeclaration.class)) {
            if (cls.isInterface()) continue;
            String fqn = pkg.isEmpty() ? cls.getNameAsString() : pkg + "." + cls.getNameAsString();
            var clsAnns = annotationNames(cls.getAnnotations());
            var clsMods = modifierNames(cls.getModifiers());
            boolean isAspect = clsAnns.contains("Aspect") || clsAnns.contains("org.aspectj.lang.annotation.Aspect");
            int aspectOrder = Integer.MAX_VALUE;
            for (var ann : cls.getAnnotations()) {
                if ("Order".equals(ann.getNameAsString()) || "org.springframework.core.annotation.Order".equals(ann.getNameAsString())) {
                    String raw = ann.toString();
                    var matcher = java.util.regex.Pattern.compile("(-?\\d+)").matcher(raw);
                    if (matcher.find()) {
                        try { aspectOrder = Integer.parseInt(matcher.group(1)); } catch (NumberFormatException ignored) {}
                    }
                }
            }
            var interfaces = new TreeSet<String>();
            for (var impl : cls.getImplementedTypes()) {
                interfaces.add(impl.getNameAsString());
            }
            var superTypes = new TreeSet<String>(interfaces);
            for (var ext : cls.getExtendedTypes()) {
                superTypes.add(ext.getNameAsString());
            }
            var injectedSelfNames = new HashSet<String>();
            var concreteInjections = new TreeSet<String>();
            for (FieldDeclaration field : cls.getFields()) {
                var fieldAnns = annotationNames(field.getAnnotations());
                boolean autowired = fieldAnns.stream().anyMatch(a -> a.endsWith("Autowired") || a.endsWith("Inject") || a.endsWith("Resource"));
                String typeName = field.getElementType().asString();
                if (autowired) {
                    concreteInjections.add(typeName);
                    if (typeName.equals(cls.getNameAsString()) || typeName.equals(fqn)) {
                        field.getVariables().forEach(v -> injectedSelfNames.add(v.getNameAsString()));
                    }
                }
            }
            var methods = new ArrayList<SpringProxyTrapDetector.MethodInfo>();
            var methodNames = new HashSet<String>();
            for (MethodDeclaration m : cls.getMethods()) {
                methodNames.add(m.getNameAsString());
            }
            for (MethodDeclaration m : cls.getMethods()) {
                var mAnns = annotationNames(m.getAnnotations());
                var mMods = modifierNames(m.getModifiers());
                int line = m.getBegin().map(p -> p.line).orElse(1);
                String sig = m.getDeclarationAsString(false, false, false);
                methods.add(new SpringProxyTrapDetector.MethodInfo(fqn, m.getNameAsString(), mMods, mAnns, path, line, sig));
                var paramTypes = new ArrayList<String>(m.getParameters().size());
                for (var param : m.getParameters()) {
                    paramTypes.add(param.getType().asString());
                }
                aopTargets.add(new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        fqn, m.getNameAsString(), m.getType().asString(), paramTypes,
                        mMods, clsAnns, mAnns, superTypes, path, line));
                if (isAspect) {
                    for (var ann : m.getAnnotations()) {
                        String aName = ann.getNameAsString();
                        String aSimple = aName.contains(".") ? aName.substring(aName.lastIndexOf('.') + 1) : aName;
                        String expr = extractAnnotationExprValue(ann);
                        if ("Pointcut".equals(aSimple) && !expr.isBlank()) {
                            aopPointcuts.add(new SpringAopMetadataExtractor.PointcutDefinition(
                                    fqn, m.getNameAsString(), expr, path, line));
                        } else {
                            SpringAopMetadataExtractor.AdviceKind advKind = switch (aSimple) {
                                case "Around" -> SpringAopMetadataExtractor.AdviceKind.AROUND;
                                case "Before" -> SpringAopMetadataExtractor.AdviceKind.BEFORE;
                                case "AfterReturning" -> SpringAopMetadataExtractor.AdviceKind.AFTER_RETURNING;
                                case "AfterThrowing" -> SpringAopMetadataExtractor.AdviceKind.AFTER_THROWING;
                                case "After" -> SpringAopMetadataExtractor.AdviceKind.AFTER;
                                default -> null;
                            };
                            if (advKind != null) {
                                aopAdvices.add(new SpringAopMetadataExtractor.AdviceDeclaration(
                                        fqn, m.getNameAsString(), advKind, aspectOrder, expr, path, line,
                                        com.evolution.analysis.contract.semantic.TrustTier.SOURCE_SYNTAX));
                            }
                        }
                    }
                }
                m.findAll(MethodCallExpr.class).forEach(call -> {
                    String targetName = call.getNameAsString();
                    if (!methodNames.contains(targetName)) return;
                    boolean directSelf = false;
                    if (call.getScope().isEmpty()) {
                        directSelf = true;
                    } else if (call.getScope().orElseThrow() instanceof ThisExpr) {
                        directSelf = true;
                    } else if (call.getScope().orElseThrow() instanceof NameExpr ne && injectedSelfNames.contains(ne.getNameAsString())) {
                        directSelf = false;
                    } else if (call.getScope().orElseThrow() instanceof FieldAccessExpr fa && injectedSelfNames.contains(fa.getNameAsString())) {
                        directSelf = false;
                    } else {
                        return;
                    }
                    int callLine = call.getBegin().map(p -> p.line).orElse(line);
                    intraCalls.add(new SpringProxyTrapDetector.IntraClassCall(
                            fqn, m.getNameAsString(), targetName, directSelf, path, callLine, sig, ""));
                });
            }
            boolean isBean = !clsAnns.isEmpty() || methods.stream().anyMatch(mi -> !mi.annotations().isEmpty());
            int clsLine = cls.getBegin().map(p -> p.line).orElse(1);
            beanClasses.add(new SpringProxyTrapDetector.BeanClassInfo(
                    fqn, clsMods, clsAnns, isBean, methods, path, clsLine, interfaces, concreteInjections));
        }
    }

    private static String extractAnnotationExprValue(AnnotationExpr ann) {
        if (ann.isSingleMemberAnnotationExpr()) {
            return stripQuotes(ann.asSingleMemberAnnotationExpr().getMemberValue().toString());
        }
        if (ann.isNormalAnnotationExpr()) {
            String fallback = "";
            for (var pair : ann.asNormalAnnotationExpr().getPairs()) {
                String k = pair.getNameAsString();
                if ("pointcut".equals(k)) {
                    return stripQuotes(pair.getValue().toString());
                }
                if ("value".equals(k)) {
                    fallback = stripQuotes(pair.getValue().toString());
                }
            }
            return fallback;
        }
        return "";
    }

    private static String stripQuotes(String s) {
        String t = s == null ? "" : s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static PassiveScanResult<Map<String, List<FailCloseResilienceAnalyzer.MethodErrorSummary>>> collectCapturedErrorSummaries(
            KnowledgeGraph graph) {
        var index = CapturedFileIndex.forGraph(graph);
        var byMethod = new TreeMap<String, List<FailCloseResilienceAnalyzer.MethodErrorSummary>>();
        var failedPaths = new ArrayList<String>();
        int scanned = 0;
        int totalCandidates = 0;
        for (var entry : index.entries()) {
            String lang = entry.language();
            if (!"java".equals(lang) && !"go".equals(lang)) continue;
            var read = index.read(graph, entry.path(), 1, 1200);
            if (!read.found() || read.content() == null || read.content().isBlank()) continue;
            totalCandidates++;
            if (scanned >= MAX_PASSIVE_SOURCE_SCAN) continue;
            scanned++;
            try {
                List<FailCloseResilienceAnalyzer.MethodErrorSummary> list = "java".equals(lang)
                        ? JavaMethodSlicer.summarizeErrorPropagation(entry.path(), read.content())
                        : GoErrorPropagationSummarizer.summarizeErrorPropagation(entry.path(), read.content());
                for (var s : list) {
                    byMethod.computeIfAbsent(s.methodId(), k -> new ArrayList<>()).add(s);
                }
            } catch (RuntimeException ex) {
                failedPaths.add(entry.path() + ":" + ex.getClass().getSimpleName());
            }
        }
        return new PassiveScanResult<>(byMethod, scanned, totalCandidates,
                totalCandidates > scanned, List.copyOf(failedPaths));
    }

    private static boolean hasSpringProxyHint(String content) {
        for (String hint : SPRING_PROXY_HINTS) {
            if (content.contains(hint)) return true;
        }
        return false;
    }

    private static Set<String> annotationNames(List<AnnotationExpr> anns) {
        var set = new TreeSet<String>();
        for (var a : anns) {
            set.add(a.getNameAsString());
        }
        return set;
    }

    private static Set<String> modifierNames(List<Modifier> mods) {
        var set = new TreeSet<String>();
        for (var m : mods) {
            set.add(m.getKeyword().asString());
        }
        return set;
    }

    private static Map<String, Object> parseObj(String json) {
        try {
            return GraphJson.object(GraphJson.read(json, EVIDENCE_LIMITS));
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static int sizeOfList(Object v) {
        return v instanceof List<?> l ? l.size() : 0;
    }

    private static String str(Object v) {
        return v instanceof String s ? s.strip() : "";
    }
}
