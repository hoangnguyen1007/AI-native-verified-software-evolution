package com.evolution.analysis.spring.universal;

import com.evolution.analysis.contract.analysis.ClasspathEntry;
import com.evolution.analysis.contract.analysis.ClasspathEntryKind;
import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.frontend.BinaryInput;
import com.evolution.analysis.graph.*;
import com.evolution.analysis.policy.JSpecifyNullSafetyAnalyzer;
import com.evolution.analysis.policy.MetadataConsistencyRulePack;
import com.evolution.analysis.query.ArchitectureQuery.Classification;
import com.evolution.analysis.query.ArchitectureQueryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Passive ({@code --build=off}, {@code I1}) tests for Spring Framework 7 / Boot 4
 * {@code BeanRegistrar} extraction (source + ASM bytecode) and JSpecify 1.0
 * cross-DI null-safety analysis ({@code U5.1}).
 */
class Spring7BeanRegistrarAndJSpecifyTest {

    private static final SnapshotIdentity SNAPSHOT = SnapshotIdentity.from(
            RepositoryIdentity.fromCanonicalCoordinate("https://example.test/u5-1.git"),
            ContentDigest.sha256Utf8("u5-1-snap"));

    @Test
    void extractsSourceBeanRegistrarWithEnvGuardsSpecsSupplierDepsAndDynamicGap() {
        String source = """
                package com.acme.billing;

                import org.springframework.beans.factory.BeanRegistrar;
                import org.springframework.beans.factory.BeanRegistry;
                import org.springframework.core.env.Environment;
                import java.time.Clock;

                public class BillingBeanRegistrar implements BeanRegistrar {
                    @Override
                    public void register(BeanRegistry registry, Environment env) {
                        registry.registerBean("primaryLedger", LedgerClient.class, spec -> spec
                                .primary()
                                .lazyInit()
                                .prototype()
                                .supplier(ctx -> new LedgerClient(ctx.bean(Clock.class))));

                        registry.registerAlias("primaryLedger", "defaultLedger");

                        if (env.matchesProfiles("cloud", "prod")) {
                            registry.registerBean("cloudReporter", CloudReporter.class);
                        } else {
                            registry.registerBean("localReporter", LocalReporter.class);
                        }

                        if (env.containsProperty("billing.async.enabled")) {
                            registry.registerBean("asyncDispatcher", AsyncDispatcher.class);
                        }

                        registry.register(new DelegateRegistrar());

                        for (int i = 0; i < 3; i++) {
                            registry.registerBean("shard" + i, ShardWorker.class);
                        }
                    }
                }
                """;

        var first = SpringBeanRegistrarExtractor.extractFromJavaSource(
                "src/main/java/com/acme/billing/BillingBeanRegistrar.java", source, SNAPSHOT);
        var second = SpringBeanRegistrarExtractor.extractFromJavaSource(
                "src/main/java/com/acme/billing/BillingBeanRegistrar.java", source, SNAPSHOT);

        // I2 determinism
        assertEquals(first.identity(), second.identity());
        assertEquals(first, second);

        var primaryLedger = first.beans().stream()
                .filter(b -> "primaryLedger".equals(b.beanName()))
                .findFirst().orElseThrow();
        assertEquals("com.acme.billing.BillingBeanRegistrar", primaryLedger.registrarClassFqn());
        assertEquals("com.acme.billing.LedgerClient", primaryLedger.beanTypeFqn());
        assertTrue(primaryLedger.primary());
        assertTrue(primaryLedger.lazy());
        assertEquals("prototype", primaryLedger.scope());
        assertTrue(primaryLedger.supplierDependencies().contains("java.time.Clock"),
                "Expected Clock supplier dependency, got: " + primaryLedger.supplierDependencies());

        var cloudReporter = first.beans().stream()
                .filter(b -> "cloudReporter".equals(b.beanName()))
                .findFirst().orElseThrow();
        assertTrue(cloudReporter.conditions().stream()
                        .anyMatch(c -> c.annotationFqn().contains("Profile")),
                "Expected Profile condition for cloudReporter");

        var localReporter = first.beans().stream()
                .filter(b -> "localReporter".equals(b.beanName()))
                .findFirst().orElseThrow();
        assertFalse(localReporter.conditions().isEmpty(),
                "Expected negated condition metadata in else branch for localReporter");

        var asyncBean = first.beans().stream()
                .filter(b -> "asyncDispatcher".equals(b.beanName()))
                .findFirst().orElseThrow();
        assertTrue(asyncBean.conditions().stream()
                        .anyMatch(c -> c.annotationFqn().contains("ConditionalOnProperty")),
                "Expected ConditionalOnProperty guard for asyncDispatcher");

        assertEquals(1, first.aliases().size());
        assertEquals("defaultLedger", first.aliases().getFirst().alias());
        assertTrue(first.delegatedRegistrars().contains("com.acme.billing.DelegateRegistrar"));

        // I3 closed denominator: imperative loop emits typed dynamic condition gap
        assertTrue(first.gaps().stream()
                        .anyMatch(g -> SpringBeanRegistrarExtractor.GAP_BEAN_REGISTRAR_DYNAMIC_CONDITION.equals(g.reasonCode())),
                "Expected BEAN_REGISTRAR_DYNAMIC_CONDITION gap for loop registration, got: " + first.gaps());
    }

    @Test
    void extractsCompiledBytecodeBeanRegistrarAndIntegratesWithBytecodeScanner(@TempDir Path tempDir)
            throws Exception {
        byte[] classBytes = buildSyntheticBeanRegistrarClass(
                "com/acme/reg/BinaryRegistrar",
                "binaryAuditBean",
                "com/acme/reg/AuditService",
                "binaryAuditAlias",
                "com/acme/reg/ExtraRegistrar");

        var jarDigest = ContentDigest.sha256Utf8("synthetic-jar:v1");
        var res = SpringBeanRegistrarExtractor.extractFromClassBytes(
                classBytes, "com/acme/reg/BinaryRegistrar.class", jarDigest);

        assertFalse(res.beans().isEmpty(), "Expected extracted bean from compiled BeanRegistrar");
        var bean = res.beans().stream()
                .filter(b -> "binaryAuditBean".equals(b.beanName()))
                .findFirst().orElseThrow();
        assertEquals("com.acme.reg.AuditService", bean.beanTypeFqn());
        assertEquals("com.acme.reg.BinaryRegistrar", bean.registrarClassFqn());

        assertTrue(res.aliases().stream().anyMatch(a -> "binaryAuditAlias".equals(a.alias())));

        // Verify public BytecodeAutoConfigScanner.scan recognizes BeanRegistrar from starter JAR
        Path jarPath = tempDir.resolve("boot4-starter.jar");
        try (var zos = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            zos.putNextEntry(new ZipEntry("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"));
            zos.write("com.acme.reg.BinaryRegistrar\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("com/acme/reg/BinaryRegistrar.class"));
            zos.write(classBytes);
            zos.closeEntry();
        }
        ContentDigest actualJarDigest = ContentDigest.sha256(Files.readAllBytes(jarPath));
        var dep = new BinaryInput(
                new ClasspathEntry(ClasspathEntryKind.DEPENDENCY, "com.acme:boot4-starter:1.0.0", actualJarDigest),
                jarPath);
        var scan = BytecodeAutoConfigScanner.scan(
                List.of(dep), FrameworkGeneration.MetadataPolicy.IMPORTS, BytecodeAutoConfigScanner.Limits.defaults());
        var cfg = scan.configurations().stream()
                .filter(c -> "com.acme.reg.BinaryRegistrar".equals(c.classFqn()))
                .findFirst().orElseThrow();
        assertTrue(cfg.configuration(), "BeanRegistrar class should be treated as configuration source");
        assertTrue(cfg.beans().stream().anyMatch(pb -> pb.beanNames().contains("binaryAuditBean")));
        assertTrue(cfg.importedClasses().contains("com.acme.reg.ExtraRegistrar"));
    }

    @Test
    void evaluatesJSpecifyCrossDiNullSafetyAcrossSatTruthAndWiresRule7() {
        var evCtx = EvidenceContext.forSnapshot(SNAPSHOT);

        // Unit test: producer/site intersection across MUST / MAY / UNKNOWN / NEVER + exemptions
        var producers = List.of(
                new JSpecifyNullSafetyAnalyzer.BeanProducerNullability(
                        "mustNullableGateway", "com.acme.di.Gateway", "com.acme.di.AppConfig", "gateway",
                        JSpecifyNullSafetyAnalyzer.Nullness.NULLABLE, Classification.MUST,
                        Map.of(), Optional.of("always-on"), "AppConfig.java", 18),
                new JSpecifyNullSafetyAnalyzer.BeanProducerNullability(
                        "mayNullableCache", "com.acme.di.CacheClient", "com.acme.di.AppConfig", "cache",
                        JSpecifyNullSafetyAnalyzer.Nullness.NULLABLE, Classification.MAY,
                        Map.of("cache.enabled", "false"), Optional.of("cond-cache"), "AppConfig.java", 25),
                new JSpecifyNullSafetyAnalyzer.BeanProducerNullability(
                        "unknownNullableQueue", "com.acme.di.QueueClient", "com.acme.di.AppConfig", "queue",
                        JSpecifyNullSafetyAnalyzer.Nullness.NULLABLE, Classification.UNKNOWN,
                        Map.of(), Optional.of("dynamic-cond"), "AppConfig.java", 32),
                new JSpecifyNullSafetyAnalyzer.BeanProducerNullability(
                        "neverNullableLegacy", "com.acme.di.LegacyClient", "com.acme.di.AppConfig", "legacy",
                        JSpecifyNullSafetyAnalyzer.Nullness.NULLABLE, Classification.NEVER,
                        Map.of(), Optional.of("disabled"), "AppConfig.java", 40)
        );
        var sites = List.of(
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#gateway", "com.acme.di.BillingService", "gateway",
                        "com.acme.di.Gateway", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        true, false, "BillingService.java", 14),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#cache", "com.acme.di.BillingService", "cache",
                        "com.acme.di.CacheClient", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        true, false, "BillingService.java", 17),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#queue", "com.acme.di.BillingService", "queue",
                        "com.acme.di.QueueClient", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        true, false, "BillingService.java", 20),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#legacy", "com.acme.di.BillingService", "legacy",
                        "com.acme.di.LegacyClient", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        true, false, "BillingService.java", 23),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#optGateway", "com.acme.di.BillingService", "optGateway",
                        "com.acme.di.Gateway", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        true, true, "BillingService.java", 26),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "BillingService#unrequiredGateway", "com.acme.di.BillingService", "unrequiredGateway",
                        "com.acme.di.Gateway", JSpecifyNullSafetyAnalyzer.Nullness.NON_NULL,
                        false, false, "BillingService.java", 29),
                new JSpecifyNullSafetyAnalyzer.InjectionSiteNullability(
                        "UnmarkedService#gateway", "com.acme.legacy.UnmarkedService", "gateway",
                        "com.acme.di.Gateway", JSpecifyNullSafetyAnalyzer.Nullness.UNSPECIFIED,
                        true, false, "UnmarkedService.java", 11)
        );

        var res = JSpecifyNullSafetyAnalyzer.analyze(producers, sites, evCtx);
        assertEquals(3, res.checkedBindings());
        assertEquals(3, res.findings().size(), "NEVER, Optional/Provider, required=false, and UNSPECIFIED sites must not violate");

        assertTrue(res.findings().stream().anyMatch(f ->
                f.subject().equals("BillingService#gateway")
                        && f.classification() == Classification.MUST
                        && f.subCode().equals(JSpecifyNullSafetyAnalyzer.SUBCODE_NULLABLE_BEAN_TO_NONNULL)));
        assertTrue(res.findings().stream().anyMatch(f ->
                f.subject().equals("BillingService#cache")
                        && f.classification() == Classification.MAY
                        && "false".equals(f.counterexampleWitness().get("cache.enabled"))));
        assertTrue(res.findings().stream().anyMatch(f ->
                f.subject().equals("BillingService#queue")
                        && f.classification() == Classification.UNKNOWN));
        assertTrue(res.gaps().stream().anyMatch(g ->
                JSpecifyNullSafetyAnalyzer.GAP_JSPECIFY_TRUTH_UNKNOWN.equals(g.reasonCode())));

        // End-to-end KnowledgeGraph + MetadataConsistencyRulePack Rule 7 wiring
        var graph = buildGraphWithJSpecifySources();
        var service = new ArchitectureQueryService(graph);
        String ctxId = graph.contexts().getFirst().identity();
        var report = new MetadataConsistencyRulePack().evaluatePack(
                service, ctxId,
                MetadataConsistencyRulePack.ClasspathTypeLookup.emptyComplete(),
                MetadataConsistencyRulePack.EvaluationOptions.defaults());

        assertEquals(7, report.rules().size(), "Rule pack must include all 7 built-in rules");
        var rule7Findings = report.findingsForRule(MetadataConsistencyRulePack.RULE_JSPECIFY_DI_NULL_SAFETY);
        assertFalse(rule7Findings.isEmpty(), "Rule 7 should fire on captured @NullMarked + @Nullable @Bean sources");
        assertTrue(rule7Findings.stream().anyMatch(f ->
                f.subCode().equals(JSpecifyNullSafetyAnalyzer.SUBCODE_NULLABLE_BEAN_TO_NONNULL)
                        && f.classification() == Classification.MAY
                        && "false".equals(f.counterexampleWitness().get("payment.live"))));
    }

    private static KnowledgeGraph buildGraphWithJSpecifySources() {
        var ctxEvidence = GraphEvidence.capture("analysis.manifest", Map.of("schema", "u5-1-test"));
        String ctxId = ContentDigest.sha256Utf8("u5-1:ctx:main").value();
        var evidence = new ArrayList<GraphEvidence>();
        evidence.add(ctxEvidence);

        addSourceEvidence(evidence, "src/main/java/com/acme/app/package-info.java", """
                @org.jspecify.annotations.NullMarked
                package com.acme.app;
                """);
        addSourceEvidence(evidence, "src/main/java/com/acme/app/PaymentConfig.java", """
                package com.acme.app;

                import org.jspecify.annotations.Nullable;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                public class PaymentConfig {
                    @Bean
                    public @Nullable PaymentClient paymentClient() {
                        return null;
                    }
                }
                """);
        addSourceEvidence(evidence, "src/main/java/com/acme/app/CheckoutController.java", """
                package com.acme.app;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Component;

                @Component
                public class CheckoutController {
                    @Autowired
                    private PaymentClient paymentClient;
                }
                """);

        evidence.add(GraphEvidence.capture(
                MetadataConsistencyRulePack.FAMILY_SYMBOLIC_REGION,
                Map.of(
                        "beanId", "paymentClient",
                        "beanName", "paymentClient",
                        "beanType", "com.acme.app.PaymentClient",
                        "classification", "MAY",
                        "counterWitness", Map.of("payment.live", "false"),
                        "scope", "cond-payment")));
        return new KnowledgeGraph(
                SNAPSHOT,
                List.of(new KnowledgeGraph.Context(ctxId, SNAPSHOT, Optional.empty(), ctxEvidence.identity())),
                List.of(),
                List.of(),
                evidence);
    }

    private static void addSourceEvidence(List<GraphEvidence> evidence, String path, String content) {
        String b64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        evidence.add(GraphEvidence.capture("source.bytes", Map.of(
                "document", Map.of("path", path),
                "bytesBase64", b64)));
    }

    private static byte[] buildSyntheticBeanRegistrarClass(
            String internalName,
            String beanName,
            String beanTypeInternal,
            String aliasName,
            String delegateInternal) {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null,
                "java/lang/Object", new String[]{SpringBeanRegistrarExtractor.BEAN_REGISTRAR_INTERNAL});

        // Default <init>()
        var init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();

        // void register(BeanRegistry registry, Environment env)
        String regDesc = "(L" + SpringBeanRegistrarExtractor.BEAN_REGISTRY_INTERNAL
                + ";L" + SpringBeanRegistrarExtractor.ENVIRONMENT_INTERNAL + ";)V";
        var mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "register", regDesc, null, null);
        mv.visitCode();
        // registry.registerBean(beanName, BeanClass.class)
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitLdcInsn(beanName);
        mv.visitLdcInsn(Type.getObjectType(beanTypeInternal));
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE,
                SpringBeanRegistrarExtractor.BEAN_REGISTRY_INTERNAL,
                "registerBean",
                "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/String;",
                true);
        mv.visitInsn(Opcodes.POP);

        // registry.registerAlias(beanName, aliasName)
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitLdcInsn(beanName);
        mv.visitLdcInsn(aliasName);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE,
                SpringBeanRegistrarExtractor.BEAN_REGISTRY_INTERNAL,
                "registerAlias",
                "(Ljava/lang/String;Ljava/lang/String;)V",
                true);

        // registry.register(new ExtraRegistrar())
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitTypeInsn(Opcodes.NEW, delegateInternal);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, delegateInternal, "<init>", "()V", false);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE,
                SpringBeanRegistrarExtractor.BEAN_REGISTRY_INTERNAL,
                "register",
                "(L" + SpringBeanRegistrarExtractor.BEAN_REGISTRAR_INTERNAL + ";)V",
                true);

        Label end = new Label();
        mv.visitLabel(end);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }
}
