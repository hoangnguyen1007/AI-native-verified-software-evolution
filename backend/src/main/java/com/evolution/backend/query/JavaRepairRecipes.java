package com.evolution.backend.query;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;

import javax.lang.model.element.Modifier;
import java.util.*;
import java.util.regex.Pattern;

/** Built-in recipes only. No repository-supplied plugins or arbitrary search/replace. */
public final class JavaRepairRecipes {
    public enum Recipe {
        PRIVATE_FIELD("java.remove-unused-private-field","Remove an unannotated private field that has no initializer or source references."),
        CONSTRUCTOR_PARAMETER("java.remove-empty-constructor-parameter","Remove an unannotated sole parameter from an empty constructor; review callers and reflection."),
        IMPORT("java.remove-unused-import","Remove a single named import with no other mention in this compilation unit."),
        INJECTED_FIELD("java.remove-unused-injected-field","Remove an unreferenced private @Autowired/@Inject/@Resource field and prune newly unused single imports."),
        CONSTRUCTOR_DEPENDENCY("java.remove-unused-constructor-dependency","Remove an unreferenced private field assigned from a constructor parameter, the parameter, and newly unused imports."),
        CONVERT_FIELD_INJECTION("java.convert-field-injection-to-constructor","Convert a cited private @Autowired/@Inject field into a private final constructor-injected dependency."),
        LAZY_CYCLE_BREAKER("java.break-cycle-with-lazy-injection","Add Spring @Lazy to a cited @Autowired field or constructor parameter to break a circular bean dependency."),
        REMOVE_UNUSED_PRIVATE_METHOD("java.remove-unused-private-method","Remove an unreferenced, unannotated private method with no serialization or lifecycle role."),
        CONVERT_SETTER_INJECTION("java.convert-setter-injection-to-constructor","Convert a cited @Autowired/@Inject setter method and backing field into private final constructor injection."),
        CONVERT_ALL_FIELD_INJECTIONS("java.convert-all-field-injections-to-constructor","Convert all @Autowired/@Inject fields in the cited class into private final constructor-injected dependencies."),
        MAKE_DEPENDENCY_OPTIONAL("java.make-dependency-optional","Make a cited @Autowired injection site or constructor parameter optional."),
        OBJECT_PROVIDER_CYCLE_BREAKER("java.break-cycle-with-object-provider","Wrap a cited circularly injected dependency in Spring ObjectProvider<T> to break the cycle."),
        REPLACE_NEW_WITH_CONSTRUCTOR_INJECTION("java.replace-new-with-constructor-injection","Replace a cited direct no-arg instantiation of a collaborator with constructor injection."),
        REMOVE_UNUSED_STATIC_IMPORT("java.remove-unused-static-import","Remove a single static import with no other mention in this compilation unit."),
        CONVERT_LOMBOK_FIELD_INJECTION("java.convert-lombok-field-injection","Convert cited @Autowired/@Inject fields in a Lombok @RequiredArgsConstructor class into private final fields."),
        EXTRACT_INTERFACE_DECOUPLE("java.extract-interface-decouple","Extract a <Target>Port interface into the caller's package (multi-file DIP decoupling) to break cycles or forbidden layer dependencies."),
        EXTRACT_METHOD_SAFE("java.extract-method-safe","Safely extract a contiguous block into a private helper method (checking escape variables and preserving OpenRewrite LST formatting)."),
        MOVE_INSTANCE_METHOD("java.move-instance-method","Move an instance method to a collaborator class preserving OO receiver semantics (no forced public static)."),
        EXTRACT_AND_MOVE_METHOD("java.extract-and-move-method","Atomic 2-step compound recipe extracting a cohesive block directly into a collaborator target class method."),
        MOVE_AND_RENAME_METHOD("java.move-and-rename-method","Move and rename a method across classes while deterministically updating every caller in context."),
        EXTRACT_CLASS_GOD_DECOMPOSE("java.extract-class-god-decompose","Extract a cohesive Leiden/DSM field+method cluster from a God Class into a dedicated collaborator delegate."),
        BREAK_PACKAGE_SCC_CYCLE("java.break-package-scc-cycle","Extract a package contract interface and rewire cyclic concrete dependencies to break a Tarjan package SCC."),
        INLINE_METHOD("java.inline-method","Inline a single-caller private helper method directly into its call site."),
        MOVE_AND_INLINE_METHOD("java.move-and-inline-method","Move and inline a single-caller collaborator helper method into the calling class."),
        SPRING_FIX_SELF_INVOCATION_AOP("java.spring-fix-self-invocation-aop","Extract a self-invoked @Transactional/@Cacheable/@Async method into a collaborator bean to restore Spring AOP proxy interception."),
        SPRING_FIX_SINGLETON_PROTOTYPE_SCOPE("java.spring-fix-singleton-prototype-scope","Wrap a prototype-scoped Spring dependency injected into a singleton bean with ObjectProvider<T>."),
        SPRING_QUALIFIER_DISAMBIGUATION("java.spring-qualifier-disambiguation","Add explicit @Qualifier disambiguation to an ambiguous Spring injection point."),
        JSPECIFY_NULL_CONTRACT_REPAIR("java.jspecify-null-contract-repair","Repair a JSpecify nullability contract violation by adding @Nullable or an explicit Objects.requireNonNull guard."),
        FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE("java.fail-close-add-timeout-resilience","Add bounded timeout/fallback guard around a fail-close remote service call."),
        INTRODUCE_PARAMETER_OBJECT("java.introduce-parameter-object","Group a long parameter list (4+ parameters) into a Java record parameter object.");
        final String id, summary;
        Recipe(String id,String summary) { this.id=id; this.summary=summary; }
        public String id() { return id; }
        Spec spec() { return new Spec(id,"1",summary); }
    }
    public record Spec(String id,String version,String summary) {}
    public record FileChange(String path, String beforeText, String afterText, boolean created) {}
    public record MultiFileCandidate(List<FileChange> changes) {
        public MultiFileCandidate { changes = List.copyOf(changes); }
    }
    record Range(int start,int end) {}

    private static final Set<String> SERIALIZATION_FIELDS = Set.of("serialVersionUID","serialPersistentFields");
    private static final Set<String> SERIALIZATION_METHODS = Set.of("readObject","writeObject","readResolve","writeReplace");
    private static final Set<String> EXCLUDED_NEW_TYPES = Set.of(
            "ArrayList","LinkedList","HashMap","LinkedHashMap","TreeMap","HashSet","LinkedHashSet","TreeSet",
            "ConcurrentHashMap","ConcurrentSkipListMap","ConcurrentSkipListSet","ConcurrentLinkedQueue",
            "CopyOnWriteArrayList","CopyOnWriteArraySet","ArrayDeque","PriorityQueue","Vector","Stack",
            "Properties","Hashtable","StringBuilder","StringBuffer","String","Object",
            "ReentrantLock","ReentrantReadWriteLock","StampedLock","Semaphore","CountDownLatch","CyclicBarrier","Phaser",
            "Date","Random","SecureRandom","ThreadLocal","BitSet","UUID","Optional",
            "List","Map","Set","Queue","Deque","Collection","Lock");
    private static final Set<String> DI_ANNOTATION_NAMES = Set.of(
            "Autowired","Inject","Resource","Qualifier",
            "org.springframework.beans.factory.annotation.Autowired",
            "org.springframework.beans.factory.annotation.Qualifier",
            "jakarta.inject.Inject","javax.inject.Inject",
            "jakarta.inject.Qualifier","javax.inject.Qualifier",
            "jakarta.annotation.Resource","javax.annotation.Resource");

    public static Optional<Recipe> find(String id) { return Arrays.stream(Recipe.values()).filter(r -> r.id.equals(id)).findFirst(); }
    public static List<Spec> catalog() { return Arrays.stream(Recipe.values()).map(Recipe::spec).toList(); }

    static List<String> candidates(Recipe recipe, RepairSource.File source, JavaRepairSyntax.Parsed parsed) {
        if (parsed.tree()==null || source.text().contains("\\u")) return List.of();
        if (recipe==Recipe.PRIVATE_FIELD || recipe==Recipe.CONSTRUCTOR_PARAMETER
                || recipe==Recipe.IMPORT || recipe==Recipe.REMOVE_UNUSED_STATIC_IMPORT)
            return edits(recipe,source,parsed).stream().map(r -> outside(source.text(),r)).toList();
        var targets=citationRanges(source);
        var text=source.text();
        var unit=parsed.tree();
        var results=new LinkedHashSet<String>();
        new TreeScanner<Void,Void>() {
            @Override public Void visitClass(ClassTree owner, Void unused) {
                if (owner.getKind()==Tree.Kind.CLASS) {
                    switch (recipe) {
                        case INJECTED_FIELD -> collectInjectedField(owner,unit,parsed,text,targets,results);
                        case CONSTRUCTOR_DEPENDENCY -> collectConstructorDep(owner,unit,parsed,text,targets,results);
                        case CONVERT_FIELD_INJECTION -> collectConvertFieldInjection(owner,unit,parsed,text,targets,results);
                        case LAZY_CYCLE_BREAKER -> collectLazyCycleBreaker(owner,unit,parsed,text,targets,results);
                        case REMOVE_UNUSED_PRIVATE_METHOD -> collectUnusedPrivateMethod(owner,unit,parsed,text,targets,results);
                        case CONVERT_SETTER_INJECTION -> collectConvertSetterInjection(owner,unit,parsed,text,targets,results);
                        case CONVERT_ALL_FIELD_INJECTIONS -> collectConvertAllFieldInjections(owner,unit,parsed,text,targets,results);
                        case MAKE_DEPENDENCY_OPTIONAL -> collectMakeDependencyOptional(owner,unit,parsed,text,targets,results);
                        case OBJECT_PROVIDER_CYCLE_BREAKER -> collectObjectProviderCycleBreaker(owner,unit,parsed,text,targets,results);
                        case REPLACE_NEW_WITH_CONSTRUCTOR_INJECTION -> collectReplaceNewWithConstructorInjection(owner,unit,parsed,text,targets,results);
                        case CONVERT_LOMBOK_FIELD_INJECTION -> collectConvertLombokFieldInjection(owner,unit,parsed,text,targets,results);
                        case SPRING_FIX_SINGLETON_PROTOTYPE_SCOPE -> collectObjectProviderCycleBreaker(owner,unit,parsed,text,targets,results);
                        case SPRING_QUALIFIER_DISAMBIGUATION -> collectSpringQualifierDisambiguation(owner,unit,parsed,text,targets,results);
                        case JSPECIFY_NULL_CONTRACT_REPAIR -> collectJspecifyNullContractRepair(owner,unit,parsed,text,targets,results);
                        case FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE -> collectFailCloseTimeoutResilience(owner,unit,parsed,text,targets,results);
                        case EXTRACT_METHOD_SAFE -> collectCompoundSingleFileCandidate(Recipe.EXTRACT_METHOD_SAFE,owner,parsed,source,results);
                        case INLINE_METHOD -> collectCompoundSingleFileCandidate(Recipe.INLINE_METHOD,owner,parsed,source,results);
                        case INTRODUCE_PARAMETER_OBJECT -> collectCompoundSingleFileCandidate(Recipe.INTRODUCE_PARAMETER_OBJECT,owner,parsed,source,results);
                        default -> {}
                    }
                } else if ((owner.getKind()==Tree.Kind.RECORD || owner.getKind()==Tree.Kind.ENUM)
                        && recipe == Recipe.REMOVE_UNUSED_PRIVATE_METHOD) {
                    collectUnusedPrivateMethod(owner,unit,parsed,text,targets,results);
                }
                return super.visitClass(owner,unused);
            }
        }.scan(unit,null);
        return List.copyOf(results);
    }

    static boolean isMultiFileRecipe(Recipe recipe) {
        return recipe == Recipe.EXTRACT_INTERFACE_DECOUPLE
                || recipe == Recipe.BREAK_PACKAGE_SCC_CYCLE
                || recipe == Recipe.MOVE_INSTANCE_METHOD
                || recipe == Recipe.EXTRACT_AND_MOVE_METHOD
                || recipe == Recipe.MOVE_AND_RENAME_METHOD
                || recipe == Recipe.EXTRACT_CLASS_GOD_DECOMPOSE
                || recipe == Recipe.MOVE_AND_INLINE_METHOD
                || recipe == Recipe.SPRING_FIX_SELF_INVOCATION_AOP;
    }

    static List<MultiFileCandidate> multiFileCandidates(
            Recipe recipe,
            RepairSource.File primarySource,
            JavaRepairSyntax.Parsed primaryParsed,
            Map<String, RepairSource.File> contextFiles,
            JavaRepairSyntax.ContextProfile profile) {
        if (!isMultiFileRecipe(recipe)
                || primaryParsed.tree() == null
                || primarySource.text().contains("\\u") || contextFiles == null || contextFiles.isEmpty()) {
            return List.of();
        }
        return switch (recipe) {
            case EXTRACT_INTERFACE_DECOUPLE ->
                    collectExtractInterfaceDecouple(primarySource, primaryParsed, contextFiles, profile);
            case BREAK_PACKAGE_SCC_CYCLE ->
                    collectBreakPackageSccCycle(primarySource, primaryParsed, contextFiles, profile);
            case SPRING_FIX_SELF_INVOCATION_AOP ->
                    collectSpringFixSelfInvocationAopCandidates(primarySource, primaryParsed, contextFiles);
            case MOVE_INSTANCE_METHOD, EXTRACT_AND_MOVE_METHOD, MOVE_AND_RENAME_METHOD,
                 EXTRACT_CLASS_GOD_DECOMPOSE, MOVE_AND_INLINE_METHOD ->
                    collectCompoundMultiFileCandidates(recipe, primarySource, primaryParsed, contextFiles);
            default -> List.of();
        };
    }

    /** Executes one of the deterministic OO &amp; compound architectural OpenRewrite recipes. */
    public static OpenRewriteCompoundRecipes.CompoundOutcome applyCompound(
            OpenRewriteCompoundRecipes.CompoundRequest request,
            Map<String, String> filesByPath) {
        return OpenRewriteCompoundRecipes.apply(request, filesByPath);
    }

    /** Returns true when {@code recipe} is one of the deterministic OO / compound architectural recipes. */
    public static boolean isCompoundArchitectureRecipe(Recipe recipe) {
        return recipe == Recipe.EXTRACT_METHOD_SAFE
                || recipe == Recipe.MOVE_INSTANCE_METHOD
                || recipe == Recipe.EXTRACT_AND_MOVE_METHOD
                || recipe == Recipe.MOVE_AND_RENAME_METHOD
                || recipe == Recipe.EXTRACT_CLASS_GOD_DECOMPOSE
                || recipe == Recipe.BREAK_PACKAGE_SCC_CYCLE
                || recipe == Recipe.INLINE_METHOD
                || recipe == Recipe.MOVE_AND_INLINE_METHOD
                || recipe == Recipe.SPRING_FIX_SELF_INVOCATION_AOP
                || recipe == Recipe.INTRODUCE_PARAMETER_OBJECT;
    }

    private static void collectConvertLombokFieldInjection(ClassTree owner, CompilationUnitTree unit,
                                                           JavaRepairSyntax.Parsed parsed, String text,
                                                           List<Range> targets, Set<String> out) {
        boolean hasRequiredArgs = owner.getModifiers().getAnnotations().stream()
                .anyMatch(ann -> {
                    String n = ann.getAnnotationType().toString();
                    return n.equals("RequiredArgsConstructor") || n.equals("lombok.RequiredArgsConstructor");
                });
        if (!hasRequiredArgs || !concreteConstructors(owner).isEmpty()) return;
        for (var member : owner.getMembers()) {
            if (!(member instanceof VariableTree field)
                    || !field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    || field.getModifiers().getAnnotations().isEmpty()
                    || field.getInitializer() != null) continue;
            var optFr = range(parsed, field, text.length());
            var optTr = range(parsed, field.getType(), text.length());
            if (optFr.isEmpty() || optTr.isEmpty()) continue;
            var fr = optFr.orElseThrow();
            if (text.charAt(fr.end() - 1) != ';' || !removableText(text, fr)
                    || !citedOverlapping(fr, targets)
                    || hasOverlappingSiblingField(owner, field, fr, parsed, text.length())) continue;
            boolean hasInject = false;
            boolean safeOnly = true;
            for (var ann : field.getModifiers().getAnnotations()) {
                String n = ann.getAnnotationType().toString();
                if (n.endsWith("Autowired") || n.endsWith("Inject")) {
                    hasInject = true;
                } else {
                    safeOnly = false;
                    break;
                }
            }
            if (!hasInject || !safeOnly) continue;
            String typeText = text.substring(optTr.orElseThrow().start(), optTr.orElseThrow().end()).trim();
            String fieldName = field.getName().toString();
            String updated = applyPatches(text, List.of(new TextPatch(fr.start(), fr.end(),
                    "private final " + typeText + " " + fieldName + ";")));
            out.add(pruneUnusedDiImports(updated));
        }
    }

    /**
     * Multi-file Dependency Inversion recipe: extracts a {@code <Target>Port} interface into the
     * caller's package, updates the caller to depend on {@code <Target>Port} (removing the direct
     * dependency on {@code <Target>}), and adds {@code implements <Target>Port} on {@code <Target>}.
     */
    private static List<MultiFileCandidate> collectExtractInterfaceDecouple(
            RepairSource.File callerFile,
            JavaRepairSyntax.Parsed callerParsed,
            Map<String, RepairSource.File> contextFiles,
            JavaRepairSyntax.ContextProfile profile) {
        String callerText = callerFile.text();
        String nl = callerText.contains("\r\n") ? "\r\n" : "\n";
        var callerUnit = callerParsed.tree();
        var targets = citationRanges(callerFile);
        String callerPkg = callerUnit.getPackageName() == null ? "" : callerUnit.getPackageName().toString();

        // Map simple class name -> (file, parsed, classTree, fqn) for candidate concrete target classes
        record TargetInfo(RepairSource.File file, JavaRepairSyntax.Parsed parsed, ClassTree tree, String pkg, String simple, String fqn) {}
        var targetBySimple = new LinkedHashMap<String, TargetInfo>();
        for (var entry : contextFiles.entrySet()) {
            var f = entry.getValue();
            if (f.path().equals(callerFile.path()) || !f.path().endsWith(".java")) continue;
            var p = JavaRepairSyntax.parse(f.text(), profile.forFile(f));
            if (p.tree() == null) continue;
            String tPkg = p.tree().getPackageName() == null ? "" : p.tree().getPackageName().toString();
            for (var decl : p.tree().getTypeDecls()) {
                if (decl instanceof ClassTree cls && cls.getKind() == Tree.Kind.CLASS
                        && cls.getModifiers().getFlags().contains(Modifier.PUBLIC)
                        && !cls.getModifiers().getFlags().contains(Modifier.FINAL)) {
                    String simple = cls.getSimpleName().toString();
                    String fqn = tPkg.isEmpty() ? simple : (tPkg + "." + simple);
                    targetBySimple.putIfAbsent(simple, new TargetInfo(f, p, cls, tPkg, simple, fqn));
                }
            }
        }
        if (targetBySimple.isEmpty()) return List.of();

        var results = new ArrayList<MultiFileCandidate>();
        var seenTypes = new HashSet<String>();
        for (var decl : callerUnit.getTypeDecls()) {
            if (!(decl instanceof ClassTree owner) || owner.getKind() != Tree.Kind.CLASS) continue;
            for (var member : owner.getMembers()) {
                String candidateTypeName = null;
                if (member instanceof VariableTree field) {
                    var fr = range(callerParsed, field, callerText.length());
                    if (fr.isPresent() && (targets.isEmpty() || citedOverlapping(fr.orElseThrow(), targets))) {
                        candidateTypeName = simpleTypeName(field.getType());
                    }
                } else if (member instanceof MethodTree ctor && ctor.getReturnType() == null) {
                    for (var param : ctor.getParameters()) {
                        var pr = range(callerParsed, param, callerText.length());
                        if (pr.isPresent() && (targets.isEmpty() || citedOverlapping(pr.orElseThrow(), targets))) {
                            candidateTypeName = simpleTypeName(param.getType());
                            break;
                        }
                    }
                }
                if (candidateTypeName == null || !seenTypes.add(candidateTypeName)) continue;
                var info = targetBySimple.get(candidateTypeName);
                if (info == null) continue;
                String portName = info.simple() + "Port";
                if (mentions(callerText, portName) || mentions(info.file().text(), portName)) continue;

                // Collect public non-static methods of target class
                var methodSignatures = new ArrayList<String>();
                String targetText = info.file().text();
                for (var tMember : info.tree().getMembers()) {
                    if (!(tMember instanceof MethodTree m) || m.getReturnType() == null) continue;
                    var flags = m.getModifiers().getFlags();
                    if (!flags.contains(Modifier.PUBLIC) || flags.contains(Modifier.STATIC)) continue;
                    var mr = range(info.parsed(), m, targetText.length());
                    var br = m.getBody() == null ? Optional.<Range>empty() : range(info.parsed(), m.getBody(), targetText.length());
                    if (mr.isEmpty() || br.isEmpty()) continue;
                    String header = targetText.substring(mr.orElseThrow().start(), br.orElseThrow().start()).strip();
                    // Strip leading annotations & public modifier for clean interface signature
                    header = header.replaceAll("(?m)^\\s*@\\w+(?:\\([^)]*\\))?\\s*", "").strip();
                    if (header.startsWith("public ")) header = header.substring("public ".length()).strip();
                    if (!header.isEmpty() && methodSignatures.size() < 12) {
                        methodSignatures.add("    " + header + ";");
                    }
                }
                if (methodSignatures.isEmpty()) continue;

                // 1. Build new <Target>Port.java in caller's package directory
                int lastSlash = callerFile.path().lastIndexOf('/');
                String portPath = (lastSlash >= 0 ? callerFile.path().substring(0, lastSlash + 1) : "") + portName + ".java";
                if (contextFiles.containsKey(portPath)) continue;
                var portSrc = new StringBuilder();
                if (!callerPkg.isEmpty()) portSrc.append("package ").append(callerPkg).append(";").append(nl).append(nl);
                // Copy non-conflicting imports from target if their simple names appear in method signatures
                String allSigs = String.join("\n", methodSignatures);
                for (var imp : info.parsed().tree().getImports()) {
                    if (imp.isStatic()) continue;
                    String q = imp.getQualifiedIdentifier().toString();
                    int dot = q.lastIndexOf('.');
                    String impSimple = dot >= 0 ? q.substring(dot + 1) : q;
                    if (!impSimple.equals("*") && mentions(allSigs, impSimple)) {
                        portSrc.append("import ").append(q).append(";").append(nl);
                    }
                }
                if (!portSrc.toString().endsWith(nl + nl) && !portSrc.isEmpty()) portSrc.append(nl);
                portSrc.append("public interface ").append(portName).append(" {").append(nl);
                for (String sig : methodSignatures) portSrc.append(sig).append(nl);
                portSrc.append("}").append(nl);
                String portText = portSrc.toString();

                // 2. Rewrite callerFile: replace type references of TargetSimple -> PortName & drop target import
                String updatedCaller = replaceTypeTokenInCaller(callerText, callerUnit, callerParsed, info.simple(), info.fqn(), portName);
                if (updatedCaller == null || updatedCaller.equals(callerText)) continue;

                // 3. Rewrite targetFile: add `implements <PortName>` and import callerPkg.<PortName> if different package
                String updatedTarget = addImplementsToTarget(info.file().text(), info.parsed(), info.tree(), callerPkg, info.pkg(), portName);
                if (updatedTarget == null || updatedTarget.equals(info.file().text())) continue;

                // Verify all 3 files pass javac parse before offering!
                if (JavaRepairSyntax.parse(portText, profile.forFile(callerFile)).check().status() != JavaRepairSyntax.Status.PASSED
                        || JavaRepairSyntax.parse(updatedCaller, profile.forFile(callerFile)).check().status() != JavaRepairSyntax.Status.PASSED
                        || JavaRepairSyntax.parse(updatedTarget, profile.forFile(info.file())).check().status() != JavaRepairSyntax.Status.PASSED) {
                    continue;
                }
                results.add(new MultiFileCandidate(List.of(
                        new FileChange(portPath, "", portText, true),
                        new FileChange(callerFile.path(), callerText, updatedCaller, false),
                        new FileChange(info.file().path(), info.file().text(), updatedTarget, false))));
            }
        }
        return List.copyOf(results);
    }

    private static String simpleTypeName(Tree typeTree) {
        if (typeTree == null) return null;
        String raw = typeTree.toString().strip();
        int gen = raw.indexOf('<');
        if (gen >= 0) raw = raw.substring(0, gen).strip();
        int dot = raw.lastIndexOf('.');
        return dot >= 0 ? raw.substring(dot + 1) : raw;
    }

    private static String replaceTypeTokenInCaller(String text, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                   String targetSimple, String targetFqn, String portName) {
        // Reject if caller constructs `new TargetSimple(...)` directly (cannot instantiate an interface)
        if (Pattern.compile("\\bnew\\s+" + Pattern.quote(targetSimple) + "\\b").matcher(stripCommentsAndLiterals(text)).find()) {
            return null;
        }
        var patches = new ArrayList<TextPatch>();
        for (var imp : unit.getImports()) {
            if (!imp.isStatic() && imp.getQualifiedIdentifier().toString().equals(targetFqn)) {
                var r = range(parsed, imp, text.length());
                if (r.isPresent()) {
                    var lineR = expandLineIfStandalone(text, r.orElseThrow());
                    patches.add(new TextPatch(lineR.start(), lineR.end(), ""));
                }
            }
        }
        String stripped = stripCommentsAndLiterals(text);
        int typeStart = 0;
        for (var d : unit.getTypeDecls()) {
            long pos = parsed.positions().getStartPosition(unit, d);
            if (pos >= 0) { typeStart = (int) pos; break; }
        }
        var m = Pattern.compile("(?<!\\p{javaJavaIdentifierPart})" + Pattern.quote(targetSimple) + "(?!\\p{javaJavaIdentifierPart})")
                .matcher(stripped);
        boolean replacedAny = false;
        while (m.find()) {
            if (m.start() < typeStart) continue;
            patches.add(new TextPatch(m.start(), m.end(), portName));
            replacedAny = true;
        }
        if (!replacedAny || hasOverlappingTextPatches(patches)) return null;
        return applyPatches(text, patches);
    }

    private static String addImplementsToTarget(String text, JavaRepairSyntax.Parsed parsed, ClassTree cls,
                                                String callerPkg, String targetPkg, String portName) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        var clsRange = range(parsed, cls, text.length());
        if (clsRange.isEmpty()) return null;
        String stripped = stripCommentsAndLiterals(text);
        int openBrace = stripped.indexOf('{', clsRange.orElseThrow().start());
        if (openBrace < 0 || openBrace > clsRange.orElseThrow().end()) return null;
        var patches = new ArrayList<TextPatch>();
        if (!callerPkg.isEmpty() && !callerPkg.equals(targetPkg)) {
            if (!addImportPatch(parsed.tree(), parsed, text, callerPkg + "." + portName, nl, patches)) return null;
        }
        int insertPos = openBrace;
        while (insertPos > clsRange.orElseThrow().start() && Character.isWhitespace(text.charAt(insertPos - 1))) {
            insertPos--;
        }
        String addition = cls.getImplementsClause().isEmpty()
                ? (" implements " + portName)
                : (", " + portName);
        patches.add(new TextPatch(insertPos, insertPos, addition));
        if (hasOverlappingTextPatches(patches)) return null;
        return applyPatches(text, patches);
    }

    static List<Range> edits(Recipe recipe, RepairSource.File source, JavaRepairSyntax.Parsed parsed) {
        if (parsed.tree()==null || source.text().contains("\\u")) return List.of();
        var targets=citationRanges(source);
        var result=new LinkedHashSet<Range>();
        var unit=parsed.tree();
        if (recipe==Recipe.IMPORT) {
            for (var item:unit.getImports()) {
                if (item.isStatic()) continue;
                var range=range(parsed,item,source.text().length());
                if (range.isEmpty() || !cited(range.orElseThrow(),targets)
                        || !(item.getQualifiedIdentifier() instanceof MemberSelectTree select)
                        || select.getIdentifier().contentEquals("*")) continue;
                var edit=range.orElseThrow();
                if (removableText(source.text(),edit) && !mentions(outside(source.text(),edit),select.getIdentifier().toString())) result.add(edit);
            }
        } else if (recipe==Recipe.REMOVE_UNUSED_STATIC_IMPORT) {
            for (var item:unit.getImports()) {
                if (!item.isStatic()) continue;
                var range=range(parsed,item,source.text().length());
                if (range.isEmpty() || !cited(range.orElseThrow(),targets)
                        || !(item.getQualifiedIdentifier() instanceof MemberSelectTree select)
                        || select.getIdentifier().contentEquals("*")) continue;
                var edit=expandLineIfStandalone(source.text(),range.orElseThrow());
                if (removableText(source.text(),edit) && !mentions(outside(source.text(),edit),select.getIdentifier().toString())) result.add(edit);
            }
        } else if (recipe==Recipe.PRIVATE_FIELD || recipe==Recipe.CONSTRUCTOR_PARAMETER) {
            new TreeScanner<Void,Void>() {
                @Override public Void visitClass(ClassTree owner,Void unused) {
                    if (owner.getKind()==Tree.Kind.CLASS) {
                        for (var member:owner.getMembers()) {
                            if (recipe==Recipe.PRIVATE_FIELD && member instanceof VariableTree field
                                    && field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                                    && field.getModifiers().getAnnotations().isEmpty() && field.getInitializer()==null
                                    && !SERIALIZATION_FIELDS.contains(field.getName().toString())) {
                                range(parsed,field,source.text().length()).filter(edit -> cited(edit,targets)
                                        && source.text().charAt(edit.end()-1)==';' && removableText(source.text(),edit)
                                        && owner.getMembers().stream().noneMatch(other -> other!=field && other instanceof VariableTree
                                                && range(parsed,other,source.text().length()).filter(otherRange -> overlaps(edit,otherRange)).isPresent())
                                        && !mentions(outside(source.text(),edit),field.getName().toString())
                                        && !references(unit,field.getName().toString())).ifPresent(result::add);
                            }
                            if (recipe==Recipe.CONSTRUCTOR_PARAMETER && member instanceof MethodTree constructor
                                    && constructor.getReturnType()==null && constructor.getReceiverParameter()==null
                                    && constructor.getBody()!=null && constructor.getBody().getStatements().isEmpty()
                                    && constructor.getParameters().size()==1 && owner.getMembers().stream()
                                        .filter(m -> m instanceof MethodTree method && method.getReturnType()==null).count()==1) {
                                var parameter=constructor.getParameters().getFirst();
                                if (parameter.getModifiers().getAnnotations().isEmpty() && parameter.getModifiers().getFlags().isEmpty()
                                        && !parameter.getType().toString().contains("@"))
                                    range(parsed,parameter,source.text().length()).filter(edit -> cited(edit,targets)
                                            && removableText(source.text(),edit)).ifPresent(result::add);
                            }
                        }
                    }
                    return super.visitClass(owner,unused);
                }
            }.scan(unit,null);
        }
        return List.copyOf(result);
    }

    private static void collectInjectedField(ClassTree owner,CompilationUnitTree unit,JavaRepairSyntax.Parsed parsed,
                                             String text,List<Range> targets,Set<String> out) {
        for (var member : owner.getMembers()) {
            if (!(member instanceof VariableTree field)
                    || !field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    || field.getModifiers().getAnnotations().isEmpty() || field.getInitializer()!=null
                    || SERIALIZATION_FIELDS.contains(field.getName().toString())) continue;
            boolean onlyDi=field.getModifiers().getAnnotations().stream()
                    .allMatch(ann -> DI_ANNOTATION_NAMES.contains(ann.getAnnotationType().toString()));
            if (!onlyDi) continue;
            var optEdit=range(parsed,field,text.length());
            if (optEdit.isEmpty()) continue;
            var edit=optEdit.orElseThrow();
            if (text.charAt(edit.end()-1)!=';' || !removableText(text,edit) || !citedOverlapping(edit,targets)) continue;
            boolean multiDecl=owner.getMembers().stream().anyMatch(other -> other!=field && other instanceof VariableTree
                    && range(parsed,other,text.length()).filter(otherRange -> overlaps(edit,otherRange)).isPresent());
            if (multiDecl) continue;
            String name=field.getName().toString();
            if (!mentionsInTypes(unit,parsed,text,List.of(edit),name) && !referencesInTypes(unit,parsed,List.of(edit),name))
                out.add(removeAndPruneImports(unit,parsed,text,List.of(edit)));
        }
    }

    private static void collectConstructorDep(ClassTree owner,CompilationUnitTree unit,JavaRepairSyntax.Parsed parsed,
                                              String text,List<Range> targets,Set<String> out) {
        var fields=new LinkedHashMap<String,VariableTree>();
        var constructors=new ArrayList<MethodTree>();
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree f) {
                var flags=f.getModifiers().getFlags();
                if (flags.contains(Modifier.PRIVATE) && Set.of(Modifier.PRIVATE,Modifier.FINAL).containsAll(flags)
                        && f.getModifiers().getAnnotations().isEmpty() && f.getInitializer()==null
                        && !SERIALIZATION_FIELDS.contains(f.getName().toString())) {
                    var fRange=range(parsed,f,text.length());
                    boolean multi=owner.getMembers().stream().anyMatch(other -> other!=f && other instanceof VariableTree
                            && fRange.flatMap(r -> range(parsed,other,text.length()).filter(or -> overlaps(r,or))).isPresent());
                    if (!multi) fields.put(f.getName().toString(),f);
                }
            } else if (member instanceof MethodTree m && m.getReturnType()==null && m.getReceiverParameter()==null && m.getBody()!=null) {
                constructors.add(m);
            }
        }
        if (constructors.size()!=1 || fields.isEmpty()) return;
        var ctor=constructors.getFirst();
        var params=ctor.getParameters();
        for (int i=0;i<params.size();i++) {
            var param=params.get(i);
            if (!param.getModifiers().getAnnotations().isEmpty() || param.getType().toString().contains("@")) continue;
            String paramName=param.getName().toString();
            String paramType=normalizedType(param.getType());
            for (var stmt : ctor.getBody().getStatements()) {
                var match=assignedField(stmt,paramName);
                if (match==null) continue;
                var field=fields.get(match.fieldName());
                if (field==null || !normalizedType(field.getType()).equals(paramType)) continue;
                var fRange=range(parsed,field,text.length());
                var pRange=range(parsed,param,text.length());
                var sRange=range(parsed,stmt,text.length());
                if (fRange.isEmpty() || pRange.isEmpty() || sRange.isEmpty()) continue;
                var fr=fRange.orElseThrow(); var pr=pRange.orElseThrow(); var sr=sRange.orElseThrow();
                if (text.charAt(fr.end()-1)!=';' || !removableText(text,fr) || !removableText(text,pr) || !removableText(text,sr)) continue;
                if (!citedOverlapping(fr,targets) && !citedOverlapping(pr,targets) && !citedOverlapping(sr,targets)) continue;
                Range paramRemoval=pr;
                if (params.size()>1) {
                    if (i<params.size()-1) {
                        var nextRange=range(parsed,params.get(i+1),text.length());
                        if (nextRange.isEmpty()) continue;
                        paramRemoval=new Range(pr.start(),nextRange.orElseThrow().start());
                    } else {
                        var prevRange=range(parsed,params.get(i-1),text.length());
                        if (prevRange.isEmpty()) continue;
                        paramRemoval=new Range(prevRange.orElseThrow().end(),pr.end());
                    }
                    if (!removableText(text,paramRemoval)) continue;
                }
                List<Range> removals=List.of(fr,paramRemoval,sr);
                if (overlapsAny(removals)) continue;
                if (mentionsInTypes(unit,parsed,text,removals,field.getName().toString())
                        || referencesInTypes(unit,parsed,removals,field.getName().toString())) continue;
                if (!paramName.equals(field.getName().toString())) {
                    var bodyRange=range(parsed,ctor.getBody(),text.length());
                    if (bodyRange.isEmpty()) continue;
                    String ctorRemaining=outside(text,sr);
                    int bStart=bodyRange.orElseThrow().start();
                    int bEnd=Math.max(bStart,bodyRange.orElseThrow().end()-(sr.end()-sr.start()));
                    if (bEnd<=ctorRemaining.length() && mentions(ctorRemaining.substring(bStart,bEnd),paramName)) continue;
                }
                out.add(removeAndPruneImports(unit,parsed,text,removals));
            }
        }
    }

    private record TextPatch(int start, int end, String replacement) {}

    private static String applyPatches(String text, List<TextPatch> patches) {
        var sorted = new ArrayList<>(patches);
        sorted.sort(Comparator.comparingInt(TextPatch::start).thenComparingInt(TextPatch::end));
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).start() < sorted.get(i - 1).end()) throw new IllegalArgumentException("Overlapping patches");
        }
        var out = new StringBuilder();
        int cursor = 0;
        for (var p : sorted) {
            out.append(text, cursor, p.start()).append(p.replacement());
            cursor = p.end();
        }
        return out.append(text, cursor, text.length()).toString();
    }

    private static void collectConvertFieldInjection(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                     String text, List<Range> targets, Set<String> out) {
        if (hasLombokConstructor(owner)) return;
        var constructors = concreteConstructors(owner);
        if (constructors.size() > 1) return;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        for (var member : owner.getMembers()) {
            if (!(member instanceof VariableTree field)
                    || !field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    || field.getModifiers().getAnnotations().isEmpty()
                    || field.getInitializer() != null) continue;
            var optRange = range(parsed, field, text.length());
            if (optRange.isEmpty()) continue;
            var fr = optRange.orElseThrow();
            if (text.charAt(fr.end() - 1) != ';' || !removableText(text, fr) || !citedOverlapping(fr, targets)) continue;
            if (hasOverlappingSiblingField(owner, field, fr, parsed, text.length())) continue;
            boolean hasInject = false;
            boolean onlyDi = true;
            String qualifier = "";
            for (var ann : field.getModifiers().getAnnotations()) {
                String annName = ann.getAnnotationType().toString();
                if (!DI_ANNOTATION_NAMES.contains(annName)) { onlyDi = false; break; }
                if (annName.endsWith("Autowired") || annName.endsWith("Inject")) hasInject = true;
                if (annName.endsWith("Qualifier")) {
                    var qRange = range(parsed, ann, text.length());
                    if (qRange.isPresent()) qualifier = text.substring(qRange.orElseThrow().start(), qRange.orElseThrow().end()) + " ";
                }
            }
            if (!onlyDi || !hasInject) continue;
            var typeRange = range(parsed, field.getType(), text.length());
            if (typeRange.isEmpty()) continue;
            String typeText = text.substring(typeRange.orElseThrow().start(), typeRange.orElseThrow().end()).trim();
            String fieldName = field.getName().toString();
            String indent = lineIndentAt(text, fr.start());
            String newField = "private final " + typeText + " " + fieldName + ";";
            var patches = new ArrayList<TextPatch>();
            if (constructors.isEmpty()) {
                String ctorBlock = nl + nl + indent + owner.getSimpleName() + "(" + qualifier + typeText + " " + fieldName + ") {"
                        + nl + indent + "    this." + fieldName + " = " + fieldName + ";"
                        + nl + indent + "}";
                patches.add(new TextPatch(fr.start(), fr.end(), newField + ctorBlock));
            } else {
                var ctor = constructors.getFirst();
                if (!appendCtorInjections(ctor, parsed, text, nl, List.of(new InjectedMember(field, fr, typeText, fieldName, qualifier)), patches)) continue;
                patches.add(new TextPatch(fr.start(), fr.end(), newField));
            }
            if (!hasOverlappingTextPatches(patches)) {
                String updated = applyPatches(text, patches);
                out.add(pruneUnusedDiImports(updated));
            }
        }
    }

    private static void collectLazyCycleBreaker(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                String text, List<Range> targets, Set<String> out) {
        boolean hasLazyImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("org.springframework.context.annotation.Lazy") || q.equals("org.springframework.context.annotation.*");
        });
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree field && !field.getModifiers().getAnnotations().isEmpty()) {
                boolean isDi = field.getModifiers().getAnnotations().stream()
                        .anyMatch(ann -> DI_ANNOTATION_NAMES.contains(ann.getAnnotationType().toString()));
                boolean alreadyLazy = field.getModifiers().getAnnotations().stream()
                        .anyMatch(ann -> ann.getAnnotationType().toString().equals("Lazy")
                                || ann.getAnnotationType().toString().equals("org.springframework.context.annotation.Lazy"));
                var fr = range(parsed, field, text.length());
                if (!isDi || alreadyLazy || fr.isEmpty() || !citedOverlapping(fr.orElseThrow(), targets)) continue;
                String indent = lineIndentAt(text, fr.orElseThrow().start());
                var patches = new ArrayList<TextPatch>();
                if (!hasLazyImport && !addImportPatch(unit, parsed, text, "org.springframework.context.annotation.Lazy", nl, patches)) continue;
                patches.add(new TextPatch(fr.orElseThrow().start(), fr.orElseThrow().start(), "@Lazy" + nl + indent));
                out.add(applyPatches(text, patches));
            } else if (member instanceof MethodTree ctor && ctor.getReturnType() == null && ctor.getReceiverParameter() == null) {
                for (var param : ctor.getParameters()) {
                    boolean alreadyLazy = param.getModifiers().getAnnotations().stream()
                            .anyMatch(ann -> ann.getAnnotationType().toString().equals("Lazy")
                                    || ann.getAnnotationType().toString().equals("org.springframework.context.annotation.Lazy"));
                    var pr = range(parsed, param, text.length());
                    if (alreadyLazy || pr.isEmpty() || !citedOverlapping(pr.orElseThrow(), targets)) continue;
                    var patches = new ArrayList<TextPatch>();
                    if (!hasLazyImport && !addImportPatch(unit, parsed, text, "org.springframework.context.annotation.Lazy", nl, patches)) continue;
                    patches.add(new TextPatch(pr.orElseThrow().start(), pr.orElseThrow().start(), "@Lazy "));
                    out.add(applyPatches(text, patches));
                }
            }
        }
    }

    private static void collectUnusedPrivateMethod(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                   String text, List<Range> targets, Set<String> out) {
        for (var member : owner.getMembers()) {
            if (!(member instanceof MethodTree method) || method.getReturnType() == null
                    || method.getReceiverParameter() != null || !method.getModifiers().getAnnotations().isEmpty()) continue;
            var flags = method.getModifiers().getFlags();
            if (!flags.contains(Modifier.PRIVATE) || flags.contains(Modifier.NATIVE)) continue;
            String name = method.getName().toString();
            if (SERIALIZATION_METHODS.contains(name)) continue;
            var optMr = range(parsed, method, text.length());
            if (optMr.isEmpty()) continue;
            var mr = optMr.orElseThrow();
            if (!removableText(text, mr) || !citedOverlapping(mr, targets)) continue;
            var bodyRange = List.of(mr);
            if (!mentionsInTypes(unit, parsed, text, bodyRange, name)
                    && !referencesInTypes(unit, parsed, bodyRange, name)) {
                out.add(removeAndPruneImports(unit, parsed, text, bodyRange));
            }
        }
    }

    private static void collectConvertSetterInjection(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                      String text, List<Range> targets, Set<String> out) {
        if (hasLombokConstructor(owner)) return;
        var constructors = concreteConstructors(owner);
        if (constructors.size() > 1) return;
        var fields = privateUnannotatedOrDiFields(owner);
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        for (var member : owner.getMembers()) {
            if (!(member instanceof MethodTree setter) || setter.getReturnType() == null
                    || setter.getReceiverParameter() != null
                    || !"void".equals(normalizedType(setter.getReturnType()))
                    || setter.getParameters().size() != 1
                    || setter.getBody() == null || setter.getBody().getStatements().size() != 1) continue;
            if (setter.getModifiers().getAnnotations().isEmpty()) continue;
            boolean hasInject = false;
            boolean onlyDi = true;
            for (var ann : setter.getModifiers().getAnnotations()) {
                String n = ann.getAnnotationType().toString();
                if (!DI_ANNOTATION_NAMES.contains(n)) { onlyDi = false; break; }
                if (n.endsWith("Autowired") || n.endsWith("Inject")) hasInject = true;
            }
            if (!onlyDi || !hasInject) continue;
            var param = setter.getParameters().getFirst();
            if (param.getType().toString().contains("@")) continue;
            String qualifier = extractQualifier(param.getModifiers().getAnnotations(), parsed, text);
            if (qualifier == null) qualifier = extractQualifier(setter.getModifiers().getAnnotations(), parsed, text);
            if (qualifier == null) qualifier = "";
            String paramName = param.getName().toString();
            String paramType = normalizedType(param.getType());
            var match = assignedField(setter.getBody().getStatements().getFirst(), paramName);
            if (match == null) continue;
            var field = fields.get(match.fieldName());
            if (field == null || field.getInitializer() != null || !normalizedType(field.getType()).equals(paramType)) continue;
            var optMr = range(parsed, setter, text.length());
            var optFr = range(parsed, field, text.length());
            var optTr = range(parsed, field.getType(), text.length());
            if (optMr.isEmpty() || optFr.isEmpty() || optTr.isEmpty()) continue;
            var mr = optMr.orElseThrow();
            var fr = optFr.orElseThrow();
            if (text.charAt(fr.end() - 1) != ';' || !removableText(text, mr) || !removableText(text, fr)) continue;
            if (!citedOverlapping(mr, targets) && !citedOverlapping(fr, targets)) continue;
            if (hasOverlappingSiblingField(owner, field, fr, parsed, text.length())) continue;
            String setterName = setter.getName().toString();
            if (mentionsInTypes(unit, parsed, text, List.of(mr), setterName)
                    || referencesInTypes(unit, parsed, List.of(mr), setterName)) continue;

            String typeText = text.substring(optTr.orElseThrow().start(), optTr.orElseThrow().end()).trim();
            String fieldName = field.getName().toString();
            String newField = "private final " + typeText + " " + fieldName + ";";
            var patches = new ArrayList<TextPatch>();
            var setterRemoval = expandLineIfStandalone(text, mr);
            patches.add(new TextPatch(setterRemoval.start(), setterRemoval.end(), ""));
            if (constructors.isEmpty()) {
                String indent = lineIndentAt(text, fr.start());
                String ctorBlock = nl + nl + indent + owner.getSimpleName() + "(" + qualifier + typeText + " " + fieldName + ") {"
                        + nl + indent + "    this." + fieldName + " = " + fieldName + ";"
                        + nl + indent + "}";
                patches.add(new TextPatch(fr.start(), fr.end(), newField + ctorBlock));
            } else {
                var ctor = constructors.getFirst();
                if (assignsFieldInConstructor(ctor, fieldName)) continue;
                if (!appendCtorInjections(ctor, parsed, text, nl, List.of(new InjectedMember(field, fr, typeText, fieldName, qualifier)), patches)) continue;
                patches.add(new TextPatch(fr.start(), fr.end(), newField));
            }
            if (!hasOverlappingTextPatches(patches)) {
                out.add(pruneUnusedDiImports(applyPatches(text, patches)));
            }
        }
    }

    private record InjectedMember(VariableTree field, Range range, String typeText, String fieldName, String qualifier) {}

    private static void collectConvertAllFieldInjections(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                         String text, List<Range> targets, Set<String> out) {
        if (hasLombokConstructor(owner)) return;
        var constructors = concreteConstructors(owner);
        if (constructors.size() > 1) return;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        var eligible = new ArrayList<InjectedMember>();
        boolean anyCited = false;
        for (var member : owner.getMembers()) {
            if (!(member instanceof VariableTree field)
                    || !field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    || field.getModifiers().getAnnotations().isEmpty()
                    || field.getInitializer() != null) continue;
            var optFr = range(parsed, field, text.length());
            var optTr = range(parsed, field.getType(), text.length());
            if (optFr.isEmpty() || optTr.isEmpty()) continue;
            var fr = optFr.orElseThrow();
            if (text.charAt(fr.end() - 1) != ';' || !removableText(text, fr) || hasOverlappingSiblingField(owner, field, fr, parsed, text.length())) continue;
            boolean hasInject = false;
            boolean onlyDi = true;
            String qualifier = "";
            for (var ann : field.getModifiers().getAnnotations()) {
                String annName = ann.getAnnotationType().toString();
                if (!DI_ANNOTATION_NAMES.contains(annName)) { onlyDi = false; break; }
                if (annName.endsWith("Autowired") || annName.endsWith("Inject")) hasInject = true;
                if (annName.endsWith("Qualifier")) {
                    var qRange = range(parsed, ann, text.length());
                    if (qRange.isPresent()) qualifier = text.substring(qRange.orElseThrow().start(), qRange.orElseThrow().end()) + " ";
                }
            }
            if (!onlyDi || !hasInject) continue;
            if (citedOverlapping(fr, targets)) anyCited = true;
            String typeText = text.substring(optTr.orElseThrow().start(), optTr.orElseThrow().end()).trim();
            eligible.add(new InjectedMember(field, fr, typeText, field.getName().toString(), qualifier));
        }
        if (!anyCited || eligible.isEmpty()) return;
        var patches = new ArrayList<TextPatch>();
        if (constructors.isEmpty()) {
            for (int i = 0; i < eligible.size(); i++) {
                var item = eligible.get(i);
                String rep = "private final " + item.typeText() + " " + item.fieldName() + ";";
                if (i == eligible.size() - 1) {
                    String indent = lineIndentAt(text, item.range().start());
                    String paramsJoined = eligible.stream()
                            .map(e -> e.qualifier() + e.typeText() + " " + e.fieldName())
                            .collect(java.util.stream.Collectors.joining(", "));
                    var bodyLines = new StringBuilder();
                    for (var e : eligible) {
                        bodyLines.append(nl).append(indent).append("    this.").append(e.fieldName()).append(" = ").append(e.fieldName()).append(";");
                    }
                    rep = rep + nl + nl + indent + owner.getSimpleName() + "(" + paramsJoined + ") {" + bodyLines + nl + indent + "}";
                }
                patches.add(new TextPatch(item.range().start(), item.range().end(), rep));
            }
        } else {
            var ctor = constructors.getFirst();
            if (!appendCtorInjections(ctor, parsed, text, nl, eligible, patches)) return;
            for (var item : eligible) {
                patches.add(new TextPatch(item.range().start(), item.range().end(),
                        "private final " + item.typeText() + " " + item.fieldName() + ";"));
            }
        }
        if (!hasOverlappingTextPatches(patches)) {
            out.add(pruneUnusedDiImports(applyPatches(text, patches)));
        }
    }

    private static void collectMakeDependencyOptional(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                      String text, List<Range> targets, Set<String> out) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        boolean hasOptionalImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("java.util.Optional") || q.equals("java.util.*");
        });
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree field) {
                var fr = range(parsed, field, text.length());
                if (fr.isEmpty() || !citedOverlapping(fr.orElseThrow(), targets)) continue;
                for (var ann : field.getModifiers().getAnnotations()) {
                    String annName = ann.getAnnotationType().toString();
                    if (!annName.endsWith("Autowired")) continue;
                    var ar = range(parsed, ann, text.length());
                    if (ar.isPresent() && !text.substring(ar.orElseThrow().start(), ar.orElseThrow().end()).contains("required")) {
                        int dot = annName.lastIndexOf('.');
                        String base = dot >= 0 ? "@" + annName : "@Autowired";
                        out.add(applyPatches(text, List.of(new TextPatch(ar.orElseThrow().start(), ar.orElseThrow().end(), base + "(required = false)"))));
                    }
                }
            } else if (member instanceof MethodTree method) {
                var mr = range(parsed, method, text.length());
                if (mr.isPresent() && citedOverlapping(mr.orElseThrow(), targets)) {
                    for (var ann : method.getModifiers().getAnnotations()) {
                        String annName = ann.getAnnotationType().toString();
                        if (!annName.endsWith("Autowired")) continue;
                        var ar = range(parsed, ann, text.length());
                        if (ar.isPresent() && !text.substring(ar.orElseThrow().start(), ar.orElseThrow().end()).contains("required")) {
                            String base = annName.contains(".") ? "@" + annName : "@Autowired";
                            out.add(applyPatches(text, List.of(new TextPatch(ar.orElseThrow().start(), ar.orElseThrow().end(), base + "(required = false)"))));
                        }
                    }
                }
                if (method.getReturnType() == null && method.getReceiverParameter() == null && method.getBody() != null) {
                    for (var param : method.getParameters()) {
                        var pr = range(parsed, param, text.length());
                        var ptr = range(parsed, param.getType(), text.length());
                        if (pr.isEmpty() || ptr.isEmpty() || !citedOverlapping(pr.orElseThrow(), targets)) continue;
                        if (isVarargsParameter(param, pr.orElseThrow(), ptr.orElseThrow(), text)) continue;
                        String typeText = text.substring(ptr.orElseThrow().start(), ptr.orElseThrow().end()).trim();
                        if (typeText.startsWith("Optional<") || typeText.startsWith("java.util.Optional<")
                                || Set.of("boolean", "byte", "short", "char", "int", "long", "float", "double").contains(typeText)) continue;
                        String paramName = param.getName().toString();
                        var patches = new ArrayList<TextPatch>();
                        if (!hasOptionalImport && !addImportPatch(unit, parsed, text, "java.util.Optional", nl, patches)) continue;
                        patches.add(new TextPatch(ptr.orElseThrow().start(), ptr.orElseThrow().end(), "Optional<" + typeText + ">"));
                        if (!rewriteOptionalCtorParamUsages(method.getBody(), parsed, text, paramName, patches)) continue;
                        if (!hasOverlappingTextPatches(patches)) {
                            out.add(applyPatches(text, patches));
                        }
                    }
                }
            }
        }
    }

    private static boolean isVarargsParameter(VariableTree param, Range pr, Range ptr, String text) {
        if (param.getType().getKind() != Tree.Kind.ARRAY_TYPE) return false;
        String paramDecl = stripCommentsAndLiterals(text.substring(ptr.start(), pr.end()));
        return paramDecl.contains("...");
    }

    private static boolean rewriteOptionalCtorParamUsages(BlockTree body, JavaRepairSyntax.Parsed parsed, String text,
                                                          String paramName, List<TextPatch> patches) {
        boolean[] unsupported = {false};
        new TreeScanner<Void, Void>() {
            private final Deque<Set<String>> scopes = new ArrayDeque<>();
            private boolean isShadowed() {
                for (var s : scopes) if (s.contains(paramName)) return true;
                return false;
            }
            @Override public Void visitBlock(BlockTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitBlock(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitForLoop(ForLoopTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitForLoop(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitEnhancedForLoop(EnhancedForLoopTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitEnhancedForLoop(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitTry(TryTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitTry(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitCatch(CatchTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitCatch(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitLambdaExpression(LambdaExpressionTree tree, Void v) {
                var names = new HashSet<String>();
                for (var p : tree.getParameters()) names.add(p.getName().toString());
                scopes.push(names);
                try { return scan(tree.getBody(), v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitClass(ClassTree tree, Void v) {
                var names = new HashSet<String>();
                for (var m : tree.getMembers()) {
                    if (m instanceof VariableTree f) names.add(f.getName().toString());
                }
                scopes.push(names);
                try { return super.visitClass(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitMethod(MethodTree tree, Void v) {
                var names = new HashSet<String>();
                for (var p : tree.getParameters()) names.add(p.getName().toString());
                scopes.push(names);
                try { return scan(tree.getBody(), v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitVariable(VariableTree tree, Void v) {
                scan(tree.getInitializer(), v);
                if (!scopes.isEmpty()) scopes.peek().add(tree.getName().toString());
                return null;
            }
            @Override public Void visitBindingPattern(BindingPatternTree tree, Void v) {
                if (!scopes.isEmpty()) scopes.peek().add(tree.getVariable().getName().toString());
                return null;
            }
            @Override public Void visitAssignment(AssignmentTree tree, Void v) {
                if (!isShadowed() && tree.getKind() == Tree.Kind.ASSIGNMENT
                        && tree.getExpression() instanceof IdentifierTree rhs && rhs.getName().contentEquals(paramName)
                        && isFieldTarget(tree.getVariable())) {
                    var rhsRange = range(parsed, rhs, text.length());
                    if (rhsRange.isPresent()) {
                        patches.add(new TextPatch(rhsRange.orElseThrow().start(), rhsRange.orElseThrow().end(), paramName + ".orElse(null)"));
                    } else {
                        unsupported[0] = true;
                    }
                    return null;
                }
                return super.visitAssignment(tree, v);
            }
            private boolean isFieldTarget(ExpressionTree lhs) {
                if (lhs instanceof MemberSelectTree ms && ms.getExpression() instanceof IdentifierTree recv
                        && recv.getName().contentEquals("this")) return true;
                return lhs instanceof IdentifierTree id && !id.getName().contentEquals(paramName);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void v) {
                if (!isShadowed() && isSingleArgRequireNonNull(tree, paramName)) {
                    var callRange = range(parsed, tree, text.length());
                    if (callRange.isPresent()) {
                        patches.add(new TextPatch(callRange.orElseThrow().start(), callRange.orElseThrow().end(), paramName + ".orElseThrow()"));
                    } else {
                        unsupported[0] = true;
                    }
                    return null;
                }
                if (tree.getMethodSelect() instanceof IdentifierTree) {
                    scan(tree.getTypeArguments(), v);
                    scan(tree.getArguments(), v);
                    return null;
                }
                return super.visitMethodInvocation(tree, v);
            }
            @Override public Void visitIdentifier(IdentifierTree tree, Void v) {
                if (!isShadowed() && tree.getName().contentEquals(paramName)) {
                    unsupported[0] = true;
                }
                return null;
            }
        }.scan(body, null);
        return !unsupported[0];
    }

    private static boolean isSingleArgRequireNonNull(MethodInvocationTree call, String paramName) {
        if (call.getArguments().size() != 1) return false;
        if (!(call.getArguments().getFirst() instanceof IdentifierTree arg) || !arg.getName().contentEquals(paramName)) return false;
        if (call.getMethodSelect() instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals("requireNonNull")) {
            String recv = ms.getExpression().toString();
            return recv.equals("Objects") || recv.equals("java.util.Objects");
        }
        return call.getMethodSelect() instanceof IdentifierTree id && id.getName().contentEquals("requireNonNull");
    }

    private static void collectObjectProviderCycleBreaker(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                          String text, List<Range> targets, Set<String> out) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        boolean hasProviderImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("org.springframework.beans.factory.ObjectProvider")
                    || q.equals("org.springframework.beans.factory.*");
        });
        var constructors = concreteConstructors(owner);
        var fields = new LinkedHashMap<String, VariableTree>();
        for (var m : owner.getMembers()) {
            if (m instanceof VariableTree f && f.getModifiers().getFlags().contains(Modifier.PRIVATE)) {
                fields.put(f.getName().toString(), f);
            }
        }
        // Field-injected @Autowired / @Inject or ctor-injected private final field
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree field && field.getModifiers().getFlags().contains(Modifier.PRIVATE)) {
                boolean diField = !field.getModifiers().getAnnotations().isEmpty()
                        && field.getModifiers().getAnnotations().stream().anyMatch(a -> DI_ANNOTATION_NAMES.contains(a.getAnnotationType().toString()));
                var fr = range(parsed, field, text.length());
                var ftr = range(parsed, field.getType(), text.length());
                if (fr.isEmpty() || ftr.isEmpty()) continue;
                String typeText = text.substring(ftr.orElseThrow().start(), ftr.orElseThrow().end()).trim();
                if (typeText.startsWith("ObjectProvider<") || typeText.contains("ObjectProvider<")
                        || Set.of("boolean", "byte", "short", "char", "int", "long", "float", "double").contains(typeText)) continue;
                String fieldName = field.getName().toString();

                VariableTree ctorParam = null;
                StatementTree ctorAssign = null;
                boolean matchedByCtor = false;
                if (constructors.size() == 1) {
                    var ctor = constructors.getFirst();
                    for (var param : ctor.getParameters()) {
                        for (var stmt : ctor.getBody().getStatements()) {
                            var match = assignedField(stmt, param.getName().toString());
                            if (match != null && match.fieldName().equals(fieldName)) {
                                ctorParam = param;
                                ctorAssign = stmt;
                                var pr = range(parsed, param, text.length());
                                matchedByCtor = citedOverlapping(fr.orElseThrow(), targets)
                                        || (pr.isPresent() && citedOverlapping(pr.orElseThrow(), targets));
                                break;
                            }
                        }
                        if (ctorParam != null) break;
                    }
                }
                if (!(diField && citedOverlapping(fr.orElseThrow(), targets)) && !matchedByCtor) continue;
                var patches = new ArrayList<TextPatch>();
                if (!hasProviderImport && !addImportPatch(unit, parsed, text, "org.springframework.beans.factory.ObjectProvider", nl, patches)) {
                    continue;
                }
                patches.add(new TextPatch(ftr.orElseThrow().start(), ftr.orElseThrow().end(), "ObjectProvider<" + typeText + ">"));
                if (ctorParam != null) {
                    var ptr = range(parsed, ctorParam.getType(), text.length());
                    if (ptr.isEmpty()) continue;
                    patches.add(new TextPatch(ptr.orElseThrow().start(), ptr.orElseThrow().end(), "ObjectProvider<" + typeText + ">"));
                }
                var excludedRanges = new ArrayList<Range>();
                excludedRanges.add(fr.orElseThrow());
                if (ctorParam != null) range(parsed, ctorParam, text.length()).ifPresent(excludedRanges::add);
                if (ctorAssign != null) range(parsed, ctorAssign, text.length()).ifPresent(excludedRanges::add);
                rewriteFieldUsagesToGetObject(owner, parsed, text, fieldName, excludedRanges, patches);
                if (!hasOverlappingTextPatches(patches)) {
                    out.add(applyPatches(text, patches));
                }
            }
        }
    }

    private static void rewriteFieldUsagesToGetObject(ClassTree owner, JavaRepairSyntax.Parsed parsed, String text,
                                                      String fieldName, List<Range> excluded, List<TextPatch> patches) {
        String ownerSimpleName = owner.getSimpleName().toString();
        new TreeScanner<Void, Void>() {
            private final Deque<Set<String>> scopes = new ArrayDeque<>();
            private int classDepth = -1;

            private boolean isExcluded(Tree t) {
                return range(parsed, t, text.length())
                        .filter(r -> excluded.stream().anyMatch(ex -> ex.start() <= r.start() && r.end() <= ex.end()))
                        .isPresent();
            }

            private boolean isShadowed() {
                for (var s : scopes) if (s.contains(fieldName)) return true;
                return false;
            }

            private boolean isOwnerThisField(Tree t) {
                if (!(t instanceof MemberSelectTree ms) || !ms.getIdentifier().contentEquals(fieldName)) return false;
                if (ms.getExpression() instanceof IdentifierTree recv && recv.getName().contentEquals("this")) {
                    return classDepth == 0;
                }
                if (ms.getExpression() instanceof MemberSelectTree qualifiedThis
                        && qualifiedThis.getIdentifier().contentEquals("this")
                        && qualifiedThis.getExpression() instanceof IdentifierTree cls
                        && cls.getName().contentEquals(ownerSimpleName)) {
                    return true;
                }
                return false;
            }

            private boolean isDirectFieldLhs(ExpressionTree lhs) {
                if (lhs instanceof IdentifierTree id && id.getName().contentEquals(fieldName) && !isShadowed()) return true;
                return isOwnerThisField(lhs);
            }

            @Override public Void scan(Tree t, Void unused) {
                if (t == null || isExcluded(t)) return null;
                return super.scan(t, unused);
            }

            @Override public Void visitClass(ClassTree tree, Void unused) {
                if (tree == owner) {
                    classDepth = 0;
                    try {
                        for (var m : tree.getMembers()) scan(m, unused);
                        return null;
                    } finally {
                        classDepth = -1;
                    }
                }
                classDepth++;
                var innerFields = new HashSet<String>();
                for (var m : tree.getMembers()) {
                    if (m instanceof VariableTree f) innerFields.add(f.getName().toString());
                }
                scopes.push(innerFields);
                try {
                    for (var m : tree.getMembers()) scan(m, unused);
                    return null;
                } finally {
                    scopes.pop();
                    classDepth--;
                }
            }

            @Override public Void visitMethod(MethodTree tree, Void unused) {
                var paramNames = new HashSet<String>();
                for (var p : tree.getParameters()) paramNames.add(p.getName().toString());
                scopes.push(paramNames);
                try {
                    return scan(tree.getBody(), unused);
                } finally {
                    scopes.pop();
                }
            }

            @Override public Void visitBlock(BlockTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitBlock(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitForLoop(ForLoopTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitForLoop(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitEnhancedForLoop(EnhancedForLoopTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitEnhancedForLoop(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitTry(TryTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitTry(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitCatch(CatchTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitCatch(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitSwitch(SwitchTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitSwitch(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitCase(CaseTree tree, Void unused) {
                scopes.push(new HashSet<>());
                try { return super.visitCase(tree, unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
                var paramNames = new HashSet<String>();
                for (var p : tree.getParameters()) paramNames.add(p.getName().toString());
                scopes.push(paramNames);
                try { return scan(tree.getBody(), unused); }
                finally { scopes.pop(); }
            }

            @Override public Void visitVariable(VariableTree tree, Void unused) {
                scan(tree.getInitializer(), unused);
                if (!scopes.isEmpty()) scopes.peek().add(tree.getName().toString());
                return null;
            }

            @Override public Void visitBindingPattern(BindingPatternTree tree, Void unused) {
                if (!scopes.isEmpty()) scopes.peek().add(tree.getVariable().getName().toString());
                return null;
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                if (tree.getMethodSelect() instanceof IdentifierTree) {
                    scan(tree.getTypeArguments(), unused);
                    scan(tree.getArguments(), unused);
                    return null;
                }
                return super.visitMethodInvocation(tree, unused);
            }

            @Override public Void visitAssignment(AssignmentTree tree, Void unused) {
                if (isDirectFieldLhs(tree.getVariable())) {
                    return scan(tree.getExpression(), unused);
                }
                return super.visitAssignment(tree, unused);
            }

            @Override public Void visitCompoundAssignment(CompoundAssignmentTree tree, Void unused) {
                if (isDirectFieldLhs(tree.getVariable())) {
                    return scan(tree.getExpression(), unused);
                }
                return super.visitCompoundAssignment(tree, unused);
            }

            @Override public Void visitUnary(UnaryTree tree, Void unused) {
                var k = tree.getKind();
                if ((k == Tree.Kind.PREFIX_INCREMENT || k == Tree.Kind.PREFIX_DECREMENT
                        || k == Tree.Kind.POSTFIX_INCREMENT || k == Tree.Kind.POSTFIX_DECREMENT)
                        && isDirectFieldLhs(tree.getExpression())) {
                    return null;
                }
                return super.visitUnary(tree, unused);
            }

            @Override public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                if (isExcluded(tree)) return null;
                if (tree.getIdentifier().contentEquals("getObject")) {
                    ExpressionTree expr = tree.getExpression();
                    if ((expr instanceof IdentifierTree id && id.getName().contentEquals(fieldName) && !isShadowed())
                            || isOwnerThisField(expr)) {
                        return null;
                    }
                }
                if (isOwnerThisField(tree)) {
                    range(parsed, tree, text.length()).ifPresent(r ->
                            patches.add(new TextPatch(r.start(), r.end(), text.substring(r.start(), r.end()) + ".getObject()")));
                    return null;
                }
                return super.visitMemberSelect(tree, unused);
            }

            @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
                if (!isExcluded(tree) && tree.getName().contentEquals(fieldName) && !isShadowed()) {
                    range(parsed, tree, text.length()).ifPresent(r ->
                            patches.add(new TextPatch(r.start(), r.end(), fieldName + ".getObject()")));
                }
                return null;
            }
        }.scan(owner, null);
    }

    private static void collectReplaceNewWithConstructorInjection(ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
                                                                  String text, List<Range> targets, Set<String> out) {
        if (hasLombokConstructor(owner)) return;
        var constructors = concreteConstructors(owner);
        if (constructors.size() > 1) return;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        for (var member : owner.getMembers()) {
            if (!(member instanceof VariableTree field)
                    || field.getModifiers().getFlags().contains(Modifier.STATIC)
                    || !field.getModifiers().getFlags().contains(Modifier.PRIVATE)
                    || !field.getModifiers().getAnnotations().isEmpty()
                    || !(field.getInitializer() instanceof NewClassTree nc)
                    || !nc.getArguments().isEmpty() || nc.getClassBody() != null) continue;
            var optFr = range(parsed, field, text.length());
            var optTr = range(parsed, field.getType(), text.length());
            if (optFr.isEmpty() || optTr.isEmpty()) continue;
            var fr = optFr.orElseThrow();
            if (text.charAt(fr.end() - 1) != ';' || !removableText(text, fr) || !citedOverlapping(fr, targets)) continue;
            if (hasOverlappingSiblingField(owner, field, fr, parsed, text.length())) continue;
            String typeText = text.substring(optTr.orElseThrow().start(), optTr.orElseThrow().end()).trim();
            if (typeText.equals("var")) continue;
            if (isExcludedInstantiationType(field.getType(), nc, unit)) continue;
            String fieldName = field.getName().toString();
            String newField = "private final " + typeText + " " + fieldName + ";";
            var patches = new ArrayList<TextPatch>();
            if (constructors.isEmpty()) {
                String indent = lineIndentAt(text, fr.start());
                String ctorBlock = nl + nl + indent + owner.getSimpleName() + "(" + typeText + " " + fieldName + ") {"
                        + nl + indent + "    this." + fieldName + " = " + fieldName + ";"
                        + nl + indent + "}";
                patches.add(new TextPatch(fr.start(), fr.end(), newField + ctorBlock));
            } else {
                var ctor = constructors.getFirst();
                if (!appendCtorInjections(ctor, parsed, text, nl, List.of(new InjectedMember(field, fr, typeText, fieldName, "")), patches)) continue;
                patches.add(new TextPatch(fr.start(), fr.end(), newField));
            }
            if (!hasOverlappingTextPatches(patches)) {
                out.add(applyPatches(text, patches));
            }
        }
    }

    private static boolean isExcludedInstantiationType(Tree fieldType, NewClassTree nc, CompilationUnitTree unit) {
        return isExcludedRawType(rawTypeName(fieldType), unit) || isExcludedRawType(rawTypeName(nc.getIdentifier()), unit);
    }

    private static String rawTypeName(Tree typeTree) {
        if (typeTree == null) return "";
        String s = typeTree.toString().replaceAll("\\s+", "");
        int lt = s.indexOf('<');
        if (lt >= 0) s = s.substring(0, lt);
        while (s.endsWith("[]")) s = s.substring(0, s.length() - 2);
        return s;
    }

    private static boolean isExcludedRawType(String rawName, CompilationUnitTree unit) {
        if (rawName.isEmpty()) return true;
        if (rawName.startsWith("java.") || rawName.startsWith("javax.")) return true;
        int dot = rawName.lastIndexOf('.');
        String simple = dot >= 0 ? rawName.substring(dot + 1) : rawName;
        if (simple.startsWith("Atomic") || EXCLUDED_NEW_TYPES.contains(simple)) return true;
        for (var imp : unit.getImports()) {
            if (imp.isStatic()) continue;
            String q = imp.getQualifiedIdentifier().toString();
            if (q.endsWith("." + simple) && (q.startsWith("java.") || q.startsWith("javax."))) return true;
        }
        return false;
    }

    private static boolean hasLombokConstructor(ClassTree owner) {
        return owner.getModifiers().getAnnotations().stream().anyMatch(ann -> {
            String n = ann.getAnnotationType().toString();
            return n.endsWith("RequiredArgsConstructor") || n.endsWith("AllArgsConstructor") || n.endsWith("NoArgsConstructor");
        });
    }

    private static List<MethodTree> concreteConstructors(ClassTree owner) {
        var constructors = new ArrayList<MethodTree>();
        for (var member : owner.getMembers()) {
            if (member instanceof MethodTree m && m.getReturnType() == null && m.getReceiverParameter() == null && m.getBody() != null) {
                constructors.add(m);
            }
        }
        return constructors;
    }

    private static Map<String, VariableTree> privateUnannotatedOrDiFields(ClassTree owner) {
        var fields = new LinkedHashMap<String, VariableTree>();
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree f && f.getModifiers().getFlags().contains(Modifier.PRIVATE)
                    && !f.getModifiers().getFlags().contains(Modifier.STATIC)
                    && f.getModifiers().getAnnotations().stream().allMatch(a -> DI_ANNOTATION_NAMES.contains(a.getAnnotationType().toString()))
                    && !SERIALIZATION_FIELDS.contains(f.getName().toString())) {
                fields.put(f.getName().toString(), f);
            }
        }
        return fields;
    }

    private static String extractQualifier(List<? extends AnnotationTree> annotations, JavaRepairSyntax.Parsed parsed, String text) {
        for (var ann : annotations) {
            if (ann.getAnnotationType().toString().endsWith("Qualifier")) {
                var qRange = range(parsed, ann, text.length());
                if (qRange.isPresent()) {
                    return text.substring(qRange.orElseThrow().start(), qRange.orElseThrow().end()) + " ";
                }
            }
        }
        return null;
    }

    private static boolean hasOverlappingSiblingField(ClassTree owner, VariableTree field, Range fr, JavaRepairSyntax.Parsed parsed, int len) {
        return owner.getMembers().stream().anyMatch(other -> other != field && other instanceof VariableTree
                && range(parsed, other, len).filter(or -> overlaps(fr, or)).isPresent());
    }

    private static boolean isDelegatingConstructor(MethodTree ctor) {
        if (ctor.getBody() == null || ctor.getBody().getStatements().isEmpty()) return false;
        StatementTree first = ctor.getBody().getStatements().getFirst();
        return first instanceof ExpressionStatementTree es
                && es.getExpression() instanceof MethodInvocationTree call
                && call.getMethodSelect() instanceof IdentifierTree id
                && id.getName().contentEquals("this");
    }

    private static boolean assignsFieldInConstructor(MethodTree ctor, String fieldName) {
        if (ctor.getBody() == null) return false;
        boolean[] assigned = {false};
        var paramNames = new HashSet<String>();
        for (var p : ctor.getParameters()) paramNames.add(p.getName().toString());
        new TreeScanner<Void, Void>() {
            private final Deque<Set<String>> scopes = new ArrayDeque<>(List.of(paramNames));
            private boolean isShadowed() {
                for (var s : scopes) if (s.contains(fieldName)) return true;
                return false;
            }
            @Override public Void visitClass(ClassTree tree, Void v) { return null; }
            @Override public Void visitLambdaExpression(LambdaExpressionTree tree, Void v) { return null; }
            @Override public Void visitBlock(BlockTree tree, Void v) {
                scopes.push(new HashSet<>());
                try { return super.visitBlock(tree, v); }
                finally { scopes.pop(); }
            }
            @Override public Void visitVariable(VariableTree tree, Void v) {
                scan(tree.getInitializer(), v);
                if (!scopes.isEmpty()) scopes.peek().add(tree.getName().toString());
                return null;
            }
            @Override public Void visitAssignment(AssignmentTree tree, Void v) {
                if (tree.getVariable() instanceof MemberSelectTree ms
                        && ms.getExpression() instanceof IdentifierTree recv && recv.getName().contentEquals("this")
                        && ms.getIdentifier().contentEquals(fieldName)) {
                    assigned[0] = true;
                } else if (tree.getVariable() instanceof IdentifierTree id
                        && id.getName().contentEquals(fieldName) && !isShadowed()) {
                    assigned[0] = true;
                }
                return super.visitAssignment(tree, v);
            }
        }.scan(ctor.getBody(), null);
        return assigned[0];
    }

    private static Optional<Range> findCtorParamParens(MethodTree ctor, JavaRepairSyntax.Parsed parsed, String text,
                                                       int ctorStart, int bodyStart) {
        int searchStart = ctorStart;
        var modRange = range(parsed, ctor.getModifiers(), text.length());
        if (modRange.isPresent() && modRange.orElseThrow().end() > searchStart) {
            searchStart = modRange.orElseThrow().end();
        }
        for (var ann : ctor.getModifiers().getAnnotations()) {
            var ar = range(parsed, ann, text.length());
            if (ar.isPresent() && ar.orElseThrow().end() > searchStart) {
                searchStart = ar.orElseThrow().end();
            }
        }
        for (var tp : ctor.getTypeParameters()) {
            var tpr = range(parsed, tp, text.length());
            if (tpr.isPresent() && tpr.orElseThrow().end() > searchStart) {
                searchStart = tpr.orElseThrow().end();
            }
        }
        String clean = stripCommentsAndLiterals(text);
        int openParen = -1;
        int limit = Math.min(bodyStart, clean.length());
        for (int i = searchStart; i < limit; i++) {
            if (clean.charAt(i) == '(') {
                openParen = i;
                break;
            }
        }
        if (openParen < 0) return Optional.empty();
        int depth = 0;
        for (int i = openParen; i < limit; i++) {
            char c = clean.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return Optional.of(new Range(openParen, i));
            }
        }
        return Optional.empty();
    }

    private static boolean appendCtorInjections(MethodTree ctor, JavaRepairSyntax.Parsed parsed, String text, String nl,
                                                List<InjectedMember> members, List<TextPatch> patches) {
        if (isDelegatingConstructor(ctor)) return false;
        var ctorRange = range(parsed, ctor, text.length());
        var bodyRange = range(parsed, ctor.getBody(), text.length());
        if (ctorRange.isEmpty() || bodyRange.isEmpty()) return false;
        for (var m : members) {
            if (ctor.getParameters().stream().anyMatch(p -> p.getName().contentEquals(m.fieldName()))) return false;
            if (assignsFieldInConstructor(ctor, m.fieldName())) return false;
        }
        String joinedParams = members.stream()
                .map(m -> m.qualifier() + m.typeText() + " " + m.fieldName())
                .collect(java.util.stream.Collectors.joining(", "));
        if (ctor.getParameters().isEmpty()) {
            var parens = findCtorParamParens(ctor, parsed, text, ctorRange.orElseThrow().start(), bodyRange.orElseThrow().start());
            if (parens.isEmpty()) return false;
            patches.add(new TextPatch(parens.orElseThrow().start() + 1, parens.orElseThrow().end(), joinedParams));
        } else {
            var lastParam = ctor.getParameters().getLast();
            var lpRange = range(parsed, lastParam, text.length());
            if (lpRange.isEmpty()) return false;
            patches.add(new TextPatch(lpRange.orElseThrow().end(), lpRange.orElseThrow().end(), ", " + joinedParams));
        }
        int closeBrace = bodyRange.orElseThrow().end() - 1;
        if (closeBrace <= bodyRange.orElseThrow().start() || text.charAt(closeBrace) != '}') return false;
        String ctorIndent = lineIndentAt(text, ctorRange.orElseThrow().start());
        var stmts = new StringBuilder();
        for (var m : members) {
            stmts.append(ctorIndent).append("    this.").append(m.fieldName()).append(" = ").append(m.fieldName()).append(";").append(nl);
        }
        int insertPos = closeBrace;
        while (insertPos > bodyRange.orElseThrow().start() + 1 && (text.charAt(insertPos - 1) == ' ' || text.charAt(insertPos - 1) == '\t')) {
            insertPos--;
        }
        if (text.charAt(insertPos - 1) == '\n' || text.charAt(insertPos - 1) == '\r') {
            patches.add(new TextPatch(insertPos, closeBrace, stmts + ctorIndent));
        } else {
            patches.add(new TextPatch(insertPos, closeBrace, nl + stmts + ctorIndent));
        }
        return true;
    }

    private static boolean hasOverlappingTextPatches(List<TextPatch> patches) {
        var sorted = new ArrayList<>(patches);
        sorted.sort(Comparator.comparingInt(TextPatch::start).thenComparingInt(TextPatch::end));
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).start() < sorted.get(i - 1).end()) return true;
        }
        return false;
    }

    private static boolean addImportPatch(CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed, String text,
                                          String fqn, String nl, List<TextPatch> patches) {
        String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
        for (var imp : unit.getImports()) {
            if (imp.isStatic()) continue;
            String q = imp.getQualifiedIdentifier().toString();
            if (q.equals(fqn)) return true;
            if (!q.endsWith(".*") && q.endsWith("." + simple)) return false;
        }
        for (var decl : unit.getTypeDecls()) {
            if (decl instanceof ClassTree cls && cls.getSimpleName().contentEquals(simple)) return false;
        }
        int pos = 0;
        if (!unit.getImports().isEmpty()) {
            var last = range(parsed, unit.getImports().getLast(), text.length());
            if (last.isPresent()) {
                pos = last.orElseThrow().end();
                patches.add(new TextPatch(pos, pos, nl + "import " + fqn + ";"));
                return true;
            }
        }
        if (unit.getPackage() != null) {
            var pkg = range(parsed, unit.getPackage(), text.length());
            if (pkg.isPresent()) {
                pos = pkg.orElseThrow().end();
                patches.add(new TextPatch(pos, pos, nl + nl + "import " + fqn + ";"));
                return true;
            }
        }
        patches.add(new TextPatch(0, 0, "import " + fqn + ";" + nl));
        return true;
    }

    private static String lineIndentAt(String text, int offset) {
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') start--;
        int end = start;
        while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
        return text.substring(start, end);
    }

    private static String pruneUnusedDiImports(String source) {
        String updated = source;
        for (String lineImport : List.of(
                "org.springframework.beans.factory.annotation.Autowired",
                "jakarta.inject.Inject",
                "javax.inject.Inject")) {
            String simple = lineImport.substring(lineImport.lastIndexOf('.') + 1);
            String stmt = "import " + lineImport + ";";
            String stripped = stripCommentsAndLiterals(updated);
            int idx = stripped.indexOf(stmt);
            if (idx < 0) continue;
            String without = stripped.substring(0, idx) + " ".repeat(stmt.length()) + stripped.substring(idx + stmt.length());
            if (!mentionsStripped(without, simple)) {
                int lineStart = idx;
                while (lineStart > 0 && (updated.charAt(lineStart - 1) == ' ' || updated.charAt(lineStart - 1) == '\t')) lineStart--;
                int lineEnd = idx + stmt.length();
                if (lineEnd < updated.length() && updated.charAt(lineEnd) == '\r') lineEnd++;
                if (lineEnd < updated.length() && updated.charAt(lineEnd) == '\n') lineEnd++;
                updated = updated.substring(0, lineStart) + updated.substring(lineEnd);
            }
        }
        return updated;
    }

    private record AssignmentMatch(String fieldName) {}
    private static AssignmentMatch assignedField(StatementTree stmt,String paramName) {
        if (!(stmt instanceof ExpressionStatementTree exprStmt)) return null;
        if (!(exprStmt.getExpression() instanceof AssignmentTree assign) || assign.getKind()!=Tree.Kind.ASSIGNMENT) return null;
        String fieldName=null;
        if (assign.getVariable() instanceof IdentifierTree id) fieldName=id.getName().toString();
        else if (assign.getVariable() instanceof MemberSelectTree sel
                && sel.getExpression() instanceof IdentifierTree recv && recv.getName().contentEquals("this"))
            fieldName=sel.getIdentifier().toString();
        if (fieldName==null) return null;
        ExpressionTree rhs=assign.getExpression();
        if (rhs instanceof IdentifierTree id && id.getName().contentEquals(paramName)) return new AssignmentMatch(fieldName);
        if (rhs instanceof MethodInvocationTree call && call.getArguments().size()==1
                && call.getArguments().getFirst() instanceof IdentifierTree arg && arg.getName().contentEquals(paramName)
                && call.getMethodSelect() instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals("requireNonNull")
                && ms.getExpression().toString().endsWith("Objects"))
            return new AssignmentMatch(fieldName);
        return null;
    }

    private static String normalizedType(Tree type) { return type.toString().replaceAll("\\s+",""); }

    private static String removeAndPruneImports(CompilationUnitTree unit,JavaRepairSyntax.Parsed parsed,String text,List<Range> initial) {
        List<Range> expanded=new ArrayList<>();
        for (var r : initial) expanded.add(expandLineIfStandalone(text,r));
        expanded=mergeRanges(expanded);
        String afterPrimary=outsideAll(text,expanded);
        var importRemovals=new ArrayList<Range>();
        for (var item : unit.getImports()) {
            if (item.isStatic()) continue;
            var r=range(parsed,item,text.length());
            if (r.isEmpty() || !(item.getQualifiedIdentifier() instanceof MemberSelectTree select) || select.getIdentifier().contentEquals("*")) continue;
            var ir=r.orElseThrow();
            if (!removableText(text,ir) || expanded.stream().anyMatch(e -> overlaps(e,ir))) continue;
            String simple=select.getIdentifier().toString();
            String withoutThisImport=afterPrimary.replace(text.substring(ir.start(),ir.end()),"");
            if (!mentions(withoutThisImport,simple)) importRemovals.add(expandLineIfStandalone(text,ir));
        }
        if (importRemovals.isEmpty()) return afterPrimary;
        var all=new ArrayList<>(expanded);
        all.addAll(importRemovals);
        return outsideAll(text,mergeRanges(all));
    }

    private static Range expandLineIfStandalone(String text,Range range) {
        int lineStart=range.start();
        while (lineStart>0 && (text.charAt(lineStart-1)==' ' || text.charAt(lineStart-1)=='\t')) lineStart--;
        if (lineStart>0 && text.charAt(lineStart-1)!='\n' && text.charAt(lineStart-1)!='\r') return range;
        int lineEnd=range.end();
        while (lineEnd<text.length() && (text.charAt(lineEnd)==' ' || text.charAt(lineEnd)=='\t')) lineEnd++;
        if (lineEnd<text.length() && text.charAt(lineEnd)=='\r') lineEnd++;
        if (lineEnd<text.length() && text.charAt(lineEnd)=='\n') lineEnd++;
        else if (lineEnd<text.length()) return range;
        return new Range(lineStart,lineEnd);
    }

    private static List<Range> mergeRanges(List<Range> ranges) {
        var sorted=new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::start).thenComparingInt(Range::end));
        var merged=new ArrayList<Range>();
        for (var r : sorted) {
            if (!merged.isEmpty() && r.start()<=merged.getLast().end()) {
                var last=merged.removeLast();
                merged.add(new Range(last.start(),Math.max(last.end(),r.end())));
            } else merged.add(r);
        }
        return merged;
    }

    private static boolean overlapsAny(List<Range> ranges) {
        var sorted=new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::start));
        for (int i=1;i<sorted.size();i++) if (sorted.get(i).start()<sorted.get(i-1).end()) return true;
        return false;
    }

    private static String outsideAll(String text,List<Range> ranges) {
        var sorted=new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::start));
        var out=new StringBuilder();
        int cursor=0;
        for (var r : sorted) {
            out.append(text,cursor,r.start());
            cursor=r.end();
        }
        return out.append(text,cursor,text.length()).toString();
    }

    private static boolean mentionsInTypes(CompilationUnitTree unit,JavaRepairSyntax.Parsed parsed,String text,List<Range> removals,String name) {
        String withoutRemovals=outsideAll(text,removals);
        int typeStart=text.length();
        for (var decl : unit.getTypeDecls()) {
            long pos=parsed.positions().getStartPosition(unit,decl);
            if (pos>=0 && pos<typeStart) typeStart=(int)pos;
        }
        int removedBefore=0;
        for (var r : removals) {
            if (r.end()<=typeStart) removedBefore+=r.end()-r.start();
            else if (r.start()<typeStart) removedBefore+=typeStart-r.start();
        }
        int adjusted=Math.max(0,Math.min(typeStart-removedBefore,withoutRemovals.length()));
        return mentions(withoutRemovals.substring(adjusted),name);
    }

    private static boolean referencesInTypes(CompilationUnitTree unit,JavaRepairSyntax.Parsed parsed,List<Range> excluded,String name) {
        for (var decl : unit.getTypeDecls()) {
            boolean found=Boolean.TRUE.equals(new TreeScanner<Boolean,Void>() {
                @Override public Boolean reduce(Boolean a,Boolean b) { return Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b); }
                private boolean excludedNode(Tree t) {
                    return range(parsed,t,Integer.MAX_VALUE).filter(r -> excluded.stream().anyMatch(e -> e.start()<=r.start() && r.end()<=e.end())).isPresent();
                }
                @Override public Boolean scan(Tree t,Void v) {
                    if (t==null || excludedNode(t)) return false;
                    return super.scan(t,v);
                }
                @Override public Boolean visitIdentifier(IdentifierTree tree,Void unused) { return tree.getName().contentEquals(name); }
                @Override public Boolean visitMemberSelect(MemberSelectTree tree,Void unused) {
                    return tree.getIdentifier().contentEquals(name) || Boolean.TRUE.equals(super.visitMemberSelect(tree,unused));
                }
            }.scan(decl,null));
            if (found) return true;
        }
        return false;
    }

    private static boolean references(CompilationUnitTree unit,String name) {
        return Boolean.TRUE.equals(new TreeScanner<Boolean,Void>() {
            @Override public Boolean reduce(Boolean a,Boolean b) { return Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b); }
            @Override public Boolean visitIdentifier(IdentifierTree tree,Void unused) { return tree.getName().contentEquals(name); }
            @Override public Boolean visitMemberSelect(MemberSelectTree tree,Void unused) {
                return tree.getIdentifier().contentEquals(name) || Boolean.TRUE.equals(super.visitMemberSelect(tree,unused));
            }
        }.scan(unit,null));
    }
    private static boolean mentions(String source,String identifier) {
        return mentionsStripped(stripCommentsAndLiterals(source), identifier);
    }
    private static boolean mentionsStripped(String strippedSource,String identifier) {
        return Pattern.compile("(?<!\\p{javaJavaIdentifierPart})"+Pattern.quote(identifier)+"(?!\\p{javaJavaIdentifierPart})")
                .matcher(strippedSource).find();
    }
    /** Length-preserving Java lexer that replaces comment and string/char literal contents with spaces. */
    static String stripCommentsAndLiterals(String source) {
        int n = source.length();
        var out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                out.append("  ");
                i += 2;
                while (i < n && source.charAt(i) != '\n' && source.charAt(i) != '\r') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char ch = source.charAt(i);
                    if (ch == '*' && i + 1 < n && source.charAt(i + 1) == '/') {
                        out.append("  ");
                        i += 2;
                        break;
                    }
                    out.append((ch == '\n' || ch == '\r') ? ch : ' ');
                    i++;
                }
            } else if (c == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                out.append("   ");
                i += 3;
                while (i < n) {
                    char ch = source.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        out.append(' ');
                        char esc = source.charAt(i + 1);
                        out.append((esc == '\n' || esc == '\r') ? esc : ' ');
                        i += 2;
                        continue;
                    }
                    if (ch == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                        out.append("   ");
                        i += 3;
                        break;
                    }
                    out.append((ch == '\n' || ch == '\r') ? ch : ' ');
                    i++;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(' ');
                i++;
                while (i < n) {
                    char ch = source.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        out.append(' ');
                        char esc = source.charAt(i + 1);
                        out.append((esc == '\n' || esc == '\r') ? esc : ' ');
                        i += 2;
                        continue;
                    }
                    if (ch == quote) {
                        out.append(' ');
                        i++;
                        break;
                    }
                    if (ch == '\n' || ch == '\r') {
                        out.append(ch);
                        i++;
                        break;
                    }
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
    private static boolean removableText(String source,Range range) {
        String text=source.substring(range.start(),range.end());
        return !text.contains("//") && !text.contains("/*");
    }
    static String outside(String text,Range removed) { return text.substring(0,removed.start())+text.substring(removed.end()); }
    private static boolean cited(Range edit,List<Range> targets) {
        // A broad class declaration citation does not authorize editing every nested member.
        return targets.stream().anyMatch(target -> edit.start()<=target.start() && target.end()<=edit.end());
    }
    private static boolean citedOverlapping(Range edit,List<Range> targets) {
        return targets.stream().anyMatch(target -> overlaps(edit,target));
    }
    static boolean overlaps(Range a,Range b) { return a.start()<b.end() && b.start()<a.end(); }
    private static Optional<Range> range(JavaRepairSyntax.Parsed parsed,Tree tree,int length) {
        long start=parsed.positions().getStartPosition(parsed.tree(),tree), end=parsed.positions().getEndPosition(parsed.tree(),tree);
        return start<0 || end<=start || end>length ? Optional.empty() : Optional.of(new Range((int)start,(int)end));
    }
    static List<Range> citationRanges(RepairSource.File file) {
        String text=file.text();
        var starts=new ArrayList<Integer>();
        var ends=new ArrayList<Integer>();
        starts.add(0);
        for (int i=0;i<text.length();i++) {
            if (text.charAt(i)=='\r' || text.charAt(i)=='\n') {
                ends.add(i);
                if (text.charAt(i)=='\r' && i+1<text.length() && text.charAt(i+1)=='\n') i++;
                starts.add(i+1);
            }
        }
        ends.add(text.length());
        var result=new ArrayList<Range>();
        for (var citation:file.citations()) {
            var span=citation.span();
            if (span.endLine()>starts.size()) continue;
            long start=(long)starts.get(span.startLine()-1)+span.startColumn()-1;
            long end=(long)starts.get(span.endLine()-1)+span.endColumn()-1;
            if (start<=ends.get(span.startLine()-1) && end<=ends.get(span.endLine()-1) && end>start)
                result.add(new Range((int)start,(int)end));
        }
        return result;
    }

    // ─── Wave D2: Expanded Single-File & Multi-File Compound Dispatch Collectors ───

    private static final Set<String> PRIMITIVE_TYPES = Set.of(
            "boolean", "byte", "short", "char", "int", "long", "float", "double", "void");

    private static void collectSpringQualifierDisambiguation(
            ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
            String text, List<Range> targets, Set<String> out) {
        boolean hasQualifierImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("org.springframework.beans.factory.annotation.Qualifier")
                    || q.equals("org.springframework.beans.factory.annotation.*");
        });
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        for (var member : owner.getMembers()) {
            if (member instanceof VariableTree field && !field.getModifiers().getAnnotations().isEmpty()) {
                boolean isDi = field.getModifiers().getAnnotations().stream()
                        .anyMatch(ann -> DI_ANNOTATION_NAMES.contains(ann.getAnnotationType().toString()));
                boolean alreadyQualified = field.getModifiers().getAnnotations().stream()
                        .anyMatch(ann -> ann.getAnnotationType().toString().endsWith("Qualifier"));
                var fr = range(parsed, field, text.length());
                if (!isDi || alreadyQualified || fr.isEmpty() || !citedOverlapping(fr.orElseThrow(), targets)) continue;
                String beanName = field.getName().toString();
                String indent = lineIndentAt(text, fr.orElseThrow().start());
                var patches = new ArrayList<TextPatch>();
                if (!hasQualifierImport && !addImportPatch(unit, parsed, text,
                        "org.springframework.beans.factory.annotation.Qualifier", nl, patches)) continue;
                patches.add(new TextPatch(fr.orElseThrow().start(), fr.orElseThrow().start(),
                        "@Qualifier(\"" + beanName + "\")" + nl + indent));
                out.add(applyPatches(text, patches));
            } else if (member instanceof MethodTree ctor && ctor.getReturnType() == null && ctor.getReceiverParameter() == null) {
                for (var param : ctor.getParameters()) {
                    boolean alreadyQualified = param.getModifiers().getAnnotations().stream()
                            .anyMatch(ann -> ann.getAnnotationType().toString().endsWith("Qualifier"));
                    var pr = range(parsed, param, text.length());
                    if (alreadyQualified || pr.isEmpty() || !citedOverlapping(pr.orElseThrow(), targets)) continue;
                    String beanName = param.getName().toString();
                    var patches = new ArrayList<TextPatch>();
                    if (!hasQualifierImport && !addImportPatch(unit, parsed, text,
                            "org.springframework.beans.factory.annotation.Qualifier", nl, patches)) continue;
                    patches.add(new TextPatch(pr.orElseThrow().start(), pr.orElseThrow().start(),
                            "@Qualifier(\"" + beanName + "\") "));
                    out.add(applyPatches(text, patches));
                }
            }
        }
    }

    private static void collectJspecifyNullContractRepair(
            ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
            String text, List<Range> targets, Set<String> out) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        boolean hasNullableImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("org.jspecify.annotations.Nullable") || q.equals("org.jspecify.annotations.*");
        });
        boolean hasObjectsImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("java.util.Objects") || q.equals("java.util.*");
        });
        for (var member : owner.getMembers()) {
            if (!(member instanceof MethodTree method) || method.getReturnType() == null
                    || method.getBody() == null) continue;
            var mr = range(parsed, method, text.length());
            if (mr.isEmpty() || !citedOverlapping(mr.orElseThrow(), targets)) continue;
            String retType = normalizedType(method.getReturnType());
            boolean returnsNull = Boolean.TRUE.equals(new TreeScanner<Boolean, Void>() {
                @Override public Boolean reduce(Boolean a, Boolean b) { return Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b); }
                @Override public Boolean visitClass(ClassTree t, Void v) { return false; }
                @Override public Boolean visitLambdaExpression(LambdaExpressionTree t, Void v) { return false; }
                @Override public Boolean visitReturn(ReturnTree rt, Void v) {
                    return rt.getExpression() != null && rt.getExpression().getKind() == Tree.Kind.NULL_LITERAL;
                }
            }.scan(method.getBody(), null));
            boolean alreadyNullable = method.getModifiers().getAnnotations().stream()
                    .anyMatch(ann -> ann.getAnnotationType().toString().endsWith("Nullable"));
            if (returnsNull && !PRIMITIVE_TYPES.contains(retType) && !alreadyNullable) {
                var patches = new ArrayList<TextPatch>();
                if (!hasNullableImport && !addImportPatch(unit, parsed, text,
                        "org.jspecify.annotations.Nullable", nl, patches)) continue;
                String indent = lineIndentAt(text, mr.orElseThrow().start());
                patches.add(new TextPatch(mr.orElseThrow().start(), mr.orElseThrow().start(),
                        "@Nullable" + nl + indent));
                if (!hasOverlappingTextPatches(patches)) {
                    out.add(applyPatches(text, patches));
                }
                continue;
            }
            var bodyRange = range(parsed, method.getBody(), text.length());
            if (bodyRange.isEmpty()) continue;
            for (var param : method.getParameters()) {
                String pType = normalizedType(param.getType());
                if (PRIMITIVE_TYPES.contains(pType)) continue;
                boolean paramNullable = param.getModifiers().getAnnotations().stream()
                        .anyMatch(ann -> ann.getAnnotationType().toString().endsWith("Nullable"));
                if (paramNullable) continue;
                String paramName = param.getName().toString();
                String bodyStr = text.substring(bodyRange.orElseThrow().start(), bodyRange.orElseThrow().end());
                if (bodyStr.contains("requireNonNull(" + paramName)) continue;
                int openBrace = bodyStr.indexOf('{');
                if (openBrace < 0) continue;
                int insertAt = bodyRange.orElseThrow().start() + openBrace + 1;
                String indent = lineIndentAt(text, mr.orElseThrow().start()) + "    ";
                var patches = new ArrayList<TextPatch>();
                if (!hasObjectsImport && !addImportPatch(unit, parsed, text, "java.util.Objects", nl, patches)) continue;
                patches.add(new TextPatch(insertAt, insertAt,
                        nl + indent + "Objects.requireNonNull(" + paramName + ", \"" + paramName + " must not be null\");"));
                if (!hasOverlappingTextPatches(patches)) {
                    out.add(applyPatches(text, patches));
                    break;
                }
            }
        }
    }

    private static void collectFailCloseTimeoutResilience(
            ClassTree owner, CompilationUnitTree unit, JavaRepairSyntax.Parsed parsed,
            String text, List<Range> targets, Set<String> out) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        boolean hasTimeUnitImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("java.util.concurrent.TimeUnit") || q.equals("java.util.concurrent.*");
        });
        boolean hasDurationImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("java.time.Duration") || q.equals("java.time.*");
        });
        boolean hasFutureImport = unit.getImports().stream().anyMatch(imp -> {
            String q = imp.getQualifiedIdentifier().toString();
            return q.equals("java.util.concurrent.Future")
                    || q.equals("java.util.concurrent.CompletableFuture")
                    || q.equals("java.util.concurrent.ScheduledFuture")
                    || q.equals("java.util.concurrent.*");
        });
        for (var member : owner.getMembers()) {
            if (!(member instanceof MethodTree method) || method.getReturnType() == null
                    || method.getBody() == null) continue;
            var mr = range(parsed, method, text.length());
            if (mr.isEmpty() || !citedOverlapping(mr.orElseThrow(), targets)) continue;
            var foundPatch = new ArrayList<TextPatch>();
            String[] neededImport = new String[1];
            new TreeScanner<Void, Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void v) {
                    if (!foundPatch.isEmpty()) return null;
                    if (tree.getMethodSelect() instanceof MemberSelectTree ms && tree.getArguments().isEmpty()) {
                        String mName = ms.getIdentifier().toString();
                        var cr = range(parsed, tree, text.length());
                        if (cr.isPresent()) {
                            String callText = text.substring(cr.orElseThrow().start(), cr.orElseThrow().end());
                            if ("get".equals(mName) && callText.endsWith("()")) {
                                String receiverLower = ms.getExpression().toString().toLowerCase(Locale.ROOT);
                                boolean deniedReceiver = receiverLower.contains("optional") || receiverLower.contains("opt")
                                        || receiverLower.contains("threadlocal") || receiverLower.contains("atomic")
                                        || receiverLower.contains("supplier") || receiverLower.contains("ref")
                                        || receiverLower.contains("context") || receiverLower.contains("holder")
                                        || receiverLower.contains("map") || receiverLower.contains("list")
                                        || receiverLower.contains("set") || receiverLower.contains("cache")
                                        || receiverLower.contains("config") || receiverLower.contains("env")
                                        || receiverLower.contains("props") || receiverLower.contains("bean");
                                boolean futureReceiver = hasFutureImport
                                        || receiverLower.contains("future") || receiverLower.contains("async")
                                        || receiverLower.contains("submit") || receiverLower.contains("task")
                                        || receiverLower.contains("promise") || receiverLower.contains("call")
                                        || receiverLower.contains("exec") || receiverLower.contains("cf")
                                        || receiverLower.contains("worker") || receiverLower.contains("result");
                                if (!deniedReceiver && futureReceiver) {
                                    int openParen = cr.orElseThrow().end() - 2;
                                    foundPatch.add(new TextPatch(openParen, cr.orElseThrow().end(), "(3L, TimeUnit.SECONDS)"));
                                    neededImport[0] = "java.util.concurrent.TimeUnit";
                                    return null;
                                }
                            }
                            if ("block".equals(mName) && !callText.contains(".timeout(")) {
                                int dotBlock = callText.lastIndexOf(".block()");
                                if (dotBlock >= 0) {
                                    int pos = cr.orElseThrow().start() + dotBlock;
                                    foundPatch.add(new TextPatch(pos, cr.orElseThrow().end(),
                                            ".timeout(Duration.ofSeconds(3)).block()"));
                                    neededImport[0] = "java.time.Duration";
                                    return null;
                                }
                            }
                        }
                    }
                    return super.visitMethodInvocation(tree, v);
                }
            }.scan(method.getBody(), null);
            if (!foundPatch.isEmpty() && neededImport[0] != null) {
                var patches = new ArrayList<TextPatch>();
                boolean already = "java.util.concurrent.TimeUnit".equals(neededImport[0]) ? hasTimeUnitImport : hasDurationImport;
                if (!already && !addImportPatch(unit, parsed, text, neededImport[0], nl, patches)) continue;
                patches.addAll(foundPatch);
                if (!hasOverlappingTextPatches(patches)) {
                    out.add(applyPatches(text, patches));
                }
            }
        }
    }

    private static void collectCompoundSingleFileCandidate(
            Recipe recipe, ClassTree owner, JavaRepairSyntax.Parsed parsed,
            RepairSource.File source, Set<String> out) {
        String text = source.text();
        var targets = citationRanges(source);
        for (var member : owner.getMembers()) {
            if (!(member instanceof MethodTree method) || method.getReturnType() == null
                    || method.getBody() == null) continue;
            var mr = range(parsed, method, text.length());
            if (mr.isEmpty() || !citedOverlapping(mr.orElseThrow(), targets)) continue;
            String mName = method.getName().toString();
            if (recipe == Recipe.INLINE_METHOD && method.getModifiers().getFlags().contains(Modifier.PRIVATE)) {
                var res = OpenRewriteCompoundRecipes.apply(
                        new OpenRewriteCompoundRecipes.CompoundRequest(
                                Recipe.INLINE_METHOD, source.path(), mName, 0, 0, "", "", "", "", Set.of(), Set.of()),
                        Map.of(source.path(), text));
                if (res.applied() && !res.changes().isEmpty()) {
                    out.add(res.changes().getFirst().afterText());
                }
            } else if (recipe == Recipe.INTRODUCE_PARAMETER_OBJECT && method.getParameters().size() >= 4) {
                var res = OpenRewriteCompoundRecipes.apply(
                        new OpenRewriteCompoundRecipes.CompoundRequest(
                                Recipe.INTRODUCE_PARAMETER_OBJECT, source.path(), mName, 0, 0, "", "", "", "", Set.of(), Set.of()),
                        Map.of(source.path(), text));
                if (res.applied() && !res.changes().isEmpty()) {
                    out.add(res.changes().getFirst().afterText());
                }
            } else if (recipe == Recipe.EXTRACT_METHOD_SAFE && method.getBody().getStatements().size() >= 2) {
                var stmts = method.getBody().getStatements();
                int sLine = -1;
                int eLine = -1;
                for (var st : stmts) {
                    var sr = range(parsed, st, text.length());
                    if (sr.isPresent() && citedOverlapping(sr.orElseThrow(), targets)) {
                        int stBeginLine = lineNumberAt(text, sr.orElseThrow().start());
                        int stEndLine = lineNumberAt(text, sr.orElseThrow().end() - 1);
                        sLine = sLine < 0 ? stBeginLine : Math.min(sLine, stBeginLine);
                        eLine = Math.max(eLine, stEndLine);
                    }
                }
                if (sLine < 0) {
                    var sr0 = range(parsed, stmts.get(0), text.length());
                    var srLast = range(parsed, stmts.get(Math.min(1, stmts.size() - 1)), text.length());
                    if (sr0.isPresent() && srLast.isPresent()) {
                        sLine = lineNumberAt(text, sr0.orElseThrow().start());
                        eLine = lineNumberAt(text, srLast.orElseThrow().end() - 1);
                    }
                }
                if (sLine > 0 && eLine >= sLine) {
                    var res = OpenRewriteCompoundRecipes.apply(
                            new OpenRewriteCompoundRecipes.CompoundRequest(
                                    Recipe.EXTRACT_METHOD_SAFE, source.path(), mName, sLine, eLine,
                                    "", "", mName + "Extracted", "", Set.of(), Set.of()),
                            Map.of(source.path(), text));
                    if (res.applied() && !res.changes().isEmpty()) {
                        out.add(res.changes().getFirst().afterText());
                    }
                }
            }
        }
    }

    private static List<MultiFileCandidate> collectBreakPackageSccCycle(
            RepairSource.File callerFile,
            JavaRepairSyntax.Parsed callerParsed,
            Map<String, RepairSource.File> contextFiles,
            JavaRepairSyntax.ContextProfile profile) {
        String callerText = callerFile.text();
        var callerUnit = callerParsed.tree();
        var targets = citationRanges(callerFile);

        record TargetInfo(RepairSource.File file, ClassTree tree, String simple) {}
        var targetBySimple = new LinkedHashMap<String, TargetInfo>();
        var filesMap = new TreeMap<String, String>();
        filesMap.put(callerFile.path(), callerText);
        for (var entry : contextFiles.entrySet()) {
            var f = entry.getValue();
            if (!f.path().endsWith(".java")) continue;
            filesMap.put(f.path(), f.text());
            if (f.path().equals(callerFile.path())) continue;
            var p = JavaRepairSyntax.parse(f.text(), profile.forFile(f));
            if (p.tree() == null) continue;
            for (var decl : p.tree().getTypeDecls()) {
                if (decl instanceof ClassTree cls && cls.getKind() == Tree.Kind.CLASS
                        && cls.getModifiers().getFlags().contains(Modifier.PUBLIC)
                        && !cls.getModifiers().getFlags().contains(Modifier.FINAL)) {
                    String simple = cls.getSimpleName().toString();
                    targetBySimple.putIfAbsent(simple, new TargetInfo(f, cls, simple));
                }
            }
        }
        if (targetBySimple.isEmpty()) return List.of();

        var results = new ArrayList<MultiFileCandidate>();
        var seenTypes = new HashSet<String>();
        for (var decl : callerUnit.getTypeDecls()) {
            if (!(decl instanceof ClassTree owner) || owner.getKind() != Tree.Kind.CLASS) continue;
            for (var member : owner.getMembers()) {
                String candidateTypeName = null;
                if (member instanceof VariableTree field) {
                    var fr = range(callerParsed, field, callerText.length());
                    if (fr.isPresent() && (targets.isEmpty() || citedOverlapping(fr.orElseThrow(), targets))) {
                        candidateTypeName = simpleTypeName(field.getType());
                    }
                } else if (member instanceof MethodTree ctor && ctor.getReturnType() == null) {
                    for (var param : ctor.getParameters()) {
                        var pr = range(callerParsed, param, callerText.length());
                        if (pr.isPresent() && (targets.isEmpty() || citedOverlapping(pr.orElseThrow(), targets))) {
                            candidateTypeName = simpleTypeName(param.getType());
                            break;
                        }
                    }
                }
                if (candidateTypeName == null || !seenTypes.add(candidateTypeName)) continue;
                var info = targetBySimple.get(candidateTypeName);
                if (info == null) continue;
                String portName = info.simple() + "Port";
                if (mentions(callerText, portName) || mentions(info.file().text(), portName)) continue;
                int lastSlash = callerFile.path().lastIndexOf('/');
                String portPath = (lastSlash >= 0 ? callerFile.path().substring(0, lastSlash + 1) : "") + portName + ".java";
                if (contextFiles.containsKey(portPath)) continue;

                var outcome = OpenRewriteCompoundRecipes.apply(
                        new OpenRewriteCompoundRecipes.CompoundRequest(
                                Recipe.BREAK_PACKAGE_SCC_CYCLE,
                                callerFile.path(), "", 0, 0,
                                info.file().path(), portName, "", "", Set.of(), Set.of()),
                        filesMap);
                if (outcome.applied() && !outcome.changes().isEmpty()) {
                    results.add(new MultiFileCandidate(outcome.changes()));
                }
            }
        }
        return List.copyOf(results);
    }

    private static List<MultiFileCandidate> collectSpringFixSelfInvocationAopCandidates(
            RepairSource.File primarySource,
            JavaRepairSyntax.Parsed primaryParsed,
            Map<String, RepairSource.File> contextFiles) {
        String text = primarySource.text();
        var targets = citationRanges(primarySource);
        var filesMap = new TreeMap<String, String>();
        filesMap.put(primarySource.path(), text);
        contextFiles.forEach((k, v) -> { if (k.endsWith(".java")) filesMap.putIfAbsent(k, v.text()); });

        var results = new ArrayList<MultiFileCandidate>();
        for (var decl : primaryParsed.tree().getTypeDecls()) {
            if (!(decl instanceof ClassTree owner) || owner.getKind() != Tree.Kind.CLASS) continue;
            for (var member : owner.getMembers()) {
                if (!(member instanceof MethodTree m) || m.getReturnType() == null || m.getBody() == null) continue;
                boolean aopAnnotated = m.getModifiers().getAnnotations().stream().anyMatch(ann -> {
                    String n = ann.getAnnotationType().toString();
                    return n.endsWith("Transactional") || n.endsWith("Cacheable")
                            || n.endsWith("Async") || n.endsWith("Retryable");
                });
                if (!aopAnnotated) continue;
                var mr = range(primaryParsed, m, text.length());
                if (mr.isEmpty() || (!targets.isEmpty() && !citedOverlapping(mr.orElseThrow(), targets))) continue;
                var outcome = OpenRewriteCompoundRecipes.apply(
                        new OpenRewriteCompoundRecipes.CompoundRequest(
                                Recipe.SPRING_FIX_SELF_INVOCATION_AOP,
                                primarySource.path(), m.getName().toString(), 0, 0,
                                "", "", "", "", Set.of(), Set.of()),
                        filesMap);
                if (outcome.applied() && !outcome.changes().isEmpty()) {
                    results.add(new MultiFileCandidate(outcome.changes()));
                    break;
                }
            }
        }
        return List.copyOf(results);
    }

    private static List<MultiFileCandidate> collectCompoundMultiFileCandidates(
            Recipe recipe,
            RepairSource.File primarySource,
            JavaRepairSyntax.Parsed primaryParsed,
            Map<String, RepairSource.File> contextFiles) {
        String text = primarySource.text();
        var targets = citationRanges(primarySource);
        var filesMap = new TreeMap<String, String>();
        filesMap.put(primarySource.path(), text);
        var fileByClassSimple = new LinkedHashMap<String, String>();
        for (var e : contextFiles.entrySet()) {
            if (!e.getKey().endsWith(".java")) continue;
            filesMap.putIfAbsent(e.getKey(), e.getValue().text());
            if (!e.getKey().equals(primarySource.path())) {
                String fname = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
                int dot = fname.lastIndexOf('.');
                if (dot > 0) fileByClassSimple.putIfAbsent(fname.substring(0, dot), e.getKey());
            }
        }
        var results = new ArrayList<MultiFileCandidate>();
        for (var decl : primaryParsed.tree().getTypeDecls()) {
            if (!(decl instanceof ClassTree owner) || owner.getKind() != Tree.Kind.CLASS) continue;
            String collabPath = "";
            String collabField = "";
            for (var member : owner.getMembers()) {
                if (member instanceof VariableTree f) {
                    String sType = simpleTypeName(f.getType());
                    if (sType != null && fileByClassSimple.containsKey(sType)) {
                        collabPath = fileByClassSimple.get(sType);
                        collabField = f.getName().toString();
                        break;
                    }
                }
            }
            for (var member : owner.getMembers()) {
                if (!(member instanceof MethodTree m) || m.getReturnType() == null || m.getBody() == null) continue;
                var mr = range(primaryParsed, m, text.length());
                if (mr.isEmpty() || !citedOverlapping(mr.orElseThrow(), targets)) continue;
                String mName = m.getName().toString();
                if (recipe == Recipe.EXTRACT_CLASS_GOD_DECOMPOSE) {
                    if (owner.getMembers().stream().filter(mm -> mm instanceof MethodTree mt && mt.getReturnType() != null).count() < 2) {
                        continue;
                    }
                    var outcome = OpenRewriteCompoundRecipes.apply(
                            new OpenRewriteCompoundRecipes.CompoundRequest(
                                    Recipe.EXTRACT_CLASS_GOD_DECOMPOSE, primarySource.path(), "", 0, 0,
                                    "", owner.getSimpleName() + "Delegate", "", "", Set.of(), Set.of(mName)),
                            filesMap);
                    if (outcome.applied() && !outcome.changes().isEmpty()) {
                        results.add(new MultiFileCandidate(outcome.changes()));
                        break;
                    }
                } else if (!collabPath.isEmpty()) {
                    var bodyRange = range(primaryParsed, m.getBody(), text.length()).orElse(mr.orElseThrow());
                    int startLine = lineNumberAt(text, bodyRange.start());
                    int endLine = lineNumberAt(text, bodyRange.end());
                    if (startLine <= 0 || endLine < startLine) {
                        startLine = lineNumberAt(text, mr.orElseThrow().start());
                        endLine = lineNumberAt(text, mr.orElseThrow().end());
                    }
                    var outcome = OpenRewriteCompoundRecipes.apply(
                            new OpenRewriteCompoundRecipes.CompoundRequest(
                                    recipe, primarySource.path(), mName, startLine, endLine,
                                    collabPath, "", mName + "Extracted", collabField, Set.of(), Set.of()),
                            filesMap);
                    if (outcome.applied() && !outcome.changes().isEmpty()) {
                        results.add(new MultiFileCandidate(outcome.changes()));
                        break;
                    }
                }
            }
        }
        return List.copyOf(results);
    }

    private static int lineNumberAt(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }

    private JavaRepairRecipes() {}
}
