package com.evolution.analysis.spring.universal;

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
import com.evolution.analysis.spring.condition.ConditionEvidence;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Passive ({@code --build=off}, {@code I1}) Spring Framework 7 / Spring Boot 4
 * {@code org.springframework.beans.factory.BeanRegistrar} extractor for both Java source
 * and compiled {@code .class} bytecode.
 *
 * <p>Extracts {@code BeanRegistry.registerBean(...)} declarations, {@code BeanRegistry.Spec}
 * metadata ({@code primary}, {@code fallback}, {@code lazyInit}, {@code prototype},
 * {@code context.bean(T.class)} supplier dependencies), {@code registerAlias(...)},
 * {@code register(BeanRegistrar)}, and lowerable {@code Environment} guards
 * ({@code matchesProfiles}, {@code containsProperty}, {@code getProperty}). Unlowerable
 * imperative loops or arbitrary conditions emit typed
 * {@link #GAP_BEAN_REGISTRAR_DYNAMIC_CONDITION} gaps ({@code I3}).
 */
public final class SpringBeanRegistrarExtractor {

    public static final VersionedIdentifier PROVIDER =
            new VersionedIdentifier("spring.bean-registrar", "spring7-v1");
    public static final String BEAN_REGISTRAR_FQN = "org.springframework.beans.factory.BeanRegistrar";
    public static final String BEAN_REGISTRY_FQN = "org.springframework.beans.factory.BeanRegistry";
    public static final String BEAN_REGISTRAR_INTERNAL = "org/springframework/beans/factory/BeanRegistrar";
    public static final String BEAN_REGISTRY_INTERNAL = "org/springframework/beans/factory/BeanRegistry";
    public static final String ENVIRONMENT_INTERNAL = "org/springframework/core/env/Environment";
    public static final String GAP_BEAN_REGISTRAR_DYNAMIC_CONDITION = "BEAN_REGISTRAR_DYNAMIC_CONDITION";

    private static final Pattern PKG_PATTERN = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z0-9_.]+)\\s*;");
    private static final Pattern IMPORT_PATTERN = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([A-Za-z0-9_.*$]+)\\s*;");
    private static final Pattern CLASS_PATTERN = Pattern.compile(
            "(?:public|protected|private|abstract|final|static|\\s)*class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b[^{]*\\bimplements\\s+([^{]+)\\{");
    private static final Pattern REGISTER_METHOD_PATTERN = Pattern.compile(
            "void\\s+register\\s*\\(\\s*(?:org\\.springframework\\.beans\\.factory\\.)?BeanRegistry\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*,\\s*(?:org\\.springframework\\.core\\.env\\.)?Environment\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\)\\s*\\{");
    private static final Pattern CTX_BEAN_CLASS = Pattern.compile(
            "\\.bean\\s*\\(\\s*([A-Za-z0-9_.$]+)\\.class\\b");
    private static final Pattern DELEGATE_NEW_PATTERN = Pattern.compile(
            "new\\s+([A-Za-z0-9_.$]+)\\s*\\(");

    public record RegisteredBean(
            String registrarClassFqn,
            String beanName,
            String beanTypeFqn,
            boolean primary,
            boolean fallback,
            boolean lazy,
            String scope,
            List<String> supplierDependencies,
            List<BytecodeAutoConfigScanner.ConditionAnnotation> conditions,
            String sourceFile,
            int line,
            TrustTier trustTier) implements Comparable<RegisteredBean> {
        public RegisteredBean {
            registrarClassFqn = Objects.requireNonNull(registrarClassFqn, "registrarClassFqn").strip();
            beanName = Objects.requireNonNull(beanName, "beanName").strip();
            beanTypeFqn = Objects.requireNonNull(beanTypeFqn, "beanTypeFqn").strip();
            scope = SpringXmlBeanExtractor.normalizeScope(scope);
            supplierDependencies = supplierDependencies == null ? List.of()
                    : supplierDependencies.stream().filter(s -> s != null && !s.isBlank()).distinct().sorted().toList();
            conditions = conditions == null ? List.of() : List.copyOf(conditions);
            sourceFile = sourceFile == null ? "" : sourceFile.strip();
            line = Math.max(1, line);
            trustTier = trustTier == null ? TrustTier.SOURCE_SYNTAX : trustTier;
        }

        public BytecodeAutoConfigScanner.StarterBean toStarterBean(ConditionEvidence.Artifact artifact) {
            return new BytecodeAutoConfigScanner.StarterBean(
                    registrarClassFqn,
                    "register",
                    "()" + beanTypeFqn,
                    beanTypeFqn,
                    List.of(beanName),
                    supplierDependencies,
                    primary,
                    fallback,
                    lazy,
                    conditions,
                    Objects.requireNonNull(artifact, "artifact"),
                    scope,
                    List.of(),
                    supplierDependencies,
                    List.of(BEAN_REGISTRAR_FQN));
        }

        @Override
        public int compareTo(RegisteredBean o) {
            int cmp = registrarClassFqn.compareTo(o.registrarClassFqn);
            if (cmp != 0) return cmp;
            cmp = beanName.compareTo(o.beanName);
            if (cmp != 0) return cmp;
            cmp = beanTypeFqn.compareTo(o.beanTypeFqn);
            return cmp != 0 ? cmp : Integer.compare(line, o.line);
        }
    }

    public record BeanAlias(
            String registrarClassFqn,
            String beanName,
            String alias,
            int line) implements Comparable<BeanAlias> {
        public BeanAlias {
            registrarClassFqn = Objects.requireNonNull(registrarClassFqn, "registrarClassFqn").strip();
            beanName = Objects.requireNonNull(beanName, "beanName").strip();
            alias = Objects.requireNonNull(alias, "alias").strip();
            line = Math.max(1, line);
        }

        @Override
        public int compareTo(BeanAlias o) {
            int cmp = registrarClassFqn.compareTo(o.registrarClassFqn);
            if (cmp != 0) return cmp;
            cmp = beanName.compareTo(o.beanName);
            return cmp != 0 ? cmp : alias.compareTo(o.alias);
        }
    }

    public record ExtractionResult(
            ContentDigest identity,
            List<RegisteredBean> beans,
            List<BeanAlias> aliases,
            List<String> delegatedRegistrars,
            List<CapabilityGapRecord> gaps) {
        public ExtractionResult {
            Objects.requireNonNull(identity, "identity");
            beans = List.copyOf(beans == null ? List.of() : beans.stream().sorted().distinct().toList());
            aliases = List.copyOf(aliases == null ? List.of() : aliases.stream().sorted().distinct().toList());
            delegatedRegistrars = List.copyOf(delegatedRegistrars == null ? List.of()
                    : delegatedRegistrars.stream().filter(s -> s != null && !s.isBlank()).distinct().sorted().toList());
            gaps = List.copyOf(gaps == null ? List.of() : gaps.stream().distinct().sorted().toList());
        }

        public static ExtractionResult empty() {
            return new ExtractionResult(ContentDigest.sha256Utf8("bean-registrar:empty"),
                    List.of(), List.of(), List.of(), List.of());
        }
    }

    private SpringBeanRegistrarExtractor() {}

    /**
     * Passively extracts Spring 7 {@code BeanRegistrar} bean definitions from captured Java source.
     */
    public static ExtractionResult extractFromJavaSource(
            String sourcePath,
            String javaSource,
            SnapshotIdentity snapshot) {
        if (javaSource == null || javaSource.isBlank() || !javaSource.contains("BeanRegistrar")) {
            return ExtractionResult.empty();
        }
        String cleanPath = sourcePath == null ? "" : sourcePath.strip();
        String scrubbed = stripCommentsPreservingLines(javaSource);
        String pkg = "";
        Matcher pm = PKG_PATTERN.matcher(scrubbed);
        if (pm.find()) {
            pkg = pm.group(1).strip();
        }
        var importsBySimple = new HashMap<String, String>();
        Matcher im = IMPORT_PATTERN.matcher(scrubbed);
        while (im.find()) {
            String fqn = im.group(1).strip();
            if (!fqn.endsWith(".*")) {
                int dot = fqn.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < fqn.length()) {
                    importsBySimple.put(fqn.substring(dot + 1), fqn);
                }
            }
        }

        var beans = new ArrayList<RegisteredBean>();
        var aliases = new ArrayList<BeanAlias>();
        var delegated = new ArrayList<String>();
        var gaps = new ArrayList<CapabilityGapRecord>();
        EvidenceContext evCtx = snapshot != null
                ? EvidenceContext.forSnapshot(snapshot)
                : EvidenceContext.forSnapshot(SnapshotIdentity.from(
                        RepositoryIdentity.fromCanonicalCoordinate("urn:evo:bean-registrar"),
                        ContentDigest.sha256Utf8("bean-registrar")));

        Matcher cm = CLASS_PATTERN.matcher(scrubbed);
        while (cm.find()) {
            String simpleClass = cm.group(1).strip();
            String implClause = cm.group(2);
            if (!implementsBeanRegistrar(implClause)) {
                continue;
            }
            String registrarFqn = pkg.isEmpty() ? simpleClass : pkg + "." + simpleClass;
            int classBodyStart = cm.end();
            int classBodyEnd = findMatchingBrace(scrubbed, classBodyStart - 1);
            if (classBodyEnd < classBodyStart) {
                continue;
            }
            String classBody = scrubbed.substring(classBodyStart, classBodyEnd);
            Matcher rm = REGISTER_METHOD_PATTERN.matcher(classBody);
            while (rm.find()) {
                String regVar = rm.group(1).strip();
                String envVar = rm.group(2).strip();
                int methodOpenBrace = rm.end() - 1;
                int methodCloseBrace = findMatchingBrace(classBody, methodOpenBrace);
                if (methodCloseBrace <= methodOpenBrace) {
                    continue;
                }
                int absBodyStart = classBodyStart + methodOpenBrace + 1;
                String methodBody = classBody.substring(methodOpenBrace + 1, methodCloseBrace);
                parseBlock(
                        methodBody,
                        absBodyStart,
                        scrubbed,
                        registrarFqn,
                        pkg,
                        importsBySimple,
                        regVar,
                        envVar,
                        cleanPath,
                        List.of(),
                        false,
                        evCtx,
                        beans,
                        aliases,
                        delegated,
                        gaps);
            }
        }

        ContentDigest digest = ContentDigest.sha256Utf8(CanonicalJson.write(List.of(
                PROVIDER.toString(),
                cleanPath,
                beans.stream().map(b -> List.of(b.registrarClassFqn(), b.beanName(), b.beanTypeFqn(),
                        b.primary(), b.fallback(), b.lazy(), b.scope(), b.supplierDependencies(),
                        b.conditions().size(), b.line())).toList(),
                aliases,
                delegated,
                gaps.stream().map(CapabilityGapRecord::reasonCode).toList())));
        return new ExtractionResult(digest, beans, aliases, delegated, gaps);
    }

    /**
     * Passively extracts Spring 7 {@code BeanRegistrar} declarations from compiled {@code .class} bytes
     * using ASM {@link ClassReader} without classloading ({@code I1}).
     */
    public static ExtractionResult extractFromClassBytes(
            byte[] classBytes,
            String jarLogicalName,
            ContentDigest jarDigest) {
        if (classBytes == null || classBytes.length == 0) {
            return ExtractionResult.empty();
        }
        String jarLabel = (jarLogicalName == null || jarLogicalName.isBlank()) ? "<bytecode>" : jarLogicalName.strip();
        var reader = new ClassReader(classBytes);
        var state = new BytecodeRegistrarState();

        // Pass 1: Index synthetic lambda/helper methods so INVOKEDYNAMIC handles map cleanly to each registerBean call.
        var helperMap = new HashMap<String, HelperMethodSummary>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                state.internalName = name;
                state.classFqn = name.replace('/', '.');
                if (interfaces != null) {
                    for (String iface : interfaces) {
                        if (BEAN_REGISTRAR_INTERNAL.equals(iface)) {
                            state.implementsRegistrar = true;
                        }
                    }
                }
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!state.implementsRegistrar) {
                    return null;
                }
                boolean isHelper = (access & Opcodes.ACC_SYNTHETIC) != 0
                        || name.startsWith("lambda$")
                        || name.contains("$lambda");
                if (!isHelper) {
                    return null;
                }
                String key = name + descriptor;
                var summary = helperMap.computeIfAbsent(key, ignored -> new HelperMethodSummary());
                return new MethodVisitor(Opcodes.ASM9) {
                    final Deque<Object> constStack = new ArrayDeque<>();

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof Type t && t.getSort() == Type.OBJECT) {
                            constStack.push(t);
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String indyName, String indyDesc, Handle bsm, Object... bsmArgs) {
                        if (bsmArgs == null) return;
                        for (Object arg : bsmArgs) {
                            if (arg instanceof Handle h && state.internalName.equals(h.getOwner())) {
                                summary.childHelperKeys.add(h.getName() + h.getDesc());
                            }
                        }
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                        if ((BEAN_REGISTRY_INTERNAL + "$Spec").equals(owner)) {
                            switch (mName) {
                                case "primary" -> summary.primary = true;
                                case "fallback" -> summary.fallback = true;
                                case "lazyInit" -> summary.lazy = true;
                                case "prototype" -> summary.scope = "prototype";
                                default -> {}
                            }
                        } else if ((owner.contains("BeanRegistry$SupplierContext") || "bean".equals(mName))
                                && !constStack.isEmpty() && constStack.peek() instanceof Type depType) {
                            constStack.pop();
                            summary.deps.add(depType.getClassName());
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        if (!state.implementsRegistrar) {
            return ExtractionResult.empty();
        }

        // Pass 2: Walk register(...) tying each INVOKEDYNAMIC lambda handle strictly to its own registerBean call.
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                boolean isRegister = "register".equals(name)
                        && descriptor.contains(BEAN_REGISTRY_INTERNAL);
                if (!isRegister) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    final Deque<Object> constStack = new ArrayDeque<>();
                    final List<BytecodeAutoConfigScanner.ConditionAnnotation> observedConds = new ArrayList<>();
                    String lastNewType;

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.NEW && type != null) {
                            lastNewType = type.replace('/', '.');
                        }
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof String s) {
                            constStack.push(s);
                        } else if (value instanceof Type t && t.getSort() == Type.OBJECT) {
                            constStack.push(t);
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String indyName, String indyDesc, Handle bsm, Object... bsmArgs) {
                        if (bsmArgs == null) return;
                        for (Object arg : bsmArgs) {
                            if (arg instanceof Handle h && state.internalName.equals(h.getOwner())) {
                                applyHelperTransitively(h.getName() + h.getDesc(), helperMap, state);
                            }
                        }
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                        if (ENVIRONMENT_INTERNAL.equals(owner)) {
                            if ("matchesProfiles".equals(mName) && !constStack.isEmpty() && constStack.peek() instanceof String prof) {
                                constStack.pop();
                                observedConds.add(new BytecodeAutoConfigScanner.ConditionAnnotation(
                                        "org.springframework.context.annotation.Profile",
                                        Map.of("value", List.of(prof)), false));
                            } else if (("containsProperty".equals(mName) || "getProperty".equals(mName))
                                    && !constStack.isEmpty() && constStack.peek() instanceof String key) {
                                constStack.pop();
                                observedConds.add(new BytecodeAutoConfigScanner.ConditionAnnotation(
                                        "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                                        Map.of("name", List.of(key)), false));
                            }
                        } else if ((BEAN_REGISTRY_INTERNAL + "$Spec").equals(owner)) {
                            switch (mName) {
                                case "primary" -> state.pendingPrimary = true;
                                case "fallback" -> state.pendingFallback = true;
                                case "lazyInit" -> state.pendingLazy = true;
                                case "prototype" -> state.pendingScope = "prototype";
                                default -> {}
                            }
                        } else if (owner.contains("BeanRegistry$SupplierContext") && "bean".equals(mName)
                                && !constStack.isEmpty() && constStack.peek() instanceof Type depType) {
                            constStack.pop();
                            state.pendingSupplierDeps.add(depType.getClassName());
                        } else if (BEAN_REGISTRY_INTERNAL.equals(owner)) {
                            if ("registerBean".equals(mName)) {
                                Type beanType = null;
                                String explicitName = null;
                                var popped = new ArrayList<Object>();
                                while (!constStack.isEmpty() && popped.size() < 4) {
                                    Object top = constStack.pop();
                                    popped.add(top);
                                    if (beanType == null && top instanceof Type t) {
                                        beanType = t;
                                    } else if (explicitName == null && top instanceof String s) {
                                        explicitName = s;
                                    }
                                    if (beanType != null && (explicitName != null || !mDesc.contains("Ljava/lang/String;"))) {
                                        break;
                                    }
                                }
                                if (beanType != null) {
                                    String typeFqn = beanType.getClassName();
                                    String bName = explicitName != null && !explicitName.isBlank()
                                            ? explicitName
                                            : decapitalizeSimpleName(typeFqn);
                                    state.beans.add(new RegisteredBean(
                                            state.classFqn,
                                            bName,
                                            typeFqn,
                                            state.pendingPrimary,
                                            state.pendingFallback,
                                            state.pendingLazy,
                                            state.pendingScope != null ? state.pendingScope : "singleton",
                                            List.copyOf(state.pendingSupplierDeps),
                                            List.copyOf(observedConds),
                                            jarLabel,
                                            1,
                                            TrustTier.COMPILER));
                                }
                                state.resetPendingSpec();
                            } else if ("registerAlias".equals(mName) && constStack.size() >= 2) {
                                Object second = constStack.pop();
                                Object first = constStack.pop();
                                if (first instanceof String bn && second instanceof String al) {
                                    state.aliases.add(new BeanAlias(state.classFqn, bn, al, 1));
                                }
                            } else if ("register".equals(mName)) {
                                if (lastNewType != null && !BEAN_REGISTRAR_FQN.equals(lastNewType)) {
                                    state.delegated.add(lastNewType);
                                    lastNewType = null;
                                }
                                for (Type arg : Type.getArgumentTypes(mDesc)) {
                                    if (!BEAN_REGISTRAR_FQN.equals(arg.getClassName())) {
                                        state.delegated.add(arg.getClassName());
                                    }
                                }
                            }
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        ContentDigest digest = ContentDigest.sha256Utf8(CanonicalJson.write(List.of(
                PROVIDER.toString(),
                jarDigest != null ? jarDigest.value() : jarLabel,
                state.classFqn,
                state.beans.size(),
                state.aliases.size(),
                state.delegated)));
        return new ExtractionResult(digest, state.beans, state.aliases, state.delegated, List.of());
    }

    private static void applyHelperTransitively(
            String rootKey,
            Map<String, HelperMethodSummary> helperMap,
            BytecodeRegistrarState state) {
        var visited = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        queue.add(rootKey);
        while (!queue.isEmpty()) {
            String k = queue.poll();
            if (!visited.add(k)) continue;
            HelperMethodSummary summary = helperMap.get(k);
            if (summary == null) continue;
            if (summary.primary) state.pendingPrimary = true;
            if (summary.fallback) state.pendingFallback = true;
            if (summary.lazy) state.pendingLazy = true;
            if (summary.scope != null) state.pendingScope = summary.scope;
            state.pendingSupplierDeps.addAll(summary.deps);
            queue.addAll(summary.childHelperKeys);
        }
    }

    private static final class HelperMethodSummary {
        final Set<String> deps = new LinkedHashSet<>();
        final Set<String> childHelperKeys = new LinkedHashSet<>();
        boolean primary;
        boolean fallback;
        boolean lazy;
        String scope;
    }

    private static final class BytecodeRegistrarState {
        String internalName = "";
        String classFqn = "";
        boolean implementsRegistrar;
        final List<RegisteredBean> beans = new ArrayList<>();
        final List<BeanAlias> aliases = new ArrayList<>();
        final List<String> delegated = new ArrayList<>();
        boolean pendingPrimary;
        boolean pendingFallback;
        boolean pendingLazy;
        String pendingScope;
        final Set<String> pendingSupplierDeps = new LinkedHashSet<>();

        void resetPendingSpec() {
            pendingPrimary = false;
            pendingFallback = false;
            pendingLazy = false;
            pendingScope = null;
            pendingSupplierDeps.clear();
        }
    }

    // ─── Pure-Java Source Statement & Guard Walker (zero external parser deps) ───

    private static void parseBlock(
            String block,
            int blockAbsOffset,
            String fullSource,
            String registrarFqn,
            String pkg,
            Map<String, String> importsBySimple,
            String regVar,
            String envVar,
            String sourcePath,
            List<BytecodeAutoConfigScanner.ConditionAnnotation> activeConds,
            boolean hasOpaqueGuard,
            EvidenceContext evCtx,
            List<RegisteredBean> beans,
            List<BeanAlias> aliases,
            List<String> delegated,
            List<CapabilityGapRecord> gaps) {
        int i = 0;
        int n = block.length();
        while (i < n) {
            i = skipWs(block, i);
            if (i >= n) break;

            if (startsWithKeyword(block, i, "if")) {
                int parenOpen = skipWs(block, i + 2);
                if (parenOpen < n && block.charAt(parenOpen) == '(') {
                    int parenClose = findMatchingParen(block, parenOpen);
                    if (parenClose > parenOpen) {
                        String condExpr = block.substring(parenOpen + 1, parenClose).strip();
                        int bodyStart = skipWs(block, parenClose + 1);
                        String thenBody;
                        int thenAbsStart;
                        int nextPos;
                        if (bodyStart < n && block.charAt(bodyStart) == '{') {
                            int bodyClose = findMatchingBrace(block, bodyStart);
                            thenBody = bodyClose > bodyStart ? block.substring(bodyStart + 1, bodyClose) : "";
                            thenAbsStart = blockAbsOffset + bodyStart + 1;
                            nextPos = bodyClose > bodyStart ? bodyClose + 1 : bodyStart + 1;
                        } else {
                            int semi = findStatementEnd(block, bodyStart);
                            thenBody = block.substring(bodyStart, semi);
                            thenAbsStart = blockAbsOffset + bodyStart;
                            nextPos = Math.min(n, semi + 1);
                        }

                        var loweredThen = lowerEnvironmentCondition(condExpr, envVar, false);
                        var thenConds = new ArrayList<>(activeConds);
                        boolean thenOpaque = hasOpaqueGuard || loweredThen.isEmpty();
                        loweredThen.ifPresent(thenConds::add);
                        if (loweredThen.isEmpty()) {
                            int line = lineNumberAt(fullSource, blockAbsOffset + i);
                            gaps.add(dynamicConditionGap(evCtx, registrarFqn, sourcePath, line, condExpr));
                        }
                        parseBlock(thenBody, thenAbsStart, fullSource, registrarFqn, pkg, importsBySimple,
                                regVar, envVar, sourcePath, thenConds, thenOpaque, evCtx, beans, aliases, delegated, gaps);

                        int afterThen = skipWs(block, nextPos);
                        if (startsWithKeyword(block, afterThen, "else")) {
                            int elseStart = skipWs(block, afterThen + 4);
                            String elseBody;
                            int elseAbsStart;
                            if (elseStart < n && block.charAt(elseStart) == '{') {
                                int elseClose = findMatchingBrace(block, elseStart);
                                elseBody = elseClose > elseStart ? block.substring(elseStart + 1, elseClose) : "";
                                elseAbsStart = blockAbsOffset + elseStart + 1;
                                nextPos = elseClose > elseStart ? elseClose + 1 : elseStart + 1;
                            } else {
                                int semi = findStatementEnd(block, elseStart);
                                elseBody = block.substring(elseStart, semi + 1);
                                elseAbsStart = blockAbsOffset + elseStart;
                                nextPos = Math.min(n, semi + 1);
                            }
                            var loweredElse = lowerEnvironmentCondition(condExpr, envVar, true);
                            var elseConds = new ArrayList<>(activeConds);
                            boolean elseOpaque = hasOpaqueGuard || loweredElse.isEmpty();
                            loweredElse.ifPresent(elseConds::add);
                            parseBlock(elseBody, elseAbsStart, fullSource, registrarFqn, pkg, importsBySimple,
                                    regVar, envVar, sourcePath, elseConds, elseOpaque, evCtx, beans, aliases, delegated, gaps);
                        }
                        i = nextPos;
                        continue;
                    }
                }
            }

            if (startsWithKeyword(block, i, "for") || startsWithKeyword(block, i, "while")) {
                int kwLen = startsWithKeyword(block, i, "for") ? 3 : 5;
                int parenOpen = skipWs(block, i + kwLen);
                int parenClose = (parenOpen < n && block.charAt(parenOpen) == '(') ? findMatchingParen(block, parenOpen) : -1;
                int bodyStart = parenClose > 0 ? skipWs(block, parenClose + 1) : -1;
                int line = lineNumberAt(fullSource, blockAbsOffset + i);
                gaps.add(dynamicConditionGap(evCtx, registrarFqn, sourcePath, line, "loop-based bean registration"));
                if (bodyStart >= 0 && bodyStart < n && block.charAt(bodyStart) == '{') {
                    int bodyClose = findMatchingBrace(block, bodyStart);
                    String inner = bodyClose > bodyStart ? block.substring(bodyStart + 1, bodyClose) : "";
                    parseBlock(inner, blockAbsOffset + bodyStart + 1, fullSource, registrarFqn, pkg, importsBySimple,
                            regVar, envVar, sourcePath, activeConds, true, evCtx, beans, aliases, delegated, gaps);
                    i = bodyClose > bodyStart ? bodyClose + 1 : bodyStart + 1;
                    continue;
                }
            }

            int stmtEnd = findStatementEnd(block, i);
            String stmt = block.substring(i, stmtEnd).strip();
            if (!stmt.isEmpty()) {
                int line = lineNumberAt(fullSource, blockAbsOffset + i);
                parseStatement(stmt, line, registrarFqn, pkg, importsBySimple, regVar, sourcePath,
                        activeConds, beans, aliases, delegated);
            }
            i = Math.min(n, stmtEnd + 1);
        }
    }

    private static void parseStatement(
            String stmt,
            int line,
            String registrarFqn,
            String pkg,
            Map<String, String> importsBySimple,
            String regVar,
            String sourcePath,
            List<BytecodeAutoConfigScanner.ConditionAnnotation> activeConds,
            List<RegisteredBean> beans,
            List<BeanAlias> aliases,
            List<String> delegated) {
        String normalizedStmt = stmt.replaceFirst(
                "^(" + Pattern.quote(regVar) + ")\\s*\\.\\s*(registerBean|registerAlias|register)\\s*\\(",
                "$1.$2(");
        String registerBeanPrefix = regVar + ".registerBean(";
        if (normalizedStmt.startsWith(registerBeanPrefix) && normalizedStmt.endsWith(")")) {
            String inner = normalizedStmt.substring(registerBeanPrefix.length(), normalizedStmt.length() - 1);
            List<String> args = splitTopLevelArgs(inner);
            if (!args.isEmpty()) {
                String explicitName = null;
                String classExpr = null;
                String specExpr = null;
                int idx = 0;
                if (args.get(0).startsWith("\"") && args.get(0).endsWith("\"")) {
                    explicitName = unquote(args.get(0));
                    idx = 1;
                }
                if (idx < args.size() && args.get(idx).endsWith(".class")) {
                    classExpr = args.get(idx).substring(0, args.get(idx).length() - ".class".length()).strip();
                    if (idx + 1 < args.size()) {
                        specExpr = args.get(idx + 1);
                    }
                }
                if (classExpr != null && !classExpr.isEmpty()) {
                    String beanTypeFqn = resolveTypeFqn(classExpr, pkg, importsBySimple);
                    String beanName = explicitName != null && !explicitName.isBlank()
                            ? explicitName
                            : decapitalizeSimpleName(beanTypeFqn);
                    boolean primary = specExpr != null && specExpr.contains(".primary()");
                    boolean fallback = specExpr != null && specExpr.contains(".fallback()");
                    boolean lazy = specExpr != null && specExpr.contains(".lazyInit()");
                    String scope = (specExpr != null && specExpr.contains(".prototype()")) ? "prototype" : "singleton";
                    var deps = new LinkedHashSet<String>();
                    if (specExpr != null) {
                        Matcher dm = CTX_BEAN_CLASS.matcher(specExpr);
                        while (dm.find()) {
                            deps.add(resolveTypeFqn(dm.group(1), pkg, importsBySimple));
                        }
                    }
                    beans.add(new RegisteredBean(
                            registrarFqn, beanName, beanTypeFqn, primary, fallback, lazy, scope,
                            List.copyOf(deps), activeConds, sourcePath, line, TrustTier.SOURCE_SYNTAX));
                }
            }
            return;
        }

        String aliasPrefix = regVar + ".registerAlias(";
        if (normalizedStmt.startsWith(aliasPrefix) && normalizedStmt.endsWith(")")) {
            List<String> args = splitTopLevelArgs(normalizedStmt.substring(aliasPrefix.length(), normalizedStmt.length() - 1));
            if (args.size() == 2) {
                aliases.add(new BeanAlias(registrarFqn, unquote(args.get(0)), unquote(args.get(1)), line));
            }
            return;
        }

        String delPrefix = regVar + ".register(";
        if (normalizedStmt.startsWith(delPrefix) && normalizedStmt.endsWith(")")) {
            String inner = normalizedStmt.substring(delPrefix.length(), normalizedStmt.length() - 1).strip();
            Matcher dm = DELEGATE_NEW_PATTERN.matcher(inner);
            if (dm.find()) {
                delegated.add(resolveTypeFqn(dm.group(1), pkg, importsBySimple));
            }
        }
    }

    private static Optional<BytecodeAutoConfigScanner.ConditionAnnotation> lowerEnvironmentCondition(
            String rawCond,
            String envVar,
            boolean negateBranch) {
        String expr = rawCond.strip();
        boolean negated = negateBranch;
        if (expr.startsWith("!")) {
            negated = !negated;
            expr = expr.substring(1).strip();
            if (expr.startsWith("(") && expr.endsWith(")")) {
                expr = expr.substring(1, expr.length() - 1).strip();
            }
        }

        String profPrefix = envVar + ".matchesProfiles(";
        if (expr.startsWith(profPrefix) && expr.endsWith(")")) {
            List<String> args = splitTopLevelArgs(expr.substring(profPrefix.length(), expr.length() - 1));
            var profiles = new ArrayList<String>();
            for (String a : args) {
                String p = unquote(a);
                if (!p.isEmpty()) {
                    profiles.add(negated ? "!" + p : p);
                }
            }
            if (!profiles.isEmpty()) {
                return Optional.of(new BytecodeAutoConfigScanner.ConditionAnnotation(
                        "org.springframework.context.annotation.Profile",
                        Map.of("value", List.copyOf(profiles)),
                        false));
            }
        }

        String containsPrefix = envVar + ".containsProperty(";
        if (expr.startsWith(containsPrefix) && expr.endsWith(")")) {
            String key = unquote(expr.substring(containsPrefix.length(), expr.length() - 1));
            if (!key.isEmpty()) {
                var attrs = new TreeMap<String, List<String>>();
                attrs.put("name", List.of(key));
                attrs.put("matchIfMissing", List.of(negated ? "true" : "false"));
                return Optional.of(new BytecodeAutoConfigScanner.ConditionAnnotation(
                        "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                        attrs, false));
            }
        }

        Pattern eqProp = Pattern.compile("^\"([^\"]+)\"\\.equals\\(" + Pattern.quote(envVar) + "\\.getProperty\\(\"([^\"]+)\"\\)\\)$");
        Matcher em = eqProp.matcher(expr);
        if (em.matches() && !negated) {
            return Optional.of(new BytecodeAutoConfigScanner.ConditionAnnotation(
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                    Map.of("name", List.of(em.group(2)), "havingValue", List.of(em.group(1))),
                    false));
        }

        Pattern boolProp = Pattern.compile("^Boolean\\.TRUE\\.equals\\(" + Pattern.quote(envVar)
                + "\\.getProperty\\(\"([^\"]+)\",\\s*Boolean\\.class(?:,\\s*(?:true|false|Boolean\\.TRUE|Boolean\\.FALSE))?\\)\\)$");
        Matcher bm = boolProp.matcher(expr);
        if (bm.matches()) {
            return Optional.of(new BytecodeAutoConfigScanner.ConditionAnnotation(
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                    Map.of("name", List.of(bm.group(1)), "havingValue", List.of(negated ? "false" : "true")),
                    false));
        }

        Pattern getPropBool = Pattern.compile("^" + Pattern.quote(envVar)
                + "\\.getProperty\\(\"([^\"]+)\",\\s*Boolean\\.class,\\s*(true|false)\\)$");
        Matcher gm = getPropBool.matcher(expr);
        if (gm.matches()) {
            boolean def = Boolean.parseBoolean(gm.group(2));
            return Optional.of(new BytecodeAutoConfigScanner.ConditionAnnotation(
                    "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                    Map.of(
                            "name", List.of(gm.group(1)),
                            "havingValue", List.of(negated ? "false" : "true"),
                            "matchIfMissing", List.of(Boolean.toString(negated != def))),
                    false));
        }
        return Optional.empty();
    }

    private static CapabilityGapRecord dynamicConditionGap(
            EvidenceContext ctx,
            String registrarFqn,
            String sourcePath,
            int line,
            String expr) {
        String detail = "BeanRegistrar contains imperative condition/loop that cannot be lowered statically to Environment predicate at "
                + (sourcePath.isEmpty() ? ("line " + line) : (sourcePath + ":" + line)) + " (" + expr + ")";
        var obs = ProviderObservationReference.create(
                PROVIDER,
                "spring.bean-registrar",
                ContentDigest.sha256Utf8(ctx.snapshotIdentity().value()),
                ContentDigest.sha256Utf8(CanonicalJson.write(
                        List.of(GAP_BEAN_REGISTRAR_DYNAMIC_CONDITION, registrarFqn, line))));
        var subject = EvidenceSubject.observation(obs.identity());
        var req = new EvidenceRequirement(
                EvidenceRequirement.Kind.REPOSITORY_CONTENT,
                "spring.bean-registrar.dynamic-condition",
                List.of(subject),
                EvidenceRequirement.AuthorizationClass.PASSIVE,
                List.of(detail));
        return CapabilityGapRecord.create(
                new VersionedIdentifier("evidence.bean-registrar-gaps", "spring7-v1"),
                ctx,
                PROVIDER,
                "spring.bean-registrar",
                GAP_BEAN_REGISTRAR_DYNAMIC_CONDITION,
                subject,
                List.of(),
                List.of(obs),
                List.of(req),
                List.of(),
                List.of(new AffectedOutput(AffectedOutput.Kind.POLICY, "spring.bean-registrar")),
                List.of(),
                List.of(),
                List.of(detail));
    }

    private static boolean implementsBeanRegistrar(String implClause) {
        String strippedGenerics = stripTopLevelAngleBrackets(implClause);
        for (String part : strippedGenerics.split(",")) {
            String clean = part.strip();
            if ("BeanRegistrar".equals(clean) || BEAN_REGISTRAR_FQN.equals(clean)) {
                return true;
            }
        }
        return false;
    }

    private static String stripTopLevelAngleBrackets(String text) {
        var sb = new StringBuilder(text.length());
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') depth++;
            else if (c == '>' && depth > 0) depth--;
            else if (depth == 0) sb.append(c);
        }
        return sb.toString();
    }

    private static String resolveTypeFqn(String raw, String pkg, Map<String, String> importsBySimple) {
        String clean = raw.strip();
        if (clean.contains(".")) {
            return clean;
        }
        if (importsBySimple.containsKey(clean)) {
            return importsBySimple.get(clean);
        }
        return pkg.isEmpty() ? clean : (pkg + "." + clean);
    }

    private static String decapitalizeSimpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        String simple = dot >= 0 && dot + 1 < fqn.length() ? fqn.substring(dot + 1) : fqn;
        if (simple.isEmpty()) return "bean";
        if (simple.length() > 1 && Character.isUpperCase(simple.charAt(0)) && Character.isUpperCase(simple.charAt(1))) {
            return simple;
        }
        return Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
    }

    private static String unquote(String token) {
        String t = token == null ? "" : token.strip();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static List<String> splitTopLevelArgs(String text) {
        var out = new ArrayList<String>();
        int paren = 0, brace = 0, bracket = 0;
        boolean inStr = false, inChar = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (inChar) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inChar = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '\'') { inChar = true; continue; }
            if (c == '(') paren++;
            else if (c == ')') paren--;
            else if (c == '{') brace++;
            else if (c == '}') brace--;
            else if (c == '[') bracket++;
            else if (c == ']') bracket--;
            else if (c == ',' && paren == 0 && brace == 0 && bracket == 0) {
                String arg = text.substring(start, i).strip();
                if (!arg.isEmpty()) out.add(arg);
                start = i + 1;
            }
        }
        String tail = text.substring(start).strip();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }

    private static int findStatementEnd(String text, int start) {
        int paren = 0, brace = 0, bracket = 0;
        boolean inStr = false, inChar = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (inChar) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inChar = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '\'') { inChar = true; continue; }
            if (c == '(') paren++;
            else if (c == ')') paren--;
            else if (c == '{') brace++;
            else if (c == '}') {
                if (brace == 0) return i;
                brace--;
            } else if (c == '[') bracket++;
            else if (c == ']') bracket--;
            else if (c == ';' && paren == 0 && brace == 0 && bracket == 0) {
                return i;
            }
        }
        return text.length();
    }

    private static int findMatchingBrace(String text, int openPos) {
        int depth = 0;
        boolean inStr = false, inChar = false;
        for (int i = openPos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (inChar) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inChar = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '\'') { inChar = true; continue; }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int findMatchingParen(String text, int openPos) {
        int depth = 0;
        boolean inStr = false, inChar = false;
        for (int i = openPos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (inChar) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inChar = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '\'') { inChar = true; continue; }
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean startsWithKeyword(String text, int pos, String kw) {
        if (!text.startsWith(kw, pos)) return false;
        if (pos > 0 && Character.isJavaIdentifierPart(text.charAt(pos - 1))) return false;
        int end = pos + kw.length();
        return end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
    }

    private static int skipWs(String text, int pos) {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        return pos;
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
        boolean inStr = false, inTextBlock = false, inChar = false, inLineComment = false, inBlockComment = false;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            char next = (i + 1 < src.length()) ? src.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') { inLineComment = false; sb.append('\n'); }
                else sb.append(' ');
            } else if (inBlockComment) {
                if (c == '*' && next == '/') { inBlockComment = false; sb.append("  "); i++; }
                else sb.append(c == '\n' ? '\n' : ' ');
            } else if (inTextBlock) {
                if (c == '\\' && i + 1 < src.length()) { sb.append(' ').append(' '); i++; }
                else if (c == '"' && i + 2 < src.length() && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                    inTextBlock = false; sb.append("\"\"\""); i += 2;
                } else {
                    sb.append(c == '\n' ? '\n' : ' ');
                }
            } else if (inStr) {
                sb.append(c);
                if (c == '\\' && i + 1 < src.length()) { sb.append(src.charAt(++i)); }
                else if (c == '"') inStr = false;
            } else if (inChar) {
                sb.append(c);
                if (c == '\\' && i + 1 < src.length()) { sb.append(src.charAt(++i)); }
                else if (c == '\'') inChar = false;
            } else if (c == '/' && next == '/') {
                inLineComment = true; sb.append("  "); i++;
            } else if (c == '/' && next == '*') {
                inBlockComment = true; sb.append("  "); i++;
            } else if (c == '"' && i + 2 < src.length() && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                inTextBlock = true; sb.append("\"\"\""); i += 2;
            } else {
                if (c == '"') inStr = true;
                else if (c == '\'') inChar = true;
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
