package com.evolution.analysis.spring.condition;

import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.EntityIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.evidence.AffectedOutput;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.evidence.EvidenceRequirement;
import com.evolution.analysis.evidence.EvidenceSubject;
import com.evolution.analysis.evidence.ProviderObservationReference;
import com.evolution.analysis.frontend.JavaSymbolName;
import com.evolution.analysis.spring.*;
import com.evolution.analysis.spring.SpringMechanismInventory.*;
import com.evolution.analysis.spring.truth.IncrementalCdclReasoner;
import java.math.BigInteger;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static com.evolution.analysis.spring.condition.ConditionProcessing.Reason.*;

/** Passive evidence-to-IR boundary. Every M4A obligation is classified in the output denominator. */
public final class ConditionEvidenceLowering {
    public static final VersionedIdentifier PROVIDER = new VersionedIdentifier("spring.condition-lowering", "m8.4-native-spel-v3");
    public static final String GAP_SPEL_NUMERIC_RANGE_EXCEEDED = "SPEL_NUMERIC_RANGE_EXCEEDED";
    private static final java.util.regex.Pattern WRITTEN_ANNOTATION=java.util.regex.Pattern.compile("^\\s*@\\s*([\\p{javaJavaIdentifierPart}.]+)");
    private static final List<String> CONDITION_TYPES=SpringMechanismCatalog.entries().stream().filter(e->e.id().startsWith("spring.condition."))
            .flatMap(e->e.annotationTypes().stream()).distinct().sorted().toList();
    private static final List<String> NON_CONDITION_SPRING_TYPES=SpringMechanismCatalog.entries().stream().filter(e->!e.id().startsWith("spring.condition."))
            .flatMap(e->e.annotationTypes().stream()).distinct().sorted().toList();
    private static final List<String> KNOWN_NON_CONDITION_COMPAT_TYPES = concatCompatNonConditionTypes();
    private static final Set<String> CONDITION_TYPE_SET = Set.copyOf(CONDITION_TYPES);
    private static final Map<String, List<String>> CONDITION_TYPES_BY_SIMPLE = indexBySimpleName(CONDITION_TYPES);
    private static final Set<String> NON_CONDITION_TYPE_SET = Set.copyOf(KNOWN_NON_CONDITION_COMPAT_TYPES);
    private static final Set<String> NON_CONDITION_SIMPLE_NAMES = indexSimpleNames(KNOWN_NON_CONDITION_COMPAT_TYPES);
    private static final Map<String, String> CONDITION_CANONICAL_TO_TYPE = indexConditionCanonicalTypes();

    private static List<String> concatCompatNonConditionTypes() {
        var all = new TreeSet<String>(NON_CONDITION_SPRING_TYPES);
        all.addAll(List.of(
                "org.springframework.web.bind.annotation.RestController",
                "org.springframework.web.bind.annotation.RequestMapping",
                "org.springframework.web.bind.annotation.GetMapping",
                "org.springframework.web.bind.annotation.PostMapping",
                "org.springframework.web.bind.annotation.PutMapping",
                "org.springframework.web.bind.annotation.DeleteMapping",
                "org.springframework.web.bind.annotation.PatchMapping",
                "org.springframework.web.bind.annotation.RequestParam",
                "org.springframework.web.bind.annotation.PathVariable",
                "org.springframework.web.bind.annotation.RequestBody",
                "org.springframework.web.bind.annotation.RequestHeader",
                "org.springframework.web.bind.annotation.ResponseBody",
                "org.springframework.web.bind.annotation.ResponseStatus",
                "org.springframework.web.bind.annotation.ExceptionHandler",
                "org.springframework.web.bind.annotation.CrossOrigin",
                "org.springframework.web.bind.annotation.ControllerAdvice",
                "org.springframework.web.bind.annotation.RestControllerAdvice",
                "org.springframework.web.bind.annotation.ModelAttribute",
                "org.springframework.validation.annotation.Validated",
                "org.jspecify.annotations.NullMarked",
                "org.jspecify.annotations.NullUnmarked",
                "org.jspecify.annotations.Nullable",
                "org.jspecify.annotations.NonNull",
                "org.springframework.lang.Nullable",
                "org.springframework.lang.NonNull",
                "org.springframework.lang.NonNullApi",
                "org.springframework.lang.NonNullFields",
                "jakarta.annotation.Nullable",
                "jakarta.annotation.Nonnull",
                "javax.annotation.Nullable",
                "javax.annotation.Nonnull",
                "java.lang.Override",
                "java.lang.Deprecated",
                "java.lang.SuppressWarnings",
                "java.lang.FunctionalInterface",
                "java.lang.SafeVarargs"));
        return List.copyOf(all);
    }

    private static Map<String, List<String>> indexBySimpleName(List<String> types) {
        var map = new HashMap<String, List<String>>();
        for (String type : types) {
            int dot = type.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < type.length()) {
                map.computeIfAbsent(type.substring(dot + 1), ignored -> new ArrayList<>()).add(type);
            }
        }
        var frozen = new HashMap<String, List<String>>(map.size() * 2);
        map.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
        return Map.copyOf(frozen);
    }

    private static Set<String> indexSimpleNames(List<String> types) {
        var set = new HashSet<String>();
        for (String type : types) {
            int dot = type.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < type.length()) set.add(type.substring(dot + 1));
        }
        return Set.copyOf(set);
    }

    private static Map<String, String> indexConditionCanonicalTypes() {
        var map = new HashMap<String, String>();
        for (var entry : SpringMechanismCatalog.entries()) {
            if (!entry.id().startsWith("spring.condition.")) continue;
            for (String type : entry.annotationTypes()) {
                int dot = type.lastIndexOf('.');
                String key = JavaSymbolName.topLevelType(type.substring(0, dot), type.substring(dot + 1)).canonicalName();
                map.putIfAbsent(key, type);
            }
        }
        return Map.copyOf(map);
    }
    public record Limits(int maxLoweredRows, int maxMetadataCharacters, int maxProfileDepth) {
        public Limits { if (maxLoweredRows < 1 || maxMetadataCharacters < 1 || maxProfileDepth < 1) throw new IllegalArgumentException("Positive lowering limits required"); }
        public static Limits conservative() { return new Limits(10000, 16384, 256); }
    }
    /** The supplying provider evaluates the entire exact annotation query, including linkage/absence closure.
     * A classpath filename or a version label alone is not such an observation. */
    public record BuildObservation(ContentDigest rawObservationIdentity, ConditionExpression.BuildPredicate predicate,
                                   SpringBuildContext.Identity buildContext, LogicalValue value, ConditionEvidence evidence) {
        public BuildObservation {
            Objects.requireNonNull(rawObservationIdentity); Objects.requireNonNull(predicate); Objects.requireNonNull(buildContext);
            Objects.requireNonNull(value); Objects.requireNonNull(evidence);
        }
        public ContentDigest identity() { return ConditionIdentitySupport.digest(this); }
    }
    public enum Outcome { LOWERED, OPAQUE, NOT_A_CONDITION }
    /** Written catalog-name candidates are navigation/acquisition evidence only.
     * They never enter the condition model or establish annotation authenticity. */
    public record SourceCandidate(ContentDigest rawObservation,List<String> candidateTypes,
                                  String typeBinding,boolean evaluationAllowed,ConditionEvidence evidence) {
        public SourceCandidate {candidateTypes=List.copyOf(candidateTypes);if(evaluationAllowed)throw new IllegalArgumentException("Unbound source candidate cannot be evaluated");}
    }
    public record Row(ContentDigest obligation, ContentDigest rawObservation, Outcome outcome,
                      Optional<ConditionOccurrence.View> occurrence) {
        public Row {
            Objects.requireNonNull(obligation); Objects.requireNonNull(rawObservation); Objects.requireNonNull(outcome); Objects.requireNonNull(occurrence);
            if (occurrence.isPresent() == (outcome == Outcome.NOT_A_CONDITION)) throw new IllegalArgumentException("Lowering row/occurrence mismatch");
        }
    }
    public record Coverage(int inputObligations, int loweredRows, int opaqueRows, int otherObligations) {
        public Coverage {
            if (inputObligations < 0 || loweredRows < 0 || opaqueRows < 0 || otherObligations < 0
                    || (long) loweredRows + opaqueRows + otherObligations != inputObligations) throw new IllegalArgumentException("Lowering denominator must be closed");
        }
    }
    public static final class Result {
        private final ContentDigest input, inventory;
        private final ConditionExpression.Semantics semantics;
        private final SpringFrameworkEvidence.ValidationMode validationMode;
        private final List<Row> rows;
        private final List<ConditionOccurrence> occurrences;
        private final List<ConditionProcessing.Issue> issues;
        private final List<CapabilityGapRecord> gaps;
        private final List<SourceCandidate> sourceCandidates;
        private final Map<ConditionOccurrence.Identity, PbLoweringSummary> pbLowerings;
        private volatile ContentDigest cachedIdentity;
        Result(ContentDigest input, SpringMechanismInventory inventory, SpringBuildContext build,
               List<Row> rows, List<ConditionOccurrence> occurrences, Collection<ConditionProcessing.Issue> issues) {
            this(input, inventory, build, rows, occurrences, issues, SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED);
        }
        Result(ContentDigest input, SpringMechanismInventory inventory, SpringBuildContext build,
               List<Row> rows, List<ConditionOccurrence> occurrences, Collection<ConditionProcessing.Issue> issues,
               SpringFrameworkEvidence.ValidationMode validationMode) {
            this(input, inventory, build, rows, occurrences, issues, validationMode, Map.of(), List.of());
        }
        Result(ContentDigest input, SpringMechanismInventory inventory, SpringBuildContext build,
               List<Row> rows, List<ConditionOccurrence> occurrences, Collection<ConditionProcessing.Issue> issues,
               SpringFrameworkEvidence.ValidationMode validationMode,
               Map<ConditionOccurrence.Identity, PbLoweringSummary> pbLowerings,
               Collection<CapabilityGapRecord> extraGaps) {
            this.input = input; this.inventory = inventory.identity(); semantics = ConditionEvidenceLowering.semantics(inventory.frameworkEvidence());
            this.validationMode = Objects.requireNonNull(validationMode);
            this.rows = List.copyOf(rows); this.occurrences = List.copyOf(occurrences);
            this.issues = issues.stream().distinct().sorted(Comparator.comparing(ConditionProcessing.Issue::identity)).toList();
            var combinedGaps = new TreeSet<>(ConditionProcessing.gaps(PROVIDER, input, build, this.issues));
            if (extraGaps != null) {
                combinedGaps.addAll(extraGaps);
            }
            if (validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                    && !inventory.frameworkEvidence().acceptedConditionFragment(true)) {
                combinedGaps.add(compatGap(build, input, inventory.frameworkEvidence()));
            }
            gaps = List.copyOf(combinedGaps);
            this.pbLowerings = pbLowerings == null || pbLowerings.isEmpty()
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(pbLowerings));
            var candidates=new ArrayList<SourceCandidate>();
            for(var raw:inventory.rawObservations())if(raw.kind()==RawKind.ANNOTATION_USE&&raw.resolvedTarget().isEmpty()
                    && (validationMode == SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED || !inventory.frameworkEvidence().artifacts().isEmpty())) {
                var types=sourceCandidateTypes(raw);
                if(!types.isEmpty())build.sourceDigest(raw.document()).ifPresent(digest->candidates.add(new SourceCandidate(raw.identity(),types,"NOT_ESTABLISHED",false,
                        new ConditionEvidence.Source(raw.document(),digest,raw.span(),raw.ordinal()))));
            }
            sourceCandidates=List.copyOf(candidates);
        }
        public ContentDigest inputIdentity() { return input; }
        public ContentDigest inventoryIdentity() { return inventory; }
        public ConditionExpression.Semantics semantics() { return semantics; }
        public SpringFrameworkEvidence.ValidationMode validationMode() { return validationMode; }
        public List<Row> rows() { return rows; }
        public List<ConditionOccurrence> occurrences() { return occurrences; }
        public List<ConditionProcessing.Issue> issues() { return issues; }
        public List<CapabilityGapRecord> capabilityGaps() { return gaps; }
        public List<SourceCandidate> sourceCandidates() {return sourceCandidates;}
        public Map<ConditionOccurrence.Identity, PbLoweringSummary> pbLowerings() { return pbLowerings; }
        public ContentDigest identity() {
            ContentDigest cached = cachedIdentity;
            if (cached != null) return cached;
            ContentDigest computed = ConditionIdentitySupport.digest(canonicalForm());
            cachedIdentity = computed;
            return computed;
        }
        public Coverage coverage() {
            return new Coverage(rows.size(), count(Outcome.LOWERED), count(Outcome.OPAQUE), count(Outcome.NOT_A_CONDITION));
        }
        private int count(Outcome outcome) { return (int) rows.stream().filter(r -> r.outcome() == outcome).count(); }
        public Object canonicalForm() {
            // Immutable original inventory and DAG roots remain available to the caller; flat expression table below.
            var expressions = new TreeMap<ConditionExpression.Identity, ConditionExpression.View>();
            for (var row : occurrences) {
                Deque<Iterator<ConditionExpression>> pending = new ArrayDeque<>(); pending.push(List.of(row.expression()).iterator());
                while (!pending.isEmpty()) {
                    if (!pending.peek().hasNext()) { pending.pop(); continue; }
                    var node = pending.peek().next();
                    if (expressions.putIfAbsent(node.identity(), node.view()) == null && !node.children().isEmpty()) pending.push(node.children().iterator());
                }
            }
            var entries = new LinkedHashMap<String, Object>();
            entries.put("schema", "spring-condition-lowering-v1");
            entries.put("provider", PROVIDER);
            entries.put("inputIdentity", input);
            entries.put("inventoryIdentity", inventory);
            entries.put("semantics", semantics);
            if (validationMode != SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED) {
                entries.put("validationMode", validationMode.name());
            }
            entries.put("rows", rows);
            entries.put("expressions", List.copyOf(expressions.values()));
            entries.put("issues", issues);
            entries.put("capabilityGaps", gaps);
            entries.put("coverage", coverage());
            entries.put("sourceCandidates", sourceCandidates);
            if (!pbLowerings.isEmpty()) {
                entries.put("pbLowerings", pbLowerings);
            }
            return Collections.unmodifiableMap(entries);
        }
    }
    public record BeanCandidateBinding(int[] candidateLits, boolean[] primaryFlags, int resultLit) {
        public BeanCandidateBinding {
            candidateLits = candidateLits == null ? new int[0] : Arrays.copyOf(candidateLits, candidateLits.length);
            primaryFlags = primaryFlags == null ? new boolean[candidateLits.length] : Arrays.copyOf(primaryFlags, primaryFlags.length);
            if (candidateLits.length != primaryFlags.length) {
                throw new IllegalArgumentException("candidateLits/primaryFlags length mismatch");
            }
        }
    }
    public record PbLoweringContext(
            IncrementalCdclReasoner.Session session,
            Map<String, IntDomainBounds> propertyBounds,
            Map<String, int[]> propertyBitLits,
            Map<String, Map<Integer, Integer>> propertyValueLits,
            Map<ContentDigest, Integer> resultLits,
            Map<ContentDigest, BeanCandidateBinding> beanCandidates,
            SnapshotIdentity snapshot) {
        public PbLoweringContext {
            Objects.requireNonNull(session, "session");
            propertyBounds = propertyBounds == null ? Map.of() : Map.copyOf(propertyBounds);
            propertyBitLits = propertyBitLits == null ? Map.of() : Map.copyOf(propertyBitLits);
            propertyValueLits = propertyValueLits == null ? Map.of() : Map.copyOf(propertyValueLits);
            resultLits = resultLits == null ? Map.of() : Map.copyOf(resultLits);
            beanCandidates = beanCandidates == null ? Map.of() : Map.copyOf(beanCandidates);
        }
    }
    private ConditionEvidenceLowering() {}
    public static ConditionExpression.Semantics semantics(SpringFrameworkEvidence evidence) {
        return new ConditionExpression.Semantics(ExogenousConditionEvaluator.SEMANTICS, evidence.identity());
    }
    public static Result lower(SpringBuildContext build, SpringMechanismInventory inventory,
                               List<BuildObservation> observations, Limits limits) {
        return lower(build, inventory, observations, limits, SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED, null);
    }
    public static Result lower(SpringBuildContext build, SpringMechanismInventory inventory,
                               List<BuildObservation> observations, Limits limits,
                               SpringFrameworkEvidence.ValidationMode validationMode) {
        return lower(build, inventory, observations, limits, validationMode, null);
    }
    public static Result lower(SpringBuildContext build, SpringMechanismInventory inventory,
                               List<BuildObservation> observations, Limits limits,
                               SpringFrameworkEvidence.ValidationMode validationMode,
                               PbLoweringContext pbContext) {
        Objects.requireNonNull(build); Objects.requireNonNull(inventory); Objects.requireNonNull(limits);
        Objects.requireNonNull(validationMode);
        observations = ContractChecks.sortedDistinct(observations, Comparator.comparing(BuildObservation::identity), "build condition observations");
        var inputMap = new LinkedHashMap<String, Object>();
        inputMap.put("provider", PROVIDER);
        inputMap.put("build", build.identity());
        inputMap.put("inventory", inventory.identity());
        inputMap.put("observations", observations);
        inputMap.put("limits", limits);
        if (validationMode != SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED) {
            inputMap.put("validationMode", validationMode.name());
        }
        var input = ConditionIdentitySupport.digest(inputMap);
        var semantics = semantics(inventory.frameworkEvidence());
        boolean matchingBuild = inventory.analysis().equals(build.analysisIdentity()) && build.containsFrameworkEvidence(inventory.frameworkEvidence());
        Map<ContentDigest, RawObservation> raw = new HashMap<>(); inventory.rawObservations().forEach(r -> raw.put(r.identity(), r));
        Map<ContentDigest, List<BuildObservation>> builds = new HashMap<>();
        for (var observation : observations) builds.computeIfAbsent(observation.rawObservationIdentity(), ignored -> new ArrayList<>()).add(observation);
        List<Row> rows = new ArrayList<>(); List<ConditionOccurrence> occurrences = new ArrayList<>();
        List<ConditionProcessing.Issue> issues = new ArrayList<>();
        Map<ConditionOccurrence.Identity, PbLoweringSummary> pbLowerings = new LinkedHashMap<>();
        List<CapabilityGapRecord> extraGaps = new ArrayList<>();
        int attempted = 0;
        for (var obligation : inventory.obligations()) {
            boolean condition = obligation.primaryMechanism().startsWith("spring.condition.");
            boolean unclassified = obligation.classification() == Classification.UNCLASSIFIED;
            if (!condition && !unclassified) {
                rows.add(new Row(obligation.identity(), obligation.rawObservationIdentity(), Outcome.NOT_A_CONDITION, Optional.empty())); continue;
            }
            var observation = raw.get(obligation.rawObservationIdentity());
            boolean compatSourceScoped = validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                    && inventory.frameworkEvidence().artifacts().isEmpty();
            boolean sourceSpanValid = observation.kind() == RawKind.ANNOTATION_USE
                    && observation.span().isPresent()
                    && build.sourceDigest(observation.document()).isPresent()
                    && (observation.evidenceState() == EvidenceState.VERIFIED
                        || (compatSourceScoped && observation.evidenceState() == EvidenceState.UNRESOLVED));
            List<String> cachedCandidates = null;
            if (compatSourceScoped
                    && !condition && unclassified
                    && sourceSpanValid) {
                cachedCandidates = sourceCandidateTypes(observation);
                if (cachedCandidates.isEmpty() && isKnownNonConditionSpringAnnotation(observation)) {
                    rows.add(new Row(obligation.identity(), observation.identity(), Outcome.NOT_A_CONDITION, Optional.empty())); continue;
                }
            }
            ConditionEvidence evidence = build.sourceDigest(observation.document())
                    .<ConditionEvidence>map(digest -> new ConditionEvidence.Source(observation.document(), digest, observation.span(), observation.ordinal()))
                    .orElseGet(() -> new ConditionEvidence.Derived(List.of(inventory.identity(), observation.identity()), PROVIDER, "unavailable-source"));
            ConditionProcessing.Reason reason = null;
            ConditionExpression expression = null;
            String rawType = exactAnnotationType(observation, inventory.frameworkEvidence(), validationMode);
            boolean sourceScoped = false;
            if (compatSourceScoped
                    && sourceSpanValid
                    && (rawType == null || unclassified)) {
                if (cachedCandidates == null) cachedCandidates = sourceCandidateTypes(observation);
                if (cachedCandidates.size() == 1) {
                    rawType = cachedCandidates.getFirst();
                    sourceScoped = true;
                }
            }
            final String type = rawType;
            boolean effectiveUnclassified = unclassified && !sourceScoped;
            if (!matchingBuild) reason = BUILD_CONTEXT_MISMATCH;
            else if (build.sourceDigest(observation.document()).isEmpty()) reason = SOURCE_EVIDENCE_MISMATCH;
            else if (observation.span().isEmpty()) reason = MISSING_SOURCE_SPAN;
            else if (effectiveUnclassified) {
                if (cachedCandidates == null) cachedCandidates = sourceCandidateTypes(observation);
                reason = !cachedCandidates.isEmpty() && observation.resolvedTarget().isEmpty()
                        ? ANNOTATION_TYPE_EVIDENCE_MISSING : POTENTIAL_CONDITION_UNCLASSIFIED;
            }
            else if (++attempted > limits.maxLoweredRows() || observation.spelling().length() > limits.maxMetadataCharacters()) reason = LOWERING_LIMIT;
            else if (obligation.secondaryTags().contains("spring.annotation.composed")) reason = ANNOTATION_COMPOSITION_UNSUPPORTED;
            else if (type == null || observation.kind() != RawKind.ANNOTATION_USE || (!sourceScoped && observation.evidenceState() != EvidenceState.VERIFIED)) reason = ANNOTATION_METADATA_UNSUPPORTED;
            else if (!inventory.frameworkEvidence().allows(type.startsWith("org.springframework.boot."), validationMode)) reason = VERSION_FRAGMENT_NOT_VALIDATED;
            else {
                try {
                    if (type.equals("org.springframework.context.annotation.Profile")) {
                        var attributes = LiteralConditionAnnotation.parse(observation.spelling());
                        if (!Set.of("value").containsAll(attributes.keySet())) throw LiteralConditionAnnotation.unsupported();
                        var values = LiteralConditionAnnotation.strings(attributes, "value", List.of());
                        if (values.isEmpty()) throw LiteralConditionAnnotation.unsupported();
                        List<ConditionExpression> expressions = new ArrayList<>();
                        for (String value : values) expressions.add(ProfileExpressionLowering.parse(value, semantics, limits.maxProfileDepth()));
                        expression = ProfileExpressionLowering.combine(semantics, false, expressions);
                    } else if (type.endsWith(".ConditionalOnProperty")) {
                        var attributes = LiteralConditionAnnotation.parse(observation.spelling());
                        if (!Set.of("name", "value", "prefix", "havingValue", "matchIfMissing").containsAll(attributes.keySet())) throw LiteralConditionAnnotation.unsupported();
                        var names = LiteralConditionAnnotation.strings(attributes, "name", List.of());
                        var values = LiteralConditionAnnotation.strings(attributes, "value", List.of());
                        if (names.isEmpty() == values.isEmpty()) throw LiteralConditionAnnotation.unsupported();
                        var selected = names.isEmpty() ? values : names;
                        expression = ConditionExpression.atom(semantics, new ConditionExpression.Property(
                                LiteralConditionAnnotation.string(attributes, "prefix", "").trim(), selected.stream().distinct().toList(),
                                LiteralConditionAnnotation.string(attributes, "havingValue", ""), LiteralConditionAnnotation.bool(attributes, "matchIfMissing", false)));
                    } else if (type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnExpression")) {
                        var attributes=LiteralConditionAnnotation.parse(observation.spelling());
                        if(!Set.of("value").containsAll(attributes.keySet()))throw LiteralConditionAnnotation.unsupported();
                        String spelExpr = LiteralConditionAnnotation.string(attributes,"value","true");
                        expression=ConditionExpression.atom(semantics,new ConditionExpression.BasicSpel(spelExpr));
                    } else if (type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication")) {
                        var attributes = LiteralConditionAnnotation.parse(observation.spelling());
                        if (!Set.of("type").containsAll(attributes.keySet())) throw LiteralConditionAnnotation.unsupported();
                        String webType = enumSimpleName(attributes.get("type"), "ANY");
                        expression = switch (webType) {
                            case "SERVLET" -> ConditionExpression.atom(semantics, new ConditionExpression.Web(FiniteDomain.WebMode.SERVLET));
                            case "REACTIVE" -> ConditionExpression.atom(semantics, new ConditionExpression.Web(FiniteDomain.WebMode.REACTIVE));
                            case "ANY" -> ConditionExpression.any(semantics, List.of(
                                    ConditionExpression.atom(semantics, new ConditionExpression.Web(FiniteDomain.WebMode.SERVLET)),
                                    ConditionExpression.atom(semantics, new ConditionExpression.Web(FiniteDomain.WebMode.REACTIVE))));
                            default -> throw LiteralConditionAnnotation.unsupported();
                        };
                    } else if (type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication")) {
                        var attributes = LiteralConditionAnnotation.parse(observation.spelling());
                        if (!attributes.isEmpty()) throw LiteralConditionAnnotation.unsupported();
                        expression = ConditionExpression.atom(semantics, new ConditionExpression.Web(FiniteDomain.WebMode.NONE));
                    } else if (buildPredicate(type).isPresent()) {
                        var supplied = builds.getOrDefault(observation.identity(), List.of());
                        if (supplied.isEmpty()) reason = BUILD_EVIDENCE_UNAVAILABLE;
                        else if (supplied.stream().map(BuildObservation::value).distinct().count() != 1
                                || supplied.stream().anyMatch(b -> b.predicate() != buildPredicate(type).orElseThrow()
                                || !b.buildContext().equals(build.identity()))) reason = BUILD_EVIDENCE_CONFLICT;
                        else {
                            List<ContentDigest> inputs = supplied.stream().map(BuildObservation::identity).toList();
                            var proof = new ConditionEvidence.Derived(inputs, PROVIDER, "whole-annotation-build-query");
                            boolean validEvidence = supplied.stream().allMatch(b -> !(b.evidence() instanceof ConditionEvidence.Source source)
                                    || source.span().isPresent() && build.containsSource(source));
                            if (!validEvidence) reason = SOURCE_EVIDENCE_MISMATCH;
                            else expression = ConditionExpression.atom(semantics, new ConditionExpression.Build(buildPredicate(type).orElseThrow(),
                                    observation.identity().value(), build.identity(), supplied.getFirst().value(), proof));
                        }
                    } else if (obligation.primaryMechanism().equals("spring.condition.bean-state")
                            || type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnBean")
                            || type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean")
                            || type.equals("org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate")) {
                        BeanCandidateBinding beanBinding = pbContext == null ? null : pbContext.beanCandidates().get(observation.identity());
                        if (beanBinding != null) {
                            expression = buildBeanConditionExpression(semantics, type, observation.spelling());
                        } else {
                            reason = BEAN_STATE_REQUIRED;
                        }
                    } else reason = OPAQUE_CONDITION;
                } catch (IllegalArgumentException exception) {
                    // Only the bounded decoder/IR construction runs here. Never expose target text in diagnostics.
                    reason = ANNOTATION_METADATA_UNSUPPORTED;
                }
            }
            if (reason != null) expression = ConditionExpression.atom(semantics, new ConditionExpression.Opaque(
                    ConditionIdentitySupport.digest(Map.of("build", build.identity(), "inventory", inventory.identity(), "raw", observation.identity())),
                    reason == VERSION_FRAGMENT_NOT_VALIDATED ? ConditionExpression.OpaqueReason.VERSION_NOT_VALIDATED
                            : reason == OPAQUE_CONDITION ? ConditionExpression.OpaqueReason.CUSTOM_CODE : ConditionExpression.OpaqueReason.UNSUPPORTED_PREDICATE));
            var occurrence = new ConditionOccurrence(Objects.requireNonNull(expression), evidence,
                    "m4a-obligation/" + obligation.identity().value(), obligation.role(), obligation.roleOrdinal());
            occurrences.add(occurrence);
            rows.add(new Row(obligation.identity(), observation.identity(), reason == null ? Outcome.LOWERED : Outcome.OPAQUE, Optional.of(occurrence.view())));
            if (reason != null) {
                issues.add(new ConditionProcessing.Issue(reason, obligation.identity().value(), Optional.of(occurrence.identity()), List.of(evidence)));
            } else if (pbContext != null) {
                attachPbLoweringIfApplicable(
                        pbContext, build, input, type, observation, occurrence, pbLowerings, extraGaps);
            }
        }
        // Extra supplied proofs stay explicit; they are neither silently applied nor allowed to alter another row.
        for (var observation : observations) if (!raw.containsKey(observation.rawObservationIdentity())) {
            issues.add(new ConditionProcessing.Issue(BUILD_EVIDENCE_CONFLICT, observation.identity().value(), Optional.empty(), List.of(observation.evidence())));
        }
        return new Result(input, inventory, build, rows, occurrences, issues, validationMode, pbLowerings, extraGaps);
    }
    private static ConditionExpression buildBeanConditionExpression(
            ConditionExpression.Semantics semantics,
            String type,
            String spelling) {
        ConditionExpression.BeanPredicate pred = type.endsWith("ConditionalOnMissingBean")
                ? ConditionExpression.BeanPredicate.MISSING
                : (type.endsWith("ConditionalOnSingleCandidate")
                ? ConditionExpression.BeanPredicate.SINGLE_CANDIDATE
                : ConditionExpression.BeanPredicate.PRESENT);
        var types = new ArrayList<String>();
        var names = new ArrayList<String>();
        var anns = new ArrayList<String>();
        try {
            var attrs = LiteralConditionAnnotation.parse(spelling);
            if (attrs.containsKey("value")) types.addAll(LiteralConditionAnnotation.classes(attrs, "value"));
            types.addAll(LiteralConditionAnnotation.strings(attrs, "type", List.of()));
            names.addAll(LiteralConditionAnnotation.strings(attrs, "name", List.of()));
            if (attrs.containsKey("annotation")) anns.addAll(LiteralConditionAnnotation.classes(attrs, "annotation"));
        } catch (RuntimeException ignored) {
        }
        if (types.isEmpty() && names.isEmpty() && anns.isEmpty()) {
            types.add("java.lang.Object");
        }
        return ConditionExpression.atom(semantics, new ConditionExpression.Bean(
                pred, "default", types, names, anns, ConditionExpression.Search.ALL));
    }

    private static void attachPbLoweringIfApplicable(
            PbLoweringContext pbContext,
            SpringBuildContext build,
            ContentDigest inputIdentity,
            String type,
            RawObservation observation,
            ConditionOccurrence occurrence,
            Map<ConditionOccurrence.Identity, PbLoweringSummary> pbLowerings,
            List<CapabilityGapRecord> extraGaps) {
        SnapshotIdentity snapshot = pbContext.snapshot() != null
                ? pbContext.snapshot() : build.snapshotIdentity();
        if (occurrence.expression().operand() instanceof ConditionExpression.BasicSpel spel) {
            var parsedOpt = parseSpelNumericThreshold(spel.expression());
            if (parsedOpt.isEmpty()) {
                return;
            }
            var spec = parsedOpt.orElseThrow();
            int resultLit = pbContext.resultLits().getOrDefault(observation.identity(), 0);
            boolean hasBinaryCoverage = !pbContext.propertyBounds().isEmpty()
                    && !pbContext.propertyBitLits().isEmpty()
                    && spec.terms().stream().allMatch(t ->
                            pbContext.propertyBounds().containsKey(t.propertyKey())
                                    && pbContext.propertyBitLits().containsKey(t.propertyKey()));
            if (hasBinaryCoverage) {
                var outcome = tryLowerSpelNumericThresholdBinaryWeightedToPb(
                        spec, pbContext.propertyBounds(), pbContext.propertyBitLits(),
                        resultLit, pbContext.session(), snapshot, inputIdentity,
                        occurrence.identity().value());
                outcome.summary().ifPresent(s -> pbLowerings.put(occurrence.identity(), s));
                outcome.capabilityGap().ifPresent(extraGaps::add);
                return;
            }
            boolean hasOneHotCoverage = !pbContext.propertyValueLits().isEmpty()
                    && spec.terms().stream().allMatch(t ->
                            pbContext.propertyValueLits().containsKey(t.propertyKey()));
            if (hasOneHotCoverage) {
                try {
                    var summary = lowerSpelNumericThresholdToPb(
                            spec, pbContext.propertyValueLits(), resultLit, pbContext.session());
                    pbLowerings.put(occurrence.identity(), summary);
                } catch (ArithmeticException overflow) {
                    extraGaps.add(spelNumericRangeGap(
                            snapshot, inputIdentity, occurrence.identity().value(), overflow.getMessage()));
                }
            }
        } else if (type != null && pbContext.beanCandidates().containsKey(observation.identity())) {
            var binding = pbContext.beanCandidates().get(observation.identity());
            if (type.endsWith("ConditionalOnSingleCandidate")) {
                var summary = lowerSingleCandidateToPb(
                        binding.candidateLits(), binding.primaryFlags(),
                        binding.resultLit(), pbContext.session());
                pbLowerings.put(occurrence.identity(), summary);
            } else if (type.endsWith("ConditionalOnBean")) {
                var summary = lowerBeanPresenceToPb(
                        binding.candidateLits(), binding.resultLit(), true, pbContext.session());
                pbLowerings.put(occurrence.identity(), summary);
            } else if (type.endsWith("ConditionalOnMissingBean")) {
                var summary = lowerBeanPresenceToPb(
                        binding.candidateLits(), binding.resultLit(), false, pbContext.session());
                pbLowerings.put(occurrence.identity(), summary);
            }
        }
    }

    private static PbLoweringSummary lowerBeanPresenceToPb(
            int[] candidateLits,
            int resultLit,
            boolean requirePresent,
            IncrementalCdclReasoner.Session session) {
        int n = candidateLits.length;
        int[] weights = new int[n];
        Arrays.fill(weights, 1);
        var constraints = new ArrayList<IncrementalCdclReasoner.PbConstraint>();
        int[] auxCounter = new int[] { 0 };
        if (requirePresent) {
            emitLinearGe(candidateLits, weights, 1L, 0L, n, resultLit, constraints);
        } else {
            int[] negLits = new int[n];
            for (int i = 0; i < n; i++) {
                negLits[i] = -candidateLits[i];
            }
            emitLinearGe(negLits, weights, n, 0L, n, resultLit, constraints);
        }
        if (session != null) {
            for (var pb : constraints) {
                session.addPbConstraint(pb);
            }
        }
        int pbLits = constraints.stream().mapToInt(IncrementalCdclReasoner.PbConstraint::literalCount).sum();
        int baselineLits = Math.max(1, n * 3);
        double reduction = baselineLits <= 0 ? 0.0 : 1.0 - ((double) pbLits / baselineLits);
        return new PbLoweringSummary(constraints, auxCounter[0], pbLits, baselineLits, reduction);
    }

    /** Builds a typed {@link CapabilityGapRecord} for {@code SPEL_NUMERIC_RANGE_EXCEEDED} (I3). */
    public static CapabilityGapRecord spelNumericRangeGap(
            SnapshotIdentity snapshot,
            ContentDigest inputIdentity,
            String targetId,
            String detail) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(inputIdentity, "inputIdentity");
        String note = "SpEL numeric threshold exceeded safe PB bit-width/weight bounds ("
                + (detail == null ? "range overflow" : detail) + "); failed closed under I3.";
        var obs = ProviderObservationReference.create(
                PROVIDER,
                "spring.condition.spel-numeric-range",
                inputIdentity,
                ContentDigest.sha256Utf8(GAP_SPEL_NUMERIC_RANGE_EXCEEDED + ":" + (targetId == null ? "" : targetId)));
        var subject = EvidenceSubject.observation(obs.identity());
        var req = new EvidenceRequirement(
                EvidenceRequirement.Kind.CONFIGURATION,
                "spring.condition.spel-numeric-range-exceeded",
                List.of(subject),
                EvidenceRequirement.AuthorizationClass.PASSIVE,
                List.of(note));
        return CapabilityGapRecord.create(
                ConditionProcessing.GAP_CATALOG,
                EvidenceContext.forSnapshot(snapshot),
                PROVIDER,
                "spring.condition-processing",
                GAP_SPEL_NUMERIC_RANGE_EXCEEDED,
                subject,
                List.of(),
                List.of(obs),
                List.of(req),
                List.of(),
                List.of(new AffectedOutput(AffectedOutput.Kind.ANALYSIS_COVERAGE, "spring.condition-processing")),
                List.of(),
                List.of(),
                List.of(note));
    }

    private static CapabilityGapRecord compatGap(SpringBuildContext build, ContentDigest input, SpringFrameworkEvidence framework) {
        String code = framework.artifacts().isEmpty() ? "FRAMEWORK_JARS_UNRESOLVED_SOURCE_SCOPED" : "VERSION_FAMILY_COMPATIBLE_UNPINNED";
        var observation = com.evolution.analysis.evidence.ProviderObservationReference.create(PROVIDER, "spring.condition.compatibility", input, ContentDigest.sha256Utf8(code));
        var subject = com.evolution.analysis.evidence.EvidenceSubject.observation(observation.identity());
        var req = new com.evolution.analysis.evidence.EvidenceRequirement(
                com.evolution.analysis.evidence.EvidenceRequirement.Kind.DEPENDENCY_ARTIFACT,
                "spring.condition." + code.toLowerCase(Locale.ROOT).replace('_', '-'),
                List.of(subject),
                com.evolution.analysis.evidence.EvidenceRequirement.AuthorizationClass.PASSIVE,
                List.of("Framework JAR bytes are not pinned to the R0 tuple; condition lowering ran in compatible/source-scoped mode."));
        return CapabilityGapRecord.create(ConditionProcessing.GAP_CATALOG,
                com.evolution.analysis.evidence.EvidenceContext.forSnapshot(build.snapshotIdentity()),
                PROVIDER, "spring.condition-processing", code, subject, List.of(),
                List.of(observation), List.of(req), List.of(),
                List.of(new com.evolution.analysis.evidence.AffectedOutput(
                        com.evolution.analysis.evidence.AffectedOutput.Kind.ANALYSIS_COVERAGE, "spring.condition-processing")),
                List.of(), List.of(),
                List.of("Compatible Spring version family or source-scoped analysis is not a substitute for pinned R0 artifact hashes."));
    }
    public static List<String> sourceCandidateTypes(RawObservation observation) {
        var name = WRITTEN_ANNOTATION.matcher(observation.spelling());
        if (!name.find()) return List.of();
        String written = name.group(1);
        if (written.indexOf('.') >= 0) {
            return CONDITION_TYPE_SET.contains(written) ? List.of(written) : List.of();
        }
        return CONDITION_TYPES_BY_SIMPLE.getOrDefault(written, List.of());
    }
    private static boolean isKnownNonConditionSpringAnnotation(RawObservation observation) {
        if (SpringMechanismCatalog.isKnownNonSpringEcosystemAnnotation(observation.stableReference())) {
            return true;
        }
        var name = WRITTEN_ANNOTATION.matcher(observation.spelling());
        if (!name.find()) return false;
        String written = name.group(1);
        return written.indexOf('.') >= 0
                ? (NON_CONDITION_TYPE_SET.contains(written)
                        || SpringMechanismCatalog.isKnownNonSpringEcosystemTypeName(written))
                : NON_CONDITION_SIMPLE_NAMES.contains(written);
    }

    private static final Set<String> NON_DISCOVERY_COMPAT_TYPES = Set.of(
            // DI / site / bean modifier metadata (never registers or discovers beans)
            "org.springframework.beans.factory.annotation.Autowired",
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "jakarta.inject.Named",
            "javax.inject.Named",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource",
            "org.springframework.beans.factory.annotation.Value",
            "org.springframework.beans.factory.annotation.Qualifier",
            "org.springframework.context.annotation.Primary",
            "org.springframework.context.annotation.Fallback",
            "org.springframework.context.annotation.Lazy",
            "org.springframework.core.annotation.Order",
            "org.springframework.context.annotation.Scope",
            "org.springframework.web.context.annotation.RequestScope",
            "org.springframework.web.context.annotation.SessionScope",
            "org.springframework.web.context.annotation.ApplicationScope",
            "org.springframework.context.annotation.DependsOn",
            // Web MVC mapping & parameter annotations
            "org.springframework.web.bind.annotation.RequestMapping",
            "org.springframework.web.bind.annotation.GetMapping",
            "org.springframework.web.bind.annotation.PostMapping",
            "org.springframework.web.bind.annotation.PutMapping",
            "org.springframework.web.bind.annotation.DeleteMapping",
            "org.springframework.web.bind.annotation.PatchMapping",
            "org.springframework.web.bind.annotation.RequestParam",
            "org.springframework.web.bind.annotation.PathVariable",
            "org.springframework.web.bind.annotation.RequestBody",
            "org.springframework.web.bind.annotation.RequestHeader",
            "org.springframework.web.bind.annotation.ResponseBody",
            "org.springframework.web.bind.annotation.ResponseStatus",
            "org.springframework.web.bind.annotation.ExceptionHandler",
            "org.springframework.web.bind.annotation.CrossOrigin",
            "org.springframework.web.bind.annotation.ModelAttribute",
            // Validation / AOP / nullness / JDK annotations
            "org.springframework.validation.annotation.Validated",
            "org.springframework.transaction.annotation.Transactional",
            "jakarta.transaction.Transactional",
            "javax.transaction.Transactional",
            "org.springframework.cache.annotation.Cacheable",
            "org.springframework.cache.annotation.CachePut",
            "org.springframework.cache.annotation.CacheEvict",
            "org.springframework.scheduling.annotation.Async",
            "org.springframework.security.access.prepost.PreAuthorize",
            "org.springframework.security.access.prepost.PostAuthorize",
            "org.springframework.security.access.annotation.Secured",
            "jakarta.annotation.security.RolesAllowed",
            "org.jspecify.annotations.NullMarked",
            "org.jspecify.annotations.NullUnmarked",
            "org.jspecify.annotations.Nullable",
            "org.jspecify.annotations.NonNull",
            "org.springframework.lang.Nullable",
            "org.springframework.lang.NonNull",
            "org.springframework.lang.NonNullApi",
            "org.springframework.lang.NonNullFields",
            "jakarta.annotation.Nullable",
            "jakarta.annotation.Nonnull",
            "javax.annotation.Nullable",
            "javax.annotation.Nonnull",
            "java.lang.Override",
            "java.lang.Deprecated",
            "java.lang.SuppressWarnings",
            "java.lang.FunctionalInterface",
            "java.lang.SafeVarargs");
    private static final Set<String> NON_DISCOVERY_COMPAT_SIMPLE_NAMES = indexSimpleNames(List.copyOf(NON_DISCOVERY_COMPAT_TYPES));

    public static boolean isKnownNonDiscoveryCompatAnnotation(RawObservation observation) {
        if (observation == null) return false;
        var name = WRITTEN_ANNOTATION.matcher(observation.spelling());
        if (!name.find()) return false;
        String written = name.group(1);
        return written.indexOf('.') >= 0
                ? NON_DISCOVERY_COMPAT_TYPES.contains(written)
                : NON_DISCOVERY_COMPAT_SIMPLE_NAMES.contains(written);
    }
    private static Optional<ConditionExpression.BuildPredicate> buildPredicate(String type) {
        return switch (type) {
            case "org.springframework.boot.autoconfigure.condition.ConditionalOnClass", "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass" -> Optional.of(ConditionExpression.BuildPredicate.CLASS_PRESENT);
            case "org.springframework.boot.autoconfigure.condition.ConditionalOnResource" -> Optional.of(ConditionExpression.BuildPredicate.RESOURCE_PRESENT);
            case "org.springframework.boot.autoconfigure.condition.ConditionalOnJava" -> Optional.of(ConditionExpression.BuildPredicate.JAVA_VERSION);
            default -> Optional.empty();
        };
    }
    private static String enumSimpleName(LiteralConditionAnnotation.Value value, String defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof LiteralConditionAnnotation.Enums enums && enums.names().size() == 1) {
            String raw = enums.names().getFirst();
            int dot = raw.lastIndexOf('.');
            return dot >= 0 ? raw.substring(dot + 1) : raw;
        }
        throw LiteralConditionAnnotation.unsupported();
    }
    private static final Set<String> TRUSTED_SPRING_GROUPS = Set.of(
            "org.springframework",
            "org.springframework.boot",
            "org.springframework.cloud",
            "org.springframework.ai",
            "org.springframework.security");

    static String exactAnnotationType(RawObservation observation, SpringFrameworkEvidence framework) {
        return exactAnnotationType(observation, framework, SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED);
    }

    public static String exactAnnotationType(
            RawObservation observation,
            SpringFrameworkEvidence framework,
            SpringFrameworkEvidence.ValidationMode validationMode) {
        String key = observation.stableReference();
        if (observation.resolvedTarget().isEmpty()) return null;
        EntityIdentity resolved = observation.resolvedTarget().orElseThrow();
        String knownType = CONDITION_CANONICAL_TO_TYPE.get(key);
        if (validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED) {
            boolean matchesTrustedArtifact = false;
            for (var artifact : framework.artifacts()) {
                if (TRUSTED_SPRING_GROUPS.contains(artifact.groupId())
                        && EntityIdentity.from(EntityOrigin.DEPENDENCY, artifact.entityScope(), EntityKind.TYPE, key)
                                .equals(resolved)) {
                    matchesTrustedArtifact = true;
                    break;
                }
            }
            if (!matchesTrustedArtifact) {
                return null;
            }
            if (knownType != null) {
                return knownType;
            }
            String parsedFqn = parseCanonicalTopLevelTypeFqn(key);
            if (parsedFqn != null && (parsedFqn.contains(".ConditionalOn") || parsedFqn.endsWith(".Conditional"))) {
                return parsedFqn;
            }
            return null;
        }
        if (knownType == null) return null;
        boolean isBoot = knownType.startsWith("org.springframework.boot.");
        String expectedGroup = isBoot ? "org.springframework.boot" : "org.springframework";
        String expectedArtifact = isBoot ? "spring-boot-autoconfigure" : "spring-context";
        for (var artifact : framework.artifacts()) {
            if (artifact.groupId().equals(expectedGroup)
                    && artifact.artifactId().equals(expectedArtifact)
                    && EntityIdentity.from(EntityOrigin.DEPENDENCY, artifact.entityScope(), EntityKind.TYPE, key).equals(resolved)) {
                return knownType;
            }
        }
        return null;
    }

    /** Numeric comparison operator supported for native Pseudo-Boolean SpEL threshold lowering. */
    public enum ComparisonOp { GE, GT, LE, LT, EQ, NE }

    /** Linear integer-weighted property term inside a SpEL threshold expression. */
    public record WeightedPropertyTerm(int coefficient, String propertyKey, Optional<Integer> defaultValue) {
        public WeightedPropertyTerm {
            if (coefficient == 0) {
                throw new IllegalArgumentException("PB term coefficient must be non-zero");
            }
            propertyKey = Objects.requireNonNull(propertyKey, "propertyKey").trim();
            if (propertyKey.isEmpty()) {
                throw new IllegalArgumentException("PB term propertyKey must not be blank");
            }
            defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
        }
    }

    /** Parsed linear numeric SpEL threshold {@code sum(c_i * prop_i) op threshold}. */
    public record SpelNumericThreshold(List<WeightedPropertyTerm> terms, ComparisonOp operator, int threshold) {
        public SpelNumericThreshold {
            terms = List.copyOf(Objects.requireNonNull(terms, "terms"));
            Objects.requireNonNull(operator, "operator");
        }
    }

    /** Inclusive integer domain bounds for binary-weighted radix Pseudo-Boolean lowering. */
    public record IntDomainBounds(int minInclusive, int maxInclusive) {
        public IntDomainBounds {
            if (minInclusive > maxInclusive) {
                throw new IllegalArgumentException(
                        "Invalid IntDomainBounds: min=" + minInclusive + " > max=" + maxInclusive);
            }
        }
    }

    /** Fail-closed outcome for binary-weighted PB SpEL threshold lowering (I3). */
    public record PbBinaryLoweringOutcome(
            Optional<PbLoweringSummary> summary,
            Optional<CapabilityGapRecord> capabilityGap) {
        public PbBinaryLoweringOutcome {
            Objects.requireNonNull(summary, "summary");
            Objects.requireNonNull(capabilityGap, "capabilityGap");
        }
    }

    /** Summary of native Pseudo-Boolean lowering size vs pairwise/DNF CNF baseline. */
    public record PbLoweringSummary(
            List<IncrementalCdclReasoner.PbConstraint> constraints,
            int auxiliaryVars,
            int pbLiteralCount,
            int baselineCnfLiteralCount,
            double literalReductionRatio) {
        public PbLoweringSummary {
            constraints = List.copyOf(Objects.requireNonNull(constraints, "constraints"));
        }
    }

    private static final Pattern SPEL_PROPERTY_ATOM = Pattern.compile(
            "^(?:T\\(Integer\\)\\.parseInt\\(\\s*['\"]\\s*)?\\$\\{([^}:]+)(?::([^}]+))?\\}(?:\\s*['\"]\\s*\\))?");
    private static final Pattern SPEL_DURATION_CALL = Pattern.compile(
            "^T\\((?:java\\.time\\.)?Duration\\)\\.parse\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)");
    private static final Pattern SIMPLE_DURATION_LITERAL = Pattern.compile(
            "^([+-]?\\d+)(ns|us|ms|s|m|h|d)$", Pattern.CASE_INSENSITIVE);

    /**
     * Parses passive linear integer/duration SpEL numeric thresholds — supporting parenthesized
     * expressions {@code (a + b) * 2}, zero coefficients {@code 0 * a}, Spring Boot {@code Duration}
     * literals ({@code 500ms}, {@code 30s}, {@code 1d}, {@code PT30S}), and two-sided linear property
     * inequalities ({@code #{${pool.max:10} >= 2 * ${pool.min:4} + 2}}).
     */
    public static Optional<SpelNumericThreshold> parseSpelNumericThreshold(String expression) {
        if (expression == null) {
            return Optional.empty();
        }
        String s = unwrapSpelWrapper(expression.trim());
        ComparisonSplit split = splitTopLevelComparison(s);
        if (split == null) {
            return Optional.empty();
        }
        var lhsParser = new LinearSpelExprParser(split.lhs());
        LinearExpr lhs = lhsParser.parseFull();
        if (lhs == null) {
            return Optional.empty();
        }
        var rhsParser = new LinearSpelExprParser(split.rhs());
        LinearExpr rhs = rhsParser.parseFull();
        if (rhs == null) {
            return Optional.empty();
        }

        var coeffs = new LinkedHashMap<String, Long>();
        var defaults = new LinkedHashMap<String, Optional<Long>>();
        lhs.coeffs.forEach((k, v) -> coeffs.merge(k, v, Long::sum));
        rhs.coeffs.forEach((k, v) -> coeffs.merge(k, -v, Long::sum));
        lhs.defaults.forEach(defaults::putIfAbsent);
        rhs.defaults.forEach((k, v) -> {
            if (!defaults.containsKey(k) || (defaults.get(k).isEmpty() && v.isPresent())) {
                defaults.put(k, v);
            }
        });

        long rhsConstLong;
        try {
            rhsConstLong = Math.subtractExact(rhs.constant, lhs.constant);
        } catch (ArithmeticException overflow) {
            return Optional.empty();
        }

        // If any Duration exceeded int ms range, normalize all duration-derived values to exact seconds
        boolean anyDuration = lhs.containsDuration || rhs.containsDuration;
        if (anyDuration && (rhsConstLong < Integer.MIN_VALUE || rhsConstLong > Integer.MAX_VALUE
                || defaults.values().stream().anyMatch(d -> d.isPresent()
                        && (d.get() < Integer.MIN_VALUE || d.get() > Integer.MAX_VALUE)))) {
            if (rhsConstLong % 1000L == 0L && defaults.values().stream()
                    .allMatch(d -> d.isEmpty() || d.get() % 1000L == 0L)) {
                rhsConstLong /= 1000L;
                for (var entry : defaults.entrySet()) {
                    entry.setValue(entry.getValue().map(v -> v / 1000L));
                }
            }
        }

        if (rhsConstLong < Integer.MIN_VALUE || rhsConstLong > Integer.MAX_VALUE) {
            return Optional.empty();
        }
        var terms = new ArrayList<WeightedPropertyTerm>();
        for (var entry : coeffs.entrySet()) {
            long c = entry.getValue();
            if (c == 0L) {
                continue;
            }
            if (c < Integer.MIN_VALUE / 4 || c > Integer.MAX_VALUE / 4) {
                return Optional.empty();
            }
            Optional<Long> defLong = defaults.getOrDefault(entry.getKey(), Optional.empty());
            if (defLong.isPresent() && (defLong.get() < Integer.MIN_VALUE || defLong.get() > Integer.MAX_VALUE)) {
                return Optional.empty();
            }
            terms.add(new WeightedPropertyTerm(
                    (int) c, entry.getKey(), defLong.map(Long::intValue)));
        }
        return Optional.of(new SpelNumericThreshold(terms, split.op(), (int) rhsConstLong));
    }

    private static final class LinearExpr {
        final Map<String, Long> coeffs = new LinkedHashMap<>();
        final Map<String, Optional<Long>> defaults = new LinkedHashMap<>();
        long constant;
        boolean containsDuration;

        static LinearExpr constant(long value, boolean duration) {
            var e = new LinearExpr();
            e.constant = value;
            e.containsDuration = duration;
            return e;
        }

        LinearExpr negate() {
            var out = new LinearExpr();
            out.constant = Math.negateExact(constant);
            out.containsDuration = containsDuration;
            coeffs.forEach((k, v) -> out.coeffs.put(k, Math.negateExact(v)));
            out.defaults.putAll(defaults);
            return out;
        }

        LinearExpr add(LinearExpr other, int sign) {
            var out = new LinearExpr();
            out.constant = sign > 0 ? Math.addExact(constant, other.constant) : Math.subtractExact(constant, other.constant);
            out.containsDuration = containsDuration || other.containsDuration;
            coeffs.forEach((k, v) -> out.coeffs.put(k, v));
            other.coeffs.forEach((k, v) -> {
                long delta = sign > 0 ? v : Math.negateExact(v);
                out.coeffs.merge(k, delta, Math::addExact);
            });
            out.defaults.putAll(defaults);
            other.defaults.forEach((k, v) -> {
                if (!out.defaults.containsKey(k) || (out.defaults.get(k).isEmpty() && v.isPresent())) {
                    out.defaults.put(k, v);
                }
            });
            return out;
        }

        LinearExpr scale(long factor) {
            if (factor == 0L) {
                return LinearExpr.constant(0L, containsDuration);
            }
            var out = new LinearExpr();
            out.constant = Math.multiplyExact(constant, factor);
            out.containsDuration = containsDuration;
            coeffs.forEach((k, v) -> out.coeffs.put(k, Math.multiplyExact(v, factor)));
            out.defaults.putAll(defaults);
            return out;
        }
    }

    private static final class LinearSpelExprParser {
        private final String src;
        private int pos;
        private int depth;

        LinearSpelExprParser(String src) {
            this.src = src;
        }

        LinearExpr parseFull() {
            try {
                LinearExpr e = parseAddSub();
                skipWs();
                return (e != null && pos == src.length()) ? e : null;
            } catch (ArithmeticException overflow) {
                return null;
            }
        }

        private void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private LinearExpr parseAddSub() {
            LinearExpr left = parseMul();
            if (left == null) return null;
            while (true) {
                skipWs();
                if (pos >= src.length()) break;
                char c = src.charAt(pos);
                if (c != '+' && c != '-') break;
                pos++;
                LinearExpr right = parseMul();
                if (right == null) return null;
                left = left.add(right, c == '+' ? 1 : -1);
            }
            return left;
        }

        private LinearExpr parseMul() {
            LinearExpr left = parseUnary();
            if (left == null) return null;
            while (true) {
                skipWs();
                if (pos >= src.length() || src.charAt(pos) != '*') break;
                pos++;
                LinearExpr right = parseUnary();
                if (right == null) return null;
                if (left.coeffs.isEmpty()) {
                    left = right.scale(left.constant);
                } else if (right.coeffs.isEmpty()) {
                    left = left.scale(right.constant);
                } else {
                    return null; // Non-linear var * var
                }
            }
            return left;
        }

        private LinearExpr parseUnary() {
            skipWs();
            if (pos >= src.length()) return null;
            char c = src.charAt(pos);
            if (c == '+') {
                pos++;
                return parseUnary();
            }
            if (c == '-') {
                pos++;
                LinearExpr inner = parseUnary();
                return inner == null ? null : inner.negate();
            }
            if (c == '(') {
                if (++depth > 32) return null;
                pos++;
                LinearExpr inner = parseAddSub();
                skipWs();
                if (inner == null || pos >= src.length() || src.charAt(pos) != ')') return null;
                pos++;
                depth--;
                return inner;
            }
            return parseAtom();
        }

        private LinearExpr parseAtom() {
            skipWs();
            if (pos >= src.length()) return null;
            String rem = src.substring(pos);

            Matcher propM = SPEL_PROPERTY_ATOM.matcher(rem);
            if (propM.find()) {
                String key = propM.group(1).trim();
                if (key.isEmpty() || key.contains("${")) return null;
                Optional<Long> defVal = Optional.empty();
                boolean dur = false;
                if (propM.group(2) != null) {
                    String rawDef = propM.group(2).trim();
                    Optional<Long> intDef = parsePlainLong(rawDef);
                    if (intDef.isPresent()) {
                        defVal = intDef;
                    } else {
                        Optional<Long> durDef = parseDurationMillis(rawDef);
                        if (durDef.isEmpty()) return null;
                        defVal = durDef;
                        dur = true;
                    }
                }
                pos += propM.end();
                var out = new LinearExpr();
                out.coeffs.put(key, 1L);
                out.defaults.put(key, defVal);
                out.containsDuration = dur;
                return out;
            }

            Matcher durCallM = SPEL_DURATION_CALL.matcher(rem);
            if (durCallM.find()) {
                Optional<Long> millis = parseDurationMillis(durCallM.group(1).trim());
                if (millis.isEmpty()) return null;
                pos += durCallM.end();
                return LinearExpr.constant(millis.orElseThrow(), true);
            }

            char c = src.charAt(pos);
            if (c == '\'' || c == '"') {
                int endQ = src.indexOf(c, pos + 1);
                if (endQ <= pos) return null;
                String lit = src.substring(pos + 1, endQ).trim();
                Optional<Long> millis = parseDurationMillis(lit);
                if (millis.isEmpty()) return null;
                pos = endQ + 1;
                return LinearExpr.constant(millis.orElseThrow(), true);
            }

            if (Character.isDigit(c) || c == 'P' || c == 'p') {
                int start = pos;
                while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '.')) {
                    pos++;
                }
                String tok = src.substring(start, pos);
                Optional<Long> plain = parsePlainLong(tok);
                if (plain.isPresent()) {
                    return LinearExpr.constant(plain.orElseThrow(), false);
                }
                Optional<Long> dur = parseDurationMillis(tok);
                if (dur.isPresent()) {
                    return LinearExpr.constant(dur.orElseThrow(), true);
                }
                return null;
            }
            return null;
        }
    }

    private static Optional<Long> parsePlainLong(String s) {
        if (s == null || s.isEmpty()) return Optional.empty();
        try {
            return Optional.of(Long.parseLong(s));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private static Optional<Long> parseDurationMillis(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String s = raw.trim();
        Matcher m = SIMPLE_DURATION_LITERAL.matcher(s);
        if (m.matches()) {
            try {
                long amount = Long.parseLong(m.group(1));
                String unit = m.group(2).toLowerCase(Locale.ROOT);
                long millis = switch (unit) {
                    case "ns" -> amount / 1_000_000L;
                    case "us" -> amount / 1_000L;
                    case "ms" -> amount;
                    case "s" -> Math.multiplyExact(amount, 1_000L);
                    case "m" -> Math.multiplyExact(amount, 60_000L);
                    case "h" -> Math.multiplyExact(amount, 3_600_000L);
                    case "d" -> Math.multiplyExact(amount, 86_400_000L);
                    default -> throw new IllegalArgumentException(unit);
                };
                return Optional.of(millis);
            } catch (RuntimeException ignored) {
                return Optional.empty();
            }
        }
        if (s.startsWith("P") || s.startsWith("p") || s.startsWith("-P") || s.startsWith("+P")) {
            try {
                return Optional.of(Duration.parse(s.toUpperCase(Locale.ROOT)).toMillis());
            } catch (RuntimeException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private record ComparisonSplit(String lhs, ComparisonOp op, String rhs) {}

    private static String unwrapSpelWrapper(String s) {
        if (s.startsWith("#{") && s.endsWith("}")) {
            s = s.substring(2, s.length() - 1).trim();
        }
        while (s.startsWith("(") && s.endsWith(")")) {
            int depth = 0;
            boolean wrapsWhole = true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') depth--;
                if (depth == 0 && i < s.length() - 1) {
                    wrapsWhole = false;
                    break;
                }
            }
            if (!wrapsWhole || depth != 0) {
                break;
            }
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static ComparisonSplit splitTopLevelComparison(String s) {
        int braceDepth = 0;
        int parenDepth = 0;
        char quote = 0;
        int opStart = -1;
        int opLen = 0;
        ComparisonOp op = null;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == '{') {
                braceDepth++;
                i++;
                continue;
            }
            if (braceDepth > 0) {
                if (c == '{') braceDepth++;
                else if (c == '}') braceDepth--;
                continue;
            }
            if (c == '(') parenDepth++;
            else if (c == ')') parenDepth--;
            else if (parenDepth == 0) {
                ComparisonOp candidate = null;
                int len = 0;
                if (s.startsWith(">=", i)) { candidate = ComparisonOp.GE; len = 2; }
                else if (s.startsWith("<=", i)) { candidate = ComparisonOp.LE; len = 2; }
                else if (s.startsWith("==", i)) { candidate = ComparisonOp.EQ; len = 2; }
                else if (s.startsWith("!=", i)) { candidate = ComparisonOp.NE; len = 2; }
                else if (c == '>') { candidate = ComparisonOp.GT; len = 1; }
                else if (c == '<') { candidate = ComparisonOp.LT; len = 1; }
                if (candidate != null) {
                    if (op != null) {
                        return null; // Chained comparisons are not single linear threshold inequalities
                    }
                    op = candidate;
                    opStart = i;
                    opLen = len;
                    i += len - 1;
                }
            }
        }
        if (op == null || opStart <= 0 || opStart + opLen >= s.length()) {
            return null;
        }
        return new ComparisonSplit(
                s.substring(0, opStart).trim(),
                op,
                s.substring(opStart + opLen).trim());
    }

    /**
     * Lowers {@code @ConditionalOnSingleCandidate} directly into linear Pseudo-Boolean constraints:
     * {@code resultLit <=> (sum(candidateLits) == 1) || (sum(primaryCandidateLits) == 1)}.
     *
     * <p>When {@code resultLit == 0} (unreified assertion mode), emits native {@code Exactly1}
     * PB constraints directly without auxiliary reification overhead.
     */
    public static PbLoweringSummary lowerSingleCandidateToPb(
            int[] candidateLits,
            boolean[] primaryFlags,
            int resultLit,
            IncrementalCdclReasoner.Session session) {
        Objects.requireNonNull(candidateLits, "candidateLits");
        Objects.requireNonNull(primaryFlags, "primaryFlags");
        if (candidateLits.length != primaryFlags.length) {
            throw new IllegalArgumentException("candidateLits/primaryFlags length mismatch");
        }
        int n = candidateLits.length;
        int primaryCount = 0;
        for (boolean pf : primaryFlags) {
            if (pf) primaryCount++;
        }
        int[] primaryLits = new int[primaryCount];
        int pi = 0;
        for (int i = 0; i < n; i++) {
            if (primaryFlags[i]) {
                primaryLits[pi++] = candidateLits[i];
            }
        }

        var constraints = new ArrayList<IncrementalCdclReasoner.PbConstraint>();
        int[] auxCounter = new int[] { 0 };

        if (resultLit == 0) {
            // Direct assertion mode (e.g., condition must hold)
            if (n == 0) {
                constraints.add(new IncrementalCdclReasoner.PbConstraint(new int[0], new int[0], 1));
            } else if (n == 1) {
                constraints.add(IncrementalCdclReasoner.PbConstraint.clause(candidateLits[0]));
            } else if (primaryCount == 0) {
                constraints.addAll(IncrementalCdclReasoner.PbConstraint.exactly1(candidateLits));
            } else {
                Objects.requireNonNull(session, "session required for multi-candidate primary PB lowering");
                int eqAll = reifyExactly1(candidateLits, session, constraints, auxCounter);
                int eqPrim = primaryCount == 1
                        ? primaryLits[0]
                        : reifyExactly1(primaryLits, session, constraints, auxCounter);
                constraints.add(IncrementalCdclReasoner.PbConstraint.clause(eqAll, eqPrim));
            }
        } else {
            if (n == 0) {
                constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-resultLit));
            } else if (n == 1) {
                constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-resultLit, candidateLits[0]));
                constraints.add(IncrementalCdclReasoner.PbConstraint.clause(resultLit, -candidateLits[0]));
            } else {
                Objects.requireNonNull(session, "session required for reified single-candidate PB lowering");
                if (primaryCount == 0) {
                    reifyExactly1Into(candidateLits, resultLit, session, constraints, auxCounter);
                } else {
                    int eqAll = reifyExactly1(candidateLits, session, constraints, auxCounter);
                    int eqPrim = primaryCount == 1
                            ? primaryLits[0]
                            : reifyExactly1(primaryLits, session, constraints, auxCounter);
                    constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-resultLit, eqAll, eqPrim));
                    constraints.add(IncrementalCdclReasoner.PbConstraint.clause(resultLit, -eqAll));
                    constraints.add(IncrementalCdclReasoner.PbConstraint.clause(resultLit, -eqPrim));
                }
            }
        }

        if (session != null) {
            for (var pb : constraints) {
                session.addPbConstraint(pb);
            }
        }
        int pbLits = constraints.stream().mapToInt(IncrementalCdclReasoner.PbConstraint::literalCount).sum();
        int baselineLits = estimateLegacySingleCandidateCnfLiterals(n, primaryCount, resultLit != 0);
        double reduction = baselineLits <= 0 ? 0.0 : 1.0 - ((double) pbLits / baselineLits);
        return new PbLoweringSummary(constraints, auxCounter[0], pbLits, baselineLits, reduction);
    }

    /**
     * Lowers a parsed linear SpEL numeric threshold {@code sum(c_i * prop_i) op threshold}
     * over one-hot finite property value literals directly into weighted Pseudo-Boolean constraints.
     *
     * <p>When {@code resultLit == 0}, asserts the threshold directly; otherwise reifies
     * {@code resultLit <=> (sum(c_i * prop_i) op threshold)} while preserving exact {@code #SAT}
     * bijection over all auxiliary variables.
     */
    public static PbLoweringSummary lowerSpelNumericThresholdToPb(
            SpelNumericThreshold spec,
            Map<String, Map<Integer, Integer>> propertyValueLits,
            int resultLit,
            IncrementalCdclReasoner.Session session) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(propertyValueLits, "propertyValueLits");

        // Build linear weighted sum sum_k (w_k * lit_k) over one-hot finite domain choice literals
        var litList = new ArrayList<Integer>();
        var weightList = new ArrayList<Integer>();
        long minSum = 0L;
        long maxSum = 0L;
        for (var term : spec.terms()) {
            Map<Integer, Integer> dom = propertyValueLits.get(term.propertyKey());
            if (dom == null || dom.isEmpty()) {
                throw new IllegalArgumentException("Missing numeric domain literals for property " + term.propertyKey());
            }
            long termMin = Long.MAX_VALUE;
            long termMax = Long.MIN_VALUE;
            for (var entry : new TreeMap<>(dom).entrySet()) {
                int val = entry.getKey();
                int lit = entry.getValue();
                long wLong = (long) term.coefficient() * val;
                if (wLong < Integer.MIN_VALUE / 4 || wLong > Integer.MAX_VALUE / 4) {
                    throw new ArithmeticException("SpEL PB weight out of safe int range: " + wLong);
                }
                int w = (int) wLong;
                termMin = Math.min(termMin, w);
                termMax = Math.max(termMax, w);
                if (w != 0) {
                    litList.add(lit);
                    weightList.add(w);
                }
            }
            minSum += termMin;
            maxSum += termMax;
        }
        int[] lits = litList.stream().mapToInt(Integer::intValue).toArray();
        int[] weights = weightList.stream().mapToInt(Integer::intValue).toArray();

        var constraints = new ArrayList<IncrementalCdclReasoner.PbConstraint>();
        int[] auxCounter = new int[] { 0 };
        emitOperatorConstraints(
                spec.operator(), lits, weights, spec.threshold(),
                minSum, maxSum, resultLit, session, constraints, auxCounter);

        if (session != null) {
            for (var pb : constraints) {
                session.addPbConstraint(pb);
            }
        }
        int pbLits = constraints.stream().mapToInt(IncrementalCdclReasoner.PbConstraint::literalCount).sum();
        // Baseline: Cartesian table enumeration over all term domain combinations
        long cartesianCells = 1L;
        for (var term : spec.terms()) {
            cartesianCells = Math.min(100_000L, cartesianCells * propertyValueLits.get(term.propertyKey()).size());
        }
        int baselineLits = (int) Math.min(Integer.MAX_VALUE, cartesianCells * Math.max(2, spec.terms().size() + 1));
        double reduction = baselineLits <= 0 ? 0.0 : 1.0 - ((double) pbLits / baselineLits);
        return new PbLoweringSummary(constraints, auxCounter[0], pbLits, baselineLits, reduction);
    }

    /**
     * Fail-closed wrapper around {@link #lowerSpelNumericThresholdBinaryWeightedToPb} returning
     * a typed {@link CapabilityGapRecord} ({@value #GAP_SPEL_NUMERIC_RANGE_EXCEEDED}) instead of
     * throwing {@link ArithmeticException} when spans or weights exceed safe 30-bit PB bounds (I3).
     */
    public static PbBinaryLoweringOutcome tryLowerSpelNumericThresholdBinaryWeightedToPb(
            SpelNumericThreshold spec,
            Map<String, IntDomainBounds> propertyBounds,
            Map<String, int[]> propertyBitLits,
            int resultLit,
            IncrementalCdclReasoner.Session session,
            SnapshotIdentity snapshot,
            ContentDigest inputIdentity,
            String targetId) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(propertyBounds, "propertyBounds");
        Objects.requireNonNull(propertyBitLits, "propertyBitLits");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(inputIdentity, "inputIdentity");
        try {
            var summary = lowerSpelNumericThresholdBinaryWeightedToPb(
                    spec, propertyBounds, propertyBitLits, resultLit, session);
            return new PbBinaryLoweringOutcome(Optional.of(summary), Optional.empty());
        } catch (ArithmeticException exceeded) {
            return new PbBinaryLoweringOutcome(
                    Optional.empty(),
                    Optional.of(spelNumericRangeGap(snapshot, inputIdentity, targetId, exceeded.getMessage())));
        }
    }

    /**
     * Lowers a parsed linear SpEL inequality {@code sum(c_i * prop_i) op threshold} over
     * binary-weighted radix bit vectors ({@code prop_i = min_i + sum_j 2^j * bit_{i,j}}) directly
     * into logarithmic-size Pseudo-Boolean constraints (Sundermann IEEE TSE '26 Table VIII).
     * Supports up to 30-bit unsigned spans (including {@code 86_400_000 ms} durations) with
     * GCD coefficient reduction.
     */
    public static PbLoweringSummary lowerSpelNumericThresholdBinaryWeightedToPb(
            SpelNumericThreshold spec,
            Map<String, IntDomainBounds> propertyBounds,
            Map<String, int[]> propertyBitLits,
            int resultLit,
            IncrementalCdclReasoner.Session session) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(propertyBounds, "propertyBounds");
        Objects.requireNonNull(propertyBitLits, "propertyBitLits");

        // GCD normalization across term coefficients reduces weight bit-width cleanly
        long gcd = 0L;
        for (var t : spec.terms()) {
            gcd = gcdLong(gcd, Math.abs((long) t.coefficient()));
        }
        int thresholdVal = spec.threshold();
        List<WeightedPropertyTerm> normTerms = spec.terms();
        ComparisonOp op = spec.operator();
        if (gcd > 1L) {
            var scaled = new ArrayList<WeightedPropertyTerm>(normTerms.size());
            for (var t : normTerms) {
                scaled.add(new WeightedPropertyTerm((int) (t.coefficient() / gcd), t.propertyKey(), t.defaultValue()));
            }
            normTerms = scaled;
            long thrLong = thresholdVal;
            if (op == ComparisonOp.EQ || op == ComparisonOp.NE) {
                if (thrLong % gcd != 0L) {
                    // Impossible equality / tautological inequality modulo gcd
                    var constraints = new ArrayList<IncrementalCdclReasoner.PbConstraint>();
                    emitLinearGe(new int[0], new int[0], op == ComparisonOp.EQ ? 1L : 0L,
                            0L, 0L, resultLit, constraints);
                    if (session != null) {
                        for (var pb : constraints) session.addPbConstraint(pb);
                    }
                    int pbLits = constraints.stream().mapToInt(IncrementalCdclReasoner.PbConstraint::literalCount).sum();
                    return new PbLoweringSummary(constraints, 0, pbLits, Math.max(1, pbLits), 0.0);
                }
                thresholdVal = (int) (thrLong / gcd);
            } else if (op == ComparisonOp.GE || op == ComparisonOp.LT) {
                thresholdVal = Math.toIntExact(Math.ceilDiv(thrLong, gcd));
            } else {
                thresholdVal = Math.toIntExact(Math.floorDiv(thrLong, gcd));
            }
        }

        var constraints = new ArrayList<IncrementalCdclReasoner.PbConstraint>();
        var litList = new ArrayList<Integer>();
        var weightList = new ArrayList<Integer>();
        var upperBoundEmitted = new HashSet<String>();
        BigInteger baseOffset = BigInteger.ZERO;
        long minSum = 0L;
        long maxSum = 0L;
        long cartesianCells = 1L;

        for (var term : normTerms) {
            IntDomainBounds bounds = propertyBounds.get(term.propertyKey());
            int[] bits = propertyBitLits.get(term.propertyKey());
            if (bounds == null || bits == null) {
                throw new IllegalArgumentException("Missing binary bounds/bits for property " + term.propertyKey());
            }
            long span = (long) bounds.maxInclusive() - bounds.minInclusive();
            int requiredBits = span == 0L ? 0 : (64 - Long.numberOfLeadingZeros(span));
            if (requiredBits > 29) {
                throw new ArithmeticException("Property span exceeds 29-bit PB radix limit: " + span);
            }
            if (bits.length < requiredBits) {
                throw new IllegalArgumentException(
                        "Insufficient bit literals for " + term.propertyKey() + ": need " + requiredBits + ", got " + bits.length);
            }
            cartesianCells = Math.min(1_000_000L, cartesianCells * (span + 1L));

            if (span > 0L && upperBoundEmitted.add(term.propertyKey())) {
                long maxRepresentable = (1L << requiredBits) - 1L;
                if (maxRepresentable > span) {
                    // Enforce sum(2^j * bit_j) <= span <=> sum(2^j * (-bit_j)) >= maxRepresentable - span
                    int[] ubLits = new int[requiredBits];
                    int[] ubWeights = new int[requiredBits];
                    for (int j = 0; j < requiredBits; j++) {
                        ubLits[j] = -bits[j];
                        ubWeights[j] = 1 << j;
                    }
                    constraints.add(new IncrementalCdclReasoner.PbConstraint(
                            ubLits, ubWeights, Math.toIntExact(maxRepresentable - span)));
                }
            }

            baseOffset = baseOffset.add(
                    BigInteger.valueOf(term.coefficient()).multiply(BigInteger.valueOf(bounds.minInclusive())));
            for (int j = 0; j < requiredBits; j++) {
                long wLong = (long) term.coefficient() * (1L << j);
                if (wLong < Integer.MIN_VALUE / 4 || wLong > Integer.MAX_VALUE / 4) {
                    throw new ArithmeticException("Binary-weighted PB term out of safe int range: " + wLong);
                }
                int w = (int) wLong;
                litList.add(bits[j]);
                weightList.add(w);
                if (w > 0) maxSum += w;
                else minSum += w;
            }
        }

        int[] lits = litList.stream().mapToInt(Integer::intValue).toArray();
        int[] weights = weightList.stream().mapToInt(Integer::intValue).toArray();
        BigInteger adjustedThresholdBig = BigInteger.valueOf(thresholdVal).subtract(baseOffset);
        long adjustedThreshold = adjustedThresholdBig.longValueExact();
        if (adjustedThreshold < Integer.MIN_VALUE / 2 || adjustedThreshold > Integer.MAX_VALUE / 2) {
            // Check if tautology / contradiction before rejecting as overflow
            if (minSum < adjustedThreshold && maxSum >= adjustedThreshold) {
                throw new ArithmeticException("Adjusted binary PB threshold out of safe int range: " + adjustedThreshold);
            }
        }
        int[] auxCounter = new int[] { 0 };
        emitOperatorConstraints(
                op, lits, weights, adjustedThreshold,
                minSum, maxSum, resultLit, session, constraints, auxCounter);

        if (session != null) {
            for (var pb : constraints) {
                session.addPbConstraint(pb);
            }
        }
        int pbLits = constraints.stream().mapToInt(IncrementalCdclReasoner.PbConstraint::literalCount).sum();
        int baselineLits = (int) Math.min(Integer.MAX_VALUE, cartesianCells * Math.max(2, normTerms.size() + 1));
        double reduction = baselineLits <= 0 ? 0.0 : 1.0 - ((double) pbLits / baselineLits);
        return new PbLoweringSummary(constraints, auxCounter[0], pbLits, baselineLits, reduction);
    }

    private static long gcdLong(long a, long b) {
        while (b != 0L) {
            long t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    private static void emitOperatorConstraints(
            ComparisonOp op,
            int[] lits,
            int[] weights,
            long threshold,
            long minSum,
            long maxSum,
            int resultLit,
            IncrementalCdclReasoner.Session session,
            List<IncrementalCdclReasoner.PbConstraint> constraints,
            int[] auxCounter) {
        switch (op) {
            case GE -> emitLinearGe(lits, weights, threshold, minSum, maxSum, resultLit, constraints);
            case GT -> emitLinearGe(lits, weights, threshold + 1L, minSum, maxSum, resultLit, constraints);
            case LE -> emitLinearGe(lits, negateWeights(weights), -threshold,
                    -maxSum, -minSum, resultLit, constraints);
            case LT -> emitLinearGe(lits, negateWeights(weights), -(threshold - 1L),
                    -maxSum, -minSum, resultLit, constraints);
            case EQ, NE -> {
                boolean isNe = op == ComparisonOp.NE;
                if (resultLit == 0 && !isNe) {
                    emitLinearGe(lits, weights, threshold, minSum, maxSum, 0, constraints);
                    emitLinearGe(lits, negateWeights(weights), -threshold,
                            -maxSum, -minSum, 0, constraints);
                } else {
                    Objects.requireNonNull(session, "session required for EQ/NE SpEL PB lowering");
                    int geLit = session.newAuxiliaryVar();
                    int leLit = session.newAuxiliaryVar();
                    auxCounter[0] += 2;
                    emitLinearGe(lits, weights, threshold, minSum, maxSum, geLit, constraints);
                    emitLinearGe(lits, negateWeights(weights), -threshold,
                            -maxSum, -minSum, leLit, constraints);
                    int eqTarget = resultLit == 0 ? 0 : (isNe ? -resultLit : resultLit);
                    if (eqTarget == 0) {
                        constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-geLit, -leLit));
                    } else {
                        constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-eqTarget, geLit));
                        constraints.add(IncrementalCdclReasoner.PbConstraint.clause(-eqTarget, leLit));
                        constraints.add(IncrementalCdclReasoner.PbConstraint.clause(eqTarget, -geLit, -leLit));
                    }
                }
            }
        }
    }

    private static int[] negateWeights(int[] weights) {
        int[] neg = new int[weights.length];
        for (int i = 0; i < weights.length; i++) {
            neg[i] = Math.negateExact(weights[i]);
        }
        return neg;
    }

    private static void emitLinearGe(
            int[] lits,
            int[] weights,
            long rhs,
            long minSum,
            long maxSum,
            int resultLit,
            List<IncrementalCdclReasoner.PbConstraint> out) {
        if (minSum >= rhs) {
            if (resultLit != 0) {
                out.add(IncrementalCdclReasoner.PbConstraint.clause(resultLit));
            }
            return;
        }
        if (maxSum < rhs) {
            if (resultLit == 0) {
                out.add(new IncrementalCdclReasoner.PbConstraint(new int[0], new int[0], 1));
            } else {
                out.add(IncrementalCdclReasoner.PbConstraint.clause(-resultLit));
            }
            return;
        }
        int rhsInt = Math.toIntExact(rhs);
        if (resultLit == 0) {
            out.add(new IncrementalCdclReasoner.PbConstraint(lits, weights, rhsInt));
            return;
        }
        // Forward: resultLit => sum(w_i * l_i) >= rhs  <=>  BigM1 * (-resultLit) + sum(w_i * l_i) >= rhs
        int bigM1 = Math.toIntExact(Math.max(1L, rhs - minSum));
        int[] fwdLits = new int[lits.length + 1];
        int[] fwdWeights = new int[weights.length + 1];
        fwdLits[0] = -resultLit;
        fwdWeights[0] = bigM1;
        System.arraycopy(lits, 0, fwdLits, 1, lits.length);
        System.arraycopy(weights, 0, fwdWeights, 1, weights.length);
        out.add(new IncrementalCdclReasoner.PbConstraint(fwdLits, fwdWeights, rhsInt));

        // Backward: (!resultLit) => sum(w_i * l_i) <= rhs - 1
        // <=> BigM2 * resultLit + sum((-w_i) * l_i) >= -(rhs - 1)
        int negRhs = Math.toIntExact(Math.negateExact(rhs - 1L));
        int bigM2 = Math.toIntExact(Math.max(1L, maxSum - (rhs - 1L)));
        int[] bwdLits = new int[lits.length + 1];
        int[] bwdWeights = new int[weights.length + 1];
        bwdLits[0] = resultLit;
        bwdWeights[0] = bigM2;
        for (int i = 0; i < lits.length; i++) {
            bwdLits[i + 1] = lits[i];
            bwdWeights[i + 1] = Math.negateExact(weights[i]);
        }
        out.add(new IncrementalCdclReasoner.PbConstraint(bwdLits, bwdWeights, negRhs));
    }

    private static int reifyExactly1(
            int[] lits,
            IncrementalCdclReasoner.Session session,
            List<IncrementalCdclReasoner.PbConstraint> out,
            int[] auxCounter) {
        int eq = session.newAuxiliaryVar();
        auxCounter[0]++;
        reifyExactly1Into(lits, eq, session, out, auxCounter);
        return eq;
    }

    private static void reifyExactly1Into(
            int[] lits,
            int targetLit,
            IncrementalCdclReasoner.Session session,
            List<IncrementalCdclReasoner.PbConstraint> out,
            int[] auxCounter) {
        int n = lits.length;
        int ge1 = session.newAuxiliaryVar();
        int le1 = session.newAuxiliaryVar();
        auxCounter[0] += 2;

        // ge1 => sum(lits) >= 1  <=>  (-ge1) + sum(lits) >= 1
        int[] geFwdLits = new int[n + 1];
        int[] geFwdW = new int[n + 1];
        geFwdLits[0] = -ge1;
        geFwdW[0] = 1;
        for (int i = 0; i < n; i++) {
            geFwdLits[i + 1] = lits[i];
            geFwdW[i + 1] = 1;
        }
        out.add(new IncrementalCdclReasoner.PbConstraint(geFwdLits, geFwdW, 1));

        // (!ge1) => sum(-lits) >= n  <=>  n * ge1 + sum(-lits) >= n
        int[] geBwdLits = new int[n + 1];
        int[] geBwdW = new int[n + 1];
        geBwdLits[0] = ge1;
        geBwdW[0] = n;
        for (int i = 0; i < n; i++) {
            geBwdLits[i + 1] = -lits[i];
            geBwdW[i + 1] = 1;
        }
        out.add(new IncrementalCdclReasoner.PbConstraint(geBwdLits, geBwdW, n));

        // le1 => sum(-lits) >= n - 1  <=>  (n - 1) * (-le1) + sum(-lits) >= n - 1
        int[] leFwdLits = new int[n + 1];
        int[] leFwdW = new int[n + 1];
        leFwdLits[0] = -le1;
        leFwdW[0] = n - 1;
        for (int i = 0; i < n; i++) {
            leFwdLits[i + 1] = -lits[i];
            leFwdW[i + 1] = 1;
        }
        out.add(new IncrementalCdclReasoner.PbConstraint(leFwdLits, leFwdW, n - 1));

        // (!le1) => sum(lits) >= 2  <=>  2 * le1 + sum(lits) >= 2
        int[] leBwdLits = new int[n + 1];
        int[] leBwdW = new int[n + 1];
        leBwdLits[0] = le1;
        leBwdW[0] = 2;
        for (int i = 0; i < n; i++) {
            leBwdLits[i + 1] = lits[i];
            leBwdW[i + 1] = 1;
        }
        out.add(new IncrementalCdclReasoner.PbConstraint(leBwdLits, leBwdW, 2));

        // targetLit <=> ge1 & le1
        out.add(IncrementalCdclReasoner.PbConstraint.clause(-targetLit, ge1));
        out.add(IncrementalCdclReasoner.PbConstraint.clause(-targetLit, le1));
        out.add(IncrementalCdclReasoner.PbConstraint.clause(targetLit, -ge1, -le1));
    }

    /** Estimates legacy Tseitin-CNF literal count for pairwise/DNF @ConditionalOnSingleCandidate encoding. */
    public static int estimateLegacySingleCandidateCnfLiterals(int candidateCount, int primaryCount, boolean reified) {
        if (candidateCount <= 1) {
            return Math.max(1, candidateCount * 2);
        }
        if (!reified && primaryCount == 0) {
            // 1 AtLeast1 clause (n lits) + C(n,2) pairwise clauses (n*(n-1) lits) = n^2 lits
            return candidateCount * candidateCount;
        }
        // DNF: n conjunctions of size n (each Tseitin AND gate = 3n + 1 lits) + primary conjunctions + outer OR gate
        int andGateLits = candidateCount * (3 * candidateCount + 1);
        int primGateLits = primaryCount <= 1 ? 0 : primaryCount * (3 * primaryCount + 1);
        int orArity = candidateCount + primaryCount;
        int orGateLits = 3 * orArity + 1;
        return andGateLits + primGateLits + orGateLits;
    }

    private static String parseCanonicalTopLevelTypeFqn(String canonicalKey) {
        try {
            String json = canonicalKey != null && canonicalKey.startsWith("java:v1:")
                    ? canonicalKey.substring(8) : canonicalKey;
            var parsed = com.evolution.analysis.graph.GraphJson.array(
                    com.evolution.analysis.graph.GraphJson.read(
                            json, com.evolution.analysis.graph.GraphJson.Limits.defaults()));
            if (parsed.size() == 3 && "type".equals(parsed.getFirst())) {
                var pkgParts = com.evolution.analysis.graph.GraphJson.array(parsed.get(1));
                var sb = new StringBuilder();
                for (Object part : pkgParts) {
                    if (!sb.isEmpty()) sb.append('.');
                    sb.append(com.evolution.analysis.graph.GraphJson.string(part));
                }
                String simple = com.evolution.analysis.graph.GraphJson.string(parsed.get(2));
                return sb.isEmpty() ? simple : sb + "." + simple;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }
}
