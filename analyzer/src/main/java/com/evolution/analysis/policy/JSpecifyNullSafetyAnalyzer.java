package com.evolution.analysis.policy;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.evidence.AffectedOutput;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.evidence.EvidenceRequirement;
import com.evolution.analysis.evidence.EvidenceSubject;
import com.evolution.analysis.evidence.ProviderObservationReference;
import com.evolution.analysis.query.ArchitectureQuery.Classification;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.analysis.spring.universal.SpringBeanRegistrarExtractor;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Passive ({@code --build=off}, {@code I1}) JSpecify 1.0 ({@code org.jspecify.annotations.*})
 * cross-DI null-safety analyzer for Spring Boot 4 / Spring Framework 7 ({@code U5.1}).
 *
 * <p>Resolves nested {@code @NullMarked} / {@code @NullUnmarked} / {@code @Nullable} / {@code @NonNull}
 * scopes across {@code package-info.java}, {@code @Configuration @Bean} producers,
 * {@code BeanRegistrar} declarations, and {@code @Autowired} / constructor / setter injection
 * sites, intersecting null-safety violations with SAT conditional truth ({@code MUST}/{@code MAY}/
 * {@code NEVER}/{@code UNKNOWN}) and emitting minimal witness metadata.
 */
public final class JSpecifyNullSafetyAnalyzer {

    public static final VersionedIdentifier PROVIDER =
            new VersionedIdentifier("policy.jspecify-null-safety", "spring7-v1");
    public static final String RULE_ID = MetadataConsistencyRulePack.RULE_JSPECIFY_DI_NULL_SAFETY;
    public static final String ANN_NULL_MARKED = "org.jspecify.annotations.NullMarked";
    public static final String ANN_NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked";
    public static final String ANN_NULLABLE = "org.jspecify.annotations.Nullable";
    public static final String ANN_NON_NULL = "org.jspecify.annotations.NonNull";
    public static final String SUBCODE_NULLABLE_BEAN_TO_NONNULL = "NULLABLE_BEAN_INJECTED_INTO_NONNULL_SITE";
    public static final String SUBCODE_CONDITIONAL_MAY_BEAN_TO_NONNULL = "CONDITIONAL_MAY_BEAN_INTO_NONNULL_SITE";
    public static final String GAP_JSPECIFY_TRUTH_UNKNOWN = "JSPECIFY_BINDING_TRUTH_UNKNOWN";

    private static final Set<String> NULLABLE_NAMES = Set.of(
            "Nullable",
            ANN_NULLABLE,
            "jakarta.annotation.Nullable",
            "javax.annotation.Nullable",
            "org.jetbrains.annotations.Nullable",
            "org.springframework.lang.Nullable");
    private static final Set<String> NON_NULL_NAMES = Set.of(
            "NonNull",
            ANN_NON_NULL,
            "jakarta.annotation.Nonnull",
            "javax.annotation.Nonnull",
            "org.jetbrains.annotations.NotNull",
            "org.springframework.lang.NonNull");
    private static final Set<String> OPTIONAL_OR_MULTI_WRAPPERS = Set.of(
            "Optional", "java.util.Optional",
            "ObjectProvider", "org.springframework.beans.factory.ObjectProvider",
            "ObjectFactory", "org.springframework.beans.factory.ObjectFactory",
            "List", "java.util.List",
            "Collection", "java.util.Collection",
            "Set", "java.util.Set",
            "Map", "java.util.Map");

    private static final Pattern PKG_DECL = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z0-9_.]+)\\s*;");
    private static final Pattern IMPORT_DECL = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([A-Za-z0-9_.*$]+)\\s*;");
    private static final Pattern CLASS_DECL = Pattern.compile(
            "(?:^|[;{}]|\\R)\\s*((?:(?:@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?|public|protected|private|abstract|final|static)\\s+)*)class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Pattern BEAN_METHOD_DECL = Pattern.compile(
            "(?:^|(?<=[;{}]))\\s*((?:(?:@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?|public|protected|private|static|final|synchronized|default)\\s+)*)(?:([A-Za-z_@][A-Za-z0-9_.<>@?$\\[\\],\\s]*?)\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*\\(([^)]*)\\)\\s*(?:throws\\s+[^{;]+)?\\{");
    private static final Pattern FIELD_INJECTION = Pattern.compile(
            "(?:^|(?<=[;{}]))\\s*((?:(?:@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?|private|protected|public|final|static|transient|volatile)\\s+)+)([A-Za-z_@][A-Za-z0-9_.<>@?$\\[\\],\\s]*?)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*;");
    private static final Pattern ANN_TOKEN = Pattern.compile("@([A-Za-z0-9_.$]+)(?:\\(([^)]*)\\))?");

    public enum Nullness {
        NON_NULL,
        NULLABLE,
        UNSPECIFIED
    }

    public record BeanProducerNullability(
            String beanId,
            String beanTypeFqn,
            String declaringClassFqn,
            String methodName,
            Nullness returnNullness,
            Classification satTruth,
            Map<String, String> witness,
            Optional<String> truthRegionScope,
            String sourceFile,
            int line) {
        public BeanProducerNullability {
            beanId = Objects.requireNonNull(beanId, "beanId").strip();
            beanTypeFqn = Objects.requireNonNull(beanTypeFqn, "beanTypeFqn").strip();
            declaringClassFqn = Objects.requireNonNull(declaringClassFqn, "declaringClassFqn").strip();
            methodName = Objects.requireNonNull(methodName, "methodName").strip();
            returnNullness = returnNullness == null ? Nullness.UNSPECIFIED : returnNullness;
            satTruth = satTruth == null ? Classification.MUST : satTruth;
            witness = Collections.unmodifiableMap(new TreeMap<>(witness == null ? Map.of() : witness));
            truthRegionScope = truthRegionScope == null ? Optional.empty() : truthRegionScope.filter(s -> !s.isBlank());
            sourceFile = sourceFile == null ? "" : sourceFile.strip();
            line = Math.max(1, line);
        }
    }

    public record InjectionSiteNullability(
            String siteId,
            String ownerClassFqn,
            String memberName,
            String targetTypeFqn,
            Nullness siteNullness,
            boolean required,
            boolean optionalOrProviderWrapper,
            String sourceFile,
            int line) {
        public InjectionSiteNullability {
            siteId = Objects.requireNonNull(siteId, "siteId").strip();
            ownerClassFqn = Objects.requireNonNull(ownerClassFqn, "ownerClassFqn").strip();
            memberName = Objects.requireNonNull(memberName, "memberName").strip();
            targetTypeFqn = Objects.requireNonNull(targetTypeFqn, "targetTypeFqn").strip();
            siteNullness = siteNullness == null ? Nullness.UNSPECIFIED : siteNullness;
            sourceFile = sourceFile == null ? "" : sourceFile.strip();
            line = Math.max(1, line);
        }
    }

    public record AnalysisResult(
            List<MetadataConsistencyRulePack.Finding> findings,
            List<CapabilityGapRecord> gaps,
            int checkedBindings) {
        public AnalysisResult {
            findings = List.copyOf(findings == null ? List.of() : findings.stream().distinct().sorted().toList());
            gaps = List.copyOf(gaps == null ? List.of() : gaps.stream().distinct().sorted().toList());
        }
    }

    private JSpecifyNullSafetyAnalyzer() {}

    /**
     * Resolves JSpecify 1.0 effective nullness for an element from innermost enclosing
     * {@code @NullMarked}/{@code @NullUnmarked} scope and explicit {@code @Nullable}/{@code @NonNull}
     * annotations.
     */
    public static Nullness resolveEffectiveNullness(
            boolean packageNullMarked,
            Boolean classNullMarkedOverride,
            Boolean memberNullMarkedOverride,
            Set<String> elementAnnotations) {
        if (elementAnnotations != null) {
            for (String ann : elementAnnotations) {
                if (isNullableAnnotation(ann)) {
                    return Nullness.NULLABLE;
                }
            }
            for (String ann : elementAnnotations) {
                if (isNonNullAnnotation(ann)) {
                    return Nullness.NON_NULL;
                }
            }
        }
        boolean effectiveMarked = packageNullMarked;
        if (classNullMarkedOverride != null) {
            effectiveMarked = classNullMarkedOverride;
        }
        if (memberNullMarkedOverride != null) {
            effectiveMarked = memberNullMarkedOverride;
        }
        return effectiveMarked ? Nullness.NON_NULL : Nullness.UNSPECIFIED;
    }

    /**
     * Evaluates cross-DI JSpecify null-safety compatibility between Spring bean producers
     * and injection sites, respecting {@code MUST}/{@code MAY}/{@code NEVER}/{@code UNKNOWN}
     * SAT truth regions ({@code I3}/{@code I4}).
     */
    public static AnalysisResult analyze(
            List<BeanProducerNullability> producers,
            List<InjectionSiteNullability> sites,
            EvidenceContext evCtx) {
        return analyze(producers, sites, Map.of(), evCtx);
    }

    public static AnalysisResult analyze(
            List<BeanProducerNullability> producers,
            List<InjectionSiteNullability> sites,
            Map<String, Set<String>> supertypesByType,
            EvidenceContext evCtx) {
        if (producers == null || producers.isEmpty() || sites == null || sites.isEmpty()) {
            return new AnalysisResult(List.of(), List.of(), 0);
        }
        var safeSupertypes = supertypesByType == null ? Map.<String, Set<String>>of() : supertypesByType;
        var findings = new ArrayList<MetadataConsistencyRulePack.Finding>();
        var gaps = new ArrayList<CapabilityGapRecord>();
        int checked = 0;

        for (var site : sites) {
            if (!site.required() || site.optionalOrProviderWrapper() || site.siteNullness() != Nullness.NON_NULL) {
                continue;
            }
            var matching = new ArrayList<BeanProducerNullability>();
            for (var p : producers) {
                if (p.satTruth() != Classification.NEVER && typesCompatible(p.beanTypeFqn(), site.targetTypeFqn(), safeSupertypes)) {
                    matching.add(p);
                }
            }
            if (matching.isEmpty()) {
                continue;
            }
            checked++;

            boolean hasGuaranteedNonNullProducer = false;
            for (var p : matching) {
                if (p.returnNullness() == Nullness.NULLABLE) {
                    Classification cls = p.satTruth();
                    ArchitecturePolicy.Severity sev = cls == Classification.MUST
                            ? ArchitecturePolicy.Severity.ERROR
                            : ArchitecturePolicy.Severity.WARNING;
                    Optional<String> gapReason = cls == Classification.UNKNOWN
                            ? Optional.of(GAP_JSPECIFY_TRUTH_UNKNOWN)
                            : Optional.empty();
                    var witness = new TreeMap<String, String>(p.witness());
                    witness.put("producerBean", p.beanId());
                    witness.put("producerMethod", p.declaringClassFqn() + "#" + p.methodName());
                    witness.put("producerNullness", p.returnNullness().name());
                    witness.put("injectionSite", site.ownerClassFqn() + "#" + site.memberName());
                    witness.put("siteNullness", site.siteNullness().name());
                    witness.put("satTruth", cls.name());
                    String fileHint = !site.sourceFile().isEmpty() ? site.sourceFile() : p.sourceFile();
                    int lineHint = !site.sourceFile().isEmpty() ? site.line() : p.line();

                    findings.add(new MetadataConsistencyRulePack.Finding(
                            RULE_ID,
                            SUBCODE_NULLABLE_BEAN_TO_NONNULL,
                            sev,
                            cls,
                            TrustTier.SOURCE_SYNTAX,
                            site.siteId(),
                            "JSpecify @Nullable @Bean '" + p.beanId() + "' (" + p.beanTypeFqn()
                                    + ") can be injected into non-null site " + site.ownerClassFqn() + "#"
                                    + site.memberName() + " under " + cls.name() + " worlds.",
                            Optional.ofNullable(fileHint.isEmpty() ? null : fileHint),
                            lineHint,
                            p.truthRegionScope(),
                            witness,
                            gapReason));
                    if (cls == Classification.UNKNOWN && evCtx != null) {
                        String detail = "SAT truth for nullable bean '" + p.beanId() + "' injected into "
                                + site.siteId() + " is UNKNOWN.";
                        var obs = ProviderObservationReference.create(
                                PROVIDER,
                                "policy.jspecify-null-safety",
                                ContentDigest.sha256Utf8(evCtx.snapshotIdentity().value()),
                                ContentDigest.sha256Utf8(CanonicalJson.write(
                                        List.of(GAP_JSPECIFY_TRUTH_UNKNOWN, site.siteId(), p.beanId()))));
                        var subject = EvidenceSubject.observation(obs.identity());
                        var req = new EvidenceRequirement(
                                EvidenceRequirement.Kind.REPOSITORY_CONTENT,
                                "policy.jspecify.sat-truth",
                                List.of(subject),
                                EvidenceRequirement.AuthorizationClass.PASSIVE,
                                List.of(detail));
                        gaps.add(CapabilityGapRecord.create(
                                new VersionedIdentifier("evidence.jspecify-gaps", "spring7-v1"),
                                evCtx,
                                PROVIDER,
                                "policy.jspecify-null-safety",
                                GAP_JSPECIFY_TRUTH_UNKNOWN,
                                subject,
                                List.of(),
                                List.of(obs),
                                List.of(req),
                                List.of(),
                                List.of(new AffectedOutput(AffectedOutput.Kind.POLICY, "policy.jspecify-null-safety")),
                                List.of(),
                                List.of(),
                                List.of(detail)));
                    }
                } else if (p.satTruth() == Classification.MUST) {
                    hasGuaranteedNonNullProducer = true;
                }
            }

            if (!hasGuaranteedNonNullProducer
                    && matching.stream().noneMatch(p -> p.returnNullness() == Nullness.NULLABLE)
                    && matching.stream().allMatch(p -> p.satTruth() == Classification.MAY)) {
                var rep = matching.getFirst();
                var witness = new TreeMap<String, String>(rep.witness());
                witness.put("producerBean", rep.beanId());
                witness.put("injectionSite", site.ownerClassFqn() + "#" + site.memberName());
                witness.put("satTruth", Classification.MAY.name());
                findings.add(new MetadataConsistencyRulePack.Finding(
                        RULE_ID,
                        SUBCODE_CONDITIONAL_MAY_BEAN_TO_NONNULL,
                        ArchitecturePolicy.Severity.WARNING,
                        Classification.MAY,
                        TrustTier.SOURCE_SYNTAX,
                        site.siteId(),
                        "Required JSpecify non-null injection site " + site.ownerClassFqn() + "#" + site.memberName()
                                + " (" + site.targetTypeFqn() + ") depends solely on conditional MAY producer '"
                                + rep.beanId() + "'.",
                        Optional.ofNullable(site.sourceFile().isEmpty() ? null : site.sourceFile()),
                        site.line(),
                        rep.truthRegionScope(),
                        witness,
                        Optional.empty()));
            }
        }
        return new AnalysisResult(findings, gaps, checked);
    }

    /**
     * Passively scans captured Java source files (including {@code package-info.java},
     * {@code @Configuration}, {@code BeanRegistrar}, and Spring components) and runs
     * cross-DI JSpecify null-safety analysis.
     */
    public static AnalysisResult analyzeCapturedJavaFiles(
            Map<String, String> pathToSource,
            Map<String, Classification> beanTruthByNameOrType,
            Map<String, Map<String, String>> witnessByKey,
            EvidenceContext evCtx) {
        return analyzeGraphAndSources(null, null, pathToSource, beanTruthByNameOrType, witnessByKey, evCtx);
    }

    /**
     * Hybrid Graph/AST JSpecify DI null-safety analysis: inspects both captured Java sources (when available)
     * and {@link ArchitectureQueryService} class/member/supertype metadata so {@code FAST_ARCHITECTURE}
     * runs (which may omit {@code source.bytes} payloads) still evaluate cross-DI null-safety accurately.
     */
    public static AnalysisResult analyzeGraphAndSources(
            ArchitectureQueryService service,
            String contextId,
            Map<String, String> pathToSource,
            Map<String, Classification> beanTruthByNameOrType,
            Map<String, Map<String, String>> witnessByKey,
            EvidenceContext evCtx) {
        var producers = new ArrayList<BeanProducerNullability>();
        var sites = new ArrayList<InjectionSiteNullability>();
        var supertypesByType = new HashMap<String, Set<String>>();
        var nullMarkedPackages = new HashSet<String>();
        var producerKeys = new HashSet<String>();
        var siteKeys = new HashSet<String>();

        if (pathToSource != null && !pathToSource.isEmpty()) {
            var sortedPaths = new TreeMap<String, String>(pathToSource);
            for (var entry : sortedPaths.entrySet()) {
                if (entry.getKey().endsWith("package-info.java")) {
                    String pkg = extractPackage(entry.getValue());
                    if (!pkg.isEmpty() && containsAnnotation(entry.getValue(), "NullMarked")) {
                        nullMarkedPackages.add(pkg);
                    }
                }
            }

            for (var entry : sortedPaths.entrySet()) {
                String path = entry.getKey();
                String src = entry.getValue();
                if (src == null || src.isBlank() || path.endsWith("package-info.java")) continue;
                String scrubbed = stripCommentsPreservingLines(src);
                String pkg = extractPackage(scrubbed);
                boolean pkgMarked = nullMarkedPackages.contains(pkg);
                var imports = extractImports(scrubbed);
                collectSourceSupertypes(scrubbed, pkg, imports, supertypesByType);

                if (!src.contains("@Bean") && !src.contains("@Autowired") && !src.contains("@Inject")
                        && !src.contains("@Resource") && !src.contains("BeanRegistrar")
                        && !src.contains("NullMarked") && !src.contains("Nullable")) {
                    continue;
                }

                // 1. Extract Spring 7 BeanRegistrar producers
                if (scrubbed.contains("BeanRegistrar")) {
                    SnapshotIdentity regSnapshot = evCtx != null
                            ? evCtx.snapshotIdentity()
                            : SnapshotIdentity.from(
                                    RepositoryIdentity.fromCanonicalCoordinate("urn:evo:jspecify"),
                                    ContentDigest.sha256Utf8("jspecify"));
                    var reg = SpringBeanRegistrarExtractor.extractFromJavaSource(path, src, regSnapshot);
                    for (var rb : reg.beans()) {
                        Classification truth = resolveSatTruth(rb.beanName(), rb.beanTypeFqn(), beanTruthByNameOrType);
                        Map<String, String> witness = resolveWitness(rb.beanName(), rb.beanTypeFqn(), witnessByKey);
                        var p = new BeanProducerNullability(
                                rb.beanName(), rb.beanTypeFqn(), rb.registrarClassFqn(), "register",
                                Nullness.NON_NULL, truth, witness, Optional.of(rb.beanName()), path, rb.line());
                        if (producerKeys.add(p.declaringClassFqn() + "#" + p.methodName() + ":" + p.beanId())) {
                            producers.add(p);
                        }
                    }
                }

                // 2. Scan classes for @Bean producers and DI injection sites
                Matcher cm = CLASS_DECL.matcher(scrubbed);
                while (cm.find()) {
                    String clsAnnsRaw = cm.group(1);
                    String simpleClass = cm.group(2);
                    String classFqn = pkg.isEmpty() ? simpleClass : pkg + "." + simpleClass;
                    var clsAnns = parseAnnotationNames(clsAnnsRaw);
                    Boolean clsMarked = resolveScopeOverride(clsAnns);
                    int openBrace = scrubbed.indexOf('{', cm.end());
                    if (openBrace < 0) continue;
                    int closeBrace = findMatchingBrace(scrubbed, openBrace);
                    if (closeBrace <= openBrace) continue;
                    String body = scrubbed.substring(openBrace + 1, closeBrace);
                    int bodyAbsOffset = openBrace + 1;

                    // Fields (@Autowired / @Inject / @Resource)
                    Matcher fm = FIELD_INJECTION.matcher(body);
                    while (fm.find()) {
                        String annRaw = fm.group(1);
                        String typeExpr = fm.group(2);
                        String fieldName = fm.group(3);
                        var anns = parseAnnotationNames(annRaw);
                        if (!isInjectionAnnotationPresent(anns)) continue;
                        boolean required = !isRequiredFalse(annRaw);
                        var typeAnns = parseInlineTypeAnnotations(typeExpr);
                        var allAnns = new LinkedHashSet<>(anns);
                        allAnns.addAll(typeAnns);
                        String cleanType = stripAnnotationsAndGenerics(typeExpr);
                        boolean wrapper = isWrapperType(cleanType);
                        String resolvedType = resolveTypeFqn(cleanType, pkg, imports);
                        Nullness nullness = resolveEffectiveNullness(pkgMarked, clsMarked, null, allAnns);
                        int line = lineNumberAt(scrubbed, bodyAbsOffset + fm.start());
                        String siteId = classFqn + "#" + fieldName;
                        if (siteKeys.add(siteId)) {
                            sites.add(new InjectionSiteNullability(
                                    siteId, classFqn, fieldName, resolvedType,
                                    nullness, required, wrapper, path, line));
                        }
                    }

                    // Methods (@Bean producers, @Autowired methods, and constructor injection)
                    Matcher mm = BEAN_METHOD_DECL.matcher(body);
                    while (mm.find()) {
                        String annRaw = mm.group(1);
                        String retRaw = mm.group(2) == null ? "" : mm.group(2).strip();
                        String methodName = mm.group(3).strip();
                        String paramsRaw = mm.group(4).strip();
                        if (retRaw.equals("return") || retRaw.equals("new") || retRaw.equals("if")
                                || retRaw.equals("for") || retRaw.equals("while") || retRaw.equals("switch")) {
                            continue;
                        }
                        var anns = parseAnnotationNames(annRaw);
                        Boolean memMarked = resolveScopeOverride(anns);
                        int line = lineNumberAt(scrubbed, bodyAbsOffset + mm.start());

                        if (anns.contains("Bean") || anns.contains("org.springframework.context.annotation.Bean")) {
                            var retAnns = new LinkedHashSet<>(anns);
                            retAnns.addAll(parseInlineTypeAnnotations(retRaw));
                            String cleanRet = stripAnnotationsAndGenerics(retRaw);
                            String retFqn = resolveTypeFqn(cleanRet, pkg, imports);
                            String beanName = extractBeanAnnotationName(annRaw).orElse(methodName);
                            Nullness retNullness = resolveEffectiveNullness(pkgMarked, clsMarked, memMarked, retAnns);
                            Classification truth = resolveSatTruth(beanName, retFqn, beanTruthByNameOrType);
                            Map<String, String> witness = resolveWitness(beanName, retFqn, witnessByKey);
                            if (producerKeys.add(classFqn + "#" + methodName + ":" + beanName)) {
                                producers.add(new BeanProducerNullability(
                                        beanName, retFqn, classFqn, methodName,
                                        retNullness, truth, witness, Optional.of(beanName), path, line));
                            }
                        }

                        boolean isAutowired = isInjectionAnnotationPresent(anns);
                        boolean isConstructor = methodName.equals(simpleClass) && (retRaw.isEmpty() || retRaw.equals(simpleClass));
                        if ((isAutowired || (isConstructor && isSpringBeanClass(clsAnns))) && !paramsRaw.isBlank()) {
                            boolean required = !isRequiredFalse(annRaw);
                            for (String param : splitParams(paramsRaw)) {
                                ParsedParam pp = parseParam(param);
                                if (pp == null) continue;
                                boolean wrapper = isWrapperType(pp.cleanType());
                                String resolvedType = resolveTypeFqn(pp.cleanType(), pkg, imports);
                                Nullness siteNull = resolveEffectiveNullness(pkgMarked, clsMarked, memMarked, pp.annotations());
                                String siteId = classFqn + "#" + methodName + "(" + pp.name() + ")";
                                if (siteKeys.add(siteId)) {
                                    sites.add(new InjectionSiteNullability(
                                            siteId, classFqn, methodName + "(" + pp.name() + ")", resolvedType,
                                            siteNull, required, wrapper, path, line));
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Graph metadata fallback/merge (supertypes, class/member @Bean & injection sites for FAST_ARCHITECTURE)
        if (service != null && contextId != null && !contextId.isBlank()) {
            var indexedClasses = service.indexedClassNames(contextId);
            for (String fqcn : indexedClasses) {
                if (fqcn.endsWith(".package-info")) {
                    service.classMetadata(contextId, fqcn).ifPresent(cm -> {
                        if (resolveScopeOverride(annotationNamesOf(cm.annotations())) == Boolean.TRUE) {
                            nullMarkedPackages.add(packageOf(cm.fqcn()));
                        }
                    });
                }
            }
            for (String fqcn : indexedClasses) {
                if (fqcn.endsWith(".package-info")) continue;
                service.classMetadata(contextId, fqcn).ifPresent(cm -> {
                    if (!cm.superTypes().isEmpty()) {
                        supertypesByType.computeIfAbsent(cm.fqcn(), ignored -> new LinkedHashSet<>()).addAll(cm.superTypes());
                    }
                    String pkg = packageOf(cm.fqcn());
                    boolean pkgMarked = nullMarkedPackages.contains(pkg);
                    var clsAnns = annotationNamesOf(cm.annotations());
                    Boolean clsMarked = resolveScopeOverride(clsAnns);

                    for (var mm : cm.methods()) {
                        var mAnns = annotationNamesOf(mm.annotations());
                        Boolean memMarked = resolveScopeOverride(mAnns);
                        String srcFile = mm.annotations().stream()
                                .map(a -> a.sourceFile().orElse(""))
                                .filter(s -> !s.isBlank()).findFirst().orElse("");
                        int line = mm.annotations().stream().mapToInt(ArchitectureQueryService.AnnotationMetadata::line)
                                .filter(l -> l > 0).findFirst().orElse(1);

                        if (mAnns.contains("Bean") || mAnns.contains("org.springframework.context.annotation.Bean")) {
                            String retFqn = mm.returnType().orElse("");
                            if (!retFqn.isBlank()) {
                                String rawAnn = mm.annotations().stream()
                                        .filter(a -> a.name().equals("Bean") || a.name().endsWith(".Bean"))
                                        .map(ArchitectureQueryService.AnnotationMetadata::rawSpelling)
                                        .findFirst().orElse("");
                                String beanName = extractBeanAnnotationName(rawAnn).orElse(mm.name());
                                Nullness retNull = resolveEffectiveNullness(pkgMarked, clsMarked, memMarked, mAnns);
                                Classification truth = resolveSatTruth(beanName, retFqn, beanTruthByNameOrType);
                                Map<String, String> witness = resolveWitness(beanName, retFqn, witnessByKey);
                                if (producerKeys.add(cm.fqcn() + "#" + mm.name() + ":" + beanName)) {
                                    producers.add(new BeanProducerNullability(
                                            beanName, retFqn, cm.fqcn(), mm.name(),
                                            retNull, truth, witness, Optional.of(beanName), srcFile, line));
                                }
                            }
                        }

                        if (isInjectionAnnotationPresent(mAnns) && !mm.paramTypes().isEmpty()) {
                            String rawAll = mm.annotations().stream()
                                    .map(ArchitectureQueryService.AnnotationMetadata::rawSpelling)
                                    .reduce("", (a, b) -> a + " " + b);
                            boolean required = !isRequiredFalse(rawAll);
                            Nullness methodScopeNull = resolveEffectiveNullness(pkgMarked, clsMarked, memMarked, Set.of());
                            for (int pIdx = 0; pIdx < mm.paramTypes().size(); pIdx++) {
                                String pType = mm.paramTypes().get(pIdx);
                                if (pType == null || pType.isBlank()) continue;
                                String siteId = cm.fqcn() + "#" + mm.name() + "(p" + pIdx + ")";
                                boolean wrapper = isWrapperType(simpleName(pType)) || isWrapperType(pType);
                                if (siteKeys.add(siteId) && siteKeys.stream().noneMatch(k -> k.startsWith(cm.fqcn() + "#" + mm.name() + "("))) {
                                    sites.add(new InjectionSiteNullability(
                                            siteId, cm.fqcn(), mm.name() + "(p" + pIdx + ")", pType,
                                            methodScopeNull, required, wrapper, srcFile, line));
                                }
                            }
                        }
                    }

                    for (var fm : cm.fields()) {
                        var fAnns = annotationNamesOf(fm.annotations());
                        if (!isInjectionAnnotationPresent(fAnns)) continue;
                        String rawAll = fm.annotations().stream()
                                .map(ArchitectureQueryService.AnnotationMetadata::rawSpelling)
                                .reduce("", (a, b) -> a + " " + b);
                        boolean required = !isRequiredFalse(rawAll);
                        String fieldType = fm.fieldType().orElse("");
                        if (fieldType.isBlank()) continue;
                        boolean wrapper = isWrapperType(simpleName(fieldType)) || isWrapperType(fieldType);
                        Nullness fNull = resolveEffectiveNullness(pkgMarked, clsMarked, null, fAnns);
                        String srcFile = fm.annotations().stream()
                                .map(a -> a.sourceFile().orElse(""))
                                .filter(s -> !s.isBlank()).findFirst().orElse("");
                        int line = fm.annotations().stream().mapToInt(ArchitectureQueryService.AnnotationMetadata::line)
                                .filter(l -> l > 0).findFirst().orElse(1);
                        String siteId = cm.fqcn() + "#" + fm.name();
                        if (siteKeys.add(siteId)) {
                            sites.add(new InjectionSiteNullability(
                                    siteId, cm.fqcn(), fm.name(), fieldType,
                                    fNull, required, wrapper, srcFile, line));
                        }
                    }

                    if (isSpringBeanClass(clsAnns)) {
                        for (var ctor : cm.constructors()) {
                            if (ctor.paramTypes().isEmpty()) continue;
                            boolean anySourceParams = siteKeys.stream().anyMatch(k -> k.startsWith(cm.fqcn() + "#" + simpleName(cm.fqcn()) + "("));
                            if (anySourceParams) continue;
                            var cAnns = annotationNamesOf(ctor.annotations());
                            Boolean cMarked = resolveScopeOverride(cAnns);
                            Nullness ctorNull = resolveEffectiveNullness(pkgMarked, clsMarked, cMarked, Set.of());
                            for (int pIdx = 0; pIdx < ctor.paramTypes().size(); pIdx++) {
                                String pType = ctor.paramTypes().get(pIdx);
                                if (pType == null || pType.isBlank()) continue;
                                String siteId = cm.fqcn() + "#" + simpleName(cm.fqcn()) + "(p" + pIdx + ")";
                                boolean wrapper = isWrapperType(simpleName(pType)) || isWrapperType(pType);
                                if (siteKeys.add(siteId)) {
                                    sites.add(new InjectionSiteNullability(
                                            siteId, cm.fqcn(), simpleName(cm.fqcn()) + "(p" + pIdx + ")", pType,
                                            ctorNull, true, wrapper, "", 1));
                                }
                            }
                        }
                    }
                });
            }
        }

        return analyze(producers, sites, supertypesByType, evCtx);
    }

    private static Set<String> annotationNamesOf(List<ArchitectureQueryService.AnnotationMetadata> anns) {
        var out = new LinkedHashSet<String>();
        for (var a : anns) {
            if (a.name() != null && !a.name().isBlank()) out.add(a.name());
        }
        return out;
    }

    private static String packageOf(String fqcn) {
        int dot = fqcn.lastIndexOf('.');
        return dot > 0 ? fqcn.substring(0, dot) : "";
    }

    private static void collectSourceSupertypes(
            String scrubbed,
            String pkg,
            Map<String, String> imports,
            Map<String, Set<String>> supertypesByType) {
        Matcher m = Pattern.compile(
                "\\bclass\\s+([A-Za-z_][A-Za-z0-9_]*)(?:\\s*<[^>{]*>)?(?:\\s+extends\\s+([A-Za-z0-9_.$,\\s<>?]+?))?(?:\\s+implements\\s+([A-Za-z0-9_.$,\\s<>?]+?))?\\s*\\{")
                .matcher(scrubbed);
        while (m.find()) {
            String simpleClass = m.group(1).strip();
            String classFqn = pkg.isEmpty() ? simpleClass : pkg + "." + simpleClass;
            var supers = supertypesByType.computeIfAbsent(classFqn, ignored -> new LinkedHashSet<>());
            for (int g = 2; g <= 3; g++) {
                String clause = m.group(g);
                if (clause == null || clause.isBlank()) continue;
                String noGen = clause.replaceAll("<[^<>]*>", "");
                for (String token : noGen.split(",")) {
                    String t = token.strip();
                    if (!t.isEmpty()) {
                        supers.add(resolveTypeFqn(t, pkg, imports));
                    }
                }
            }
        }
    }

    // ─── Helpers ───

    private static boolean typesCompatible(String producerType, String siteType) {
        return typesCompatible(producerType, siteType, Map.of());
    }

    private static boolean typesCompatible(
            String producerType,
            String siteType,
            Map<String, Set<String>> supertypesByType) {
        if (directTypeCompatible(producerType, siteType)) return true;
        if (supertypesByType == null || supertypesByType.isEmpty()) return false;
        var visited = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        queue.add(producerType);
        String pSimple = simpleName(producerType);
        while (!queue.isEmpty() && visited.size() < 64) {
            String cur = queue.poll();
            if (!visited.add(cur)) continue;
            if (directTypeCompatible(cur, siteType)) return true;
            Set<String> direct = supertypesByType.get(cur);
            if (direct != null) queue.addAll(direct);
            if (!cur.equals(pSimple)) {
                String cSimple = simpleName(cur);
                Set<String> bySimple = supertypesByType.get(cSimple);
                if (bySimple != null) queue.addAll(bySimple);
            }
        }
        return false;
    }

    private static boolean directTypeCompatible(String producerType, String siteType) {
        if (producerType.equals(siteType)) return true;
        String pSimple = simpleName(producerType);
        String sSimple = simpleName(siteType);
        if (!pSimple.equals(sSimple)) return false;
        return !producerType.contains(".") || !siteType.contains(".");
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 && dot + 1 < fqn.length() ? fqn.substring(dot + 1) : fqn;
    }

    private static boolean isNullableAnnotation(String ann) {
        return NULLABLE_NAMES.contains(ann) || ann.endsWith(".Nullable");
    }

    private static boolean isNonNullAnnotation(String ann) {
        return NON_NULL_NAMES.contains(ann) || ann.endsWith(".NonNull") || ann.endsWith(".Nonnull") || ann.endsWith(".NotNull");
    }

    private static Boolean resolveScopeOverride(Set<String> anns) {
        if (anns.contains("NullUnmarked") || anns.contains(ANN_NULL_UNMARKED)) return Boolean.FALSE;
        if (anns.contains("NullMarked") || anns.contains(ANN_NULL_MARKED)) return Boolean.TRUE;
        return null;
    }

    private static Classification resolveSatTruth(
            String beanName,
            String beanTypeFqn,
            Map<String, Classification> truthMap) {
        if (truthMap == null || truthMap.isEmpty()) return Classification.UNKNOWN;
        if (truthMap.containsKey(beanName)) return truthMap.get(beanName);
        if (truthMap.containsKey(beanTypeFqn)) return truthMap.get(beanTypeFqn);
        String simple = simpleName(beanTypeFqn);
        if (truthMap.containsKey(simple)) return truthMap.get(simple);
        return Classification.UNKNOWN;
    }

    private static Map<String, String> resolveWitness(
            String beanName,
            String beanTypeFqn,
            Map<String, Map<String, String>> witnessMap) {
        if (witnessMap == null || witnessMap.isEmpty()) return Map.of();
        if (witnessMap.containsKey(beanName)) return witnessMap.get(beanName);
        if (witnessMap.containsKey(beanTypeFqn)) return witnessMap.get(beanTypeFqn);
        String simple = simpleName(beanTypeFqn);
        return witnessMap.getOrDefault(simple, Map.of());
    }

    private static boolean isInjectionAnnotationPresent(Set<String> anns) {
        return anns.contains("Autowired") || anns.contains("org.springframework.beans.factory.annotation.Autowired")
                || anns.contains("Inject") || anns.contains("jakarta.inject.Inject") || anns.contains("javax.inject.Inject")
                || anns.contains("Resource") || anns.contains("jakarta.annotation.Resource") || anns.contains("javax.annotation.Resource");
    }

    private static boolean isSpringBeanClass(Set<String> clsAnns) {
        return clsAnns.contains("Service") || clsAnns.contains("Component") || clsAnns.contains("Repository")
                || clsAnns.contains("Controller") || clsAnns.contains("RestController") || clsAnns.contains("Configuration")
                || clsAnns.stream().anyMatch(a -> a.startsWith("org.springframework."));
    }

    private static boolean isRequiredFalse(String annRaw) {
        return annRaw.replace(" ", "").contains("required=false");
    }

    private static boolean isWrapperType(String cleanType) {
        return OPTIONAL_OR_MULTI_WRAPPERS.contains(cleanType)
                || OPTIONAL_OR_MULTI_WRAPPERS.contains(simpleName(cleanType));
    }

    private static Optional<String> extractBeanAnnotationName(String annRaw) {
        Matcher m = ANN_TOKEN.matcher(annRaw);
        while (m.find()) {
            if ("Bean".equals(m.group(1)) || "org.springframework.context.annotation.Bean".equals(m.group(1))) {
                String attrs = m.group(2);
                if (attrs != null) {
                    Matcher q = Pattern.compile("\"([^\"]+)\"").matcher(attrs);
                    if (q.find()) return Optional.of(q.group(1));
                }
            }
        }
        return Optional.empty();
    }

    private static Set<String> parseAnnotationNames(String raw) {
        var out = new LinkedHashSet<String>();
        if (raw == null) return out;
        Matcher m = ANN_TOKEN.matcher(raw);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static Set<String> parseInlineTypeAnnotations(String typeExpr) {
        return parseAnnotationNames(typeExpr);
    }

    private static String stripAnnotationsAndGenerics(String raw) {
        String s = raw.replaceAll("@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?", " ").strip();
        int lt = s.indexOf('<');
        if (lt > 0) s = s.substring(0, lt).strip();
        if (s.endsWith("[]")) s = s.substring(0, s.length() - 2).strip();
        String[] tokens = s.split("\\s+");
        return tokens.length == 0 ? "" : tokens[tokens.length - 1];
    }

    private record ParsedParam(String cleanType, String name, Set<String> annotations) {}

    private static ParsedParam parseParam(String param) {
        String trimmed = param.strip();
        if (trimmed.isEmpty()) return null;
        var anns = parseAnnotationNames(trimmed);
        String noAnns = trimmed.replaceAll("@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?", " ").strip();
        int space = noAnns.lastIndexOf(' ');
        if (space <= 0) return null;
        String typeRaw = noAnns.substring(0, space).strip();
        String name = noAnns.substring(space + 1).strip();
        return new ParsedParam(stripAnnotationsAndGenerics(typeRaw), name, anns);
    }

    private static List<String> splitParams(String paramsRaw) {
        var out = new ArrayList<String>();
        int angle = 0, paren = 0;
        int start = 0;
        for (int i = 0; i < paramsRaw.length(); i++) {
            char c = paramsRaw.charAt(i);
            if (c == '<') angle++;
            else if (c == '>') angle = Math.max(0, angle - 1);
            else if (c == '(') paren++;
            else if (c == ')') paren = Math.max(0, paren - 1);
            else if (c == ',' && angle == 0 && paren == 0) {
                out.add(paramsRaw.substring(start, i));
                start = i + 1;
            }
        }
        out.add(paramsRaw.substring(start));
        return out;
    }

    private static String extractPackage(String src) {
        Matcher m = PKG_DECL.matcher(src);
        return m.find() ? m.group(1).strip() : "";
    }

    private static boolean containsAnnotation(String src, String simpleAnn) {
        return src.contains("@" + simpleAnn) || src.contains("@org.jspecify.annotations." + simpleAnn);
    }

    private static Map<String, String> extractImports(String src) {
        var map = new HashMap<String, String>();
        Matcher m = IMPORT_DECL.matcher(src);
        while (m.find()) {
            String fqn = m.group(1).strip();
            if (!fqn.endsWith(".*")) {
                int dot = fqn.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < fqn.length()) {
                    map.put(fqn.substring(dot + 1), fqn);
                }
            }
        }
        return map;
    }

    private static String resolveTypeFqn(String raw, String pkg, Map<String, String> imports) {
        String clean = raw == null ? "" : raw.strip();
        if (clean.isEmpty() || clean.contains(".")) return clean;
        if (imports.containsKey(clean)) return imports.get(clean);
        return pkg.isEmpty() ? clean : (pkg + "." + clean);
    }

    private static int findMatchingBrace(String text, int openPos) {
        int depth = 0;
        boolean inStr = false;
        for (int i = openPos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int lineNumberAt(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }

    private static String stripCommentsPreservingLines(String src) {
        var sb = new StringBuilder(src.length());
        boolean inStr = false, inChar = false, inLine = false, inBlock = false;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            char next = (i + 1 < src.length()) ? src.charAt(i + 1) : '\0';
            if (inLine) {
                if (c == '\n') { inLine = false; sb.append('\n'); }
                else sb.append(' ');
            } else if (inBlock) {
                if (c == '*' && next == '/') { inBlock = false; sb.append("  "); i++; }
                else sb.append(c == '\n' ? '\n' : ' ');
            } else if (inStr) {
                sb.append(c);
                if (c == '\\' && i + 1 < src.length()) sb.append(src.charAt(++i));
                else if (c == '"') inStr = false;
            } else if (inChar) {
                sb.append(c);
                if (c == '\\' && i + 1 < src.length()) sb.append(src.charAt(++i));
                else if (c == '\'') inChar = false;
            } else if (c == '/' && next == '/') {
                inLine = true; sb.append("  "); i++;
            } else if (c == '/' && next == '*') {
                inBlock = true; sb.append("  "); i++;
            } else {
                if (c == '"') inStr = true;
                else if (c == '\'') inChar = true;
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
