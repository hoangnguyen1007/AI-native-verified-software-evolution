package com.evolution.benchmark.frontend;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.InstanceOfExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import com.github.javaparser.ast.type.UnionType;
import com.github.javaparser.resolution.Context;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.*;
import com.github.javaparser.resolution.logic.MethodResolutionCapability;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.core.resolution.MethodUsageResolutionCapability;
import com.github.javaparser.symbolsolver.core.resolution.SymbolResolutionCapability;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.nio.file.Path;
import java.util.*;

/** JavaParser/SymbolSolver adapter for the shared observation model. */
public final class JavaParserFrontend implements SemanticFrontend {
    // JLS §8.4.3.3 final Object methods that subtypes cannot override.
    private static final Set<String> FINAL_OBJECT_METHODS = Set.of("getClass", "notify", "notifyAll", "wait");

    @Override public String id() { return "javaparser-symbolsolver-3.28.2"; }

    @Override public FrontendResult analyze(FrontendRequest request) {
        long start = System.nanoTime();
        List<Observation> observations = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        CombinedTypeSolver primarySolver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(request.sourceRoot()));
        for (Path entry : request.classpath()) {
            try {
                primarySolver.add(new JarTypeSolver(entry));
            } catch (java.io.IOException exception) {
                throw new IllegalArgumentException("cannot add JavaParser classpath entry " + entry, exception);
            }
        }
        JavaParser syntaxParser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        List<ParsedUnit> parsedUnits = new ArrayList<>();
        Map<String, Integer> explicitImportArities = new LinkedHashMap<>();
        Set<String> throwableFqns = new HashSet<>();
        Set<String> autoCloseableFqns = new HashSet<>();
        Set<String> iterableFqns = new HashSet<>();
        Set<String> sourceTypeFqns = new HashSet<>();
        Map<CompilationUnit, UnitImportContext> cuImports = new IdentityHashMap<>();
        List<TypeDeclaration<?>> rawTypes = new ArrayList<>();
        Map<TypeDeclaration<?>, CompilationUnit> typeToCu = new IdentityHashMap<>();

        for (Path file : FrontendSupport.javaFiles(request.sourceRoot())) {
            com.github.javaparser.ParseResult<CompilationUnit> parsed;
            try {
                parsed = syntaxParser.parse(file);
            } catch (java.io.IOException exception) {
                diagnostics.add(file + ": " + exception);
                continue;
            }
            if (parsed.getResult().isEmpty()) { diagnostics.add(file + ": " + parsed.getProblems()); continue; }
            CompilationUnit cu = parsed.getResult().orElseThrow();
            String relative = request.sourceRoot().relativize(file).toString().replace('\\', '/');
            parsedUnits.add(new ParsedUnit(relative, cu));
            collectImportAndJlsHints(
                    cu, explicitImportArities, throwableFqns, autoCloseableFqns, iterableFqns,
                    sourceTypeFqns, cuImports, rawTypes, typeToCu);
        }

        SourceIndex sourceIndex = buildSourceIndex(rawTypes, typeToCu, cuImports, sourceTypeFqns, primarySolver);

        Map<String, Integer> stubArities = new LinkedHashMap<>();
        Set<String> throwableStubFqns = new HashSet<>();
        Set<String> autoCloseableStubFqns = new HashSet<>();
        Set<String> iterableStubFqns = new HashSet<>();
        for (var entry : explicitImportArities.entrySet()) {
            String fqn = entry.getKey();
            if (!sourceTypeFqns.contains(fqn) && !isSolved(primarySolver, fqn)) {
                stubArities.put(fqn, entry.getValue());
                if (throwableFqns.contains(fqn)) throwableStubFqns.add(fqn);
                if (autoCloseableFqns.contains(fqn)) autoCloseableStubFqns.add(fqn);
                if (iterableFqns.contains(fqn)) iterableStubFqns.add(fqn);
            }
        }
        CombinedTypeSolver solver = new CombinedTypeSolver(primarySolver);
        if (!stubArities.isEmpty()) {
            solver.add(new ExplicitImportStubTypeSolver(
                    stubArities, throwableStubFqns, autoCloseableStubFqns, iterableStubFqns));
        }
        JavaSymbolSolver symbolResolver = new JavaSymbolSolver(solver);

        for (ParsedUnit unit : parsedUnits) {
            CompilationUnit cu = unit.cu();
            cu.setData(Node.SYMBOL_RESOLVER_KEY, symbolResolver);
            String relative = unit.relativePath();
            UnitImportContext unitCtx = cuImports.getOrDefault(cu, UnitImportContext.EMPTY);
            cu.findAll(MethodCallExpr.class).forEach(call -> {
                var range = call.getRange();
                if (range.isEmpty()) { diagnostics.add(relative + ": missing JavaParser range"); return; }
                var r = range.orElseThrow();
                Span span = new Span(r.begin.line, r.begin.column, r.end.line, r.end.column + 1);
                try {
                    ResolvedMethodDeclaration target = resolveCallOrChain(call);
                    String identity = target.getQualifiedSignature();
                    String declaringFqn = target.declaringType().getQualifiedName();
                    observations.add(new Observation(RelationshipCategory.CALLS, relative + "#call-site", identity,
                            List.of(), FrontendSupport.origin(declaringFqn, sourceTypeFqns), Path.of(relative), span,
                            ObservationState.RESOLVED, ""));
                } catch (RuntimeException exception) {
                    Optional<ResolvedFallbackTarget> fallback = resolveCallFallback(call, cu, unitCtx, sourceIndex, primarySolver);
                    if (fallback.isPresent()) {
                        ResolvedFallbackTarget resolved = fallback.orElseThrow();
                        observations.add(new Observation(RelationshipCategory.CALLS, relative + "#call-site",
                                resolved.qualifiedSignature(), List.of(), resolved.origin(), Path.of(relative), span,
                                ObservationState.RESOLVED, ""));
                    } else {
                        observations.add(Observation.unresolved(RelationshipCategory.CALLS, relative + "#call-site",
                                call.toString(), Path.of(relative), span, exception.getClass().getSimpleName() + ": " + exception.getMessage()));
                    }
                }
            });
        }
        return new FrontendResult(id(), observations, diagnostics, (System.nanoTime() - start) / 1_000_000);
    }

    private record ParsedUnit(String relativePath, CompilationUnit cu) {}

    private record TypeRef(String fqn, List<String> typeArgs, int arrayDim) {
        static TypeRef ofFqn(String fqn) {
            return new TypeRef(fqn, List.of(), 0);
        }
        boolean isKnown() {
            return fqn != null && !fqn.isEmpty();
        }
        String firstArg() {
            return typeArgs.isEmpty() ? null : typeArgs.getFirst();
        }
        String displayType() {
            return fqn + "[]".repeat(Math.max(0, arrayDim));
        }
    }

    private record SourceMethodInfo(
            String ownerFqn,
            String name,
            TypeRef returnType,
            List<String> paramDisplayTypes,
            boolean varargs,
            boolean isStatic,
            String qualifiedSignature) {}

    private record UnitImportContext(
            String pkg,
            Map<String, String> simpleToFqn,
            Set<String> wildcardPackages,
            Map<String, List<String>> explicitStaticMembers,
            Set<String> staticWildcardOwners) {
        static final UnitImportContext EMPTY = new UnitImportContext("", Map.of(), Set.of(), Map.of(), Set.of());
    }

    private record SourceIndex(
            Set<String> sourceTypeFqns,
            Map<String, List<SourceMethodInfo>> methodsByFqn,
            Map<String, List<String>> parentsByFqn,
            Map<String, Map<String, TypeRef>> fieldsByFqn) {}

    private record ResolvedFallbackTarget(String qualifiedSignature, TargetOrigin origin) {}

    private static boolean isSolved(TypeSolver solver, String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) return false;
        try {
            return solver.tryToSolveType(qualifiedName).isSolved();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static void collectImportAndJlsHints(
            CompilationUnit cu,
            Map<String, Integer> explicitImportArities,
            Set<String> throwableFqns,
            Set<String> autoCloseableFqns,
            Set<String> iterableFqns,
            Set<String> sourceTypeFqns,
            Map<CompilationUnit, UnitImportContext> cuImports,
            List<TypeDeclaration<?>> rawTypes,
            Map<TypeDeclaration<?>, CompilationUnit> typeToCu) {
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        Map<String, String> simpleToFqn = new LinkedHashMap<>();
        Set<String> wildcardPackages = new LinkedHashSet<>();
        Map<String, List<String>> explicitStaticMembers = new LinkedHashMap<>();
        Set<String> staticWildcardOwners = new LinkedHashSet<>();

        for (ImportDeclaration imp : cu.getImports()) {
            String name = imp.getNameAsString();
            if (imp.isStatic()) {
                if (imp.isAsterisk()) {
                    staticWildcardOwners.add(name);
                    if (name.contains(".")) {
                        explicitImportArities.putIfAbsent(name, 0);
                    }
                } else {
                    int dot = name.lastIndexOf('.');
                    if (dot > 0) {
                        String owner = name.substring(0, dot);
                        String member = name.substring(dot + 1);
                        explicitStaticMembers.computeIfAbsent(member, k -> new ArrayList<>()).add(owner);
                        explicitImportArities.putIfAbsent(owner, 0);
                    }
                }
                continue;
            }
            if (imp.isAsterisk()) {
                wildcardPackages.add(name);
                continue;
            }
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                simpleToFqn.putIfAbsent(name.substring(dot + 1), name);
                explicitImportArities.putIfAbsent(name, 0);
            }
        }
        cuImports.put(cu, new UnitImportContext(
                pkg,
                Map.copyOf(simpleToFqn),
                Collections.unmodifiableSet(wildcardPackages),
                Collections.unmodifiableMap(explicitStaticMembers),
                Collections.unmodifiableSet(staticWildcardOwners)));

        for (ClassOrInterfaceType cit : cu.findAll(ClassOrInterfaceType.class)) {
            int arity = cit.getTypeArguments().map(List::size).orElse(0);
            if (arity > 0) {
                String fqn = simpleToFqn.get(cit.getNameAsString());
                if (fqn != null) {
                    explicitImportArities.merge(fqn, arity, Math::max);
                }
            }
        }
        // JLS §14.20 catch, §8.4.6 throws, §14.18 throw new -> java.lang.Throwable
        for (CatchClause cc : cu.findAll(CatchClause.class)) {
            recordHintType(cc.getParameter().getType(), simpleToFqn, throwableFqns);
        }
        for (CallableDeclaration<?> callable : cu.findAll(CallableDeclaration.class)) {
            for (var thrown : callable.getThrownExceptions()) {
                recordHintType(thrown, simpleToFqn, throwableFqns);
            }
        }
        for (ThrowStmt ts : cu.findAll(ThrowStmt.class)) {
            if (ts.getExpression() instanceof ObjectCreationExpr oce) {
                recordHintType(oce.getType(), simpleToFqn, throwableFqns);
            }
        }
        // JLS §14.20.3 try-with-resources -> java.lang.AutoCloseable
        for (TryStmt ts : cu.findAll(TryStmt.class)) {
            for (Expression res : ts.getResources()) {
                if (res instanceof VariableDeclarationExpr vde) {
                    recordHintType(vde.getCommonType(), simpleToFqn, autoCloseableFqns);
                }
            }
        }
        // JLS §14.14.2 enhanced for statement -> java.lang.Iterable
        Map<String, Type> unitVars = new HashMap<>();
        cu.findAll(FieldDeclaration.class).forEach(fd -> fd.getVariables().forEach(v -> unitVars.putIfAbsent(v.getNameAsString(), v.getType())));
        cu.findAll(Parameter.class).forEach(p -> unitVars.put(p.getNameAsString(), p.getType()));
        cu.findAll(VariableDeclarationExpr.class).forEach(vde -> vde.getVariables().forEach(v -> unitVars.put(v.getNameAsString(), v.getType())));
        for (ForEachStmt fe : cu.findAll(ForEachStmt.class)) {
            String iterName = null;
            if (fe.getIterable() instanceof NameExpr ne) iterName = ne.getNameAsString();
            else if (fe.getIterable() instanceof FieldAccessExpr fae && fae.getScope() instanceof ThisExpr) iterName = fae.getNameAsString();
            if (iterName != null && unitVars.containsKey(iterName)) {
                recordHintType(unitVars.get(iterName), simpleToFqn, iterableFqns);
            }
        }
        for (TypeDeclaration<?> td : cu.findAll(TypeDeclaration.class)) {
            String fqn = td.getFullyQualifiedName().orElseGet(() -> pkg.isEmpty() ? td.getNameAsString() : pkg + "." + td.getNameAsString());
            sourceTypeFqns.add(fqn);
            rawTypes.add(td);
            typeToCu.put(td, cu);
        }
    }

    private static SourceIndex buildSourceIndex(
            List<TypeDeclaration<?>> rawTypes,
            Map<TypeDeclaration<?>, CompilationUnit> typeToCu,
            Map<CompilationUnit, UnitImportContext> cuImports,
            Set<String> sourceTypeFqns,
            TypeSolver primarySolver) {
        Map<String, List<SourceMethodInfo>> methodsByFqn = new LinkedHashMap<>();
        Map<String, List<String>> parentsByFqn = new LinkedHashMap<>();
        Map<String, Map<String, TypeRef>> fieldsByFqn = new LinkedHashMap<>();

        for (TypeDeclaration<?> td : rawTypes) {
            CompilationUnit cu = typeToCu.get(td);
            UnitImportContext ctx = cu != null ? cuImports.getOrDefault(cu, UnitImportContext.EMPTY) : UnitImportContext.EMPTY;
            String pkg = ctx.pkg();
            String fqn = td.getFullyQualifiedName().orElseGet(() -> pkg.isEmpty() ? td.getNameAsString() : pkg + "." + td.getNameAsString());

            Set<String> classTypeParams = new HashSet<>();
            if (td instanceof ClassOrInterfaceDeclaration cid) {
                for (TypeParameter tp : cid.getTypeParameters()) classTypeParams.add(tp.getNameAsString());
                var parents = new ArrayList<String>();
                for (ClassOrInterfaceType ext : cid.getExtendedTypes()) {
                    TypeRef tr = resolveAstType(ext, ctx, Set.of(), sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) parents.add(tr.fqn());
                }
                for (ClassOrInterfaceType impl : cid.getImplementedTypes()) {
                    TypeRef tr = resolveAstType(impl, ctx, Set.of(), sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) parents.add(tr.fqn());
                }
                if (!parents.isEmpty()) parentsByFqn.put(fqn, List.copyOf(parents));
            } else if (td instanceof RecordDeclaration rd) {
                for (TypeParameter tp : rd.getTypeParameters()) classTypeParams.add(tp.getNameAsString());
                var parents = new ArrayList<String>();
                parents.add("java.lang.Record");
                for (ClassOrInterfaceType impl : rd.getImplementedTypes()) {
                    TypeRef tr = resolveAstType(impl, ctx, Set.of(), sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) parents.add(tr.fqn());
                }
                parentsByFqn.put(fqn, List.copyOf(parents));
            } else if (td instanceof EnumDeclaration ed) {
                var parents = new ArrayList<String>();
                parents.add("java.lang.Enum");
                for (ClassOrInterfaceType impl : ed.getImplementedTypes()) {
                    TypeRef tr = resolveAstType(impl, ctx, Set.of(), sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) parents.add(tr.fqn());
                }
                parentsByFqn.put(fqn, List.copyOf(parents));
            }

            var fields = new LinkedHashMap<String, TypeRef>();
            for (FieldDeclaration fd : td.getFields()) {
                for (var vd : fd.getVariables()) {
                    TypeRef tr = resolveAstType(vd.getType(), ctx, classTypeParams, sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) fields.putIfAbsent(vd.getNameAsString(), tr);
                }
            }
            if (td instanceof RecordDeclaration rd) {
                for (Parameter comp : rd.getParameters()) {
                    TypeRef tr = resolveAstType(comp.getType(), ctx, classTypeParams, sourceTypeFqns, primarySolver);
                    if (tr.isKnown()) fields.putIfAbsent(comp.getNameAsString(), tr);
                }
            }
            if (!fields.isEmpty()) {
                fieldsByFqn.put(fqn, Map.copyOf(fields));
            }

            var methods = new ArrayList<SourceMethodInfo>();
            for (MethodDeclaration m : td.getMethods()) {
                Set<String> allTypeParams = new HashSet<>(classTypeParams);
                for (TypeParameter tp : m.getTypeParameters()) allTypeParams.add(tp.getNameAsString());
                TypeRef retType = resolveAstType(m.getType(), ctx, allTypeParams, sourceTypeFqns, primarySolver);
                var pTypes = new ArrayList<String>(m.getParameters().size());
                boolean varargs = false;
                for (Parameter p : m.getParameters()) {
                    if (p.isVarArgs()) varargs = true;
                    TypeRef pRef = resolveAstType(p.getType(), ctx, allTypeParams, sourceTypeFqns, primarySolver);
                    String rendered = pRef.displayType();
                    if (p.isVarArgs()) rendered += "...";
                    pTypes.add(rendered);
                }
                String sig = fqn + "." + m.getNameAsString() + "(" + String.join(", ", pTypes) + ")";
                methods.add(new SourceMethodInfo(fqn, m.getNameAsString(), retType, List.copyOf(pTypes), varargs, m.isStatic(), sig));
            }
            if (td instanceof RecordDeclaration rd) {
                for (Parameter comp : rd.getParameters()) {
                    String compName = comp.getNameAsString();
                    boolean alreadyExplicit = methods.stream().anyMatch(m -> m.name().equals(compName) && m.paramDisplayTypes().isEmpty());
                    if (!alreadyExplicit) {
                        TypeRef retType = resolveAstType(comp.getType(), ctx, classTypeParams, sourceTypeFqns, primarySolver);
                        methods.add(new SourceMethodInfo(fqn, compName, retType, List.of(), false, false, fqn + "." + compName + "()"));
                    }
                }
            }
            if (!methods.isEmpty()) {
                methodsByFqn.put(fqn, List.copyOf(methods));
            }
        }
        return new SourceIndex(
                Collections.unmodifiableSet(sourceTypeFqns),
                Collections.unmodifiableMap(methodsByFqn),
                Collections.unmodifiableMap(parentsByFqn),
                Collections.unmodifiableMap(fieldsByFqn));
    }

    private static void recordHintType(Type type, Map<String, String> simpleToFqn, Set<String> hintFqns) {
        if (type instanceof UnionType ut) {
            for (var el : ut.getElements()) recordHintType(el, simpleToFqn, hintFqns);
            return;
        }
        if (type instanceof ClassOrInterfaceType cit) {
            String raw = cit.getNameWithScope();
            String fqn = raw.indexOf('.') > 0 ? raw : simpleToFqn.get(raw);
            if (fqn != null && !fqn.isBlank()) hintFqns.add(fqn);
        }
    }

    private static TypeRef resolveAstType(
            Type type,
            UnitImportContext ctx,
            Set<String> typeParamNames,
            Set<String> sourceTypeFqns,
            TypeSolver primarySolver) {
        if (type == null || type.isVarType()) return new TypeRef("", List.of(), 0);
        if (type.isPrimitiveType() || type.isVoidType()) {
            return new TypeRef(type.asString(), List.of(), 0);
        }
        if (type.isArrayType()) {
            var arr = type.asArrayType();
            int dims = 1;
            Type component = arr.getComponentType();
            while (component.isArrayType()) {
                dims++;
                component = component.asArrayType().getComponentType();
            }
            TypeRef base = resolveAstType(component, ctx, typeParamNames, sourceTypeFqns, primarySolver);
            return new TypeRef(base.fqn(), base.typeArgs(), base.arrayDim() + dims);
        }
        if (type instanceof ClassOrInterfaceType cit) {
            String raw = cit.getNameWithScope();
            if (typeParamNames.contains(raw)) {
                return new TypeRef(raw, List.of(), 0);
            }
            String fqn = resolveTypeNameToFqn(raw, ctx, sourceTypeFqns, primarySolver);
            List<String> args = new ArrayList<>();
            if (cit.getTypeArguments().isPresent()) {
                for (Type arg : cit.getTypeArguments().orElseThrow()) {
                    if (arg.isWildcardType()) {
                        var wt = arg.asWildcardType();
                        if (wt.getExtendedType().isPresent()) {
                            args.add(resolveAstType(wt.getExtendedType().orElseThrow(), ctx, typeParamNames, sourceTypeFqns, primarySolver).fqn());
                        } else {
                            args.add("java.lang.Object");
                        }
                    } else {
                        args.add(resolveAstType(arg, ctx, typeParamNames, sourceTypeFqns, primarySolver).fqn());
                    }
                }
            }
            return new TypeRef(fqn, List.copyOf(args), 0);
        }
        return new TypeRef(type.asString(), List.of(), 0);
    }

    private static String resolveTypeNameToFqn(
            String rawName,
            UnitImportContext ctx,
            Set<String> sourceTypeFqns,
            TypeSolver primarySolver) {
        if (rawName == null || rawName.isBlank()) return "";
        int firstDot = rawName.indexOf('.');
        if (firstDot > 0) {
            String head = rawName.substring(0, firstDot);
            String importedHead = ctx.simpleToFqn().get(head);
            if (importedHead != null) {
                return importedHead + rawName.substring(firstDot);
            }
            return rawName;
        }
        String imported = ctx.simpleToFqn().get(rawName);
        if (imported != null) return imported;
        if (ctx.pkg() != null && !ctx.pkg().isEmpty()) {
            String samePkg = ctx.pkg() + "." + rawName;
            if (sourceTypeFqns.contains(samePkg)) return samePkg;
        }
        String javaLang = "java.lang." + rawName;
        if (isSolved(primarySolver, javaLang)) return javaLang;
        if (!ctx.wildcardPackages().isEmpty()) {
            String uniqueMatch = null;
            int matches = 0;
            for (String wPkg : ctx.wildcardPackages()) {
                String cand = wPkg + "." + rawName;
                if (sourceTypeFqns.contains(cand) || isSolved(primarySolver, cand)) {
                    uniqueMatch = cand;
                    matches++;
                    if (matches > 1) break;
                }
            }
            if (matches == 1) return uniqueMatch;
        }
        if (ctx.pkg() != null && !ctx.pkg().isEmpty()) return ctx.pkg() + "." + rawName;
        return rawName;
    }

    private static Optional<ResolvedFallbackTarget> resolveCallFallback(
            MethodCallExpr call,
            CompilationUnit cu,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver) {
        if (call.getScope().isEmpty()) {
            Optional<TypeDeclaration<?>> enclosingOpt = findEnclosingType(call);
            if (enclosingOpt.isPresent()) {
                String enclosingFqn = enclosingOpt.orElseThrow().getFullyQualifiedName()
                        .orElseGet(() -> ctx.pkg().isEmpty()
                                ? enclosingOpt.orElseThrow().getNameAsString()
                                : ctx.pkg() + "." + enclosingOpt.orElseThrow().getNameAsString());
                Optional<SourceMethodInfo> ownMatch = matchSourceHierarchyMethod(
                        call, enclosingFqn, false, ctx, index, primarySolver);
                if (ownMatch.isPresent()) {
                    return Optional.of(new ResolvedFallbackTarget(ownMatch.orElseThrow().qualifiedSignature(), TargetOrigin.PROJECT));
                }
            }
            return resolveStaticImportCall(call, ctx, index, primarySolver);
        }

        Expression scope = unwrap(call.getScope().orElseThrow());
        if (scope instanceof SuperExpr) {
            Optional<TypeDeclaration<?>> enclosingOpt = findEnclosingType(call);
            if (enclosingOpt.isPresent()) {
                String enclosingFqn = enclosingOpt.orElseThrow().getFullyQualifiedName()
                        .orElseGet(() -> ctx.pkg().isEmpty()
                                ? enclosingOpt.orElseThrow().getNameAsString()
                                : ctx.pkg() + "." + enclosingOpt.orElseThrow().getNameAsString());
                for (String parentFqn : index.parentsByFqn().getOrDefault(enclosingFqn, List.of())) {
                    if (index.sourceTypeFqns().contains(parentFqn)) {
                        Optional<SourceMethodInfo> m = matchSourceHierarchyMethod(call, parentFqn, false, ctx, index, primarySolver);
                        if (m.isPresent()) {
                            return Optional.of(new ResolvedFallbackTarget(m.orElseThrow().qualifiedSignature(), TargetOrigin.PROJECT));
                        }
                    }
                }
            }
            return Optional.empty();
        }

        TypeRef receiver = inferExprType(scope, cu, ctx, index, primarySolver, 0);
        if (receiver == null || !receiver.isKnown() || receiver.arrayDim() > 0) {
            return Optional.empty();
        }
        String receiverFqn = receiver.fqn();
        if (index.sourceTypeFqns().contains(receiverFqn)) {
            Optional<SourceMethodInfo> sourceMatch = matchSourceHierarchyMethod(call, receiverFqn, false, ctx, index, primarySolver);
            if (sourceMatch.isPresent()) {
                return Optional.of(new ResolvedFallbackTarget(sourceMatch.orElseThrow().qualifiedSignature(), TargetOrigin.PROJECT));
            }
        }
        if (isSolved(primarySolver, receiverFqn)) {
            return resolveUniquePrimarySolverMethod(call, receiverFqn, ctx, index, primarySolver);
        }
        return Optional.empty();
    }

    private static Optional<ResolvedFallbackTarget> resolveStaticImportCall(
            MethodCallExpr call,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver) {
        String name = call.getNameAsString();
        var owners = new LinkedHashSet<String>();
        owners.addAll(ctx.explicitStaticMembers().getOrDefault(name, List.of()));
        owners.addAll(ctx.staticWildcardOwners());
        if (owners.isEmpty()) return Optional.empty();

        var matches = new LinkedHashMap<String, ResolvedFallbackTarget>();
        for (String ownerFqn : owners) {
            if (index.sourceTypeFqns().contains(ownerFqn)) {
                matchSourceHierarchyMethod(call, ownerFqn, true, ctx, index, primarySolver)
                        .ifPresent(m -> matches.putIfAbsent(m.qualifiedSignature(),
                                new ResolvedFallbackTarget(m.qualifiedSignature(), TargetOrigin.PROJECT)));
            } else if (isSolved(primarySolver, ownerFqn)) {
                resolveUniquePrimarySolverMethod(call, ownerFqn, ctx, index, primarySolver)
                        .ifPresent(t -> matches.putIfAbsent(t.qualifiedSignature(), t));
            }
        }
        return matches.size() == 1 ? Optional.of(matches.values().iterator().next()) : Optional.empty();
    }

    private static Optional<ResolvedFallbackTarget> resolveUniquePrimarySolverMethod(
            MethodCallExpr call,
            String ownerFqn,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver) {
        var solved = primarySolver.tryToSolveType(ownerFqn);
        if (!solved.isSolved()) return Optional.empty();
        String methodName = call.getNameAsString();
        int argCount = call.getArguments().size();

        List<ResolvedType> knownArgTypes = new ArrayList<>(argCount);
        for (Expression arg : call.getArguments()) {
            ResolvedType rt = null;
            try {
                rt = arg.calculateResolvedType();
            } catch (RuntimeException ignored) {
            }
            knownArgTypes.add(rt);
        }

        var uniqueBySig = new LinkedHashMap<String, ResolvedMethodDeclaration>();
        try {
            for (MethodUsage mu : solved.getCorrespondingDeclaration().getAllMethods()) {
                ResolvedMethodDeclaration decl = mu.getDeclaration();
                if (!decl.getName().equals(methodName)) continue;
                boolean varargs = decl.hasVariadicParameter();
                int pCount = decl.getNumberOfParams();
                if ((!varargs && pCount != argCount) || (varargs && argCount < pCount - 1)) continue;

                boolean compatible = true;
                for (int i = 0; i < argCount; i++) {
                    ResolvedType argRt = knownArgTypes.get(i);
                    if (argRt == null) continue;
                    int pIdx = varargs && i >= pCount - 1 ? pCount - 1 : i;
                    ResolvedType pType = decl.getParam(pIdx).getType();
                    if (pType.isTypeVariable()) continue;
                    if (varargs && i >= pCount - 1 && pType.isArray()) {
                        ResolvedType comp = pType.asArrayType().getComponentType();
                        if (comp.isTypeVariable() || comp.isAssignableBy(argRt) || pType.isAssignableBy(argRt)) {
                            continue;
                        }
                    }
                    if (!pType.isAssignableBy(argRt)) {
                        compatible = false;
                        break;
                    }
                }
                if (compatible) {
                    uniqueBySig.putIfAbsent(decl.getQualifiedSignature(), decl);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
        if (uniqueBySig.size() == 1) {
            ResolvedMethodDeclaration uniqueDecl = uniqueBySig.values().iterator().next();
            String sig = uniqueDecl.getQualifiedSignature();
            String declaringFqn = uniqueDecl.declaringType().getQualifiedName();
            return Optional.of(new ResolvedFallbackTarget(sig, FrontendSupport.origin(declaringFqn, index.sourceTypeFqns())));
        }
        return Optional.empty();
    }

    private static Optional<SourceMethodInfo> matchSourceHierarchyMethod(
            MethodCallExpr call,
            String receiverFqn,
            boolean staticOnly,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver) {
        String name = call.getNameAsString();
        int argCount = call.getArguments().size();
        var queue = new ArrayDeque<String>();
        var visited = new HashSet<String>();
        var byParamErasedSig = new LinkedHashMap<String, SourceMethodInfo>();
        queue.add(receiverFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!visited.add(cur)) continue;
            for (SourceMethodInfo m : index.methodsByFqn().getOrDefault(cur, List.of())) {
                if (staticOnly && !m.isStatic()) continue;
                if (!m.name().equals(name)) continue;
                int pCount = m.paramDisplayTypes().size();
                boolean arityOk = m.varargs() ? argCount >= pCount - 1 : argCount == pCount;
                if (!arityOk) continue;
                String erasedKey = m.name() + "(" + String.join(",", m.paramDisplayTypes()) + ")";
                byParamErasedSig.putIfAbsent(erasedKey, m);
            }
            for (String parent : index.parentsByFqn().getOrDefault(cur, List.of())) {
                if (index.sourceTypeFqns().contains(parent)) queue.add(parent);
            }
        }
        if (byParamErasedSig.isEmpty()) return Optional.empty();
        if (byParamErasedSig.size() == 1) {
            return Optional.of(byParamErasedSig.values().iterator().next());
        }
        // Multiple overloads with matching arity: narrow conservatively by known argument types.
        CompilationUnit cu = call.findCompilationUnit().orElse(null);
        List<TypeRef> argTypes = new ArrayList<>(argCount);
        for (Expression arg : call.getArguments()) {
            argTypes.add(cu != null ? inferExprType(arg, cu, ctx, index, primarySolver, 0) : null);
        }
        var narrowed = new ArrayList<SourceMethodInfo>();
        for (SourceMethodInfo cand : byParamErasedSig.values()) {
            boolean ok = true;
            for (int i = 0; i < argCount; i++) {
                TypeRef at = argTypes.get(i);
                if (at == null || !at.isKnown()) continue;
                int pIdx = cand.varargs() && i >= cand.paramDisplayTypes().size() - 1
                        ? cand.paramDisplayTypes().size() - 1 : i;
                String pDisp = cand.paramDisplayTypes().get(pIdx).replace("...", "");
                if ("java.lang.Object".equals(pDisp) || "null".equals(at.fqn())) continue;
                if (!isArgTypeCompatible(at.displayType(), pDisp, index, primarySolver)) {
                    ok = false;
                    break;
                }
            }
            if (ok) narrowed.add(cand);
        }
        return narrowed.size() == 1 ? Optional.of(narrowed.getFirst()) : Optional.empty();
    }

    private static boolean isArgTypeCompatible(
            String argType, String paramType, SourceIndex index, TypeSolver primarySolver) {
        if (argType.equals(paramType)) return true;
        if (argType.equals("int") && (paramType.equals("long") || paramType.equals("double") || paramType.equals("float") || paramType.equals("java.lang.Integer"))) return true;
        if (argType.equals("long") && (paramType.equals("double") || paramType.equals("float") || paramType.equals("java.lang.Long"))) return true;
        if (argType.equals("boolean") && paramType.equals("java.lang.Boolean")) return true;
        if (index.sourceTypeFqns().contains(argType)) {
            var q = new ArrayDeque<String>();
            var seen = new HashSet<String>();
            q.add(argType);
            while (!q.isEmpty()) {
                String cur = q.poll();
                if (!seen.add(cur)) continue;
                if (cur.equals(paramType)) return true;
                q.addAll(index.parentsByFqn().getOrDefault(cur, List.of()));
            }
        }
        if (isSolved(primarySolver, argType) && isSolved(primarySolver, paramType)) {
            try {
                var argDecl = primarySolver.solveType(argType);
                var paramDecl = primarySolver.solveType(paramType);
                return argDecl.canBeAssignedTo(paramDecl);
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
        return false;
    }

    private static TypeRef inferExprType(
            Expression expr,
            CompilationUnit cu,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver,
            int depth) {
        if (expr == null || depth > 8) return null;
        Expression scope = unwrap(expr);
        if (scope.isStringLiteralExpr()) return TypeRef.ofFqn("java.lang.String");
        if (scope.isIntegerLiteralExpr()) return TypeRef.ofFqn("int");
        if (scope.isLongLiteralExpr()) return TypeRef.ofFqn("long");
        if (scope.isBooleanLiteralExpr()) return TypeRef.ofFqn("boolean");
        if (scope.isDoubleLiteralExpr()) return TypeRef.ofFqn("double");
        if (scope.isCharLiteralExpr()) return TypeRef.ofFqn("char");
        if (scope.isNullLiteralExpr()) return TypeRef.ofFqn("null");

        if (scope instanceof ThisExpr) {
            return findEnclosingType(scope)
                    .map(t -> TypeRef.ofFqn(t.getFullyQualifiedName().orElse("")))
                    .filter(TypeRef::isKnown)
                    .orElse(null);
        }
        if (scope instanceof ObjectCreationExpr oce) {
            return resolveAstType(oce.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
        }
        if (scope instanceof CastExpr ce) {
            return resolveAstType(ce.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
        }
        try {
            ResolvedType rt = scope.calculateResolvedType();
            TypeRef fromSolver = resolvedTypeToTypeRef(rt);
            if (fromSolver != null && fromSolver.isKnown()) return fromSolver;
        } catch (RuntimeException ignored) {
        }

        if (scope instanceof NameExpr ne) {
            String varName = ne.getNameAsString();
            TypeRef localOrParam = lookupScopedVariableType(scope, varName, cu, ctx, index, primarySolver, depth + 1);
            if (localOrParam != null && localOrParam.isKnown()) return localOrParam;
            String directFqn = resolveTypeNameToFqn(varName, ctx, index.sourceTypeFqns(), primarySolver);
            if (index.sourceTypeFqns().contains(directFqn) || isSolved(primarySolver, directFqn)) {
                return TypeRef.ofFqn(directFqn);
            }
            return null;
        }
        if (scope instanceof FieldAccessExpr fae) {
            Expression ownerExpr = unwrap(fae.getScope());
            String fieldName = fae.getNameAsString();
            if (ownerExpr instanceof ThisExpr) {
                TypeRef self = inferExprType(ownerExpr, cu, ctx, index, primarySolver, depth + 1);
                return self != null ? lookupHierarchyField(self.fqn(), fieldName, index) : null;
            }
            TypeRef ownerType = inferExprType(ownerExpr, cu, ctx, index, primarySolver, depth + 1);
            if (ownerType != null && ownerType.isKnown()) {
                return lookupHierarchyField(ownerType.fqn(), fieldName, index);
            }
            return null;
        }
        if (scope instanceof MethodCallExpr innerCall) {
            try {
                ResolvedMethodDeclaration rmd = resolveCallOrChain(innerCall);
                ResolvedType ret = rmd.getReturnType();
                if (innerCall.getScope().isPresent()) {
                    try {
                        ResolvedType recv = innerCall.getScope().orElseThrow().calculateResolvedType();
                        if (recv.isReferenceType()) {
                            ret = substituteTypeParamsForMethod(recv.asReferenceType(), rmd, ret);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
                TypeRef tr = resolvedTypeToTypeRef(ret);
                if (tr != null && tr.isKnown()) return tr;
            } catch (RuntimeException ignored) {
            }
            if (innerCall.getScope().isPresent()) {
                TypeRef recv = inferExprType(innerCall.getScope().orElseThrow(), cu, ctx, index, primarySolver, depth + 1);
                if (recv != null && recv.isKnown()) {
                    if (index.sourceTypeFqns().contains(recv.fqn())) {
                        Optional<SourceMethodInfo> sm = matchSourceHierarchyMethod(
                                innerCall, recv.fqn(), false, ctx, index, primarySolver);
                        if (sm.isPresent()) return sm.orElseThrow().returnType();
                    }
                    TypeRef jdkUnwrapped = unwrapContainerCallReturnType(innerCall.getNameAsString(), recv);
                    if (jdkUnwrapped != null) return jdkUnwrapped;
                }
            } else {
                Optional<TypeDeclaration<?>> enc = findEnclosingType(innerCall);
                if (enc.isPresent()) {
                    String selfFqn = enc.orElseThrow().getFullyQualifiedName().orElse("");
                    Optional<SourceMethodInfo> sm = matchSourceHierarchyMethod(innerCall, selfFqn, false, ctx, index, primarySolver);
                    if (sm.isPresent()) return sm.orElseThrow().returnType();
                }
            }
        }
        return null;
    }

    private static TypeRef unwrapContainerCallReturnType(String methodName, TypeRef recv) {
        String elem = recv.firstArg();
        if (elem == null || elem.isEmpty()) return null;
        String fqn = recv.fqn();
        if ("java.util.Optional".equals(fqn) && ("get".equals(methodName) || "orElse".equals(methodName) || "orElseThrow".equals(methodName))) {
            return TypeRef.ofFqn(elem);
        }
        if (("iterator".equals(methodName) || "listIterator".equals(methodName))
                && ("java.lang.Iterable".equals(fqn) || "java.util.Collection".equals(fqn)
                        || "java.util.List".equals(fqn) || "java.util.Set".equals(fqn))) {
            return new TypeRef("java.util.Iterator", List.of(elem), 0);
        }
        if ("stream".equals(methodName)
                && ("java.util.Collection".equals(fqn) || "java.util.List".equals(fqn) || "java.util.Set".equals(fqn))) {
            return new TypeRef("java.util.stream.Stream", List.of(elem), 0);
        }
        if ("next".equals(methodName) && "java.util.Iterator".equals(fqn)) {
            return TypeRef.ofFqn(elem);
        }
        if (("get".equals(methodName) || "getFirst".equals(methodName) || "getLast".equals(methodName))
                && ("java.util.List".equals(fqn) || "java.util.ArrayList".equals(fqn) || "java.util.LinkedList".equals(fqn))) {
            return TypeRef.ofFqn(elem);
        }
        if ("java.util.stream.Stream".equals(fqn)) {
            if ("findFirst".equals(methodName) || "findAny".equals(methodName)) {
                return new TypeRef("java.util.Optional", List.of(elem), 0);
            }
            if ("filter".equals(methodName) || "sorted".equals(methodName) || "distinct".equals(methodName)
                    || "limit".equals(methodName) || "skip".equals(methodName)) {
                return recv;
            }
            if ("toList".equals(methodName)) {
                return new TypeRef("java.util.List", List.of(elem), 0);
            }
        }
        if ("java.util.Map".equals(fqn) || "java.util.HashMap".equals(fqn) || "java.util.LinkedHashMap".equals(fqn)) {
            if ("get".equals(methodName) && recv.typeArgs().size() >= 2) {
                return TypeRef.ofFqn(recv.typeArgs().get(1));
            }
            if ("keySet".equals(methodName)) return new TypeRef("java.util.Set", List.of(elem), 0);
            if ("values".equals(methodName) && recv.typeArgs().size() >= 2) {
                return new TypeRef("java.util.Collection", List.of(recv.typeArgs().get(1)), 0);
            }
        }
        return null;
    }

    private static TypeRef lookupScopedVariableType(
            Node site,
            String varName,
            CompilationUnit cu,
            UnitImportContext ctx,
            SourceIndex index,
            TypeSolver primarySolver,
            int depth) {
        // Walk enclosing nodes outward so innermost pattern/forEach/catch/lambda/local shadows outer vars.
        for (Node cur = site.getParentNode().orElse(null); cur != null; cur = cur.getParentNode().orElse(null)) {
            if (cur instanceof ForEachStmt fe && fe.getVariableDeclarator().getNameAsString().equals(varName)) {
                Type varType = fe.getVariableDeclarator().getType();
                if (!varType.isVarType()) {
                    return resolveAstType(varType, ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                }
                TypeRef iterType = inferExprType(fe.getIterable(), cu, ctx, index, primarySolver, depth + 1);
                if (iterType != null && iterType.firstArg() != null && !iterType.firstArg().isEmpty()) {
                    return TypeRef.ofFqn(iterType.firstArg());
                }
            }
            if (cur instanceof CatchClause cc && cc.getParameter().getNameAsString().equals(varName)) {
                Type t = cc.getParameter().getType();
                if (!(t instanceof UnionType)) {
                    return resolveAstType(t, ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                }
            }
            if (cur instanceof LambdaExpr le) {
                for (int i = 0; i < le.getParameters().size(); i++) {
                    Parameter p = le.getParameter(i);
                    if (p.getNameAsString().equals(varName)) {
                        if (!p.getType().isUnknownType() && !p.getType().isVarType()) {
                            return resolveAstType(p.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                        }
                        if (le.getParameters().size() == 1 && le.getParentNode().orElse(null) instanceof MethodCallExpr parentCall
                                && parentCall.getScope().isPresent()) {
                            String mName = parentCall.getNameAsString();
                            if ("forEach".equals(mName) || "ifPresent".equals(mName) || "filter".equals(mName) || "map".equals(mName)) {
                                TypeRef parentRecv = inferExprType(parentCall.getScope().orElseThrow(), cu, ctx, index, primarySolver, depth + 1);
                                if (parentRecv != null && parentRecv.firstArg() != null && !parentRecv.firstArg().isEmpty()) {
                                    return TypeRef.ofFqn(parentRecv.firstArg());
                                }
                            }
                        }
                    }
                }
            }
            if (cur instanceof CallableDeclaration<?> cd) {
                // Local variables inside this callable before site's begin position
                var sitePos = site.getBegin().orElse(null);
                for (VariableDeclarationExpr vde : cd.findAll(VariableDeclarationExpr.class)) {
                    for (var vd : vde.getVariables()) {
                        if (!vd.getNameAsString().equals(varName)) continue;
                        var declPos = vd.getBegin().orElse(null);
                        if (sitePos != null && declPos != null && declPos.isAfter(sitePos)) continue;
                        if (!vd.getType().isVarType()) {
                            return resolveAstType(vd.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                        }
                        if (vd.getInitializer().isPresent()) {
                            TypeRef initType = inferExprType(vd.getInitializer().orElseThrow(), cu, ctx, index, primarySolver, depth + 1);
                            if (initType != null && initType.isKnown()) return initType;
                        }
                    }
                }
                for (InstanceOfExpr ioe : cd.findAll(InstanceOfExpr.class)) {
                    if (ioe.getPattern().isPresent()) {
                        for (var tpe : ioe.getPattern().orElseThrow().findAll(com.github.javaparser.ast.expr.TypePatternExpr.class)) {
                            if (tpe.getNameAsString().equals(varName)) {
                                return resolveAstType(tpe.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                            }
                        }
                    }
                }
                for (Parameter p : cd.getParameters()) {
                    if (p.getNameAsString().equals(varName)) {
                        return resolveAstType(p.getType(), ctx, Set.of(), index.sourceTypeFqns(), primarySolver);
                    }
                }
            }
            if (cur instanceof TypeDeclaration<?> td) {
                String ownerFqn = td.getFullyQualifiedName().orElse("");
                if (!ownerFqn.isEmpty()) {
                    TypeRef fieldType = lookupHierarchyField(ownerFqn, varName, index);
                    if (fieldType != null) return fieldType;
                }
                break;
            }
        }
        return null;
    }

    private static TypeRef lookupHierarchyField(String startFqn, String fieldName, SourceIndex index) {
        if (startFqn == null || startFqn.isEmpty()) return null;
        var queue = new ArrayDeque<String>();
        var visited = new HashSet<String>();
        queue.add(startFqn);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!visited.add(cur)) continue;
            TypeRef f = index.fieldsByFqn().getOrDefault(cur, Map.of()).get(fieldName);
            if (f != null && f.isKnown()) return f;
            for (String p : index.parentsByFqn().getOrDefault(cur, List.of())) {
                if (index.sourceTypeFqns().contains(p)) queue.add(p);
            }
        }
        return null;
    }

    private static TypeRef resolvedTypeToTypeRef(ResolvedType rt) {
        if (rt == null) return null;
        if (rt.isReferenceType()) {
            ResolvedReferenceType ref = rt.asReferenceType();
            List<String> args = new ArrayList<>();
            for (ResolvedType tp : ref.typeParametersValues()) {
                if (tp.isReferenceType()) {
                    args.add(tp.asReferenceType().getQualifiedName());
                } else if (tp.isWildcard() && tp.asWildcard().isUpperBounded() && tp.asWildcard().getBoundedType().isReferenceType()) {
                    args.add(tp.asWildcard().getBoundedType().asReferenceType().getQualifiedName());
                } else {
                    args.add("");
                }
            }
            return new TypeRef(ref.getQualifiedName(), List.copyOf(args), 0);
        }
        if (rt.isPrimitive()) return TypeRef.ofFqn(rt.asPrimitive().describe());
        return null;
    }

    @SuppressWarnings("rawtypes")
    private static Optional<TypeDeclaration<?>> findEnclosingType(Node node) {
        Optional<TypeDeclaration> raw = node.findAncestor(TypeDeclaration.class);
        return raw.map(t -> (TypeDeclaration<?>) t);
    }

    private static Expression unwrap(Expression expr) {
        while (expr instanceof EnclosedExpr enclosed) expr = enclosed.getInner();
        return expr;
    }

    private static final class ExplicitImportStubTypeSolver implements TypeSolver {
        private TypeSolver parent;
        private final Map<String, ExplicitImportStubDeclaration> stubs = new HashMap<>();

        ExplicitImportStubTypeSolver(
                Map<String, Integer> arities,
                Set<String> throwableFqns,
                Set<String> autoCloseableFqns,
                Set<String> iterableFqns) {
            for (var entry : arities.entrySet()) {
                String fqn = entry.getKey();
                int lastDot = fqn.lastIndexOf('.');
                if (lastDot <= 0 || lastDot == fqn.length() - 1) continue;
                String pkg = fqn.substring(0, lastDot);
                String simple = fqn.substring(lastDot + 1);
                stubs.put(fqn, new ExplicitImportStubDeclaration(
                        pkg,
                        simple,
                        fqn,
                        entry.getValue(),
                        throwableFqns.contains(fqn),
                        autoCloseableFqns.contains(fqn),
                        iterableFqns.contains(fqn),
                        this));
            }
        }

        @Override public TypeSolver getParent() { return parent; }
        @Override public void setParent(TypeSolver parent) { this.parent = parent; }

        @Override
        public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveType(String name) {
            ExplicitImportStubDeclaration decl = stubs.get(name);
            return decl != null ? SymbolReference.solved(decl) : SymbolReference.unsolved();
        }

        @Override
        public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveTypeInModule(
                String qualifiedModule, String name) {
            return SymbolReference.unsolved();
        }
    }

    private static final class ExplicitImportStubDeclaration
            implements ResolvedClassDeclaration,
                    ResolvedInterfaceDeclaration,
                    MethodResolutionCapability,
                    MethodUsageResolutionCapability,
                    SymbolResolutionCapability {
        private final String packageName;
        private final String simpleName;
        private final String qualifiedName;
        private final boolean throwable;
        private final boolean autoCloseable;
        private final boolean iterable;
        private final List<ResolvedTypeParameterDeclaration> typeParameters;
        private final TypeSolver solver;

        ExplicitImportStubDeclaration(
                String packageName,
                String simpleName,
                String qualifiedName,
                int typeParamCount,
                boolean throwable,
                boolean autoCloseable,
                boolean iterable,
                TypeSolver solver) {
            this.packageName = packageName;
            this.simpleName = simpleName;
            this.qualifiedName = qualifiedName;
            this.throwable = throwable;
            this.autoCloseable = autoCloseable;
            this.iterable = iterable;
            this.solver = solver;
            var params = new ArrayList<ResolvedTypeParameterDeclaration>(typeParamCount);
            for (int i = 0; i < typeParamCount; i++) {
                params.add(new StubTypeParam("T" + i, this));
            }
            this.typeParameters = List.copyOf(params);
        }

        private Optional<ResolvedReferenceTypeDeclaration> resolveRoot(String fqn) {
            if (solver != null && solver.getRoot() != null) {
                var solved = solver.getRoot().tryToSolveType(fqn);
                if (solved.isSolved()) {
                    return Optional.of(solved.getCorrespondingDeclaration());
                }
            }
            return Optional.empty();
        }

        @Override public String getPackageName() { return packageName; }
        @Override public String getClassName() { return simpleName; }
        @Override public String getQualifiedName() { return qualifiedName; }
        @Override public String getName() { return simpleName; }
        @Override public String getId() { return qualifiedName; }
        @Override public Optional<ResolvedReferenceTypeDeclaration> containerType() { return Optional.empty(); }
        @Override public Optional<Node> toAst() { return Optional.empty(); }

        @Override public List<ResolvedReferenceType> getAncestors(boolean acceptIncompleteList) {
            var list = new ArrayList<ResolvedReferenceType>(getAllSuperClasses());
            list.addAll(getAllInterfaces());
            return List.copyOf(list);
        }

        @Override public List<ResolvedFieldDeclaration> getAllFields() { return List.of(); }
        @Override public Set<ResolvedMethodDeclaration> getDeclaredMethods() { return Set.of(); }

        @Override public Set<MethodUsage> getAllMethods() {
            var out = new LinkedHashSet<MethodUsage>();
            if (throwable) {
                resolveRoot("java.lang.Throwable").ifPresent(t -> out.addAll(t.getAllMethods()));
            } else {
                resolveRoot("java.lang.Object").ifPresent(obj -> {
                    for (MethodUsage mu : obj.getAllMethods()) {
                        if (FINAL_OBJECT_METHODS.contains(mu.getName())) {
                            out.add(mu);
                        }
                    }
                });
            }
            if (autoCloseable) {
                resolveRoot("java.lang.AutoCloseable").ifPresent(ac -> out.addAll(ac.getAllMethods()));
            }
            if (iterable) {
                resolveRoot("java.lang.Iterable").ifPresent(it -> out.addAll(it.getAllMethods()));
            }
            return Collections.unmodifiableSet(out);
        }

        @Override public Set<ResolvedReferenceTypeDeclaration> internalTypes() { return Set.of(); }

        @Override public SymbolReference<ResolvedMethodDeclaration> solveMethod(String name, List<ResolvedType> argumentsTypes, boolean staticOnly) {
            if (staticOnly) return SymbolReference.unsolved();
            if (throwable) {
                var th = resolveRoot("java.lang.Throwable").orElse(null);
                if (th instanceof MethodResolutionCapability cap) {
                    var solved = cap.solveMethod(name, argumentsTypes, false);
                    if (solved.isSolved()) return solved;
                }
            }
            if (autoCloseable && "close".equals(name) && argumentsTypes.isEmpty()) {
                var ac = resolveRoot("java.lang.AutoCloseable").orElse(null);
                if (ac instanceof MethodResolutionCapability cap) {
                    var solved = cap.solveMethod(name, argumentsTypes, false);
                    if (solved.isSolved()) return solved;
                }
            }
            if (iterable && ("iterator".equals(name) || "forEach".equals(name) || "spliterator".equals(name))) {
                var it = resolveRoot("java.lang.Iterable").orElse(null);
                if (it instanceof MethodResolutionCapability cap) {
                    var solved = cap.solveMethod(name, argumentsTypes, false);
                    if (solved.isSolved()) return solved;
                }
            }
            if (FINAL_OBJECT_METHODS.contains(name)) {
                var obj = resolveRoot("java.lang.Object").orElse(null);
                if (obj instanceof MethodResolutionCapability cap) {
                    return cap.solveMethod(name, argumentsTypes, false);
                }
            }
            return SymbolReference.unsolved();
        }

        @Override public Optional<MethodUsage> solveMethodAsUsage(String name, List<ResolvedType> argumentsTypes, Context invokationContext, List<ResolvedType> typeParameters) {
            if (throwable) {
                var th = resolveRoot("java.lang.Throwable").orElse(null);
                if (th instanceof MethodUsageResolutionCapability cap) {
                    var solved = cap.solveMethodAsUsage(name, argumentsTypes, invokationContext, typeParameters);
                    if (solved.isPresent()) return solved;
                }
            }
            if (autoCloseable && "close".equals(name) && argumentsTypes.isEmpty()) {
                var ac = resolveRoot("java.lang.AutoCloseable").orElse(null);
                if (ac instanceof MethodUsageResolutionCapability cap) {
                    var solved = cap.solveMethodAsUsage(name, argumentsTypes, invokationContext, typeParameters);
                    if (solved.isPresent()) return solved;
                }
            }
            if (iterable && ("iterator".equals(name) || "forEach".equals(name) || "spliterator".equals(name))) {
                var it = resolveRoot("java.lang.Iterable").orElse(null);
                if (it instanceof MethodUsageResolutionCapability cap) {
                    var solved = cap.solveMethodAsUsage(name, argumentsTypes, invokationContext, typeParameters);
                    if (solved.isPresent()) return solved;
                }
            }
            if (FINAL_OBJECT_METHODS.contains(name)) {
                var obj = resolveRoot("java.lang.Object").orElse(null);
                if (obj instanceof MethodUsageResolutionCapability cap) {
                    return cap.solveMethodAsUsage(name, argumentsTypes, invokationContext, typeParameters);
                }
            }
            return Optional.empty();
        }

        @Override public SymbolReference<? extends ResolvedValueDeclaration> solveSymbol(String name, TypeSolver typeSolver) {
            return SymbolReference.unsolved();
        }

        @Override public boolean isAssignableBy(ResolvedType type) {
            if (type.isNull()) return true;
            if (!type.isReferenceType()) return false;
            ResolvedReferenceType ref = type.asReferenceType();
            if (qualifiedName.equals(ref.getQualifiedName())) return true;
            try {
                for (ResolvedReferenceType anc : ref.getAllAncestors()) {
                    if (qualifiedName.equals(anc.getQualifiedName())) return true;
                }
            } catch (RuntimeException | LinkageError | StackOverflowError ignored) {}
            return false;
        }

        @Override public boolean isAssignableBy(ResolvedReferenceTypeDeclaration other) {
            if (other == null) return false;
            if (qualifiedName.equals(other.getQualifiedName())) return true;
            try {
                for (ResolvedReferenceType anc : other.getAllAncestors()) {
                    if (qualifiedName.equals(anc.getQualifiedName())) return true;
                }
            } catch (RuntimeException | LinkageError | StackOverflowError ignored) {}
            return false;
        }

        @Override public boolean canBeAssignedTo(ResolvedReferenceTypeDeclaration other) {
            if (other == null) return false;
            String target = other.getQualifiedName();
            if (qualifiedName.equals(target) || "java.lang.Object".equals(target)) return true;
            if (throwable && ("java.lang.Throwable".equals(target) || "java.io.Serializable".equals(target))) return true;
            if (autoCloseable && "java.lang.AutoCloseable".equals(target)) return true;
            return iterable && "java.lang.Iterable".equals(target);
        }

        @Override public boolean hasDirectlyAnnotation(String qualifiedName) { return false; }
        @Override public boolean isFunctionalInterface() { return false; }
        @Override public List<ResolvedConstructorDeclaration> getConstructors() { return List.of(); }
        @Override public AccessSpecifier accessSpecifier() { return AccessSpecifier.PUBLIC; }

        @Override public Optional<ResolvedReferenceType> getSuperClass() {
            return resolveRoot(throwable ? "java.lang.Throwable" : "java.lang.Object").map(ReferenceTypeImpl::new);
        }

        @Override public List<ResolvedReferenceType> getInterfaces() {
            var ifaces = new ArrayList<ResolvedReferenceType>();
            if (autoCloseable) resolveRoot("java.lang.AutoCloseable").ifPresent(ac -> ifaces.add(new ReferenceTypeImpl(ac)));
            if (iterable) resolveRoot("java.lang.Iterable").ifPresent(it -> ifaces.add(new ReferenceTypeImpl(it)));
            if (throwable) resolveRoot("java.io.Serializable").ifPresent(ser -> ifaces.add(new ReferenceTypeImpl(ser)));
            return List.copyOf(ifaces);
        }

        @Override public List<ResolvedReferenceType> getAllSuperClasses() {
            var sup = getSuperClass();
            if (sup.isEmpty()) return List.of();
            var list = new ArrayList<ResolvedReferenceType>();
            list.add(sup.orElseThrow());
            if (throwable) {
                try {
                    for (ResolvedReferenceType anc : sup.orElseThrow().getAllAncestors()) {
                        if (anc.getTypeDeclaration().map(ResolvedTypeDeclaration::isClass).orElse(false)) {
                            list.add(anc);
                        }
                    }
                } catch (RuntimeException ignored) {}
            }
            return List.copyOf(list);
        }

        @Override public List<ResolvedReferenceType> getAllInterfaces() {
            var ifaces = new LinkedHashMap<String, ResolvedReferenceType>();
            for (ResolvedReferenceType direct : getInterfaces()) {
                ifaces.putIfAbsent(direct.getQualifiedName(), direct);
                try {
                    for (ResolvedReferenceType anc : direct.getAllAncestors()) {
                        if (anc.getTypeDeclaration().map(ResolvedTypeDeclaration::isInterface).orElse(false)) {
                            ifaces.putIfAbsent(anc.getQualifiedName(), anc);
                        }
                    }
                } catch (RuntimeException ignored) {}
            }
            return List.copyOf(ifaces.values());
        }

        @Override public List<ResolvedReferenceType> getInterfacesExtended() { return getAllInterfaces(); }
        @Override public List<ResolvedTypeParameterDeclaration> getTypeParameters() { return typeParameters; }
        @Override public boolean isType() { return true; }
        @Override public boolean isReferenceType() { return true; }
        @Override public boolean isClass() { return true; }
        @Override public boolean isInterface() { return false; }
        @Override public ResolvedReferenceTypeDeclaration asReferenceType() { return this; }
        @Override public ResolvedTypeDeclaration asType() { return this; }
        @Override public ResolvedClassDeclaration asClass() { return this; }
        @Override public ResolvedInterfaceDeclaration asInterface() { return this; }
    }

    private record StubTypeParam(String name, ExplicitImportStubDeclaration container)
            implements ResolvedTypeParameterDeclaration {
        @Override public String getName() { return name; }
        @Override public String getContainerQualifiedName() { return container.getQualifiedName(); }
        @Override public String getContainerId() { return container.getId(); }
        @Override public ResolvedTypeParametrizable getContainer() { return container; }
        @Override public List<Bound> getBounds() { return List.of(); }
        @Override public ResolvedReferenceType object() { return container.getSuperClass().orElseThrow(); }
        @Override public Optional<ResolvedReferenceTypeDeclaration> containerType() { return Optional.of(container); }
    }

    private static ResolvedMethodDeclaration resolveCallOrChain(MethodCallExpr call) {
        try {
            return call.resolve();
        } catch (RuntimeException missing) {
            Optional<ResolvedMethodDeclaration> chained = resolveChainedGenericCall(call, 0);
            if (chained.isPresent()) {
                return chained.orElseThrow();
            }
            throw missing;
        }
    }

    private static Optional<ResolvedMethodDeclaration> resolveChainedGenericCall(MethodCallExpr call, int depth) {
        if (call == null || depth > 8 || call.getScope().isEmpty()) {
            return Optional.empty();
        }
        Expression scope = call.getScope().orElseThrow();
        while (scope instanceof EnclosedExpr enclosed) {
            scope = enclosed.getInner();
        }
        if (!(scope instanceof MethodCallExpr innerCall)) {
            return Optional.empty();
        }
        ResolvedType receiverType = resolveChainedReturnType(innerCall, depth + 1);
        if (receiverType == null || !receiverType.isReferenceType()) {
            return Optional.empty();
        }
        ResolvedReferenceType refReceiver = receiverType.asReferenceType();
        if (refReceiver.getTypeDeclaration().isEmpty()) {
            return Optional.empty();
        }
        String methodName = call.getNameAsString();
        int argCount = call.getArguments().size();
        List<ResolvedType> argTypes = new ArrayList<>(argCount);
        for (Expression arg : call.getArguments()) {
            try {
                argTypes.add(arg.calculateResolvedType());
            } catch (RuntimeException ex) {
                if (arg instanceof MethodCallExpr argCall) {
                    ResolvedType argRet = resolveChainedReturnType(argCall, depth + 1);
                    if (argRet == null) {
                        return Optional.empty();
                    }
                    argTypes.add(argRet);
                } else {
                    return Optional.empty();
                }
            }
        }
        var uniqueBySig = new LinkedHashMap<String, ResolvedMethodDeclaration>();
        for (ResolvedMethodDeclaration cand : refReceiver.getAllMethods()) {
            if (!cand.getName().equals(methodName)) {
                continue;
            }
            boolean varargs = cand.hasVariadicParameter();
            int paramCount = cand.getNumberOfParams();
            if ((!varargs && paramCount != argCount) || (varargs && argCount < paramCount - 1)) {
                continue;
            }
            boolean compatible = true;
            for (int i = 0; i < argCount; i++) {
                int pIdx = varargs && i >= paramCount - 1 ? paramCount - 1 : i;
                ResolvedType paramType = substituteTypeParamsForMethod(refReceiver, cand, cand.getParam(pIdx).getType());
                if (varargs && i >= paramCount - 1 && paramType.isArray()) {
                    ResolvedType component = paramType.asArrayType().getComponentType();
                    if (component.isAssignableBy(argTypes.get(i)) || paramType.isAssignableBy(argTypes.get(i))) {
                        continue;
                    }
                }
                if (paramType.isTypeVariable()) {
                    continue;
                }
                if (!paramType.isAssignableBy(argTypes.get(i))) {
                    compatible = false;
                    break;
                }
            }
            if (compatible) {
                uniqueBySig.putIfAbsent(erasedParamSignature(cand), cand);
            }
        }
        if (uniqueBySig.size() == 1) {
            return Optional.of(uniqueBySig.values().iterator().next());
        }
        return Optional.empty();
    }

    private static ResolvedType resolveChainedReturnType(MethodCallExpr innerCall, int depth) {
        if (innerCall == null || depth > 8) {
            return null;
        }
        ResolvedMethodDeclaration innerMethod;
        try {
            innerMethod = innerCall.resolve();
        } catch (RuntimeException ex) {
            innerMethod = resolveChainedGenericCall(innerCall, depth + 1).orElse(null);
        }
        if (innerMethod == null) {
            return null;
        }
        ResolvedType rawReturn = innerMethod.getReturnType();
        if (innerCall.getScope().isEmpty()) {
            return rawReturn;
        }
        Expression innerScope = innerCall.getScope().orElseThrow();
        while (innerScope instanceof EnclosedExpr enclosed) {
            innerScope = enclosed.getInner();
        }
        ResolvedType innerReceiverType = null;
        try {
            innerReceiverType = innerScope.calculateResolvedType();
        } catch (RuntimeException ex) {
            if (innerScope instanceof MethodCallExpr nestedScopeCall) {
                innerReceiverType = resolveChainedReturnType(nestedScopeCall, depth + 1);
            }
        }
        if (innerReceiverType != null && innerReceiverType.isReferenceType()) {
            return substituteTypeParamsForMethod(innerReceiverType.asReferenceType(), innerMethod, rawReturn);
        }
        return rawReturn;
    }

    private static ResolvedType substituteTypeParamsForMethod(
            ResolvedReferenceType receiverType,
            ResolvedMethodDeclaration method,
            ResolvedType type) {
        String declaringQName = method.declaringType().getQualifiedName();
        ResolvedType current = receiverType.typeParametersMap().replaceAll(type);
        if (current.equals(type) && !declaringQName.equals(receiverType.getQualifiedName())) {
            for (ResolvedReferenceType anc : receiverType.getAllAncestors()) {
                if (declaringQName.equals(anc.getQualifiedName())) {
                    current = anc.typeParametersMap().replaceAll(current);
                    break;
                }
            }
        }
        return current;
    }

    private static String erasedParamSignature(ResolvedMethodDeclaration method) {
        var sb = new StringBuilder(method.getName()).append('(');
        for (int i = 0; i < method.getNumberOfParams(); i++) {
            if (i > 0) sb.append(',');
            try {
                sb.append(method.getParam(i).getType().erasure().describe());
            } catch (RuntimeException ex) {
                sb.append(method.getParam(i).describeType());
            }
        }
        return sb.append(')').toString();
    }
}
