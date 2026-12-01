package com.evolution.benchmark.frontend;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/** JavaParser/SymbolSolver adapter for the shared observation model. */
public final class JavaParserFrontend implements SemanticFrontend {
    @Override public String id() { return "javaparser-symbolsolver-3.28.2"; }

    @Override public FrontendResult analyze(FrontendRequest request) {
        long start = System.nanoTime();
        List<Observation> observations = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(request.sourceRoot()));
        for (Path entry : request.classpath()) {
            try {
                solver.add(new JarTypeSolver(entry));
            } catch (java.io.IOException exception) {
                throw new IllegalArgumentException("cannot add JavaParser classpath entry " + entry, exception);
            }
        }
        JavaParser parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(new JavaSymbolSolver(solver)));
        for (Path file : FrontendSupport.javaFiles(request.sourceRoot())) {
            com.github.javaparser.ParseResult<com.github.javaparser.ast.CompilationUnit> parsed;
            try {
                parsed = parser.parse(file);
            } catch (java.io.IOException exception) {
                diagnostics.add(file + ": " + exception);
                continue;
            }
            if (parsed.getResult().isEmpty()) { diagnostics.add(file + ": " + parsed.getProblems()); continue; }
            String relative = request.sourceRoot().relativize(file).toString().replace('\\', '/');
            parsed.getResult().orElseThrow().findAll(MethodCallExpr.class).forEach(call -> {
                var range = call.getRange();
                if (range.isEmpty()) { diagnostics.add(relative + ": missing JavaParser range"); return; }
                var r = range.orElseThrow();
                Span span = new Span(r.begin.line, r.begin.column, r.end.line, r.end.column + 1);
                try {
                    ResolvedMethodDeclaration target = resolveCallOrChain(call);
                    String identity = target.getQualifiedSignature();
                    observations.add(new Observation(RelationshipCategory.CALLS, relative + "#call-site", identity,
                            List.of(), FrontendSupport.origin(identity), Path.of(relative), span,
                            ObservationState.RESOLVED, ""));
                } catch (RuntimeException exception) {
                    observations.add(Observation.unresolved(RelationshipCategory.CALLS, relative + "#call-site",
                            call.toString(), Path.of(relative), span, exception.getClass().getSimpleName() + ": " + exception.getMessage()));
                }
            });
        }
        return new FrontendResult(id(), observations, diagnostics, (System.nanoTime() - start) / 1_000_000);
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
