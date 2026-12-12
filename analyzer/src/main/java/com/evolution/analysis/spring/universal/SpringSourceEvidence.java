package com.evolution.analysis.spring.universal;

import com.evolution.analysis.contract.analysis.AnalysisManifest;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.frontend.*;
import com.evolution.analysis.ingestion.IngestionEvidence;
import com.evolution.analysis.spring.SpringFrameworkEvidence;
import com.evolution.analysis.spring.condition.ConditionEvidence;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Indexed exact M2 evidence. Package spelling alone never establishes framework
 * origin.
 */
public final class SpringSourceEvidence {
    /**
     * Successful document traversal is local evidence. An unrelated missing
     * dependency
     * changes overall completion, not an already acquired declaration's metadata.
     */
    public boolean declarationParsed(EntityIdentity id) {
        if (Set.of(FrontendResult.State.INVALID_INPUT, FrontendResult.State.FAILED, FrontendResult.State.CANCELED)
                .contains(frontend.state()))
            return false;
        var row = declarations.get(id);
        if (row == null || row.entity().origin() != EntityOrigin.PROJECT || row.status() != SemanticStatus.RESOLVED
                || row.entity().declaration().isEmpty())
            return false;
        return parsedDocuments.contains(row.entity().declaration().orElseThrow().document());
    }

    public record Annotation(AnnotationUseRecord use, Optional<String> name, ConditionEvidence evidence) {
    }

    /**
     * Child-to-parent source declarations, including the verified prefix on failure.
     * Only exactly empty source marker interfaces can be discharged without an inherited-member provider.
     */
    public enum HierarchyProblem {
        NONE, SOURCE_DECLARATION_MISSING, SOURCE_TYPES_INCOMPLETE,
        SOURCE_SHAPE_UNSUPPORTED, PARENT_EVIDENCE_MISSING, PARENT_EVIDENCE_CONFLICT, CYCLE, LIMIT
    }

    public record SourceHierarchy(List<EntityIdentity> types, HierarchyProblem problem) {
        public SourceHierarchy {
            types = List.copyOf(types);
            Objects.requireNonNull(problem);
        }

        public boolean complete() {
            return problem == HierarchyProblem.NONE;
        }

        public boolean limited() {
            return problem == HierarchyProblem.LIMIT;
        }
    }

    private static final Pattern ORDINARY_CLASS = Pattern
            .compile("^\\s*(?:(?:public|protected|private|static|abstract|final|strictfp)\\s+)*"
                    + "class\\s+[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*"
                    + "(?:\\s+extends\\s+([\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.$]*))?"
                    + "(?:\\s+implements\\s+([\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.$]*(?:\\s*,\\s*[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.$]*)*))?\\s*\\{");
    private static final Pattern EMPTY_MARKER = Pattern.compile(
            "^\\s*(?:(?:public|protected|private|static|strictfp)\\s+)*interface\\s+[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*\\s*\\{\\s*}\\s*$");
    private static final Pattern PLAIN_INTERFACE = Pattern.compile(
            "^\\s*(?:(?:public|protected|private|abstract|static|strictfp)\\s+)*"
                    + "interface\\s+[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*"
                    + "(?:\\s+extends\\s+([\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.$]*(?:\\s*,\\s*[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.$]*)*))?\\s*\\{");

    record DocumentImports(Map<String, String> explicitBySimpleName, Set<String> wildcards,
            Set<String> allImports) {
    }

    private static final Map<String, String> SIMPLE_SPRING_ANNOTATIONS = Map.ofEntries(
            Map.entry("Component", "org.springframework.stereotype.Component"),
            Map.entry("Service", "org.springframework.stereotype.Service"),
            Map.entry("Repository", "org.springframework.stereotype.Repository"),
            Map.entry("Controller", "org.springframework.stereotype.Controller"),
            Map.entry("RestController", "org.springframework.web.bind.annotation.RestController"),
            Map.entry("RequestMapping", "org.springframework.web.bind.annotation.RequestMapping"),
            Map.entry("GetMapping", "org.springframework.web.bind.annotation.GetMapping"),
            Map.entry("PostMapping", "org.springframework.web.bind.annotation.PostMapping"),
            Map.entry("PutMapping", "org.springframework.web.bind.annotation.PutMapping"),
            Map.entry("DeleteMapping", "org.springframework.web.bind.annotation.DeleteMapping"),
            Map.entry("PatchMapping", "org.springframework.web.bind.annotation.PatchMapping"),
            Map.entry("Configuration", "org.springframework.context.annotation.Configuration"),
            Map.entry("SpringBootApplication", "org.springframework.boot.autoconfigure.SpringBootApplication"),
            Map.entry("ComponentScan", "org.springframework.context.annotation.ComponentScan"),
            Map.entry("Profile", "org.springframework.context.annotation.Profile"),
            Map.entry("Primary", "org.springframework.context.annotation.Primary"),
            Map.entry("Fallback", "org.springframework.context.annotation.Fallback"),
            Map.entry("Qualifier", "org.springframework.beans.factory.annotation.Qualifier"),
            Map.entry("Lazy", "org.springframework.context.annotation.Lazy"),
            Map.entry("Order", "org.springframework.core.annotation.Order"),
            Map.entry("Autowired", "org.springframework.beans.factory.annotation.Autowired"),
            Map.entry("Inject", "jakarta.inject.Inject"),
            Map.entry("Named", "jakarta.inject.Named"),
            Map.entry("Value", "org.springframework.beans.factory.annotation.Value"),
            Map.entry("Resource", "jakarta.annotation.Resource"),
            Map.entry("Bean", "org.springframework.context.annotation.Bean"),
            Map.entry("ConditionalOnProperty",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty"),
            Map.entry("ConditionalOnExpression",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnExpression"),
            Map.entry("ConditionalOnBean", "org.springframework.boot.autoconfigure.condition.ConditionalOnBean"),
            Map.entry("ConditionalOnMissingBean",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean"),
            Map.entry("ConditionalOnSingleCandidate",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate"),
            Map.entry("ConditionalOnClass", "org.springframework.boot.autoconfigure.condition.ConditionalOnClass"),
            Map.entry("ConditionalOnMissingClass",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass"),
            Map.entry("ConditionalOnWebApplication",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication"),
            Map.entry("ConditionalOnNotWebApplication",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication"),
            Map.entry("ConditionalOnResource",
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnResource"),
            Map.entry("ConditionalOnJava", "org.springframework.boot.autoconfigure.condition.ConditionalOnJava"),
            Map.entry("EnableAutoConfiguration", "org.springframework.boot.autoconfigure.EnableAutoConfiguration"),
            Map.entry("Scope", "org.springframework.context.annotation.Scope"),
            Map.entry("RequestScope", "org.springframework.web.context.annotation.RequestScope"),
            Map.entry("SessionScope", "org.springframework.web.context.annotation.SessionScope"),
            Map.entry("ApplicationScope", "org.springframework.web.context.annotation.ApplicationScope"),
            Map.entry("DependsOn", "org.springframework.context.annotation.DependsOn"),
            Map.entry("Import", "org.springframework.context.annotation.Import"),
            Map.entry("ImportResource", "org.springframework.context.annotation.ImportResource"),
            Map.entry("ConfigurationProperties", "org.springframework.boot.context.properties.ConfigurationProperties"),
            Map.entry("EnableConfigurationProperties",
                    "org.springframework.boot.context.properties.EnableConfigurationProperties"),
            Map.entry("Aspect", "org.aspectj.lang.annotation.Aspect"),
            Map.entry("Pointcut", "org.aspectj.lang.annotation.Pointcut"),
            Map.entry("Around", "org.aspectj.lang.annotation.Around"),
            Map.entry("Before", "org.aspectj.lang.annotation.Before"),
            Map.entry("After", "org.aspectj.lang.annotation.After"),
            Map.entry("AfterReturning", "org.aspectj.lang.annotation.AfterReturning"),
            Map.entry("AfterThrowing", "org.aspectj.lang.annotation.AfterThrowing"),
            Map.entry("EnableAspectJAutoProxy", "org.springframework.context.annotation.EnableAspectJAutoProxy"),
            Map.entry("Transactional", "org.springframework.transaction.annotation.Transactional"),
            Map.entry("EnableTransactionManagement",
                    "org.springframework.transaction.annotation.EnableTransactionManagement"),
            Map.entry("Cacheable", "org.springframework.cache.annotation.Cacheable"),
            Map.entry("CachePut", "org.springframework.cache.annotation.CachePut"),
            Map.entry("CacheEvict", "org.springframework.cache.annotation.CacheEvict"),
            Map.entry("EnableCaching", "org.springframework.cache.annotation.EnableCaching"),
            Map.entry("Async", "org.springframework.scheduling.annotation.Async"),
            Map.entry("EnableAsync", "org.springframework.scheduling.annotation.EnableAsync"),
            Map.entry("PreAuthorize", "org.springframework.security.access.prepost.PreAuthorize"),
            Map.entry("PostAuthorize", "org.springframework.security.access.prepost.PostAuthorize"),
            Map.entry("Secured", "org.springframework.security.access.annotation.Secured"),
            Map.entry("RolesAllowed", "jakarta.annotation.security.RolesAllowed"),
            Map.entry("FeignClient", "org.springframework.cloud.openfeign.FeignClient"),
            Map.entry("EnableDiscoveryClient", "org.springframework.cloud.client.discovery.EnableDiscoveryClient"),
            Map.entry("EnableEurekaClient", "org.springframework.cloud.netflix.eureka.EnableEurekaClient"),
            Map.entry("EnableEurekaServer", "org.springframework.cloud.netflix.eureka.server.EnableEurekaServer"),
            Map.entry("EnableConfigServer", "org.springframework.cloud.config.server.EnableConfigServer"),
            Map.entry("EnableZuulProxy", "org.springframework.cloud.netflix.zuul.EnableZuulProxy"),
            Map.entry("RabbitListener", "org.springframework.amqp.rabbit.annotation.RabbitListener"),
            Map.entry("KafkaListener", "org.springframework.kafka.annotation.KafkaListener"),
            Map.entry("StreamListener", "org.springframework.cloud.stream.annotation.StreamListener"),
            Map.entry("EnableBinding", "org.springframework.cloud.stream.annotation.EnableBinding"),
            Map.entry("EnableTurbineStream", "org.springframework.cloud.netflix.turbine.stream.EnableTurbineStream"),
            Map.entry("EnableZipkinStreamServer",
                    "org.springframework.cloud.sleuth.zipkin.stream.EnableZipkinStreamServer"),
            Map.entry("BeanRegistrar", "org.springframework.beans.factory.BeanRegistrar"),
            Map.entry("RequestParam", "org.springframework.web.bind.annotation.RequestParam"),
            Map.entry("PathVariable", "org.springframework.web.bind.annotation.PathVariable"),
            Map.entry("RequestBody", "org.springframework.web.bind.annotation.RequestBody"),
            Map.entry("RequestHeader", "org.springframework.web.bind.annotation.RequestHeader"),
            Map.entry("ResponseBody", "org.springframework.web.bind.annotation.ResponseBody"),
            Map.entry("ResponseStatus", "org.springframework.web.bind.annotation.ResponseStatus"),
            Map.entry("ExceptionHandler", "org.springframework.web.bind.annotation.ExceptionHandler"),
            Map.entry("CrossOrigin", "org.springframework.web.bind.annotation.CrossOrigin"),
            Map.entry("Validated", "org.springframework.validation.annotation.Validated"),
            Map.entry("NullMarked", "org.jspecify.annotations.NullMarked"),
            Map.entry("NullUnmarked", "org.jspecify.annotations.NullUnmarked"),
            Map.entry("Nullable", "org.jspecify.annotations.Nullable"),
            Map.entry("NonNull", "org.jspecify.annotations.NonNull"),
            Map.entry("RepositoryRestResource", "org.springframework.data.rest.core.annotation.RepositoryRestResource"),
            Map.entry("RestResource", "org.springframework.data.rest.core.annotation.RestResource"),
            Map.entry("RepositoryRestController", "org.springframework.data.rest.webmvc.RepositoryRestController"),
            Map.entry("BasePathAwareController", "org.springframework.data.rest.webmvc.BasePathAwareController"),
            Map.entry("Query", "org.springframework.data.jpa.repository.Query"));

    private static final Set<String> WEB_WILDCARD_PACKAGES = Set.of(
            "org.springframework.web.bind.annotation.",
            "org.springframework.data.rest.core.annotation.",
            "org.springframework.data.rest.webmvc.",
            "org.springframework.cloud.openfeign.",
            "org.springframework.cloud.netflix.feign.",
            "org.springframework.data.jpa.repository.",
            "org.springframework.data.mongodb.repository.",
            "org.springframework.data.r2dbc.repository.",
            "org.springframework.data.jdbc.repository.query.",
            "org.springframework.data.neo4j.repository.",
            "org.springframework.data.elasticsearch.annotations.");

    /** JSpecify 1.0 null-safety annotations ({@code org.jspecify.annotations.*}, Spring Framework 7 / Boot 4). */
    public static final Map<String, String> JSPECIFY_ANNOTATIONS = Map.of(
            "NullMarked", "org.jspecify.annotations.NullMarked",
            "NullUnmarked", "org.jspecify.annotations.NullUnmarked",
            "Nullable", "org.jspecify.annotations.Nullable",
            "NonNull", "org.jspecify.annotations.NonNull");

    private static final Set<String> QUALIFIED_SPRING_ANNOTATIONS = buildQualifiedSpringAnnotations();

    private static Set<String> buildQualifiedSpringAnnotations() {
        var set = new HashSet<String>(SIMPLE_SPRING_ANNOTATIONS.values());
        set.addAll(JSPECIFY_ANNOTATIONS.values());
        set.add("org.springframework.lang.Nullable");
        set.add("org.springframework.lang.NonNull");
        set.add("org.springframework.lang.NonNullApi");
        set.add("org.springframework.lang.NonNullFields");
        set.add("jakarta.annotation.Nullable");
        set.add("jakarta.annotation.Nonnull");
        set.add("javax.annotation.Nullable");
        set.add("javax.annotation.Nonnull");
        set.add("javax.inject.Inject");
        set.add("javax.inject.Named");
        set.add("javax.annotation.Resource");
        set.add("javax.annotation.security.RolesAllowed");
        set.add("javax.transaction.Transactional");
        set.add("jakarta.transaction.Transactional");
        set.add("org.springframework.cloud.netflix.feign.FeignClient");
        set.add("org.springframework.data.mongodb.repository.Query");
        set.add("org.springframework.data.r2dbc.repository.Query");
        set.add("org.springframework.data.jdbc.repository.query.Query");
        set.add("org.springframework.data.neo4j.repository.query.Query");
        set.add("org.springframework.data.elasticsearch.annotations.Query");
        return Set.copyOf(set);
    }

    private static final List<String> NON_SPRING_WILDCARD_PREFIXES = List.of(
            "lombok.", "org.junit.jupiter.", "org.apache.dubbo.", "com.alibaba.dubbo.",
            "javax.inject.", "jakarta.inject.", "com.google.inject.",
            "javax.enterprise.", "jakarta.enterprise.", "io.micronaut.",
            "javax.ws.rs.", "jakarta.ws.rs.");
    private static final List<String> JAVAX_EE_PREFIXES = List.of(
            "javax.inject.", "javax.annotation.", "javax.servlet.", "javax.persistence.",
            "javax.validation.", "javax.transaction.", "javax.jms.", "javax.mail.",
            "javax.websocket.", "javax.ws.rs.", "javax.xml.bind.", "javax.xml.ws.",
            "javax.ejb.", "javax.enterprise.", "javax.faces.", "javax.json.",
            "javax.batch.", "javax.security.enterprise.", "javax.interceptor.",
            "javax.decorator.", "javax.el.", "javax.activation.");
    private static final Set<String> JSR305_JAVAX_ANNOTATIONS = Set.of(
            "javax.annotation.Nullable", "javax.annotation.Nonnull",
            "javax.annotation.CheckForNull", "javax.annotation.ParametersAreNonnullByDefault",
            "javax.annotation.ParametersAreNullableByDefault", "javax.annotation.CheckReturnValue",
            "javax.annotation.OverridingMethodsMustInvokeSuper");
    private static final Pattern IMPORT_STMT = Pattern.compile(
            "^\\s*import\\s+(?:static\\s+)?([\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}.*]*)(?:\\s+as\\s+([\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*))?\\s*;?\\s*$");
    private final FrontendResult frontend;
    private final AnalysisManifest manifest;
    private final SpringFrameworkEvidence framework;
    private final SpringFrameworkEvidence.ValidationMode validationMode;
    private final Map<EntityIdentity, DeclarationRecord> declarations = new TreeMap<>();
    private final Map<EntityIdentity, List<Annotation>> annotations = new TreeMap<>();
    private final Map<EntityIdentity, List<EntityIdentity>> parents = new TreeMap<>();
    private final Map<EntityIdentity, EntityIdentity> owners = new TreeMap<>();
    private final Map<EntityIdentity, List<EntityIdentity>> declaredMembersByOwner = new HashMap<>();
    private final Map<EntityIdentity, SpringFrameworkEvidence.Artifact> artifacts = new TreeMap<>();
    private final Set<SourceDocumentIdentity> parsedDocuments = new HashSet<>();
    private final Map<SourceDocumentIdentity, com.evolution.analysis.contract.source.SourceDocument> snapshotDocsById = new HashMap<>();
    private final Map<SourceDocumentIdentity, DocumentImports> documentImports = new HashMap<>();
    private final Map<SourceDocumentIdentity, String> packageByDoc = new HashMap<>();
    private final Map<Object, List<EntityIdentity>> annotationTargets = new HashMap<>();
    private final Map<EntityIdentity, TypeDeclarationRecord> typeShapesById = new HashMap<>();
    private final Map<SourceDocumentIdentity, List<Diagnostic>> diagnosticsByDoc = new HashMap<>();
    private final Map<EntityIdentity, List<TypeUseRecord>> typesByOwner = new HashMap<>();
    private final Map<EntityIdentity, List<SemanticRelationship>> relationsBySource = new HashMap<>();
    private final List<SemanticRelationship> relations;
    private final ContentDigest identity;

    public SpringSourceEvidence(AnalysisManifest manifest, FrontendResult frontend, SpringFrameworkEvidence framework) {
        this(manifest, frontend, framework, manifest.classpath(), List.of(),
                SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED);
    }

    public SpringSourceEvidence(FrontendRequest request, FrontendResult frontend, SpringFrameworkEvidence framework) {
        this(request.manifest(), frontend, framework, request.originClasspath(), allSourceInputs(request),
                SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED);
    }

    public SpringSourceEvidence(FrontendRequest request, FrontendResult frontend, SpringFrameworkEvidence framework,
            SpringFrameworkEvidence.ValidationMode validationMode) {
        this(request.manifest(), frontend, framework, request.originClasspath(), allSourceInputs(request),
                validationMode);
    }

    private static List<SourceInput> allSourceInputs(FrontendRequest request) {
        var all = new ArrayList<SourceInput>(request.sources());
        for (var reactor : request.reactorSources())
            all.addAll(reactor.sources());
        return all;
    }

    private SpringSourceEvidence(AnalysisManifest manifest, FrontendResult frontend, SpringFrameworkEvidence framework,
            List<com.evolution.analysis.contract.analysis.ClasspathEntry> origins, List<SourceInput> sourceInputs,
            SpringFrameworkEvidence.ValidationMode validationMode) {
        this.manifest = Objects.requireNonNull(manifest);
        this.frontend = Objects.requireNonNull(frontend);
        this.framework = Objects.requireNonNull(framework);
        this.validationMode = Objects.requireNonNull(validationMode);
        for (var s : frontend.sources()) {
            if (s.state() == SourceOutcome.State.PROCESSED || s.state() == SourceOutcome.State.PARTIAL) {
                parsedDocuments.add(s.document());
            }
        }
        for (var d : manifest.snapshot().documents())
            snapshotDocsById.put(d.identity(), d);
        for (var input : sourceInputs) {
            documentImports.putIfAbsent(input.document().identity(), parseImports(input.text()));
        }
        for (var shape : frontend.typeDeclarations())
            typeShapesById.putIfAbsent(shape.type(), shape);
        for (var diag : frontend.diagnostics()) {
            diag.span()
                    .ifPresent(sp -> diagnosticsByDoc.computeIfAbsent(sp.document(), k -> new ArrayList<>()).add(diag));
        }
        for (var t : frontend.types()) {
            t.owner().ifPresent(ownerId -> typesByOwner.computeIfAbsent(ownerId, k -> new ArrayList<>()).add(t));
        }
        var relationships = new ArrayList<SemanticRelationship>();
        frontend.occurrences().stream().filter(o -> o.status() == SemanticStatus.RESOLVED)
                .forEach(o -> relationships.add(o.relationship()));
        frontend.derivedRelationships().stream().filter(d -> d.status() == SemanticStatus.RESOLVED)
                .forEach(d -> relationships.add(d.relationship()));
        relations = relationships.stream().distinct().sorted().toList();
        for (var rel : relations)
            relationsBySource.computeIfAbsent(rel.source(), k -> new ArrayList<>()).add(rel);
        if (!manifest.identity().equals(frontend.analysis()))
            throw new IllegalArgumentException("Foreign frontend evidence");
        for (var artifact : framework.artifacts())
            if (origins.stream().noneMatch(c -> c.logicalName().equals(artifact.classpathLogicalName())
                    && c.contentDigest().equals(artifact.contentDigest())))
                throw new IllegalArgumentException("Artifact evidence is outside the exact classpath");
        identity = IngestionEvidence.digest(List.of("spring.source-index:m4u.2-v1", manifest.identity(),
                IngestionEvidence.digest(frontend), framework.identity()));
        var artifactsByScope = new HashMap<CanonicalIdentifier, SpringFrameworkEvidence.Artifact>();
        for (var a : framework.artifacts())
            artifactsByScope.putIfAbsent(a.entityScope(), a);
        for (var declaration : frontend.declarations()) {
            declarations.put(declaration.entity().identity(), declaration);
            if (declaration.entity().origin() == EntityOrigin.PROJECT
                    && declaration.entity().kind() == EntityKind.TYPE
                    && declaration.entity().declaration().isPresent()) {
                var parsedName = JavaTypeName.fromCanonical(declaration.entity().canonicalName());
                if (parsedName.isPresent()) {
                    String qn = parsedName.orElseThrow().qualifiedName();
                    int dot = qn.lastIndexOf('.');
                    packageByDoc.putIfAbsent(declaration.entity().declaration().orElseThrow().document(),
                            dot > 0 ? qn.substring(0, dot) : "");
                }
            }
            if (declaration.entity().origin() == EntityOrigin.DEPENDENCY) {
                var matchedArtifact = artifactsByScope.get(declaration.entity().stableScope());
                if (matchedArtifact != null)
                    artifacts.put(declaration.entity().identity(), matchedArtifact);
            }
        }
        for (var relation : relationships())
            if (relation.target() instanceof RelationshipTarget.Resolved target) {
                if (Set.of("java.extends", "java.implements").contains(relation.kind().value()))
                    parents.computeIfAbsent(relation.source(), k -> new ArrayList<>()).add(target.target());
                if (relation.kind().value().equals("java.declares")) {
                    owners.put(target.target(), relation.source());
                    declaredMembersByOwner.computeIfAbsent(relation.source(), k -> new ArrayList<>()).add(target.target());
                }
            }
        frontend.occurrences().stream()
                .filter(o -> o.status() == SemanticStatus.RESOLVED
                        && o.relationship().kind().value().equals("java.annotated-with")
                        && o.relationship().target() instanceof RelationshipTarget.Resolved)
                .forEach(o -> annotationTargets
                        .computeIfAbsent(List.of(o.relationship().source(), o.span()), k -> new ArrayList<>())
                        .add(((RelationshipTarget.Resolved) o.relationship().target()).target()));
        for (var use : frontend.annotations()) {
            var resolved = annotationTargets.getOrDefault(List.of(use.owner(), use.span()), List.of()).stream()
                    .distinct().toList();
            Optional<String> name = resolved.size() == 1 && artifacts.containsKey(resolved.getFirst())
                    ? Optional.ofNullable(typeName(resolved.getFirst()))
                    : Optional.empty();
            if (name.isPresent()) {
                var artifact = artifacts.get(resolved.getFirst());
                String n = name.orElseThrow();
                boolean valid = n.startsWith("org.springframework.boot.")
                        ? artifact.groupId().equals("org.springframework.boot")
                        : n.startsWith("org.springframework.data.")
                                ? artifact.groupId().equals("org.springframework.data")
                                : n.startsWith("org.springframework.security.")
                                        ? artifact.groupId().equals("org.springframework.security")
                                        : n.startsWith("org.springframework.")
                                                ? artifact.groupId().equals("org.springframework")
                                                : n.startsWith("org.aspectj.")
                                                        ? artifact.groupId().equals("org.aspectj")
                                                        : n.startsWith("javax.inject.")
                                                                ? artifact.groupId().equals("javax.inject")
                                                                : n.startsWith("jakarta.inject.")
                                                                        ? artifact.groupId().equals("jakarta.inject")
                                                                        : n.startsWith("javax.annotation.")
                                                                                ? Set.of("javax.annotation",
                                                                                        "jakarta.annotation")
                                                                                        .contains(artifact.groupId())
                                                                                : n.startsWith("jakarta.annotation.")
                                                                                        ? artifact.groupId()
                                                                                                .equals("jakarta.annotation")
                                                                                        : n.startsWith("jakarta.transaction.")
                                                                                                ? artifact.groupId()
                                                                                                        .equals("jakarta.transaction")
                                                                                                : n.startsWith("javax.transaction.")
                                                                                                        ? Set.of("javax.transaction",
                                                                                                                "jakarta.transaction")
                                                                                                                .contains(artifact
                                                                                                                        .groupId())
                                                                                                        : false;
                if (!valid)
                    name = Optional.empty();
            }
            if (name.isEmpty()
                    && validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                    && framework.artifacts().isEmpty()) {
                if (resolved.size() == 1) {
                    String resolvedName = typeName(resolved.getFirst());
                    if (resolvedName != null && QUALIFIED_SPRING_ANNOTATIONS.contains(resolvedName)) {
                        name = Optional.of(resolvedName);
                    }
                } else {
                    name = sourceScopedSpringAnnotation(use, documentImports.get(use.span().document()));
                }
            }
            var document = Objects.requireNonNull(snapshotDocsById.get(use.span().document()));
            ConditionEvidence evidence = new ConditionEvidence.Source(document.identity(), document.contentDigest(),
                    Optional.of(use.span()), 0);
            annotations.computeIfAbsent(use.owner(), k -> new ArrayList<>()).add(new Annotation(use, name, evidence));
        }
    }

    static DocumentImports parseImportsForTest(String source) {
        return parseImports(source);
    }

    static DocumentImports parseImportsLegacyForTest(String source) {
        return parseImportsLegacy(source);
    }

    private static DocumentImports parseImportsLegacy(String source) {
        var explicit = new HashMap<String, String>();
        var wildcards = new HashSet<String>();
        var all = new LinkedHashSet<String>();
        if (source == null || source.isEmpty())
            return new DocumentImports(Map.of(), Set.of(), Set.of());
        String stripped = source.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "");
        for (String line : stripped.split("\\R")) {
            var matcher = IMPORT_STMT.matcher(line);
            if (!matcher.find())
                continue;
            String imported = matcher.group(1).trim();
            if (imported.isEmpty())
                continue;
            all.add(imported);
            if (imported.endsWith(".*")) {
                wildcards.add(imported.substring(0, imported.length() - 1));
            } else {
                int dot = imported.lastIndexOf('.');
                if (dot > 0 && dot + 1 < imported.length()) {
                    explicit.put(imported.substring(dot + 1), imported);
                }
                String alias = matcher.group(2);
                if (alias != null && !alias.isBlank()) {
                    explicit.put(alias.trim(), imported);
                }
            }
        }
        return new DocumentImports(Map.copyOf(explicit), Set.copyOf(wildcards), Set.copyOf(all));
    }

    private static DocumentImports parseImports(String source) {
        if (source == null || source.isEmpty())
            return new DocumentImports(Map.of(), Set.of(), Set.of());
        var explicit = new HashMap<String, String>();
        var wildcards = new HashSet<String>();
        var all = new LinkedHashSet<String>();
        int len = source.length();
        int i = 0;
        while (i < len) {
            i = skipWhitespaceAndComments(source, i, len);
            if (i >= len)
                break;
            char ch = source.charAt(i);
            if (ch == ';') {
                i++;
                continue;
            }
            if (ch == '"' || ch == '\'') {
                i = skipStringLiteral(source, i, len);
                continue;
            }
            if (ch == '@' || ch == '{' || ch == '}') {
                // Annotations or body braces mark the end of the file's package/import header.
                break;
            }
            int wordStart = i;
            while (i < len && Character.isJavaIdentifierPart(source.charAt(i)))
                i++;
            String kw = source.substring(wordStart, i);
            if (kw.equals("package")) {
                i = skipToEndOfHeaderStmt(source, i, len);
                continue;
            }
            if (!kw.equals("import")) {
                // Any non-package, non-import top-level declaration terminates the import header.
                break;
            }
            i = skipHorizontalWsAndBlockComments(source, i, len);
            if (i < len && startsWithWord(source, i, len, "static")) {
                i += 6;
                i = skipHorizontalWsAndBlockComments(source, i, len);
            }
            int pathStart = i;
            while (i < len) {
                char c = source.charAt(i);
                if (Character.isJavaIdentifierPart(c) || c == '.' || c == '*') {
                    i++;
                } else {
                    break;
                }
            }
            String imported = source.substring(pathStart, i);
            String alias = null;
            i = skipHorizontalWsAndBlockComments(source, i, len);
            if (i < len && startsWithWord(source, i, len, "as")) {
                i += 2;
                i = skipHorizontalWsAndBlockComments(source, i, len);
                int aliasStart = i;
                while (i < len && Character.isJavaIdentifierPart(source.charAt(i)))
                    i++;
                if (i > aliasStart)
                    alias = source.substring(aliasStart, i);
                i = skipHorizontalWsAndBlockComments(source, i, len);
            }
            if (i < len && source.charAt(i) == ';')
                i++;
            if (!imported.isEmpty() && Character.isJavaIdentifierStart(imported.charAt(0))) {
                all.add(imported);
                if (imported.endsWith(".*")) {
                    wildcards.add(imported.substring(0, imported.length() - 1));
                } else {
                    int dot = imported.lastIndexOf('.');
                    if (dot > 0 && dot + 1 < imported.length()) {
                        explicit.put(imported.substring(dot + 1), imported);
                    }
                    if (alias != null && !alias.isBlank()) {
                        explicit.put(alias, imported);
                    }
                }
            }
            // Skip any remaining tokens/comments on the same line.
            while (i < len && source.charAt(i) != '\n' && source.charAt(i) != '\r' && source.charAt(i) != ';') {
                if (source.charAt(i) == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                    i = skipBlockComment(source, i, len);
                } else if (source.charAt(i) == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                    while (i < len && source.charAt(i) != '\n' && source.charAt(i) != '\r')
                        i++;
                } else {
                    i++;
                }
            }
        }
        return new DocumentImports(Map.copyOf(explicit), Set.copyOf(wildcards), Set.copyOf(all));
    }

    private static boolean startsWithWord(String s, int i, int len, String word) {
        int wlen = word.length();
        if (i + wlen > len || !s.regionMatches(i, word, 0, wlen))
            return false;
        return i + wlen == len || !Character.isJavaIdentifierPart(s.charAt(i + wlen));
    }

    private static int skipWhitespaceAndComments(String s, int i, int len) {
        while (i < len) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '\ufeff') {
                i++;
            } else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && s.charAt(i) != '\n' && s.charAt(i) != '\r')
                    i++;
            } else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '*') {
                i = skipBlockComment(s, i, len);
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipHorizontalWsAndBlockComments(String s, int i, int len) {
        while (i < len) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') {
                i++;
            } else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '*') {
                i = skipBlockComment(s, i, len);
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipBlockComment(String s, int i, int len) {
        i += 2;
        int depth = 1;
        while (i < len && depth > 0) {
            if (s.charAt(i) == '/' && i + 1 < len && s.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (s.charAt(i) == '*' && i + 1 < len && s.charAt(i + 1) == '/') {
                depth--;
                i += 2;
            } else {
                i++;
            }
        }
        return i;
    }

    private static int skipStringLiteral(String s, int i, int len) {
        char q = s.charAt(i);
        if (q == '"' && i + 2 < len && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
            i += 3;
            while (i < len) {
                if (s.charAt(i) == '\\') {
                    i += 2;
                } else if (s.charAt(i) == '"' && i + 2 < len && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
                    return i + 3;
                } else {
                    i++;
                }
            }
            return len;
        }
        i++;
        while (i < len) {
            char c = s.charAt(i++);
            if (c == '\\' && i < len)
                i++;
            else if (c == q || c == '\n' || c == '\r')
                break;
        }
        return i;
    }

    private static int skipToEndOfHeaderStmt(String s, int i, int len) {
        while (i < len) {
            char c = s.charAt(i);
            if (c == ';')
                return i + 1;
            if (c == '\n' || c == '\r')
                return i + 1;
            if (c == '/' && i + 1 < len && s.charAt(i + 1) == '*')
                i = skipBlockComment(s, i, len);
            else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '/') {
                while (i < len && s.charAt(i) != '\n' && s.charAt(i) != '\r')
                    i++;
                return i;
            } else
                i++;
        }
        return i;
    }

    private static String writtenAnnotationName(AnnotationUseRecord use) {
        String sp = use.spelling().stripLeading();
        if (!sp.startsWith("@"))
            return "";
        int i = 1;
        while (i < sp.length() && Character.isWhitespace(sp.charAt(i)))
            i++;
        int start = i;
        while (i < sp.length() && (Character.isJavaIdentifierPart(sp.charAt(i)) || sp.charAt(i) == '.'))
            i++;
        return sp.substring(start, i);
    }

    private static Optional<String> sourceScopedSpringAnnotation(AnnotationUseRecord use, DocumentImports imports) {
        String raw = writtenAnnotationName(use);
        if (raw.isEmpty())
            return Optional.empty();
        if (raw.indexOf('.') >= 0) {
            return QUALIFIED_SPRING_ANNOTATIONS.contains(raw) ? Optional.of(raw) : Optional.empty();
        }
        if (imports != null) {
            String explicit = imports.explicitBySimpleName().get(raw);
            if (explicit != null) {
                return QUALIFIED_SPRING_ANNOTATIONS.contains(explicit) ? Optional.of(explicit) : Optional.empty();
            }
            if (!imports.wildcards().isEmpty()) {
                var wildcardMatches = new ArrayList<String>();
                for (String prefix : imports.wildcards()) {
                    String candidate = prefix + raw;
                    if (QUALIFIED_SPRING_ANNOTATIONS.contains(candidate)) {
                        wildcardMatches.add(candidate);
                    }
                }
                if (wildcardMatches.size() == 1) {
                    return Optional.of(wildcardMatches.getFirst());
                }
                if (wildcardMatches.size() > 1) {
                    return Optional.empty();
                }
                for (String prefix : imports.wildcards()) {
                    for (String nonSpring : NON_SPRING_WILDCARD_PREFIXES) {
                        if (prefix.startsWith(nonSpring)) {
                            return Optional.empty();
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** Declaration-only fallback for a captured explicit or unique wildcard import in a partial classpath. */
    Annotation webDeclarationAnnotation(Annotation annotation) {
        if (annotation.name().isPresent() || framework.completeClasspath()
                || validationMode != SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED) {
            return annotation;
        }
        var use = annotation.use();
        String written = writtenAnnotationName(use);
        var imports = documentImports.get(use.span().document());
        String qualified;
        if (written.contains(".")) {
            qualified = written;
        } else if (imports == null) {
            qualified = "";
        } else {
            String explicit = imports.explicitBySimpleName().get(written);
            if (explicit != null) {
                qualified = explicit;
            } else {
                var matches = new ArrayList<String>();
                for (String prefix : imports.wildcards()) {
                    if (WEB_WILDCARD_PACKAGES.contains(prefix)) {
                        String candidate = prefix + written;
                        if (QUALIFIED_SPRING_ANNOTATIONS.contains(candidate)) {
                            matches.add(candidate);
                        }
                    }
                }
                if (matches.size() != 1) {
                    return annotation;
                }
                boolean shadowedByProjectType = declarations.values().stream()
                        .anyMatch(d -> d.entity().origin() == EntityOrigin.PROJECT
                                && d.entity().kind() == EntityKind.TYPE
                                && simpleName(typeName(d.entity().identity())).equals(written));
                if (shadowedByProjectType) {
                    return annotation;
                }
                qualified = matches.getFirst();
            }
        }
        if (!QUALIFIED_SPRING_ANNOTATIONS.contains(qualified)) {
            return annotation;
        }
        var targets = annotationTargets.getOrDefault(List.of(use.owner(), use.span()), List.of()).stream()
                .distinct().toList();
        if (targets.size() > 1 || targets.stream().anyMatch(target ->
                !qualified.equals(typeName(target)) || declarations.get(target).entity().origin() == EntityOrigin.PROJECT)) {
            return annotation;
        }
        return new Annotation(use, Optional.of(qualified), annotation.evidence());
    }

    private static String simpleName(String fqn) {
        if (fqn == null) return "";
        int dot = fqn.lastIndexOf('.');
        int dollar = fqn.lastIndexOf('$');
        int cut = Math.max(dot, dollar);
        return cut >= 0 ? fqn.substring(cut + 1) : fqn;
    }

    /**
     * Observed EE/Spring namespace signal (javax.* vs jakarta.*) across source
     * imports, annotations and declarations.
     */
    public Optional<FrameworkGeneration.Namespace> observedNamespaceHint() {
        boolean hasJavax = false;
        boolean hasJakarta = false;
        for (var docImports : documentImports.values()) {
            for (String imp : docImports.allImports()) {
                if (isJakartaNamespace(imp))
                    hasJakarta = true;
                else if (isJavaxEeNamespace(imp))
                    hasJavax = true;
            }
        }
        for (var use : frontend.annotations()) {
            String sp = use.spelling().stripLeading();
            if (sp.startsWith("@")) {
                String raw = sp.substring(1).stripLeading();
                if (isJakartaNamespace(raw))
                    hasJakarta = true;
                else if (isJavaxEeNamespace(raw))
                    hasJavax = true;
            }
        }
        for (var list : annotations.values()) {
            for (var ann : list) {
                if (ann.name().isPresent()) {
                    String n = ann.name().get();
                    if (isJakartaNamespace(n))
                        hasJakarta = true;
                    else if (isJavaxEeNamespace(n))
                        hasJavax = true;
                }
            }
        }
        for (var decl : declarations.values()) {
            String fqn = JavaTypeName.fromCanonical(decl.entity().canonicalName()).map(JavaTypeName::qualifiedName)
                    .orElse(null);
            if (fqn != null) {
                if (isJakartaNamespace(fqn))
                    hasJakarta = true;
                else if (isJavaxEeNamespace(fqn))
                    hasJavax = true;
            }
        }
        if (hasJavax && !hasJakarta)
            return Optional.of(FrameworkGeneration.Namespace.JAVAX);
        if (hasJakarta && !hasJavax)
            return Optional.of(FrameworkGeneration.Namespace.JAKARTA);
        return Optional.empty();
    }

    private static boolean isJakartaNamespace(String name) {
        return name.startsWith("jakarta.");
    }

    private static boolean isJavaxEeNamespace(String name) {
        if (!name.startsWith("javax.") || JSR305_JAVAX_ANNOTATIONS.contains(name)
                || name.startsWith("javax.annotation.concurrent.")) {
            return false;
        }
        for (String prefix : JAVAX_EE_PREFIXES) {
            if (name.startsWith(prefix))
                return true;
        }
        return false;
    }

    private static boolean isSuppressibleUnresolvedDiagnostic(Diagnostic diag) {
        if (diag.severity() == DiagnosticSeverity.ERROR)
            return false;
        String code = diag.code();
        return code.equals("java.unresolved")
                || code.equals("frontend.unresolved")
                || code.equals("java.source-recovery")
                || code.equals("java.fast-architecture")
                || code.endsWith(".unresolved");
    }

    public ContentDigest identity() {
        return identity;
    }

    public AnalysisManifest manifest() {
        return manifest;
    }

    public FrontendResult frontend() {
        return frontend;
    }

    public SpringFrameworkEvidence framework() {
        return framework;
    }

    public SpringFrameworkEvidence.ValidationMode validationMode() {
        return validationMode;
    }

    public Map<EntityIdentity, DeclarationRecord> declarations() {
        return Collections.unmodifiableMap(declarations);
    }

    public List<Annotation> annotations(EntityIdentity owner) {
        return List.copyOf(annotations.getOrDefault(owner, List.of()));
    }

    /**
     * JDK Override is declaration metadata, not an unresolved Spring annotation.
     */
    public boolean javaOverride(Annotation annotation) {
        for (var target : annotationTargets.getOrDefault(List.of(annotation.use().owner(), annotation.use().span()),
                List.of())) {
            var decl = declarations.get(target);
            if (decl != null && decl.entity().origin() == EntityOrigin.JDK
                    && "java.lang.Override".equals(typeName(target))) {
                return true;
            }
        }
        return false;
    }

    public Optional<SpringFrameworkEvidence.Artifact> artifact(EntityIdentity type) {
        return Optional.ofNullable(artifacts.get(type));
    }

    public Optional<SpringFrameworkEvidence.Artifact> annotationArtifact(Annotation annotation) {
        var targets = annotationTargets
                .getOrDefault(List.of(annotation.use().owner(), annotation.use().span()), List.of()).stream().distinct()
                .toList();
        return targets.size() == 1 ? artifact(targets.getFirst()) : Optional.empty();
    }

    public Optional<EntityIdentity> owner(EntityIdentity member) {
        return Optional.ofNullable(owners.get(member));
    }

    public List<EntityIdentity> declaredMembers(EntityIdentity owner) {
        return declaredMembersByOwner.getOrDefault(owner, List.of());
    }

    /**
     * Resolves an unqualified type reference within a parsed document using its explicit imports.
     * Wildcard imports are only resolved when unambiguous against {@code knownFqns}.
     */
    public Optional<String> resolveImportedTypeName(
            SourceDocumentIdentity doc, String writtenName, Set<String> knownFqns) {
        if (writtenName == null || writtenName.isBlank()) return Optional.empty();
        String trimmed = writtenName.trim();
        if (trimmed.indexOf('.') >= 0) return Optional.of(trimmed);
        var imports = documentImports.get(doc);
        if (imports != null) {
            String explicit = imports.explicitBySimpleName().get(trimmed);
            if (explicit != null) return Optional.of(explicit);
        }
        if (knownFqns != null && !knownFqns.isEmpty()) {
            String pkg = packageByDoc.get(doc);
            if (pkg != null) {
                String samePkg = pkg.isEmpty() ? trimmed : pkg + "." + trimmed;
                if (knownFqns.contains(samePkg)) return Optional.of(samePkg);
            }
            String javaLang = "java.lang." + trimmed;
            if (knownFqns.contains(javaLang)) return Optional.of(javaLang);
            if (imports != null && !imports.wildcards().isEmpty()) {
                String unique = null;
                for (String prefix : imports.wildcards()) {
                    String candidate = prefix + trimmed;
                    if (knownFqns.contains(candidate)) {
                        if (unique != null && !unique.equals(candidate)) return Optional.empty();
                        unique = candidate;
                    }
                }
                if (unique != null) return Optional.of(unique);
            }
        }
        return Optional.empty();
    }

    public String typeName(EntityIdentity type) {
        var d = declarations.get(type);
        return d == null ? null
                : JavaTypeName.fromCanonical(d.entity().canonicalName()).map(JavaTypeName::qualifiedName).orElse(null);
    }

    public List<SemanticRelationship> relationships() {
        return relations;
    }

    public Set<EntityIdentity> ancestry(EntityIdentity type, int limit) {
        var result = new TreeSet<EntityIdentity>();
        var pending = new ArrayDeque<EntityIdentity>();
        pending.add(type);
        while (!pending.isEmpty() && result.size() < limit) {
            var next = pending.removeFirst();
            if (result.add(next))
                pending.addAll(parents.getOrDefault(next, List.of()));
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * Close only ordinary, non-generic source superclass chains from exact
     * declaration,
     * written-type and relationship evidence. Never infer closure from a truncated
     * ancestry set.
     */
    public SourceHierarchy sourceHierarchy(EntityIdentity type, int limit) {
        if (limit < 1)
            throw new IllegalArgumentException("Positive hierarchy limit required");
        var chain = new ArrayList<EntityIdentity>();
        var seen = new HashSet<EntityIdentity>();
        var problem = HierarchyProblem.NONE;
        EntityIdentity current = type;
        while (true) {
            if (chain.size() >= limit)
                return new SourceHierarchy(chain, HierarchyProblem.LIMIT);
            if (!seen.add(current))
                return new SourceHierarchy(chain, HierarchyProblem.CYCLE);
            var declaration = declarations.get(current);
            if (declaration == null || declaration.entity().origin() != EntityOrigin.PROJECT
                    || declaration.entity().kind() != EntityKind.TYPE || declaration.entity().declaration().isEmpty())
                return new SourceHierarchy(chain, HierarchyProblem.SOURCE_DECLARATION_MISSING);
            chain.add(current);
            var id = current;
            var shapeRec = typeShapesById.get(id);
            boolean ordinary = shapeRec != null && shapeRec.kind() == TypeDeclarationRecord.Kind.CLASS
                    && shapeRec.independent();
            String header = declaration.spelling();
            for (var annotation : annotations(current))
                header = header.replace(annotation.use().spelling(), " ");
            var matcher = ORDINARY_CLASS.matcher(header.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " "));
            boolean syntax = !header.contains("\\u") && matcher.find();
            if (problem == HierarchyProblem.NONE) {
                if (declaration.status() != SemanticStatus.RESOLVED)
                    problem = HierarchyProblem.SOURCE_TYPES_INCOMPLETE;
                else if (!ordinary || !syntax)
                    problem = HierarchyProblem.SOURCE_SHAPE_UNSUPPORTED;
            }
            var span = declaration.entity().declaration().orElseThrow();
            boolean suppressUnresolved = validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                    && framework.artifacts().isEmpty();
            boolean blockingDiagnostics = diagnosticsByDoc.getOrDefault(span.document(), List.of()).stream()
                    .filter(d -> d.severity() != DiagnosticSeverity.INFO)
                    .filter(d -> !suppressUnresolved || !isSuppressibleUnresolvedDiagnostic(d))
                    .map(d -> d.span().orElseThrow())
                    .anyMatch(s -> before(s.startLine(), s.startColumn(), span.endLine(), span.endColumn())
                            && before(span.startLine(), span.startColumn(), s.endLine(), s.endColumn()));
            if (problem == HierarchyProblem.NONE && blockingDiagnostics)
                problem = HierarchyProblem.SOURCE_TYPES_INCOMPLETE;
            var ownerTypes = typesByOwner.getOrDefault(id, List.of());
            var ownerRels = relationsBySource.getOrDefault(id, List.of());
            if (problem == HierarchyProblem.NONE) {
                var implemented = ownerTypes.stream().filter(t -> t.role().value().equals("java.implements")).toList();
                var interfaceEdges = ownerRels.stream().filter(r -> r.kind().value().equals("java.implements"))
                        .flatMap(r -> r.target() instanceof RelationshipTarget.Resolved target
                                ? java.util.stream.Stream.of(target.target())
                                : java.util.stream.Stream.empty())
                        .distinct().toList();
                int declared = matcher.group(2) == null ? 0 : matcher.group(2).split(",").length;
                if (declared > limit - chain.size())
                    problem = HierarchyProblem.LIMIT;
                else if (implemented.size() != declared || interfaceEdges.size() != declared)
                    problem = HierarchyProblem.PARENT_EVIDENCE_MISSING;
                else {
                    var targets = new HashSet<EntityIdentity>();
                    for (var implementedType : implemented) {
                        var value = implementedType.type();
                        if (value.status() != SemanticStatus.RESOLVED || value.target().isEmpty()) {
                            problem = HierarchyProblem.SOURCE_TYPES_INCOMPLETE;
                            break;
                        }
                        if (value.kind() != JavaType.Kind.DECLARED
                                || !safeImplementedInterface(value.target().orElseThrow(),
                                        value.components().isEmpty(), new HashSet<>(), 0)) {
                            problem = HierarchyProblem.SOURCE_SHAPE_UNSUPPORTED;
                            break;
                        }
                        targets.add(value.target().orElseThrow());
                    }
                    if (problem == HierarchyProblem.NONE && !targets.equals(new HashSet<>(interfaceEdges)))
                        problem = HierarchyProblem.PARENT_EVIDENCE_CONFLICT;
                }
            }
            var written = ownerTypes.stream().filter(t -> t.role().value().equals("java.extends")).toList();
            var edges = ownerRels.stream().filter(r -> r.kind().value().equals("java.extends"))
                    .flatMap(r -> r.target() instanceof RelationshipTarget.Resolved t
                            ? java.util.stream.Stream.of(t.target())
                            : java.util.stream.Stream.empty())
                    .distinct().toList();
            if (written.isEmpty() && edges.isEmpty())
                return new SourceHierarchy(chain,
                        problem != HierarchyProblem.NONE ? problem
                                : matcher.group(1) == null ? HierarchyProblem.NONE
                                        : HierarchyProblem.PARENT_EVIDENCE_MISSING);
            if (syntax && matcher.group(1) == null)
                return new SourceHierarchy(chain, HierarchyProblem.PARENT_EVIDENCE_CONFLICT);
            if (written.size() != 1 || edges.size() != 1)
                return new SourceHierarchy(chain, HierarchyProblem.PARENT_EVIDENCE_MISSING);
            var parent = written.getFirst().type();
            if (parent.target().isEmpty() || !parent.target().orElseThrow().equals(edges.getFirst()))
                return new SourceHierarchy(chain, HierarchyProblem.PARENT_EVIDENCE_CONFLICT);
            if (problem == HierarchyProblem.NONE) {
                if (parent.status() != SemanticStatus.RESOLVED)
                    problem = HierarchyProblem.SOURCE_TYPES_INCOMPLETE;
                else if (parent.kind() != JavaType.Kind.DECLARED || !parent.components().isEmpty())
                    problem = HierarchyProblem.SOURCE_SHAPE_UNSUPPORTED;
            }
            current = edges.getFirst();
            var terminal = declarations.get(current);
            if (terminal != null && terminal.entity().origin() == EntityOrigin.JDK
                    && "java.lang.Object".equals(typeName(current)))
                return new SourceHierarchy(chain, problem);
        }
    }

    private static final Set<String> SAFE_JDK_INTERFACES = Set.of(
            "java.io.Serializable", "java.lang.Cloneable", "java.lang.Comparable",
            "java.lang.AutoCloseable", "java.io.Closeable", "java.lang.Runnable",
            "java.util.concurrent.Callable", "java.util.EventListener");
    private static final Set<String> SAFE_SPRING_LIFECYCLE_INTERFACES = Set.of(
            "org.springframework.beans.factory.InitializingBean",
            "org.springframework.beans.factory.DisposableBean",
            "org.springframework.core.Ordered",
            "org.springframework.core.PriorityOrdered",
            "org.springframework.beans.factory.BeanNameAware",
            "org.springframework.context.ApplicationContextAware",
            "org.springframework.context.EnvironmentAware",
            "org.springframework.context.ResourceLoaderAware",
            "org.springframework.context.ApplicationEventPublisherAware",
            "org.springframework.beans.factory.BeanFactoryAware",
            "org.springframework.boot.CommandLineRunner",
            "org.springframework.boot.ApplicationRunner");
    private static final Set<String> BENIGN_JDK_ANNOTATIONS = Set.of(
            "java.lang.Deprecated", "java.lang.FunctionalInterface",
            "java.lang.Override", "java.lang.SafeVarargs", "java.lang.SuppressWarnings");
    private static final Pattern DEFAULT_MODIFIER_PATTERN = Pattern.compile("\\bdefault\\s+");

    private boolean safeImplementedInterface(
            EntityIdentity type, boolean nonParameterized, Set<EntityIdentity> visited, int depth) {
        if (depth >= 16 || !visited.add(type)) return false;
        var declaration = declarations.get(type);
        if (declaration == null || declaration.status() != SemanticStatus.RESOLVED) return false;
        EntityOrigin origin = declaration.entity().origin();
        String qualifiedName = typeName(type);
        if (origin == EntityOrigin.JDK && qualifiedName != null && SAFE_JDK_INTERFACES.contains(qualifiedName)) {
            return true;
        }
        if (origin == EntityOrigin.DEPENDENCY && nonParameterized && qualifiedName != null
                && SAFE_SPRING_LIFECYCLE_INTERFACES.contains(qualifiedName)) {
            if (artifacts.containsKey(type)
                    || (validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                            && framework.artifacts().isEmpty())) {
                return true;
            }
            return false;
        }
        if (!nonParameterized) return false;
        if (emptySourceMarker(type)) return true;
        var shape = typeShapesById.get(type);
        if (origin != EntityOrigin.PROJECT || declaration.entity().declaration().isEmpty()
                || !declaration.uncertainties().isEmpty() || !declaration.diagnostics().isEmpty()
                || shape == null || shape.kind() != TypeDeclarationRecord.Kind.INTERFACE || !shape.independent()) {
            return false;
        }
        if (hasNonBenignAnnotations(type)) return false;
        String ifaceHeader = declaration.spelling();
        if (ifaceHeader.contains("\\u")) return false;
        for (var annotation : annotations(type)) {
            ifaceHeader = ifaceHeader.replace(annotation.use().spelling(), " ");
        }
        var ifaceMatcher = PLAIN_INTERFACE.matcher(ifaceHeader.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " "));
        if (!ifaceMatcher.find()) return false;
        var span = declaration.entity().declaration().orElseThrow();
        boolean suppressUnresolved = validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                && framework.artifacts().isEmpty();
        boolean hasBlockingDiag = diagnosticsByDoc.getOrDefault(span.document(), List.of()).stream()
                .filter(d -> d.severity() != DiagnosticSeverity.INFO)
                .filter(d -> !suppressUnresolved || !isSuppressibleUnresolvedDiagnostic(d))
                .map(d -> d.span().orElseThrow())
                .anyMatch(s -> before(s.startLine(), s.startColumn(), span.endLine(), span.endColumn())
                        && before(span.startLine(), span.startColumn(), s.endLine(), s.endColumn()));
        if (hasBlockingDiag) return false;

        // Every declared member must be an abstract contract member without Spring/unknown metadata or default body.
        for (EntityIdentity member : declaredMembersByOwner.getOrDefault(type, List.of())) {
            var memberDecl = declarations.get(member);
            if (memberDecl == null || memberDecl.status() != SemanticStatus.RESOLVED) return false;
            if (hasNonBenignAnnotations(member)) return false;
            if (memberDecl.entity().kind() == EntityKind.METHOD) {
                if (memberDecl.spelling().contains("\\u")) return false;
                String stripped = memberDecl.spelling().replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " ");
                if (DEFAULT_MODIFIER_PATTERN.matcher(stripped).find()) return false;
            }
        }

        // All declared super-interfaces must match resolved edges and also be verified safe.
        int declaredExtends = ifaceMatcher.group(1) == null ? 0 : ifaceMatcher.group(1).split(",").length;
        var resolvedExtends = new HashSet<EntityIdentity>();
        for (var rel : relationsBySource.getOrDefault(type, List.of())) {
            if (!rel.kind().value().equals("java.extends")) continue;
            if (!(rel.target() instanceof RelationshipTarget.Resolved resolvedTarget)) return false;
            if (resolvedExtends.add(resolvedTarget.target())
                    && !safeImplementedInterface(resolvedTarget.target(), true, visited, depth + 1)) {
                return false;
            }
        }
        if (resolvedExtends.size() != declaredExtends) return false;
        // Reject parameterized super-interfaces on the project interface itself.
        for (var written : typesByOwner.getOrDefault(type, List.of())) {
            if (written.role().value().equals("java.extends")) {
                var wt = written.type();
                if (wt.status() != SemanticStatus.RESOLVED || wt.target().isEmpty()) return false;
                String superName = typeName(wt.target().orElseThrow());
                if (!wt.components().isEmpty() && (superName == null || !SAFE_JDK_INTERFACES.contains(superName))) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean hasNonBenignAnnotations(EntityIdentity owner) {
        for (var ann : annotations(owner)) {
            if (javaOverride(ann)) continue;
            var targets = annotationTargets.getOrDefault(List.of(ann.use().owner(), ann.use().span()), List.of());
            boolean benign = targets.size() == 1 && BENIGN_JDK_ANNOTATIONS.contains(typeName(targets.getFirst()));
            if (!benign) return true;
        }
        return false;
    }

    private boolean emptySourceMarker(EntityIdentity type) {
        var declaration = declarations.get(type);
        var shape = typeShapesById.get(type);
        if (declaration == null || declaration.status() != SemanticStatus.RESOLVED
                || declaration.entity().origin() != EntityOrigin.PROJECT || declaration.entity().declaration().isEmpty()
                || !declaration.uncertainties().isEmpty() || !declaration.diagnostics().isEmpty()
                || !annotations(type).isEmpty()
                || shape == null || shape.kind() != TypeDeclarationRecord.Kind.INTERFACE || !shape.independent())
            return false;
        String text = declaration.spelling();
        if (text.contains("\\u")
                || !EMPTY_MARKER.matcher(text.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " ")).matches())
            return false;
        if (relationsBySource.getOrDefault(type, List.of()).stream()
                .anyMatch(r -> Set.of("java.extends", "java.implements", "java.declares").contains(r.kind().value())))
            return false;
        var span = declaration.entity().declaration().orElseThrow();
        boolean suppressUnresolved = validationMode == SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED
                && framework.artifacts().isEmpty();
        return diagnosticsByDoc.getOrDefault(span.document(), List.of()).stream()
                .filter(d -> d.severity() != DiagnosticSeverity.INFO)
                .filter(d -> !suppressUnresolved || !isSuppressibleUnresolvedDiagnostic(d))
                .map(d -> d.span().orElseThrow())
                .noneMatch(s -> before(s.startLine(), s.startColumn(), span.endLine(), span.endColumn())
                        && before(span.startLine(), span.startColumn(), s.endLine(), s.endColumn()));
    }

    private static boolean before(int line, int column, int otherLine, int otherColumn) {
        return line < otherLine || line == otherLine && column < otherColumn;
    }

    public ConditionEvidence evidence(EntityIdentity entity) {
        var declaration = declarations.get(entity);
        if (declaration != null && declaration.entity().declaration().isPresent()) {
            var span = declaration.entity().declaration().orElseThrow();
            var doc = snapshotDocsById.get(span.document());
            if (doc != null)
                return new ConditionEvidence.Source(span.document(), doc.contentDigest(), Optional.of(span), 0);
        }
        return UniversalSpringEvidence.derived(identity, "entity:" + entity.value());
    }
}
