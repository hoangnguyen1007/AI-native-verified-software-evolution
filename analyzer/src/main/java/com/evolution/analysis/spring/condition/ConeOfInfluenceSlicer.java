package com.evolution.analysis.spring.condition;

import com.evolution.analysis.spring.universal.BasicSpelEvaluator;
import com.evolution.analysis.spring.universal.BytecodeAutoConfigScanner;
import java.util.*;

/**
 * Sound Cone-of-Influence (COI) slicer for Spring configuration spaces and starter bytecode graphs.
 *
 * <p>Decomposes a global condition model into independent coupled components
 * so each component obeys per-component dimension bounds ({@link #MAX_COMPONENT_VARS})
 * instead of a global repository ceiling, and computes sound backward
 * {@code Reach^{-1}(target)} slices over starter {@code @Bean} / {@code @Configuration} graphs
 * preserving exact truth-region semantics (over-approximation; never drops competing same-type beans,
 * {@code @Bean} parameter dependencies, enclosing/importing configuration guards, or directed
 * {@code @AutoConfigureBefore}/{@code @AutoConfigureAfter} upstream producers).
 */
public final class ConeOfInfluenceSlicer {

    public static final int MAX_COMPONENT_VARS = 64;

    private static final Set<String> PRIMITIVE_OR_OBJECT = Set.of(
            "void", "boolean", "byte", "short", "int", "long", "char", "float", "double", "java.lang.Object");

    private static final Set<String> ERASED_COLLECTION_OR_PROVIDER_TYPES = Set.of(
            "org.springframework.beans.factory.ObjectProvider",
            "org.springframework.beans.factory.ObjectFactory",
            "java.util.List",
            "java.util.Collection",
            "java.util.Set",
            "java.util.Map",
            "java.util.Optional",
            "java.util.stream.Stream");

    private static final Set<String> NON_COMPETING_MARKER_INTERFACES = Set.of(
            "java.lang.Object",
            "java.io.Serializable",
            "java.lang.Cloneable",
            "java.lang.Comparable",
            "java.lang.AutoCloseable",
            "java.io.Closeable",
            "java.lang.Iterable",
            "java.util.EventListener",
            "org.springframework.core.Ordered",
            "org.springframework.core.PriorityOrdered",
            "org.springframework.beans.factory.Aware",
            "org.springframework.beans.factory.BeanNameAware",
            "org.springframework.beans.factory.BeanFactoryAware",
            "org.springframework.beans.factory.BeanClassLoaderAware",
            "org.springframework.context.ApplicationContextAware",
            "org.springframework.context.EnvironmentAware",
            "org.springframework.context.ResourceLoaderAware",
            "org.springframework.context.ApplicationEventPublisherAware",
            "org.springframework.context.MessageSourceAware",
            "org.springframework.context.EmbeddedValueResolverAware",
            "org.springframework.beans.factory.InitializingBean",
            "org.springframework.beans.factory.DisposableBean",
            "org.springframework.beans.factory.SmartInitializingSingleton",
            "org.springframework.context.SmartLifecycle",
            "org.springframework.context.Lifecycle",
            "org.springframework.context.Phased");

    private static final Set<String> CONTAINER_INFRASTRUCTURE_TYPES = Set.of(
            "org.springframework.context.ApplicationContext",
            "org.springframework.context.ConfigurableApplicationContext",
            "org.springframework.beans.factory.BeanFactory",
            "org.springframework.beans.factory.ListableBeanFactory",
            "org.springframework.beans.factory.HierarchicalBeanFactory",
            "org.springframework.beans.factory.config.ConfigurableBeanFactory",
            "org.springframework.beans.factory.config.ConfigurableListableBeanFactory",
            "org.springframework.beans.factory.support.BeanDefinitionRegistry",
            "org.springframework.core.env.Environment",
            "org.springframework.core.env.ConfigurableEnvironment",
            "org.springframework.core.io.ResourceLoader",
            "org.springframework.core.io.support.ResourcePatternResolver",
            "org.springframework.context.ApplicationEventPublisher",
            "org.springframework.core.metrics.ApplicationStartup",
            "java.lang.ClassLoader");

    public record ConditionComponent(
            int index,
            List<FiniteDomain.Variable> variables,
            List<ConditionOccurrence> occurrences) {
        public ConditionComponent {
            variables = List.copyOf(variables);
            occurrences = List.copyOf(occurrences);
        }
    }

    public record ModelDecomposition(
            List<ConditionComponent> components,
            int totalVariables,
            int maxComponentVariables) {
        public ModelDecomposition {
            components = List.copyOf(components);
        }
    }

    public record DirectedSlice(
            String targetId,
            String targetKind,
            int sliceVars,
            int sliceConfigs,
            int sliceBeans,
            List<String> variableIds) {
        public DirectedSlice {
            variableIds = List.copyOf(variableIds);
        }
    }

    public record DetailedSlice(
            String targetId,
            String targetKind,
            Set<String> configFqns,
            Set<String> beanNodeIds,
            List<String> variableIds) {
        public DetailedSlice {
            configFqns = configFqns instanceof PreSortedSet
                    ? configFqns
                    : Collections.unmodifiableSet(new TreeSet<>(configFqns));
            beanNodeIds = beanNodeIds instanceof PreSortedSet
                    ? beanNodeIds
                    : Collections.unmodifiableSet(new TreeSet<>(beanNodeIds));
            variableIds = List.copyOf(variableIds);
        }

        public DirectedSlice toDirectedSlice() {
            return new DirectedSlice(
                    targetId,
                    targetKind,
                    variableIds.size(),
                    configFqns.size(),
                    beanNodeIds.size(),
                    variableIds);
        }
    }

    private static final class PreSortedSet extends AbstractSet<String> {
        private final List<String> sortedElements;

        PreSortedSet(List<String> sortedElements) {
            this.sortedElements = Collections.unmodifiableList(sortedElements);
        }

        @Override
        public Iterator<String> iterator() {
            return sortedElements.iterator();
        }

        @Override
        public int size() {
            return sortedElements.size();
        }

        @Override
        public boolean contains(Object o) {
            return o instanceof String s && Collections.binarySearch(sortedElements, s) >= 0;
        }
    }

    private record StarterCoiGraph(
            List<BytecodeAutoConfigScanner.StarterBean> targetBeans,
            String[] idByIdx,
            Map<String, Integer> idxById,
            String[] varByIdx,
            boolean[] isBeanNode,
            boolean[] isCfgNode,
            int[] sccOf,
            BitSet[] sccNodeReach,
            BitSet[] sccVarReach) {}

    private record SliceCandidate(
            BytecodeAutoConfigScanner.StarterBean target,
            String startId,
            Integer startIdxObj,
            int varCount) {}

    public record StarterSlicingResult(
            int totalTargets,
            int totalGlobalVars,
            int undirectedMaxComponentVars,
            int directedMaxSliceVars,
            double directedMedianSliceVars,
            int slicesExceedingBudget,
            List<DirectedSlice> topSlices,
            long elapsedMs) {
        public StarterSlicingResult {
            topSlices = List.copyOf(topSlices);
        }
    }

    private ConeOfInfluenceSlicer() {}

    /**
     * Partitions condition occurrences into variable-and-selector coupled components.
     * Any two occurrences sharing an exogenous profile/property/web-mode variable, a bean-state
     * selector (type/name/annotation), an opaque correlation key, or Spring's {@code default}
     * profile semantics (which depends on the absence of all explicit profiles) belong to the same component.
     */
    public static ModelDecomposition decomposeConditionModel(List<ConditionOccurrence> occurrences) {
        Objects.requireNonNull(occurrences, "occurrences");
        if (occurrences.isEmpty()) {
            return new ModelDecomposition(List.of(), 0, 0);
        }

        var occToVars = new ArrayList<Set<FiniteDomain.Variable>>(occurrences.size());
        var allVars = new TreeSet<FiniteDomain.Variable>();
        boolean hasDefaultProfile = false;

        for (int i = 0; i < occurrences.size(); i++) {
            var vars = extractVariables(occurrences.get(i).expression());
            occToVars.add(vars);
            allVars.addAll(vars);
            for (var v : vars) {
                if (v.kind() == FiniteDomain.Kind.PROFILE && "default".equals(v.name())) {
                    hasDefaultProfile = true;
                }
            }
        }

        var keyToOccurrences = new TreeMap<String, List<Integer>>();
        var occToKeys = new ArrayList<Set<String>>(occurrences.size());
        for (int i = 0; i < occurrences.size(); i++) {
            var keys = new TreeSet<String>();
            for (var v : occToVars.get(i)) {
                keys.add("var:" + v.kind() + ":" + v.name());
                if (hasDefaultProfile && v.kind() == FiniteDomain.Kind.PROFILE) {
                    keys.add("coupling:default-profile");
                }
            }
            keys.addAll(extractCouplingKeys(occurrences.get(i).expression()));
            occToKeys.add(keys);
            for (String k : keys) {
                keyToOccurrences.computeIfAbsent(k, ignored -> new ArrayList<>()).add(i);
            }
        }

        var visitedOcc = new boolean[occurrences.size()];
        var components = new ArrayList<ConditionComponent>();

        for (int start = 0; start < occurrences.size(); start++) {
            if (visitedOcc[start]) {
                continue;
            }
            visitedOcc[start] = true;
            var queue = new ArrayDeque<Integer>();
            queue.add(start);
            var compOccIndices = new TreeSet<Integer>();
            var compVars = new TreeSet<FiniteDomain.Variable>();

            while (!queue.isEmpty()) {
                int cur = queue.poll();
                compOccIndices.add(cur);
                compVars.addAll(occToVars.get(cur));
                for (String k : occToKeys.get(cur)) {
                    for (int neighbor : keyToOccurrences.getOrDefault(k, List.of())) {
                        if (!visitedOcc[neighbor]) {
                            visitedOcc[neighbor] = true;
                            queue.add(neighbor);
                        }
                    }
                }
            }

            var compOccs = new ArrayList<ConditionOccurrence>(compOccIndices.size());
            for (int idx : compOccIndices) {
                compOccs.add(occurrences.get(idx));
            }
            components.add(new ConditionComponent(
                    components.size(),
                    List.copyOf(compVars),
                    List.copyOf(compOccs)));
        }

        components.sort(Comparator.comparing(c -> c.variables().isEmpty()
                ? ""
                : c.variables().getFirst().kind() + ":" + c.variables().getFirst().name()));
        int maxVars = 0;
        var reindexed = new ArrayList<ConditionComponent>(components.size());
        for (int i = 0; i < components.size(); i++) {
            var c = components.get(i);
            maxVars = Math.max(maxVars, c.variables().size());
            reindexed.add(new ConditionComponent(i, c.variables(), c.occurrences()));
        }
        return new ModelDecomposition(reindexed, allVars.size(), maxVars);
    }

    /**
     * Builds per-component bounded {@link ConfigurationSpace} slices with budget {@code maxComponentVars}
     * (default {@link #MAX_COMPONENT_VARS} = 64), avoiding artificial global truncation when a repository's
     * total variables exceed {@link RepositoryConfigurationSpaceBuilder#MAX_DIMENSIONS}.
     */
    public static List<RepositoryConfigurationSpaceBuilder.Selected> buildComponentSpaces(
            SpringBuildContext build,
            ConfigDataIngestion.Result captured,
            List<ConditionOccurrence> occurrences,
            int maxComponentVars) {
        Objects.requireNonNull(build, "build");
        Objects.requireNonNull(captured, "captured");
        Objects.requireNonNull(occurrences, "occurrences");
        int budget = Math.max(1, maxComponentVars);
        var decomposition = decomposeConditionModel(occurrences);
        if (decomposition.components().isEmpty()) {
            return List.of(RepositoryConfigurationSpaceBuilder.build(build, captured, List.of(), budget));
        }
        var spaces = new ArrayList<RepositoryConfigurationSpaceBuilder.Selected>(decomposition.components().size());
        for (var comp : decomposition.components()) {
            spaces.add(RepositoryConfigurationSpaceBuilder.build(build, captured, comp.occurrences(), budget));
        }
        return List.copyOf(spaces);
    }

    /**
     * Computes sound directed backward {@code COI(target) = Reach^{-1}(target)} slices across passive starter
     * configurations and {@code @Bean} methods.
     */
    public static StarterSlicingResult sliceStarterGraph(
            BytecodeAutoConfigScanner.ScanResult scan,
            BytecodeAutoConfigScanner.UserSpringSummary user,
            int maxSliceVars) {
        return sliceStarterGraph(scan, user, maxSliceVars, Map.of());
    }

    /**
     * Computes sound directed backward {@code COI(target) = Reach^{-1}(target)} slices across passive starter
     * configurations and {@code @Bean} methods with optional explicit supertype/interface assignability edges.
     *
     * <p>Soundness invariants upheld:
     * <ul>
     *   <li>Competing same-type and supertype/interface {@code @Bean} producers are retained (only exact self-bean
     *       edges are excluded), preventing under-approximation on {@code @ConditionalOnMissingBean} /
     *       {@code @ConditionalOnBean} / {@code @ConditionalOnSingleCandidate}.</li>
     *   <li>All {@code @Bean} method parameter types (and {@code @EnableConfigurationProperties} bindings) are
     *       transitively followed to every producer.</li>
     *   <li>Enclosing, nested, and importing {@code @Configuration} guards are followed upward.</li>
     *   <li>Directed backward {@code @AutoConfigureAfter} / {@code @AutoConfigureBefore} predecessors (strictly
     *       upstream, never downstream siblings) are included whenever a configuration or bean carries bean-state
     *       conditions or parameter dependencies, conservatively covering subtype producers even when full
     *       classpath supertype hierarchies are absent.</li>
     * </ul>
     */
    public static StarterSlicingResult sliceStarterGraph(
            BytecodeAutoConfigScanner.ScanResult scan,
            BytecodeAutoConfigScanner.UserSpringSummary user,
            int maxSliceVars,
            Map<String, Set<String>> supertypesByType) {
        Objects.requireNonNull(scan, "scan");
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(supertypesByType, "supertypesByType");
        long tStart = System.nanoTime();
        int budget = Math.max(1, maxSliceVars);

        var baselineUndirected = BytecodeAutoConfigScanner.analyzeInteractions(scan, user);
        var graph = computeStarterCoiGraph(scan, user, supertypesByType);

        int targetCount = graph.targetBeans().size();
        var candidates = new ArrayList<SliceCandidate>(targetCount);
        int[] sliceSizes = new int[targetCount];
        int exceeding = 0;
        for (int i = 0; i < targetCount; i++) {
            var target = graph.targetBeans().get(i);
            String startId = beanNodeId(target);
            Integer startIdxObj = graph.idxById().get(startId);
            int vCount = startIdxObj == null
                    ? 0
                    : graph.sccVarReach()[graph.sccOf()[startIdxObj]].cardinality();
            sliceSizes[i] = vCount;
            if (vCount > budget) {
                exceeding++;
            }
            candidates.add(new SliceCandidate(target, startId, startIdxObj, vCount));
        }

        candidates.sort(Comparator.comparingInt(SliceCandidate::varCount).reversed()
                .thenComparing(SliceCandidate::startId));
        int topLimit = Math.min(10, candidates.size());
        var topSlices = new ArrayList<DirectedSlice>(topLimit);
        for (int i = 0; i < topLimit; i++) {
            var cand = candidates.get(i);
            if (cand.startIdxObj() == null) {
                topSlices.add(new DirectedSlice(
                        cand.startId(), cand.target().returnTypeFqn(), 0, 0, 0, List.of()));
                continue;
            }
            int sccId = graph.sccOf()[cand.startIdxObj()];
            BitSet reachNodes = graph.sccNodeReach()[sccId];
            BitSet reachVars = graph.sccVarReach()[sccId];
            int cfgCount = 0;
            int beanCount = 0;
            for (int bit = reachNodes.nextSetBit(0); bit >= 0; bit = reachNodes.nextSetBit(bit + 1)) {
                if (graph.isBeanNode()[bit]) {
                    beanCount++;
                } else if (graph.isCfgNode()[bit]) {
                    cfgCount++;
                }
            }
            var collectedVars = new ArrayList<String>(reachVars.cardinality());
            for (int bit = reachVars.nextSetBit(0); bit >= 0; bit = reachVars.nextSetBit(bit + 1)) {
                collectedVars.add(graph.varByIdx()[bit]);
            }
            topSlices.add(new DirectedSlice(
                    cand.startId(),
                    cand.target().returnTypeFqn(),
                    collectedVars.size(),
                    cfgCount,
                    beanCount,
                    List.copyOf(collectedVars)));
        }

        Arrays.sort(sliceSizes);
        int maxDirected = sliceSizes.length == 0 ? 0 : sliceSizes[sliceSizes.length - 1];
        double medianDirected = 0.0;
        if (sliceSizes.length > 0) {
            int n = sliceSizes.length;
            medianDirected = (n % 2 == 1)
                    ? sliceSizes[n / 2]
                    : (sliceSizes[(n / 2) - 1] + sliceSizes[n / 2]) / 2.0;
        }
        long elapsedMs = Math.max(0L, (System.nanoTime() - tStart) / 1_000_000L);
        return new StarterSlicingResult(
                targetCount,
                baselineUndirected.g3CoiMetrics().totalStarterVars(),
                baselineUndirected.g3CoiMetrics().maxComponentVars(),
                maxDirected,
                medianDirected,
                exceeding,
                topSlices,
                elapsedMs);
    }

    /**
     * Computes exact detailed backward COI slices (including sliced configuration FQNs, bean node IDs,
     * and variable IDs) for every selected target bean in the starter graph.
     */
    public static List<DetailedSlice> computeDetailedSlices(
            BytecodeAutoConfigScanner.ScanResult scan,
            BytecodeAutoConfigScanner.UserSpringSummary user,
            Map<String, Set<String>> supertypesByType) {
        Objects.requireNonNull(scan, "scan");
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(supertypesByType, "supertypesByType");

        var graph = computeStarterCoiGraph(scan, user, supertypesByType);
        var detailedSlices = new ArrayList<DetailedSlice>(graph.targetBeans().size());
        for (var target : graph.targetBeans()) {
            String startId = beanNodeId(target);
            Integer startIdxObj = graph.idxById().get(startId);
            if (startIdxObj == null) {
                detailedSlices.add(new DetailedSlice(startId, target.returnTypeFqn(), Set.of(), Set.of(), List.of()));
                continue;
            }
            int sccId = graph.sccOf()[startIdxObj];
            BitSet reachNodes = graph.sccNodeReach()[sccId];
            BitSet reachVars = graph.sccVarReach()[sccId];
            // idByIdx and varByIdx are sorted lexicographically; all "bean:*" entries precede "cfg:*".
            var visitedConfigs = new ArrayList<String>();
            var visitedBeans = new ArrayList<String>();
            for (int bit = reachNodes.nextSetBit(0); bit >= 0; bit = reachNodes.nextSetBit(bit + 1)) {
                if (graph.isBeanNode()[bit]) {
                    visitedBeans.add(graph.idByIdx()[bit]);
                } else if (graph.isCfgNode()[bit]) {
                    visitedConfigs.add(graph.idByIdx()[bit].substring(4));
                }
            }
            var collectedVars = new ArrayList<String>(reachVars.cardinality());
            for (int bit = reachVars.nextSetBit(0); bit >= 0; bit = reachVars.nextSetBit(bit + 1)) {
                collectedVars.add(graph.varByIdx()[bit]);
            }
            detailedSlices.add(new DetailedSlice(
                    startId,
                    target.returnTypeFqn(),
                    new PreSortedSet(visitedConfigs),
                    new PreSortedSet(visitedBeans),
                    collectedVars));
        }

        return Collections.unmodifiableList(detailedSlices);
    }

    private static StarterCoiGraph computeStarterCoiGraph(
            BytecodeAutoConfigScanner.ScanResult scan,
            BytecodeAutoConfigScanner.UserSpringSummary user,
            Map<String, Set<String>> supertypesByType) {
        final Map<String, Set<String>> mergedSupertypes;
        if (supertypesByType.isEmpty() || supertypesByType == scan.supertypesByType()) {
            mergedSupertypes = scan.supertypesByType();
        } else {
            mergedSupertypes = new HashMap<>(Math.max(16, scan.supertypesByType().size() * 2));
            scan.supertypesByType().forEach((k, v) ->
                    mergedSupertypes.computeIfAbsent(k, ignored -> new LinkedHashSet<>()).addAll(v));
            supertypesByType.forEach((k, v) -> {
                if (k != null && v != null) {
                    mergedSupertypes.computeIfAbsent(k, ignored -> new LinkedHashSet<>()).addAll(v);
                }
            });
        }

        var knownClasses = new HashSet<String>(
                scan.indexedClassFqns().size() + user.extraClasspathFqns().size() + user.userBeanTypeFqns().size() + 16);
        knownClasses.addAll(scan.indexedClassFqns());
        knownClasses.addAll(user.extraClasspathFqns());
        knownClasses.addAll(user.userBeanTypeFqns());

        var configByFqn = new HashMap<String, BytecodeAutoConfigScanner.StarterConfiguration>(scan.configurations().size() * 2);
        for (var cfg : scan.configurations()) {
            configByFqn.putIfAbsent(cfg.classFqn(), cfg);
        }

        // Parent/child config hierarchy (@Import + nested inner @Configuration + enclosing '$' fallback)
        var importedByConfig = new HashMap<String, Set<String>>();
        var childConfigsByParent = new HashMap<String, Set<String>>();
        // Strictly directed backward ordering: laterCfg -> Set<earlierCfg>
        var orderedBefore = new HashMap<String, Set<String>>();
        var enabledPropTypes = new HashSet<String>();
        var producersByType = new HashMap<String, Set<String>>();
        var producersByName = new HashMap<String, Set<String>>();
        var producersByAnnotation = new HashMap<String, Set<String>>();
        var beanDeclaringClass = new HashMap<String, String>();
        var allBeans = new ArrayList<BytecodeAutoConfigScanner.StarterBean>();

        // Precompute exact queried types so non-competing marker/lifecycle interfaces are pruned
        // safely ONLY when no condition in the universe queries them (100% sound).
        var queriedConditionTypes = new HashSet<String>(user.userInjectedTypeFqns());
        for (var cfg : scan.configurations()) {
            collectQueriedBeanTypes(cfg.conditions(), null, queriedConditionTypes);
            for (var bean : cfg.beans()) {
                collectQueriedBeanTypes(bean.conditions(), bean.returnTypeFqn(), queriedConditionTypes);
                for (String rawParam : bean.parameterTypeFqns()) {
                    String base = stripArraySuffix(rawParam);
                    if (!PRIMITIVE_OR_OBJECT.contains(base) && !CONTAINER_INFRASTRUCTURE_TYPES.contains(base)) {
                        queriedConditionTypes.add(base);
                    }
                }
                for (String gp : bean.genericParameterTypeFqns()) {
                    if (gp != null && !gp.isBlank() && !PRIMITIVE_OR_OBJECT.contains(gp)
                            && !CONTAINER_INFRASTRUCTURE_TYPES.contains(gp)) {
                        queriedConditionTypes.add(gp);
                    }
                }
            }
        }

        for (var cfg : scan.configurations()) {
            String cfgFqn = cfg.classFqn();
            for (String imp : cfg.importedClasses()) {
                if (configByFqn.containsKey(imp)) {
                    importedByConfig.computeIfAbsent(imp, ignored -> new LinkedHashSet<>()).add(cfgFqn);
                    childConfigsByParent.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add(imp);
                }
            }
            for (String nested : cfg.nestedConfigurationClasses()) {
                if (configByFqn.containsKey(nested)) {
                    importedByConfig.computeIfAbsent(nested, ignored -> new LinkedHashSet<>()).add(cfgFqn);
                    childConfigsByParent.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add(nested);
                }
            }
            int lastDollar = cfgFqn.lastIndexOf('$');
            if (lastDollar > 0) {
                String outer = cfgFqn.substring(0, lastDollar);
                if (configByFqn.containsKey(outer)) {
                    importedByConfig.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add(outer);
                    childConfigsByParent.computeIfAbsent(outer, ignored -> new LinkedHashSet<>()).add(cfgFqn);
                }
            }

            // Record strictly directed @AutoConfigureAfter / @AutoConfigureBefore edges
            for (var ord : cfg.orderings()) {
                String simpleOrd = simpleName(ord.annotationFqn());
                if ("AutoConfigureAfter".equals(simpleOrd)) {
                    for (String target : ord.targetClassFqns()) {
                        if (configByFqn.containsKey(target) && !target.equals(cfgFqn)) {
                            orderedBefore.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add(target);
                        }
                    }
                    for (String target : ord.targetClassNames()) {
                        if (configByFqn.containsKey(target) && !target.equals(cfgFqn)) {
                            orderedBefore.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add(target);
                        }
                    }
                } else if ("AutoConfigureBefore".equals(simpleOrd)) {
                    for (String target : ord.targetClassFqns()) {
                        if (configByFqn.containsKey(target) && !target.equals(cfgFqn)) {
                            orderedBefore.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(cfgFqn);
                        }
                    }
                    for (String target : ord.targetClassNames()) {
                        if (configByFqn.containsKey(target) && !target.equals(cfgFqn)) {
                            orderedBefore.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(cfgFqn);
                        }
                    }
                }
            }

            // Register @Configuration class itself and @EnableConfigurationProperties classes as type producers
            producersByType.computeIfAbsent(cfgFqn, ignored -> new LinkedHashSet<>()).add("cfg:" + cfgFqn);
            for (String ann : scan.annotationsByType().getOrDefault(cfgFqn, Set.of())) {
                producersByAnnotation.computeIfAbsent(ann, ignored -> new LinkedHashSet<>()).add("cfg:" + cfgFqn);
            }
            for (String propClass : cfg.enabledConfigProperties()) {
                enabledPropTypes.add(propClass);
                producersByType.computeIfAbsent(propClass, ignored -> new LinkedHashSet<>()).add("cfg:" + cfgFqn);
            }

            // Class-level @ConditionalOnMissingBean explicit targets act as polymorphic contract signals
            var cfgMissingBeanTypes = extractExplicitMissingBeanTypes(cfg.conditions());

            for (var bean : cfg.beans()) {
                allBeans.add(bean);
                String beanId = beanNodeId(bean);
                beanDeclaringClass.put(beanId, cfgFqn);
                if (!PRIMITIVE_OR_OBJECT.contains(bean.returnTypeFqn())) {
                    indexTypeAndSupertypes(bean.returnTypeFqn(), beanId, mergedSupertypes, producersByType, queriedConditionTypes);
                    indexTypeAnnotations(bean.returnTypeFqn(), beanId, mergedSupertypes,
                            scan.annotationsByType(), producersByAnnotation);
                }
                for (String mAnn : bean.methodAnnotations()) {
                    producersByAnnotation.computeIfAbsent(mAnn, ignored -> new LinkedHashSet<>()).add(beanId);
                }
                // Method-level and class-level @ConditionalOnMissingBean explicit targets signal polymorphic supertype
                for (String missingTarget : extractExplicitMissingBeanTypes(bean.conditions())) {
                    indexTypeAndSupertypes(missingTarget, beanId, mergedSupertypes, producersByType, queriedConditionTypes);
                }
                for (String missingTarget : cfgMissingBeanTypes) {
                    indexTypeAndSupertypes(missingTarget, beanId, mergedSupertypes, producersByType, queriedConditionTypes);
                }
                for (String bName : bean.beanNames()) {
                    producersByName.computeIfAbsent(bName, ignored -> new LinkedHashSet<>()).add(beanId);
                }
            }
        }

        // Precompute per-configuration & per-bean production footprints for sound type-filtered COI ordering
        var prodByCfg = new HashMap<String, ProductionFootprint>(scan.configurations().size() * 2);
        for (var cfg : scan.configurations()) {
            String cfgFqn = cfg.classFqn();
            var prod = new ProductionFootprint();
            collectSupertypesInto(cfgFqn, mergedSupertypes, queriedConditionTypes, prod.cfgTypes);
            prod.cfgTypes.add(cfgFqn);
            prod.cfgTypes.addAll(cfg.enabledConfigProperties());
            prod.cfgAnnotations.addAll(scan.annotationsByType().getOrDefault(cfgFqn, Set.of()));
            var cfgMissingBeanTypes = extractExplicitMissingBeanTypes(cfg.conditions());
            for (var bean : cfg.beans()) {
                String bId = beanNodeId(bean);
                var bTypes = new HashSet<String>();
                if (!PRIMITIVE_OR_OBJECT.contains(bean.returnTypeFqn())) {
                    collectSupertypesInto(bean.returnTypeFqn(), mergedSupertypes, queriedConditionTypes, bTypes);
                }
                for (String missingTarget : extractExplicitMissingBeanTypes(bean.conditions())) {
                    collectSupertypesInto(missingTarget, mergedSupertypes, queriedConditionTypes, bTypes);
                }
                for (String missingTarget : cfgMissingBeanTypes) {
                    collectSupertypesInto(missingTarget, mergedSupertypes, queriedConditionTypes, bTypes);
                }
                prod.beanTypes.put(bId, bTypes);
                prod.beanNames.put(bId, new HashSet<>(bean.beanNames()));
                var bAnns = new HashSet<String>(bean.methodAnnotations());
                collectTypeAnnotationsInto(bean.returnTypeFqn(), mergedSupertypes, scan.annotationsByType(), bAnns);
                prod.beanAnnotations.put(bId, bAnns);
            }
            prodByCfg.put(cfgFqn, prod);
        }

        // Precompute directed edges per config node
        var orderingPredConfigsByCfg = new HashMap<String, List<OrderingPredecessor>>();
        var cfgVars = new HashMap<String, Set<String>>(scan.configurations().size() * 2);
        var cfgDeps = new HashMap<String, Set<String>>(scan.configurations().size() * 2);
        for (var cfg : scan.configurations()) {
            String cfgFqn = cfg.classFqn();
            var vars = new TreeSet<String>();
            var deps = new LinkedHashSet<String>();
            var footprint = new QueryFootprint();
            boolean hasBeanStateCond = false;
            for (var cond : cfg.conditions()) {
                collectDirectedCondition(
                        cfgFqn, null, null, cond, knownClasses,
                        producersByType, producersByName, producersByAnnotation, beanDeclaringClass, vars, deps);
                if (isBeanStateCondition(cond)) {
                    hasBeanStateCond = true;
                    footprint.addFromCondition(cond, null);
                }
            }
            for (String parentCfg : importedByConfig.getOrDefault(cfgFqn, Set.of())) {
                if (configByFqn.containsKey(parentCfg)) {
                    deps.add("cfg:" + parentCfg);
                }
            }
            if (hasBeanStateCond) {
                addDirectedOrderingPredecessors(
                        cfgFqn, null, footprint, knownClasses, orderedBefore, importedByConfig, childConfigsByParent,
                        configByFqn, prodByCfg, orderingPredConfigsByCfg, deps);
            }
            String cNode = "cfg:" + cfgFqn;
            cfgVars.put(cNode, vars);
            cfgDeps.put(cNode, deps);
        }

        // Precompute directed edges per @Bean node (including ALL @Bean parameter dependencies!)
        var beanById = new HashMap<String, BytecodeAutoConfigScanner.StarterBean>(allBeans.size() * 2);
        var beanVars = new HashMap<String, Set<String>>(allBeans.size() * 2);
        var beanDeps = new HashMap<String, Set<String>>(allBeans.size() * 2);
        for (var bean : allBeans) {
            String bId = beanNodeId(bean);
            beanById.put(bId, bean);
            var vars = new TreeSet<String>();
            var deps = new LinkedHashSet<String>();
            deps.add("cfg:" + bean.declaringClassFqn());

            var footprint = new QueryFootprint();
            boolean hasBeanStateOrParamDep = false;
            for (var cond : bean.conditions()) {
                collectDirectedCondition(
                        bean.declaringClassFqn(), bId, bean.returnTypeFqn(), cond, knownClasses,
                        producersByType, producersByName, producersByAnnotation, beanDeclaringClass, vars, deps);
                if (isBeanStateCondition(cond)) {
                    hasBeanStateOrParamDep = true;
                    footprint.addFromCondition(cond, bean.returnTypeFqn());
                }
            }

            // Sound @Bean method parameter dependency closure (including generic Signature element types)
            var rawParams = bean.parameterTypeFqns();
            var genericParams = bean.genericParameterTypeFqns();
            for (int i = 0; i < rawParams.size(); i++) {
                String rawParam = rawParams.get(i);
                String baseType = stripArraySuffix(rawParam);
                if (PRIMITIVE_OR_OBJECT.contains(baseType) || CONTAINER_INFRASTRUCTURE_TYPES.contains(baseType)) {
                    continue;
                }
                if (ERASED_COLLECTION_OR_PROVIDER_TYPES.contains(baseType)) {
                    String genericElem = i < genericParams.size() ? genericParams.get(i) : "";
                    if (!genericElem.isEmpty()
                            && !PRIMITIVE_OR_OBJECT.contains(genericElem)
                            && !CONTAINER_INFRASTRUCTURE_TYPES.contains(genericElem)) {
                        for (String pId : producersByType.getOrDefault(genericElem, Set.of())) {
                            if (!pId.equals(bId)) {
                                deps.add(pId);
                            }
                        }
                        if (!enabledPropTypes.contains(genericElem)) {
                            vars.add("bean:" + genericElem);
                        }
                        footprint.types.add(genericElem);
                    } else {
                        // Unresolved generic ObjectProvider<T>/List<T>/Optional<T>: record explicit marker (no silent omission)
                        vars.add("erased-param:" + bId + ":" + baseType);
                        footprint.wildcardOrOpaque = true;
                    }
                    hasBeanStateOrParamDep = true;
                    continue;
                }
                for (String pId : producersByType.getOrDefault(baseType, Set.of())) {
                    if (!pId.equals(bId)) {
                        deps.add(pId);
                    }
                }
                if (!enabledPropTypes.contains(baseType)) {
                    vars.add("bean:" + baseType);
                    footprint.types.add(baseType);
                    hasBeanStateOrParamDep = true;
                }
            }

            if (hasBeanStateOrParamDep) {
                addDirectedOrderingPredecessors(
                        bean.declaringClassFqn(), bId, footprint, knownClasses, orderedBefore, importedByConfig, childConfigsByParent,
                        configByFqn, prodByCfg, orderingPredConfigsByCfg, deps);
            }

            beanVars.put(bId, vars);
            beanDeps.put(bId, deps);
        }

        // Select targets: user-injected types matched against starter beans when available, else all starter beans
        var targetBeans = new ArrayList<BytecodeAutoConfigScanner.StarterBean>();
        var seenTargetIds = new LinkedHashSet<String>();
        if (!user.userInjectedTypeFqns().isEmpty()) {
            for (String inj : user.userInjectedTypeFqns()) {
                for (String pId : producersByType.getOrDefault(inj, Set.of())) {
                    var b = beanById.get(pId);
                    if (b != null && seenTargetIds.add(pId)) {
                        targetBeans.add(b);
                    }
                }
            }
        }
        if (targetBeans.isEmpty()) {
            targetBeans.addAll(allBeans);
        }

        // Condensed SCC DAG + reverse-topological BitSet reachability closure (exact Reach^{-1} for all targets in 1 pass)
        var allNodeSet = new TreeSet<String>();
        allNodeSet.addAll(cfgVars.keySet());
        allNodeSet.addAll(beanVars.keySet());
        for (var deps : cfgDeps.values()) allNodeSet.addAll(deps);
        for (var deps : beanDeps.values()) allNodeSet.addAll(deps);
        int nodeCount = allNodeSet.size();
        String[] idByIdx = allNodeSet.toArray(new String[0]);
        var idxById = new HashMap<String, Integer>(Math.max(16, nodeCount * 2));
        for (int i = 0; i < nodeCount; i++) {
            idxById.put(idByIdx[i], i);
        }

        var allVarSet = new TreeSet<String>();
        for (var vs : cfgVars.values()) allVarSet.addAll(vs);
        for (var vs : beanVars.values()) allVarSet.addAll(vs);
        int varCount = allVarSet.size();
        String[] varByIdx = allVarSet.toArray(new String[0]);
        var varIdxById = new HashMap<String, Integer>(Math.max(16, varCount * 2));
        for (int i = 0; i < varCount; i++) {
            varIdxById.put(varByIdx[i], i);
        }

        boolean[] isBeanNode = new boolean[nodeCount];
        boolean[] isCfgNode = new boolean[nodeCount];
        BitSet[] localVarBits = new BitSet[nodeCount];
        int[][] adj = new int[nodeCount][];
        for (int i = 0; i < nodeCount; i++) {
            String nodeId = idByIdx[i];
            Set<String> vars;
            Set<String> deps;
            if (nodeId.startsWith("bean:")) {
                isBeanNode[i] = true;
                vars = beanVars.getOrDefault(nodeId, Set.of());
                deps = beanDeps.getOrDefault(nodeId, Set.of());
            } else if (nodeId.startsWith("cfg:")) {
                isCfgNode[i] = true;
                vars = cfgVars.getOrDefault(nodeId, Set.of());
                deps = cfgDeps.getOrDefault(nodeId, Set.of());
            } else {
                vars = Set.of();
                deps = Set.of();
            }
            BitSet vb = new BitSet(varCount);
            for (String v : vars) {
                Integer vIdx = varIdxById.get(v);
                if (vIdx != null) vb.set(vIdx);
            }
            localVarBits[i] = vb;
            int[] edges = new int[deps.size()];
            int ePos = 0;
            for (String dep : deps) {
                edges[ePos++] = idxById.get(dep);
            }
            adj[i] = edges;
        }

        int[] dfsIndex = new int[nodeCount];
        Arrays.fill(dfsIndex, -1);
        int[] lowlink = new int[nodeCount];
        boolean[] onStack = new boolean[nodeCount];
        int[] tarjanStack = new int[nodeCount];
        int tarjanTop = 0;
        int[] callNode = new int[nodeCount];
        int[] callEdgePos = new int[nodeCount];
        int callTop = 0;
        int nextIndex = 0;
        int[] sccOf = new int[nodeCount];
        Arrays.fill(sccOf, -1);
        var sccMembers = new ArrayList<int[]>(Math.max(16, nodeCount));

        for (int rootNode = 0; rootNode < nodeCount; rootNode++) {
            if (dfsIndex[rootNode] != -1) continue;
            dfsIndex[rootNode] = lowlink[rootNode] = nextIndex++;
            onStack[rootNode] = true;
            tarjanStack[tarjanTop++] = rootNode;
            callNode[callTop] = rootNode;
            callEdgePos[callTop] = 0;
            callTop++;

            while (callTop > 0) {
                int frame = callTop - 1;
                int u = callNode[frame];
                int pos = callEdgePos[frame];
                int[] edges = adj[u];
                if (pos < edges.length) {
                    int v = edges[pos];
                    callEdgePos[frame] = pos + 1;
                    if (dfsIndex[v] == -1) {
                        dfsIndex[v] = lowlink[v] = nextIndex++;
                        onStack[v] = true;
                        tarjanStack[tarjanTop++] = v;
                        callNode[callTop] = v;
                        callEdgePos[callTop] = 0;
                        callTop++;
                    } else if (onStack[v] && dfsIndex[v] < lowlink[u]) {
                        lowlink[u] = dfsIndex[v];
                    }
                } else {
                    callTop--;
                    if (callTop > 0) {
                        int parent = callNode[callTop - 1];
                        if (lowlink[u] < lowlink[parent]) {
                            lowlink[parent] = lowlink[u];
                        }
                    }
                    if (lowlink[u] == dfsIndex[u]) {
                        int sccId = sccMembers.size();
                        int count = 0;
                        for (int k = tarjanTop - 1; k >= 0; k--) {
                            count++;
                            if (tarjanStack[k] == u) break;
                        }
                        int[] members = new int[count];
                        for (int m = 0; m < count; m++) {
                            int w = tarjanStack[--tarjanTop];
                            onStack[w] = false;
                            sccOf[w] = sccId;
                            members[m] = w;
                        }
                        sccMembers.add(members);
                    }
                }
            }
        }

        int sccCount = sccMembers.size();
        BitSet[] sccNodeReach = new BitSet[sccCount];
        BitSet[] sccVarReach = new BitSet[sccCount];
        for (int s = 0; s < sccCount; s++) {
            BitSet reachNodes = new BitSet(nodeCount);
            BitSet reachVars = new BitSet(varCount);
            for (int u : sccMembers.get(s)) {
                reachNodes.set(u);
                reachVars.or(localVarBits[u]);
            }
            for (int u : sccMembers.get(s)) {
                for (int v : adj[u]) {
                    int dstScc = sccOf[v];
                    if (dstScc != s) {
                        reachNodes.or(sccNodeReach[dstScc]);
                        reachVars.or(sccVarReach[dstScc]);
                    }
                }
            }
            sccNodeReach[s] = reachNodes;
            sccVarReach[s] = reachVars;
        }

        return new StarterCoiGraph(
                List.copyOf(targetBeans),
                idByIdx,
                idxById,
                varByIdx,
                isBeanNode,
                isCfgNode,
                sccOf,
                sccNodeReach,
                sccVarReach);
    }

    private static void collectQueriedBeanTypes(
            List<BytecodeAutoConfigScanner.ConditionAnnotation> conditions,
            String beanReturnType,
            Set<String> out) {
        for (var cond : conditions) {
            String simple = simpleName(cond.annotationFqn());
            if ("ConditionalOnBean".equals(simple)
                    || "ConditionalOnMissingBean".equals(simple)
                    || "ConditionalOnSingleCandidate".equals(simple)) {
                var explicitTypes = new ArrayList<String>();
                explicitTypes.addAll(cond.attributes().getOrDefault("value", List.of()));
                explicitTypes.addAll(cond.attributes().getOrDefault("type", List.of()));
                explicitTypes.addAll(cond.attributes().getOrDefault("parameterizedContainer", List.of()));
                for (String t : explicitTypes) {
                    if (t != null && !t.isBlank()) {
                        out.add(t);
                    }
                }
                if (explicitTypes.isEmpty()
                        && cond.attributes().getOrDefault("name", List.of()).isEmpty()
                        && cond.attributes().getOrDefault("annotation", List.of()).isEmpty()
                        && beanReturnType != null && !PRIMITIVE_OR_OBJECT.contains(beanReturnType)) {
                    out.add(beanReturnType);
                }
            }
        }
    }

    public static String beanNodeId(BytecodeAutoConfigScanner.StarterBean bean) {
        return "bean:" + bean.declaringClassFqn() + "#" + bean.methodName() + bean.methodDescriptor();
    }

    private static void indexTypeAndSupertypes(
            String typeFqn,
            String producerId,
            Map<String, Set<String>> supertypesByType,
            Map<String, Set<String>> producersByType,
            Set<String> queriedConditionTypes) {
        if (typeFqn == null || typeFqn.isBlank() || PRIMITIVE_OR_OBJECT.contains(typeFqn)) {
            return;
        }
        var queue = new ArrayDeque<String>();
        var seen = new HashSet<String>();
        queue.add(typeFqn);
        seen.add(typeFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (PRIMITIVE_OR_OBJECT.contains(cur)) {
                continue;
            }
            if (!NON_COMPETING_MARKER_INTERFACES.contains(cur) || queriedConditionTypes.contains(cur)) {
                producersByType.computeIfAbsent(cur, ignored -> new LinkedHashSet<>()).add(producerId);
            }
            for (String sup : supertypesByType.getOrDefault(cur, Set.of())) {
                if (sup != null && !sup.isBlank() && !PRIMITIVE_OR_OBJECT.contains(sup) && seen.add(sup)) {
                    queue.add(sup);
                }
            }
        }
    }

    private static void indexTypeAnnotations(
            String typeFqn,
            String producerId,
            Map<String, Set<String>> supertypesByType,
            Map<String, Set<String>> annotationsByType,
            Map<String, Set<String>> producersByAnnotation) {
        if (typeFqn == null || typeFqn.isBlank() || PRIMITIVE_OR_OBJECT.contains(typeFqn)) {
            return;
        }
        var queue = new ArrayDeque<String>();
        var seen = new HashSet<String>();
        queue.add(typeFqn);
        seen.add(typeFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String ann : annotationsByType.getOrDefault(cur, Set.of())) {
                producersByAnnotation.computeIfAbsent(ann, ignored -> new LinkedHashSet<>()).add(producerId);
            }
            for (String sup : supertypesByType.getOrDefault(cur, Set.of())) {
                if (sup != null && !sup.isBlank() && !PRIMITIVE_OR_OBJECT.contains(sup) && seen.add(sup)) {
                    queue.add(sup);
                }
            }
        }
    }

    private static Set<String> extractExplicitMissingBeanTypes(
            List<BytecodeAutoConfigScanner.ConditionAnnotation> conditions) {
        var targets = new LinkedHashSet<String>();
        for (var cond : conditions) {
            String simple = simpleName(cond.annotationFqn());
            if ("ConditionalOnMissingBean".equals(simple)) {
                targets.addAll(cond.attributes().getOrDefault("value", List.of()));
                targets.addAll(cond.attributes().getOrDefault("type", List.of()));
            }
        }
        return targets;
    }

    private static final class ProductionFootprint {
        final Set<String> cfgTypes = new HashSet<>();
        final Set<String> cfgAnnotations = new HashSet<>();
        final Map<String, Set<String>> beanTypes = new HashMap<>();
        final Map<String, Set<String>> beanNames = new HashMap<>();
        final Map<String, Set<String>> beanAnnotations = new HashMap<>();
    }

    private static final class QueryFootprint {
        final Set<String> types = new HashSet<>();
        final Set<String> names = new HashSet<>();
        final Set<String> annotations = new HashSet<>();
        boolean wildcardOrOpaque;

        void addFromCondition(BytecodeAutoConfigScanner.ConditionAnnotation cond, String beanReturnType) {
            if (cond.opaque()) {
                wildcardOrOpaque = true;
            }
            var explicitTypes = new ArrayList<String>();
            explicitTypes.addAll(cond.attributes().getOrDefault("value", List.of()));
            explicitTypes.addAll(cond.attributes().getOrDefault("type", List.of()));
            explicitTypes.addAll(cond.attributes().getOrDefault("parameterizedContainer", List.of()));
            var explicitNames = cond.attributes().getOrDefault("name", List.of());
            var explicitAnns = cond.attributes().getOrDefault("annotation", List.of());
            for (String t : explicitTypes) {
                if ("java.lang.Object".equals(t)) {
                    wildcardOrOpaque = true;
                }
                if (t != null && !t.isBlank()) {
                    types.add(t);
                }
            }
            for (String n : explicitNames) {
                if (n != null && !n.isBlank()) {
                    names.add(n);
                }
            }
            for (String a : explicitAnns) {
                if (a != null && !a.isBlank()) {
                    annotations.add(a);
                }
            }
            if (explicitTypes.isEmpty() && explicitNames.isEmpty() && explicitAnns.isEmpty()) {
                if (beanReturnType != null && !PRIMITIVE_OR_OBJECT.contains(beanReturnType)) {
                    types.add(beanReturnType);
                } else {
                    wildcardOrOpaque = true;
                }
            }
        }
    }

    private static void collectSupertypesInto(
            String typeFqn,
            Map<String, Set<String>> supertypesByType,
            Set<String> queriedConditionTypes,
            Set<String> out) {
        if (typeFqn == null || typeFqn.isBlank() || PRIMITIVE_OR_OBJECT.contains(typeFqn)) {
            return;
        }
        var queue = new ArrayDeque<String>();
        var seen = new HashSet<String>();
        queue.add(typeFqn);
        seen.add(typeFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (PRIMITIVE_OR_OBJECT.contains(cur)) {
                continue;
            }
            if (!NON_COMPETING_MARKER_INTERFACES.contains(cur) || queriedConditionTypes.contains(cur)) {
                out.add(cur);
            }
            for (String sup : supertypesByType.getOrDefault(cur, Set.of())) {
                if (sup != null && !sup.isBlank() && !PRIMITIVE_OR_OBJECT.contains(sup) && seen.add(sup)) {
                    queue.add(sup);
                }
            }
        }
    }

    private static void collectTypeAnnotationsInto(
            String typeFqn,
            Map<String, Set<String>> supertypesByType,
            Map<String, Set<String>> annotationsByType,
            Set<String> out) {
        if (typeFqn == null || typeFqn.isBlank() || PRIMITIVE_OR_OBJECT.contains(typeFqn)) {
            return;
        }
        var queue = new ArrayDeque<String>();
        var seen = new HashSet<String>();
        queue.add(typeFqn);
        seen.add(typeFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            out.addAll(annotationsByType.getOrDefault(cur, Set.of()));
            for (String sup : supertypesByType.getOrDefault(cur, Set.of())) {
                if (sup != null && !sup.isBlank() && !PRIMITIVE_OR_OBJECT.contains(sup) && seen.add(sup)) {
                    queue.add(sup);
                }
            }
        }
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        Set<String> small = a.size() <= b.size() ? a : b;
        Set<String> large = a.size() <= b.size() ? b : a;
        for (String item : small) {
            if (large.contains(item)) {
                return true;
            }
        }
        return false;
    }

    private record OrderingPredecessor(BytecodeAutoConfigScanner.StarterConfiguration cfg, boolean direct) {}

    private static void addDirectedOrderingPredecessors(
            String cfgFqn,
            String selfBeanId,
            QueryFootprint footprint,
            Set<String> knownClasses,
            Map<String, Set<String>> orderedBefore,
            Map<String, Set<String>> importedByConfig,
            Map<String, Set<String>> childConfigsByParent,
            Map<String, BytecodeAutoConfigScanner.StarterConfiguration> configByFqn,
            Map<String, ProductionFootprint> prodByCfg,
            Map<String, List<OrderingPredecessor>> orderingPredConfigsByCfg,
            Set<String> depsOut) {
        List<OrderingPredecessor> predConfigs = orderingPredConfigsByCfg.get(cfgFqn);
        if (predConfigs == null) {
            // Collect this config and its enclosing/importing ancestor configs (since @AutoConfiguration(after=...) lives on the outer config)
            var ancestorQueue = new ArrayDeque<String>();
            var ancestors = new LinkedHashSet<String>();
            ancestorQueue.add(cfgFqn);
            ancestors.add(cfgFqn);
            while (!ancestorQueue.isEmpty()) {
                String cur = ancestorQueue.poll();
                for (String parent : importedByConfig.getOrDefault(cur, Set.of())) {
                    if (ancestors.add(parent)) {
                        ancestorQueue.add(parent);
                    }
                }
            }

            // Collect strictly upstream configurations, tracking direct (depth-1) vs transitive (depth >= 2)
            var predQueue = new ArrayDeque<String>();
            var directSet = new HashSet<String>();
            var visitedPred = new HashSet<String>();
            for (String anc : ancestors) {
                for (String prev : orderedBefore.getOrDefault(anc, Set.of())) {
                    if (!ancestors.contains(prev) && visitedPred.add(prev)) {
                        directSet.add(prev);
                        predQueue.add(prev);
                    }
                }
            }
            var collected = new ArrayList<OrderingPredecessor>();
            while (!predQueue.isEmpty()) {
                String prevCfg = predQueue.poll();
                var cfgObj = configByFqn.get(prevCfg);
                if (cfgObj == null) {
                    continue;
                }
                collected.add(new OrderingPredecessor(cfgObj, directSet.contains(prevCfg)));
                for (String child : childConfigsByParent.getOrDefault(prevCfg, Set.of())) {
                    if (!ancestors.contains(child) && visitedPred.add(child)) {
                        predQueue.add(child);
                    }
                }
                // Transitive upstream ordering closure (strictly backward: never follows downstream siblings!)
                for (String upstream : orderedBefore.getOrDefault(prevCfg, Set.of())) {
                    if (!ancestors.contains(upstream) && visitedPred.add(upstream)) {
                        predQueue.add(upstream);
                    }
                }
            }
            predConfigs = List.copyOf(collected);
            orderingPredConfigsByCfg.put(cfgFqn, predConfigs);
        }

        // Theorem-1 sound type/name/annotation filtering:
        // - Direct @AutoConfigureAfter/@AutoConfigureBefore predecessors (and wildcard/opaque queries)
        //   are preserved so explicit configuration ordering edges remain sound even when supertype
        //   hierarchies are partial/empty.
        // - Transitive upstream configurations/beans are included only when their producible footprint
        //   intersects the querying footprint, preventing unrelated chain blow-up.
        for (var pred : predConfigs) {
            var prevCfg = pred.cfg();
            if (footprint.wildcardOrOpaque) {
                depsOut.add("cfg:" + prevCfg.classFqn());
                for (var b : prevCfg.beans()) {
                    String bId = beanNodeId(b);
                    if (!bId.equals(selfBeanId)) {
                        depsOut.add(bId);
                    }
                }
                continue;
            }
            var prod = prodByCfg.get(prevCfg.classFqn());
            if (pred.direct()) {
                for (var b : prevCfg.beans()) {
                    String bId = beanNodeId(b);
                    if (bId.equals(selfBeanId)) {
                        continue;
                    }
                    boolean bMatch = prod != null && (intersects(prod.beanTypes.get(bId), footprint.types)
                            || intersects(prod.beanNames.get(bId), footprint.names)
                            || intersects(prod.beanAnnotations.get(bId), footprint.annotations));
                    if (bMatch || !knownClasses.contains(b.returnTypeFqn())) {
                        depsOut.add(bId);
                    }
                }
                depsOut.add("cfg:" + prevCfg.classFqn());
                continue;
            }
            if (prod == null) {
                continue;
            }
            boolean cfgMatched = intersects(prod.cfgTypes, footprint.types)
                    || intersects(prod.cfgAnnotations, footprint.annotations);
            List<String> matchedBeanIds = null;
            for (var b : prevCfg.beans()) {
                String bId = beanNodeId(b);
                if (bId.equals(selfBeanId)) {
                    continue;
                }
                if (intersects(prod.beanTypes.get(bId), footprint.types)
                        || intersects(prod.beanNames.get(bId), footprint.names)
                        || intersects(prod.beanAnnotations.get(bId), footprint.annotations)) {
                    if (matchedBeanIds == null) {
                        matchedBeanIds = new ArrayList<>(4);
                    }
                    matchedBeanIds.add(bId);
                }
            }
            if (cfgMatched || matchedBeanIds != null) {
                depsOut.add("cfg:" + prevCfg.classFqn());
                if (matchedBeanIds != null) {
                    depsOut.addAll(matchedBeanIds);
                }
            }
        }
    }

    private static boolean isBeanStateCondition(BytecodeAutoConfigScanner.ConditionAnnotation cond) {
        String simple = simpleName(cond.annotationFqn());
        return "ConditionalOnBean".equals(simple)
                || "ConditionalOnMissingBean".equals(simple)
                || "ConditionalOnSingleCandidate".equals(simple);
    }

    private static void collectDirectedCondition(
            String classFqn,
            String selfBeanId,
            String beanReturnType,
            BytecodeAutoConfigScanner.ConditionAnnotation cond,
            Set<String> knownClasses,
            Map<String, Set<String>> producersByType,
            Map<String, Set<String>> producersByName,
            Map<String, Set<String>> producersByAnnotation,
            Map<String, String> beanDeclaringClass,
            Set<String> varsOut,
            Set<String> depsOut) {
        String simple = simpleName(cond.annotationFqn());
        if (simple.equals("ConditionalOnProperty") || simple.equals("ConditionalOnBooleanProperty")) {
            addPropertyConditionVars(
                    cond.attributes().getOrDefault("prefix", List.of()),
                    cond.attributes().getOrDefault("name", List.of()),
                    cond.attributes().getOrDefault("value", List.of()),
                    varsOut);
            return;
        }
        if (simple.equals("ConditionalOnBooleanProperties")) {
            addPropertyConditionVars(
                    cond.attributes().getOrDefault("value.prefix", List.of()),
                    cond.attributes().getOrDefault("value.name", List.of()),
                    cond.attributes().getOrDefault("value.value", List.of()),
                    varsOut);
            return;
        }
        if (simple.equals("ConditionalOnThreading")) {
            varsOut.add("prop:spring.threads.virtual.enabled");
            return;
        }
        if (simple.equals("ConditionalOnWebApplication") || simple.equals("ConditionalOnNotWebApplication")) {
            varsOut.add("web:mode");
            return;
        }
        if (simple.equals("ConditionalOnExpression")) {
            for (String expr : cond.attributes().getOrDefault("value", List.of())) {
                BasicSpelEvaluator.propertyKeys(expr).ifPresent(keys -> {
                    for (String k : keys) {
                        if (k != null && !k.isBlank()) {
                            varsOut.add("prop:" + BytecodeAutoConfigScanner.normalizePropertyKey(k.trim()));
                        }
                    }
                });
            }
            varsOut.add("opaque:" + classFqn + "#ConditionalOnExpression");
            return;
        }
        if (simple.equals("Profile")) {
            for (String rawExpr : cond.attributes().getOrDefault("value", List.of())) {
                if (rawExpr == null) {
                    continue;
                }
                for (String token : rawExpr.split("[!&|()\\s]+")) {
                    String clean = token.trim();
                    if (!clean.isEmpty()) {
                        varsOut.add("profile:" + clean);
                    }
                }
            }
            return;
        }
        if (simple.equals("ConditionalOnClass") || simple.equals("ConditionalOnMissingClass")) {
            var targets = new ArrayList<String>();
            targets.addAll(cond.attributes().getOrDefault("value", List.of()));
            targets.addAll(cond.attributes().getOrDefault("name", List.of()));
            for (String t : targets) {
                // Align variable universe 1:1 with BytecodeAutoConfigScanner.registerConditionInCoi:
                // non-JDK classes resolve against closed classpath when knownClasses is non-empty;
                // standard JDK types and open-classpath queries emit class:* variables.
                if (knownClasses.isEmpty() || isStandardJdkType(t)) {
                    varsOut.add("class:" + t);
                }
            }
            return;
        }
        if (simple.equals("ConditionalOnBean")
                || simple.equals("ConditionalOnMissingBean")
                || simple.equals("ConditionalOnSingleCandidate")) {
            var typeTargets = new LinkedHashSet<String>();
            typeTargets.addAll(cond.attributes().getOrDefault("value", List.of()));
            typeTargets.addAll(cond.attributes().getOrDefault("type", List.of()));
            var nameTargets = cond.attributes().getOrDefault("name", List.of());
            var annotationTargets = cond.attributes().getOrDefault("annotation", List.of());
            var containerTargets = cond.attributes().getOrDefault("parameterizedContainer", List.of());
            if (typeTargets.isEmpty()
                    && nameTargets.isEmpty()
                    && annotationTargets.isEmpty()
                    && beanReturnType != null
                    && !PRIMITIVE_OR_OBJECT.contains(beanReturnType)) {
                typeTargets.add(beanReturnType);
            }
            for (String t : typeTargets) {
                varsOut.add("bean:" + t);
                // Soundness fix: exclude ONLY exact self bean (or same class for class-level conditions),
                // NEVER drop competing same-type or subtype producers!
                for (String pId : producersByType.getOrDefault(t, Set.of())) {
                    if (isAllowedProducerTarget(pId, selfBeanId, classFqn, beanDeclaringClass)) {
                        depsOut.add(pId);
                    }
                }
            }
            for (String n : nameTargets) {
                varsOut.add("bean:" + n);
                for (String pId : producersByName.getOrDefault(n, Set.of())) {
                    if (isAllowedProducerTarget(pId, selfBeanId, classFqn, beanDeclaringClass)) {
                        depsOut.add(pId);
                    }
                }
            }
            for (String ann : annotationTargets) {
                varsOut.add("bean-ann:" + ann);
                for (String pId : producersByAnnotation.getOrDefault(ann, Set.of())) {
                    if (isAllowedProducerTarget(pId, selfBeanId, classFqn, beanDeclaringClass)) {
                        depsOut.add(pId);
                    }
                }
            }
            for (String c : containerTargets) {
                varsOut.add("bean:" + c);
                for (String pId : producersByType.getOrDefault(c, Set.of())) {
                    if (isAllowedProducerTarget(pId, selfBeanId, classFqn, beanDeclaringClass)) {
                        depsOut.add(pId);
                    }
                }
            }
            return;
        }
        if (cond.opaque() || simple.startsWith("Conditional")) {
            varsOut.add("opaque:" + classFqn + "#" + simple);
        }
    }

    private static boolean isAllowedProducerTarget(
            String producerId,
            String selfBeanId,
            String declaringClassFqn,
            Map<String, String> beanDeclaringClass) {
        if (selfBeanId != null) {
            return !producerId.equals(selfBeanId);
        }
        // Class-level @ConditionalOn[Missing]Bean runs before this configuration's own @Bean methods are registered
        if (producerId.equals("cfg:" + declaringClassFqn)) {
            return false;
        }
        return !declaringClassFqn.equals(beanDeclaringClass.get(producerId));
    }

    private static void addPropertyConditionVars(
            List<String> prefixes,
            List<String> nameAttrs,
            List<String> valueAttrs,
            Set<String> varsOut) {
        String prefix = "";
        if (!prefixes.isEmpty()) {
            prefix = prefixes.getFirst().trim();
            while (prefix.endsWith(".")) {
                prefix = prefix.substring(0, prefix.length() - 1);
            }
        }
        var names = new ArrayList<String>(nameAttrs.size() + valueAttrs.size());
        names.addAll(nameAttrs);
        names.addAll(valueAttrs);
        for (String n : names) {
            if (n != null && !n.isBlank()) {
                String full = prefix.isEmpty() ? n.trim() : prefix + "." + n.trim();
                varsOut.add("prop:" + BytecodeAutoConfigScanner.normalizePropertyKey(full));
            }
        }
    }

    private static String stripArraySuffix(String typeFqn) {
        String t = typeFqn == null ? "" : typeFqn.trim();
        while (t.endsWith("[]")) {
            t = t.substring(0, t.length() - 2);
        }
        return t;
    }

    private static boolean isStandardJdkType(String fqn) {
        return fqn.startsWith("java.") || fqn.startsWith("javax.sql.") || fqn.startsWith("javax.naming.");
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    private static Set<FiniteDomain.Variable> extractVariables(ConditionExpression root) {
        var vars = new TreeSet<FiniteDomain.Variable>();
        var queue = new ArrayDeque<ConditionExpression>();
        var visited = new HashSet<ConditionExpression.Identity>();
        queue.add(root);
        while (!queue.isEmpty()) {
            var cur = queue.removeFirst();
            if (!visited.add(cur.identity())) {
                continue;
            }
            if (cur.operand() instanceof ConditionExpression.Profile profile) {
                if (!profile.name().isBlank()) {
                    vars.add(new FiniteDomain.Variable(FiniteDomain.Kind.PROFILE, profile.name()));
                }
            } else if (cur.operand() instanceof ConditionExpression.Property property) {
                for (String key : property.keys()) {
                    if (!key.isBlank()) {
                        vars.add(new FiniteDomain.Variable(FiniteDomain.Kind.PROPERTY, key));
                    }
                }
            } else if (cur.operand() instanceof ConditionExpression.Web) {
                vars.add(new FiniteDomain.Variable(FiniteDomain.Kind.WEB_MODE, "web-mode"));
            } else if (cur.operand() instanceof ConditionExpression.BasicSpel spel) {
                BasicSpelEvaluator.propertyKeys(spel.expression()).ifPresent(keys -> {
                    for (String k : keys) {
                        if (!k.isBlank()) {
                            vars.add(new FiniteDomain.Variable(FiniteDomain.Kind.PROPERTY, k));
                        }
                    }
                });
            }
            queue.addAll(cur.children());
        }
        return vars;
    }

    private static Set<String> extractCouplingKeys(ConditionExpression root) {
        var keys = new TreeSet<String>();
        var queue = new ArrayDeque<ConditionExpression>();
        var visited = new HashSet<ConditionExpression.Identity>();
        queue.add(root);
        while (!queue.isEmpty()) {
            var cur = queue.removeFirst();
            if (!visited.add(cur.identity())) {
                continue;
            }
            if (cur.operand() instanceof ConditionExpression.Bean bean) {
                for (String t : bean.types()) {
                    keys.add("bean-type:" + t);
                }
                for (String n : bean.names()) {
                    keys.add("bean-name:" + n);
                }
                for (String a : bean.annotations()) {
                    keys.add("bean-ann:" + a);
                }
            } else if (cur.operand() instanceof ConditionExpression.Opaque opaque) {
                keys.add("opaque:" + opaque.correlationKey().value());
            }
            queue.addAll(cur.children());
        }
        return keys;
    }
}
