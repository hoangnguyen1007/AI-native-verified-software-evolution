package com.evolution.backend.query;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.ReferenceType;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.SourceFile;
import org.openrewrite.Tree;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Space;
import org.openrewrite.java.tree.TypeTree;
import org.openrewrite.marker.Markers;
import org.openrewrite.tree.ParseError;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Deterministic OO, Spring AOP &amp; cross-file architectural compound refactoring recipes (WP4.3 / Wave D2)
 * backed by JavaParser AST analysis and OpenRewrite {@code rewrite-java:8.87.7} Lossless Semantic Tree
 * (LST) parse verification.
 *
 * <p>Compound &amp; architectural recipes supported by {@link #apply}:
 * <ol>
 *   <li>{@code EXTRACT_METHOD_SAFE} — checks escape variables &amp; single-exit semantics, extracts block cleanly.</li>
 *   <li>{@code MOVE_INSTANCE_METHOD} — moves instance method preserving OO receiver (never forces {@code public static}).</li>
 *   <li>{@code EXTRACT_AND_MOVE_METHOD} — atomic 2-step compound extraction directly into collaborator target class.</li>
 *   <li>{@code MOVE_AND_RENAME_METHOD} — moves + renames method and deterministically updates all call sites.</li>
 *   <li>{@code EXTRACT_CLASS_GOD_DECOMPOSE} — extracts cohesive field+method cluster into new collaborator class.</li>
 *   <li>{@code BREAK_PACKAGE_SCC_CYCLE} — extracts interface in caller package and rewires concrete cyclic reference.</li>
 *   <li>{@code INLINE_METHOD} — inlines single-caller private helper into its call site.</li>
 *   <li>{@code MOVE_AND_INLINE_METHOD} — moves &amp; inlines a collaborator helper method into caller class.</li>
 *   <li>{@code SPRING_FIX_SELF_INVOCATION_AOP} — extracts self-called {@code @Transactional}/{@code @Cacheable}/{@code @Async} method into delegate bean.</li>
 *   <li>{@code INTRODUCE_PARAMETER_OBJECT} — wraps long parameter lists into a Java {@code record} parameter object.</li>
 * </ol>
 */
public final class OpenRewriteCompoundRecipes {

    private OpenRewriteCompoundRecipes() {}

    /** Parameterized request for executing a deterministic OO / compound recipe. */
    public record CompoundRequest(
            JavaRepairRecipes.Recipe recipe,
            String sourcePath,
            String sourceMethodName,
            int startLine,
            int endLine,
            String targetPath,
            String targetClassName,
            String newMethodName,
            String collaboratorFieldName,
            Set<String> clusterFields,
            Set<String> clusterMethods) {
        public CompoundRequest {
            recipe = Objects.requireNonNull(recipe, "recipe");
            sourcePath = Objects.requireNonNull(sourcePath, "sourcePath").replace('\\', '/');
            sourceMethodName = sourceMethodName == null ? "" : sourceMethodName.strip();
            targetPath = targetPath == null ? "" : targetPath.replace('\\', '/');
            targetClassName = targetClassName == null ? "" : targetClassName.strip();
            newMethodName = newMethodName == null ? "" : newMethodName.strip();
            collaboratorFieldName = collaboratorFieldName == null ? "" : collaboratorFieldName.strip();
            clusterFields = clusterFields == null ? Set.of() : Set.copyOf(clusterFields);
            clusterMethods = clusterMethods == null ? Set.of() : Set.copyOf(clusterMethods);
        }
    }

    /** Outcome of executing a deterministic OpenRewrite-verified compound recipe. */
    public record CompoundOutcome(
            boolean applied,
            JavaRepairRecipes.Recipe recipe,
            List<JavaRepairRecipes.FileChange> changes,
            boolean openRewriteLstVerified,
            String reason) {
        public CompoundOutcome {
            recipe = Objects.requireNonNull(recipe, "recipe");
            changes = List.copyOf(changes == null ? List.of() : changes);
            reason = reason == null ? "" : reason;
        }
    }

    /** Executes one of the 6 deterministic WP4.3 compound recipes across the provided source files. */
    public static CompoundOutcome apply(CompoundRequest req, Map<String, String> filesByPath) {
        Objects.requireNonNull(req, "req");
        if (filesByPath == null || filesByPath.isEmpty()) {
            return new CompoundOutcome(false, req.recipe(), List.of(), false, "NO_FILES_PROVIDED");
        }
        var normFiles = normalizeFileMap(filesByPath);
        CompoundOutcome raw = switch (req.recipe()) {
            case EXTRACT_METHOD_SAFE -> applyExtractMethodSafe(req, normFiles);
            case MOVE_INSTANCE_METHOD -> applyMoveInstanceMethod(req, normFiles);
            case EXTRACT_AND_MOVE_METHOD -> applyExtractAndMoveMethod(req, normFiles);
            case MOVE_AND_RENAME_METHOD -> applyMoveAndRenameMethod(req, normFiles);
            case EXTRACT_CLASS_GOD_DECOMPOSE -> applyExtractClassGodDecompose(req, normFiles);
            case BREAK_PACKAGE_SCC_CYCLE -> applyBreakPackageSccCycle(req, normFiles);
            case INLINE_METHOD -> applyInlineMethod(req, normFiles);
            case MOVE_AND_INLINE_METHOD -> applyMoveAndInlineMethod(req, normFiles);
            case SPRING_FIX_SELF_INVOCATION_AOP -> applySpringFixSelfInvocationAop(req, normFiles);
            case INTRODUCE_PARAMETER_OBJECT -> applyIntroduceParameterObject(req, normFiles);
            default -> new CompoundOutcome(false, req.recipe(), List.of(), false, "NOT_A_COMPOUND_RECIPE");
        };
        if (!raw.applied() || raw.changes().isEmpty()) {
            return raw;
        }
        // Verify every produced Java file parses cleanly into an OpenRewrite 8.87.7 LST
        boolean lstOk = verifyOpenRewriteLst(raw.changes());
        if (!lstOk) {
            return new CompoundOutcome(false, req.recipe(), List.of(), false, "OPENREWRITE_LST_VALIDATION_FAILED");
        }
        return new CompoundOutcome(true, req.recipe(), raw.changes(), true, raw.reason());
    }

    /**
     * Parses a compact LLM JSON parameter descriptor (raw JSON or fenced {@code ```json} block)
     * into a deterministic {@link CompoundRequest} so LLM reasoning supplies only structured arguments
     * while OpenRewrite LST executes the syntax-preserving transformation.
     */
    public static Optional<CompoundRequest> parseParameterDescriptor(
            String llmJsonOrDirective, String defaultSourcePath) {
        if (llmJsonOrDirective == null || llmJsonOrDirective.isBlank()) {
            return Optional.empty();
        }
        String jsonText = extractJsonObjectText(llmJsonOrDirective);
        if (jsonText == null) {
            return Optional.empty();
        }
        Map<String, Object> obj;
        try {
            obj = com.evolution.analysis.graph.GraphJson.object(
                    com.evolution.analysis.graph.GraphJson.read(
                            jsonText, com.evolution.analysis.graph.GraphJson.Limits.defaults()));
        } catch (RuntimeException malformed) {
            return Optional.empty();
        }
        String rawRecipe = stringField(obj, "recipe");
        if (rawRecipe.isEmpty()) {
            return Optional.empty();
        }
        JavaRepairRecipes.Recipe recipe = resolveCompoundRecipe(rawRecipe);
        if (recipe == null) {
            return Optional.empty();
        }
        String sourcePath = stringField(obj, "sourcePath");
        if (sourcePath.isEmpty()) {
            sourcePath = defaultSourcePath == null ? "" : defaultSourcePath.strip();
        }
        if (sourcePath.isEmpty()) {
            return Optional.empty();
        }
        String sourceMethodName = stringField(obj, "sourceMethodName");
        int startLine = intField(obj, "startLine", 0);
        int endLine = intField(obj, "endLine", startLine);
        String targetPath = stringField(obj, "targetPath");
        String targetClassName = stringField(obj, "targetClassName");
        String newMethodName = stringField(obj, "newMethodName");
        String collaboratorFieldName = stringField(obj, "collaboratorFieldName");
        Set<String> clusterFields = stringSetField(obj, "clusterFields");
        Set<String> clusterMethods = stringSetField(obj, "clusterMethods");
        return Optional.of(new CompoundRequest(
                recipe, sourcePath, sourceMethodName, startLine, endLine,
                targetPath, targetClassName, newMethodName, collaboratorFieldName,
                clusterFields, clusterMethods));
    }

    /**
     * Executes Hybrid OpenRewrite AST + Dual-Sliced LLM Parameterization: parses the structured
     * LLM JSON parameter descriptor, snaps minor (+/-2 line) statement boundary drift if needed,
     * and applies + OpenRewrite-LST verifies the deterministic compound recipe.
     */
    public static CompoundOutcome applyParameterizedHybrid(
            String llmDescriptorText, String defaultSourcePath, Map<String, String> filesByPath) {
        Optional<CompoundRequest> reqOpt = parseParameterDescriptor(llmDescriptorText, defaultSourcePath);
        if (reqOpt.isEmpty()) {
            return fail(JavaRepairRecipes.Recipe.EXTRACT_METHOD_SAFE, "INVALID_HYBRID_RECIPE_DESCRIPTOR");
        }
        CompoundRequest req = reqOpt.orElseThrow();
        CompoundOutcome direct = apply(req, filesByPath);
        if (direct.applied()) {
            return direct;
        }
        if ("NO_STATEMENTS_IN_LINE_RANGE".equals(direct.reason())
                && (req.recipe() == JavaRepairRecipes.Recipe.EXTRACT_METHOD_SAFE
                        || req.recipe() == JavaRepairRecipes.Recipe.EXTRACT_AND_MOVE_METHOD)
                && filesByPath != null) {
            var normFiles = normalizeFileMap(filesByPath);
            String src = normFiles.get(req.sourcePath());
            Optional<CompoundRequest> snapped = snapStatementBounds(req, src);
            if (snapped.isPresent()) {
                return apply(snapped.orElseThrow(), normFiles);
            }
        }
        return direct;
    }

    private static TreeMap<String, String> normalizeFileMap(Map<String, String> filesByPath) {
        var normFiles = new TreeMap<String, String>();
        for (var e : filesByPath.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                normFiles.put(e.getKey().replace('\\', '/'), e.getValue());
            }
        }
        return normFiles;
    }

    private static Optional<CompoundRequest> snapStatementBounds(CompoundRequest req, String src) {
        if (src == null || src.isBlank() || req.startLine() <= 0 || req.endLine() < req.startLine()) {
            return Optional.empty();
        }
        Optional<CompilationUnit> cuOpt = parse(src);
        if (cuOpt.isEmpty()) return Optional.empty();
        MethodDeclaration origin = resolveMethodUnique(cuOpt.orElseThrow(), req.sourceMethodName(), "NOT_FOUND").method();
        if (origin == null || origin.getBody().isEmpty()) return Optional.empty();

        int tolStart = Math.max(1, req.startLine() - 2);
        int tolEnd = req.endLine() + 2;
        int minBegin = Integer.MAX_VALUE;
        int maxEnd = -1;
        for (Statement s : origin.getBody().orElseThrow().getStatements()) {
            int sBegin = s.getBegin().map(p -> p.line).orElse(-1);
            int sEnd = s.getEnd().map(p -> p.line).orElse(-1);
            if (sBegin > 0 && sBegin >= tolStart && sEnd <= tolEnd) {
                if (s instanceof ReturnStmt && sBegin > req.endLine()) {
                    continue;
                }
                minBegin = Math.min(minBegin, sBegin);
                maxEnd = Math.max(maxEnd, sEnd);
            }
        }
        if (maxEnd < minBegin || minBegin == Integer.MAX_VALUE) {
            return Optional.empty();
        }
        return Optional.of(new CompoundRequest(
                req.recipe(), req.sourcePath(), req.sourceMethodName(), minBegin, maxEnd,
                req.targetPath(), req.targetClassName(), req.newMethodName(), req.collaboratorFieldName(),
                req.clusterFields(), req.clusterMethods()));
    }

    private static String extractJsonObjectText(String raw) {
        String s = raw.trim();
        int fenceStart = s.indexOf("```json");
        if (fenceStart < 0) fenceStart = s.indexOf("```JSON");
        if (fenceStart >= 0) {
            int bodyStart = s.indexOf('\n', fenceStart);
            int fenceEnd = bodyStart >= 0 ? s.indexOf("```", bodyStart) : -1;
            if (bodyStart >= 0 && fenceEnd > bodyStart) {
                s = s.substring(bodyStart + 1, fenceEnd).trim();
            }
        }
        int firstBrace = s.indexOf('{');
        int lastBrace = s.lastIndexOf('}');
        if (firstBrace < 0 || lastBrace <= firstBrace) {
            return null;
        }
        return s.substring(firstBrace, lastBrace + 1);
    }

    private static JavaRepairRecipes.Recipe resolveCompoundRecipe(String raw) {
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (var r : List.of(
                JavaRepairRecipes.Recipe.EXTRACT_METHOD_SAFE,
                JavaRepairRecipes.Recipe.MOVE_INSTANCE_METHOD,
                JavaRepairRecipes.Recipe.EXTRACT_AND_MOVE_METHOD,
                JavaRepairRecipes.Recipe.MOVE_AND_RENAME_METHOD,
                JavaRepairRecipes.Recipe.EXTRACT_CLASS_GOD_DECOMPOSE,
                JavaRepairRecipes.Recipe.BREAK_PACKAGE_SCC_CYCLE,
                JavaRepairRecipes.Recipe.INLINE_METHOD,
                JavaRepairRecipes.Recipe.MOVE_AND_INLINE_METHOD,
                JavaRepairRecipes.Recipe.SPRING_FIX_SELF_INVOCATION_AOP,
                JavaRepairRecipes.Recipe.INTRODUCE_PARAMETER_OBJECT)) {
            if (r.name().equals(norm) || r.id().equalsIgnoreCase(raw.trim())) {
                return r;
            }
        }
        return null;
    }

    private static String stringField(Map<String, Object> obj, String key) {
        return obj.get(key) instanceof String s ? s.strip() : "";
    }

    private static int intField(Map<String, Object> obj, String key, int fallback) {
        return obj.get(key) instanceof Number n ? n.intValue() : fallback;
    }

    private static Set<String> stringSetField(Map<String, Object> obj, String key) {
        if (!(obj.get(key) instanceof List<?> list)) {
            return Set.of();
        }
        var out = new LinkedHashSet<String>();
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                out.add(s.strip());
            }
        }
        return Set.copyOf(out);
    }

    // ─── 1. EXTRACT_METHOD_SAFE ───

    private static CompoundOutcome applyExtractMethodSafe(CompoundRequest req, Map<String, String> files) {
        String src = files.get(req.sourcePath());
        if (src == null || src.isBlank()) {
            return fail(req.recipe(), "SOURCE_FILE_NOT_FOUND");
        }
        Optional<CompilationUnit> cuOpt = parse(src);
        if (cuOpt.isEmpty()) return fail(req.recipe(), "SOURCE_PARSE_FAILED");
        CompilationUnit cu = cuOpt.get();
        LexicalPreservingPrinter.setup(cu);

        MethodLookup originLookup = resolveMethodUnique(cu, req.sourceMethodName(), "ORIGIN_METHOD_NOT_FOUND");
        if (originLookup.method() == null || originLookup.method().getBody().isEmpty()) {
            return fail(req.recipe(), originLookup.error());
        }
        MethodDeclaration origin = originLookup.method();
        ClassOrInterfaceDeclaration owner = origin.findAncestor(ClassOrInterfaceDeclaration.class).orElse(null);
        if (owner == null) {
            return fail(req.recipe(), "OWNER_CLASS_NOT_FOUND");
        }
        BlockStmt body = origin.getBody().get();
        List<Statement> selected = collectSelectedStatements(body, req.startLine(), req.endLine());
        if (selected.isEmpty()) {
            return fail(req.recipe(), "NO_STATEMENTS_IN_LINE_RANGE");
        }
        // Check safety: disallow extracting mid-loop break/continue without enclosing loop inside selected,
        // and disallow partial early return statements inside selected
        for (Statement s : selected) {
            if (containsBareJump(s)) {
                return fail(req.recipe(), "UNSAFE_ESCAPE_CONTROL_FLOW");
            }
        }
        if (containsUnsafeReturn(selected)) {
            return fail(req.recipe(), "UNSAFE_ESCAPE_CONTROL_FLOW");
        }
        // Determine variables defined in origin before selected & used inside selected (parameters),
        // variables defined inside selected & used after selected, AND outer locals reassigned inside selected & used after!
        var declaredBefore = collectDeclaredVarTypesBefore(origin, selected.getFirst());
        var usedInSelected = collectReferencedNames(selected);
        var definedInSelected = collectDeclaredVarTypesIn(selected);
        var assignedInSelected = collectAssignedNamesIn(selected);
        var usedAfterSelected = collectReferencedNamesAfter(body, selected.getLast());

        var escapedVars = new LinkedHashSet<String>();
        for (String v : definedInSelected.keySet()) {
            if (usedAfterSelected.contains(v)) {
                escapedVars.add(v);
            }
        }
        var reassignedEscapes = new LinkedHashSet<String>();
        for (String v : assignedInSelected) {
            if (declaredBefore.containsKey(v) && !definedInSelected.containsKey(v) && usedAfterSelected.contains(v)) {
                escapedVars.add(v);
                reassignedEscapes.add(v);
            }
        }
        if (escapedVars.size() > 1) {
            return fail(req.recipe(), "MULTIPLE_ESCAPE_VARIABLES:" + String.join(",", escapedVars));
        }

        // Build parameter list deterministically (reject unresolved `var` parameter types)
        var paramDecls = new ArrayList<String>();
        var callArgs = new ArrayList<String>();
        for (var entry : declaredBefore.entrySet()) {
            if (usedInSelected.contains(entry.getKey()) || reassignedEscapes.contains(entry.getKey())) {
                if ("var".equals(entry.getValue())) {
                    return fail(req.recipe(), "UNRESOLVED_VAR_TYPE_IN_EXTRACTION:" + entry.getKey());
                }
                paramDecls.add(entry.getValue() + " " + entry.getKey());
                callArgs.add(entry.getKey());
            }
        }

        String newName = req.newMethodName().isEmpty() ? req.sourceMethodName() + "Extracted" : req.newMethodName();
        boolean endsWithReturn = selected.getLast() instanceof ReturnStmt;
        String returnType;
        String callStmt;
        String escapedVarName = null;
        if (endsWithReturn) {
            returnType = origin.getTypeAsString();
            callStmt = ("void".equals(returnType) ? "" : "return ") + newName + "(" + String.join(", ", callArgs) + ");";
        } else if (escapedVars.size() == 1) {
            String esc = escapedVars.iterator().next();
            escapedVarName = esc;
            boolean isReassignedOuter = reassignedEscapes.contains(esc);
            returnType = isReassignedOuter
                    ? declaredBefore.getOrDefault(esc, "Object")
                    : definedInSelected.getOrDefault(esc, "Object");
            if ("var".equals(returnType)) {
                return fail(req.recipe(), "UNRESOLVED_VAR_TYPE_IN_EXTRACTION:" + esc);
            }
            callStmt = (isReassignedOuter ? (esc + " = ") : (returnType + " " + esc + " = "))
                    + newName + "(" + String.join(", ", callArgs) + ");";
        } else {
            returnType = "void";
            callStmt = newName + "(" + String.join(", ", callArgs) + ");";
        }

        MethodDeclaration extracted = buildExtractedMethodAst(
                newName,
                origin.isStatic() ? List.of(Modifier.Keyword.PRIVATE, Modifier.Keyword.STATIC) : List.of(Modifier.Keyword.PRIVATE),
                returnType,
                paramDecls,
                origin.getThrownExceptions(),
                selected,
                escapedVarName,
                null);

        replaceStatementsInBlock(body, selected, StaticJavaParser.parseStatement(callStmt));
        int originIdx = owner.getMembers().indexOf(origin);
        if (originIdx >= 0) {
            owner.getMembers().add(originIdx + 1, extracted);
        } else {
            owner.addMember(extracted);
        }

        String after = printAstPreserving(cu);
        return new CompoundOutcome(true, req.recipe(),
                List.of(new JavaRepairRecipes.FileChange(req.sourcePath(), src, after, false)),
                true, "EXTRACTED:" + newName);
    }

    // ─── 2. MOVE_INSTANCE_METHOD ───

    private static CompoundOutcome applyMoveInstanceMethod(CompoundRequest req, Map<String, String> files) {
        return moveMethodInternal(req, files, stripMethodSignature(req.sourceMethodName()), false);
    }

    // ─── 4. MOVE_AND_RENAME_METHOD ───

    private static CompoundOutcome applyMoveAndRenameMethod(CompoundRequest req, Map<String, String> files) {
        String sourceSimple = stripMethodSignature(req.sourceMethodName());
        String newName = req.newMethodName().isEmpty() ? sourceSimple + "Moved" : stripMethodSignature(req.newMethodName());
        if (newName.equals(sourceSimple)) {
            return fail(req.recipe(), "RENAME_MUST_DIFFER_FROM_SOURCE");
        }
        return moveMethodInternal(req, files, newName, true);
    }

    private static String stripMethodSignature(String raw) {
        if (raw == null) return "";
        String s = raw.strip();
        int paren = s.indexOf('(');
        return paren > 0 ? s.substring(0, paren).strip() : s;
    }

    private static CompoundOutcome moveMethodInternal(
            CompoundRequest req, Map<String, String> files, String targetMethodName, boolean updateCallers) {
        String srcText = files.get(req.sourcePath());
        String tgtText = files.get(req.targetPath());
        if (srcText == null || tgtText == null) {
            return fail(req.recipe(), "SOURCE_OR_TARGET_FILE_NOT_FOUND");
        }
        Optional<CompilationUnit> srcCuOpt = parse(srcText);
        Optional<CompilationUnit> tgtCuOpt = parse(tgtText);
        if (srcCuOpt.isEmpty() || tgtCuOpt.isEmpty()) {
            return fail(req.recipe(), "PARSE_FAILED");
        }
        CompilationUnit srcCu = srcCuOpt.get();
        CompilationUnit tgtCu = tgtCuOpt.get();

        MethodLookup movingLookup = resolveMethodUnique(srcCu, req.sourceMethodName(), "METHOD_NOT_FOUND:" + req.sourceMethodName());
        if (movingLookup.method() == null || movingLookup.method().getBody().isEmpty()) {
            return fail(req.recipe(), movingLookup.error());
        }
        MethodDeclaration moving = movingLookup.method();
        ClassOrInterfaceDeclaration tgtClass = tgtCu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (tgtClass == null) return fail(req.recipe(), "TARGET_CLASS_NOT_FOUND");

        String collabField = resolveCollaboratorFieldName(srcCu, tgtClass.getNameAsString(), req.collaboratorFieldName());

        // Preserve OO instance semantics, annotations, and throws clauses (NEVER blindly force static!)
        MethodDeclaration movedCopy = moving.clone();
        movedCopy.setName(targetMethodName);
        movedCopy.setPrivate(false);
        movedCopy.setPublic(true);
        // Rewrite `this.<collabField>.x` or `<collabField>.x` inside moved body via AST (never string replace)
        if (!collabField.isEmpty()) {
            movedCopy.getBody().ifPresent(b -> rewriteCollaboratorRefsInNode(b, collabField));
        }

        // Insert moved method cleanly into target class AST (freshly parsed node has zero stale LPP tokens)
        LexicalPreservingPrinter.setup(tgtCu);
        tgtClass.addMember(StaticJavaParser.parseMethodDeclaration(movedCopy.toString()));
        String tgtAfter = printAstPreserving(tgtCu);

        // Update source class AST after cloning movedCopy: either replace body with forwarding delegation or remove method
        LexicalPreservingPrinter.setup(srcCu);
        String argPass = String.join(", ", moving.getParameters().stream().map(Parameter::getNameAsString).toList());
        String retPrefix = "void".equals(moving.getTypeAsString()) ? "" : "return ";
        String receiverPrefix = collabField.isEmpty() ? "" : (collabField + ".");
        if (!collabField.isEmpty()) {
            if (updateCallers) {
                moving.setName(targetMethodName);
            }
            BlockStmt delegBody = new BlockStmt();
            delegBody.addStatement(StaticJavaParser.parseStatement(
                    retPrefix + receiverPrefix + targetMethodName + "(" + argPass + ");"));
            moving.setBody(delegBody);
        } else {
            moving.remove();
        }
        String srcAfter = printAstPreserving(srcCu);

        var changes = new ArrayList<JavaRepairRecipes.FileChange>();
        changes.add(new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, srcAfter, false));
        changes.add(new JavaRepairRecipes.FileChange(req.targetPath(), tgtText, tgtAfter, false));

        // Update external callers via OpenRewrite 8.87.7 JavaIsoVisitor LST rewrite
        // scoped strictly to matching receiver types (source/target class) & exact parameter arity!
        if (updateCallers) {
            ClassOrInterfaceDeclaration srcClass = srcCu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
            var allowedReceiverTypes = new LinkedHashSet<String>();
            if (srcClass != null) allowedReceiverTypes.add(srcClass.getNameAsString());
            allowedReceiverTypes.add(tgtClass.getNameAsString());
            int expectedArity = moving.getParameters().size();
            for (var e : files.entrySet()) {
                String p = e.getKey();
                if (p.equals(req.sourcePath()) || p.equals(req.targetPath()) || !p.endsWith(".java")) continue;
                String orig = e.getValue();
                String replaced = rewriteCallSitesWithOpenRewriteLst(
                        orig, stripMethodSignature(req.sourceMethodName()), targetMethodName,
                        expectedArity, allowedReceiverTypes, files.values());
                if (!replaced.equals(orig)) {
                    changes.add(new JavaRepairRecipes.FileChange(p, orig, replaced, false));
                }
            }
        }
        return new CompoundOutcome(true, req.recipe(), changes, true,
                (updateCallers ? "MOVED_AND_RENAMED:" : "MOVED_INSTANCE:") + targetMethodName);
    }

    // ─── 3. EXTRACT_AND_MOVE_METHOD (Atomic 2-Step Compound) ───

    private static CompoundOutcome applyExtractAndMoveMethod(CompoundRequest req, Map<String, String> files) {
        String srcText = files.get(req.sourcePath());
        String tgtText = files.get(req.targetPath());
        if (srcText == null || tgtText == null) {
            return fail(req.recipe(), "SOURCE_OR_TARGET_FILE_NOT_FOUND");
        }
        Optional<CompilationUnit> srcCuOpt = parse(srcText);
        Optional<CompilationUnit> tgtCuOpt = parse(tgtText);
        if (srcCuOpt.isEmpty() || tgtCuOpt.isEmpty()) return fail(req.recipe(), "PARSE_FAILED");
        CompilationUnit srcCu = srcCuOpt.get();
        CompilationUnit tgtCu = tgtCuOpt.get();
        LexicalPreservingPrinter.setup(srcCu);
        LexicalPreservingPrinter.setup(tgtCu);

        MethodLookup originLookup = resolveMethodUnique(srcCu, req.sourceMethodName(), "ORIGIN_OR_TARGET_NOT_FOUND");
        ClassOrInterfaceDeclaration tgtClass = tgtCu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (originLookup.method() == null || originLookup.method().getBody().isEmpty() || tgtClass == null) {
            return fail(req.recipe(), originLookup.method() == null && originLookup.error().startsWith("AMBIGUOUS_")
                    ? originLookup.error() : "ORIGIN_OR_TARGET_NOT_FOUND");
        }
        MethodDeclaration origin = originLookup.method();
        String collabField = resolveCollaboratorFieldName(srcCu, tgtClass.getNameAsString(), req.collaboratorFieldName());
        if (collabField.isEmpty()) {
            return fail(req.recipe(), "COLLABORATOR_FIELD_NOT_FOUND:" + tgtClass.getNameAsString());
        }

        List<Statement> selected = collectSelectedStatements(origin.getBody().get(), req.startLine(), req.endLine());
        if (selected.isEmpty()) return fail(req.recipe(), "NO_STATEMENTS_IN_LINE_RANGE");
        for (Statement s : selected) {
            if (containsBareJump(s)) return fail(req.recipe(), "UNSAFE_ESCAPE_CONTROL_FLOW");
        }
        if (containsUnsafeReturn(selected)) return fail(req.recipe(), "UNSAFE_ESCAPE_CONTROL_FLOW");

        var declaredBefore = collectDeclaredVarTypesBefore(origin, selected.getFirst());
        var usedInSelected = collectReferencedNames(selected);
        var definedInSelected = collectDeclaredVarTypesIn(selected);
        var assignedInSelected = collectAssignedNamesIn(selected);
        var usedAfterSelected = collectReferencedNamesAfter(origin.getBody().get(), selected.getLast());

        var escapedVars = new LinkedHashSet<String>();
        for (String v : definedInSelected.keySet()) {
            if (usedAfterSelected.contains(v)) escapedVars.add(v);
        }
        var reassignedEscapes = new LinkedHashSet<String>();
        for (String v : assignedInSelected) {
            if (declaredBefore.containsKey(v) && !definedInSelected.containsKey(v) && usedAfterSelected.contains(v)) {
                escapedVars.add(v);
                reassignedEscapes.add(v);
            }
        }
        if (escapedVars.size() > 1) return fail(req.recipe(), "MULTIPLE_ESCAPE_VARIABLES");

        var paramDecls = new ArrayList<String>();
        var callArgs = new ArrayList<String>();
        for (var entry : declaredBefore.entrySet()) {
            if (!entry.getKey().equals(collabField)
                    && (usedInSelected.contains(entry.getKey()) || reassignedEscapes.contains(entry.getKey()))) {
                if ("var".equals(entry.getValue())) {
                    return fail(req.recipe(), "UNRESOLVED_VAR_TYPE_IN_EXTRACTION:" + entry.getKey());
                }
                paramDecls.add(entry.getValue() + " " + entry.getKey());
                callArgs.add(entry.getKey());
            }
        }

        String movedName = req.newMethodName().isEmpty() ? req.sourceMethodName() + "Helper" : req.newMethodName();
        boolean endsWithReturn = selected.getLast() instanceof ReturnStmt;
        String returnType;
        String callStmt;
        String escapedVarName = null;
        if (endsWithReturn) {
            returnType = origin.getTypeAsString();
            callStmt = ("void".equals(returnType) ? "" : "return ") + collabField + "." + movedName
                    + "(" + String.join(", ", callArgs) + ");";
        } else if (escapedVars.size() == 1) {
            String esc = escapedVars.iterator().next();
            escapedVarName = esc;
            boolean isReassignedOuter = reassignedEscapes.contains(esc);
            returnType = isReassignedOuter
                    ? declaredBefore.getOrDefault(esc, "Object")
                    : definedInSelected.getOrDefault(esc, "Object");
            if ("var".equals(returnType)) {
                return fail(req.recipe(), "UNRESOLVED_VAR_TYPE_IN_EXTRACTION:" + esc);
            }
            callStmt = (isReassignedOuter ? (esc + " = ") : (returnType + " " + esc + " = "))
                    + collabField + "." + movedName + "(" + String.join(", ", callArgs) + ");";
        } else {
            returnType = "void";
            callStmt = collabField + "." + movedName + "(" + String.join(", ", callArgs) + ");";
        }

        MethodDeclaration newMethod = buildExtractedMethodAst(
                movedName,
                List.of(Modifier.Keyword.PUBLIC),
                returnType,
                paramDecls,
                origin.getThrownExceptions(),
                selected,
                escapedVarName,
                collabField);

        replaceStatementsInBlock(origin.getBody().get(), selected, StaticJavaParser.parseStatement(callStmt));
        tgtClass.addMember(newMethod);

        String srcAfter = printAstPreserving(srcCu);
        String tgtAfter = printAstPreserving(tgtCu);

        return new CompoundOutcome(true, req.recipe(),
                List.of(
                        new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, srcAfter, false),
                        new JavaRepairRecipes.FileChange(req.targetPath(), tgtText, tgtAfter, false)),
                true, "EXTRACTED_AND_MOVED:" + movedName);
    }

    // ─── 5. EXTRACT_CLASS_GOD_DECOMPOSE ───

    private static CompoundOutcome applyExtractClassGodDecompose(CompoundRequest req, Map<String, String> files) {
        String srcText = files.get(req.sourcePath());
        if (srcText == null || srcText.isBlank()) return fail(req.recipe(), "SOURCE_FILE_NOT_FOUND");
        Optional<CompilationUnit> cuOpt = parse(srcText);
        if (cuOpt.isEmpty()) return fail(req.recipe(), "SOURCE_PARSE_FAILED");
        CompilationUnit cu = cuOpt.get();
        ClassOrInterfaceDeclaration owner = cu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (owner == null || req.clusterMethods().isEmpty()) {
            return fail(req.recipe(), "OWNER_OR_CLUSTER_EMPTY");
        }

        String nl = srcText.contains("\r\n") ? "\r\n" : "\n";
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        String newClassName = req.targetClassName().isEmpty() ? owner.getNameAsString() + "Delegate" : req.targetClassName();
        String newClassPath = req.targetPath().isEmpty()
                ? siblingPath(req.sourcePath(), newClassName + ".java")
                : req.targetPath();
        String delegateField = req.collaboratorFieldName().isEmpty()
                ? Character.toLowerCase(newClassName.charAt(0)) + newClassName.substring(1)
                : req.collaboratorFieldName();

        var movedFieldDecls = new ArrayList<FieldDeclaration>();
        var movedFieldTypes = new LinkedHashMap<String, String>();
        var movedMethodDecls = new ArrayList<MethodDeclaration>();
        for (FieldDeclaration fd : owner.getFields()) {
            boolean matched = fd.getVariables().stream().anyMatch(v -> req.clusterFields().contains(v.getNameAsString()));
            if (matched) {
                movedFieldDecls.add(fd);
                for (var v : fd.getVariables()) {
                    if (req.clusterFields().contains(v.getNameAsString())) {
                        movedFieldTypes.put(v.getNameAsString(), fd.getCommonType().asString());
                    }
                }
            }
        }
        for (MethodDeclaration md : owner.getMethods()) {
            if (req.clusterMethods().contains(md.getNameAsString())) {
                movedMethodDecls.add(md);
            }
        }
        if (movedMethodDecls.isEmpty()) return fail(req.recipe(), "NO_MATCHING_CLUSTER_METHODS");

        boolean springOrCtorInjected = hasSpringOrCtorInjection(owner, req.clusterFields());
        // Track moved fields still referenced by remaining (unmoved) methods in owner
        var getterNeeded = new LinkedHashMap<String, String>();
        for (MethodDeclaration md : owner.getMethods()) {
            if (req.clusterMethods().contains(md.getNameAsString()) || md.getBody().isEmpty()) continue;
            var localShadow = new HashSet<String>();
            md.getParameters().forEach(p -> localShadow.add(p.getNameAsString()));
            md.getBody().get().findAll(VariableDeclarator.class).forEach(v -> localShadow.add(v.getNameAsString()));
            for (String mf : movedFieldTypes.keySet()) {
                if (localShadow.contains(mf)) continue;
                boolean read = md.getBody().get().findAll(NameExpr.class).stream()
                        .anyMatch(ne -> ne.getNameAsString().equals(mf)
                                && !(ne.getParentNode().orElse(null) instanceof AssignExpr ae && ae.getTarget() == ne))
                        || md.getBody().get().findAll(FieldAccessExpr.class).stream()
                        .anyMatch(fa -> fa.getScope() instanceof ThisExpr && fa.getNameAsString().equals(mf));
                if (read) {
                    getterNeeded.put(mf, movedFieldTypes.get(mf));
                }
            }
        }

        // Build new collaborator class
        var newCls = new StringBuilder();
        if (!pkg.isEmpty()) {
            newCls.append("package ").append(pkg).append(";").append(nl).append(nl);
        }
        boolean hasServiceImport = cu.getImports().stream()
                .anyMatch(i -> "org.springframework.stereotype.Service".equals(i.getNameAsString()));
        for (var imp : cu.getImports()) {
            newCls.append(imp.toString().strip()).append(nl);
        }
        if (springOrCtorInjected && !hasServiceImport) {
            newCls.append("import org.springframework.stereotype.Service;").append(nl);
        }
        if (!cu.getImports().isEmpty() || springOrCtorInjected) newCls.append(nl);
        if (springOrCtorInjected) {
            newCls.append("@Service").append(nl);
        }
        newCls.append("public class ").append(newClassName).append(" {").append(nl);
        var ctorInitFields = new LinkedHashMap<String, String>();
        for (FieldDeclaration fd : movedFieldDecls) {
            newCls.append("    ").append(fd.toString().strip()).append(nl);
            for (var v : fd.getVariables()) {
                if (v.getInitializer().isEmpty() && (fd.isFinal() || springOrCtorInjected)) {
                    ctorInitFields.put(v.getNameAsString(), fd.getCommonType().asString());
                }
            }
        }
        if (!movedFieldDecls.isEmpty()) newCls.append(nl);
        if (!ctorInitFields.isEmpty()) {
            String params = ctorInitFields.entrySet().stream()
                    .map(e -> e.getValue() + " " + e.getKey())
                    .collect(Collectors.joining(", "));
            newCls.append("    public ").append(newClassName).append("(").append(params).append(") {").append(nl);
            for (String fn : ctorInitFields.keySet()) {
                newCls.append("        this.").append(fn).append(" = ").append(fn).append(";").append(nl);
            }
            newCls.append("    }").append(nl).append(nl);
        }
        for (MethodDeclaration md : movedMethodDecls) {
            MethodDeclaration copy = md.clone();
            copy.setPrivate(false);
            copy.setPublic(true);
            newCls.append("    ").append(copy.toString().replace("\n", nl + "    ")).append(nl).append(nl);
        }
        for (var entry : getterNeeded.entrySet()) {
            String fn = entry.getKey();
            String ft = entry.getValue();
            String getterName = getterMethodName(fn, ft);
            boolean existsInMoved = movedMethodDecls.stream().anyMatch(m -> m.getNameAsString().equals(getterName));
            if (!existsInMoved) {
                newCls.append("    public ").append(ft).append(" ").append(getterName).append("() { return ")
                        .append(fn).append("; }").append(nl).append(nl);
            }
        }
        newCls.append("}").append(nl);

        // Update original God Class using LexicalPreservingPrinter and wire constructor DI when Spring/ctor-injected
        LexicalPreservingPrinter.setup(cu);
        for (FieldDeclaration fd : new ArrayList<>(owner.getFields())) {
            if (fd.getVariables().stream().anyMatch(v -> req.clusterFields().contains(v.getNameAsString()))) {
                fd.remove();
            }
        }
        if (springOrCtorInjected) {
            for (ConstructorDeclaration ctor : owner.getConstructors()) {
                if (ctor.getBody() != null) {
                    for (Statement st : new ArrayList<>(ctor.getBody().getStatements())) {
                        if (st instanceof ExpressionStmt es && es.getExpression() instanceof AssignExpr ae) {
                            String targetField = null;
                            if (ae.getTarget() instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr) {
                                targetField = fa.getNameAsString();
                            } else if (ae.getTarget() instanceof NameExpr ne) {
                                targetField = ne.getNameAsString();
                            }
                            if (targetField != null && movedFieldTypes.containsKey(targetField)) {
                                st.remove();
                            }
                        }
                    }
                }
                for (Parameter p : new ArrayList<>(ctor.getParameters())) {
                    if (movedFieldTypes.containsKey(p.getNameAsString())) {
                        p.remove();
                    }
                }
            }
            owner.addField(newClassName, delegateField, Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL);
            ConstructorDeclaration ctor = owner.getConstructors().stream().findFirst().orElse(null);
            if (ctor == null) {
                ctor = owner.addConstructor(Modifier.Keyword.PUBLIC);
            }
            boolean hasParam = ctor.getParameters().stream().anyMatch(p -> p.getNameAsString().equals(delegateField));
            if (!hasParam) {
                ctor.addParameter(newClassName, delegateField);
                ctor.getBody().addStatement("this." + delegateField + " = " + delegateField + ";");
            }
        } else {
            owner.addFieldWithInitializer(newClassName, delegateField,
                    new ObjectCreationExpr(null, new com.github.javaparser.ast.type.ClassOrInterfaceType(null, newClassName),
                            new com.github.javaparser.ast.NodeList<>()),
                    Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL);
        }

        for (MethodDeclaration md : owner.getMethods()) {
            if (req.clusterMethods().contains(md.getNameAsString())) {
                String args = String.join(", ", md.getParameters().stream().map(Parameter::getNameAsString).toList());
                String ret = "void".equals(md.getTypeAsString()) ? "" : "return ";
                BlockStmt delegBody = new BlockStmt();
                delegBody.addStatement(ret + delegateField + "." + md.getNameAsString() + "(" + args + ");");
                md.setBody(delegBody);
            } else if (!getterNeeded.isEmpty() && md.getBody().isPresent()) {
                var localShadow = new HashSet<String>();
                md.getParameters().forEach(p -> localShadow.add(p.getNameAsString()));
                md.getBody().get().findAll(VariableDeclarator.class).forEach(v -> localShadow.add(v.getNameAsString()));
                for (FieldAccessExpr fa : new ArrayList<>(md.getBody().get().findAll(FieldAccessExpr.class))) {
                    String fn = fa.getNameAsString();
                    if (fa.getScope() instanceof ThisExpr && getterNeeded.containsKey(fn)) {
                        String gName = getterMethodName(fn, getterNeeded.get(fn));
                        fa.replace(StaticJavaParser.parseExpression(delegateField + "." + gName + "()"));
                    }
                }
                for (NameExpr ne : new ArrayList<>(md.getBody().get().findAll(NameExpr.class))) {
                    String fn = ne.getNameAsString();
                    if (!localShadow.contains(fn) && getterNeeded.containsKey(fn)
                            && !(ne.getParentNode().orElse(null) instanceof AssignExpr ae && ae.getTarget() == ne)
                            && !(ne.getParentNode().orElse(null) instanceof FieldAccessExpr)) {
                        String gName = getterMethodName(fn, getterNeeded.get(fn));
                        ne.replace(StaticJavaParser.parseExpression(delegateField + "." + gName + "()"));
                    }
                }
            }
        }

        return new CompoundOutcome(true, req.recipe(),
                List.of(
                        new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, printAstPreserving(cu), false),
                        new JavaRepairRecipes.FileChange(newClassPath, "", newCls.toString(), true)),
                true, "EXTRACTED_CLASS:" + newClassName);
    }

    private static String getterMethodName(String fieldName, String fieldType) {
        String cap = Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
        return "boolean".equals(fieldType) ? ("is" + cap) : ("get" + cap);
    }

    // ─── 6. BREAK_PACKAGE_SCC_CYCLE ───

    private static CompoundOutcome applyBreakPackageSccCycle(CompoundRequest req, Map<String, String> files) {
        String callerText = files.get(req.sourcePath());
        String targetText = files.get(req.targetPath());
        if (callerText == null || targetText == null) return fail(req.recipe(), "CALLER_OR_TARGET_NOT_FOUND");
        Optional<CompilationUnit> callerCuOpt = parse(callerText);
        Optional<CompilationUnit> targetCuOpt = parse(targetText);
        if (callerCuOpt.isEmpty() || targetCuOpt.isEmpty()) return fail(req.recipe(), "PARSE_FAILED");

        CompilationUnit callerCu = callerCuOpt.get();
        CompilationUnit targetCu = targetCuOpt.get();
        ClassOrInterfaceDeclaration targetCls = targetCu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (targetCls == null) return fail(req.recipe(), "TARGET_CLASS_NOT_FOUND");

        String nl = callerText.contains("\r\n") ? "\r\n" : "\n";
        String callerPkg = callerCu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        String targetPkg = targetCu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        String targetSimple = targetCls.getNameAsString();
        String targetFqn = targetPkg.isEmpty() ? targetSimple : targetPkg + "." + targetSimple;
        String ifaceName = req.targetClassName().isEmpty() ? targetSimple + "Port" : req.targetClassName();
        String ifaceFqn = callerPkg.isEmpty() ? ifaceName : callerPkg + "." + ifaceName;
        String ifacePath = siblingPath(req.sourcePath(), ifaceName + ".java");

        // Build interface containing public non-static methods of targetClass (preserving type params & throws) + imports
        var sigBuilder = new StringBuilder();
        for (MethodDeclaration md : targetCls.getMethods()) {
            if (md.isPublic() && !md.isStatic()) {
                sigBuilder.append("    ");
                if (!md.getTypeParameters().isEmpty()) {
                    sigBuilder.append(md.getTypeParameters().stream()
                            .map(Object::toString)
                            .collect(Collectors.joining(", ", "<", "> ")));
                }
                String paramsStr = md.getParameters().stream()
                        .map(Node::toString)
                        .collect(Collectors.joining(", "));
                sigBuilder.append(md.getTypeAsString()).append(" ")
                        .append(md.getNameAsString()).append("(").append(paramsStr).append(")");
                if (!md.getThrownExceptions().isEmpty()) {
                    sigBuilder.append(" throws ")
                            .append(md.getThrownExceptions().stream()
                                    .map(ReferenceType::asString)
                                    .collect(Collectors.joining(", ")));
                }
                sigBuilder.append(";").append(nl);
            }
        }
        String sigBlock = sigBuilder.toString();
        var iface = new StringBuilder();
        if (!callerPkg.isEmpty()) iface.append("package ").append(callerPkg).append(";").append(nl).append(nl);
        boolean addedImport = false;
        for (var imp : targetCu.getImports()) {
            if (imp.isStatic()) continue;
            String impName = imp.getNameAsString();
            String simpleImp = impName.contains(".") ? impName.substring(impName.lastIndexOf('.') + 1) : impName;
            if (imp.isAsterisk() || sigBlock.matches("(?s).*\\b" + java.util.regex.Pattern.quote(simpleImp) + "\\b.*")) {
                iface.append(imp.toString().strip()).append(nl);
                addedImport = true;
            }
        }
        if (addedImport) iface.append(nl);
        iface.append("public interface ").append(ifaceName).append(" {").append(nl)
                .append(sigBlock)
                .append("}").append(nl);

        // Update caller via OpenRewrite 8.87.7 JavaIsoVisitor LST rewrite:
        // replaces type references to targetSimple with ifaceName without corrupting comments, strings, or `new Target()`!
        String callerAfter = rewriteSccCallerWithOpenRewriteLst(callerText, targetFqn, targetSimple, ifaceName, files.values());

        // Update target class via JavaParser AST + OpenRewrite LST: import callerPkg.ifaceName (if cross-package)
        // and add `implements ifaceName` strictly on the actual class declaration
        String targetAfter = targetText;
        if (!callerPkg.isEmpty() && !callerPkg.equals(targetPkg)) {
            boolean alreadyImported = targetCu.getImports().stream()
                    .anyMatch(imp -> ifaceFqn.equals(imp.getNameAsString()));
            if (!alreadyImported) {
                LexicalPreservingPrinter.setup(targetCu);
                targetCu.addImport(ifaceFqn);
                targetAfter = printAstPreserving(targetCu);
            }
        }
        targetAfter = addImplementsToClassWithOpenRewriteLst(targetAfter, targetSimple, ifaceName, files.values());

        return new CompoundOutcome(true, req.recipe(),
                List.of(
                        new JavaRepairRecipes.FileChange(ifacePath, "", iface.toString(), true),
                        new JavaRepairRecipes.FileChange(req.sourcePath(), callerText, callerAfter, false),
                        new JavaRepairRecipes.FileChange(req.targetPath(), targetText, targetAfter, false)),
                true, "BROKE_SCC_CYCLE:" + ifaceName);
    }

    // ─── 7. INLINE_METHOD ───

    private static CompoundOutcome applyInlineMethod(CompoundRequest req, Map<String, String> files) {
        String srcText = files.get(req.sourcePath());
        if (srcText == null || srcText.isBlank()) return fail(req.recipe(), "SOURCE_FILE_NOT_FOUND");
        Optional<CompilationUnit> cuOpt = parse(srcText);
        if (cuOpt.isEmpty()) return fail(req.recipe(), "SOURCE_PARSE_FAILED");
        CompilationUnit cu = cuOpt.get();
        LexicalPreservingPrinter.setup(cu);

        MethodLookup helperLookup = resolveMethodUnique(cu, req.sourceMethodName(), "INLINE_METHOD_NOT_FOUND");
        if (helperLookup.method() == null || helperLookup.method().getBody().isEmpty()) {
            return fail(req.recipe(), helperLookup.error());
        }
        MethodDeclaration helper = helperLookup.method();
        ClassOrInterfaceDeclaration owner = helper.findAncestor(ClassOrInterfaceDeclaration.class).orElse(null);
        if (owner == null) return fail(req.recipe(), "OWNER_CLASS_NOT_FOUND");
        String helperName = helper.getNameAsString();
        BlockStmt helperBody = helper.getBody().get();

        boolean recursive = helperBody.findAll(MethodCallExpr.class).stream()
                .anyMatch(mc -> mc.getNameAsString().equals(helperName)
                        && mc.getArguments().size() == helper.getParameters().size()
                        && (mc.getScope().isEmpty() || mc.getScope().get() instanceof ThisExpr));
        if (recursive) return fail(req.recipe(), "RECURSIVE_INLINE_UNSUPPORTED");

        int callCount = 0;
        for (MethodDeclaration caller : owner.getMethods()) {
            if (caller == helper || caller.getBody().isEmpty()) continue;
            for (MethodCallExpr mc : new ArrayList<>(caller.getBody().get().findAll(MethodCallExpr.class))) {
                if (mc.getNameAsString().equals(helperName)
                        && mc.getArguments().size() == helper.getParameters().size()
                        && (mc.getScope().isEmpty() || mc.getScope().get() instanceof ThisExpr)) {
                    if (inlineMethodCallSite(mc, helper)) {
                        callCount++;
                    } else {
                        return fail(req.recipe(), "COMPLEX_INLINE_CALL_UNSUPPORTED");
                    }
                }
            }
        }
        if (callCount == 0) return fail(req.recipe(), "INLINE_CALL_SITE_NOT_FOUND");
        helper.remove();
        String after = printAstPreserving(cu);
        return new CompoundOutcome(true, req.recipe(),
                List.of(new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, after, false)),
                true, "INLINED_METHOD:" + helperName);
    }

    // ─── 8. MOVE_AND_INLINE_METHOD ───

    private static CompoundOutcome applyMoveAndInlineMethod(CompoundRequest req, Map<String, String> files) {
        String callerText = files.get(req.sourcePath());
        String tgtText = files.get(req.targetPath());
        if (callerText == null || tgtText == null) return fail(req.recipe(), "SOURCE_OR_TARGET_FILE_NOT_FOUND");
        Optional<CompilationUnit> callerCuOpt = parse(callerText);
        Optional<CompilationUnit> tgtCuOpt = parse(tgtText);
        if (callerCuOpt.isEmpty() || tgtCuOpt.isEmpty()) return fail(req.recipe(), "PARSE_FAILED");

        CompilationUnit callerCu = callerCuOpt.get();
        CompilationUnit tgtCu = tgtCuOpt.get();
        MethodLookup helperLookup = resolveMethodUnique(tgtCu, req.sourceMethodName(), "TARGET_METHOD_NOT_FOUND");
        ClassOrInterfaceDeclaration tgtClass = tgtCu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (helperLookup.method() == null || helperLookup.method().getBody().isEmpty() || tgtClass == null) {
            return fail(req.recipe(), helperLookup.error().isEmpty() ? "TARGET_METHOD_NOT_FOUND" : helperLookup.error());
        }
        MethodDeclaration helper = helperLookup.method();
        String helperName = helper.getNameAsString();
        String collabField = resolveCollaboratorFieldName(callerCu, tgtClass.getNameAsString(), req.collaboratorFieldName());
        if (collabField.isEmpty()) return fail(req.recipe(), "COLLABORATOR_FIELD_NOT_FOUND:" + tgtClass.getNameAsString());

        LexicalPreservingPrinter.setup(callerCu);
        int inlined = 0;
        for (MethodDeclaration caller : callerCu.findAll(MethodDeclaration.class)) {
            if (caller.getBody().isEmpty()) continue;
            for (MethodCallExpr mc : new ArrayList<>(caller.getBody().get().findAll(MethodCallExpr.class))) {
                if (mc.getNameAsString().equals(helperName)
                        && mc.getArguments().size() == helper.getParameters().size()
                        && mc.getScope().isPresent()
                        && matchesCollaboratorScope(mc.getScope().get(), collabField)) {
                    if (inlineMethodCallSite(mc, helper)) {
                        inlined++;
                    } else {
                        return fail(req.recipe(), "COMPLEX_MOVE_INLINE_UNSUPPORTED");
                    }
                }
            }
        }
        if (inlined == 0) return fail(req.recipe(), "NO_COLLABORATOR_CALL_SITE_FOUND");

        var changes = new ArrayList<JavaRepairRecipes.FileChange>();
        changes.add(new JavaRepairRecipes.FileChange(req.sourcePath(), callerText, printAstPreserving(callerCu), false));

        // Remove helper from target only if no remaining file references helperName
        boolean referencedElsewhere = false;
        for (var e : files.entrySet()) {
            if (e.getKey().equals(req.sourcePath()) || e.getKey().equals(req.targetPath()) || !e.getKey().endsWith(".java")) {
                continue;
            }
            if (e.getValue().contains(helperName + "(")) {
                referencedElsewhere = true;
                break;
            }
        }
        if (!referencedElsewhere) {
            LexicalPreservingPrinter.setup(tgtCu);
            helper.remove();
            changes.add(new JavaRepairRecipes.FileChange(req.targetPath(), tgtText, printAstPreserving(tgtCu), false));
        }
        return new CompoundOutcome(true, req.recipe(), changes, true, "MOVED_AND_INLINED:" + helperName);
    }

    // ─── 9. SPRING_FIX_SELF_INVOCATION_AOP ───

    private static CompoundOutcome applySpringFixSelfInvocationAop(CompoundRequest req, Map<String, String> files) {
        String srcText = files.get(req.sourcePath());
        if (srcText == null || srcText.isBlank()) return fail(req.recipe(), "SOURCE_FILE_NOT_FOUND");
        Optional<CompilationUnit> cuOpt = parse(srcText);
        if (cuOpt.isEmpty()) return fail(req.recipe(), "SOURCE_PARSE_FAILED");
        CompilationUnit cu = cuOpt.get();
        ClassOrInterfaceDeclaration owner = cu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (owner == null) return fail(req.recipe(), "OWNER_CLASS_NOT_FOUND");

        MethodDeclaration targetMethod = null;
        if (!req.sourceMethodName().isEmpty()) {
            targetMethod = resolveMethodUnique(cu, req.sourceMethodName(), "TARGET_METHOD_NOT_FOUND").method();
        } else {
            for (MethodDeclaration md : owner.getMethods()) {
                if (hasSpringAopMethodAnnotation(md) && isSelfInvokedIn(owner, md)) {
                    targetMethod = md;
                    break;
                }
            }
        }
        if (targetMethod == null || targetMethod.getBody().isEmpty()) {
            return fail(req.recipe(), "SELF_INVOKED_AOP_METHOD_NOT_FOUND");
        }
        if (!isSelfInvokedIn(owner, targetMethod)) {
            return fail(req.recipe(), "METHOD_NOT_SELF_INVOKED");
        }

        String nl = srcText.contains("\r\n") ? "\r\n" : "\n";
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        String delegateName = req.targetClassName().isEmpty()
                ? (owner.getNameAsString() + "AopDelegate") : req.targetClassName();
        String delegatePath = req.targetPath().isEmpty()
                ? siblingPath(req.sourcePath(), delegateName + ".java") : req.targetPath();
        String delegateField = req.collaboratorFieldName().isEmpty()
                ? Character.toLowerCase(delegateName.charAt(0)) + delegateName.substring(1) : req.collaboratorFieldName();
        String methodName = targetMethod.getNameAsString();

        var newCls = new StringBuilder();
        if (!pkg.isEmpty()) newCls.append("package ").append(pkg).append(";").append(nl).append(nl);
        boolean hasServiceImport = cu.getImports().stream()
                .anyMatch(i -> "org.springframework.stereotype.Service".equals(i.getNameAsString()));
        for (var imp : cu.getImports()) {
            newCls.append(imp.toString().strip()).append(nl);
        }
        if (!hasServiceImport) newCls.append("import org.springframework.stereotype.Service;").append(nl);
        newCls.append(nl).append("@Service").append(nl);
        newCls.append("public class ").append(delegateName).append(" {").append(nl);
        MethodDeclaration moved = targetMethod.clone();
        moved.setPrivate(false);
        moved.setPublic(true);
        newCls.append("    ").append(moved.toString().replace("\n", nl + "    ")).append(nl);
        newCls.append("}").append(nl);

        LexicalPreservingPrinter.setup(cu);
        int arity = targetMethod.getParameters().size();
        for (MethodDeclaration caller : owner.getMethods()) {
            if (caller == targetMethod || caller.getBody().isEmpty()) continue;
            for (MethodCallExpr mc : caller.getBody().get().findAll(MethodCallExpr.class)) {
                if (mc.getNameAsString().equals(methodName) && mc.getArguments().size() == arity
                        && (mc.getScope().isEmpty() || mc.getScope().get() instanceof ThisExpr)) {
                    mc.setScope(new NameExpr(delegateField));
                }
            }
        }
        owner.addField(delegateName, delegateField, Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL);
        ConstructorDeclaration ctor = owner.getConstructors().stream().findFirst().orElse(null);
        if (ctor == null) {
            ctor = owner.addConstructor(Modifier.Keyword.PUBLIC);
        }
        if (ctor.getParameters().stream().noneMatch(p -> p.getNameAsString().equals(delegateField))) {
            ctor.addParameter(delegateName, delegateField);
            ctor.getBody().addStatement("this." + delegateField + " = " + delegateField + ";");
        }
        targetMethod.remove();

        return new CompoundOutcome(true, req.recipe(),
                List.of(
                        new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, printAstPreserving(cu), false),
                        new JavaRepairRecipes.FileChange(delegatePath, "", newCls.toString(), true)),
                true, "EXTRACTED_AOP_DELEGATE:" + delegateName);
    }

    // ─── 10. INTRODUCE_PARAMETER_OBJECT ───

    private static CompoundOutcome applyIntroduceParameterObject(CompoundRequest req, Map<String, String> files) {
        String srcText = files.get(req.sourcePath());
        if (srcText == null || srcText.isBlank()) return fail(req.recipe(), "SOURCE_FILE_NOT_FOUND");
        Optional<CompilationUnit> cuOpt = parse(srcText);
        if (cuOpt.isEmpty()) return fail(req.recipe(), "SOURCE_PARSE_FAILED");
        CompilationUnit cu = cuOpt.get();
        ClassOrInterfaceDeclaration owner = cu.findFirst(ClassOrInterfaceDeclaration.class).orElse(null);
        if (owner == null) return fail(req.recipe(), "OWNER_CLASS_NOT_FOUND");

        MethodDeclaration target = null;
        if (!req.sourceMethodName().isEmpty()) {
            target = resolveMethodUnique(cu, req.sourceMethodName(), "TARGET_METHOD_NOT_FOUND").method();
        } else {
            for (MethodDeclaration md : owner.getMethods()) {
                if (md.getParameters().size() >= 4 && md.getBody().isPresent()) {
                    target = md;
                    break;
                }
            }
        }
        if (target == null || target.getBody().isEmpty() || target.getParameters().size() < 2) {
            return fail(req.recipe(), "ELIGIBLE_PARAMETER_LIST_NOT_FOUND");
        }
        if (req.sourceMethodName().isEmpty() && target.getParameters().size() < 4) {
            return fail(req.recipe(), "PARAMETER_COUNT_BELOW_THRESHOLD");
        }

        String methodName = target.getNameAsString();
        String capMethod = Character.toUpperCase(methodName.charAt(0)) + methodName.substring(1);
        String recordName = req.targetClassName().isEmpty() ? (capMethod + "Request") : req.targetClassName();
        String paramVar = req.collaboratorFieldName().isEmpty() ? "request" : req.collaboratorFieldName();
        List<Parameter> origParams = List.copyOf(target.getParameters());
        int arity = origParams.size();
        Set<String> paramNames = origParams.stream().map(Parameter::getNameAsString).collect(Collectors.toCollection(LinkedHashSet::new));

        String recordComponents = origParams.stream()
                .map(p -> p.getTypeAsString() + " " + p.getNameAsString())
                .collect(Collectors.joining(", "));
        String nl = srcText.contains("\r\n") ? "\r\n" : "\n";
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");

        LexicalPreservingPrinter.setup(cu);
        if (req.targetPath().isEmpty()) {
            var recRes = new JavaParser(new ParserConfiguration()
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
                    .parseBodyDeclaration("public record " + recordName + "(" + recordComponents + ") {}");
            if (recRes.isSuccessful() && recRes.getResult().isPresent()) {
                owner.addMember(recRes.getResult().get());
            } else {
                return fail(req.recipe(), "RECORD_DECLARATION_PARSE_FAILED");
            }
        }

        // Rewrite parameter reads inside target body to paramVar.<param>()
        for (NameExpr ne : new ArrayList<>(target.getBody().get().findAll(NameExpr.class))) {
            String pn = ne.getNameAsString();
            if (paramNames.contains(pn)
                    && !(ne.getParentNode().orElse(null) instanceof FieldAccessExpr)
                    && !(ne.getParentNode().orElse(null) instanceof AssignExpr ae && ae.getTarget() == ne)) {
                ne.replace(StaticJavaParser.parseExpression(paramVar + "." + pn + "()"));
            }
        }
        for (Parameter p : new ArrayList<>(target.getParameters())) {
            p.remove();
        }
        target.addParameter(recordName, paramVar);

        // Update matching calls within same CU to wrap args into new <RecordName>(...)
        for (MethodDeclaration caller : owner.getMethods()) {
            if (caller == target || caller.getBody().isEmpty()) continue;
            for (MethodCallExpr mc : new ArrayList<>(caller.getBody().get().findAll(MethodCallExpr.class))) {
                if (mc.getNameAsString().equals(methodName) && mc.getArguments().size() == arity) {
                    String argsJoined = mc.getArguments().stream().map(Node::toString).collect(Collectors.joining(", "));
                    mc.setArguments(new com.github.javaparser.ast.NodeList<>(
                            StaticJavaParser.parseExpression("new " + recordName + "(" + argsJoined + ")")));
                }
            }
        }

        var changes = new ArrayList<JavaRepairRecipes.FileChange>();
        changes.add(new JavaRepairRecipes.FileChange(req.sourcePath(), srcText, printAstPreserving(cu), false));
        if (!req.targetPath().isEmpty()) {
            var recSrc = new StringBuilder();
            if (!pkg.isEmpty()) recSrc.append("package ").append(pkg).append(";").append(nl).append(nl);
            recSrc.append("public record ").append(recordName).append("(").append(recordComponents).append(") {}").append(nl);
            changes.add(new JavaRepairRecipes.FileChange(req.targetPath(), "", recSrc.toString(), true));
        }
        return new CompoundOutcome(true, req.recipe(), changes, true, "INTRODUCED_PARAMETER_OBJECT:" + recordName);
    }

    private static boolean hasSpringAopMethodAnnotation(MethodDeclaration md) {
        for (var ann : md.getAnnotations()) {
            String n = ann.getNameAsString();
            if (n.endsWith("Transactional") || n.endsWith("Cacheable") || n.endsWith("Async") || n.endsWith("Retryable")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSelfInvokedIn(ClassOrInterfaceDeclaration owner, MethodDeclaration target) {
        String name = target.getNameAsString();
        int arity = target.getParameters().size();
        for (MethodDeclaration md : owner.getMethods()) {
            if (md == target || md.getBody().isEmpty()) continue;
            for (MethodCallExpr mc : md.getBody().get().findAll(MethodCallExpr.class)) {
                if (mc.getNameAsString().equals(name) && mc.getArguments().size() == arity
                        && (mc.getScope().isEmpty() || mc.getScope().get() instanceof ThisExpr)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean inlineMethodCallSite(MethodCallExpr call, MethodDeclaration helper) {
        BlockStmt body = helper.getBody().orElse(null);
        if (body == null || body.getStatements().isEmpty()) return false;
        var stmts = body.getStatements();
        if (call.getArguments().size() != helper.getParameters().size()) return false;
        var argByParam = new LinkedHashMap<String, Expression>();
        for (int i = 0; i < helper.getParameters().size(); i++) {
            argByParam.put(helper.getParameters().get(i).getNameAsString(), call.getArguments().get(i));
        }
        if (stmts.size() == 1 && stmts.get(0) instanceof ReturnStmt rs && rs.getExpression().isPresent()) {
            Expression exprCopy = rs.getExpression().get().clone();
            substituteParamExprs(exprCopy, argByParam);
            Node callParent = call.getParentNode().orElse(null);
            if (exprCopy instanceof BinaryExpr && (callParent instanceof BinaryExpr || callParent instanceof UnaryExpr)) {
                call.replace(new EnclosedExpr(exprCopy));
            } else {
                call.replace(exprCopy);
            }
            return true;
        }
        // Multi-statement void helper directly inside ExpressionStmt
        Optional<Node> parent = call.getParentNode();
        if ("void".equals(helper.getTypeAsString())
                && parent.isPresent() && parent.get() instanceof ExpressionStmt es
                && es.getParentNode().orElse(null) instanceof BlockStmt callerBlock) {
            int idx = callerBlock.getStatements().indexOf(es);
            if (idx < 0) return false;
            var replacements = new ArrayList<Statement>();
            for (Statement st : stmts) {
                Statement copy = st.clone();
                substituteParamExprs(copy, argByParam);
                replacements.add(copy);
            }
            callerBlock.getStatements().remove(idx);
            for (int i = replacements.size() - 1; i >= 0; i--) {
                callerBlock.getStatements().add(idx, replacements.get(i));
            }
            return true;
        }
        return false;
    }

    private static void substituteParamExprs(Node root, Map<String, Expression> argByParam) {
        for (NameExpr ne : new ArrayList<>(root.findAll(NameExpr.class))) {
            Expression replacement = argByParam.get(ne.getNameAsString());
            if (replacement != null
                    && !(ne.getParentNode().orElse(null) instanceof FieldAccessExpr)) {
                Expression copy = replacement.clone();
                if (copy instanceof BinaryExpr && ne.getParentNode().orElse(null) instanceof BinaryExpr) {
                    copy = new EnclosedExpr(copy);
                }
                ne.replace(copy);
            }
        }
    }

    // ─── Helpers & OpenRewrite 8.87.7 LST Verifier ───

    private static volatile List<java.nio.file.Path> cachedRuntimeClasspath;

    private static org.openrewrite.java.JavaParser createOpenRewriteParser() {
        try {
            List<java.nio.file.Path> cp = cachedRuntimeClasspath;
            if (cp == null) {
                cp = List.copyOf(org.openrewrite.java.JavaParser.runtimeClasspath());
                cachedRuntimeClasspath = cp;
            }
            if (!cp.isEmpty()) {
                return org.openrewrite.java.JavaParser.fromJavaVersion().classpath(cp).build();
            }
        } catch (RuntimeException | LinkageError ignored) {
            cachedRuntimeClasspath = List.of();
        }
        return org.openrewrite.java.JavaParser.fromJavaVersion().build();
    }

    private static Optional<J.CompilationUnit> parsePrimaryWithContext(
            String primarySource, String primarySimpleClassName, Collection<String> contextSources, ExecutionContext ctx) {
        var allSources = new ArrayList<String>();
        allSources.add(primarySource);
        if (contextSources != null) {
            for (String s : contextSources) {
                if (s != null && !s.isBlank() && !s.equals(primarySource)) {
                    if (primarySimpleClassName != null && !primarySimpleClassName.isBlank()
                            && s.contains("class " + primarySimpleClassName)) {
                        continue;
                    }
                    allSources.add(s);
                    if (allSources.size() >= 17) break;
                }
            }
        }
        org.openrewrite.java.JavaParser parser = createOpenRewriteParser();
        List<SourceFile> parsed = parser.parse(ctx, allSources.toArray(String[]::new)).toList();
        for (SourceFile sf : parsed) {
            if (sf instanceof J.CompilationUnit cu) {
                if (primarySimpleClassName == null || primarySimpleClassName.isBlank()
                        || cu.getClasses().stream().anyMatch(cd -> primarySimpleClassName.equals(cd.getSimpleName()))) {
                    return Optional.of(cu);
                }
            }
        }
        return parsed.isEmpty() || !(parsed.getFirst() instanceof J.CompilationUnit cu)
                ? Optional.empty() : Optional.of(cu);
    }

    private static boolean verifyOpenRewriteLst(List<JavaRepairRecipes.FileChange> changes) {
        var sources = new ArrayList<String>();
        for (var ch : changes) {
            if (ch.path().endsWith(".java") && ch.afterText() != null && !ch.afterText().isBlank()) {
                sources.add(ch.afterText());
            }
        }
        if (sources.isEmpty()) return true;
        try {
            org.openrewrite.java.JavaParser parser = createOpenRewriteParser();
            ExecutionContext ctx = new InMemoryExecutionContext(t -> {});
            List<SourceFile> parsed = parser.parse(ctx, sources.toArray(String[]::new)).toList();
            if (parsed.size() != sources.size()) return false;
            return parsed.stream().noneMatch(sf -> sf instanceof ParseError);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static CompoundOutcome fail(JavaRepairRecipes.Recipe recipe, String reason) {
        return new CompoundOutcome(false, recipe, List.of(), false, reason);
    }

    private record MethodLookup(MethodDeclaration method, String error) {}

    private static MethodLookup resolveMethodUnique(
            CompilationUnit cu, String methodName, String notFoundReason) {
        if (methodName == null || methodName.isBlank()) {
            return new MethodLookup(null, notFoundReason);
        }
        String target = methodName.strip();
        boolean signatureLookup = target.contains("(");
        var matches = new ArrayList<MethodDeclaration>();
        for (MethodDeclaration md : cu.findAll(MethodDeclaration.class)) {
            if (signatureLookup) {
                if (md.getSignature().asString().equals(target)) {
                    matches.add(md);
                }
            } else if (md.getNameAsString().equals(target)) {
                matches.add(md);
            }
        }
        if (matches.isEmpty()) {
            return new MethodLookup(null, notFoundReason);
        }
        if (matches.size() > 1) {
            return new MethodLookup(null, "AMBIGUOUS_OVERLOADED_METHOD:" + target);
        }
        return new MethodLookup(matches.getFirst(), "");
    }

    private static MethodDeclaration buildExtractedMethodAst(
            String methodName,
            List<Modifier.Keyword> modifiers,
            String returnType,
            List<String> paramDecls,
            com.github.javaparser.ast.NodeList<ReferenceType> thrownExceptions,
            List<Statement> selected,
            String escapedVarName,
            String collabFieldToUnscope) {
        var md = new MethodDeclaration();
        for (Modifier.Keyword kw : modifiers) {
            md.addModifier(kw);
        }
        md.setType(StaticJavaParser.parseType(returnType));
        md.setName(methodName);
        for (String p : paramDecls) {
            md.addParameter(StaticJavaParser.parseParameter(p));
        }
        if (thrownExceptions != null) {
            for (ReferenceType ex : thrownExceptions) {
                md.addThrownException(ex.clone());
            }
        }
        BlockStmt body = new BlockStmt();
        for (Statement s : selected) {
            Statement copy = s.clone();
            if (collabFieldToUnscope != null && !collabFieldToUnscope.isEmpty()) {
                rewriteCollaboratorRefsInNode(copy, collabFieldToUnscope);
            }
            body.addStatement(copy);
        }
        if (escapedVarName != null && !escapedVarName.isEmpty()) {
            body.addStatement(new ReturnStmt(new NameExpr(escapedVarName)));
        }
        md.setBody(body);
        return md;
    }

    private static void replaceStatementsInBlock(
            BlockStmt block, List<Statement> selected, Statement replacement) {
        var stmts = block.getStatements();
        int firstIdx = stmts.indexOf(selected.getFirst());
        if (firstIdx < 0) return;
        stmts.set(firstIdx, replacement);
        for (int i = selected.size() - 1; i >= 1; i--) {
            stmts.remove(selected.get(i));
        }
    }

    private static void rewriteCollaboratorRefsInNode(Node root, String collabField) {
        for (MethodCallExpr mc : root.findAll(MethodCallExpr.class)) {
            if (mc.getScope().isPresent() && matchesCollaboratorScope(mc.getScope().get(), collabField)) {
                mc.removeScope();
            }
        }
        for (FieldAccessExpr fa : root.findAll(FieldAccessExpr.class)) {
            if (matchesCollaboratorScope(fa.getScope(), collabField)) {
                fa.setScope(new ThisExpr());
            }
        }
    }

    private static boolean hasSpringOrCtorInjection(ClassOrInterfaceDeclaration owner, Set<String> clusterFields) {
        for (var ann : owner.getAnnotations()) {
            String n = ann.getNameAsString();
            if (n.endsWith("Service") || n.endsWith("Component") || n.endsWith("Repository")
                    || n.endsWith("Controller") || n.endsWith("RestController") || n.endsWith("Named")) {
                return true;
            }
        }
        for (FieldDeclaration fd : owner.getFields()) {
            boolean inCluster = fd.getVariables().stream().anyMatch(v -> clusterFields.contains(v.getNameAsString()));
            if (inCluster) {
                for (var ann : fd.getAnnotations()) {
                    if (ann.getNameAsString().endsWith("Autowired") || ann.getNameAsString().endsWith("Inject")) {
                        return true;
                    }
                }
            }
        }
        for (ConstructorDeclaration cd : owner.getConstructors()) {
            for (Parameter p : cd.getParameters()) {
                if (clusterFields.contains(p.getNameAsString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String printAstPreserving(CompilationUnit cu) {
        try {
            return LexicalPreservingPrinter.print(cu);
        } catch (RuntimeException ex) {
            return cu.toString();
        }
    }

    private static Optional<CompilationUnit> parse(String src) {
        ParserConfiguration cfg = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setAttributeComments(true);
        var res = new JavaParser(cfg).parse(src);
        return res.isSuccessful() ? res.getResult() : Optional.empty();
    }

    private static List<Statement> collectSelectedStatements(BlockStmt body, int startLine, int endLine) {
        var out = new ArrayList<Statement>();
        for (Statement s : body.getStatements()) {
            int sBegin = s.getBegin().map(p -> p.line).orElse(-1);
            int sEnd = s.getEnd().map(p -> p.line).orElse(-1);
            if (sBegin >= startLine && sEnd <= endLine && sBegin > 0) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean containsBareJump(Statement s) {
        for (BreakStmt bs : s.findAll(BreakStmt.class)) {
            if (!hasEnclosingWithin(bs, s, ForStmt.class, WhileStmt.class, ForEachStmt.class, DoStmt.class, SwitchStmt.class)) {
                return true;
            }
        }
        for (ContinueStmt cs : s.findAll(ContinueStmt.class)) {
            if (!hasEnclosingWithin(cs, s, ForStmt.class, WhileStmt.class, ForEachStmt.class, DoStmt.class)) {
                return true;
            }
        }
        return false;
    }

    @SafeVarargs
    private static boolean hasEnclosingWithin(Node start, Node boundary, Class<? extends Node>... targets) {
        Optional<Node> cur = start.getParentNode();
        while (cur.isPresent()) {
            Node n = cur.get();
            for (Class<? extends Node> t : targets) {
                if (t.isInstance(n)) return true;
            }
            if (n == boundary) break;
            cur = n.getParentNode();
        }
        return false;
    }

    private static boolean containsUnsafeReturn(List<Statement> selected) {
        if (selected.isEmpty()) return false;
        Statement last = selected.getLast();
        for (int i = 0; i < selected.size(); i++) {
            Statement s = selected.get(i);
            for (ReturnStmt rs : s.findAll(ReturnStmt.class)) {
                // Skip returns nested inside lambdas or anonymous classes
                if (hasEnclosingWithin(rs, s, LambdaExpr.class, ObjectCreationExpr.class)) continue;
                // Only an unconditional top-level final ReturnStmt is safely extractable without control-flow split
                if (!(i == selected.size() - 1 && rs == last)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> collectAssignedNamesIn(List<Statement> stmts) {
        var assigned = new LinkedHashSet<String>();
        for (Statement st : stmts) {
            for (AssignExpr ae : st.findAll(AssignExpr.class)) {
                if (ae.getTarget() instanceof NameExpr ne) {
                    assigned.add(ne.getNameAsString());
                }
            }
            for (UnaryExpr ue : st.findAll(UnaryExpr.class)) {
                var op = ue.getOperator();
                if ((op == UnaryExpr.Operator.PREFIX_INCREMENT || op == UnaryExpr.Operator.POSTFIX_INCREMENT
                        || op == UnaryExpr.Operator.PREFIX_DECREMENT || op == UnaryExpr.Operator.POSTFIX_DECREMENT)
                        && ue.getExpression() instanceof NameExpr ne) {
                    assigned.add(ne.getNameAsString());
                }
            }
        }
        return assigned;
    }

    /**
     * Rewrites external method call sites using an OpenRewrite 8.87.7 {@link JavaIsoVisitor} LST pass:
     * only updates {@code J.MethodInvocation} calls whose method name, exact arity, AND declared receiver type
     * match {@code allowedReceiverTypes} — never touching comments, string literals, or unrelated classes.
     */
    private static String rewriteCallSitesWithOpenRewriteLst(
            String javaSource,
            String oldMethodName,
            String newMethodName,
            int expectedArity,
            Set<String> allowedReceiverTypes,
            Collection<String> contextSources) {
        try {
            ExecutionContext ctx = new InMemoryExecutionContext(t -> {});
            String primarySimple = parse(javaSource)
                    .flatMap(u -> u.findFirst(ClassOrInterfaceDeclaration.class))
                    .map(ClassOrInterfaceDeclaration::getNameAsString)
                    .orElse("");
            Optional<J.CompilationUnit> cuOpt = parsePrimaryWithContext(javaSource, primarySimple, contextSources, ctx);
            if (cuOpt.isEmpty()) {
                return javaSource;
            }
            J.CompilationUnit cu = cuOpt.get();
            // Collect declared variable/field/parameter simple types inside this compilation unit
            var varSimpleTypes = new HashMap<String, String>();
            new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.VariableDeclarations visitVariableDeclarations(J.VariableDeclarations vd, ExecutionContext c) {
                    if (vd.getTypeExpression() != null) {
                        String rawType = vd.getTypeExpression().printTrimmed(getCursor());
                        String simple = stripGenericsAndPackage(rawType);
                        for (J.VariableDeclarations.NamedVariable nv : vd.getVariables()) {
                            varSimpleTypes.put(nv.getSimpleName(), simple);
                        }
                    }
                    return super.visitVariableDeclarations(vd, c);
                }
            }.visit(cu, ctx);

            J rewritten = new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodInvocation visitMethodInvocation(J.MethodInvocation mi, ExecutionContext c) {
                    J.MethodInvocation updated = super.visitMethodInvocation(mi, c);
                    if (!oldMethodName.equals(updated.getSimpleName())) return updated;
                    int actualArity = updated.getArguments().size() == 1 && updated.getArguments().getFirst() instanceof J.Empty
                            ? 0 : updated.getArguments().size();
                    if (actualArity != expectedArity) return updated;
                    if (updated.getSelect() == null) return updated;
                    String selectText = updated.getSelect().printTrimmed(getCursor());
                    String recvType = resolveSelectSimpleType(selectText, varSimpleTypes);
                    if (recvType == null || !allowedReceiverTypes.contains(recvType)) {
                        return updated;
                    }
                    return updated.withName(updated.getName().withSimpleName(newMethodName));
                }
            }.visit(cu, ctx);
            return rewritten instanceof SourceFile sf ? sf.printAll() : javaSource;
        } catch (RuntimeException ex) {
            return javaSource;
        }
    }

    /**
     * Rewrites caller type references from {@code targetSimple} to {@code ifaceName} via OpenRewrite 8.87.7
     * {@link JavaIsoVisitor}, preserving comments, strings, and {@code new targetSimple(...)} constructor sites.
     */
    private static String rewriteSccCallerWithOpenRewriteLst(
            String callerSource, String targetFqn, String targetSimple, String ifaceName, Collection<String> contextSources) {
        try {
            ExecutionContext ctx = new InMemoryExecutionContext(t -> {});
            String callerSimple = parse(callerSource)
                    .flatMap(u -> u.findFirst(ClassOrInterfaceDeclaration.class))
                    .map(ClassOrInterfaceDeclaration::getNameAsString)
                    .orElse("");
            Optional<J.CompilationUnit> cuOpt = parsePrimaryWithContext(callerSource, callerSimple, contextSources, ctx);
            if (cuOpt.isEmpty()) {
                return callerSource;
            }
            J.CompilationUnit cu = cuOpt.get();
            boolean[] retainedConcreteNew = new boolean[]{false};
            J rewritten = new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.NewClass visitNewClass(J.NewClass nc, ExecutionContext c) {
                    if (nc.getClazz() != null && targetSimple.equals(stripGenericsAndPackage(nc.getClazz().printTrimmed(getCursor())))) {
                        retainedConcreteNew[0] = true;
                        // Do NOT turn `new Target()` into illegal `new TargetPort()`!
                        return nc;
                    }
                    return super.visitNewClass(nc, c);
                }

                @Override
                public J.VariableDeclarations visitVariableDeclarations(J.VariableDeclarations vd, ExecutionContext c) {
                    J.VariableDeclarations u = super.visitVariableDeclarations(vd, c);
                    if (u.getTypeExpression() instanceof J.Identifier id && targetSimple.equals(id.getSimpleName())) {
                        return u.withTypeExpression(id.withSimpleName(ifaceName));
                    }
                    return u;
                }

                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration md, ExecutionContext c) {
                    J.MethodDeclaration u = super.visitMethodDeclaration(md, c);
                    if (u.getReturnTypeExpression() instanceof J.Identifier id && targetSimple.equals(id.getSimpleName())) {
                        return u.withReturnTypeExpression(id.withSimpleName(ifaceName));
                    }
                    return u;
                }

                @Override
                public J.ParameterizedType visitParameterizedType(J.ParameterizedType pt, ExecutionContext c) {
                    J.ParameterizedType u = super.visitParameterizedType(pt, c);
                    if (u.getTypeParameters() != null) {
                        var newParams = new ArrayList<org.openrewrite.java.tree.Expression>(u.getTypeParameters().size());
                        boolean changed = false;
                        for (var tp : u.getTypeParameters()) {
                            if (tp instanceof J.Identifier id && targetSimple.equals(id.getSimpleName())) {
                                newParams.add(id.withSimpleName(ifaceName));
                                changed = true;
                            } else {
                                newParams.add(tp);
                            }
                        }
                        if (changed) u = u.withTypeParameters(newParams);
                    }
                    return u;
                }
            }.visit(cu, ctx);
            if (!(rewritten instanceof J.CompilationUnit rewrittenCu)) {
                return callerSource;
            }
            if (!retainedConcreteNew[0]) {
                var filteredImports = rewrittenCu.getImports().stream()
                        .filter(imp -> !targetFqn.equals(imp.getTypeName()))
                        .toList();
                rewrittenCu = rewrittenCu.withImports(filteredImports);
            }
            return rewrittenCu.printAll();
        } catch (RuntimeException ex) {
            return callerSource;
        }
    }

    /** Adds {@code implements ifaceName} cleanly on the target {@code J.ClassDeclaration} via OpenRewrite LST. */
    private static String addImplementsToClassWithOpenRewriteLst(
            String targetSource, String targetSimple, String ifaceName, Collection<String> contextSources) {
        try {
            ExecutionContext ctx = new InMemoryExecutionContext(t -> {});
            Optional<J.CompilationUnit> cuOpt = parsePrimaryWithContext(targetSource, targetSimple, contextSources, ctx);
            if (cuOpt.isEmpty()) {
                return targetSource;
            }
            J.CompilationUnit cu = cuOpt.get();
            J rewritten = new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration cd, ExecutionContext c) {
                    if (!targetSimple.equals(cd.getSimpleName())) {
                        return super.visitClassDeclaration(cd, c);
                    }
                    List<TypeTree> existing = cd.getImplements();
                    if (existing != null && existing.stream().anyMatch(t -> ifaceName.equals(t.printTrimmed(getCursor())))) {
                        return cd;
                    }
                    J.Identifier ifaceIdent = new J.Identifier(
                            Tree.randomId(), Space.SINGLE_SPACE, Markers.EMPTY, List.of(), ifaceName, null, null);
                    var nextImpl = new ArrayList<TypeTree>();
                    if (existing != null) nextImpl.addAll(existing);
                    nextImpl.add(ifaceIdent);
                    return cd.withImplements(nextImpl);
                }
            }.visit(cu, ctx);
            return rewritten instanceof SourceFile sf ? sf.printAll() : targetSource;
        } catch (RuntimeException ex) {
            return targetSource;
        }
    }

    private static String resolveSelectSimpleType(String selectText, Map<String, String> varSimpleTypes) {
        if (selectText == null || selectText.isBlank()) return null;
        String clean = selectText.startsWith("this.") ? selectText.substring(5) : selectText;
        if (varSimpleTypes.containsKey(clean)) {
            return varSimpleTypes.get(clean);
        }
        // Static class receiver or direct simple type name (starts with uppercase)
        if (!clean.isEmpty() && Character.isUpperCase(clean.charAt(0)) && !clean.contains(".")) {
            return clean;
        }
        return null;
    }

    private static String stripGenericsAndPackage(String rawType) {
        if (rawType == null) return "";
        String t = rawType.strip();
        int lt = t.indexOf('<');
        if (lt >= 0) t = t.substring(0, lt);
        int br = t.indexOf('[');
        if (br >= 0) t = t.substring(0, br);
        int dot = t.lastIndexOf('.');
        if (dot >= 0) t = t.substring(dot + 1);
        return t.strip();
    }

    private static Map<String, String> collectDeclaredVarTypesBefore(MethodDeclaration origin, Statement firstSelected) {
        var map = new LinkedHashMap<String, String>();
        for (Parameter p : origin.getParameters()) {
            map.put(p.getNameAsString(), p.getTypeAsString());
        }
        int cutLine = firstSelected.getBegin().map(p -> p.line).orElse(Integer.MAX_VALUE);
        origin.getBody().ifPresent(body -> {
            for (Statement st : body.getStatements()) {
                int line = st.getBegin().map(p -> p.line).orElse(Integer.MAX_VALUE);
                if (line >= cutLine) break;
                for (VariableDeclarator vd : st.findAll(VariableDeclarator.class)) {
                    map.put(vd.getNameAsString(), vd.getTypeAsString());
                }
            }
        });
        return map;
    }

    private static Map<String, String> collectDeclaredVarTypesIn(List<Statement> stmts) {
        var map = new LinkedHashMap<String, String>();
        for (Statement st : stmts) {
            for (VariableDeclarator vd : st.findAll(VariableDeclarator.class)) {
                map.put(vd.getNameAsString(), vd.getTypeAsString());
            }
        }
        return map;
    }

    private static Set<String> collectReferencedNames(List<Statement> stmts) {
        var names = new LinkedHashSet<String>();
        for (Statement st : stmts) {
            for (NameExpr ne : st.findAll(NameExpr.class)) {
                names.add(ne.getNameAsString());
            }
        }
        return names;
    }

    private static Set<String> collectReferencedNamesAfter(BlockStmt body, Statement lastSelected) {
        var names = new LinkedHashSet<String>();
        int afterLine = lastSelected.getEnd().map(p -> p.line).orElse(Integer.MAX_VALUE);
        for (Statement st : body.getStatements()) {
            int line = st.getBegin().map(p -> p.line).orElse(-1);
            if (line > afterLine) {
                for (NameExpr ne : st.findAll(NameExpr.class)) {
                    names.add(ne.getNameAsString());
                }
            }
        }
        return names;
    }

    private static String resolveCollaboratorFieldName(CompilationUnit srcCu, String targetClassName, String explicit) {
        if (explicit != null && !explicit.isBlank()) return explicit;
        for (FieldDeclaration fd : srcCu.findAll(FieldDeclaration.class)) {
            if (fd.getCommonType().asString().equals(targetClassName)
                    || fd.getCommonType().asString().endsWith("." + targetClassName)) {
                return fd.getVariables().isEmpty() ? "" : fd.getVariable(0).getNameAsString();
            }
        }
        return "";
    }

    private static boolean matchesCollaboratorScope(Expression scope, String fieldName) {
        if (scope instanceof NameExpr ne) return ne.getNameAsString().equals(fieldName);
        if (scope instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr) {
            return fa.getNameAsString().equals(fieldName);
        }
        return false;
    }

    private static String siblingPath(String path, String fileName) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash + 1) + fileName : fileName;
    }
}
