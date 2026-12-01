package com.evolution.backend.query.repair;

import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.backend.query.CapturedFileIndex;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Software Knowledge Graph Regression Test Selection (SKG-RTS).
 * Computes transitive reverse-dependent test closure over captured semantic edges (including
 * cross-context canonical type bridges, member-to-enclosing-file escalation, and conservative
 * unresolved {@code java.observation} recovery under passive offline analysis) and fails closed
 * to {@link SelectionMode#FULL_SUITE} on build, configuration, or unmapped edits.
 */
public final class AffectedTestSelector {
    private static final int MAX_BFS_DEPTH = 12;
    private static final Set<String> STRUCTURAL_EDGE_KINDS = Set.of(
            "graph.contains", "graph.declares", "graph.owns-source");
    private static final Set<String> TYPE_NODE_KINDS = Set.of(
            "TYPE", "CLASS", "INTERFACE", "ENUM", "RECORD");
    private static final Pattern FQN_PATTERN = Pattern.compile(
            "\\b([a-z][A-Za-z0-9_]*(?:\\.[a-z][A-Za-z0-9_]*)+\\.[A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*)\\b");
    private static final Pattern TYPE_IDENT_PATTERN = Pattern.compile("\\b([A-Z][A-Za-z0-9_]{1,80})\\b");

    public enum SelectionMode {
        SELECTED_TESTS,
        FULL_SUITE
    }

    public record SelectedTest(
            String testClass,
            String path,
            int hopDistance,
            String rationale) {
    }

    public record Result(
            SelectionMode mode,
            List<SelectedTest> selectedTests,
            int totalTestClasses,
            double reductionPercent,
            Optional<String> mavenTestFilter,
            String rationale) {
        public Result {
            Objects.requireNonNull(mode);
            selectedTests = List.copyOf(selectedTests == null ? List.of() : selectedTests);
            Objects.requireNonNull(mavenTestFilter);
            rationale = rationale == null ? "" : rationale;
        }
    }

    private AffectedTestSelector() {}

    public static Result select(
            KnowledgeGraph graph,
            String context,
            Collection<String> modifiedPaths) {
        if (graph == null || modifiedPaths == null || modifiedPaths.isEmpty()) {
            return new Result(SelectionMode.FULL_SUITE, List.of(), 0, 0.0,
                    Optional.empty(), "NO_MODIFIED_PATHS_OR_GRAPH");
        }

        var normalizedModified = new LinkedHashSet<String>();
        for (String p : modifiedPaths) {
            if (p != null && !p.isBlank()) {
                normalizedModified.add(CapturedFileIndex.normalizePath(p));
            }
        }
        if (normalizedModified.isEmpty()) {
            return new Result(SelectionMode.FULL_SUITE, List.of(), 0, 0.0,
                    Optional.empty(), "NO_MODIFIED_PATHS_OR_GRAPH");
        }

        var fileIndex = CapturedFileIndex.forGraph(graph);
        var testFilesByPath = new TreeMap<String, String>();
        var testFilesBySimpleName = new TreeMap<String, String>();
        var docPaths = RepairContextPlanner.indexDocumentPaths(graph);

        var candidateTestPaths = new TreeSet<String>();
        for (var entry : fileIndex.entries()) {
            candidateTestPaths.add(CapturedFileIndex.normalizePath(entry.path()));
        }
        for (String p : docPaths.values()) {
            if (p != null && !p.isBlank()) {
                candidateTestPaths.add(CapturedFileIndex.normalizePath(p));
            }
        }
        for (String p : candidateTestPaths) {
            if (isTestFilePath(p)) {
                String cls = simpleTestName(p);
                testFilesByPath.put(p, cls);
                testFilesBySimpleName.putIfAbsent(cls.toLowerCase(Locale.ROOT), p);
            }
        }
        int totalTests = testFilesByPath.size();

        // Conservative safety gate: any build/config/Spring metadata edit triggers full regression suite.
        for (String p : normalizedModified) {
            if (isGlobalConfigOrBuildFile(p)) {
                return new Result(SelectionMode.FULL_SUITE, List.of(), totalTests, 0.0,
                        Optional.empty(), "SAFETY_FALLBACK_CONFIG_OR_BUILD_EDIT:" + p);
            }
        }

        var contexts = new LinkedHashSet<String>();
        if (context != null && !context.isBlank()) {
            contexts.add(context);
        } else {
            for (var c : graph.contexts()) {
                contexts.add(c.identity());
            }
        }

        var nodePath = new HashMap<String, String>();
        var nodeLabel = new HashMap<String, String>();
        var nodesByPath = new HashMap<String, Set<String>>();
        var typeNodesByFqn = new HashMap<String, Set<String>>();
        var typeNodesBySimpleName = new HashMap<String, Set<String>>();
        var packageByPath = new HashMap<String, String>();
        var reverseAdj = new HashMap<String, Set<String>>();
        var nonHierarchyReverseAdj = new HashMap<String, Set<String>>();
        var superTypesOf = new HashMap<String, Set<String>>();
        var parentByChild = new HashMap<String, String>();
        var unresolvedObservations = new ArrayList<KnowledgeGraph.Node>();
        var singletonBeanNodes = new HashSet<String>();
        var prototypeBeanNodes = new HashSet<String>();
        var beanConsumersByBean = new HashMap<String, Set<String>>();
        var aopAspectToTargetFqns = new HashMap<String, Set<String>>();
        var propertySourceBasenames = new HashSet<String>();
        var springBootTestPaths = new LinkedHashSet<String>();
        var springRelatedPaths = new HashSet<String>();

        for (String ctx : contexts) {
            for (var node : graph.nodes(ctx)) {
                if ("OBSERVATION".equals(node.kind())) {
                    unresolvedObservations.add(node);
                    continue;
                }
                RepairContextPlanner.inspectDeclaration(graph, node, docPaths, nodePath, nodeLabel);
                String p = nodePath.get(node.identity());
                if (p != null) {
                    String norm = CapturedFileIndex.normalizePath(p);
                    nodePath.put(node.identity(), norm);
                    nodesByPath.computeIfAbsent(norm, k -> new LinkedHashSet<>()).add(node.identity());
                    p = norm;
                }
                if ("SPRING_BEAN".equals(node.kind()) || "BEAN_DEFINITION_CANDIDATE".equals(node.kind())) {
                    String beanScope = extractBeanScopeFromNode(graph, node);
                    if ("prototype".equals(beanScope)) {
                        prototypeBeanNodes.add(node.identity());
                    } else {
                        singletonBeanNodes.add(node.identity());
                    }
                    if (p != null) springRelatedPaths.add(p);
                }
                scanSpringTestAndPropertySourceHints(graph, node, p, testFilesByPath,
                        springBootTestPaths, propertySourceBasenames, springRelatedPaths);
                if (TYPE_NODE_KINDS.contains(node.kind())) {
                    String label = nodeLabel.get(node.identity());
                    if (label != null && !label.isBlank()) {
                        typeNodesByFqn.computeIfAbsent(label, k -> new LinkedHashSet<>()).add(node.identity());
                        String simple = simpleTypeName(label);
                        if (!simple.isBlank()) {
                            typeNodesBySimpleName.computeIfAbsent(simple, k -> new LinkedHashSet<>()).add(node.identity());
                        }
                        if (p != null) {
                            String pkg = packageOfFqn(label);
                            if (!pkg.isEmpty()) {
                                packageByPath.putIfAbsent(nodePath.get(node.identity()), pkg);
                            }
                        }
                    }
                }
            }
            for (var edge : graph.edges(ctx)) {
                if (STRUCTURAL_EDGE_KINDS.contains(edge.kind())) {
                    for (String targetId : edge.target().identities()) {
                        parentByChild.putIfAbsent(targetId, edge.source());
                    }
                    continue;
                }
                // WP2.1: AOP ADVISES_METHOD (aspect -> advised target) propagates impact one-way
                // forward from modified aspect to every advised target method/class and its tests,
                // without turning a shared cross-cutting aspect into an undirected hub across unrelated services.
                if ("ADVISES_METHOD".equals(edge.kind()) || "spring.advises-method".equals(edge.kind())) {
                    for (String targetId : edge.target().identities()) {
                        reverseAdj.computeIfAbsent(edge.source(), k -> new LinkedHashSet<>()).add(targetId);
                    }
                    indexAopAdviceEdgeBridge(graph, edge, aopAspectToTargetFqns);
                    continue;
                }
                // WP2.1: PROXIED_BY_ASPECT (targetBean -> aspect) propagates impact from aspect -> targetBean.
                if ("PROXIED_BY_ASPECT".equals(edge.kind()) || "spring.proxied-by-aspect".equals(edge.kind())) {
                    for (String aspectId : edge.target().identities()) {
                        reverseAdj.computeIfAbsent(aspectId, k -> new LinkedHashSet<>()).add(edge.source());
                    }
                    indexAopAdviceEdgeBridge(graph, edge, aopAspectToTargetFqns);
                    continue;
                }
                // WP4.1: Spring conditional/auto-config edges propagate impact from provider/auto-config to conditional target
                if (isSpringConditionalEdge(edge.kind())) {
                    for (String targetId : edge.target().identities()) {
                        reverseAdj.computeIfAbsent(targetId, k -> new LinkedHashSet<>()).add(edge.source());
                        nonHierarchyReverseAdj.computeIfAbsent(targetId, k -> new LinkedHashSet<>()).add(edge.source());
                        reverseAdj.computeIfAbsent(edge.source(), k -> new LinkedHashSet<>()).add(targetId);
                        nonHierarchyReverseAdj.computeIfAbsent(edge.source(), k -> new LinkedHashSet<>()).add(targetId);
                    }
                    continue;
                }
                // WP4.1: ASM/Java inheritance edges: editing Super affects Sub (Super -> Sub in reverseAdj),
                // while editing Sub affects polymorphic consumers of Super WITHOUT jumping to unrelated sibling Sub2!
                if (isHierarchyEdge(edge.kind())) {
                    for (String superId : edge.target().identities()) {
                        reverseAdj.computeIfAbsent(superId, k -> new LinkedHashSet<>()).add(edge.source());
                        superTypesOf.computeIfAbsent(edge.source(), k -> new LinkedHashSet<>()).add(superId);
                    }
                    continue;
                }
                for (String targetId : edge.target().identities()) {
                    reverseAdj.computeIfAbsent(targetId, k -> new LinkedHashSet<>()).add(edge.source());
                    nonHierarchyReverseAdj.computeIfAbsent(targetId, k -> new LinkedHashSet<>()).add(edge.source());
                    if (isBeanDependencyEdge(edge.kind())) {
                        beanConsumersByBean.computeIfAbsent(targetId, k -> new LinkedHashSet<>()).add(edge.source());
                    }
                }
            }
        }

        // WP2.1: Bridge cross-context AOP aspectClass -> targetClass FQN pairs from spring.aop-advice evidence
        for (var entry : aopAspectToTargetFqns.entrySet()) {
            Set<String> aspectNodes = typeNodesByFqn.getOrDefault(entry.getKey(), Set.of());
            for (String targetFqn : entry.getValue()) {
                Set<String> targetNodes = typeNodesByFqn.getOrDefault(targetFqn, Set.of());
                for (String aId : aspectNodes) {
                    for (String tId : targetNodes) {
                        reverseAdj.computeIfAbsent(aId, k -> new LinkedHashSet<>()).add(tId);
                    }
                }
            }
        }

        // WP4.1: Conservative safety gate for @PropertySource referenced config files
        if (!propertySourceBasenames.isEmpty()) {
            for (String p : normalizedModified) {
                String baseName = p.substring(p.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (propertySourceBasenames.contains(baseName)) {
                    return new Result(SelectionMode.FULL_SUITE, List.of(), totalTests, 0.0,
                            Optional.empty(), "SAFETY_FALLBACK_PROPERTY_SOURCE_EDIT:" + p);
                }
            }
        }

        // WP2.1: Propagate test impact across shared singleton beans (multiple consumers share state
        // through the same singleton instance; prototype beans remain isolated per consumer).
        for (var entry : beanConsumersByBean.entrySet()) {
            String beanNodeId = entry.getKey();
            if (prototypeBeanNodes.contains(beanNodeId) || !singletonBeanNodes.contains(beanNodeId)) {
                continue;
            }
            Set<String> consumers = entry.getValue();
            if (consumers.size() < 2) continue;
            for (String consumer : consumers) {
                // Modifying one consumer of a shared singleton can affect sibling consumers via shared state
                reverseAdj.computeIfAbsent(consumer, k -> new LinkedHashSet<>()).add(beanNodeId);
            }
        }

        // Cross-context canonical type bridge: connect equivalent TYPE nodes across main/test/module contexts.
        for (var equiv : typeNodesByFqn.values()) {
            if (equiv.size() <= 1) continue;
            for (String a : equiv) {
                for (String b : equiv) {
                    if (!a.equals(b)) {
                        reverseAdj.computeIfAbsent(a, k -> new LinkedHashSet<>()).add(b);
                    }
                }
            }
        }

        // Conservative recovery for passive/offline UNRESOLVED AST observations already recorded in the SKG:
        // when external dependencies/reactor bytecode are absent, test->main or cross-module references remain
        // recorded as OBSERVATION nodes with attribution != RESOLVED and their exact source reference spelling.
        if (!unresolvedObservations.isEmpty() && !typeNodesBySimpleName.isEmpty()) {
            indexUnresolvedObservations(
                    graph, unresolvedObservations, docPaths, nodesByPath, nodePath,
                    packageByPath, typeNodesByFqn, typeNodesBySimpleName, reverseAdj);
        }

        var seedQueue = new ArrayDeque<String>();
        var distance = new HashMap<String, Integer>();
        var selectedByPath = new TreeMap<String, SelectedTest>();

        for (String modPath : normalizedModified) {
            if (testFilesByPath.containsKey(modPath)) {
                selectedByPath.put(modPath, new SelectedTest(
                        testFilesByPath.get(modPath), modPath, 0, "Directly modified test file"));
                continue;
            }
            var modNodes = nodesByPath.getOrDefault(modPath, Set.of());
            String stem = fileStem(modPath);
            boolean hasDirectSibling = false;
            if (!stem.isEmpty()) {
                var stems = Set.of(stem);
                for (var entry : testFilesByPath.entrySet()) {
                    if (RepairContextPlanner.isMatchingSiblingTest(entry.getKey(), stems)) {
                        hasDirectSibling = true;
                        selectedByPath.putIfAbsent(entry.getKey(), new SelectedTest(
                                entry.getValue(), entry.getKey(), 1,
                                "Direct sibling test of modified " + modPath));
                    }
                }
            }
            if (modNodes.isEmpty() && !hasDirectSibling) {
                return new Result(SelectionMode.FULL_SUITE, List.of(), totalTests, 0.0,
                        Optional.empty(), "SAFETY_FALLBACK_UNMAPPED_SOURCE:" + modPath);
            }
            for (String nid : modNodes) {
                if (!distance.containsKey(nid)) {
                    distance.put(nid, 0);
                    seedQueue.add(nid);
                }
            }
        }

        for (String p : normalizedModified) {
            String base = p.substring(p.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (propertySourceBasenames.contains(base)) {
                return new Result(SelectionMode.FULL_SUITE, List.of(), totalTests, 0.0,
                        Optional.empty(), "SAFETY_FALLBACK_PROPERTY_SOURCE_EDIT:" + p);
            }
        }

        while (!seedQueue.isEmpty()) {
            String cur = seedQueue.poll();
            int d = distance.get(cur);
            if (d >= MAX_BFS_DEPTH) continue;
            var neighbors = new LinkedHashSet<String>(reverseAdj.getOrDefault(cur, Set.of()));
            // Polymorphic dispatch bridge: if `cur` extends/implements `superId`, include direct consumers
            // of `superId` (callers/injectors/tests) without bouncing down to unrelated sibling subclasses!
            for (String superId : superTypesOf.getOrDefault(cur, Set.of())) {
                neighbors.addAll(nonHierarchyReverseAdj.getOrDefault(superId, Set.of()));
            }
            for (String rev : neighbors) {
                int nextDist = d + 1;
                if (!distance.containsKey(rev) || nextDist < distance.get(rev)) {
                    distance.put(rev, nextDist);
                    seedQueue.add(rev);
                }
                String revPath = resolveNodePath(rev, nodePath, parentByChild);
                if (revPath != null && testFilesByPath.containsKey(revPath)) {
                    selectedByPath.putIfAbsent(revPath, new SelectedTest(
                            testFilesByPath.get(revPath), revPath, nextDist,
                            "SKG reverse dependency hop " + nextDist));
                } else {
                    // Escalate visited non-test member/nested nodes to their enclosing type and co-file
                    // declarations at the same hop distance so member->type->test chains never stall.
                    String parent = parentByChild.get(rev);
                    if (parent != null && (!distance.containsKey(parent) || nextDist < distance.get(parent))) {
                        distance.put(parent, nextDist);
                        seedQueue.add(parent);
                    }
                    if (revPath != null) {
                        for (String coNode : nodesByPath.getOrDefault(revPath, Set.of())) {
                            if (!distance.containsKey(coNode) || nextDist < distance.get(coNode)) {
                                distance.put(coNode, nextDist);
                                seedQueue.add(coNode);
                            }
                        }
                    }
                }
            }
        }

        if (!springBootTestPaths.isEmpty() && normalizedModified.stream().anyMatch(springRelatedPaths::contains)) {
            for (String btPath : springBootTestPaths) {
                if (testFilesByPath.containsKey(btPath)) {
                    selectedByPath.putIfAbsent(btPath, new SelectedTest(
                            testFilesByPath.get(btPath), btPath, 2,
                            "@SpringBootTest context impacted by Spring bean edit"));
                }
            }
        }

        if (selectedByPath.isEmpty()) {
            return new Result(SelectionMode.FULL_SUITE, List.of(), totalTests, 0.0,
                    Optional.empty(), totalTests > 0 ? "SAFETY_FALLBACK_NO_TEST_CLOSURE" : "NO_TEST_FILES_IN_GRAPH");
        }

        var ordered = selectedByPath.values().stream()
                .sorted(Comparator.comparingInt(SelectedTest::hopDistance).thenComparing(SelectedTest::testClass))
                .toList();
        double reduction = totalTests > 0
                ? BigDecimal.valueOf(100.0 * (totalTests - ordered.size()) / totalTests)
                        .setScale(2, RoundingMode.HALF_UP)
                        .doubleValue()
                : 0.0;
        String filter = String.join(",", ordered.stream()
                .map(st -> testFqnForPath(st.path(), st.testClass(), packageByPath))
                .distinct()
                .toList());
        return new Result(SelectionMode.SELECTED_TESTS, ordered, totalTests, reduction,
                Optional.of(filter),
                "SKG_RTS_SELECTED(" + ordered.size() + "/" + totalTests + ")");
    }

    /**
     * Computes sorted distinct Maven module directories covering BOTH modified files and selected tests
     * ({@code <editedMods>,<testMods>}) so cross-module tests are included in {@code -pl ... -am}.
     */
    public static List<String> computeAffectedMavenModules(
            Collection<String> modifiedPaths,
            Result rtsResult) {
        var mods = new TreeSet<String>();
        if (modifiedPaths != null) {
            for (String p : modifiedPaths) {
                String mod = extractMavenModulePrefix(p);
                if (!mod.isEmpty()) mods.add(mod);
            }
        }
        if (rtsResult != null && rtsResult.selectedTests() != null) {
            for (SelectedTest st : rtsResult.selectedTests()) {
                String mod = extractMavenModulePrefix(st.path());
                if (!mod.isEmpty()) mods.add(mod);
            }
        }
        return List.copyOf(mods);
    }

    private static String extractMavenModulePrefix(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return "";
        String norm = CapturedFileIndex.normalizePath(rawPath);
        int srcIdx = norm.indexOf("/src/");
        if (srcIdx > 0) {
            return norm.substring(0, srcIdx);
        }
        return "";
    }

    private static String testFqnForPath(String path, String simpleName, Map<String, String> packageByPath) {
        if (path == null || path.isBlank()) return simpleName;
        String pkg = packageByPath.getOrDefault(path, "");
        if (pkg.isEmpty()) {
            String norm = CapturedFileIndex.normalizePath(path);
            for (String marker : List.of("/src/test/java/", "/src/it/java/", "/src/integrationtest/java/",
                    "/src/integration-test/java/", "/src/functionaltest/java/", "/src/test/kotlin/",
                    "/test/", "/tests/")) {
                int idx = norm.indexOf(marker);
                if (idx >= 0) {
                    String rem = norm.substring(idx + marker.length());
                    int slash = rem.lastIndexOf('/');
                    if (slash > 0) {
                        pkg = rem.substring(0, slash).replace('/', '.');
                    }
                    break;
                }
                if (norm.startsWith(marker.substring(1))) {
                    String rem = norm.substring(marker.length() - 1);
                    int slash = rem.lastIndexOf('/');
                    if (slash > 0) {
                        pkg = rem.substring(0, slash).replace('/', '.');
                    }
                    break;
                }
            }
        }
        return pkg.isEmpty() ? simpleName : (pkg + "." + simpleName);
    }

    private static void scanSpringTestAndPropertySourceHints(
            KnowledgeGraph graph,
            KnowledgeGraph.Node node,
            String nodePath,
            Map<String, String> testFilesByPath,
            Set<String> springBootTestPaths,
            Set<String> propertySourceBasenames,
            Set<String> springRelatedPaths) {
        for (var ref : node.evidence()) {
            GraphEvidence ev = graph.evidence(ref).orElse(null);
            if (ev == null || ev.canonicalJson().length() > 32_768) continue;
            String raw = ev.canonicalJson();
            if (nodePath != null && (raw.contains("SpringBootTest") || raw.contains("ContextConfiguration"))
                    && testFilesByPath.containsKey(nodePath)) {
                springBootTestPaths.add(nodePath);
            }
            if (nodePath != null && (raw.contains("Service") || raw.contains("Component")
                    || raw.contains("Repository") || raw.contains("Configuration")
                    || raw.contains("Controller") || raw.contains("\"Bean\""))) {
                springRelatedPaths.add(nodePath);
            }
            if (raw.contains("PropertySource") || raw.contains("spring.property-source")) {
                Matcher pm = Pattern.compile("([A-Za-z0-9._-]+\\.(?:properties|ya?ml|xml))").matcher(raw);
                while (pm.find()) {
                    propertySourceBasenames.add(pm.group(1).toLowerCase(Locale.ROOT));
                }
            }
        }
    }

    static boolean isGlobalConfigOrBuildFile(String path) {
        String low = path.toLowerCase(Locale.ROOT);
        String name = low.substring(low.lastIndexOf('/') + 1);
        if (name.equals("pom.xml") || name.equals("build.gradle") || name.equals("build.gradle.kts")
                || name.equals("settings.gradle") || name.equals("settings.gradle.kts")
                || name.equals("package.json") || name.equals("go.mod") || name.equals("pyproject.toml")
                || name.equals("dockerfile") || name.equals("spring.factories")
                || name.equals("org.springframework.boot.autoconfigure.autoconfiguration.imports")
                || name.endsWith("context.xml")) {
            return true;
        }
        if ((name.startsWith("application") || name.startsWith("bootstrap") || name.startsWith("logback"))
                && (name.endsWith(".yml") || name.endsWith(".yaml") || name.endsWith(".properties")
                        || name.endsWith(".xml"))) {
            return true;
        }
        return low.contains("meta-inf/spring");
    }

    private static boolean isBeanDependencyEdge(String edgeKind) {
        return "RESOLVES_BEAN".equals(edgeKind)
                || "spring.selected-binding".equals(edgeKind)
                || "spring.injects".equals(edgeKind)
                || "spring.bean-dependency".equals(edgeKind)
                || "spring.bean-type".equals(edgeKind)
                || "spring.conditional-on-bean".equals(edgeKind)
                || "spring.conditional-on-missing-bean".equals(edgeKind)
                || "spring.auto-config-target".equals(edgeKind)
                || "graph.depends-on".equals(edgeKind)
                || "java.calls".equals(edgeKind);
    }

    private static boolean isSpringConditionalEdge(String edgeKind) {
        return "spring.conditional-on-bean".equals(edgeKind)
                || "spring.conditional-on-missing-bean".equals(edgeKind)
                || "spring.auto-config-target".equals(edgeKind);
    }

    private static boolean isHierarchyEdge(String edgeKind) {
        return "asm.extends".equals(edgeKind)
                || "asm.implements".equals(edgeKind)
                || "java.extends".equals(edgeKind)
                || "java.implements".equals(edgeKind)
                || "java.overrides".equals(edgeKind);
    }

    public enum CalibrationStatus {
        EVALUATED,
        MISSING_TRACE,
        NO_AFFECTED_TESTS_IN_TRACE
    }

    /**
     * Real-trace calibration audit report comparing {@link AffectedTestSelector} against per-test
     * execution traces (e.g. JaCoCo per-test coverage collected inside Tier-1 container, WP4.1).
     */
    public record RtsCalibrationReport(
            SelectionMode selectionMode,
            Set<String> groundTruthAffectedTests,
            Set<String> selectedTests,
            Set<String> missedTests,
            double missedTestRatePercent,
            double recallPercent,
            double precisionPercent,
            double reductionPercent,
            boolean safe,
            CalibrationStatus status,
            boolean evaluable) {
        public RtsCalibrationReport {
            selectionMode = Objects.requireNonNull(selectionMode, "selectionMode");
            groundTruthAffectedTests = Collections.unmodifiableSet(new TreeSet<>(
                    groundTruthAffectedTests == null ? Set.of() : groundTruthAffectedTests));
            selectedTests = Collections.unmodifiableSet(new TreeSet<>(
                    selectedTests == null ? Set.of() : selectedTests));
            missedTests = Collections.unmodifiableSet(new TreeSet<>(
                    missedTests == null ? Set.of() : missedTests));
            status = status == null ? CalibrationStatus.EVALUATED : status;
        }

        public RtsCalibrationReport(
                SelectionMode selectionMode,
                Set<String> groundTruthAffectedTests,
                Set<String> selectedTests,
                Set<String> missedTests,
                double missedTestRatePercent,
                double recallPercent,
                double precisionPercent,
                double reductionPercent,
                boolean safe) {
            this(selectionMode, groundTruthAffectedTests, selectedTests, missedTests,
                    missedTestRatePercent, recallPercent, precisionPercent, reductionPercent, safe,
                    CalibrationStatus.EVALUATED,
                    groundTruthAffectedTests != null && !groundTruthAffectedTests.isEmpty());
        }
    }

    /**
     * Calibrates an {@link AffectedTestSelector} {@link Result} against real per-test execution traces
     * ({@code testClass -> set of covered source file paths}) to measure exact safety ({@code missedTestRate == 0.0%}).
     */
    public static RtsCalibrationReport calibrateAgainstRealTrace(
            Result selection,
            Map<String, Set<String>> testClassToCoveredSourcePaths,
            Collection<String> modifiedPaths) {
        Objects.requireNonNull(selection, "selection");
        var normModified = new LinkedHashSet<String>();
        if (modifiedPaths != null) {
            for (String p : modifiedPaths) {
                if (p != null && !p.isBlank()) {
                    normModified.add(CapturedFileIndex.normalizePath(p));
                }
            }
        }
        var allObservedTests = new TreeSet<String>();
        var groundTruth = new TreeSet<String>();
        if (testClassToCoveredSourcePaths != null) {
            for (var e : testClassToCoveredSourcePaths.entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank()) continue;
                String testClass = e.getKey().strip();
                allObservedTests.add(testClass);
                Set<String> covered = e.getValue() == null ? Set.of() : e.getValue();
                for (String cp : covered) {
                    if (cp != null && normModified.contains(CapturedFileIndex.normalizePath(cp))) {
                        groundTruth.add(testClass);
                        break;
                    }
                }
            }
        }
        var selected = new TreeSet<String>();
        if (selection.mode() == SelectionMode.FULL_SUITE) {
            selected.addAll(allObservedTests);
        } else {
            for (var st : selection.selectedTests()) {
                selected.add(st.testClass());
            }
        }
        if (allObservedTests.isEmpty()) {
            return new RtsCalibrationReport(
                    selection.mode(), Set.of(), selected, Set.of(),
                    0.0, 0.0, 0.0, 0.0, false,
                    CalibrationStatus.MISSING_TRACE, false);
        }
        if (groundTruth.isEmpty()) {
            int totalObserved = Math.max(allObservedTests.size(), selection.totalTestClasses());
            double reduction = totalObserved > 0
                    ? BigDecimal.valueOf(100.0 * Math.max(0, totalObserved - selected.size()) / totalObserved)
                    .setScale(2, RoundingMode.HALF_UP).doubleValue()
                    : 0.0;
            return new RtsCalibrationReport(
                    selection.mode(), Set.of(), selected, Set.of(),
                    0.0, 0.0, 0.0, reduction, selection.mode() == SelectionMode.FULL_SUITE,
                    CalibrationStatus.NO_AFFECTED_TESTS_IN_TRACE, false);
        }
        var missed = new TreeSet<String>(groundTruth);
        missed.removeAll(selected);

        int tp = groundTruth.size() - missed.size();
        double missedRate = BigDecimal.valueOf(100.0 * missed.size() / groundTruth.size())
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        double recall = BigDecimal.valueOf(100.0 * tp / groundTruth.size())
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        double precision = selected.isEmpty() ? 0.0
                : BigDecimal.valueOf(100.0 * tp / selected.size())
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        int totalObserved = Math.max(allObservedTests.size(), selection.totalTestClasses());
        double reduction = totalObserved > 0
                ? BigDecimal.valueOf(100.0 * Math.max(0, totalObserved - selected.size()) / totalObserved)
                .setScale(2, RoundingMode.HALF_UP).doubleValue()
                : 0.0;
        return new RtsCalibrationReport(
                selection.mode(), groundTruth, selected, missed,
                missedRate, recall, precision, reduction, missed.isEmpty(),
                CalibrationStatus.EVALUATED, true);
    }

    private static String extractBeanScopeFromNode(KnowledgeGraph graph, KnowledgeGraph.Node node) {
        for (var ref : node.evidence()) {
            GraphEvidence ev = graph.evidence(ref).orElse(null);
            if (ev == null) continue;
            if (!Set.of("spring.bean", "spring.xml-bean", "spring.candidate", "spring.bean-metadata").contains(ev.family())) {
                continue;
            }
            try {
                var obj = GraphJson.object(GraphJson.read(ev.canonicalJson(), new GraphJson.Limits(32_768, 16, 2_048)));
                if (obj.get("scope") instanceof String s && !s.isBlank()) {
                    return s.trim().toLowerCase(Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        return "";
    }

    private static void indexAopAdviceEdgeBridge(
            KnowledgeGraph graph,
            KnowledgeGraph.Edge edge,
            Map<String, Set<String>> aspectToTargetFqns) {
        for (var ref : edge.evidence()) {
            GraphEvidence ev = graph.evidence(ref).orElse(null);
            if (ev == null) continue;
            if (!"spring.aop-advice".equals(ev.family()) && !"spring.aop".equals(ev.family())) continue;
            try {
                var obj = GraphJson.object(GraphJson.read(ev.canonicalJson(), new GraphJson.Limits(32_768, 16, 2_048)));
                String aspectClass = obj.get("aspectClass") instanceof String s ? s.trim() : "";
                String targetClass = obj.get("targetClass") instanceof String s ? s.trim() : "";
                if (!aspectClass.isEmpty() && !targetClass.isEmpty()) {
                    aspectToTargetFqns.computeIfAbsent(aspectClass, k -> new LinkedHashSet<>()).add(targetClass);
                }
            } catch (RuntimeException ignored) {}
        }
    }

    static boolean isTestFilePath(String path) {
        String norm = path.replace('\\', '/');
        String low = norm.toLowerCase(Locale.ROOT);
        int slash = norm.lastIndexOf('/');
        String origFile = slash >= 0 ? norm.substring(slash + 1) : norm;
        String file = origFile.toLowerCase(Locale.ROOT);
        // For Java/Kotlin files, require a test source directory (never src/main/) AND standard
        // Surefire/Failsafe/JUnit runnable naming patterns (case-sensitive on the original filename
        // stem so production/helper classes like Visit.java, Audit.java, or Init.java never match).
        if (low.endsWith(".java") || low.endsWith(".kt")) {
            if (!isJavaTestSourceDirectory(low)) {
                return false;
            }
            int dot = origFile.lastIndexOf('.');
            String origStem = dot > 0 ? origFile.substring(0, dot) : origFile;
            return origStem.endsWith("Test")
                    || origStem.endsWith("Tests")
                    || origStem.endsWith("TestCase")
                    || origStem.endsWith("IT")
                    || origStem.endsWith("ITCase")
                    || origStem.endsWith("Spec")
                    || (origStem.startsWith("Test") && origStem.length() > 4 && Character.isUpperCase(origStem.charAt(4)))
                    || (origStem.startsWith("IT") && origStem.length() > 2 && Character.isUpperCase(origStem.charAt(2)));
        }
        if (low.contains("/src/test/") || low.startsWith("src/test/") || low.contains("/tests/") || low.contains("/__tests__/")) {
            return low.endsWith(".ts") || low.endsWith(".tsx") || low.endsWith(".js") || low.endsWith(".jsx")
                    || low.endsWith(".py") || low.endsWith(".go");
        }
        return low.endsWith(".test.ts") || low.endsWith(".spec.ts") || low.endsWith(".test.js")
                || low.endsWith(".spec.js") || low.endsWith("_test.go")
                || file.startsWith("test_") || low.endsWith("_test.py");
    }

    private static boolean isJavaTestSourceDirectory(String lowPath) {
        if (lowPath.contains("/src/main/") || lowPath.startsWith("src/main/")) {
            return false;
        }
        return lowPath.contains("/src/test/") || lowPath.startsWith("src/test/")
                || lowPath.contains("/src/it/") || lowPath.startsWith("src/it/")
                || lowPath.contains("/src/integrationtest/") || lowPath.startsWith("src/integrationtest/")
                || lowPath.contains("/src/integration-test/") || lowPath.startsWith("src/integration-test/")
                || lowPath.contains("/src/functionaltest/") || lowPath.startsWith("src/functionaltest/")
                || lowPath.contains("/test/") || lowPath.startsWith("test/")
                || lowPath.contains("/tests/") || lowPath.startsWith("tests/");
    }

    private static String resolveNodePath(String nodeId, Map<String, String> nodePath, Map<String, String> parentByChild) {
        String direct = nodePath.get(nodeId);
        if (direct != null) return direct;
        String cur = parentByChild.get(nodeId);
        for (int hops = 0; cur != null && hops < 8; hops++) {
            String p = nodePath.get(cur);
            if (p != null) return p;
            cur = parentByChild.get(cur);
        }
        return null;
    }

    private static void indexUnresolvedObservations(
            KnowledgeGraph graph,
            List<KnowledgeGraph.Node> observationNodes,
            Map<String, String> docPaths,
            Map<String, Set<String>> nodesByPath,
            Map<String, String> nodePath,
            Map<String, String> packageByPath,
            Map<String, Set<String>> typeNodesByFqn,
            Map<String, Set<String>> typeNodesBySimpleName,
            Map<String, Set<String>> reverseAdj) {
        var anchorByPath = new HashMap<String, String>();
        for (var obsNode : observationNodes) {
            for (var ref : obsNode.evidence()) {
                GraphEvidence ev = graph.evidence(ref).orElse(null);
                if (ev == null || !"java.observation".equals(ev.family())) continue;
                if (ev.canonicalJson().length() > 32_768) continue;
                Map<String, Object> obj;
                try {
                    obj = GraphJson.object(GraphJson.read(ev.canonicalJson(), new GraphJson.Limits(32_768, 16, 2_048)));
                } catch (RuntimeException ignored) {
                    continue;
                }
                if ("RESOLVED".equals(obj.get("attribution"))) continue;
                if (!(obj.get("document") instanceof String docId)) continue;
                String obsPath = docPaths.get(docId);
                if (obsPath == null || obsPath.isBlank()) continue;
                obsPath = CapturedFileIndex.normalizePath(obsPath);
                if (!(obj.get("reference") instanceof String reference) || reference.isBlank()) continue;

                String sourceAnchor = anchorByPath.computeIfAbsent(obsPath, p -> {
                    var existing = nodesByPath.get(p);
                    if (existing != null && !existing.isEmpty()) {
                        return existing.iterator().next();
                    }
                    String synthetic = "obs-file:" + p;
                    nodePath.putIfAbsent(synthetic, p);
                    return synthetic;
                });
                String obsPkg = packageByPath.getOrDefault(obsPath, "");

                // 1. Exact dotted FQN matches inside the unresolved observation reference.
                //    Track explicitly qualified simple names so e.g. java.util.List never falls back to a project class.
                var fqnClaimedSimples = new HashSet<String>();
                Matcher fqnMatcher = FQN_PATTERN.matcher(reference);
                while (fqnMatcher.find()) {
                    String fqn = fqnMatcher.group(1);
                    fqnClaimedSimples.add(simpleTypeName(fqn));
                    var targets = typeNodesByFqn.get(fqn);
                    if (targets != null) {
                        for (String tId : targets) {
                            if (!obsPath.equals(nodePath.get(tId))) {
                                reverseAdj.computeIfAbsent(tId, k -> new LinkedHashSet<>()).add(sourceAnchor);
                            }
                        }
                    }
                }

                // 2. Simple type identifier matches (prefer same-package FQN match, else conservatively match
                //    project-declared TYPE nodes with that simple name).
                Matcher identMatcher = TYPE_IDENT_PATTERN.matcher(reference);
                while (identMatcher.find()) {
                    String simple = identMatcher.group(1);
                    if (fqnClaimedSimples.contains(simple) || !typeNodesBySimpleName.containsKey(simple)) continue;
                    Set<String> targets = !obsPkg.isEmpty() ? typeNodesByFqn.get(obsPkg + "." + simple) : null;
                    if (targets == null || targets.isEmpty()) {
                        targets = typeNodesBySimpleName.get(simple);
                    }
                    if (targets == null) continue;
                    for (String tId : targets) {
                        if (!obsPath.equals(nodePath.get(tId))) {
                            reverseAdj.computeIfAbsent(tId, k -> new LinkedHashSet<>()).add(sourceAnchor);
                        }
                    }
                }
            }
        }
    }

    private static String simpleTypeName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 && dot + 1 < fqn.length() ? fqn.substring(dot + 1) : fqn;
    }

    private static final Pattern JAVA_PACKAGE_PATTERN = Pattern.compile(
            "^[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*$");

    private static String packageOfFqn(String fqn) {
        if (fqn == null || !JAVA_PACKAGE_PATTERN.matcher(fqn).matches()) {
            return "";
        }
        int dot = fqn.lastIndexOf('.');
        while (dot > 0) {
            String prefix = fqn.substring(0, dot);
            int prevDot = prefix.lastIndexOf('.');
            String seg = prevDot >= 0 ? prefix.substring(prevDot + 1) : prefix;
            if (!seg.isEmpty() && Character.isLowerCase(seg.charAt(0))) {
                return JAVA_PACKAGE_PATTERN.matcher(prefix).matches() ? prefix : "";
            }
            dot = prevDot;
        }
        return "";
    }

    private static String simpleTestName(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }

    private static String fileStem(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }
}
