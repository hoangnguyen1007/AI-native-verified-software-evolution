package com.evolution.analysis.spring.universal;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.EntityIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.EntityKind;
import com.evolution.analysis.contract.semantic.EntityOrigin;
import com.evolution.analysis.contract.semantic.RelationshipOccurrence;
import com.evolution.analysis.contract.semantic.RelationshipTarget;
import com.evolution.analysis.contract.semantic.SemanticStatus;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.frontend.DeclarationRecord;
import com.evolution.analysis.frontend.JavaType;
import com.evolution.analysis.frontend.ObservationRecord;
import com.evolution.analysis.ingestion.IngestionEvidence;
import com.evolution.analysis.spring.condition.ConfigDataIngestion;
import com.evolution.analysis.spring.condition.LiteralConditionAnnotation;
import com.evolution.analysis.spring.truth.ConfigurationReasoner;
import com.evolution.analysis.spring.truth.IncrementalCdclReasoner;
import com.evolution.analysis.spring.truth.SymbolicConfiguration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Static Spring AOP / CGLIB proxy trap detectors (Jasmine ASE '22, Sec. 3.2, Fig. 1(b)),
 * exposing a clean public API ready to wire directly into {@code PolicyEvaluator}.
 *
 * <p>Implements two deterministic static rules:
 * <ol>
 *   <li>{@value #RULE_SELF_INVOCATION_BYPASS}: flags intra-class calls ({@code this.m()} or implicit
 *       {@code m()}) when target {@code m} carries {@code @Transactional}, {@code @Cacheable},
 *       {@code @Async}, {@code @PreAuthorize} (or standard cache/security equivalents), or is targeted
 *       by an {@code ADVISES_METHOD} edge.</li>
 *   <li>{@value #RULE_CGLIB_PRIVATE_FINAL_TRAP}: flags {@code private} or {@code final} instance
 *       methods (or methods on {@code final} proxied bean classes) matched by {@code @Aspect},
 *       {@code @Transactional}, or {@code @RequestMapping} (and HTTP mapping shortcuts) on proxied
 *       Spring bean classes, where CGLIB subclassing cannot override the target method.</li>
 * </ol>
 */
public final class SpringProxyTrapDetector {

    public static final VersionedIdentifier PROVIDER =
            new VersionedIdentifier("spring.proxy-trap-detector", "wp2.1-v1");

    public static final String RULE_SELF_INVOCATION_BYPASS = "spring-aop-self-invocation-bypass";
    public static final String RULE_CGLIB_PRIVATE_FINAL_TRAP = "spring-cglib-private-final-trap";
    public static final String RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP = "spring-jdk-dynamic-proxy-type-trap";

    /** SAT-derived variability state of {@code spring.aop.proxy-target-class}. */
    public enum ProxyModeTruth {
        MUST_CGLIB,
        MUST_JDK_PROXY,
        MAY_BOTH_MODES
    }

    private static final Set<String> SPRING_IGNORED_PROXY_INTERFACES = Set.of(
            "java.io.Serializable", "java.lang.Cloneable", "java.lang.Comparable",
            "java.lang.AutoCloseable", "java.io.Closeable",
            "org.springframework.beans.factory.InitializingBean",
            "org.springframework.beans.factory.DisposableBean",
            "org.springframework.core.Ordered",
            "org.springframework.core.PriorityOrdered",
            "org.springframework.beans.factory.BeanNameAware",
            "org.springframework.context.ApplicationContextAware",
            "org.springframework.context.EnvironmentAware",
            "org.springframework.context.ResourceLoaderAware",
            "org.springframework.context.ApplicationEventPublisherAware",
            "org.springframework.beans.factory.BeanFactoryAware");

    private static final Set<String> PROXY_INTERCEPTED_ANNOTATIONS = Set.of(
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
            "javax.annotation.security.RolesAllowed");

    private static final Set<String> PROXY_INTERCEPTED_SIMPLE_NAMES = Set.of(
            "Transactional", "Cacheable", "CachePut", "CacheEvict",
            "Async", "PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed");

    private static final Set<String> REQUEST_MAPPING_ANNOTATIONS = Set.of(
            "org.springframework.web.bind.annotation.RequestMapping",
            "org.springframework.web.bind.annotation.GetMapping",
            "org.springframework.web.bind.annotation.PostMapping",
            "org.springframework.web.bind.annotation.PutMapping",
            "org.springframework.web.bind.annotation.DeleteMapping",
            "org.springframework.web.bind.annotation.PatchMapping");

    private static final Set<String> REQUEST_MAPPING_SIMPLE_NAMES = Set.of(
            "RequestMapping", "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping");

    private static final Set<String> DI_INJECTION_ANNOTATIONS = Set.of(
            "org.springframework.beans.factory.annotation.Autowired",
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource",
            "Autowired", "Inject", "Resource");

    private static final Set<String> TEST_CLASS_ANNOTATIONS = Set.of(
            "org.springframework.boot.test.context.SpringBootTest",
            "org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest",
            "org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest",
            "org.junit.jupiter.api.extension.ExtendWith",
            "org.junit.runner.RunWith",
            "SpringBootTest", "WebMvcTest", "DataJpaTest", "ExtendWith", "RunWith");

    private static final Set<String> TEST_METHOD_ANNOTATIONS = Set.of(
            "org.junit.jupiter.api.Test",
            "org.junit.Test",
            "org.junit.jupiter.params.ParameterizedTest",
            "org.junit.jupiter.api.RepeatedTest",
            "Test", "ParameterizedTest", "RepeatedTest");

    private static final Set<String> PER_INVOCATION_PROXY_CONCERNS = Set.of(
            "Cacheable", "CachePut", "CacheEvict", "Async", "Retryable");

    private static final Set<String> ENTRY_ONLY_PROXY_CONCERNS = Set.of(
            "Transactional", "PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed");

    private static final Set<String> NON_INTERCEPTED_CALLER_ANNOTATIONS = Set.of(
            "jakarta.annotation.PostConstruct",
            "javax.annotation.PostConstruct",
            "org.springframework.context.event.EventListener",
            "org.springframework.scheduling.annotation.Scheduled",
            "PostConstruct", "EventListener", "Scheduled");

    private static final Set<String> SPRING_BEAN_STEREOTYPES = Set.of(
            "org.springframework.stereotype.Component",
            "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Repository",
            "org.springframework.stereotype.Controller",
            "org.springframework.web.bind.annotation.RestController",
            "org.springframework.context.annotation.Configuration",
            "Component", "Service", "Repository", "Controller", "RestController", "Configuration");

    private static final Pattern MODIFIER_PREFIX = Pattern.compile(
            "^\\s*((?:(?:public|protected|private|static|final|abstract|synchronized|native|strictfp|default)\\s+)*)");

    /** Single static proxy trap finding ready for {@code PolicyEvaluator} integration. */
    public record ProxyTrapFinding(
            String ruleId,
            String severity,
            String beanClassFqn,
            String callerMethod,
            String targetMethod,
            Set<String> triggers,
            String sourceFile,
            int line,
            TrustTier trustTier,
            String message) implements Comparable<ProxyTrapFinding> {
        public ProxyTrapFinding {
            ruleId = safe(ruleId);
            severity = safe(severity).isEmpty() ? "HIGH" : safe(severity).toUpperCase(Locale.ROOT);
            beanClassFqn = safe(beanClassFqn);
            callerMethod = safe(callerMethod);
            targetMethod = safe(targetMethod);
            triggers = triggers == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(triggers));
            sourceFile = normalizePath(sourceFile);
            trustTier = trustTier == null ? TrustTier.SOURCE_SYNTAX : trustTier;
            message = safe(message);
        }

        public Map<String, Object> toEvidencePayload() {
            var map = new TreeMap<String, Object>();
            map.put("beanClassFqn", beanClassFqn);
            map.put("callerMethod", callerMethod);
            map.put("line", line);
            map.put("message", message);
            map.put("ruleId", ruleId);
            map.put("severity", severity);
            map.put("sourceFile", sourceFile);
            map.put("targetMethod", targetMethod);
            map.put("triggers", List.copyOf(triggers));
            map.put("trustTier", trustTier.name());
            return Collections.unmodifiableMap(map);
        }

        @Override
        public int compareTo(ProxyTrapFinding other) {
            int cmp = ruleId.compareTo(other.ruleId);
            if (cmp != 0) return cmp;
            cmp = beanClassFqn.compareTo(other.beanClassFqn);
            if (cmp != 0) return cmp;
            cmp = targetMethod.compareTo(other.targetMethod);
            if (cmp != 0) return cmp;
            cmp = callerMethod.compareTo(other.callerMethod);
            if (cmp != 0) return cmp;
            cmp = sourceFile.compareTo(other.sourceFile);
            return cmp != 0 ? cmp : Integer.compare(line, other.line);
        }
    }

    /** Structural descriptor for a method on a candidate Spring bean class. */
    public record MethodInfo(
            String classFqn,
            String methodName,
            Set<String> modifiers,
            Set<String> annotations,
            String sourceFile,
            int line,
            String signature) {
        public MethodInfo(
                String classFqn,
                String methodName,
                Set<String> modifiers,
                Set<String> annotations,
                String sourceFile,
                int line) {
            this(classFqn, methodName, modifiers, annotations, sourceFile, line, "");
        }

        public MethodInfo {
            classFqn = safe(classFqn);
            methodName = safe(methodName);
            modifiers = modifiers == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(modifiers));
            annotations = annotations == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(annotations));
            sourceFile = normalizePath(sourceFile);
            signature = safe(signature);
        }
    }

    /** Structural descriptor for a candidate Spring bean class. */
    public record BeanClassInfo(
            String classFqn,
            Set<String> classModifiers,
            Set<String> classAnnotations,
            boolean springBean,
            List<MethodInfo> methods,
            String sourceFile,
            int line,
            Set<String> implementedInterfaces,
            Set<String> concreteClassInjectionSites) {
        public BeanClassInfo(
                String classFqn,
                Set<String> classModifiers,
                Set<String> classAnnotations,
                boolean springBean,
                List<MethodInfo> methods,
                String sourceFile,
                int line) {
            this(classFqn, classModifiers, classAnnotations, springBean, methods, sourceFile, line,
                    Set.of(), Set.of());
        }

        public BeanClassInfo {
            classFqn = safe(classFqn);
            classModifiers = classModifiers == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(classModifiers));
            classAnnotations = classAnnotations == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(classAnnotations));
            methods = methods == null ? List.of() : List.copyOf(methods);
            sourceFile = normalizePath(sourceFile);
            implementedInterfaces = implementedInterfaces == null
                    ? Set.of()
                    : Collections.unmodifiableSet(new TreeSet<>(implementedInterfaces));
            concreteClassInjectionSites = concreteClassInjectionSites == null
                    ? Set.of()
                    : Collections.unmodifiableSet(new TreeSet<>(concreteClassInjectionSites));
        }
    }

    /** Intra-class method invocation ({@code this.m()} or implicit {@code m()}). */
    public record IntraClassCall(
            String classFqn,
            String callerMethod,
            String targetMethod,
            boolean directSelfReceiver,
            String sourceFile,
            int line,
            String callerSignature,
            String targetSignature) {
        public IntraClassCall(
                String classFqn,
                String callerMethod,
                String targetMethod,
                boolean directSelfReceiver,
                String sourceFile,
                int line) {
            this(classFqn, callerMethod, targetMethod, directSelfReceiver, sourceFile, line, "", "");
        }

        public IntraClassCall {
            classFqn = safe(classFqn);
            callerMethod = safe(callerMethod);
            targetMethod = safe(targetMethod);
            sourceFile = normalizePath(sourceFile);
            callerSignature = safe(callerSignature);
            targetSignature = safe(targetSignature);
        }
    }

    public record Result(
            ContentDigest identity,
            List<ProxyTrapFinding> findings,
            List<CapabilityGapRecord> gaps) {
        private static final Result EMPTY = new Result(
                IngestionEvidence.digest(List.of(PROVIDER, "empty")), List.of(), List.of());

        public Result {
            identity = Objects.requireNonNull(identity, "identity");
            findings = findings == null ? List.of() : findings.stream().sorted().distinct().toList();
            gaps = gaps == null ? List.of() : gaps.stream().sorted().distinct().toList();
        }

        public static Result empty() {
            return EMPTY;
        }

        public List<ProxyTrapFinding> selfInvocationFindings() {
            return findingsByRule(RULE_SELF_INVOCATION_BYPASS);
        }

        public List<ProxyTrapFinding> cglibPrivateFinalFindings() {
            return findingsByRule(RULE_CGLIB_PRIVATE_FINAL_TRAP);
        }

        public List<ProxyTrapFinding> jdkDynamicProxyTypeFindings() {
            return findingsByRule(RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP);
        }

        public List<ProxyTrapFinding> findingsByRule(String ruleId) {
            return findings.stream().filter(f -> f.ruleId().equals(ruleId)).toList();
        }
    }

    private SpringProxyTrapDetector() {}

    /**
     * Runs both static proxy trap detectors over {@link SpringSourceEvidence} and matched
     * {@link SpringAopMetadataExtractor.Result}.
     */
    public static Result detect(
            SpringSourceEvidence source,
            SpringAopMetadataExtractor.Result aopResult) {
        return detect(source, aopResult, Set.of());
    }

    /**
     * Runs both static proxy trap detectors over {@link SpringSourceEvidence}, matched AOP edges,
     * and optional XML-declared bean class FQNs.
     */
    public static Result detect(
            SpringSourceEvidence source,
            SpringAopMetadataExtractor.Result aopResult,
            Set<String> extraBeanClassFqns) {
        return detect(source, aopResult, extraBeanClassFqns, null);
    }

    /**
     * Runs static proxy trap detectors over {@link SpringSourceEvidence}, matched AOP edges,
     * optional XML-declared bean class FQNs, and optional {@link ConfigDataIngestion.Result}
     * ({@code application.yml}/{@code .properties}) for SAT-backed proxy mode inference.
     */
    public static Result detect(
            SpringSourceEvidence source,
            SpringAopMetadataExtractor.Result aopResult,
            Set<String> extraBeanClassFqns,
            ConfigDataIngestion.Result configData) {
        Objects.requireNonNull(source, "source");
        var snapshot = source.manifest().snapshot().identity();
        var docPaths = new HashMap<com.evolution.analysis.contract.identity.SourceDocumentIdentity, String>();
        for (var doc : source.manifest().snapshot().documents()) {
            docPaths.put(doc.identity(), normalizePath(doc.path()));
        }

        var memberNamesById = new HashMap<EntityIdentity, String>();
        var memberStaticById = new HashMap<EntityIdentity, Boolean>();
        for (var md : source.frontend().memberDeclarations()) {
            memberNamesById.putIfAbsent(md.member(), md.name());
            memberStaticById.putIfAbsent(md.member(), md.staticMember());
        }
        var lombokInjectedFields = new HashSet<EntityIdentity>();
        for (var cand : source.frontend().constructorCandidates()) {
            lombokInjectedFields.add(cand.field());
        }

        // Index parameter -> callable (from java.has-parameter) and parameter types for overload-safe signatures
        var paramToCallable = new HashMap<EntityIdentity, EntityIdentity>();
        var paramsByCallable = new HashMap<EntityIdentity, List<EntityIdentity>>();
        var implementedByClass = new HashMap<String, Set<String>>();
        for (var rel : source.relationships()) {
            String rKind = rel.kind().value();
            if ("java.implements".equals(rKind)
                    && rel.target() instanceof RelationshipTarget.Resolved rt) {
                String srcFqn = source.typeName(rel.source());
                String ifaceFqn = source.typeName(rt.target());
                if (srcFqn != null && ifaceFqn != null && !SPRING_IGNORED_PROXY_INTERFACES.contains(ifaceFqn)) {
                    implementedByClass.computeIfAbsent(srcFqn, k -> new TreeSet<>()).add(ifaceFqn);
                }
            } else if ("java.has-parameter".equals(rKind)
                    && rel.target() instanceof RelationshipTarget.Resolved rt) {
                paramToCallable.put(rel.source(), rt.target());
                paramsByCallable.computeIfAbsent(rt.target(), ignored -> new ArrayList<>()).add(rel.source());
            }
        }
        var paramTypeByParamId = new HashMap<EntityIdentity, String>();
        for (var tu : source.frontend().types()) {
            if ("java.parameter-type".equals(tu.role().value()) && tu.owner().isPresent()) {
                String tName = tu.type().target().map(source::typeName).orElse(tu.type().spelling());
                if (tName != null && !tName.isBlank()) {
                    paramTypeByParamId.putIfAbsent(tu.owner().orElseThrow(), tName);
                }
            }
        }

        // Pre-pass: identify Spring bean classes and test classes so concreteClassInjectionSites filters strictly to true DI sites
        var beanClassFqns = new HashSet<String>();
        var testClassFqns = new HashSet<String>();
        var constructorCountByClass = new HashMap<String, Integer>();
        var enclosingTypeByMember = new HashMap<EntityIdentity, String>();
        for (DeclarationRecord decl : source.declarations().values()) {
            if (decl.entity().origin() != EntityOrigin.PROJECT || decl.entity().kind() != EntityKind.TYPE) {
                continue;
            }
            EntityIdentity typeId = decl.entity().identity();
            String classFqn = source.typeName(typeId);
            if (classFqn == null || classFqn.isBlank()) continue;
            var classAnns = collectAnnotations(source.annotations(typeId));
            String file = decl.entity().declaration().map(sp -> docPaths.getOrDefault(sp.document(), "")).orElse("");
            boolean isTestClass = isTestFilePath(file) || hasAny(classAnns, TEST_CLASS_ANNOTATIONS);
            boolean isBean = hasAny(classAnns, SPRING_BEAN_STEREOTYPES)
                    || (extraBeanClassFqns != null && extraBeanClassFqns.contains(classFqn))
                    || (aopResult != null && aopResult.isClassProxied(classFqn));
            int ctorCount = 0;
            for (EntityIdentity memberId : source.declaredMembers(typeId)) {
                enclosingTypeByMember.put(memberId, classFqn);
                DeclarationRecord mDecl = source.declarations().get(memberId);
                if (mDecl == null) continue;
                var mAnns = collectAnnotations(source.annotations(memberId));
                if (hasAny(mAnns, TEST_METHOD_ANNOTATIONS)) {
                    isTestClass = true;
                }
                if (mDecl.entity().kind() == EntityKind.CONSTRUCTOR) {
                    ctorCount++;
                } else if (mDecl.entity().kind() == EntityKind.METHOD) {
                    if (hasProxyTriggerAnnotation(mAnns)
                            || hasRequestMappingAnnotation(mAnns)
                            || hasAny(mAnns, Set.of("org.springframework.context.annotation.Bean", "Bean"))) {
                        isBean = true;
                    }
                }
            }
            constructorCountByClass.put(classFqn, ctorCount);
            if (isTestClass) {
                testClassFqns.add(classFqn);
            }
            if (isBean && !isTestClass) {
                beanClassFqns.add(classFqn);
            }
        }

        // Strict DI-site filtering: ONLY @Autowired/@Inject/@Resource fields, Lombok constructor fields on beans,
        // constructor DI params on beans, or @Autowired/@Inject/@Resource/@Bean method params (never import/new/instanceof/static/test).
        var concreteSitesByBeanClass = new HashMap<String, Set<String>>();
        for (var tu : source.frontend().types()) {
            if (tu.owner().isEmpty()
                    || tu.type().kind() != JavaType.Kind.DECLARED
                    || tu.type().target().isEmpty()) {
                continue;
            }
            String role = tu.role().value();
            if (!"java.field-type".equals(role) && !"java.parameter-type".equals(role)) {
                continue;
            }
            String siteFile = docPaths.getOrDefault(tu.span().document(), "");
            if (isTestFilePath(siteFile)) {
                continue;
            }
            String targetFqn = source.typeName(tu.type().target().orElseThrow());
            if (targetFqn == null || implementedByClass.getOrDefault(targetFqn, Set.of()).isEmpty()) {
                continue;
            }

            EntityIdentity ownerId = tu.owner().orElseThrow();
            String ownerClass = null;
            boolean isValidDiSite = false;

            if ("java.field-type".equals(role)) {
                DeclarationRecord fieldDecl = source.declarations().get(ownerId);
                if (fieldDecl != null && fieldDecl.entity().kind() == EntityKind.FIELD) {
                    boolean isStatic = memberStaticById.getOrDefault(ownerId, false)
                            || extractModifiers(fieldDecl.spelling(), source.annotations(ownerId)).contains("static");
                    if (!isStatic) {
                        ownerClass = enclosingTypeByMember.get(ownerId);
                        if (ownerClass == null) {
                            ownerClass = source.owner(ownerId).map(source::typeName).orElse(null);
                        }
                        if (ownerClass != null && !testClassFqns.contains(ownerClass)) {
                            var fieldAnns = collectAnnotations(source.annotations(ownerId));
                            isValidDiSite = hasAny(fieldAnns, DI_INJECTION_ANNOTATIONS)
                                    || (lombokInjectedFields.contains(ownerId) && beanClassFqns.contains(ownerClass));
                        }
                    }
                }
            } else {
                EntityIdentity callableId = paramToCallable.getOrDefault(ownerId,
                        source.owner(ownerId).orElse(null));
                if (callableId != null) {
                    DeclarationRecord callableDecl = source.declarations().get(callableId);
                    if (callableDecl != null) {
                        ownerClass = enclosingTypeByMember.get(callableId);
                        if (ownerClass == null) {
                            ownerClass = source.owner(callableId).map(source::typeName).orElse(null);
                        }
                        if (ownerClass != null && !testClassFqns.contains(ownerClass)) {
                            var callableAnns = collectAnnotations(source.annotations(callableId));
                            if (callableDecl.entity().kind() == EntityKind.CONSTRUCTOR) {
                                int ctorCount = constructorCountByClass.getOrDefault(ownerClass, 0);
                                isValidDiSite = beanClassFqns.contains(ownerClass)
                                        && (hasAny(callableAnns, DI_INJECTION_ANNOTATIONS) || ctorCount == 1);
                            } else if (callableDecl.entity().kind() == EntityKind.METHOD) {
                                boolean isBeanFactory = hasAny(callableAnns,
                                        Set.of("org.springframework.context.annotation.Bean", "Bean"));
                                boolean isStatic = memberStaticById.getOrDefault(callableId, false)
                                        || extractModifiers(callableDecl.spelling(), source.annotations(callableId)).contains("static");
                                isValidDiSite = isBeanFactory
                                        || (!isStatic && hasAny(callableAnns, DI_INJECTION_ANNOTATIONS));
                            }
                        }
                    }
                }
            }

            if (isValidDiSite && ownerClass != null && !ownerClass.equals(targetFqn)) {
                String site = (siteFile.isEmpty() ? ownerClass : siteFile) + ":" + tu.span().startLine();
                concreteSitesByBeanClass.computeIfAbsent(targetFqn, k -> new TreeSet<>()).add(site);
            }
        }

        ProxyModeAnalysis modeAnalysis = inferProxyModeAnalysis(source, configData);
        ProxyModeTruth inferredProxyMode = modeAnalysis.truth();

        var classes = new ArrayList<BeanClassInfo>();
        var methodInfoById = new HashMap<EntityIdentity, MethodInfo>();
        var typeSpans = new ArrayList<TypeSpanEntry>();
        var methodSpans = new ArrayList<MethodSpanEntry>();

        // Index project method declarations by enclosing document for --build=off span fallback
        var projectMethodsByDoc = new HashMap<com.evolution.analysis.contract.identity.SourceDocumentIdentity, List<DeclarationRecord>>();
        for (DeclarationRecord decl : source.declarations().values()) {
            if (decl.entity().origin() == EntityOrigin.PROJECT
                    && decl.entity().kind() == EntityKind.METHOD
                    && decl.entity().declaration().isPresent()) {
                projectMethodsByDoc
                        .computeIfAbsent(decl.entity().declaration().orElseThrow().document(), k -> new ArrayList<>())
                        .add(decl);
            }
        }

        for (DeclarationRecord decl : source.declarations().values()) {
            if (decl.entity().origin() != EntityOrigin.PROJECT || decl.entity().kind() != EntityKind.TYPE) {
                continue;
            }
            EntityIdentity typeId = decl.entity().identity();
            String classFqn = source.typeName(typeId);
            if (classFqn == null || classFqn.isBlank()) continue;

            var classAnns = collectAnnotations(source.annotations(typeId));
            var classMods = extractModifiers(decl.spelling(), source.annotations(typeId));
            var typeSpanOpt = decl.entity().declaration();
            String file = typeSpanOpt.map(sp -> docPaths.getOrDefault(sp.document(), "")).orElse("");
            int line = typeSpanOpt.map(sp -> sp.startLine()).orElse(1);
            typeSpanOpt.ifPresent(sp -> typeSpans.add(new TypeSpanEntry(classFqn, sp)));

            boolean isBean = beanClassFqns.contains(classFqn)
                    || hasAny(classAnns, SPRING_BEAN_STEREOTYPES)
                    || (extraBeanClassFqns != null && extraBeanClassFqns.contains(classFqn))
                    || (aopResult != null && aopResult.isClassProxied(classFqn));

            var memberIds = new LinkedHashSet<EntityIdentity>(source.declaredMembers(typeId));
            if (typeSpanOpt.isPresent()) {
                var tSpan = typeSpanOpt.orElseThrow();
                for (DeclarationRecord mDecl : projectMethodsByDoc.getOrDefault(tSpan.document(), List.of())) {
                    var mSpan = mDecl.entity().declaration().orElseThrow();
                    if (containsSpan(tSpan, mSpan)) {
                        memberIds.add(mDecl.entity().identity());
                    }
                }
            }

            var methods = new ArrayList<MethodInfo>();
            for (EntityIdentity memberId : memberIds) {
                DeclarationRecord mDecl = source.declarations().get(memberId);
                if (mDecl == null || mDecl.entity().kind() != EntityKind.METHOD) continue;
                var mAnns = collectAnnotations(source.annotations(memberId));
                var mMods = extractModifiers(mDecl.spelling(), source.annotations(memberId));
                String mName = memberNamesById.getOrDefault(memberId, extractSimpleMethodName(mDecl));
                String mSig = buildMethodSignature(mName, memberId, mDecl, paramsByCallable, paramTypeByParamId);
                var mSpanOpt = mDecl.entity().declaration();
                int mLine = mSpanOpt.map(sp -> sp.startLine()).orElse(line);
                if (hasProxyTriggerAnnotation(mAnns) || hasRequestMappingAnnotation(mAnns)) {
                    isBean = true;
                }
                var mi = new MethodInfo(classFqn, mName, mMods, mAnns, file, mLine, mSig);
                methods.add(mi);
                methodInfoById.put(memberId, mi);
                mSpanOpt.ifPresent(sp -> methodSpans.add(new MethodSpanEntry(classFqn, mName, mSig, sp)));
            }
            classes.add(new BeanClassInfo(
                    classFqn, classMods, classAnns, isBean, methods, file, line,
                    implementedByClass.getOrDefault(classFqn, Set.of()),
                    concreteSitesByBeanClass.getOrDefault(classFqn, Set.of())));
        }

        var seenMethodSpans = new HashSet<com.evolution.analysis.contract.source.SourceSpan>();
        for (MethodSpanEntry mse : methodSpans) {
            seenMethodSpans.add(mse.span());
        }
        // Passive --build=off fallback: also index enclosing method spans from unmapped java.declares
        // observations (e.g. methods whose parameter types are unresolved when Spring JARs are absent)
        // so callerMethod attribution remains exact instead of falling back to <init>.
        for (ObservationRecord obs : source.frontend().observations()) {
            if (!"java.declares".equals(obs.category().value()) || obs.span().isEmpty()) continue;
            var declSpan = obs.span().orElseThrow();
            if (seenMethodSpans.contains(declSpan)) continue;
            String enclosingType = findInnermostEnclosingType(declSpan, typeSpans);
            if (enclosingType == null) continue;
            String mName = extractMethodNameFromDeclarationHeader(obs.reference(), enclosingType);
            if (!mName.isEmpty() && seenMethodSpans.add(declSpan)) {
                methodSpans.add(new MethodSpanEntry(enclosingType, mName, "", declSpan));
            }
        }

        // Index ObservationRecord references by mapped occurrence identity so we distinguish
        // direct intra-class self-invocations (this.m() / m()) from self-injected proxy calls (self.m()).
        var callRefByOcc = new HashMap<com.evolution.analysis.contract.identity.OccurrenceIdentity, String>();
        var resolvedOccIds = new HashSet<com.evolution.analysis.contract.identity.OccurrenceIdentity>();
        for (ObservationRecord obs : source.frontend().observations()) {
            if ("java.calls".equals(obs.category().value()) && obs.mappedOccurrence().isPresent()) {
                callRefByOcc.put(obs.mappedOccurrence().orElseThrow(), obs.reference());
            }
        }

        var intraCalls = new ArrayList<IntraClassCall>();
        var seenCallKeys = new HashSet<String>();
        for (RelationshipOccurrence occ : source.frontend().occurrences()) {
            if (occ.status() != SemanticStatus.RESOLVED
                    || !"java.calls".equals(occ.relationship().kind().value())
                    || !(occ.relationship().target() instanceof RelationshipTarget.Resolved resolved)) {
                continue;
            }
            resolvedOccIds.add(occ.identity());
            EntityIdentity callerId = occ.relationship().source();
            EntityIdentity targetId = resolved.target();
            MethodInfo callerInfo = methodInfoById.get(callerId);
            MethodInfo targetInfo = methodInfoById.get(targetId);
            if (callerInfo == null || targetInfo == null) continue;
            if (!callerInfo.classFqn().equals(targetInfo.classFqn())) continue;

            String refText = callRefByOcc.getOrDefault(occ.identity(), "");
            boolean directSelf = isDirectSelfInvocationReference(refText, targetInfo.methodName());
            String file = docPaths.getOrDefault(occ.span().document(), callerInfo.sourceFile());
            String callKey = callerInfo.classFqn() + "|" + callerInfo.signature() + "|"
                    + targetInfo.signature() + "|" + occ.span().startLine();
            if (seenCallKeys.add(callKey)) {
                intraCalls.add(new IntraClassCall(
                        callerInfo.classFqn(),
                        callerInfo.methodName(),
                        targetInfo.methodName(),
                        directSelf,
                        file,
                        occ.span().startLine(),
                        callerInfo.signature(),
                        targetInfo.signature()));
            }
        }

        // Passive --build=off fallback: recover intra-class direct self-invocations (this.m() / m())
        // from java.calls observations whose caller or call attribution remained unresolved due to absent JARs.
        var methodNamesByClass = new HashMap<String, Set<String>>();
        for (BeanClassInfo cls : classes) {
            var set = new HashSet<String>();
            for (MethodInfo mi : cls.methods()) set.add(mi.methodName());
            methodNamesByClass.put(cls.classFqn(), set);
        }
        for (ObservationRecord obs : source.frontend().observations()) {
            if (!"java.calls".equals(obs.category().value()) || obs.span().isEmpty()) continue;
            if (obs.mappedOccurrence().filter(resolvedOccIds::contains).isPresent()) continue;
            String targetName = extractDirectSelfTargetMethodName(obs.reference());
            if (targetName.isEmpty()) continue;
            var callSpan = obs.span().orElseThrow();
            MethodSpanEntry enclosingMethod = findInnermostEnclosingMethod(callSpan, methodSpans);
            String classFqn = enclosingMethod != null ? enclosingMethod.classFqn()
                    : findInnermostEnclosingType(callSpan, typeSpans);
            if (classFqn == null || !methodNamesByClass.getOrDefault(classFqn, Set.of()).contains(targetName)) {
                continue;
            }
            String callerName = enclosingMethod != null ? enclosingMethod.methodName() : "<init>";
            String callerSig = enclosingMethod != null ? enclosingMethod.signature() : "";
            String file = docPaths.getOrDefault(callSpan.document(), "");
            String callKey = classFqn + "|" + (callerSig.isEmpty() ? callerName : callerSig) + "|" + targetName + "|" + callSpan.startLine();
            if (seenCallKeys.add(callKey)) {
                intraCalls.add(new IntraClassCall(
                        classFqn, callerName, targetName, true, file, callSpan.startLine(), callerSig, ""));
            }
        }

        return detectVariabilityAware(
                snapshot, classes, intraCalls, aopResult, inferredProxyMode, modeAnalysis.aspectJWeavedConcerns());
    }

    /**
     * Infers SAT-backed variability truth on {@code spring.aop.proxy-target-class} using
     * {@link IncrementalCdclReasoner}, {@link ConfigDataIngestion.Result}, and
     * {@code @Profile}/{@code @Conditional*} guards on {@code @Enable*} configurations.
     */
    public static ProxyModeTruth inferProxyModeTruth(
            SpringSourceEvidence source,
            ConfigDataIngestion.Result configData) {
        return inferProxyModeAnalysis(source, configData).truth();
    }

    private record ProxyModeAnalysis(ProxyModeTruth truth, Set<String> aspectJWeavedConcerns) {}

    private static ProxyModeAnalysis inferProxyModeAnalysis(
            SpringSourceEvidence source,
            ConfigDataIngestion.Result configData) {
        boolean hasSpringBoot = false;
        if (source.framework().artifacts() != null) {
            for (var art : source.framework().artifacts()) {
                String coord = (art.groupId() + ":" + art.artifactId()).toLowerCase(Locale.ROOT);
                if (coord.contains("spring-boot")) {
                    hasSpringBoot = true;
                    break;
                }
            }
        }

        var unconditionalOverrides = new ArrayList<Boolean>();
        var conditionalOverrides = new ArrayList<Map.Entry<SymbolicConfiguration.Formula, Boolean>>();
        var aspectJWeavedConcerns = new TreeSet<String>();
        boolean sawEnableProxy = false;

        for (DeclarationRecord decl : source.declarations().values()) {
            if (decl.entity().origin() != EntityOrigin.PROJECT || decl.entity().kind() != EntityKind.TYPE) {
                continue;
            }
            EntityIdentity typeId = decl.entity().identity();
            String classFqn = safe(source.typeName(typeId));
            var anns = source.annotations(typeId);
            for (var ann : anns) {
                String name = ann.name().orElse("");
                String simple = simpleName(name);
                if ("SpringBootApplication".equals(simple) || "EnableAutoConfiguration".equals(simple)) {
                    hasSpringBoot = true;
                }
            }

            SymbolicConfiguration.Formula classGuard = buildEnclosingClassGuardFormula(classFqn, anns);
            boolean classUnguarded = classGuard == SymbolicConfiguration.TRUE;

            for (var ann : anns) {
                String name = ann.name().orElse("");
                String simple = simpleName(name);
                String concern = switch (simple) {
                    case "EnableTransactionManagement" -> "TRANSACTIONAL";
                    case "EnableCaching" -> "CACHING";
                    case "EnableAsync" -> "ASYNC";
                    case "EnableAspectJAutoProxy" -> "ASPECTJ_AUTO_PROXY";
                    default -> "";
                };
                if (concern.isEmpty()) {
                    continue;
                }
                sawEnableProxy = true;
                Boolean ptc = parseProxyTargetClassFlag(ann.use().spelling());
                boolean aspectJMode = parseAspectJAdviceMode(ann.use().spelling());
                if (aspectJMode && classUnguarded && !"ASPECTJ_AUTO_PROXY".equals(concern)) {
                    aspectJWeavedConcerns.add(concern);
                }
                if (ptc != null) {
                    if (classUnguarded) {
                        unconditionalOverrides.add(ptc);
                    } else {
                        conditionalOverrides.add(Map.entry(classGuard, ptc));
                    }
                }
            }
        }

        if (configData != null) {
            boolean sawDocProp = false;
            for (var doc : configData.documents()) {
                String rawVal = doc.properties().get("spring.aop.proxy-target-class");
                if (rawVal == null) {
                    continue;
                }
                String norm = rawVal.trim().toLowerCase(Locale.ROOT);
                if (!"true".equals(norm) && !"false".equals(norm)) {
                    continue;
                }
                sawDocProp = true;
                boolean val = "true".equals(norm);
                SymbolicConfiguration.Formula docGuard = buildConfigDocGuardFormula(doc);
                if (docGuard == SymbolicConfiguration.TRUE) {
                    unconditionalOverrides.add(val);
                } else {
                    conditionalOverrides.add(Map.entry(docGuard, val));
                }
            }
            if (!sawDocProp) {
                String rawVal = configData.properties().get("spring.aop.proxy-target-class");
                if (rawVal != null) {
                    String norm = rawVal.trim().toLowerCase(Locale.ROOT);
                    if ("true".equals(norm)) {
                        unconditionalOverrides.add(true);
                    } else if ("false".equals(norm)) {
                        unconditionalOverrides.add(false);
                    }
                }
            }
        }

        SymbolicConfiguration.Formula cglibActive;
        if (!hasSpringBoot && !sawEnableProxy && unconditionalOverrides.isEmpty() && conditionalOverrides.isEmpty()) {
            // Unconstrained proxy mode (no Boot & no @Enable* / config): preserve MAY_BOTH_MODES
            cglibActive = SymbolicConfiguration.variable("aop:proxy-target-class");
        } else {
            cglibActive = hasSpringBoot ? SymbolicConfiguration.TRUE : SymbolicConfiguration.FALSE;
            for (boolean val : unconditionalOverrides) {
                cglibActive = val ? SymbolicConfiguration.TRUE : SymbolicConfiguration.FALSE;
            }
            for (var entry : conditionalOverrides) {
                SymbolicConfiguration.Formula guard = entry.getKey();
                cglibActive = entry.getValue()
                        ? SymbolicConfiguration.or(guard, cglibActive)
                        : SymbolicConfiguration.and(SymbolicConfiguration.not(guard), cglibActive);
            }
        }

        var limits = SymbolicConfiguration.Limits.defaults();
        boolean canCglib = IncrementalCdclReasoner.INSTANCE.solve(
                new SymbolicConfiguration.Query(cglibActive, limits))
                .status() != ConfigurationReasoner.Satisfiability.UNSATISFIABLE;
        boolean canJdk = IncrementalCdclReasoner.INSTANCE.solve(
                new SymbolicConfiguration.Query(SymbolicConfiguration.not(cglibActive), limits))
                .status() != ConfigurationReasoner.Satisfiability.UNSATISFIABLE;

        ProxyModeTruth truth;
        if (canCglib && !canJdk) {
            truth = ProxyModeTruth.MUST_CGLIB;
        } else if (!canCglib && canJdk) {
            truth = ProxyModeTruth.MUST_JDK_PROXY;
        } else {
            truth = ProxyModeTruth.MAY_BOTH_MODES;
        }
        return new ProxyModeAnalysis(truth, Collections.unmodifiableSet(aspectJWeavedConcerns));
    }

    private static SymbolicConfiguration.Formula buildConfigDocGuardFormula(ConfigDataIngestion.Document doc) {
        String rawProfile = doc.profile().orElse("").trim();
        if (rawProfile.isEmpty()) {
            rawProfile = doc.properties().getOrDefault("spring.config.activate.on-profile", "").trim();
        }
        if (rawProfile.isEmpty()) {
            rawProfile = doc.properties().getOrDefault("spring.profiles", "").trim();
        }
        if (rawProfile.isEmpty()) {
            return SymbolicConfiguration.TRUE;
        }
        return parseProfileExpressionFormula(rawProfile);
    }

    private static SymbolicConfiguration.Formula buildEnclosingClassGuardFormula(
            String classFqn,
            List<SpringSourceEvidence.Annotation> anns) {
        var clauses = new ArrayList<SymbolicConfiguration.Formula>();
        for (var ann : anns) {
            String simple = simpleName(ann.name().orElse(""));
            String sp = ann.use().spelling();
            if ("Profile".equals(simple)) {
                var profileChoices = new ArrayList<SymbolicConfiguration.Formula>();
                try {
                    var attrs = LiteralConditionAnnotation.parse(sp);
                    if (attrs.get("value") instanceof LiteralConditionAnnotation.Strings strs) {
                        for (String p : strs.values()) {
                            profileChoices.add(parseProfileExpressionFormula(p));
                        }
                    }
                } catch (RuntimeException ignored) {
                    Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(sp);
                    while (m.find()) {
                        profileChoices.add(parseProfileExpressionFormula(m.group(1)));
                    }
                }
                if (!profileChoices.isEmpty()) {
                    clauses.add(profileChoices.size() == 1
                            ? profileChoices.getFirst()
                            : SymbolicConfiguration.or(profileChoices));
                }
            } else if ("ConditionalOnProperty".equals(simple)) {
                try {
                    var attrs = LiteralConditionAnnotation.parse(sp);
                    String prefix = attrs.get("prefix") instanceof LiteralConditionAnnotation.Strings s && !s.values().isEmpty()
                            ? s.values().getFirst().trim() : "";
                    List<String> names = attrs.get("name") instanceof LiteralConditionAnnotation.Strings s ? s.values()
                            : (attrs.get("value") instanceof LiteralConditionAnnotation.Strings sv ? sv.values() : List.of());
                    String having = attrs.get("havingValue") instanceof LiteralConditionAnnotation.Strings s && !s.values().isEmpty()
                            ? s.values().getFirst() : "true";
                    for (String n : names) {
                        String key = prefix.isEmpty() ? n : (prefix + "." + n);
                        clauses.add(SymbolicConfiguration.variable("prop:" + key + "=" + having));
                    }
                } catch (RuntimeException ignored) {
                    clauses.add(SymbolicConfiguration.variable("cond:" + classFqn + "#ConditionalOnProperty"));
                }
            } else if (simple.startsWith("Conditional")) {
                clauses.add(SymbolicConfiguration.variable("cond:" + classFqn + "#" + simple));
            }
        }
        return clauses.isEmpty() ? SymbolicConfiguration.TRUE
                : (clauses.size() == 1 ? clauses.getFirst() : SymbolicConfiguration.and(clauses));
    }

    private static SymbolicConfiguration.Formula parseProfileExpressionFormula(String rawExpr) {
        if (rawExpr == null || rawExpr.isBlank()) {
            return SymbolicConfiguration.TRUE;
        }
        String s = rawExpr.trim();
        if (s.contains(",") && !s.contains("|") && !s.contains("&")) {
            var parts = new ArrayList<SymbolicConfiguration.Formula>();
            for (String p : s.split(",")) {
                if (!p.isBlank()) {
                    parts.add(parseProfileExpressionFormula(p));
                }
            }
            return parts.isEmpty() ? SymbolicConfiguration.TRUE
                    : (parts.size() == 1 ? parts.getFirst() : SymbolicConfiguration.or(parts));
        }
        while (s.startsWith("(") && s.endsWith(")") && matchingParens(s)) {
            s = s.substring(1, s.length() - 1).trim();
        }
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (depth == 0 && c == '|') {
                return SymbolicConfiguration.or(
                        parseProfileExpressionFormula(s.substring(0, i)),
                        parseProfileExpressionFormula(s.substring(i + 1)));
            }
        }
        depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (depth == 0 && c == '&') {
                return SymbolicConfiguration.and(
                        parseProfileExpressionFormula(s.substring(0, i)),
                        parseProfileExpressionFormula(s.substring(i + 1)));
            }
        }
        if (s.startsWith("!")) {
            return SymbolicConfiguration.not(parseProfileExpressionFormula(s.substring(1)));
        }
        return SymbolicConfiguration.variable("profile:" + s);
    }

    private static boolean matchingParens(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '(') depth++;
            else if (s.charAt(i) == ')') depth--;
            if (depth == 0 && i < s.length() - 1) return false;
        }
        return depth == 0;
    }

    private static Boolean parseProxyTargetClassFlag(String spelling) {
        if (spelling == null || spelling.isBlank()) return null;
        try {
            var attrs = LiteralConditionAnnotation.parse(spelling);
            if (attrs.get("proxyTargetClass") instanceof LiteralConditionAnnotation.Bool b) {
                return b.value();
            }
        } catch (RuntimeException ignored) {
        }
        String compact = spelling.replaceAll("\\s+", "");
        if (compact.contains("proxyTargetClass=false")) return Boolean.FALSE;
        if (compact.contains("proxyTargetClass=true")) return Boolean.TRUE;
        return null;
    }

    private static boolean parseAspectJAdviceMode(String spelling) {
        if (spelling == null || spelling.isBlank()) return false;
        try {
            var attrs = LiteralConditionAnnotation.parse(spelling);
            if (attrs.get("mode") instanceof LiteralConditionAnnotation.Enums e) {
                return e.names().stream().anyMatch(n -> n.endsWith("ASPECTJ"));
            }
        } catch (RuntimeException ignored) {
        }
        return spelling.replaceAll("\\s+", "").contains("ASPECTJ");
    }

    private static String buildMethodSignature(
            String methodName,
            EntityIdentity memberId,
            DeclarationRecord mDecl,
            Map<EntityIdentity, List<EntityIdentity>> paramsByCallable,
            Map<EntityIdentity, String> paramTypeByParamId) {
        var params = paramsByCallable.get(memberId);
        if (params != null && !params.isEmpty()) {
            var types = new ArrayList<String>(params.size());
            for (EntityIdentity pId : params) {
                types.add(paramTypeByParamId.getOrDefault(pId, "?"));
            }
            return methodName + "(" + String.join(",", types) + ")";
        }
        String sp = mDecl.spelling();
        int open = sp.indexOf('(');
        int close = open >= 0 ? sp.indexOf(')', open + 1) : -1;
        if (open >= 0 && close > open) {
            String inside = sp.substring(open + 1, close).trim();
            if (inside.isEmpty()) {
                return methodName + "()";
            }
            return methodName + "(" + inside.replaceAll("\\s+", " ") + ")";
        }
        return methodName + "()";
    }

    private static boolean isTestFilePath(String path) {
        if (path == null || path.isEmpty()) return false;
        String norm = path.replace('\\', '/');
        return norm.startsWith("src/test/") || norm.contains("/src/test/");
    }

    private record TypeSpanEntry(String classFqn, com.evolution.analysis.contract.source.SourceSpan span) {}
    private record MethodSpanEntry(String classFqn, String methodName, String signature, com.evolution.analysis.contract.source.SourceSpan span) {}

    private static boolean containsSpan(
            com.evolution.analysis.contract.source.SourceSpan outer,
            com.evolution.analysis.contract.source.SourceSpan inner) {
        if (!outer.document().equals(inner.document())) return false;
        boolean startsOk = outer.startLine() < inner.startLine()
                || (outer.startLine() == inner.startLine() && outer.startColumn() <= inner.startColumn());
        boolean endsOk = inner.endLine() < outer.endLine()
                || (inner.endLine() == outer.endLine() && inner.endColumn() <= outer.endColumn());
        return startsOk && endsOk;
    }

    private static MethodSpanEntry findInnermostEnclosingMethod(
            com.evolution.analysis.contract.source.SourceSpan callSpan,
            List<MethodSpanEntry> methods) {
        MethodSpanEntry best = null;
        int bestLines = Integer.MAX_VALUE;
        for (MethodSpanEntry m : methods) {
            if (containsSpan(m.span(), callSpan)) {
                int len = m.span().endLine() - m.span().startLine();
                if (len < bestLines) {
                    bestLines = len;
                    best = m;
                }
            }
        }
        return best;
    }

    private static String findInnermostEnclosingType(
            com.evolution.analysis.contract.source.SourceSpan callSpan,
            List<TypeSpanEntry> types) {
        String best = null;
        int bestLines = Integer.MAX_VALUE;
        for (TypeSpanEntry t : types) {
            if (containsSpan(t.span(), callSpan)) {
                int len = t.span().endLine() - t.span().startLine();
                if (len < bestLines) {
                    bestLines = len;
                    best = t.classFqn();
                }
            }
        }
        return best;
    }

    private static String extractMethodNameFromDeclarationHeader(String ref, String enclosingTypeFqn) {
        if (ref == null || ref.isBlank()) return "";
        int i = 0;
        int n = ref.length();
        // Skip leading whitespace, comments, and annotations (@Name or @Name(...))
        while (i < n) {
            while (i < n && Character.isWhitespace(ref.charAt(i))) i++;
            if (i + 1 < n && ref.charAt(i) == '/' && ref.charAt(i + 1) == '/') {
                int nl = ref.indexOf('\n', i + 2);
                i = nl < 0 ? n : nl + 1;
                continue;
            }
            if (i + 1 < n && ref.charAt(i) == '/' && ref.charAt(i + 1) == '*') {
                int end = ref.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            if (i < n && ref.charAt(i) == '@') {
                // Reject @interface type declarations
                if (ref.startsWith("@interface", i)) return "";
                i++;
                while (i < n && (Character.isJavaIdentifierPart(ref.charAt(i)) || ref.charAt(i) == '.')) i++;
                while (i < n && Character.isWhitespace(ref.charAt(i))) i++;
                if (i < n && ref.charAt(i) == '(') {
                    int depth = 0;
                    boolean inStr = false;
                    char quote = 0;
                    while (i < n) {
                        char c = ref.charAt(i++);
                        if (inStr) {
                            if (c == '\\' && i < n) { i++; continue; }
                            if (c == quote) inStr = false;
                        } else if (c == '"' || c == '\'') {
                            inStr = true;
                            quote = c;
                        } else if (c == '(') {
                            depth++;
                        } else if (c == ')' && --depth == 0) {
                            break;
                        }
                    }
                }
                continue;
            }
            break;
        }
        // Scan header up to opening '(' before any '{', ';', or '='
        int parenIdx = -1;
        int angleDepth = 0;
        for (int j = i; j < n; j++) {
            char c = ref.charAt(j);
            if (c == '<') angleDepth++;
            else if (c == '>' && angleDepth > 0) angleDepth--;
            else if (angleDepth == 0) {
                if (c == '{' || c == ';' || c == '=') return "";
                if (c == '(') { parenIdx = j; break; }
            }
        }
        if (parenIdx <= i) return "";
        String beforeParen = ref.substring(i, parenIdx).trim();
        // Extract top-level identifier tokens outside <...>
        var tokens = new ArrayList<String>();
        int d = 0;
        var cur = new StringBuilder();
        for (int j = 0; j < beforeParen.length(); j++) {
            char c = beforeParen.charAt(j);
            if (c == '<') {
                if (!cur.isEmpty()) { tokens.add(cur.toString()); cur.setLength(0); }
                d++;
            } else if (c == '>') {
                if (d > 0) d--;
            } else if (d == 0) {
                if (Character.isJavaIdentifierPart(c)) {
                    cur.append(c);
                } else if (!cur.isEmpty()) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                }
            }
        }
        if (!cur.isEmpty()) tokens.add(cur.toString());
        if (tokens.isEmpty()) return "";
        for (String tok : tokens) {
            if (tok.equals("class") || tok.equals("interface") || tok.equals("enum")
                    || tok.equals("record") || tok.equals("new") || tok.equals("return")) {
                return "";
            }
        }
        String candidate = tokens.get(tokens.size() - 1);
        if (!Character.isJavaIdentifierStart(candidate.charAt(0))) return "";
        int lastDot = Math.max(enclosingTypeFqn.lastIndexOf('.'), enclosingTypeFqn.lastIndexOf('$'));
        String simpleType = lastDot >= 0 ? enclosingTypeFqn.substring(lastDot + 1) : enclosingTypeFqn;
        if (candidate.equals(simpleType)) return "<init>";
        return candidate;
    }

    private static String extractDirectSelfTargetMethodName(String refText) {
        if (refText == null || refText.isBlank()) return "";
        String trimmed = refText.trim();
        int paren = trimmed.indexOf('(');
        if (paren <= 0) return "";
        String prefix = trimmed.substring(0, paren).trim();
        if (prefix.startsWith("this.")) {
            prefix = prefix.substring(5).trim();
        } else if (prefix.contains(".this.")) {
            prefix = prefix.substring(prefix.lastIndexOf(".this.") + 6).trim();
        } else if (prefix.indexOf('.') >= 0) {
            return ""; // External receiver (e.g. selfProxy.m(), service.m(), Foo.m())
        }
        return prefix.matches("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*") ? prefix : "";
    }

    /**
     * Pure structural entry point for {@code PolicyEvaluator} and unit tests.
     */
    public static Result detect(
            SnapshotIdentity snapshot,
            List<BeanClassInfo> beanClasses,
            List<IntraClassCall> intraClassCalls,
            SpringAopMetadataExtractor.Result aopResult) {
        return detectVariabilityAware(snapshot, beanClasses, intraClassCalls, aopResult, ProxyModeTruth.MAY_BOTH_MODES);
    }

    /**
     * Variability-aware proxy trap detector combining static AOP/CGLIB proxy rules with
     * SAT truth on {@code spring.aop.proxy-target-class} ({@link ProxyModeTruth}):
     * disambiguates JDK Dynamic Proxy ({@code java.lang.reflect.Proxy}) concrete-class injection
     * traps from CGLIB subclass {@code private}/{@code final} traps without false positives.
     */
    public static Result detectVariabilityAware(
            SnapshotIdentity snapshot,
            List<BeanClassInfo> beanClasses,
            List<IntraClassCall> intraClassCalls,
            SpringAopMetadataExtractor.Result aopResult,
            ProxyModeTruth proxyModeTruth) {
        return detectVariabilityAware(
                snapshot, beanClasses, intraClassCalls, aopResult, proxyModeTruth, Set.of());
    }

    /**
     * Variability-aware proxy trap detector with explicit AspectJ-woven concern exclusion
     * ({@code AdviceMode.ASPECTJ}) and overload-safe method signature resolution.
     */
    public static Result detectVariabilityAware(
            SnapshotIdentity snapshot,
            List<BeanClassInfo> beanClasses,
            List<IntraClassCall> intraClassCalls,
            SpringAopMetadataExtractor.Result aopResult,
            ProxyModeTruth proxyModeTruth,
            Set<String> aspectJWeavedConcerns) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(proxyModeTruth, "proxyModeTruth");
        var safeClasses = beanClasses == null ? List.<BeanClassInfo>of() : beanClasses;
        var safeCalls = intraClassCalls == null ? List.<IntraClassCall>of() : intraClassCalls;
        var wovenConcerns = aspectJWeavedConcerns == null ? Set.<String>of() : aspectJWeavedConcerns;

        // Index ADVISES_METHOD triggers per (classFqn, methodName) and PROXIED_BY_ASPECT per classFqn
        var advisedByMethod = new HashMap<String, Set<String>>();
        var proxiedClasses = new HashSet<String>();
        if (aopResult != null) {
            for (var edge : aopResult.advisesMethodEdges()) {
                String key = edge.targetClass() + "#" + edge.targetMethod();
                advisedByMethod.computeIfAbsent(key, k -> new TreeSet<>())
                        .add("ADVISES_METHOD:" + edge.aspectClass() + "@" + edge.adviceKind().name());
                proxiedClasses.add(edge.targetClass());
            }
            for (var pe : aopResult.proxiedByAspectEdges()) {
                proxiedClasses.add(pe.targetClass());
            }
        }

        var classByFqn = new HashMap<String, BeanClassInfo>();
        var methodBySignature = new HashMap<String, MethodInfo>();
        var methodsByName = new HashMap<String, List<MethodInfo>>();
        for (BeanClassInfo cls : safeClasses) {
            classByFqn.put(cls.classFqn(), cls);
            for (MethodInfo m : cls.methods()) {
                if (!m.signature().isEmpty()) {
                    methodBySignature.put(cls.classFqn() + "#" + m.signature(), m);
                }
                methodsByName.computeIfAbsent(cls.classFqn() + "#" + m.methodName(), k -> new ArrayList<>()).add(m);
            }
        }

        var findings = new ArrayList<ProxyTrapFinding>();

        // 1. Detect spring-aop-self-invocation-bypass (applies to both JDK Dynamic Proxy and CGLIB)
        for (IntraClassCall call : safeCalls) {
            if (!call.directSelfReceiver()) {
                continue; // Calls through an injected proxy field (e.g. selfProxy.m()) or AopContext.currentProxy() do not bypass Spring AOP.
            }
            BeanClassInfo cls = classByFqn.get(call.classFqn());
            MethodInfo target = resolveTargetMethod(call, methodBySignature, methodsByName);
            if (target == null) continue;
            if (target.modifiers().contains("static")) continue;

            MethodInfo caller = resolveCallerMethod(call, methodBySignature, methodsByName);
            boolean sameMethod = !call.callerSignature().isEmpty() && !call.targetSignature().isEmpty()
                    ? call.callerSignature().equals(call.targetSignature())
                    : call.callerMethod().equals(call.targetMethod());

            var triggers = new TreeSet<String>();
            collectProxyTriggerLabels(target.annotations(), triggers, wovenConcerns);
            if (cls != null && !sameMethod && !target.modifiers().contains("private")) {
                var classTriggers = new TreeSet<String>();
                collectProxyTriggerLabels(cls.classAnnotations(), classTriggers, wovenConcerns);
                if (!classTriggers.isEmpty()) {
                    boolean callerIsNonInterceptedEntry = caller == null
                            || !caller.modifiers().contains("public")
                            || caller.modifiers().contains("static")
                            || hasAny(caller.annotations(), NON_INTERCEPTED_CALLER_ANNOTATIONS);
                    for (String ct : classTriggers) {
                        String simple = ct.startsWith("@") ? ct.substring(1) : ct;
                        if (PER_INVOCATION_PROXY_CONCERNS.contains(simple)) {
                            // @Async / @Cacheable / @Retryable on class level are bypassed by any intra-class self-call
                            triggers.add(ct);
                        } else if (ENTRY_ONLY_PROXY_CONCERNS.contains(simple)
                                && callerIsNonInterceptedEntry
                                && target.modifiers().contains("public")) {
                            // Class-level @Transactional/@PreAuthorize on a public target bypassed when called from non-public/static/@PostConstruct
                            triggers.add(ct);
                        }
                    }
                }
            }
            triggers.addAll(advisedByMethod.getOrDefault(call.classFqn() + "#" + call.targetMethod(), Set.of()));

            if (!triggers.isEmpty()) {
                findings.add(new ProxyTrapFinding(
                        RULE_SELF_INVOCATION_BYPASS,
                        "HIGH",
                        call.classFqn(),
                        call.callerMethod(),
                        call.targetMethod(),
                        triggers,
                        call.sourceFile(),
                        call.line(),
                        TrustTier.SOURCE_SYNTAX,
                        "Intra-class self-invocation " + call.callerMethod() + "() -> this."
                                + call.targetMethod() + "() bypasses Spring AOP proxy triggers " + triggers + "."));
            }
        }

        // 2. Detect spring-cglib-private-final-trap AND variability-aware spring-jdk-dynamic-proxy-type-trap
        for (BeanClassInfo cls : safeClasses) {
            var filteredClassTriggers = new TreeSet<String>();
            collectProxyTriggerLabels(cls.classAnnotations(), filteredClassTriggers, wovenConcerns);
            boolean classHasProxyAnnotations = !filteredClassTriggers.isEmpty();
            boolean classProxied = proxiedClasses.contains(cls.classFqn())
                    || classHasProxyAnnotations
                    || cls.methods().stream().anyMatch(m -> {
                        var mt = new TreeSet<String>();
                        collectProxyTriggerLabels(m.annotations(), mt, wovenConcerns);
                        return !mt.isEmpty() || advisedByMethod.containsKey(cls.classFqn() + "#" + m.methodName());
                    });
            boolean classIsFinal = cls.classModifiers().contains("final");
            boolean hasBusinessInterfaces = !cls.implementedInterfaces().isEmpty();

            // Spring selects JDK Dynamic Proxy ONLY when proxy-target-class=false AND bean implements >=1 interface
            boolean cglibPossible = proxyModeTruth == ProxyModeTruth.MUST_CGLIB
                    || proxyModeTruth == ProxyModeTruth.MAY_BOTH_MODES
                    || !hasBusinessInterfaces;
            boolean jdkProxyPossible = hasBusinessInterfaces
                    && (proxyModeTruth == ProxyModeTruth.MUST_JDK_PROXY || proxyModeTruth == ProxyModeTruth.MAY_BOTH_MODES);

            if (jdkProxyPossible && (cls.springBean() || classProxied) && classProxied
                    && !cls.concreteClassInjectionSites().isEmpty()) {
                String satWitness = proxyModeTruth == ProxyModeTruth.MUST_JDK_PROXY
                        ? "MUST[proxy-target-class=false]"
                        : "MAY[spring.aop.proxy-target-class=false]";
                var triggers = new TreeSet<String>();
                triggers.add("SAT_TRUTH:" + satWitness);
                for (String iface : cls.implementedInterfaces()) {
                    triggers.add("JDK_PROXY_INTERFACE:" + iface);
                }
                for (String site : cls.concreteClassInjectionSites()) {
                    findings.add(new ProxyTrapFinding(
                            RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP,
                            proxyModeTruth == ProxyModeTruth.MUST_JDK_PROXY ? "HIGH" : "MEDIUM",
                            cls.classFqn(),
                            site,
                            "<concrete-class-injection>",
                            triggers,
                            cls.sourceFile(),
                            cls.line(),
                            TrustTier.SOURCE_SYNTAX,
                            "JDK Dynamic Proxy (" + satWitness + ") only exposes interfaces "
                                    + cls.implementedInterfaces() + "; concrete-class injection of "
                                    + cls.classFqn() + " at " + site
                                    + " fails with BeanNotOfRequiredTypeException / ClassCastException."));
                }
            }

            if (!cglibPossible) {
                continue;
            }

            for (MethodInfo m : cls.methods()) {
                if (m.modifiers().contains("static")) continue;
                boolean methodPrivate = m.modifiers().contains("private");
                boolean methodFinal = m.modifiers().contains("final");
                if (!methodPrivate && !methodFinal && !classIsFinal) continue;

                var triggers = new TreeSet<String>();
                collectProxyTriggerLabels(m.annotations(), triggers, wovenConcerns);
                if (classProxied) {
                    collectRequestMappingLabels(m.annotations(), triggers);
                }
                triggers.addAll(advisedByMethod.getOrDefault(cls.classFqn() + "#" + m.methodName(), Set.of()));
                if (classHasProxyAnnotations && (methodPrivate || methodFinal || classIsFinal)) {
                    triggers.addAll(filteredClassTriggers);
                }

                // Trigger if method itself carries proxy/mapping/AOP triggers on a proxied bean,
                // or is private/final with @Transactional/@RequestMapping/@Aspect on a Spring bean.
                if (!triggers.isEmpty() && (cls.springBean() || classProxied || !advisedByMethod.getOrDefault(cls.classFqn() + "#" + m.methodName(), Set.of()).isEmpty())) {
                    String modifierDesc = methodPrivate ? "private"
                            : methodFinal ? "final" : "final-class";
                    findings.add(new ProxyTrapFinding(
                            RULE_CGLIB_PRIVATE_FINAL_TRAP,
                            "HIGH",
                            cls.classFqn(),
                            "",
                            m.methodName(),
                            triggers,
                            m.sourceFile(),
                            m.line(),
                            TrustTier.SOURCE_SYNTAX,
                            "CGLIB proxy cannot override " + modifierDesc + " method "
                                    + cls.classFqn() + "#" + m.methodName()
                                    + "() matched by " + triggers
                                    + "; proxy bypass or null @Autowired field access can occur at runtime."));
                }
            }
        }

        var sortedFindings = findings.stream().sorted().distinct().toList();
        if (sortedFindings.isEmpty()) {
            return Result.empty();
        }
        ContentDigest digest = IngestionEvidence.digest(Map.of(
                "provider", PROVIDER,
                "findings", sortedFindings));
        return new Result(digest, sortedFindings, List.of());
    }

    private static MethodInfo resolveTargetMethod(
            IntraClassCall call,
            Map<String, MethodInfo> methodBySignature,
            Map<String, List<MethodInfo>> methodsByName) {
        if (!call.targetSignature().isEmpty()) {
            MethodInfo exact = methodBySignature.get(call.classFqn() + "#" + call.targetSignature());
            if (exact != null) return exact;
        }
        var candidates = methodsByName.getOrDefault(call.classFqn() + "#" + call.targetMethod(), List.of());
        if (candidates.isEmpty()) return null;
        if (candidates.size() == 1) return candidates.getFirst();
        for (MethodInfo c : candidates) {
            if (hasProxyTriggerAnnotation(c.annotations())) return c;
        }
        return candidates.getFirst();
    }

    private static MethodInfo resolveCallerMethod(
            IntraClassCall call,
            Map<String, MethodInfo> methodBySignature,
            Map<String, List<MethodInfo>> methodsByName) {
        if (!call.callerSignature().isEmpty()) {
            MethodInfo exact = methodBySignature.get(call.classFqn() + "#" + call.callerSignature());
            if (exact != null) return exact;
        }
        var candidates = methodsByName.getOrDefault(call.classFqn() + "#" + call.callerMethod(), List.of());
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private static boolean isDirectSelfInvocationReference(String refText, String methodName) {
        if (refText == null || refText.isBlank()) {
            return true;
        }
        if (refText.contains("AopContext.currentProxy")) {
            return false;
        }
        String trimmed = refText.trim();
        int paren = trimmed.indexOf('(');
        String prefix = paren >= 0 ? trimmed.substring(0, paren).trim() : trimmed;
        if (prefix.equals(methodName) || prefix.equals("this." + methodName)) {
            return true;
        }
        // Qualified this e.g. Outer.this.methodName
        return prefix.endsWith(".this." + methodName);
    }

    private static boolean hasProxyTriggerAnnotation(Set<String> anns) {
        for (String a : anns) {
            if (PROXY_INTERCEPTED_ANNOTATIONS.contains(a) || PROXY_INTERCEPTED_SIMPLE_NAMES.contains(simpleName(a))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRequestMappingAnnotation(Set<String> anns) {
        for (String a : anns) {
            if (REQUEST_MAPPING_ANNOTATIONS.contains(a) || REQUEST_MAPPING_SIMPLE_NAMES.contains(simpleName(a))) {
                return true;
            }
        }
        return false;
    }

    private static void collectProxyTriggerLabels(Set<String> anns, Set<String> out) {
        collectProxyTriggerLabels(anns, out, Set.of());
    }

    private static void collectProxyTriggerLabels(
            Set<String> anns,
            Set<String> out,
            Set<String> aspectJWeavedConcerns) {
        for (String a : anns) {
            if (PROXY_INTERCEPTED_ANNOTATIONS.contains(a) || PROXY_INTERCEPTED_SIMPLE_NAMES.contains(simpleName(a))) {
                String simple = simpleName(a);
                if (!aspectJWeavedConcerns.isEmpty() && isConcernAspectJWeaved(simple, aspectJWeavedConcerns)) {
                    continue;
                }
                out.add("@" + simple);
            }
        }
    }

    private static boolean isConcernAspectJWeaved(String simpleAnn, Set<String> aspectJWeavedConcerns) {
        return switch (simpleAnn) {
            case "Transactional" -> aspectJWeavedConcerns.contains("TRANSACTIONAL");
            case "Cacheable", "CachePut", "CacheEvict" -> aspectJWeavedConcerns.contains("CACHING");
            case "Async" -> aspectJWeavedConcerns.contains("ASYNC");
            default -> false;
        };
    }

    private static void collectRequestMappingLabels(Set<String> anns, Set<String> out) {
        for (String a : anns) {
            if (REQUEST_MAPPING_ANNOTATIONS.contains(a) || REQUEST_MAPPING_SIMPLE_NAMES.contains(simpleName(a))) {
                out.add("@" + simpleName(a));
            }
        }
    }

    private static boolean hasAny(Set<String> actual, Set<String> expected) {
        for (String a : actual) {
            if (expected.contains(a) || expected.contains(simpleName(a))) return true;
        }
        return false;
    }

    private static Set<String> collectAnnotations(List<SpringSourceEvidence.Annotation> anns) {
        var set = new TreeSet<String>();
        for (var ann : anns) {
            if (ann.name().isPresent()) {
                set.add(ann.name().orElseThrow());
            } else {
                String tok = extractAnnotationToken(ann.use().spelling());
                if (!tok.isEmpty()) set.add(tok);
            }
        }
        return set;
    }

    private static Set<String> extractModifiers(String spelling, List<SpringSourceEvidence.Annotation> anns) {
        if (spelling == null || spelling.isBlank()) return Set.of();
        String text = spelling;
        for (var ann : anns) {
            text = text.replace(ann.use().spelling(), " ");
        }
        text = text.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " ").stripLeading();
        Matcher m = MODIFIER_PREFIX.matcher(text);
        if (!m.find()) return Set.of();
        String group = m.group(1).trim();
        if (group.isEmpty()) return Set.of();
        var mods = new TreeSet<String>();
        for (String tok : group.split("\\s+")) {
            if (!tok.isBlank()) mods.add(tok.trim());
        }
        return mods;
    }

    private static String extractSimpleMethodName(DeclarationRecord decl) {
        String cn = decl.entity().canonicalName();
        String prefix = "java:v1:[\"method\",";
        if (cn.startsWith(prefix)) {
            int depth = 0;
            for (int i = prefix.length(); i < cn.length(); i++) {
                char c = cn.charAt(i);
                if (c == '[') depth++;
                else if (c == ']' && --depth == 0) {
                    int start = cn.indexOf('"', i + 1);
                    int end = start >= 0 ? cn.indexOf("\",[", start + 1) : -1;
                    if (start >= 0 && end > start) return cn.substring(start + 1, end);
                    break;
                }
            }
        }
        int open = decl.spelling().indexOf('(');
        if (open > 0) {
            String before = decl.spelling().substring(0, open).trim();
            int sp = before.lastIndexOf(' ');
            if (sp >= 0) return before.substring(sp + 1).trim();
        }
        return cn;
    }

    private static String extractAnnotationToken(String spelling) {
        if (spelling == null) return "";
        String s = spelling.stripLeading();
        if (!s.startsWith("@")) return "";
        int i = 1;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        int start = i;
        while (i < s.length() && (Character.isJavaIdentifierPart(s.charAt(i)) || s.charAt(i) == '.')) i++;
        return s.substring(start, i);
    }

    private static String simpleName(String fqn) {
        if (fqn == null) return "";
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    private static String normalizePath(String path) {
        return path == null ? "" : path.replace('\\', '/').trim();
    }

    private static String safe(String v) {
        return v == null ? "" : v.trim();
    }
}
