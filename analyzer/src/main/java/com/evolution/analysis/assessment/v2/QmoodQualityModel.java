package com.evolution.analysis.assessment.v2;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.query.ArchitectureQueryService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Deterministic Bansiya & Davis QMOOD 11-property OO Quality Model and Non-Regression Guard
 * (WP4.2 — RefAgent ICSE '26 Sec. 3.2 & Table 5 countermeasure).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Computed strictly from canonical SKG topology or parsed class structural metrics ({@code I1}, {@code I2}).</li>
 *   <li>Exposes a strictly numeric {@link MetricsOnlyBrief} containing ZERO external smell-detector labels
 *       (RefAgent Sec. 3.2 evaluation neutrality).</li>
 *   <li>Enforces the QMOOD {@code Understandability} floor ({@value #DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT}%)
 *       and Tarjan SCC non-regression gate to prevent the {@code -14.34%} Understandability drop observed in RefAgent.</li>
 * </ul>
 */
public final class QmoodQualityModel {

    public static final double DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT = -2.0;
    private static final GraphJson.Limits READ_LIMITS = new GraphJson.Limits(262_144, 32, 8_192);

    private QmoodQualityModel() {}

    /** Input structural profile for one class/type used to compute exact Bansiya & Davis QMOOD metrics. */
    public record ClassMetricProfile(
            String fqn,
            int ancestorCount,
            int privateOrProtectedFields,
            int totalFields,
            int directCoupledTypes,
            double methodCohesion,
            int userDefinedAggregatedFields,
            int inheritedMethods,
            int totalVisibleMethods,
            int polymorphicMethods,
            int publicMethods,
            int totalMethods,
            boolean rootOfHierarchy) {
        public ClassMetricProfile {
            fqn = Objects.requireNonNull(fqn, "fqn");
            ancestorCount = Math.max(0, ancestorCount);
            privateOrProtectedFields = Math.max(0, privateOrProtectedFields);
            totalFields = Math.max(privateOrProtectedFields, totalFields);
            directCoupledTypes = Math.max(0, directCoupledTypes);
            methodCohesion = Math.max(0.0, Math.min(1.0, methodCohesion));
            userDefinedAggregatedFields = Math.max(0, userDefinedAggregatedFields);
            inheritedMethods = Math.max(0, inheritedMethods);
            totalVisibleMethods = Math.max(inheritedMethods, totalVisibleMethods);
            polymorphicMethods = Math.max(0, polymorphicMethods);
            publicMethods = Math.max(0, publicMethods);
            totalMethods = Math.max(publicMethods, totalMethods);
        }
    }

    /** 11 Bansiya & Davis QMOOD Object-Oriented Design Properties. */
    public record DesignProperties(
            double dsc,
            double noh,
            double ana,
            double dam,
            double dcc,
            double cam,
            double moa,
            double mfa,
            double nop,
            double cis,
            double nom) {
        public Map<String, Object> toView() {
            var m = new TreeMap<String, Object>();
            m.put("ANA", bd4(ana));
            m.put("CAM", bd4(cam));
            m.put("CIS", bd4(cis));
            m.put("DAM", bd4(dam));
            m.put("DCC", bd4(dcc));
            m.put("DSC", bd4(dsc));
            m.put("MFA", bd4(mfa));
            m.put("MOA", bd4(moa));
            m.put("NOH", bd4(noh));
            m.put("NOM", bd4(nom));
            m.put("NOP", bd4(nop));
            return Collections.unmodifiableMap(m);
        }
    }

    /** 6 Bansiya & Davis QMOOD High-Level Quality Attributes. */
    public record QualityAttributes(
            double reusability,
            double flexibility,
            double understandability,
            double functionality,
            double extendability,
            double effectiveness) {
        public Map<String, Object> toView() {
            var m = new TreeMap<String, Object>();
            m.put("effectiveness", bd4(effectiveness));
            m.put("extendability", bd4(extendability));
            m.put("flexibility", bd4(flexibility));
            m.put("functionality", bd4(functionality));
            m.put("reusability", bd4(reusability));
            m.put("understandability", bd4(understandability));
            return Collections.unmodifiableMap(m);
        }
    }

    /** Full QMOOD + architectural snapshot at a specific point (before or after a patch). */
    public record QmoodSnapshot(
            DesignProperties properties,
            QualityAttributes attributes,
            int sccCycleCount,
            double scoreV2,
            ContentDigest digest) {
        public QmoodSnapshot {
            Objects.requireNonNull(properties, "properties");
            Objects.requireNonNull(attributes, "attributes");
            sccCycleCount = Math.max(0, sccCycleCount);
            digest = digest == null
                    ? CanonicalJson.sha256(List.of("qmood:v1", properties.toView(), attributes.toView(), sccCycleCount, bd4(scoreV2)))
                    : digest;
        }
    }

    /** Outcome of the deterministic QMOOD Understandability & SCC Non-Regression Guard. */
    public record GuardResult(
            boolean passed,
            double understandabilityDeltaPercent,
            double flexibilityDeltaPercent,
            double reusabilityDeltaPercent,
            double understandabilityFloorPercent,
            int sccBefore,
            int sccAfter,
            List<String> violations) {
        public GuardResult {
            violations = List.copyOf(violations == null ? List.of() : violations);
        }
    }

    /**
     * Strictly numeric planner context (WP4.2 / RefAgent Sec. 3.2): contains ONLY SKG numeric
     * metrics (SCC cycles, DSM coupling, Leiden cohesion, Score v2, QMOOD 11 OO properties) and
     * ZERO external smell-tool labels (such as DesigniteJava smell names).
     */
    public record MetricsOnlyBrief(
            String contextId,
            double scoreV2,
            int sccCycleCount,
            int cyclicTypeCount,
            double meanCoupling,
            double leidenModularity,
            DesignProperties qmoodProperties,
            QualityAttributes qmoodAttributes,
            ContentDigest digest) {
        public Map<String, Object> toPromptMap() {
            var m = new TreeMap<String, Object>();
            m.put("contextId", contextId);
            m.put("cyclicTypeCount", cyclicTypeCount);
            m.put("leidenModularity", bd4(leidenModularity));
            m.put("meanCoupling", bd4(meanCoupling));
            m.put("qmoodAttributes", qmoodAttributes.toView());
            m.put("qmoodProperties", qmoodProperties.toView());
            m.put("sccCycleCount", sccCycleCount);
            m.put("scoreV2", bd4(scoreV2));
            return Collections.unmodifiableMap(m);
        }
    }

    /** Computes exact QMOOD 11 OO design properties & 6 quality attributes from class metric profiles. */
    public static QmoodSnapshot compute(Collection<ClassMetricProfile> classes, int sccCycleCount, double scoreV2) {
        var sorted = new ArrayList<ClassMetricProfile>(classes == null ? List.of() : classes);
        sorted.sort(Comparator.comparing(ClassMetricProfile::fqn));
        int n = sorted.size();
        if (n == 0) {
            var zeroProps = new DesignProperties(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            var zeroAttrs = evaluateAttributes(zeroProps);
            return new QmoodSnapshot(zeroProps, zeroAttrs, sccCycleCount, scoreV2, null);
        }

        double sumAna = 0, sumDam = 0, sumDcc = 0, sumCam = 0, sumMoa = 0, sumMfa = 0, sumNop = 0, sumCis = 0, sumNom = 0;
        int noh = 0;
        for (var c : sorted) {
            if (c.rootOfHierarchy()) noh++;
            sumAna += c.ancestorCount();
            sumDam += c.totalFields() == 0 ? 1.0 : ((double) c.privateOrProtectedFields() / c.totalFields());
            sumDcc += c.directCoupledTypes();
            sumCam += c.methodCohesion();
            sumMoa += c.userDefinedAggregatedFields();
            sumMfa += c.totalVisibleMethods() == 0 ? 0.0 : ((double) c.inheritedMethods() / c.totalVisibleMethods());
            sumNop += c.polymorphicMethods();
            sumCis += c.publicMethods();
            sumNom += c.totalMethods();
        }
        var props = new DesignProperties(
                n,
                noh,
                round4(sumAna / n),
                round4(sumDam / n),
                round4(sumDcc / n),
                round4(sumCam / n),
                round4(sumMoa / n),
                round4(sumMfa / n),
                round4(sumNop / n),
                round4(sumCis / n),
                round4(sumNom / n));
        var attrs = evaluateAttributes(props);
        return new QmoodSnapshot(props, attrs, sccCycleCount, scoreV2, null);
    }

    /** Standard Bansiya & Davis (IEEE TSE 2002) QMOOD Quality Attribute linear equations. */
    public static QualityAttributes evaluateAttributes(DesignProperties p) {
        double reusability = round4(-0.25 * p.dcc() + 0.25 * p.cam() + 0.50 * p.cis() + 0.50 * p.dsc());
        double flexibility = round4(0.25 * p.dam() - 0.25 * p.dcc() + 0.50 * p.moa() + 0.50 * p.nop());
        double understandability = round4(-0.33 * p.ana() + 0.33 * p.dam() - 0.33 * p.dcc()
                + 0.33 * p.cam() - 0.33 * p.nop() - 0.33 * p.nom() - 0.33 * p.dsc());
        double functionality = round4(0.12 * p.cam() + 0.22 * p.nop() + 0.22 * p.cis()
                + 0.22 * p.dsc() + 0.22 * p.noh());
        double extendability = round4(0.50 * p.ana() - 0.50 * p.dcc() + 0.50 * p.mfa() + 0.50 * p.nop());
        double effectiveness = round4(0.20 * p.ana() + 0.20 * p.dam() + 0.20 * p.moa()
                + 0.20 * p.mfa() + 0.20 * p.nop());
        return new QualityAttributes(reusability, flexibility, understandability, functionality, extendability, effectiveness);
    }

    /**
     * Computes QMOOD directly from a canonical {@link KnowledgeGraph} context (deterministic, {@code I2}).
     */
    public static QmoodSnapshot fromGraphContext(
            KnowledgeGraph graph,
            String contextId,
            int sccCycleCount,
            double scoreV2) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(contextId, "contextId");

        var typeIds = new LinkedHashSet<String>();
        var typeFqn = new HashMap<String, String>();
        var nodeMeta = new HashMap<String, DeclarationMeta>();
        var outCoupling = new HashMap<String, Set<String>>();
        var ancestors = new HashMap<String, Set<String>>();
        var children = new HashMap<String, Set<String>>();
        var parentByMember = new HashMap<String, String>();
        var methodNodesByType = new HashMap<String, List<MethodInfo>>();
        var fieldNodesByType = new HashMap<String, List<FieldInfo>>();
        var methodSigsByType = new HashMap<String, Set<String>>();

        for (var node : graph.nodes(contextId)) {
            DeclarationMeta meta = extractDeclarationMeta(graph, node);
            nodeMeta.put(node.identity(), meta);
            if (Set.of("TYPE", "CLASS", "INTERFACE", "ENUM", "RECORD").contains(node.kind())) {
                typeIds.add(node.identity());
                typeFqn.put(node.identity(), !meta.qualifiedName().isBlank() ? meta.qualifiedName() : node.identity());
            }
        }
        // Pass 1: Build complete structural containment & inheritance maps (order-independent, I2)
        for (var edge : graph.edges(contextId)) {
            String k = edge.kind();
            if ("graph.declares".equals(k) || "graph.contains".equals(k)) {
                for (String t : edge.target().identities()) {
                    parentByMember.putIfAbsent(t, edge.source());
                }
            } else if ("java.extends".equals(k) || "java.implements".equals(k)
                    || "asm.extends".equals(k) || "asm.implements".equals(k)
                    || "polyglot.extends".equals(k) || "polyglot.implements".equals(k)) {
                for (String sup : edge.target().identities()) {
                    ancestors.computeIfAbsent(edge.source(), x -> new HashSet<>()).add(sup);
                    children.computeIfAbsent(sup, x -> new HashSet<>()).add(edge.source());
                }
            }
        }
        // Pass 2: Compute direct inter-type coupling (DCC) using complete parentByMember
        for (var edge : graph.edges(contextId)) {
            String k = edge.kind();
            if ("graph.depends-on".equals(k) || "java.calls".equals(k) || "java.references".equals(k)
                    || "polyglot.depends-on".equals(k) || "asm.calls".equals(k) || "asm.references".equals(k)) {
                String srcType = typeIds.contains(edge.source()) ? edge.source() : parentByMember.get(edge.source());
                if (srcType != null && typeIds.contains(srcType)) {
                    for (String tgt : edge.target().identities()) {
                        String tgtType = typeIds.contains(tgt) ? tgt : parentByMember.get(tgt);
                        if (tgtType != null && !tgtType.equals(srcType) && typeIds.contains(tgtType)) {
                            outCoupling.computeIfAbsent(srcType, x -> new HashSet<>()).add(tgtType);
                        }
                    }
                }
            }
        }
        for (var node : graph.nodes(contextId)) {
            String parent = parentByMember.get(node.identity());
            if (parent == null || !typeIds.contains(parent)) continue;
            DeclarationMeta meta = nodeMeta.getOrDefault(node.identity(), DeclarationMeta.EMPTY);
            if ("METHOD".equals(node.kind()) || "CONSTRUCTOR".equals(node.kind())) {
                MethodInfo mInfo = parseMethodInfo(node.kind(), meta);
                methodNodesByType.computeIfAbsent(parent, x -> new ArrayList<>()).add(mInfo);
                if (!"CONSTRUCTOR".equals(node.kind()) && !mInfo.signatureKey().isEmpty()) {
                    methodSigsByType.computeIfAbsent(parent, x -> new HashSet<>()).add(mInfo.signatureKey());
                }
            } else if ("FIELD".equals(node.kind())) {
                fieldNodesByType.computeIfAbsent(parent, x -> new ArrayList<>()).add(parseFieldInfo(meta));
            }
        }

        var projectSimpleTypeNames = new HashSet<String>();
        for (String fqn : typeFqn.values()) {
            String simple = simpleTypeToken(fqn);
            if (!simple.isBlank()) {
                projectSimpleTypeNames.add(simple);
            }
        }
        var profiles = new ArrayList<ClassMetricProfile>(typeIds.size());
        for (String tid : typeIds) {
            var mList = methodNodesByType.getOrDefault(tid, List.of());
            var fList = fieldNodesByType.getOrDefault(tid, List.of());
            int rawMeth = mList.size();
            int meth = rawMeth == 0 ? 1 : rawMeth;
            int flds = fList.size();
            int dcc = outCoupling.getOrDefault(tid, Set.of()).size();
            var transAncestors = collectTransitiveAncestors(tid, ancestors);
            int ana = transAncestors.size();
            boolean root = ana == 0 && !children.getOrDefault(tid, Set.of()).isEmpty();

            // DAM: real private/protected field visibility when declaration spelling is present (fail-honest 0 when absent)
            int encapsulated = 0;
            if (flds > 0) {
                int withVisibility = 0;
                int encCount = 0;
                for (var fi : fList) {
                    if (fi.hasSpelling()) {
                        withVisibility++;
                        if (fi.encapsulated()) encCount++;
                    }
                }
                if (withVisibility > 0) {
                    encapsulated = encCount;
                }
            }

            // MOA: real count of fields whose declared type is a project-defined class/interface/enum/record
            int moaCount = 0;
            int fieldsWithType = 0;
            for (var fi : fList) {
                if (!fi.declaredTypeSimpleName().isEmpty()) {
                    fieldsWithType++;
                    if (projectSimpleTypeNames.contains(fi.declaredTypeSimpleName())) {
                        moaCount++;
                    }
                }
            }
            int moa = fieldsWithType > 0 ? moaCount : Math.min(flds, dcc);

            // CIS: real public method count when declaration spelling is present
            int pubMeth = Math.max(1, (meth + 1) / 2);
            if (rawMeth > 0) {
                int withSpelling = 0;
                int pubCount = 0;
                for (var mi : mList) {
                    if (mi.hasSpelling()) {
                        withSpelling++;
                        if (mi.isPublic()) pubCount++;
                    }
                }
                if (withSpelling > 0) {
                    pubMeth = pubCount;
                }
            }

            // CAM: real Bansiya & Davis parameter-type cohesion across methods of class
            double cam;
            if (rawMeth == 0) {
                cam = 1.0;
            } else {
                int methodsWithSig = 0;
                int sumDistinctPerMethod = 0;
                var unionParamTypes = new HashSet<String>();
                for (var mi : mList) {
                    if (mi.hasSignature()) {
                        methodsWithSig++;
                        sumDistinctPerMethod += mi.paramTypes().size();
                        unionParamTypes.addAll(mi.paramTypes());
                    }
                }
                if (methodsWithSig == 0) {
                    cam = meth <= 1 ? 1.0 : Math.max(0.15, 1.0 / (1.0 + 0.12 * (meth - 1)));
                } else if (methodsWithSig <= 1 || unionParamTypes.isEmpty()) {
                    cam = 1.0;
                } else {
                    cam = Math.max(0.0, Math.min(1.0,
                            (double) sumDistinctPerMethod / ((double) methodsWithSig * unionParamTypes.size())));
                }
            }

            // MFA & NOP: real inherited non-overridden ancestor methods and overridden/abstract polymorphic methods
            var ancestorMethodSigs = new HashSet<String>();
            for (String anc : transAncestors) {
                ancestorMethodSigs.addAll(methodSigsByType.getOrDefault(anc, Set.of()));
            }
            var ownMethodSigs = methodSigsByType.getOrDefault(tid, Set.of());
            int inherited = 0;
            for (String ancSig : ancestorMethodSigs) {
                if (!ownMethodSigs.contains(ancSig)) {
                    inherited++;
                }
            }
            int overriddenOrAbstract = 0;
            for (var mi : mList) {
                boolean isMethod = !"CONSTRUCTOR".equals(mi.nodeKind());
                if (!isMethod) continue;
                if (mi.hasOverrideAnnotation() || mi.isAbstract()
                        || (!mi.signatureKey().isEmpty() && ancestorMethodSigs.contains(mi.signatureKey()))) {
                    overriddenOrAbstract++;
                }
            }

            profiles.add(new ClassMetricProfile(
                    typeFqn.getOrDefault(tid, tid),
                    ana,
                    encapsulated,
                    flds,
                    dcc,
                    cam,
                    moa,
                    inherited,
                    meth + inherited,
                    overriddenOrAbstract,
                    pubMeth,
                    Math.max(meth, pubMeth),
                    root));
        }
        return compute(profiles, sccCycleCount, scoreV2);
    }

    /**
     * Evaluates QMOOD Understandability & Tarjan SCC Non-Regression Guard (WP4.2).
     * Rejects patches that drop Understandability below {@code understandabilityFloorPercent}
     * (default {@value #DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT}%) or increase SCC cycles.
     */
    public static GuardResult evaluateNonRegression(QmoodSnapshot before, QmoodSnapshot after) {
        return evaluateNonRegression(before, after, DEFAULT_UNDERSTANDABILITY_FLOOR_PERCENT);
    }

    public static GuardResult evaluateNonRegression(
            QmoodSnapshot before,
            QmoodSnapshot after,
            double understandabilityFloorPercent) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        double uDelta = relativePercentDelta(before.attributes().understandability(), after.attributes().understandability());
        double fDelta = relativePercentDelta(before.attributes().flexibility(), after.attributes().flexibility());
        double rDelta = relativePercentDelta(before.attributes().reusability(), after.attributes().reusability());

        var violations = new ArrayList<String>();
        if (uDelta < understandabilityFloorPercent) {
            violations.add("QMOOD_UNDERSTANDABILITY_REGRESSION: delta=" + round4(uDelta)
                    + "% < floor=" + round4(understandabilityFloorPercent) + "%");
        }
        if (after.sccCycleCount() > before.sccCycleCount()) {
            violations.add("SCC_CYCLE_REGRESSION: cycles increased from " + before.sccCycleCount()
                    + " to " + after.sccCycleCount());
        }
        return new GuardResult(
                violations.isEmpty(),
                round4(uDelta),
                round4(fDelta),
                round4(rDelta),
                understandabilityFloorPercent,
                before.sccCycleCount(),
                after.sccCycleCount(),
                violations);
    }

    /** Builds a strictly numeric Metrics-Only Planner brief with ZERO smell labels (RefAgent Sec. 3.2). */
    public static MetricsOnlyBrief buildMetricsOnlyBrief(
            ArchitectureQueryService queries,
            String contextId,
            ArchitectureAssessmentV2.Result assessment,
            int sccCycleCount,
            int cyclicTypeCount,
            double meanCoupling,
            double leidenModularity) {
        double score = (assessment == null || assessment.score().isEmpty())
                ? 0.0 : assessment.score().orElseThrow().doubleValue();
        QmoodSnapshot qmood = fromGraphContext(queries.graph(), contextId, sccCycleCount, score);
        ContentDigest digest = CanonicalJson.sha256(List.of(
                "metrics-only-brief:v1", contextId, bd4(score), sccCycleCount, cyclicTypeCount,
                bd4(meanCoupling), bd4(leidenModularity), qmood.digest().value()));
        return new MetricsOnlyBrief(
                contextId, round4(score), sccCycleCount, cyclicTypeCount,
                round4(meanCoupling), round4(leidenModularity),
                qmood.properties(), qmood.attributes(), digest);
    }

    /**
     * Signed relative percent change robust to negative Bansiya-Davis Understandability scores:
     * {@code (after - before) / max(|before|, 1.0) * 100.0} so a lower (more negative) Understandability
     * ALWAYS yields a negative delta percent!
     */
    public static double relativePercentDelta(double before, double after) {
        double denom = Math.max(Math.abs(before), 1.0);
        return round4(((after - before) / denom) * 100.0);
    }

    private record DeclarationMeta(String qualifiedName, String canonicalName, String spelling) {
        static final DeclarationMeta EMPTY = new DeclarationMeta("", "", "");
    }

    private record FieldInfo(boolean hasSpelling, boolean encapsulated, String declaredTypeSimpleName) {}

    private record MethodInfo(
            String nodeKind,
            boolean hasSpelling,
            boolean isPublic,
            boolean isAbstract,
            boolean hasOverrideAnnotation,
            boolean hasSignature,
            String signatureKey,
            Set<String> paramTypes) {}

    private static DeclarationMeta extractDeclarationMeta(KnowledgeGraph graph, KnowledgeGraph.Node node) {
        for (var ref : node.evidence()) {
            GraphEvidence ev = graph.evidence(ref).orElse(null);
            if (ev == null || !"java.declaration".equals(ev.family())) continue;
            try {
                var obj = GraphJson.object(GraphJson.read(ev.canonicalJson(), READ_LIMITS));
                String spelling = obj.get("spelling") instanceof String s ? s : "";
                String qn = "";
                String cn = "";
                if (obj.get("entity") instanceof Map<?, ?> ent) {
                    if (ent.get("qualifiedName") instanceof String q && !q.isBlank()) qn = q;
                    if (ent.get("canonicalName") instanceof String c && !c.isBlank()) cn = c;
                }
                return new DeclarationMeta(qn, cn, spelling);
            } catch (RuntimeException ignored) {}
        }
        return DeclarationMeta.EMPTY;
    }

    private static final Set<String> JAVA_FIELD_MODIFIERS = Set.of(
            "public", "protected", "private", "static", "final", "transient", "volatile");

    private static FieldInfo parseFieldInfo(DeclarationMeta meta) {
        String sp = meta.spelling() == null ? "" : meta.spelling().strip();
        if (sp.isEmpty()) return new FieldInfo(false, false, "");
        String header = extractHeaderBefore(sp, "=;{");
        List<String> words = extractModifierTokens(header);
        boolean enc = words.contains("private") || words.contains("protected");
        String declaredType = extractFieldTypeSimpleName(header);
        return new FieldInfo(true, enc, declaredType);
    }

    private static String extractFieldTypeSimpleName(String header) {
        String cleaned = header.replaceAll("@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?\\s*", " ").strip();
        if (cleaned.isEmpty()) return "";
        // Strip variable declarator name (last token or comma-separated first declarator)
        int comma = cleaned.indexOf(',');
        String firstDecl = comma > 0 ? cleaned.substring(0, comma).strip() : cleaned;
        int lastSpace = -1;
        int angle = 0;
        for (int i = 0; i < firstDecl.length(); i++) {
            char c = firstDecl.charAt(i);
            if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (angle == 0 && Character.isWhitespace(c)) lastSpace = i;
        }
        if (lastSpace <= 0) return "";
        String beforeName = firstDecl.substring(0, lastSpace).strip();
        // Walk tokens outside <...> and skip Java field modifiers
        StringBuilder typeToken = new StringBuilder();
        angle = 0;
        int tokStart = 0;
        for (int i = 0; i <= beforeName.length(); i++) {
            char c = i < beforeName.length() ? beforeName.charAt(i) : ' ';
            if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (angle == 0 && Character.isWhitespace(c)) {
                String tok = beforeName.substring(tokStart, i).strip();
                if (!tok.isEmpty() && !JAVA_FIELD_MODIFIERS.contains(tok)) {
                    typeToken.setLength(0);
                    typeToken.append(tok);
                }
                tokStart = i + 1;
            }
        }
        String raw = typeToken.toString().replace("[]", "").strip();
        return raw.isEmpty() ? "" : simpleTypeToken(raw);
    }

    private static MethodInfo parseMethodInfo(String kind, DeclarationMeta meta) {
        String sp = meta.spelling() == null ? "" : meta.spelling().strip();
        boolean hasSp = !sp.isEmpty();
        String header = hasSp ? extractHeaderBefore(sp, "({;") : "";
        List<String> mods = extractModifierTokens(header);
        boolean isPub = mods.contains("public");
        boolean isAbs = mods.contains("abstract");
        boolean isOverride = header.contains("@Override") || header.contains("@java.lang.Override");

        var params = new LinkedHashSet<String>();
        String sigKey = "";
        boolean hasSig = false;

        // Prefer structured canonicalName tuple java:v1:["method",owner,"name",[params...]]
        if (meta.canonicalName() != null && !meta.canonicalName().isBlank()) {
            String cn = meta.canonicalName();
            int paramArrEnd = cn.lastIndexOf(']');
            int outerArrEnd = paramArrEnd > 0 ? cn.lastIndexOf(']', paramArrEnd - 1) : -1;
            if (cn.startsWith("java:v1:[\"method\",") && outerArrEnd > 0) {
                int paramArrStart = cn.lastIndexOf('[', outerArrEnd - 1);
                if (paramArrStart > 0) {
                    String inner = cn.substring(paramArrStart + 1, outerArrEnd).strip();
                    int quoteEnd = cn.lastIndexOf('"', paramArrStart - 1);
                    int quoteStart = quoteEnd > 0 ? cn.lastIndexOf('"', quoteEnd - 1) : -1;
                    String mName = (quoteStart >= 0 && quoteEnd > quoteStart) ? cn.substring(quoteStart + 1, quoteEnd) : "";
                    List<String> parsedParams = inner.isEmpty() ? List.of() : splitTopLevel(inner);
                    for (String p : parsedParams) {
                        String norm = p.replace("\"", "").strip();
                        if (!norm.isEmpty()) params.add(simpleTypeToken(norm));
                    }
                    if (!mName.isEmpty()) {
                        sigKey = mName + "/" + parsedParams.size();
                        hasSig = true;
                    }
                }
            }
        }

        if (!hasSig && hasSp) {
            int openParen = findMethodParamParen(sp);
            if (openParen > 0) {
                int closeParen = findMatchingParen(sp, openParen);
                if (closeParen > openParen) {
                    String before = sp.substring(0, openParen).strip();
                    String[] beforeParts = before.split("\\s+");
                    String mName = beforeParts.length > 0 ? beforeParts[beforeParts.length - 1] : "";
                    String paramList = sp.substring(openParen + 1, closeParen).strip();
                    List<String> rawParams = paramList.isEmpty() ? List.of() : splitTopLevel(paramList);
                    for (String rp : rawParams) {
                        String pt = extractParamTypeToken(rp);
                        if (!pt.isEmpty()) params.add(pt);
                    }
                    if (!mName.isEmpty()) {
                        sigKey = mName + "/" + rawParams.size();
                        hasSig = true;
                    }
                }
            }
        }

        return new MethodInfo(kind, hasSp, isPub, isAbs, isOverride, hasSig, sigKey, Collections.unmodifiableSet(params));
    }

    private static Set<String> collectTransitiveAncestors(String typeId, Map<String, Set<String>> direct) {
        var out = new LinkedHashSet<String>();
        var queue = new ArrayDeque<String>();
        for (String sup : direct.getOrDefault(typeId, Set.of())) {
            if (!sup.equals(typeId) && out.add(sup)) queue.add(sup);
        }
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String sup : direct.getOrDefault(cur, Set.of())) {
                if (!sup.equals(typeId) && out.add(sup)) queue.add(sup);
            }
        }
        return out;
    }

    private static String extractHeaderBefore(String sp, String stopChars) {
        int parenDepth = 0;
        boolean inStr = false;
        for (int i = 0; i < sp.length(); i++) {
            char c = sp.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '(') {
                if (stopChars.indexOf('(') >= 0 && parenDepth == 0 && !isAnnotationParen(sp, i)) {
                    return sp.substring(0, i);
                }
                parenDepth++;
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
            } else if (parenDepth == 0 && stopChars.indexOf(c) >= 0) {
                return sp.substring(0, i);
            }
        }
        return sp;
    }

    private static boolean isAnnotationParen(String sp, int parenIdx) {
        int i = parenIdx - 1;
        while (i >= 0 && Character.isWhitespace(sp.charAt(i))) i--;
        while (i >= 0 && (Character.isJavaIdentifierPart(sp.charAt(i)) || sp.charAt(i) == '.')) i--;
        return i >= 0 && sp.charAt(i) == '@';
    }

    private static int findMethodParamParen(String sp) {
        boolean inStr = false;
        int parenDepth = 0;
        for (int i = 0; i < sp.length(); i++) {
            char c = sp.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '(') {
                if (parenDepth == 0 && !isAnnotationParen(sp, i)) return i;
                parenDepth++;
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
            } else if (parenDepth == 0 && (c == '{' || c == ';')) {
                return -1;
            }
        }
        return -1;
    }

    private static int findMatchingParen(String sp, int openIdx) {
        boolean inStr = false;
        int depth = 0;
        for (int i = openIdx; i < sp.length(); i++) {
            char c = sp.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private static List<String> splitTopLevel(String s) {
        var out = new ArrayList<String>();
        int angle = 0, paren = 0, bracket = 0, start = 0;
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == ',' && angle == 0 && paren == 0 && bracket == 0) {
                out.add(s.substring(start, i).strip());
                start = i + 1;
            }
        }
        String tail = s.substring(start).strip();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }

    private static List<String> extractModifierTokens(String header) {
        var words = new ArrayList<String>();
        for (String tok : header.split("\\s+")) {
            String t = tok.strip();
            if (!t.isEmpty()) words.add(t);
        }
        return words;
    }

    private static String extractParamTypeToken(String paramDecl) {
        String s = paramDecl.strip().replaceAll("@[A-Za-z0-9_.$]+(?:\\([^)]*\\))?\\s*", "").strip();
        int lastSpace = -1;
        int angle = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (angle == 0 && Character.isWhitespace(c)) lastSpace = i;
        }
        String typePart = lastSpace > 0 ? s.substring(0, lastSpace).strip() : s;
        return simpleTypeToken(typePart);
    }

    private static String simpleTypeToken(String raw) {
        int angle = raw.indexOf('<');
        String base = (angle >= 0 ? raw.substring(0, angle) : raw).strip();
        int dot = base.lastIndexOf('.');
        return dot >= 0 ? base.substring(dot + 1) : base;
    }

    private static BigDecimal bd4(double v) {
        if (!Double.isFinite(v)) return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP);
    }

    private static double round4(double v) {
        return bd4(v).doubleValue();
    }
}
