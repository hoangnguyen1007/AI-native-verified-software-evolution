package com.evolution.analysis.spring.universal;

import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.TrustTier;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpringAopMetadataExtractorTest {

    private static final SnapshotIdentity SNAPSHOT =
            new SnapshotIdentity("snapshot:sha256:0000000000000000000000000000000000000000000000000000000000000011");

    @Test
    void matchesExecutionAnnotationWithinNamedPointcutsAndOrdersDeterministicallyPerJasmineAlg2() {
        var pointcuts = List.of(
                new SpringAopMetadataExtractor.PointcutDefinition(
                        "com.acme.aop.AuditAspect", "serviceLayer",
                        "within(com.acme.service..*)", "AuditAspect.java", 10),
                new SpringAopMetadataExtractor.PointcutDefinition(
                        "com.acme.aop.AuditAspect", "publicMethods",
                        "execution(public * com.acme.service..*Service.*(..))", "AuditAspect.java", 13));

        // Intentionally shuffled advice order to verify Jasmine Alg. 2 deterministic ordering:
        // (@Order, aspectClassName, advicePrecedence: AROUND -> BEFORE -> AFTER_RETURNING -> AFTER_THROWING -> AFTER)
        var advices = List.of(
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "afterLog", SpringAopMetadataExtractor.AdviceKind.AFTER,
                        10, "serviceLayer() && publicMethods()", "AuditAspect.java", 20, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "aroundTrace", SpringAopMetadataExtractor.AdviceKind.AROUND,
                        10, "serviceLayer() && !@annotation(com.acme.NoTrace)", "AuditAspect.java", 25, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "beforeAudit", SpringAopMetadataExtractor.AdviceKind.BEFORE,
                        10, "publicMethods()", "AuditAspect.java", 30, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "afterReturningAudit", SpringAopMetadataExtractor.AdviceKind.AFTER_RETURNING,
                        10, "publicMethods()", "AuditAspect.java", 35, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "afterThrowingAudit", SpringAopMetadataExtractor.AdviceKind.AFTER_THROWING,
                        10, "publicMethods()", "AuditAspect.java", 40, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.SecurityAspect", "checkAuth", SpringAopMetadataExtractor.AdviceKind.BEFORE,
                        1, "@annotation(com.acme.RequiresRole)", "SecurityAspect.java", 12, TrustTier.SOURCE_SYNTAX));

        var targets = List.of(
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.service.OrderService", "placeOrder", "void", List.of("java.lang.String"),
                        Set.of("public"), Set.of("org.springframework.stereotype.Service"),
                        Set.of("com.acme.RequiresRole"), Set.of("com.acme.service.OrderService"),
                        "OrderService.java", 15),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.service.OrderService", "healthPing", "boolean", List.of(),
                        Set.of("public"), Set.of("org.springframework.stereotype.Service"),
                        Set.of("com.acme.NoTrace"), Set.of("com.acme.service.OrderService"),
                        "OrderService.java", 28),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.helper.StringHelper", "format", "java.lang.String", List.of("java.lang.String"),
                        Set.of("public"), Set.of(), Set.of(), Set.of("com.acme.helper.StringHelper"),
                        "StringHelper.java", 9));

        var forward = SpringAopMetadataExtractor.match(SNAPSHOT, advices, pointcuts, targets);
        var reversedAdvices = new ArrayList<>(advices);
        Collections.reverse(reversedAdvices);
        var replay = SpringAopMetadataExtractor.match(SNAPSHOT, reversedAdvices, pointcuts, targets);

        assertEquals(forward.identity(), replay.identity(), "I2: AOP matching digest must be input-order invariant");
        assertTrue(forward.gaps().isEmpty(), () -> "Unexpected gaps: " + forward.gaps());

        var placeOrderChain = forward.advicesForMethod("com.acme.service.OrderService", "placeOrder");
        assertEquals(6, placeOrderChain.size());
        // Order 1 (SecurityAspect) comes first, then Order 10 (AuditAspect) in AROUND -> BEFORE -> AFTER_RETURNING -> AFTER_THROWING -> AFTER order!
        assertEquals("com.acme.aop.SecurityAspect", placeOrderChain.get(0).aspectClass());
        assertEquals(SpringAopMetadataExtractor.AdviceKind.BEFORE, placeOrderChain.get(0).adviceKind());
        assertEquals(List.of(
                SpringAopMetadataExtractor.AdviceKind.AROUND,
                SpringAopMetadataExtractor.AdviceKind.BEFORE,
                SpringAopMetadataExtractor.AdviceKind.AFTER_RETURNING,
                SpringAopMetadataExtractor.AdviceKind.AFTER_THROWING,
                SpringAopMetadataExtractor.AdviceKind.AFTER),
                placeOrderChain.subList(1, 6).stream().map(SpringAopMetadataExtractor.AdviceEdge::adviceKind).toList());

        // Negated !@annotation(com.acme.NoTrace) must exclude healthPing from aroundTrace
        var healthChain = forward.advicesForMethod("com.acme.service.OrderService", "healthPing");
        assertTrue(healthChain.stream().noneMatch(e -> e.adviceMethod().equals("aroundTrace")));
        assertEquals(4, healthChain.size());

        // Non-matching helper class must not be proxied
        assertTrue(forward.isClassProxied("com.acme.service.OrderService"));
        assertFalse(forward.isClassProxied("com.acme.helper.StringHelper"));

        // Verify pinned shared evidence contract fields
        var firstPayload = placeOrderChain.getFirst().toEvidencePayload();
        for (String key : List.of("aspectClass", "adviceKind", "order", "pointcut", "targetClass", "targetMethod")) {
            assertTrue(firstPayload.containsKey(key), "Missing pinned spring.aop-advice field: " + key);
        }
        assertEquals("ADVISES_METHOD", placeOrderChain.getFirst().edgeType());
        assertEquals("PROXIED_BY_ASPECT", forward.proxiedByAspectEdges().getFirst().edgeType());
    }

    @Test
    void dynamicAndComplexPointcutsEmitAopPointcutDynamicCapabilityGaps() {
        var advices = List.of(
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.DynamicAspect", "withArgs", SpringAopMetadataExtractor.AdviceKind.BEFORE,
                        5, "execution(* com.acme..*(..)) && args(userId, ..)", "DynamicAspect.java", 14, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.DynamicAspect", "withDynamicBean", SpringAopMetadataExtractor.AdviceKind.AROUND,
                        5, "bean(${dynamic.target})", "DynamicAspect.java", 20, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.DynamicAspect", "missingNamedRef", SpringAopMetadataExtractor.AdviceKind.AFTER,
                        5, "unknownPointcut()", "DynamicAspect.java", 26, TrustTier.SOURCE_SYNTAX));

        var result = SpringAopMetadataExtractor.match(SNAPSHOT, advices, List.of(), List.of());
        assertEquals(3, result.gaps().size());
        assertTrue(result.gaps().stream().allMatch(g -> SpringAopMetadataExtractor.GAP_AOP_POINTCUT_DYNAMIC.equals(g.reasonCode())));
    }

    @Test
    void staticProxyTrapDetectorFlagsSelfInvocationBypassAndCglibPrivateFinalTrapsWithoutFalsePositives() {
        var aopResult = SpringAopMetadataExtractor.match(
                SNAPSHOT,
                List.of(new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.aop.AuditAspect", "audit", SpringAopMetadataExtractor.AdviceKind.BEFORE,
                        1, "execution(* com.acme.OrderService.audited*(..))", "AuditAspect.java", 10, TrustTier.SOURCE_SYNTAX)),
                List.of(),
                List.of(
                        new SpringAopMetadataExtractor.TargetMethodDescriptor(
                                "com.acme.OrderService", "auditedStep", "void", List.of(),
                                Set.of("public"), Set.of("org.springframework.stereotype.Service"),
                                Set.of(), Set.of("com.acme.OrderService"), "OrderService.java", 22),
                        new SpringAopMetadataExtractor.TargetMethodDescriptor(
                                "com.acme.OrderService", "auditedFinal", "void", List.of(),
                                Set.of("public", "final"), Set.of("org.springframework.stereotype.Service"),
                                Set.of(), Set.of("com.acme.OrderService"), "OrderService.java", 30)));

        var orderService = new SpringProxyTrapDetector.BeanClassInfo(
                "com.acme.OrderService",
                Set.of("public"),
                Set.of("org.springframework.stereotype.Service"),
                true,
                List.of(
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "submit",
                                Set.of("public"), Set.of(), "OrderService.java", 10),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "saveTx",
                                Set.of("public"), Set.of("org.springframework.transaction.annotation.Transactional"), "OrderService.java", 16),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "auditedStep",
                                Set.of("public"), Set.of(), "OrderService.java", 22),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "auditedFinal",
                                Set.of("public", "final"), Set.of(), "OrderService.java", 30),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "privateTx",
                                Set.of("private"), Set.of("org.springframework.transaction.annotation.Transactional"), "OrderService.java", 36),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "finalEndpoint",
                                Set.of("public", "final"), Set.of("org.springframework.web.bind.annotation.GetMapping"), "OrderService.java", 42),
                        new SpringProxyTrapDetector.MethodInfo("com.acme.OrderService", "plainHelper",
                                Set.of("private"), Set.of(), "OrderService.java", 48)),
                "OrderService.java", 5);

        var calls = List.of(
                // 1. Self-invocation bypass on @Transactional
                new SpringProxyTrapDetector.IntraClassCall("com.acme.OrderService", "submit", "saveTx", true, "OrderService.java", 12),
                // 2. Self-invocation bypass on ADVISES_METHOD target
                new SpringProxyTrapDetector.IntraClassCall("com.acme.OrderService", "submit", "auditedStep", true, "OrderService.java", 13),
                // 3. Call via self-injected proxy field -> NOT a bypass!
                new SpringProxyTrapDetector.IntraClassCall("com.acme.OrderService", "submit", "saveTx", false, "OrderService.java", 14),
                // 4. Plain private helper call -> NOT a bypass!
                new SpringProxyTrapDetector.IntraClassCall("com.acme.OrderService", "submit", "plainHelper", true, "OrderService.java", 15));

        var traps = SpringProxyTrapDetector.detect(SNAPSHOT, List.of(orderService), calls, aopResult);

        assertEquals(2, traps.selfInvocationFindings().size(), () -> "self=" + traps.selfInvocationFindings());
        assertTrue(traps.selfInvocationFindings().stream().anyMatch(f -> f.targetMethod().equals("saveTx")));
        assertTrue(traps.selfInvocationFindings().stream().anyMatch(f -> f.targetMethod().equals("auditedStep")));

        // CGLIB traps: auditedFinal (final + ADVISES_METHOD), privateTx (private + @Transactional), finalEndpoint (final + @GetMapping on proxied bean)
        assertEquals(3, traps.cglibPrivateFinalFindings().size(), () -> "cglib=" + traps.cglibPrivateFinalFindings());
        assertTrue(traps.cglibPrivateFinalFindings().stream().anyMatch(f -> f.targetMethod().equals("auditedFinal")));
        assertTrue(traps.cglibPrivateFinalFindings().stream().anyMatch(f -> f.targetMethod().equals("privateTx")));
        assertTrue(traps.cglibPrivateFinalFindings().stream().anyMatch(f -> f.targetMethod().equals("finalEndpoint")));
        assertTrue(traps.cglibPrivateFinalFindings().stream().noneMatch(f -> f.targetMethod().equals("plainHelper")));
    }

    @Test
    void matchesExecutionDoubleDotSubpackageAndWildcardTypePatterns() {
        var advices = List.of(
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.SubpkgAspect", "logSubpkg",
                        SpringAopMetadataExtractor.AdviceKind.BEFORE, 5,
                        "execution(* com.acme.service..*(..))",
                        "SubpkgAspect.java", 6, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.SubpkgAspect", "logSaveSubpkg",
                        SpringAopMetadataExtractor.AdviceKind.AFTER, 5,
                        "execution(* com.acme.service..save*(..))",
                        "SubpkgAspect.java", 10, TrustTier.SOURCE_SYNTAX),
                new SpringAopMetadataExtractor.AdviceDeclaration(
                        "com.acme.SubpkgAspect", "logAnyPing",
                        SpringAopMetadataExtractor.AdviceKind.AROUND, 5,
                        "execution(* ..ping(..))",
                        "SubpkgAspect.java", 14, TrustTier.SOURCE_SYNTAX));

        var targets = List.of(
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.service.DirectService", "saveOrder", "void", List.of(),
                        Set.of("public"), Set.of(), Set.of(), Set.of(), "DirectService.java", 10),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.service.nested.deep.SubOrderService", "saveLine", "void", List.of("java.lang.String"),
                        Set.of("public"), Set.of(), Set.of(), Set.of(), "SubOrderService.java", 12),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.service.nested.deep.SubOrderService", "findLine", "java.lang.String", List.of(),
                        Set.of("public"), Set.of(), Set.of(), Set.of(), "SubOrderService.java", 18),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.other.BillingService", "saveInvoice", "void", List.of(),
                        Set.of("public"), Set.of(), Set.of(), Set.of(), "BillingService.java", 10),
                new SpringAopMetadataExtractor.TargetMethodDescriptor(
                        "com.acme.other.HealthController", "ping", "java.lang.String", List.of(),
                        Set.of("public"), Set.of(), Set.of(), Set.of(), "HealthController.java", 8));

        var result = SpringAopMetadataExtractor.match(SNAPSHOT, advices, List.of(), targets);
        assertTrue(result.gaps().isEmpty(), () -> "Unexpected gaps: " + result.gaps());

        // DirectService#saveOrder matched by BOTH ..*(..) and ..save*(..)
        assertEquals(2, result.advicesForMethod("com.acme.service.DirectService", "saveOrder").size());
        // Deep subpackage SubOrderService#saveLine matched by BOTH ..*(..) and ..save*(..)
        assertEquals(2, result.advicesForMethod("com.acme.service.nested.deep.SubOrderService", "saveLine").size());
        // Deep subpackage SubOrderService#findLine matched ONLY by ..*(..)
        assertEquals(1, result.advicesForMethod("com.acme.service.nested.deep.SubOrderService", "findLine").size());
        // Unrelated package BillingService#saveInvoice NOT matched
        assertTrue(result.advicesForMethod("com.acme.other.BillingService", "saveInvoice").isEmpty());
        // "..ping(..)" matches HealthController#ping across any package
        assertEquals(1, result.advicesForMethod("com.acme.other.HealthController", "ping").size());
    }

    @Test
    void variabilityAwareProxyDetectorDisambiguatesJdkDynamicProxyVsCglibModes() {
        var paymentService = new SpringProxyTrapDetector.BeanClassInfo(
                "com.acme.PaymentServiceImpl",
                Set.of("public"),
                Set.of("org.springframework.stereotype.Service"),
                true,
                List.of(new SpringProxyTrapDetector.MethodInfo(
                        "com.acme.PaymentServiceImpl", "charge",
                        Set.of("public", "final"),
                        Set.of("org.springframework.transaction.annotation.Transactional"),
                        "PaymentServiceImpl.java", 18)),
                "PaymentServiceImpl.java",
                10,
                Set.of("com.acme.PaymentService"),
                Set.of("CheckoutController.java:24"));

        // 1. MUST_JDK_PROXY: concrete injection is flagged as HIGH JDK Dynamic Proxy trap; CGLIB final-method trap is suppressed
        var jdkMode = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(paymentService), List.of(),
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MUST_JDK_PROXY);
        assertEquals(1, jdkMode.jdkDynamicProxyTypeFindings().size());
        assertEquals("HIGH", jdkMode.jdkDynamicProxyTypeFindings().getFirst().severity());
        assertTrue(jdkMode.jdkDynamicProxyTypeFindings().getFirst().triggers()
                .contains("SAT_TRUTH:MUST[proxy-target-class=false]"));
        assertTrue(jdkMode.cglibPrivateFinalFindings().isEmpty(),
                "MUST_JDK_PROXY with business interface must suppress CGLIB final-method false positive");

        // 2. MUST_CGLIB: CGLIB final-method trap fires; JDK Dynamic Proxy type trap does NOT fire
        var cglibMode = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(paymentService), List.of(),
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MUST_CGLIB);
        assertEquals(1, cglibMode.cglibPrivateFinalFindings().size());
        assertTrue(cglibMode.jdkDynamicProxyTypeFindings().isEmpty());

        // 3. MAY_BOTH_MODES: emits both CGLIB trap and MAY-witnessed JDK proxy trap
        var mayMode = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(paymentService), List.of(),
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MAY_BOTH_MODES);
        assertEquals(1, mayMode.cglibPrivateFinalFindings().size());
        assertEquals(1, mayMode.jdkDynamicProxyTypeFindings().size());
        assertEquals("MEDIUM", mayMode.jdkDynamicProxyTypeFindings().getFirst().severity());
        assertTrue(mayMode.jdkDynamicProxyTypeFindings().getFirst().triggers()
                .contains("SAT_TRUTH:MAY[spring.aop.proxy-target-class=false]"));
    }

    @Test
    void detectsClassLevelSelfInvocationOverloadDisambiguationAndAspectJMode() {
        // 1. Class-level @Cacheable (public -> public) and class-level @Transactional (private -> public),
        //    plus public -> public @Transactional (NO FP because entry already starts tx!),
        //    plus overloaded methods save(Order) plain vs save(Order,boolean) @Transactional!
        var cacheService = new SpringProxyTrapDetector.BeanClassInfo(
                "com.acme.CatalogService",
                Set.of("public"),
                Set.of("org.springframework.stereotype.Service",
                        "org.springframework.cache.annotation.Cacheable",
                        "org.springframework.transaction.annotation.Transactional"),
                true,
                List.of(
                        new SpringProxyTrapDetector.MethodInfo(
                                "com.acme.CatalogService", "publicEntry",
                                Set.of("public"), Set.of(), "CatalogService.java", 10, "publicEntry()"),
                        new SpringProxyTrapDetector.MethodInfo(
                                "com.acme.CatalogService", "privateHelper",
                                Set.of("private"), Set.of(), "CatalogService.java", 20, "privateHelper()"),
                        new SpringProxyTrapDetector.MethodInfo(
                                "com.acme.CatalogService", "cachedLookup",
                                Set.of("public"), Set.of(), "CatalogService.java", 30, "cachedLookup(java.lang.String)"),
                        new SpringProxyTrapDetector.MethodInfo(
                                "com.acme.CatalogService", "save",
                                Set.of("public"), Set.of(), "CatalogService.java", 40, "save(com.acme.Order)"),
                        new SpringProxyTrapDetector.MethodInfo(
                                "com.acme.CatalogService", "save",
                                Set.of("public"),
                                Set.of("org.springframework.transaction.annotation.Transactional"),
                                "CatalogService.java", 50, "save(com.acme.Order,boolean)")),
                "CatalogService.java", 5);

        var calls = List.of(
                // publicEntry -> cachedLookup: triggers @Cacheable (per-invocation), NOT @Transactional (same public tx boundary)
                new SpringProxyTrapDetector.IntraClassCall(
                        "com.acme.CatalogService", "publicEntry", "cachedLookup", true, "CatalogService.java", 12,
                        "publicEntry()", "cachedLookup(java.lang.String)"),
                // privateHelper -> cachedLookup: triggers BOTH @Cacheable AND @Transactional (non-public caller)
                new SpringProxyTrapDetector.IntraClassCall(
                        "com.acme.CatalogService", "privateHelper", "cachedLookup", true, "CatalogService.java", 22,
                        "privateHelper()", "cachedLookup(java.lang.String)"),
                // Overload 1: plain save(Order) -> NO @Transactional bypass!
                new SpringProxyTrapDetector.IntraClassCall(
                        "com.acme.CatalogService", "publicEntry", "save", true, "CatalogService.java", 14,
                        "publicEntry()", "save(com.acme.Order)"),
                // Overload 2: @Transactional save(Order,boolean) -> triggers @Transactional!
                new SpringProxyTrapDetector.IntraClassCall(
                        "com.acme.CatalogService", "publicEntry", "save", true, "CatalogService.java", 15,
                        "publicEntry()", "save(com.acme.Order,boolean)"));

        var res = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(cacheService), calls,
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MUST_CGLIB);

        // Expect 4 self-invocation findings:
        //  - publicEntry -> cachedLookup (@Cacheable)
        //  - privateHelper -> cachedLookup (@Cacheable + @Transactional)
        //  - publicEntry -> save(Order) (@Cacheable only, NO @Transactional)
        //  - publicEntry -> save(Order,boolean) (@Cacheable + @Transactional)
        assertEquals(4, res.selfInvocationFindings().size(), () -> "self=" + res.selfInvocationFindings());
        var pubToCached = res.selfInvocationFindings().stream()
                .filter(f -> f.callerMethod().equals("publicEntry") && f.targetMethod().equals("cachedLookup"))
                .findFirst().orElseThrow();
        assertTrue(pubToCached.triggers().contains("@Cacheable"));
        assertFalse(pubToCached.triggers().contains("@Transactional"),
                "Public caller on class-level @Transactional must not double-flag public target");

        var privToCached = res.selfInvocationFindings().stream()
                .filter(f -> f.callerMethod().equals("privateHelper") && f.targetMethod().equals("cachedLookup"))
                .findFirst().orElseThrow();
        assertTrue(privToCached.triggers().containsAll(Set.of("@Cacheable", "@Transactional")));

        assertEquals(1, res.selfInvocationFindings().stream()
                        .filter(f -> f.targetMethod().equals("save") && f.triggers().contains("@Transactional"))
                        .count(),
                "Only overloaded save(Order,boolean) should trigger @Transactional, not plain save(Order)");

        // 2. AdviceMode.ASPECTJ suppresses @Transactional proxy traps while keeping @Cacheable if not ASPECTJ
        var aspectjRes = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(cacheService), calls,
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MUST_CGLIB,
                Set.of("TRANSACTIONAL"));
        assertFalse(aspectjRes.selfInvocationFindings().stream()
                        .anyMatch(f -> f.triggers().contains("@Transactional")),
                "AdviceMode.ASPECTJ on @EnableTransactionManagement must suppress @Transactional proxy traps");
        assertTrue(aspectjRes.selfInvocationFindings().stream()
                        .anyMatch(f -> f.triggers().contains("@Cacheable")));
    }

    @Test
    void profileOverridePrecedenceAndJdkDynamicProxyTypeTrapEmitMayWarning() {
        // 1. Interface-backed @Service + JDK_DYNAMIC proxy triggers RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP (WARNING)
        var orderService = new SpringProxyTrapDetector.BeanClassInfo(
                "com.acme.OrderServiceImpl",
                Set.of("public"),
                Set.of("org.springframework.stereotype.Service"),
                false,
                List.of(new SpringProxyTrapDetector.MethodInfo(
                        "com.acme.OrderServiceImpl", "placeOrder", Set.of("public"),
                        Set.of("org.springframework.transaction.annotation.Transactional"),
                        "OrderServiceImpl.java", 12, "placeOrder()")),
                "OrderServiceImpl.java",
                6,
                Set.of("com.acme.OrderService"),
                Set.of("com.acme.OrderServiceImpl"));
        var jdkRes = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(orderService), List.of(),
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MUST_JDK_PROXY);
        var jdkTrap = jdkRes.findings().stream()
                .filter(f -> SpringProxyTrapDetector.RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP.equals(f.ruleId()))
                .findFirst().orElseThrow();
        assertEquals("HIGH", jdkTrap.severity());

        var mayRes = SpringProxyTrapDetector.detectVariabilityAware(
                SNAPSHOT, List.of(orderService), List.of(),
                SpringAopMetadataExtractor.Result.empty(),
                SpringProxyTrapDetector.ProxyModeTruth.MAY_BOTH_MODES);
        var mayTrap = mayRes.findings().stream()
                .filter(f -> SpringProxyTrapDetector.RULE_JDK_DYNAMIC_PROXY_TYPE_TRAP.equals(f.ruleId()))
                .findFirst().orElseThrow();
        assertEquals("MEDIUM", mayTrap.severity());
    }
}
