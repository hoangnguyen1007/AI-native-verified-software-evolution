package com.evolution.analysis.spring.condition;

import com.evolution.analysis.buildmodel.SourcePlanModel;
import com.evolution.analysis.contract.analysis.*;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.contract.source.*;
import com.evolution.analysis.frontend.*;
import com.evolution.analysis.input.FrontendAssemblyResult;
import com.evolution.analysis.spring.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.evolution.analysis.spring.condition.ExogenousConditionEvaluatorTest.*;

class ConditionLoweringTest {
    @Test void pinnedConditionFragmentsRemainUsableWithUnrelatedClasspathGaps()throws Exception {
        var fixture=fixture(List.of(new Spec(PROPERTY,"@ConditionalOnProperty(name=\"enabled\")")),pins("6.2.0","3.4.0"),false);
        var result=lower(fixture);
        assertEquals(1,result.coverage().loweredRows());assertTrue(result.sourceCandidates().isEmpty());
        assertInstanceOf(ConditionExpression.Property.class,result.occurrences().getFirst().expression().operand());
        assertFalse(fixture.inventory().frameworkEvidence().completeClasspath());
    }
    @Test void passiveSourceNamesStayInspectableWithoutForgingArtifactBindings()throws Exception {
        var fixture=fixture(List.of(new Spec(PROPERTY,"@ConditionalOnProperty(name=\"enabled\")",false,true)));
        var result=lower(fixture);
        assertEquals(0,result.coverage().loweredRows());assertEquals(1,result.coverage().opaqueRows());
        assertEquals(List.of(PROPERTY),result.sourceCandidates().getFirst().candidateTypes());
        assertFalse(result.sourceCandidates().getFirst().evaluationAllowed());assertEquals("NOT_ESTABLISHED",result.sourceCandidates().getFirst().typeBinding());
        assertEquals("ANNOTATION_TYPE_EVIDENCE_MISSING",result.capabilityGaps().getFirst().reasonCode());
        assertNull(ConditionEvidenceLowering.exactAnnotationType(fixture.inventory().rawObservations().getFirst(),fixture.inventory().frameworkEvidence()));
    }
    static final String PROFILE = "org.springframework.context.annotation.Profile";
    static final String PROPERTY = "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty";
    record Spec(String type, String spelling, boolean impostor,boolean unresolved) {
        Spec(String type,String spelling,boolean impostor){this(type,spelling,impostor,false);}
        Spec(String type, String spelling) { this(type, spelling, false,false); }
    }
    record Fixture(SpringBuildContext build, SpringMechanismInventory inventory, ConditionEvidence evidence) {}
    static List<SpringFrameworkEvidence.Artifact> pins(String framework, String boot) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.isRegularFile(root.resolve("benchmarks/m4-r0/artifacts.lock.json"))) root = root.getParent();
        String json = Files.readString(root.resolve("benchmarks/m4-r0/artifacts.lock.json"));
        var matcher = Pattern.compile("\"coordinate\"\\s*:\\s*\"([^\"]+)\"(?s:.*?)\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"").matcher(json);
        List<SpringFrameworkEvidence.Artifact> artifacts = new ArrayList<>();
        while (matcher.find()) {
            String coordinate = matcher.group(1);
            if (coordinate.startsWith("org.springframework:") && coordinate.endsWith(":" + framework)
                    || coordinate.startsWith("org.springframework.boot:") && coordinate.endsWith(":" + boot))
                artifacts.add(new SpringFrameworkEvidence.Artifact(coordinate, new ContentDigest("sha256:" + matcher.group(2))));
        }
        assertEquals(8, artifacts.size()); return List.copyOf(artifacts);
    }
    static Fixture fixture(List<Spec> specs) throws Exception { return fixture(specs, pins("6.2.0", "3.4.0")); }
    static Fixture fixture(List<Spec> specs, List<SpringFrameworkEvidence.Artifact> artifacts) {
        return fixture(specs,artifacts,true);
    }
    static Fixture fixture(List<Spec> specs,List<SpringFrameworkEvidence.Artifact> artifacts,boolean completeClasspath) {
        var repository = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/m4b2-fixture.git");
        var module = ModuleDescriptor.create(repository, ".", "fixture");
        String source = "package fixture;\n" + specs.stream().map(s -> s.spelling() + "\nclass Site" + specs.indexOf(s) + " {}\n").collect(java.util.stream.Collectors.joining());
        var document = SourceDocument.create(repository, module, "Fixture.java", ContentDigest.sha256Utf8(source), SourceClassification.MAIN);
        var snapshot = RepositorySnapshot.create(repository, Optional.empty(), false, List.of(SnapshotFile.from(document)), List.of(document));
        var platform = PlatformInput.create(21, "21-fixture", "authored", List.of(new PlatformInput.Artifact("java.base.jmod", ContentDigest.sha256Utf8("platform"), Path.of("unused.jmod"), PlatformInput.Format.JMOD)));
        var binaries = artifacts.stream().map(a -> new BinaryInput(new ClasspathEntry(ClasspathEntryKind.DEPENDENCY, a.classpathLogicalName(), a.contentDigest()), Path.of(a.artifactId() + "-unused.jar"))).toList();
        var plan = new FrontendPlan(Optional.of(21), Optional.of(21), false, ContentDigest.sha256Utf8("exact-fixture-classpath"), ContentDigest.sha256Utf8("decoding"));
        var framework = new SpringFrameworkEvidence(completeClasspath, Optional.of(plan.classpathManifest()), artifacts);
        var component = new ManifestComponent(new VersionedIdentifier("fixture.component", "1"), ContentDigest.sha256Utf8("fixture"));
        List<ClasspathEntry> classpath = new ArrayList<>(List.of(platform.entry())); binaries.forEach(b -> classpath.add(b.entry()));
        var manifest = AnalysisManifest.create(new VersionedIdentifier("analysis.manifest", "1"), snapshot, List.of(module), classpath,
                AnalysisConfiguration.create(new VersionedIdentifier("analysis.configuration", "1"), FrontendRequest.options(plan, module.identity(), SourceClassification.MAIN, List.of(document), platform)), component, component, component);
        var request = new FrontendRequest(manifest, module.identity(), SourceClassification.MAIN, plan, List.of(new SourceInput(document, source.getBytes(StandardCharsets.UTF_8))), platform, binaries);
        var assembly = com.evolution.analysis.input.ConditionTestInputs.assembly(request);
        var build = SpringBuildContext.from(assembly, module.identity(), SourcePlanModel.Kind.MAIN);
        Map<EntityIdentity, DeclarationRecord> declarations = new HashMap<>();
        List<RelationshipOccurrence> relationships = new ArrayList<>(); List<ObservationRecord> observations = new ArrayList<>(); List<AnnotationUseRecord> annotations = new ArrayList<>();
        var derivation = new Derivation(DerivationKind.DIRECT, new VersionedIdentifier("fixture.authored", "1"), List.of());
        int index = 0;
        for (var spec : specs) {
            var span = new SourceSpan(document.identity(), 2 + index * 2, 1, 2 + index * 2, spec.spelling().length() + 1);
            var ownerName = JavaSymbolName.topLevelType("fixture", "Site" + index++);
            var owner = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module.identity()), EntityKind.TYPE, ownerName.canonicalName(), Optional.of(span));
            int dot = spec.type().lastIndexOf('.'); String key = JavaSymbolName.topLevelType(spec.type().substring(0, dot), spec.type().substring(dot + 1)).canonicalName();
            var artifact = artifacts.stream().filter(a -> a.artifactId().equals(spec.type().startsWith("org.springframework.boot.") ? "spring-boot-autoconfigure" : "spring-context")).findFirst().orElseThrow();
            var target = Entity.create(spec.impostor() ? EntityOrigin.PROJECT : EntityOrigin.DEPENDENCY,
                    spec.impostor() ? EntityScope.project(module.identity()) : artifact.entityScope(), EntityKind.TYPE, key, Optional.empty());
            declarations.put(owner.identity(), new DeclarationRecord(owner, spec.spelling(), SemanticStatus.RESOLVED, derivation, List.of(), List.of()));
            declarations.put(target.identity(), new DeclarationRecord(target, spec.type(), SemanticStatus.RESOLVED, derivation, List.of(), List.of()));
            var relationship = RelationshipOccurrence.create(SemanticRelationship.create(owner.identity(), new RelationshipKind("java.annotated-with"), new RelationshipTarget.Resolved(target.identity())), span, 0, SemanticStatus.RESOLVED, derivation, List.of(), List.of());
            if(!spec.unresolved())relationships.add(relationship);
            observations.add(new ObservationRecord(document.identity(), new RelationshipKind("java.annotated-with"), Optional.of(span), spec.unresolved()?SemanticStatus.UNRESOLVED:SemanticStatus.RESOLVED,
                    spec.unresolved()?ObservationRecord.EvidenceState.MISSING:ObservationRecord.EvidenceState.VERIFIED, ObservationRecord.EvidenceState.VERIFIED, spec.unresolved()?Optional.empty():Optional.of(relationship.identity()), spec.spelling(), spec.unresolved()?List.of(new Diagnostic(DiagnosticSeverity.WARNING,"java.unresolved","Authored missing annotation type",Optional.of(span),Map.of())):List.of()));
            annotations.add(new AnnotationUseRecord(JavaSymbolName.annotationUse(ownerName, document.identity(), index).canonicalName(), owner.identity(), span, "declaration-syntax", spec.spelling()));
        }
        var coverage = FrontendRequest.CATEGORIES.stream().map(c -> new CategoryCoverage(new RelationshipKind("java." + c), CategoryCoverage.Support.IMPLEMENTED,
                c.equals("annotated-with") ? specs.size() : 0, c.equals("annotated-with") ? relationships.size() : 0, c.equals("annotated-with")?specs.size()-relationships.size():0)).toList();
        var frontend = new FrontendResult(manifest.identity(), new VersionedIdentifier("frontend.fixture", "m4b2"), FrontendResult.State.COMPLETED,
                List.copyOf(declarations.values()), relationships, observations, List.of(new SourceOutcome(document.identity(), SourceOutcome.State.PROCESSED, List.of())), coverage, List.of(), List.of(), annotations);
        var inventory = SpringMechanismScanner.scan(new SpringMechanismScanRequest(frontend, framework, List.of(), List.of()));
        return new Fixture(build, inventory, new ConditionEvidence.Source(document.identity(), document.contentDigest(), Optional.of(new SourceSpan(document.identity(), 1, 1, 2, 1)), 0));
    }
    static ConditionEvidenceLowering.Result lower(Fixture fixture) {
        return ConditionEvidenceLowering.lower(fixture.build(), fixture.inventory(), List.of(), ConditionEvidenceLowering.Limits.conservative());
    }
    @Test void directLiteralConditionsLowerWithExactProvenanceAndAClosedObligationDenominator() throws Exception {
        var fixture = fixture(List.of(new Spec(PROFILE, "@Profile({\"dev & !cloud\", \"test\"})"),
                new Spec(PROPERTY, "@ConditionalOnProperty(prefix=\" feature \", name={\"enabled\",\"enabled\"}, havingValue=\" false \", matchIfMissing=true)"),
                new Spec("org.springframework.context.annotation.Bean", "@Bean")));
        var result = lower(fixture);
        assertEquals(2, result.coverage().loweredRows());
        assertEquals(fixture.inventory().obligations().size(), result.coverage().inputObligations());
        assertEquals(1, result.coverage().otherObligations()); assertTrue(result.capabilityGaps().isEmpty());
        var property = result.occurrences().stream().map(ConditionOccurrence::expression).filter(e -> e.operand() instanceof ConditionExpression.Property).findFirst().orElseThrow();
        var operand = (ConditionExpression.Property) property.operand();
        assertEquals(List.of("feature.enabled"), operand.keys()); assertEquals(" false ", operand.havingValue());
        assertTrue(result.occurrences().stream().allMatch(o -> o.declarationEvidenceKey() instanceof ConditionEvidence.Source source && fixture.build().containsSource(source)));
        assertEquals(result.identity(), lower(fixture).identity());
    }
    @Test void profileGrammarOrArraysCaseSensitivityAndDuplicatesHaveIndependentTruthExpectations() throws Exception {
        var fixture = fixture(List.of(new Spec(PROFILE, "@Profile({\"(dev & !cloud) | test\", \"test\"})")));
        var result = lower(fixture); assertEquals(1, result.coverage().loweredRows());
        var spaceBase = normalized(List.of(ConfigurationSpaceTest.profileDomain("dev"), ConfigurationSpaceTest.profileDomain("cloud"), ConfigurationSpaceTest.profileDomain("test")));
        var space = new ConfigurationSpace(fixture.build(), spaceBase.repositoryEnvelope(), Optional.empty(),
                spaceBase.domains().stream().map(d -> new FiniteDomain(d.variable(), d.values(), fixture.evidence())).toList(), List.of(),
                new ConfigurationSpace.PrecedencePolicy(ExogenousConditionEvaluator.PRECEDENCE, List.of(), fixture.evidence()),
                new ConfigurationSpace.ProfilePolicy(ExogenousConditionEvaluator.PROFILES, List.of(), Map.of(), List.of(), fixture.evidence()),
                ConfigurationSpaceTest.VERSION, new ConfigurationSpace.FeasibilityPolicy(ConfigurationSpaceTest.VERSION, ConfigurationSpace.Limits.conservative(), fixture.evidence()));
        for (int mask = 0; mask < 8; mask++) {
            boolean dev = (mask & 1) != 0, cloud = (mask & 2) != 0, test = (mask & 4) != 0;
            var assignment = new ConfigurationAssignment(Map.of(new FiniteDomain.Variable(FiniteDomain.Kind.PROFILE, "dev"), FiniteDomain.Value.bool(dev),
                    new FiniteDomain.Variable(FiniteDomain.Kind.PROFILE, "cloud"), FiniteDomain.Value.bool(cloud),
                    new FiniteDomain.Variable(FiniteDomain.Kind.PROFILE, "test"), FiniteDomain.Value.bool(test)), fixture.evidence());
            var evaluated = ExogenousConditionEvaluator.evaluate(ConditionModel.create(space, result.occurrences()), result.semantics(), assignment, ExogenousConditionEvaluator.Limits.conservative());
            assertEquals(dev && !cloud || test ? LogicalValue.TRUE : LogicalValue.FALSE, evaluated.rows().getFirst().truth(), "assignment " + mask);
        }
    }
    @Test void unsupportedLiteralFormsConflictsAndMalformedProfilesRemainOpaqueWithoutDroppingRows() throws Exception {
        for (var spec : List.of(new Spec(PROFILE, "@Profile(\"a & b | c\")"), new Spec(PROFILE, "@Profile(\"((a)\")"),
                new Spec(PROFILE, "@Profile(Names.DEV)"), new Spec(PROFILE, "@Profile({})"),
                new Spec(PROPERTY, "@ConditionalOnProperty(name=\"a\", value=\"b\")"), new Spec(PROPERTY, "@ConditionalOnProperty(name=compute())"))) {
            var result = lower(fixture(List.of(spec)));
            assertEquals(1, result.coverage().opaqueRows(), spec.spelling()); assertEquals(1, result.capabilityGaps().size());
        }
    }
    @Test void projectImpostorsUnknownAnnotationsCustomConditionsAndBeanStateNeverBecomeExogenousTruth() throws Exception {
        var fixture = fixture(List.of(new Spec(PROFILE, "@Profile(\"dev\")", true), new Spec("example.Custom", "@Custom"),
                new Spec("org.springframework.context.annotation.Conditional", "@Conditional(Custom.class)"),
                new Spec("org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean", "@ConditionalOnMissingBean")));
        var result = lower(fixture);
        assertEquals(4, result.coverage().opaqueRows()); assertEquals(0, result.coverage().loweredRows());
        assertEquals(4, result.occurrences().size()); assertFalse(result.capabilityGaps().isEmpty());
    }
    @Test void supportedVersionLabelsRequireExactArtifactHashesAndOneMatchingM3Context() throws Exception {
        for (var pair : List.of(List.of("5.3.31", "2.7.18"), List.of("6.1.14", "3.3.5"), List.of("6.2.0", "3.4.0"))) {
            var pins = pins(pair.getFirst(), pair.getLast());
            assertEquals(1, lower(fixture(List.of(new Spec(PROFILE, "@Profile(\"dev\")")), pins)).coverage().loweredRows());
            var changed = new ArrayList<>(pins); var original = changed.getFirst();
            changed.set(0, new SpringFrameworkEvidence.Artifact(original.coordinate(), original.classpathLogicalName(), ContentDigest.sha256Utf8("different-bytes")));
            assertEquals(1, lower(fixture(List.of(new Spec(PROFILE, "@Profile(\"dev\")")), changed)).coverage().opaqueRows());
        }
        var fixture = fixture(List.of(new Spec(PROFILE, "@Profile(\"dev\")")));
        var wrong = ConditionEvidenceLowering.lower(ConfigurationSpaceTest.BUILD, fixture.inventory(), List.of(), ConditionEvidenceLowering.Limits.conservative());
        assertEquals(1, wrong.coverage().opaqueRows());
        assertTrue(wrong.capabilityGaps().stream().anyMatch(g -> g.reasonCode().equals("BUILD_CONTEXT_MISMATCH")));
    }
    @Test void wholeAnnotationBuildObservationsRetainAllProofsAndConflictsRatherThanGuessingPresence() throws Exception {
        var fixture = fixture(List.of(new Spec("org.springframework.boot.autoconfigure.condition.ConditionalOnClass", "@ConditionalOnClass(name=\"missing.Type\")")));
        assertEquals(1, lower(fixture).coverage().opaqueRows());
        var raw = fixture.inventory().rawObservations().getFirst().identity();
        var falseProof = new ConditionEvidenceLowering.BuildObservation(raw, ConditionExpression.BuildPredicate.CLASS_PRESENT, fixture.build().identity(), LogicalValue.FALSE, fixture.evidence());
        var result = ConditionEvidenceLowering.lower(fixture.build(), fixture.inventory(), List.of(falseProof), ConditionEvidenceLowering.Limits.conservative());
        assertEquals(1, result.coverage().loweredRows());
        assertEquals(LogicalValue.FALSE, ((ConditionExpression.Build) result.occurrences().getFirst().expression().operand()).observedValue());
        var trueProof = new ConditionEvidenceLowering.BuildObservation(raw, ConditionExpression.BuildPredicate.CLASS_PRESENT, fixture.build().identity(), LogicalValue.TRUE, fixture.evidence());
        result = ConditionEvidenceLowering.lower(fixture.build(), fixture.inventory(), List.of(falseProof, trueProof), ConditionEvidenceLowering.Limits.conservative());
        assertEquals(1, result.coverage().opaqueRows()); assertEquals("BUILD_EVIDENCE_CONFLICT", result.capabilityGaps().getFirst().reasonCode());
    }
    @Test void loweringBudgetRetainsEveryOriginalObligationAndIdentityBindsTheLimit() throws Exception {
        var fixture = fixture(List.of(new Spec(PROFILE, "@Profile(\"dev\")"), new Spec(PROFILE, "@Profile(\"prod\")")));
        var limited = ConditionEvidenceLowering.lower(fixture.build(), fixture.inventory(), List.of(), new ConditionEvidenceLowering.Limits(1, 100, 10));
        assertEquals(new ConditionEvidenceLowering.Coverage(2, 1, 1, 0), limited.coverage());
        assertNotEquals(lower(fixture).inputIdentity(), limited.inputIdentity());
        var deep = fixture(List.of(new Spec(PROFILE, "@Profile(\"" + "(".repeat(1000) + "dev" + ")".repeat(1000) + "\")")));
        assertEquals(1, lower(deep).coverage().opaqueRows());
    }

    @Test void modularBoot4AndSpringCloudArtifactsResolveInCompatibleMode() throws Exception {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/s2-boot4-cloud.git");
        var module = ModuleDescriptor.create(repo, ".", "app");
        String src = "package demo;\n@ConditionalOnProperty(name=\"app.enabled\")\n@ConditionalOnDiscoveryEnabled\nclass Cfg {}\n";
        var doc = SourceDocument.create(repo, module, "Cfg.java", ContentDigest.sha256Utf8(src), SourceClassification.MAIN);

        var framework = new SpringFrameworkEvidence(true, Optional.of(ContentDigest.sha256Utf8("s2-cp")), List.of(
                new SpringFrameworkEvidence.Artifact("org.springframework:spring-core:7.0.2", ContentDigest.sha256Utf8("c")),
                new SpringFrameworkEvidence.Artifact("org.springframework:spring-beans:7.0.2", ContentDigest.sha256Utf8("b")),
                new SpringFrameworkEvidence.Artifact("org.springframework:spring-context:7.0.2", ContentDigest.sha256Utf8("ctx")),
                new SpringFrameworkEvidence.Artifact("org.springframework.boot:spring-boot:4.1.2", ContentDigest.sha256Utf8("sb")),
                new SpringFrameworkEvidence.Artifact("org.springframework.boot:spring-boot-webmvc:4.1.2", ContentDigest.sha256Utf8("sbw")),
                new SpringFrameworkEvidence.Artifact("org.springframework.cloud:spring-cloud-commons:4.3.0", ContentDigest.sha256Utf8("scc"))));

        String propKey = JavaSymbolName.topLevelType("org.springframework.boot.autoconfigure.condition", "ConditionalOnProperty").canonicalName();
        String cloudKey = JavaSymbolName.topLevelType("org.springframework.cloud.client", "ConditionalOnDiscoveryEnabled").canonicalName();
        var webmvcScope = framework.artifacts().stream().filter(a -> a.artifactId().equals("spring-boot-webmvc")).findFirst().orElseThrow().entityScope();
        var cloudScope = framework.artifacts().stream().filter(a -> a.artifactId().equals("spring-cloud-commons")).findFirst().orElseThrow().entityScope();
        var propTarget = Entity.create(EntityOrigin.DEPENDENCY, webmvcScope, EntityKind.TYPE, propKey, Optional.empty());
        var cloudTarget = Entity.create(EntityOrigin.DEPENDENCY, cloudScope, EntityKind.TYPE, cloudKey, Optional.empty());

        var propRaw = SpringMechanismInventory.RawObservation.create(
                SpringMechanismInventory.RawKind.ANNOTATION_USE,
                doc.identity(),
                Optional.of(new SourceSpan(doc.identity(), 2, 1, 2, 42)),
                0,
                Optional.empty(),
                Optional.of(propTarget.identity()),
                SpringMechanismInventory.EvidenceState.VERIFIED,
                propKey,
                "@ConditionalOnProperty(name=\"app.enabled\")",
                List.of());
        var cloudRaw = SpringMechanismInventory.RawObservation.create(
                SpringMechanismInventory.RawKind.ANNOTATION_USE,
                doc.identity(),
                Optional.of(new SourceSpan(doc.identity(), 3, 1, 3, 29)),
                1,
                Optional.empty(),
                Optional.of(cloudTarget.identity()),
                SpringMechanismInventory.EvidenceState.VERIFIED,
                cloudKey,
                "@ConditionalOnDiscoveryEnabled",
                List.of());

        assertEquals("org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
                ConditionEvidenceLowering.exactAnnotationType(
                        propRaw, framework, SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED));
        assertEquals("org.springframework.cloud.client.ConditionalOnDiscoveryEnabled",
                ConditionEvidenceLowering.exactAnnotationType(
                        cloudRaw, framework, SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED));
        assertNull(ConditionEvidenceLowering.exactAnnotationType(
                cloudRaw, framework, SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED));
    }

    @Test
    void lowerWithPbContextWiresSpelNumericAndBeanStateDirectlyThroughMainPipeline() throws Exception {
        String exprType = "org.springframework.boot.autoconfigure.condition.ConditionalOnExpression";
        String singleType = "org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate";
        String onBeanType = "org.springframework.boot.autoconfigure.condition.ConditionalOnBean";
        String missingBeanType = "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean";

        var fx = fixture(List.of(
                new Spec(exprType, "@ConditionalOnExpression(\"#{${app.timeout:86400000} >= 86400000}\")"),
                new Spec(exprType, "@ConditionalOnExpression(\"#{${huge.span:0} >= 1}\")"),
                new Spec(singleType, "@ConditionalOnSingleCandidate(javax.sql.DataSource.class)"),
                new Spec(onBeanType, "@ConditionalOnBean(javax.sql.DataSource.class)"),
                new Spec(missingBeanType, "@ConditionalOnMissingBean(javax.sql.DataSource.class)")));

        var rawObs = fx.inventory().rawObservations();
        var session = new com.evolution.analysis.spring.truth.IncrementalCdclReasoner.Session(
                com.evolution.analysis.spring.truth.SymbolicConfiguration.Limits.defaults());
        int[] timeoutBits = new int[27];
        for (int i = 0; i < 27; i++) timeoutBits[i] = session.newVariable("to_b" + i);
        int[] hugeBits = new int[31];
        for (int i = 0; i < 31; i++) hugeBits[i] = session.newVariable("hg_b" + i);
        int exprOk = session.newVariable("expr_ok");
        int cand1 = session.newVariable("cand1");
        int cand2 = session.newVariable("cand2");
        int scOk = session.newVariable("sc_ok");
        int obOk = session.newVariable("ob_ok");
        int mbOk = session.newVariable("mb_ok");

        var pbCtx = new ConditionEvidenceLowering.PbLoweringContext(
                session,
                Map.of(
                        "app.timeout", new ConditionEvidenceLowering.IntDomainBounds(0, 86_400_000),
                        "huge.span", new ConditionEvidenceLowering.IntDomainBounds(0, 2_000_000_000)),
                Map.of("app.timeout", timeoutBits, "huge.span", hugeBits),
                Map.of(),
                Map.of(rawObs.get(0).identity(), exprOk, rawObs.get(1).identity(), session.newVariable("huge_ok")),
                Map.of(
                        rawObs.get(2).identity(), new ConditionEvidenceLowering.BeanCandidateBinding(
                                new int[] { cand1, cand2 }, new boolean[] { true, false }, scOk),
                        rawObs.get(3).identity(), new ConditionEvidenceLowering.BeanCandidateBinding(
                                new int[] { cand1, cand2 }, new boolean[] { false, false }, obOk),
                        rawObs.get(4).identity(), new ConditionEvidenceLowering.BeanCandidateBinding(
                                new int[] { cand1, cand2 }, new boolean[] { false, false }, mbOk)),
                fx.build().snapshotIdentity());

        var res = ConditionEvidenceLowering.lower(
                fx.build(), fx.inventory(), List.of(),
                ConditionEvidenceLowering.Limits.conservative(),
                SpringFrameworkEvidence.ValidationMode.STRICT_R0_PINNED,
                pbCtx);

        assertEquals(5, res.coverage().loweredRows(), () -> "issues=" + res.issues());
        assertEquals(4, res.pbLowerings().size(), "Expected 4 PB lowerings (timeout + single + onBean + missingBean)");
        assertTrue(res.capabilityGaps().stream().anyMatch(g ->
                ConditionEvidenceLowering.GAP_SPEL_NUMERIC_RANGE_EXCEEDED.equals(g.reasonCode())),
                () -> "Out-of-range span must emit SPEL_NUMERIC_RANGE_EXCEEDED gap, got " + res.capabilityGaps());
        // Check SHA-256 parity: 5-arg default call (pbCtx=null) omits pbLowerings and leaves BeanState opaque
        var legacyRes = ConditionEvidenceLowering.lower(
                fx.build(), fx.inventory(), List.of(), ConditionEvidenceLowering.Limits.conservative());
        assertTrue(legacyRes.pbLowerings().isEmpty());
        assertEquals(2, legacyRes.coverage().loweredRows());
        assertEquals(3, legacyRes.coverage().opaqueRows());
    }
}
