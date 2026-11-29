package com.evolution.backend.query;

import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.javaparser.slice.JavaMethodSlicer;
import com.evolution.analysis.polyglot.FailCloseResilienceAnalyzer;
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
        var conditionByExprOrId = new LinkedHashMap<String, Map<String, Object>>();
        var factById = new LinkedHashMap<String, Map<String, Object>>();
        var rawRegions = new ArrayList<Map<String, Object>>();

        for (String ctx : contexts) {
            for (var node : graph.nodes(ctx)) {
                String kind = node.kind();
                switch (kind) {
                    case "CONFIGURATION_WITNESS" -> collectWitness(graph, node, witnessByRegion);
                    case "CONFIGURATION_CONDITION" -> collectCondition(graph, node, conditionByExprOrId);
                    case "CONDITIONAL_FACT" -> collectConditionalFact(graph, node, factById);
                    case "TRUTH_REGION" -> collectTruthRegion(graph, ctx, node, rawRegions);
                    default -> {}
                }
            }
        }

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
            var enriched = new LinkedHashMap<String, Object>(r);
            if (!factId.isEmpty() && factById.containsKey(factId)) {
                enriched.put("fact", factById.get(factId));
                var f = factById.get(factId);
                if (str(enriched.get("predicate")).isEmpty() && !str(f.get("predicate")).isEmpty()) {
                    enriched.put("predicate", str(f.get("predicate")));
                }
                if (str(enriched.get("sourceFile")).isEmpty() && !str(f.get("sourceFile")).isEmpty()) {
                    enriched.put("sourceFile", str(f.get("sourceFile")));
                    enriched.put("startLine", f.get("startLine"));
                }
            }
            var cond = conditionByExprOrId.get(factId);
            if (cond != null) {
                if (str(enriched.get("predicate")).isEmpty()) {
                    enriched.put("predicate", cond.getOrDefault("predicate", ""));
                }
                if (Boolean.TRUE.equals(cond.get("spelPbLowered"))) {
                    enriched.put("spelPbLowered", true);
                }
            }
            if (Boolean.TRUE.equals(enriched.get("spelPbLowered"))) {
                spelPbLoweredCount++;
            }
            var witnesses = witnessByRegion.getOrDefault(id, List.of());
            if (!witnesses.isEmpty()) {
                enriched.put("minimalWitness", witnesses.getFirst());
                enriched.put("witnesses", witnesses.size() > 4 ? witnesses.subList(0, 4) : witnesses);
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
        if (allFindings.isEmpty()) {
            detectionSource = "CAPTURED_SOURCE_PASSIVE";
            allFindings = scanCapturedJavaForProxyTraps(graph, proxyModeTruth);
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
        out.put("truncated", filtered.size() > limit);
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
        var summaries = collectCapturedErrorSummaries(graph);
        var singleHop = FailCloseResilienceAnalyzer.analyze(graph, summaries);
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
            String regionId = str(obj.get("factRegionIdentity"));
            if (regionId.isEmpty()) continue;
            var view = new LinkedHashMap<String, Object>();
            view.put("witnessIdentity", node.identity());
            view.put("expected", obj.getOrDefault("expected", ""));
            if (obj.containsKey("assignment")) view.put("assignment", obj.get("assignment"));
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
                spelPb = k.contains("SPEL") || exprText.contains("#{");
            }
            var cond = new LinkedHashMap<String, Object>();
            cond.put("identity", node.identity());
            cond.put("predicate", exprText);
            cond.put("spelPbLowered", spelPb);
            conditionById.put(node.identity(), Collections.unmodifiableMap(cond));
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
            if (obj.get("definition") instanceof String def) m.put("definition", def);
            if (obj.get("target") instanceof String tgt) m.put("target", tgt);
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
            if (region.get("fact") instanceof Map<?, ?> fm && fm.get("identity") instanceof String s) {
                factId = s;
            } else if (region.get("fact") instanceof String s) {
                factId = s;
            }
            m.put("factId", factId);

            if ("spring.explicit-region".equals(ev.family())) {
                int tCount = sizeOfList(region.get("trueWorlds"));
                int fCount = sizeOfList(region.get("falseWorlds"));
                int uCount = sizeOfList(region.get("unknownWorlds"));
                int total = tCount + fCount + uCount;
                String truth = uCount > 0 ? "UNKNOWN"
                        : (tCount > 0 && fCount == 0 ? "MUST"
                        : (tCount == 0 && fCount > 0 ? "NEVER" : (tCount > 0 ? "MAY" : "UNKNOWN")));
                m.put("truth", truth);
                m.put("validWorldCount", tCount + fCount);
                m.put("trueWorldCount", tCount);
                m.put("totalWorldCount", total);
                if (total > 0 && "MAY".equals(truth)) {
                    m.put("mayExposureRatio", BigDecimal.valueOf((double) tCount / total).setScale(4, RoundingMode.HALF_UP));
                } else if ("MUST".equals(truth)) {
                    m.put("mayExposureRatio", BigDecimal.ONE);
                } else if ("NEVER".equals(truth)) {
                    m.put("mayExposureRatio", BigDecimal.ZERO);
                }
            } else {
                String cls = str(region.get("classification"));
                m.put("truth", cls.isEmpty() ? "UNKNOWN" : cls);
                if (region.get("mayExposureRatio") instanceof Number n) {
                    m.put("mayExposureRatio", BigDecimal.valueOf(n.doubleValue()).setScale(4, RoundingMode.HALF_UP));
                } else if ("MUST".equals(cls)) {
                    m.put("mayExposureRatio", BigDecimal.ONE);
                } else if ("NEVER".equals(cls)) {
                    m.put("mayExposureRatio", BigDecimal.ZERO);
                }
                if (region.get("validWorldCount") instanceof Number n) {
                    m.put("validWorldCount", n.longValue());
                    m.put("totalWorldCount", n.longValue());
                }
            }
            String pred = region.get("predicate") instanceof String s ? s : "";
            m.put("predicate", pred);
            m.put("spelPbLowered", pred.contains("#{") || pred.toLowerCase(Locale.ROOT).contains("spel"));
            out.add(Collections.unmodifiableMap(m));
        }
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

    private static List<Map<String, Object>> scanCapturedJavaForProxyTraps(
            KnowledgeGraph graph,
            SpringProxyTrapDetector.ProxyModeTruth proxyModeTruth) {
        var index = CapturedFileIndex.forGraph(graph);
        var beanClasses = new ArrayList<SpringProxyTrapDetector.BeanClassInfo>();
        var intraCalls = new ArrayList<SpringProxyTrapDetector.IntraClassCall>();
        var parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

        int scanned = 0;
        for (var entry : index.entries()) {
            if (!"java".equals(entry.language())) continue;
            if (scanned >= MAX_PASSIVE_SOURCE_SCAN) break;
            var read = index.read(graph, entry.path(), 1, 1500);
            if (!read.found() || read.content() == null || !hasSpringProxyHint(read.content())) continue;
            scanned++;
            try {
                var parsed = parser.parse(read.content());
                if (parsed.getResult().isEmpty()) continue;
                collectProxyCandidates(parsed.getResult().orElseThrow(), entry.path(), beanClasses, intraCalls);
            } catch (RuntimeException ignored) {
                // Skip unparseable snippets cleanly
            }
        }
        if (beanClasses.isEmpty()) {
            return List.of();
        }
        var result = SpringProxyTrapDetector.detectVariabilityAware(
                graph.snapshot(),
                beanClasses,
                intraCalls,
                SpringAopMetadataExtractor.Result.empty(),
                proxyModeTruth);
        var list = new ArrayList<Map<String, Object>>(result.findings().size());
        for (var finding : result.findings()) {
            var m = new LinkedHashMap<String, Object>(finding.toEvidencePayload());
            m.put("proxyModeTruth", proxyModeTruth.name());
            list.add(Collections.unmodifiableMap(m));
        }
        return list;
    }

    private static void collectProxyCandidates(
            CompilationUnit cu,
            String path,
            List<SpringProxyTrapDetector.BeanClassInfo> beanClasses,
            List<SpringProxyTrapDetector.IntraClassCall> intraCalls) {
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        for (var cls : cu.findAll(ClassOrInterfaceDeclaration.class)) {
            if (cls.isInterface()) continue;
            String fqn = pkg.isEmpty() ? cls.getNameAsString() : pkg + "." + cls.getNameAsString();
            var clsAnns = annotationNames(cls.getAnnotations());
            var clsMods = modifierNames(cls.getModifiers());
            var interfaces = new TreeSet<String>();
            for (var impl : cls.getImplementedTypes()) {
                interfaces.add(impl.getNameAsString());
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

    private static Map<String, List<FailCloseResilienceAnalyzer.MethodErrorSummary>> collectCapturedErrorSummaries(
            KnowledgeGraph graph) {
        var index = CapturedFileIndex.forGraph(graph);
        var byMethod = new HashMap<String, List<FailCloseResilienceAnalyzer.MethodErrorSummary>>();
        int scanned = 0;
        for (var entry : index.entries()) {
            if (scanned >= MAX_PASSIVE_SOURCE_SCAN) break;
            String lang = entry.language();
            if (!"java".equals(lang) && !"go".equals(lang)) continue;
            var read = index.read(graph, entry.path(), 1, 1200);
            if (!read.found() || read.content() == null || read.content().isBlank()) continue;
            scanned++;
            try {
                List<FailCloseResilienceAnalyzer.MethodErrorSummary> list = "java".equals(lang)
                        ? JavaMethodSlicer.summarizeErrorPropagation(entry.path(), read.content())
                        : GoErrorPropagationSummarizer.summarizeErrorPropagation(entry.path(), read.content());
                for (var s : list) {
                    byMethod.computeIfAbsent(s.methodId(), k -> new ArrayList<>()).add(s);
                }
            } catch (RuntimeException ignored) {
                // Skip unparseable file safely
            }
        }
        return byMethod;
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
