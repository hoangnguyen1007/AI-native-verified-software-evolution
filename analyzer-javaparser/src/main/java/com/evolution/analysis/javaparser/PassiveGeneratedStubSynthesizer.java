package com.evolution.analysis.javaparser;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.ModuleIdentity;
import com.evolution.analysis.contract.semantic.Diagnostic;
import com.evolution.analysis.contract.semantic.DiagnosticSeverity;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.evidence.AffectedOutput;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.evidence.EvidenceRequirement;
import com.evolution.analysis.evidence.EvidenceSubject;
import com.evolution.analysis.evidence.ProviderObservationReference;
import com.evolution.analysis.frontend.FrontendRequest;
import com.evolution.analysis.graph.GraphJson;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, purely passive (--build=off) stub synthesizer for code normally produced
 * by annotation processors or schema code generators (Lombok builders, MapStruct {@code *Impl},
 * Protobuf/gRPC stubs, and OpenAPI DTO/{@code *Api} interfaces).
 *
 * <p>Synthesized stubs live in an isolated {@link MemoryTypeSolver} tier strictly subordinate to
 * verified project sources, platform classes, and compiled dependency JARs. Every synthesized
 * reference is tagged with {@link TrustTier#SYNTHETIC_GENERATED_PASSIVE} and never promotes to
 * {@link TrustTier#COMPILER} or creates unbacked canonical {@code PROJECT}/{@code DEPENDENCY}
 * declarations.
 */
public final class PassiveGeneratedStubSynthesizer {
    public static final VersionedIdentifier PROVIDER =
            new VersionedIdentifier("java.passive-generated-stub", "u2.3-v1");
    public static final String REASON_CODE = "PASSIVE_GENERATED_STUB_SYNTHESIZED";

    private static final Set<String> LOMBOK_MEMBER_ANNOTATIONS = Set.of(
            "Data", "Value", "Getter", "Setter", "Builder", "SuperBuilder",
            "RequiredArgsConstructor", "AllArgsConstructor", "NoArgsConstructor",
            "With", "Delegate", "Slf4j", "Log4j2", "Log");

    private static final Map<String, String> SPRING_DATA_REPOSITORY_FQNS = Map.of(
            "JpaRepository", "org.springframework.data.jpa.repository.JpaRepository",
            "CrudRepository", "org.springframework.data.repository.CrudRepository",
            "PagingAndSortingRepository", "org.springframework.data.repository.PagingAndSortingRepository",
            "ListCrudRepository", "org.springframework.data.repository.ListCrudRepository",
            "MongoRepository", "org.springframework.data.mongodb.repository.MongoRepository",
            "ReactiveCrudRepository", "org.springframework.data.repository.reactive.ReactiveCrudRepository");

    private static final Set<String> SERVLET_API_FQNS = Set.of(
            "jakarta.servlet.http.HttpServletRequest",
            "jakarta.servlet.http.HttpServletResponse",
            "jakarta.servlet.http.HttpSession",
            "javax.servlet.http.HttpServletRequest",
            "javax.servlet.http.HttpServletResponse",
            "javax.servlet.http.HttpSession");

    private static final Pattern PROTO_PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([a-zA-Z0-9_.]+)\\s*;");
    private static final Pattern PROTO_JAVA_PACKAGE = Pattern.compile("(?m)^\\s*option\\s+java_package\\s*=\\s*\"([^\"]+)\"\\s*;");
    private static final Pattern PROTO_JAVA_OUTER = Pattern.compile("(?m)^\\s*option\\s+java_outer_classname\\s*=\\s*\"([^\"]+)\"\\s*;");
    private static final Pattern PROTO_JAVA_MULTI = Pattern.compile("(?m)^\\s*option\\s+java_multiple_files\\s*=\\s*(true|false)\\s*;");
    private static final Pattern PROTO_RPC = Pattern.compile(
            "rpc\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(\\s*(?:stream\\s+)?([A-Za-z0-9_.]+)\\s*\\)\\s*returns\\s*\\(\\s*(?:stream\\s+)?([A-Za-z0-9_.]+)\\s*\\)");

    public enum GeneratorKind {
        LOMBOK,
        MAPSTRUCT,
        PROTOBUF_GRPC,
        OPENAPI,
        SPRING_DATA_JPA,
        SERVLET
    }

    public record LombokMemberDescriptor(
            String ownerFqn,
            String annotationName,
            String memberName,
            String memberKind,
            String returnType,
            List<String> parameterTypes,
            TrustTier trustTier) {}

    public record SynthesizedStub(
            GeneratorKind generator,
            String qualifiedName,
            String javaSource,
            String sourceEvidence,
            TrustTier trustTier) {}

    private record BuilderCandidate(String ownerFqn, String packageName, String simpleName,
            boolean superBuilder, boolean toBuilder, String superSimpleOrFqn, List<FieldSpec> fields) {}

    private record FieldSpec(String name, String type) {}

    private record MapperCandidate(
            String mapperFqn,
            String packageName,
            String mapperSimpleName,
            boolean isInterface,
            boolean springComponent,
            List<String> usesTypes,
            List<MethodSig> methods) {}

    private record MethodSig(String returnType, String name, List<FieldSpec> params) {}

    private final List<BuilderCandidate> builderCandidates = new ArrayList<>();
    private final Map<String, List<FieldSpec>> observedFieldsByFqn = new LinkedHashMap<>();
    private final List<MapperCandidate> mapperCandidates = new ArrayList<>();
    private final Map<String, String> importedSimpleToFqn = new LinkedHashMap<>();
    private final Set<String> protobufImportedFqns = new LinkedHashSet<>();
    private final Set<String> openApiImportedFqns = new LinkedHashSet<>();
    private final Set<String> springDataRepoFqns = new LinkedHashSet<>();
    private final Set<String> servletImportedFqns = new LinkedHashSet<>();
    private final List<SynthesizedStub> synthesized = new ArrayList<>();
    private final List<CompilationUnit> workerTemplates = new ArrayList<>();
    private final EnumMap<GeneratorKind, Integer> generatorCounts = new EnumMap<>(GeneratorKind.class);
    private boolean hasPotentialTargets;

    boolean isActive() {
        return !builderCandidates.isEmpty() || !mapperCandidates.isEmpty() || !synthesized.isEmpty();
    }

    public int synthesizedCount() {
        return synthesized.size();
    }

    public List<SynthesizedStub> synthesizedStubs() {
        return List.copyOf(synthesized);
    }

    public List<String> synthesizedFqns() {
        return synthesized.stream().map(SynthesizedStub::qualifiedName).distinct().toList();
    }

    public Map<String, Integer> generatorSummary() {
        var summary = new TreeMap<String, Integer>();
        generatorCounts.forEach((k, v) -> summary.put(k.name(), v));
        return Collections.unmodifiableMap(summary);
    }

    void observeUnit(CompilationUnit unit) {
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        for (ImportDeclaration imp : unit.getImports()) {
            String name = imp.getNameAsString();
            if (!imp.isStatic() && !imp.isAsterisk()) {
                int dot = name.lastIndexOf('.');
                if (dot > 0) {
                    importedSimpleToFqn.putIfAbsent(name.substring(dot + 1), name);
                }
                if (name.endsWith("Grpc") || name.contains(".grpc.") || name.contains(".proto.")) {
                    protobufImportedFqns.add(name);
                }
                if (name.endsWith("Api") || name.endsWith("ApiDelegate")) {
                    openApiImportedFqns.add(name);
                }
                if (SPRING_DATA_REPOSITORY_FQNS.containsValue(name)) {
                    springDataRepoFqns.add(name);
                    hasPotentialTargets = true;
                }
                if (SERVLET_API_FQNS.contains(name)) {
                    servletImportedFqns.add(name);
                    hasPotentialTargets = true;
                }
            } else if (!imp.isStatic() && imp.isAsterisk()) {
                if ("jakarta.servlet.http".equals(name)) {
                    servletImportedFqns.add("jakarta.servlet.http.HttpServletRequest");
                    servletImportedFqns.add("jakarta.servlet.http.HttpServletResponse");
                    servletImportedFqns.add("jakarta.servlet.http.HttpSession");
                    hasPotentialTargets = true;
                } else if ("javax.servlet.http".equals(name)) {
                    servletImportedFqns.add("javax.servlet.http.HttpServletRequest");
                    servletImportedFqns.add("javax.servlet.http.HttpServletResponse");
                    servletImportedFqns.add("javax.servlet.http.HttpSession");
                    hasPotentialTargets = true;
                }
            }
        }
        for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
            if (type.getFullyQualifiedName().isEmpty()) continue;
            String fqn = type.getFullyQualifiedName().orElseThrow();
            var typeFields = new ArrayList<FieldSpec>();
            for (FieldDeclaration fd : type.getFields()) {
                if (fd.isStatic()) continue;
                for (VariableDeclarator vd : fd.getVariables()) {
                    typeFields.add(new FieldSpec(vd.getNameAsString(), vd.getType().asString()));
                }
            }
            if (type instanceof RecordDeclaration rec) {
                for (var param : rec.getParameters()) {
                    typeFields.add(new FieldSpec(param.getNameAsString(), param.getType().asString()));
                }
            }
            if (!typeFields.isEmpty()) {
                observedFieldsByFqn.put(fqn, List.copyOf(typeFields));
            }
            if (type instanceof ClassOrInterfaceDeclaration cid && cid.isInterface()) {
                for (var ext : cid.getExtendedTypes()) {
                    String extSimple = ext.getNameAsString();
                    String stdRepo = SPRING_DATA_REPOSITORY_FQNS.get(extSimple);
                    if (stdRepo != null) {
                        springDataRepoFqns.add(stdRepo);
                        hasPotentialTargets = true;
                    }
                }
            }
            boolean hasBuilder = false;
            boolean isSuperBuilder = false;
            boolean toBuilder = false;
            boolean hasMapper = false;
            boolean springMapper = false;
            var usesTypes = new ArrayList<String>();
            for (AnnotationExpr ann : type.getAnnotations()) {
                String id = ann.getName().getIdentifier();
                if ("Builder".equals(id) || "SuperBuilder".equals(id)) {
                    hasBuilder = true;
                    if ("SuperBuilder".equals(id)) isSuperBuilder = true;
                    if (hasToBuilderTrue(ann)) toBuilder = true;
                } else if ("Mapper".equals(id) && (ann.getNameAsString().equals("Mapper")
                        || ann.getNameAsString().equals("org.mapstruct.Mapper"))) {
                    hasMapper = true;
                    springMapper = hasSpringComponentModel(ann);
                    usesTypes.addAll(extractMapperUsesTypes(ann));
                }
            }
            if (hasBuilder) {
                hasPotentialTargets = true;
                String superRef = "";
                if (isSuperBuilder && type instanceof ClassOrInterfaceDeclaration cid && !cid.getExtendedTypes().isEmpty()) {
                    String rawSuper = cid.getExtendedTypes().get(0).getNameAsString();
                    superRef = rawSuper.contains(".") ? rawSuper
                            : importedSimpleToFqn.getOrDefault(rawSuper, pkg.isEmpty() ? rawSuper : pkg + "." + rawSuper);
                }
                builderCandidates.add(new BuilderCandidate(
                        fqn, pkg, type.getNameAsString(), isSuperBuilder, toBuilder, superRef, List.copyOf(typeFields)));
            }
            if (hasMapper && type instanceof ClassOrInterfaceDeclaration cid) {
                hasPotentialTargets = true;
                var methods = new ArrayList<MethodSig>();
                for (MethodDeclaration md : cid.getMethods()) {
                    if (md.isStatic() || md.isPrivate()) continue;
                    var params = new ArrayList<FieldSpec>(md.getParameters().size());
                    for (var p : md.getParameters()) {
                        params.add(new FieldSpec(p.getNameAsString(), p.getType().asString()));
                    }
                    methods.add(new MethodSig(md.getType().asString(), md.getNameAsString(), List.copyOf(params)));
                }
                mapperCandidates.add(new MapperCandidate(
                        fqn, pkg, cid.getNameAsString(), cid.isInterface(), springMapper,
                        List.copyOf(usesTypes), List.copyOf(methods)));
            }
        }
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            String m = call.getNameAsString();
            if ("newBlockingStub".equals(m) || "newStub".equals(m) || "newFutureStub".equals(m)) {
                call.getScope().ifPresent(scope -> {
                    String s = scope.toString();
                    if (s.contains(".") && !s.startsWith("this")) {
                        protobufImportedFqns.add(s);
                    } else if (importedSimpleToFqn.containsKey(s)) {
                        protobufImportedFqns.add(importedSimpleToFqn.get(s));
                    }
                });
            }
        }
    }

    void populate(FrontendRequest request, ResolutionEnvironment environment, JavaParser parser) {
        boolean hasProtoFiles = false;
        boolean hasOpenApiFiles = false;
        String protoPackageHint = null;
        String openApiPackageHint = null;
        for (var file : request.manifest().snapshot().files()) {
            String lower = file.path().toLowerCase(Locale.ROOT).replace('\\', '/');
            if (lower.endsWith(".proto")) {
                hasProtoFiles = true;
                protoPackageHint = inferPackageFromPath(lower, "/proto/");
            } else if ((lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".json"))
                    && (lower.contains("openapi") || lower.contains("swagger"))) {
                hasOpenApiFiles = true;
                openApiPackageHint = inferPackageFromPath(lower, "/openapi/");
            }
        }
        if (!hasPotentialTargets && !hasProtoFiles && !hasOpenApiFiles) {
            return;
        }

        // 1. Lombok companion builders (<Owner>Builder)
        for (BuilderCandidate candidate : builderCandidates) {
            String builderSimple = candidate.simpleName() + "Builder";
            String builderFqn = candidate.packageName().isEmpty()
                    ? builderSimple
                    : candidate.packageName() + "." + builderSimple;
            if (environment.isKnownInPrimarySolvers(builderFqn)) {
                continue;
            }
            var mergedFields = new LinkedHashMap<String, FieldSpec>();
            if (candidate.superBuilder() && !candidate.superSimpleOrFqn().isEmpty()) {
                for (FieldSpec sf : observedFieldsByFqn.getOrDefault(candidate.superSimpleOrFqn(), List.of())) {
                    mergedFields.putIfAbsent(sf.name(), sf);
                }
            }
            for (FieldSpec f : candidate.fields()) {
                mergedFields.putIfAbsent(f.name(), f);
            }
            String src = buildLombokBuilderSource(candidate, builderSimple, List.copyOf(mergedFields.values()));
            registerStub(new SynthesizedStub(
                    GeneratorKind.LOMBOK, builderFqn, src, candidate.ownerFqn(), TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                    environment, parser);
        }

        // 2. MapStruct *Impl generated classes
        for (MapperCandidate mapper : mapperCandidates) {
            String implSimple = mapper.mapperSimpleName() + "Impl";
            String implFqn = mapper.packageName().isEmpty()
                    ? implSimple
                    : mapper.packageName() + "." + implSimple;
            if (environment.isKnownInPrimarySolvers(implFqn)) {
                continue;
            }
            String src = buildMapStructImplSource(mapper, implSimple);
            registerStub(new SynthesizedStub(
                    GeneratorKind.MAPSTRUCT, implFqn, src, mapper.mapperFqn(), TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                    environment, parser);
        }

        // 3. Snapshot-evidenced Protobuf/gRPC stubs missing from compiled targets
        if (hasProtoFiles) {
            for (String refFqn : protobufImportedFqns) {
                if (environment.isKnownInPrimarySolvers(refFqn) || !refFqn.contains(".")) {
                    continue;
                }
                int dot = refFqn.lastIndexOf('.');
                String pkg = dot > 0 ? refFqn.substring(0, dot) : (protoPackageHint != null ? protoPackageHint : "generated.proto");
                String simple = dot > 0 ? refFqn.substring(dot + 1) : refFqn;
                String src = simple.endsWith("Grpc")
                        ? buildGrpcServiceSource(pkg, simple.substring(0, simple.length() - "Grpc".length()), List.of())
                        : buildProtoMessageSource(pkg, simple, List.of(), true);
                registerStub(new SynthesizedStub(
                        GeneratorKind.PROTOBUF_GRPC, refFqn, src, ".proto", TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                        environment, parser);
            }
        }

        // 4. Snapshot-evidenced OpenAPI API/DTO interfaces missing from compiled targets
        if (hasOpenApiFiles) {
            for (String refFqn : openApiImportedFqns) {
                if (environment.isKnownInPrimarySolvers(refFqn) || !refFqn.contains(".")) {
                    continue;
                }
                int dot = refFqn.lastIndexOf('.');
                String pkg = dot > 0 ? refFqn.substring(0, dot) : (openApiPackageHint != null ? openApiPackageHint : "generated.api");
                String simple = dot > 0 ? refFqn.substring(dot + 1) : refFqn;
                String src = "package " + pkg + ";\npublic interface " + simple + " {}\n";
                registerStub(new SynthesizedStub(
                        GeneratorKind.OPENAPI, refFqn, src, "openapi", TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                        environment, parser);
            }
        }

        // 5. Spring Data JPA/Mongo/Reactive repository CRUD base stubs missing under --build=off
        for (String repoFqn : springDataRepoFqns) {
            if (environment.isKnownInPrimarySolvers(repoFqn)) {
                continue;
            }
            String src = buildSpringDataRepositoryStubSource(repoFqn);
            if (!src.isEmpty()) {
                registerStub(new SynthesizedStub(
                        GeneratorKind.SPRING_DATA_JPA, repoFqn, src, "spring-data-repository",
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                        environment, parser);
            }
        }

        // 6. Jakarta/Javax Servlet HTTP interface stubs missing under --build=off
        var orderedServlets = new ArrayList<>(servletImportedFqns);
        orderedServlets.sort(Comparator.<String, Integer>comparing(s -> s.endsWith("HttpSession") ? 0 : 1)
                .thenComparing(Comparator.naturalOrder()));
        for (String servletFqn : orderedServlets) {
            if (environment.isKnownInPrimarySolvers(servletFqn)) {
                continue;
            }
            String src = buildServletStubSource(servletFqn);
            if (!src.isEmpty()) {
                registerStub(new SynthesizedStub(
                        GeneratorKind.SERVLET, servletFqn, src, "servlet-api",
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE),
                        environment, parser);
            }
        }
    }

    /** Clones compiled template CompilationUnits for lock-free parallel Pass 2 worker threads. */
    void populateWorkerSolvers(MemoryTypeSolver workerPassiveStubs, JavaSymbolSolver workerSymbolSolver) {
        if (workerPassiveStubs == null || workerTemplates.isEmpty()) return;
        for (CompilationUnit template : workerTemplates) {
            CompilationUnit cloned = template.clone();
            cloned.setData(Node.SYMBOL_RESOLVER_KEY, workerSymbolSolver);
            for (TypeDeclaration<?> type : cloned.findAll(TypeDeclaration.class)) {
                type.getFullyQualifiedName().ifPresent(fqn -> workerPassiveStubs.addDeclaration(fqn, type.resolve()));
            }
        }
    }

    Optional<Diagnostic> diagnostic() {
        if (synthesized.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(diagnosticFor(synthesized.size(), generatorSummary().toString()));
    }

    static Diagnostic diagnosticFor(int synthesizedCount, String generatorsSummary) {
        return new Diagnostic(
                DiagnosticSeverity.INFO,
                "java.passive-generated-stub",
                "Passively synthesized " + synthesizedCount + " generated stub type(s) under --build=off",
                Optional.empty(),
                Map.of(
                        "trustTier", TrustTier.SYNTHETIC_GENERATED_PASSIVE.name(),
                        "synthesizedCount", String.valueOf(synthesizedCount),
                        "generators", (generatorsSummary == null || generatorsSummary.isBlank()) ? "{}" : generatorsSummary));
    }

    Diagnostic toDiagnostic(ModuleIdentity module) {
        String summary = generatorSummary().toString();
        return new Diagnostic(
                DiagnosticSeverity.INFO,
                "java.passive-generated-stub",
                "Passively synthesized " + synthesized.size() + " generated stub type(s) under --build=off",
                Optional.empty(),
                Map.of(
                        "module", module.value(),
                        "trustTier", TrustTier.SYNTHETIC_GENERATED_PASSIVE.name(),
                        "synthesizedCount", String.valueOf(synthesized.size()),
                        "generators", summary.isBlank() ? "{}" : summary));
    }

    public CapabilityGapRecord toCapabilityGap(EvidenceContext context, ModuleIdentity module) {
        if (synthesized.isEmpty()) {
            throw new IllegalStateException("No passive stubs were synthesized");
        }
        var subject = new EvidenceSubject(EvidenceSubject.Kind.MODULE, module.value());
        var payloadDigest = ContentDigest.sha256Utf8(
                module.value() + ":" + String.join(",", synthesizedFqns()));
        var obsRef = ProviderObservationReference.create(
                PROVIDER,
                "java.passive-generated-stub",
                context.snapshotIdentity().value() != null
                        ? ContentDigest.sha256Utf8(context.snapshotIdentity().value())
                        : payloadDigest,
                payloadDigest);
        var req = new EvidenceRequirement(
                EvidenceRequirement.Kind.BUILD_MODEL,
                "build.annotation-processor-outputs",
                List.of(subject),
                EvidenceRequirement.AuthorizationClass.LOCAL_READ,
                List.of("Compiled generated sources or bytecode verify passively synthesized stubs."));
        var affected = new AffectedOutput(AffectedOutput.Kind.RELATIONSHIP_CATEGORY, "java.calls");
        var limitations = new ArrayList<String>();
        limitations.add("trustTier=" + TrustTier.SYNTHETIC_GENERATED_PASSIVE.name());
        limitations.add("synthesizedCount=" + synthesized.size());
        for (String fqn : synthesizedFqns()) {
            limitations.add("stub=" + fqn);
        }
        return CapabilityGapRecord.create(
                context,
                PROVIDER,
                "java.passive-generated-stub",
                REASON_CODE,
                subject,
                List.of(),
                List.of(obsRef),
                List.of(req),
                List.of(),
                List.of(affected),
                List.of(),
                List.of(toDiagnostic(module)),
                limitations);
    }

    /**
     * Purely inspects Lombok type/field annotations in a CompilationUnit and returns deterministic
     * passive member descriptors across all major Lombok annotations.
     */
    public static List<LombokMemberDescriptor> synthesizeLombokMemberDescriptors(CompilationUnit unit) {
        if (unit == null) return List.of();
        var descriptors = new ArrayList<LombokMemberDescriptor>();
        for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
            if (type.getFullyQualifiedName().isEmpty()) continue;
            String fqn = type.getFullyQualifiedName().orElseThrow();
            Set<String> anns = new LinkedHashSet<>();
            for (AnnotationExpr a : type.getAnnotations()) {
                String id = a.getName().getIdentifier();
                if (LOMBOK_MEMBER_ANNOTATIONS.contains(id)) {
                    anns.add(id);
                }
            }
            boolean hasFieldDelegate = type.getFields().stream().anyMatch(f -> hasAnnotation(f, "Delegate"));
            if (anns.isEmpty() && !hasFieldDelegate) continue;

            boolean classData = anns.contains("Data");
            boolean classValue = anns.contains("Value");
            boolean classGetter = classData || classValue || anns.contains("Getter");
            boolean classSetter = classData || anns.contains("Setter");
            boolean classWith = anns.contains("With");
            boolean classBuilder = anns.contains("Builder") || anns.contains("SuperBuilder");
            boolean classToBuilder = anns.contains("SuperBuilder")
                    || type.getAnnotations().stream().anyMatch(PassiveGeneratedStubSynthesizer::hasToBuilderTrue);

            var nonStaticFields = new ArrayList<FieldSpec>();
            var requiredFields = new ArrayList<FieldSpec>();
            for (FieldDeclaration fd : type.getFields()) {
                if (fd.isStatic()) continue;
                boolean fieldGetter = classGetter || hasAnnotation(fd, "Getter");
                boolean fieldSetter = !fd.isFinal() && (classSetter || hasAnnotation(fd, "Setter"));
                boolean fieldWith = classWith || hasAnnotation(fd, "With");
                boolean fieldDelegate = hasAnnotation(fd, "Delegate");
                boolean isNonNull = hasAnnotation(fd, "NonNull");
                for (VariableDeclarator vd : fd.getVariables()) {
                    String fName = vd.getNameAsString();
                    String fType = vd.getType().asString();
                    var spec = new FieldSpec(fName, fType);
                    nonStaticFields.add(spec);
                    if ((fd.isFinal() && vd.getInitializer().isEmpty()) || isNonNull) {
                        requiredFields.add(spec);
                    }
                    String cap = capitalize(fName);
                    if (fieldGetter) {
                        String prefix = ("boolean".equals(fType)) ? "is" : "get";
                        descriptors.add(new LombokMemberDescriptor(
                                fqn, classValue ? "Value" : (classData ? "Data" : "Getter"),
                                prefix + cap, "METHOD", fType, List.of(), TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                    }
                    if (fieldSetter) {
                        descriptors.add(new LombokMemberDescriptor(
                                fqn, classData ? "Data" : "Setter",
                                "set" + cap, "METHOD", "void", List.of(fType), TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                    }
                    if (fieldWith) {
                        descriptors.add(new LombokMemberDescriptor(
                                fqn, "With",
                                "with" + cap, "METHOD", fqn, List.of(fType), TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                    }
                    if (fieldDelegate) {
                        String targetSimple = fType.contains("<") ? fType.substring(0, fType.indexOf('<')).trim() : fType;
                        int dot = targetSimple.lastIndexOf('.');
                        if (dot >= 0) targetSimple = targetSimple.substring(dot + 1);
                        boolean matchedLocal = false;
                        for (TypeDeclaration<?> otherType : unit.findAll(TypeDeclaration.class)) {
                            if (otherType.getNameAsString().equals(targetSimple) && otherType instanceof ClassOrInterfaceDeclaration cid) {
                                matchedLocal = true;
                                for (MethodDeclaration md : cid.getMethods()) {
                                    if (md.isStatic() || md.isPrivate()) continue;
                                    descriptors.add(new LombokMemberDescriptor(
                                            fqn, "Delegate", md.getNameAsString(), "METHOD", md.getType().asString(),
                                            md.getParameters().stream().map(p -> p.getType().asString()).toList(),
                                            TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                                }
                            }
                        }
                        if (!matchedLocal) {
                            descriptors.add(new LombokMemberDescriptor(
                                    fqn, "Delegate", fName, "DELEGATE_FIELD", fType, List.of(),
                                    TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                        }
                    }
                }
            }
            if (anns.contains("NoArgsConstructor")) {
                descriptors.add(new LombokMemberDescriptor(
                        fqn, "NoArgsConstructor", type.getNameAsString(), "CONSTRUCTOR", fqn, List.of(),
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE));
            }
            if (classData || classValue || anns.contains("RequiredArgsConstructor")) {
                descriptors.add(new LombokMemberDescriptor(
                        fqn, "RequiredArgsConstructor", type.getNameAsString(), "CONSTRUCTOR", fqn,
                        requiredFields.stream().map(FieldSpec::type).toList(),
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE));
            }
            if (anns.contains("AllArgsConstructor") || classValue || classBuilder) {
                descriptors.add(new LombokMemberDescriptor(
                        fqn, anns.contains("AllArgsConstructor") ? "AllArgsConstructor" : "Builder",
                        type.getNameAsString(), "CONSTRUCTOR", fqn,
                        nonStaticFields.stream().map(FieldSpec::type).toList(),
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE));
            }
            if (classBuilder) {
                descriptors.add(new LombokMemberDescriptor(
                        fqn, anns.contains("SuperBuilder") ? "SuperBuilder" : "Builder",
                        "builder", "METHOD", fqn + "Builder", List.of(),
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                if (classToBuilder) {
                    descriptors.add(new LombokMemberDescriptor(
                            fqn, anns.contains("SuperBuilder") ? "SuperBuilder" : "Builder",
                            "toBuilder", "METHOD", fqn + "Builder", List.of(),
                            TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                }
            }
            for (String logAnn : List.of("Slf4j", "Log4j2", "Log")) {
                if (anns.contains(logAnn)) {
                    String loggerType = switch (logAnn) {
                        case "Slf4j" -> "org.slf4j.Logger";
                        case "Log4j2" -> "org.apache.logging.log4j.Logger";
                        default -> "java.util.logging.Logger";
                    };
                    descriptors.add(new LombokMemberDescriptor(
                            fqn, logAnn, "log", "FIELD", loggerType, List.of(),
                            TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                }
            }
        }
        return List.copyOf(descriptors);
    }

    /** Deterministically synthesizes Java message, enum, and gRPC stubs from a {@code .proto} definition. */
    public static List<SynthesizedStub> synthesizeFromProto(String protoPath, String protoText) {
        if (protoText == null || protoText.isBlank()) return List.of();
        String protoPkg = firstGroup(PROTO_PACKAGE, protoText, "generated.proto");
        String javaPkg = firstGroup(PROTO_JAVA_PACKAGE, protoText, protoPkg);
        String multiStr = firstGroup(PROTO_JAVA_MULTI, protoText, "false");
        boolean multipleFiles = "true".equalsIgnoreCase(multiStr);
        String defaultOuter = capitalize(stripExt(baseName(protoPath == null ? "Proto.proto" : protoPath)));
        String outerName = firstGroup(PROTO_JAVA_OUTER, protoText, defaultOuter);

        var stubs = new ArrayList<SynthesizedStub>();
        var blocks = extractProtoBlocks(protoText);
        var innerSources = new ArrayList<String>();

        for (ProtoBlock block : blocks) {
            if ("enum".equals(block.kind())) {
                String enumSrc = buildProtoEnumSource(multipleFiles ? javaPkg : "", block.name(), block.body(), multipleFiles);
                if (multipleFiles) {
                    stubs.add(new SynthesizedStub(
                            GeneratorKind.PROTOBUF_GRPC, javaPkg + "." + block.name(), enumSrc,
                            protoPath == null ? ".proto" : protoPath, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                } else {
                    innerSources.add(enumSrc);
                }
            } else if ("message".equals(block.kind())) {
                List<FieldSpec> fields = parseProtoFields(block.body());
                String msgSrc = buildProtoMessageSource(javaPkg, block.name(), fields, multipleFiles);
                if (multipleFiles) {
                    stubs.add(new SynthesizedStub(
                            GeneratorKind.PROTOBUF_GRPC, javaPkg + "." + block.name(), msgSrc,
                            protoPath == null ? ".proto" : protoPath, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
                } else {
                    innerSources.add(msgSrc);
                }
            } else if ("service".equals(block.kind())) {
                var rpcs = new ArrayList<MethodSig>();
                Matcher m = PROTO_RPC.matcher(block.body());
                while (m.find()) {
                    rpcs.add(new MethodSig(shortProtoRef(m.group(3)), decapitalize(m.group(1)),
                            List.of(new FieldSpec("request", shortProtoRef(m.group(2))))));
                }
                String grpcFqn = javaPkg + "." + block.name() + "Grpc";
                String grpcSrc = buildGrpcServiceSource(javaPkg, block.name(), rpcs);
                stubs.add(new SynthesizedStub(
                        GeneratorKind.PROTOBUF_GRPC, grpcFqn, grpcSrc,
                        protoPath == null ? ".proto" : protoPath, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
            }
        }
        if (!multipleFiles && !innerSources.isEmpty()) {
            var outer = new StringBuilder();
            if (!javaPkg.isEmpty()) outer.append("package ").append(javaPkg).append(";\n");
            outer.append("public final class ").append(outerName).append(" {\n");
            for (String inner : innerSources) {
                for (String line : inner.split("\n")) {
                    outer.append("    ").append(line).append('\n');
                }
            }
            outer.append("}\n");
            stubs.add(new SynthesizedStub(
                    GeneratorKind.PROTOBUF_GRPC, javaPkg + "." + outerName, outer.toString(),
                    protoPath == null ? ".proto" : protoPath, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        }
        return List.copyOf(stubs);
    }

    /** Deterministically synthesizes DTO POJOs and {@code *Api} interfaces from an OpenAPI YAML or JSON contract. */
    public static List<SynthesizedStub> synthesizeFromOpenApi(String specPath, String specText, String basePackage) {
        if (specText == null || specText.isBlank()) return List.of();
        String pkg = (basePackage == null || basePackage.isBlank()) ? "generated.api" : basePackage.trim();
        String trimmed = specText.stripLeading();
        if (trimmed.startsWith("{")) {
            return synthesizeFromOpenApiJson(specPath, trimmed, pkg);
        }
        return synthesizeFromOpenApiYaml(specPath, specText, pkg);
    }

    private static List<SynthesizedStub> synthesizeFromOpenApiJson(String specPath, String jsonText, String pkg) {
        Map<String, Object> root;
        try {
            root = GraphJson.object(GraphJson.read(jsonText, GraphJson.Limits.defaults()));
        } catch (RuntimeException invalid) {
            return List.of();
        }
        var stubs = new ArrayList<SynthesizedStub>();
        if (root.get("components") instanceof Map<?, ?> comps && comps.get("schemas") instanceof Map<?, ?> schemas) {
            for (var entry : schemas.entrySet()) {
                String schemaName = sanitizeIdentifier(String.valueOf(entry.getKey()), true);
                var fields = new ArrayList<FieldSpec>();
                if (entry.getValue() instanceof Map<?, ?> schemaMap
                        && schemaMap.get("properties") instanceof Map<?, ?> props) {
                    for (var prop : props.entrySet()) {
                        String propName = sanitizeIdentifier(String.valueOf(prop.getKey()), false);
                        String jType = openApiPropertyTypeJson(prop.getValue());
                        fields.add(new FieldSpec(propName, jType));
                    }
                }
                stubs.add(new SynthesizedStub(
                        GeneratorKind.OPENAPI,
                        pkg + ".model." + schemaName,
                        buildOpenApiDtoSource(pkg + ".model", schemaName, fields),
                        specPath == null ? "openapi.json" : specPath,
                        TrustTier.SYNTHETIC_GENERATED_PASSIVE));
            }
        }
        var opsByTag = new LinkedHashMap<String, List<MethodSig>>();
        if (root.get("paths") instanceof Map<?, ?> paths) {
            for (var pathEntry : paths.entrySet()) {
                if (!(pathEntry.getValue() instanceof Map<?, ?> pathMethods)) continue;
                for (var opEntry : pathMethods.entrySet()) {
                    String httpMethod = String.valueOf(opEntry.getKey()).toLowerCase(Locale.ROOT);
                    if (!Set.of("get", "post", "put", "delete", "patch").contains(httpMethod)) continue;
                    if (!(opEntry.getValue() instanceof Map<?, ?> opMap)) continue;
                    String opId = opMap.get("operationId") != null
                            ? sanitizeIdentifier(String.valueOf(opMap.get("operationId")), false)
                            : sanitizeIdentifier(httpMethod + pathEntry.getKey(), false);
                    String tag = "Default";
                    if (opMap.get("tags") instanceof List<?> tags && !tags.isEmpty()) {
                        tag = sanitizeIdentifier(String.valueOf(tags.getFirst()), true);
                    }
                    opsByTag.computeIfAbsent(tag, k -> new ArrayList<>())
                            .add(new MethodSig("Object", opId, List.of()));
                }
            }
        }
        for (var entry : opsByTag.entrySet()) {
            String ifaceName = entry.getKey().endsWith("Api") ? entry.getKey() : entry.getKey() + "Api";
            stubs.add(new SynthesizedStub(
                    GeneratorKind.OPENAPI,
                    pkg + ".api." + ifaceName,
                    buildOpenApiInterfaceSource(pkg + ".api", ifaceName, entry.getValue()),
                    specPath == null ? "openapi.json" : specPath,
                    TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        }
        return List.copyOf(stubs);
    }

    private static List<SynthesizedStub> synthesizeFromOpenApiYaml(String specPath, String yamlText, String pkg) {
        String[] lines = yamlText.replace("\r\n", "\n").split("\n");
        var schemas = new LinkedHashMap<String, List<FieldSpec>>();
        var opsByTag = new LinkedHashMap<String, List<MethodSig>>();
        String section = "";
        boolean inSchemas = false;
        String currentSchema = null;
        int currentSchemaIndent = -1;
        boolean inProps = false;
        int inPropsIndent = -1;
        String currentProp = null;
        int currentPropIndent = -1;
        String propRawType = "string";
        String propFormat = null;
        String propRef = null;

        String currentOpTag = "Default";
        String currentOpId = null;
        boolean inOpTags = false;
        int inOpTagsIndent = -1;

        for (String rawLine : lines) {
            String strippedComment = rawLine.replaceFirst("#.*$", "");
            String trimmed = strippedComment.trim();
            if (trimmed.isEmpty()) continue;
            int indent = leadingSpaces(strippedComment);

            if (indent == 0 && trimmed.endsWith(":")) {
                flushOpenApiProp(schemas, currentSchema, currentProp, propRef != null ? propRef : openApiScalarType(propRawType, propFormat));
                currentProp = null; propRawType = "string"; propFormat = null; propRef = null;
                flushOpenApiOp(opsByTag, currentOpTag, currentOpId);
                currentOpId = null; currentOpTag = "Default"; inOpTags = false;
                section = trimmed.substring(0, trimmed.length() - 1);
                inSchemas = false;
                inProps = false;
                continue;
            }
            if ("components".equals(section)) {
                if (trimmed.equals("schemas:")) {
                    inSchemas = true;
                    currentSchema = null;
                    inProps = false;
                    continue;
                }
                if (inSchemas) {
                    if (trimmed.equals("properties:")) {
                        inProps = true;
                        inPropsIndent = indent;
                        continue;
                    }
                    if (!inProps || indent <= currentSchemaIndent) {
                        if (trimmed.endsWith(":")) {
                            flushOpenApiProp(schemas, currentSchema, currentProp, propRef != null ? propRef : openApiScalarType(propRawType, propFormat));
                            currentProp = null; propRawType = "string"; propFormat = null; propRef = null;
                            currentSchema = sanitizeIdentifier(trimmed.substring(0, trimmed.length() - 1), true);
                            currentSchemaIndent = indent;
                            schemas.putIfAbsent(currentSchema, new ArrayList<>());
                            inProps = false;
                        }
                    } else if (inProps && indent > inPropsIndent) {
                        if (currentProp != null && indent > currentPropIndent) {
                            if (trimmed.startsWith("type:")) {
                                propRawType = unquote(trimmed.substring("type:".length()).trim());
                            } else if (trimmed.startsWith("format:")) {
                                propFormat = unquote(trimmed.substring("format:".length()).trim());
                            } else if (trimmed.startsWith("$ref:")) {
                                String ref = unquote(trimmed.substring("$ref:".length()).trim());
                                int slash = ref.lastIndexOf('/');
                                propRef = slash >= 0 ? sanitizeIdentifier(ref.substring(slash + 1), true) : "Object";
                            }
                        } else if (trimmed.endsWith(":")) {
                            flushOpenApiProp(schemas, currentSchema, currentProp, propRef != null ? propRef : openApiScalarType(propRawType, propFormat));
                            currentProp = sanitizeIdentifier(trimmed.substring(0, trimmed.length() - 1), false);
                            currentPropIndent = indent;
                            propRawType = "string";
                            propFormat = null;
                            propRef = null;
                        }
                    }
                }
            } else if ("paths".equals(section)) {
                if (inOpTags && indent <= inOpTagsIndent && !trimmed.startsWith("- ")) {
                    inOpTags = false;
                }
                if (trimmed.startsWith("operationId:")) {
                    flushOpenApiOp(opsByTag, currentOpTag, currentOpId);
                    currentOpId = sanitizeIdentifier(unquote(trimmed.substring("operationId:".length()).trim()), false);
                    inOpTags = false;
                } else if (trimmed.startsWith("tags:")) {
                    String rest = trimmed.substring("tags:".length()).trim();
                    if (rest.startsWith("[") && rest.endsWith("]")) {
                        String first = rest.substring(1, rest.length() - 1).split(",")[0].trim();
                        if (!first.isEmpty()) currentOpTag = sanitizeIdentifier(unquote(first), true);
                        inOpTags = false;
                    } else {
                        inOpTags = true;
                        inOpTagsIndent = indent;
                    }
                } else if (inOpTags && trimmed.startsWith("- ")) {
                    currentOpTag = sanitizeIdentifier(unquote(trimmed.substring(2).trim()), true);
                } else if (indent == 2 && trimmed.endsWith(":")) {
                    flushOpenApiOp(opsByTag, currentOpTag, currentOpId);
                    currentOpId = null; currentOpTag = "Default"; inOpTags = false;
                }
            }
        }
        flushOpenApiProp(schemas, currentSchema, currentProp, propRef != null ? propRef : openApiScalarType(propRawType, propFormat));
        flushOpenApiOp(opsByTag, currentOpTag, currentOpId);

        var stubs = new ArrayList<SynthesizedStub>();
        for (var e : schemas.entrySet()) {
            stubs.add(new SynthesizedStub(
                    GeneratorKind.OPENAPI,
                    pkg + ".model." + e.getKey(),
                    buildOpenApiDtoSource(pkg + ".model", e.getKey(), e.getValue()),
                    specPath == null ? "openapi.yaml" : specPath,
                    TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        }
        for (var e : opsByTag.entrySet()) {
            String ifaceName = e.getKey().endsWith("Api") ? e.getKey() : e.getKey() + "Api";
            stubs.add(new SynthesizedStub(
                    GeneratorKind.OPENAPI,
                    pkg + ".api." + ifaceName,
                    buildOpenApiInterfaceSource(pkg + ".api", ifaceName, e.getValue()),
                    specPath == null ? "openapi.yaml" : specPath,
                    TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        }
        return List.copyOf(stubs);
    }

    private void registerStub(SynthesizedStub stub, ResolutionEnvironment environment, JavaParser parser) {
        var rawParser = new JavaParser(new ParserConfiguration().setLanguageLevel(
                parser.getParserConfiguration().getLanguageLevel()));
        var symbolResolver = parser.getParserConfiguration().getSymbolResolver()
                .orElseGet(() -> new JavaSymbolSolver(environment.solver));
        var parsed = rawParser.parse(stub.javaSource());
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            return;
        }
        CompilationUnit template = parsed.getResult().orElseThrow();
        workerTemplates.add(template.clone());
        CompilationUnit rootUnit = template.clone();
        rootUnit.setData(Node.SYMBOL_RESOLVER_KEY, symbolResolver);
        boolean indexed = false;
        for (TypeDeclaration<?> td : rootUnit.findAll(TypeDeclaration.class)) {
            if (td.getFullyQualifiedName().isPresent()) {
                environment.passiveGeneratedStubs.addDeclaration(td.getFullyQualifiedName().orElseThrow(), td.resolve());
                indexed = true;
            }
        }
        if (indexed) {
            synthesized.add(stub);
            generatorCounts.merge(stub.generator(), 1, Integer::sum);
        }
    }

    private static String buildLombokBuilderSource(BuilderCandidate candidate, String builderSimple,
            List<FieldSpec> fields) {
        var sb = new StringBuilder();
        if (!candidate.packageName().isEmpty()) {
            sb.append("package ").append(candidate.packageName()).append(";\n");
        }
        sb.append("public class ").append(builderSimple).append(" {\n");
        sb.append("    public ").append(builderSimple).append("() {}\n");
        for (FieldSpec field : fields) {
            sb.append("    public ").append(builderSimple).append(' ').append(field.name())
                    .append('(').append(field.type()).append(" value) { return this; }\n");
        }
        if (candidate.superBuilder() || candidate.toBuilder()) {
            sb.append("    public ").append(builderSimple).append(" toBuilder() { return this; }\n");
        }
        sb.append("    public ").append(candidate.simpleName()).append(" build() { return null; }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildSpringDataRepositoryStubSource(String repoFqn) {
        int dot = repoFqn.lastIndexOf('.');
        String pkg = dot > 0 ? repoFqn.substring(0, dot) : "";
        String simple = dot > 0 ? repoFqn.substring(dot + 1) : repoFqn;
        var sb = new StringBuilder();
        if (!pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        sb.append("import java.util.*;\n");
        sb.append("public interface ").append(simple).append("<T, ID> {\n");
        sb.append("    Optional<T> findById(ID id);\n");
        sb.append("    List<T> findAll();\n");
        sb.append("    Iterable<T> findAllById(Iterable<ID> ids);\n");
        sb.append("    <S extends T> S save(S entity);\n");
        sb.append("    <S extends T> List<S> saveAll(Iterable<S> entities);\n");
        sb.append("    void delete(T entity);\n");
        sb.append("    void deleteById(ID id);\n");
        sb.append("    void deleteAll();\n");
        sb.append("    boolean existsById(ID id);\n");
        sb.append("    long count();\n");
        if ("JpaRepository".equals(simple)) {
            sb.append("    void flush();\n");
            sb.append("    <S extends T> S saveAndFlush(S entity);\n");
            sb.append("    T getReferenceById(ID id);\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildServletStubSource(String servletFqn) {
        int dot = servletFqn.lastIndexOf('.');
        String pkg = dot > 0 ? servletFqn.substring(0, dot) : "";
        String simple = dot > 0 ? servletFqn.substring(dot + 1) : servletFqn;
        var sb = new StringBuilder();
        if (!pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        sb.append("import java.util.*;\n");
        sb.append("import java.io.*;\n");
        sb.append("public interface ").append(simple).append(" {\n");
        switch (simple) {
            case "HttpServletRequest" -> {
                sb.append("    String getParameter(String name);\n");
                sb.append("    String getHeader(String name);\n");
                sb.append("    Enumeration<String> getHeaderNames();\n");
                sb.append("    String getMethod();\n");
                sb.append("    String getRequestURI();\n");
                sb.append("    String getContextPath();\n");
                sb.append("    Object getAttribute(String name);\n");
                sb.append("    void setAttribute(String name, Object o);\n");
                sb.append("    HttpSession getSession();\n");
                sb.append("    HttpSession getSession(boolean create);\n");
                sb.append("    BufferedReader getReader() throws IOException;\n");
            }
            case "HttpServletResponse" -> {
                sb.append("    void setStatus(int sc);\n");
                sb.append("    void setHeader(String name, String value);\n");
                sb.append("    void addHeader(String name, String value);\n");
                sb.append("    void setContentType(String type);\n");
                sb.append("    PrintWriter getWriter() throws IOException;\n");
                sb.append("    void sendError(int sc) throws IOException;\n");
                sb.append("    void sendRedirect(String location) throws IOException;\n");
            }
            case "HttpSession" -> {
                sb.append("    String getId();\n");
                sb.append("    Object getAttribute(String name);\n");
                sb.append("    void setAttribute(String name, Object value);\n");
                sb.append("    void removeAttribute(String name);\n");
                sb.append("    void invalidate();\n");
            }
            default -> {
                return "";
            }
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static boolean hasToBuilderTrue(AnnotationExpr ann) {
        for (MemberValuePair mvp : ann.findAll(MemberValuePair.class)) {
            if ("toBuilder".equals(mvp.getNameAsString())
                    && "true".equalsIgnoreCase(mvp.getValue().toString())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> extractMapperUsesTypes(AnnotationExpr ann) {
        var uses = new ArrayList<String>();
        for (MemberValuePair mvp : ann.findAll(MemberValuePair.class)) {
            if ("uses".equals(mvp.getNameAsString())) {
                String raw = mvp.getValue().toString();
                Matcher m = Pattern.compile("([A-Za-z_][A-Za-z0-9_.]*)\\.class").matcher(raw);
                while (m.find()) {
                    uses.add(m.group(1));
                }
            }
        }
        return uses;
    }

    private static String buildMapStructImplSource(MapperCandidate mapper, String implSimple) {
        var sb = new StringBuilder();
        if (!mapper.packageName().isEmpty()) {
            sb.append("package ").append(mapper.packageName()).append(";\n");
        }
        sb.append("public class ").append(implSimple)
                .append(mapper.isInterface() ? " implements " : " extends ")
                .append(mapper.mapperSimpleName()).append(" {\n");
        for (int ui = 0; ui < mapper.usesTypes().size(); ui++) {
            sb.append("    private ").append(mapper.usesTypes().get(ui)).append(" usedMapper").append(ui).append(";\n");
        }
        sb.append("    public ").append(implSimple).append("() {}\n");
        for (MethodSig sig : mapper.methods()) {
            sb.append("    @Override public ").append(sig.returnType()).append(' ').append(sig.name()).append('(');
            for (int i = 0; i < sig.params().size(); i++) {
                if (i > 0) sb.append(", ");
                FieldSpec p = sig.params().get(i);
                sb.append(p.type()).append(' ').append(p.name());
            }
            sb.append(") { ").append(defaultReturnStatement(sig.returnType())).append(" }\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildProtoEnumSource(String pkg, String name, String body, boolean topLevel) {
        var sb = new StringBuilder();
        if (topLevel && !pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        sb.append("public enum ").append(name).append(" {\n");
        var constants = new ArrayList<String>();
        for (String line : body.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("//") || t.startsWith("option ")) continue;
            int eq = t.indexOf('=');
            if (eq > 0) {
                String c = t.substring(0, eq).trim();
                if (c.matches("[A-Za-z_][A-Za-z0-9_]*")) constants.add(c);
            }
        }
        if (constants.isEmpty()) constants.add("UNKNOWN");
        sb.append("    ").append(String.join(", ", constants)).append(";\n");
        sb.append("    public int getNumber() { return ordinal(); }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildProtoMessageSource(String pkg, String name, List<FieldSpec> fields, boolean topLevel) {
        var sb = new StringBuilder();
        if (topLevel && !pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        sb.append("public ").append(topLevel ? "" : "static ").append("final class ").append(name).append(" {\n");
        sb.append("    private ").append(name).append("() {}\n");
        sb.append("    public static ").append(name).append(" getDefaultInstance() { return new ").append(name).append("(); }\n");
        sb.append("    public static Builder newBuilder() { return new Builder(); }\n");
        sb.append("    public static ").append(name).append(" parseFrom(byte[] data) { return new ").append(name).append("(); }\n");
        sb.append("    public byte[] toByteArray() { return new byte[0]; }\n");
        for (FieldSpec f : fields) {
            sb.append("    public ").append(f.type()).append(" get").append(capitalize(f.name())).append("() { ")
                    .append(defaultReturnStatement(f.type())).append(" }\n");
        }
        sb.append("    public static final class Builder {\n");
        sb.append("        private Builder() {}\n");
        for (FieldSpec f : fields) {
            sb.append("        public Builder set").append(capitalize(f.name()))
                    .append('(').append(f.type()).append(" value) { return this; }\n");
        }
        sb.append("        public ").append(name).append(" build() { return new ").append(name).append("(); }\n");
        sb.append("    }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildGrpcServiceSource(String pkg, String serviceName, List<MethodSig> rpcs) {
        String grpcName = serviceName + "Grpc";
        var sb = new StringBuilder();
        if (!pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        sb.append("public final class ").append(grpcName).append(" {\n");
        sb.append("    private ").append(grpcName).append("() {}\n");
        sb.append("    public static ").append(serviceName).append("BlockingStub newBlockingStub(Object channel) { return new ").append(serviceName).append("BlockingStub(); }\n");
        sb.append("    public static ").append(serviceName).append("Stub newStub(Object channel) { return new ").append(serviceName).append("Stub(); }\n");
        sb.append("    public static ").append(serviceName).append("FutureStub newFutureStub(Object channel) { return new ").append(serviceName).append("FutureStub(); }\n");
        sb.append("    public static final class ").append(serviceName).append("BlockingStub {\n");
        for (MethodSig rpc : rpcs) {
            sb.append("        public ").append(rpc.returnType()).append(' ').append(rpc.name()).append('(')
                    .append(rpc.params().getFirst().type()).append(" request) { return null; }\n");
        }
        sb.append("    }\n");
        sb.append("    public static final class ").append(serviceName).append("Stub {}\n");
        sb.append("    public static final class ").append(serviceName).append("FutureStub {}\n");
        sb.append("    public static abstract class ").append(serviceName).append("ImplBase {}\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildOpenApiDtoSource(String pkg, String name, List<FieldSpec> fields) {
        var sb = new StringBuilder();
        sb.append("package ").append(pkg).append(";\n");
        sb.append("public class ").append(name).append(" {\n");
        for (FieldSpec f : fields) {
            sb.append("    private ").append(f.type()).append(' ').append(f.name()).append(";\n");
        }
        for (FieldSpec f : fields) {
            String cap = capitalize(f.name());
            sb.append("    public ").append(f.type()).append(" get").append(cap).append("() { return ").append(f.name()).append("; }\n");
            sb.append("    public void set").append(cap).append('(').append(f.type()).append(" v) { this.").append(f.name()).append(" = v; }\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String buildOpenApiInterfaceSource(String pkg, String ifaceName, List<MethodSig> ops) {
        var sb = new StringBuilder();
        sb.append("package ").append(pkg).append(";\n");
        sb.append("public interface ").append(ifaceName).append(" {\n");
        for (MethodSig op : ops) {
            sb.append("    ").append(op.returnType()).append(' ').append(op.name()).append("();\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static boolean hasAnnotation(FieldDeclaration fd, String simpleName) {
        for (AnnotationExpr a : fd.getAnnotations()) {
            if (simpleName.equals(a.getName().getIdentifier())) return true;
        }
        return false;
    }

    private static boolean hasSpringComponentModel(AnnotationExpr ann) {
        for (MemberValuePair mvp : ann.findAll(MemberValuePair.class)) {
            if ("componentModel".equals(mvp.getNameAsString())
                    && mvp.getValue() instanceof StringLiteralExpr sle
                    && "spring".equalsIgnoreCase(sle.asString())) {
                return true;
            }
        }
        return false;
    }

    private static String defaultReturnStatement(String returnType) {
        return switch (returnType) {
            case "void" -> "return;";
            case "boolean" -> "return false;";
            case "byte", "short", "int", "long", "char" -> "return 0;";
            case "float" -> "return 0.0f;";
            case "double" -> "return 0.0d;";
            default -> "return null;";
        };
    }

    private record ProtoBlock(String kind, String name, String body) {}

    private static List<ProtoBlock> extractProtoBlocks(String text) {
        var out = new ArrayList<ProtoBlock>();
        Pattern header = Pattern.compile("\\b(message|enum|service)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");
        int pos = 0;
        while (pos < text.length()) {
            Matcher m = header.matcher(text);
            if (!m.find(pos)) break;
            String kind = m.group(1);
            String name = m.group(2);
            int braceStart = m.end() - 1;
            int depth = 0;
            int idx = braceStart;
            for (; idx < text.length(); idx++) {
                char ch = text.charAt(idx);
                if (ch == '{') depth++;
                else if (ch == '}' && --depth == 0) break;
            }
            if (depth == 0) {
                out.add(new ProtoBlock(kind, name, text.substring(braceStart + 1, idx)));
                pos = idx + 1;
            } else {
                break;
            }
        }
        return out;
    }

    private static List<FieldSpec> parseProtoFields(String body) {
        var fields = new ArrayList<FieldSpec>();
        Pattern fieldPattern = Pattern.compile(
                "(?m)^\\s*(?:(repeated|optional|required)\\s+)?([A-Za-z0-9_.]+)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\d+[^;]*;");
        Matcher m = fieldPattern.matcher(body);
        while (m.find()) {
            boolean repeated = "repeated".equals(m.group(1));
            String protoType = m.group(2);
            String fieldName = snakeToCamel(m.group(3));
            String javaType = mapProtoType(protoType, repeated);
            fields.add(new FieldSpec(fieldName, javaType));
        }
        return fields;
    }

    private static String mapProtoType(String protoType, boolean repeated) {
        String scalar = switch (protoType) {
            case "string" -> "String";
            case "bool" -> repeated ? "Boolean" : "boolean";
            case "int32", "sint32", "sfixed32", "uint32", "fixed32" -> repeated ? "Integer" : "int";
            case "int64", "sint64", "sfixed64", "uint64", "fixed64" -> repeated ? "Long" : "long";
            case "double" -> repeated ? "Double" : "double";
            case "float" -> repeated ? "Float" : "float";
            case "bytes" -> "byte[]";
            default -> shortProtoRef(protoType);
        };
        return repeated ? "java.util.List<" + scalar + ">" : scalar;
    }

    private static String shortProtoRef(String raw) {
        if (raw == null || raw.isBlank()) return "Object";
        String clean = raw.startsWith(".") ? raw.substring(1) : raw;
        int dot = clean.lastIndexOf('.');
        return dot >= 0 ? clean.substring(dot + 1) : clean;
    }

    private static String openApiPropertyTypeJson(Object propObj) {
        if (!(propObj instanceof Map<?, ?> map)) return "String";
        Object refObj = map.get("$ref");
        if (refObj != null) {
            String ref = String.valueOf(refObj);
            int slash = ref.lastIndexOf('/');
            return slash >= 0 ? sanitizeIdentifier(ref.substring(slash + 1), true) : "Object";
        }
        String type = map.get("type") != null ? String.valueOf(map.get("type")) : "string";
        String format = map.get("format") != null ? String.valueOf(map.get("format")) : null;
        if ("array".equals(type)) {
            String itemType = openApiPropertyTypeJson(map.get("items"));
            return "java.util.List<" + box(itemType) + ">";
        }
        return openApiScalarType(type, format);
    }

    private static String openApiScalarType(String type, String format) {
        return switch (type == null ? "string" : type.toLowerCase(Locale.ROOT)) {
            case "integer" -> "int64".equals(format) ? "Long" : "Integer";
            case "number" -> "Double";
            case "boolean" -> "Boolean";
            case "array" -> "java.util.List<Object>";
            case "object" -> "java.util.Map<String, Object>";
            default -> "String";
        };
    }

    private static String box(String t) {
        return switch (t) {
            case "int" -> "Integer";
            case "long" -> "Long";
            case "boolean" -> "Boolean";
            case "double" -> "Double";
            default -> t;
        };
    }

    private static void flushOpenApiProp(Map<String, List<FieldSpec>> schemas, String schema, String prop, String type) {
        if (schema != null && prop != null) {
            schemas.computeIfAbsent(schema, k -> new ArrayList<>()).add(new FieldSpec(prop, type));
        }
    }

    private static void flushOpenApiOp(Map<String, List<MethodSig>> opsByTag, String tag, String opId) {
        if (opId != null && !opId.isEmpty()) {
            opsByTag.computeIfAbsent(tag == null || tag.isEmpty() ? "Default" : tag, k -> new ArrayList<>())
                    .add(new MethodSig("Object", opId, List.of()));
        }
    }

    private static int leadingSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return i;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String inferPackageFromPath(String normalizedPath, String marker) {
        int idx = normalizedPath.indexOf(marker);
        if (idx >= 0) {
            String rest = normalizedPath.substring(idx + marker.length());
            int slash = rest.lastIndexOf('/');
            if (slash > 0) {
                return rest.substring(0, slash).replace('/', '.');
            }
        }
        return null;
    }

    private static String firstGroup(Pattern pattern, String input, String fallback) {
        Matcher m = pattern.matcher(input);
        return m.find() ? m.group(1) : fallback;
    }

    private static String baseName(String path) {
        String p = path.replace('\\', '/');
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String snakeToCamel(String name) {
        if (!name.contains("_")) return name;
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_') {
                upper = true;
            } else if (upper) {
                sb.append(Character.toUpperCase(c));
                upper = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String sanitizeIdentifier(String raw, boolean pascalCase) {
        String cleaned = raw == null ? "Generated" : raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (cleaned.isEmpty() || Character.isDigit(cleaned.charAt(0))) {
            cleaned = "_" + cleaned;
        }
        return pascalCase ? capitalize(snakeToCamel(cleaned)) : decapitalize(snakeToCamel(cleaned));
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String decapitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }
}
