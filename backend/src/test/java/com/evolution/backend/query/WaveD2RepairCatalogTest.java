package com.evolution.backend.query;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.SourceDocumentIdentity;
import com.evolution.analysis.contract.source.SourceClassification;
import com.evolution.analysis.contract.source.SourceSpan;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class WaveD2RepairCatalogTest {

    private static final JavaRepairSyntax.Profile JAVA_21 =
            new JavaRepairSyntax.Profile(21, false, "TEST", Optional.empty());

    private static RepairSource.File citedFile(
            String path, String text, int startLine, int startCol, int endLine, int endCol) {
        var digest = ContentDigest.sha256Utf8(text);
        var docId = new SourceDocumentIdentity("source:sha256:" + "d".repeat(64));
        var cite = new FindingDiagnosis.Citation(
                digest, "analysis:1", digest, "java.occurrence",
                path, new SourceSpan(docId, startLine, startCol, endLine, endCol), digest);
        return new RepairSource.File(
                path, digest, digest, text, true, "demo", SourceClassification.MAIN, List.of(cite));
    }

    @Test
    void catalogHasExactly30DistinctRecipesAndCompoundClassificationIsConsistent() {
        var specs = JavaRepairRecipes.catalog();
        assertEquals(30, specs.size(), "Wave D2 requires 30 active deterministic recipes");
        assertEquals(30, specs.stream().map(JavaRepairRecipes.Spec::id).distinct().count());
        assertEquals(30, CapturedRepair.verifiedRecipeToolActions().size());

        for (String expectedId : List.of(
                "java.inline-method",
                "java.move-and-inline-method",
                "java.spring-fix-self-invocation-aop",
                "java.spring-fix-singleton-prototype-scope",
                "java.spring-qualifier-disambiguation",
                "java.jspecify-null-contract-repair",
                "java.fail-close-add-timeout-resilience",
                "java.introduce-parameter-object")) {
            assertTrue(JavaRepairRecipes.find(expectedId).isPresent(), "Missing recipe: " + expectedId);
        }
        assertTrue(JavaRepairRecipes.isCompoundArchitectureRecipe(JavaRepairRecipes.Recipe.INLINE_METHOD));
        assertTrue(JavaRepairRecipes.isCompoundArchitectureRecipe(JavaRepairRecipes.Recipe.SPRING_FIX_SELF_INVOCATION_AOP));
        assertTrue(JavaRepairRecipes.isMultiFileRecipe(JavaRepairRecipes.Recipe.BREAK_PACKAGE_SCC_CYCLE));
        assertTrue(JavaRepairRecipes.isMultiFileRecipe(JavaRepairRecipes.Recipe.MOVE_AND_INLINE_METHOD));
    }

    @Test
    void openRewriteFixesGodDecomposeSpringDiFieldAccessorsAndBreakSccWithGenericsAndThrows() {
        // Fix 1: EXTRACT_CLASS_GOD_DECOMPOSE adds @Service, generates ctor & getter, updates remaining method reads
        String godPath = "src/main/java/com/acme/BillingEngine.java";
        String godSrc = """
                package com.acme;
                import org.springframework.stereotype.Service;
                @Service
                public class BillingEngine {
                    private final int baseRate;
                    private int auditCount = 0;
                    public BillingEngine(int baseRate) { this.baseRate = baseRate; }
                    public int computeFee(int units) { return units * baseRate; }
                    public int doubleRateReport() { auditCount++; return baseRate * 2; }
                }
                """;
        var godOut = OpenRewriteCompoundRecipes.apply(
                new OpenRewriteCompoundRecipes.CompoundRequest(
                        JavaRepairRecipes.Recipe.EXTRACT_CLASS_GOD_DECOMPOSE,
                        godPath, "", 0, 0,
                        "src/main/java/com/acme/FeeCalculator.java", "FeeCalculator", "", "feeCalculator",
                        Set.of("baseRate"), Set.of("computeFee")),
                Map.of(godPath, godSrc));
        assertTrue(godOut.applied(), () -> "God decompose failed: " + godOut);
        assertTrue(godOut.openRewriteLstVerified());
        String newDelegate = godOut.changes().stream()
                .filter(c -> c.path().endsWith("FeeCalculator.java"))
                .findFirst().orElseThrow().afterText();
        assertTrue(newDelegate.contains("@Service"), "Delegate must carry @Service: " + newDelegate);
        assertTrue(newDelegate.contains("public FeeCalculator(int baseRate)"), "Delegate must init moved final field");
        assertTrue(newDelegate.contains("public int getBaseRate()"), "Delegate must expose getter for remaining owner methods");
        String ownerAfter = godOut.changes().stream()
                .filter(c -> c.path().equals(godPath))
                .findFirst().orElseThrow().afterText();
        assertTrue(ownerAfter.contains("feeCalculator.getBaseRate()"), "Owner remaining method must read moved field via getter: " + ownerAfter);
        assertFalse(ownerAfter.contains("BillingEngine(int baseRate"), "Owner ctor must drop moved final param: " + ownerAfter);

        // Fix 2: BREAK_PACKAGE_SCC_CYCLE preserves <T> generic parameters and throws clauses AND dispatches via multiFileCandidates
        String aPath = "src/main/java/com/acme/core/OrderCoordinator.java";
        String bPath = "src/main/java/com/acme/infra/RemoteGateway.java";
        String aSrc = """
                package com.acme.core;
                import com.acme.infra.RemoteGateway;
                public class OrderCoordinator {
                    private final RemoteGateway gateway;
                    public OrderCoordinator(RemoteGateway gateway) { this.gateway = gateway; }
                    public String send() throws java.io.IOException { return gateway.dispatch("ok"); }
                }
                """;
        String bSrc = """
                package com.acme.infra;
                import java.io.IOException;
                public class RemoteGateway {
                    public <T> T dispatch(T payload) throws IOException { return payload; }
                }
                """;
        var callerFile = citedFile(aPath, aSrc, 4, 5, 4, 41);
        var callerParsed = JavaRepairSyntax.parse(aSrc, JAVA_21);
        var targetFile = citedFile(bPath, bSrc, 3, 1, 5, 2);
        var multi = JavaRepairRecipes.multiFileCandidates(
                JavaRepairRecipes.Recipe.BREAK_PACKAGE_SCC_CYCLE,
                callerFile,
                callerParsed,
                Map.of(aPath, callerFile, bPath, targetFile),
                new JavaRepairSyntax.ContextProfile("demo", "MAIN", JAVA_21, Map.of()));
        assertEquals(1, multi.size(), "Expected multiFileCandidates dispatch for BREAK_PACKAGE_SCC_CYCLE");
        String portCode = multi.getFirst().changes().stream()
                .filter(c -> c.path().endsWith("RemoteGatewayPort.java"))
                .findFirst().orElseThrow().afterText();
        assertTrue(portCode.contains("<T> T dispatch(T payload) throws IOException;"),
                "Port signature must preserve generic <T> and throws IOException: " + portCode);
        assertTrue(portCode.contains("import java.io.IOException;"));
    }

    @Test
    void eightNewWaveD2RecipesExecuteAndProduceValidJavaAst() {
        // 23. INLINE_METHOD
        String inlinePath = "src/main/java/com/acme/Pricing.java";
        String inlineSrc = """
                package com.acme;
                public class Pricing {
                    public int price(int base) {
                        return applyTax(base + 1);
                    }
                    private int applyTax(int amount) {
                        return amount * 2;
                    }
                }
                """;
        var inlineFile = citedFile(inlinePath, inlineSrc, 6, 5, 8, 6);
        var inlineCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.INLINE_METHOD, inlineFile, JavaRepairSyntax.parse(inlineSrc, JAVA_21));
        assertEquals(1, inlineCands.size());
        assertFalse(inlineCands.getFirst().contains("applyTax("));
        assertEquals(JavaRepairSyntax.Status.PASSED, JavaRepairSyntax.parse(inlineCands.getFirst(), JAVA_21).check().status());

        // 24. MOVE_AND_INLINE_METHOD
        String callerPath = "src/main/java/com/acme/Checkout.java";
        String helperPath = "src/main/java/com/acme/TaxHelper.java";
        String callerSrc = """
                package com.acme;
                public class Checkout {
                    private final TaxHelper taxHelper = new TaxHelper();
                    public int total(int amt) {
                        return taxHelper.computeTax(amt);
                    }
                }
                """;
        String helperSrc = """
                package com.acme;
                public class TaxHelper {
                    public int computeTax(int v) {
                        return v + 5;
                    }
                }
                """;
        var moveInlineOut = OpenRewriteCompoundRecipes.apply(
                new OpenRewriteCompoundRecipes.CompoundRequest(
                        JavaRepairRecipes.Recipe.MOVE_AND_INLINE_METHOD,
                        callerPath, "computeTax", 0, 0, helperPath, "", "", "taxHelper", Set.of(), Set.of()),
                Map.of(callerPath, callerSrc, helperPath, helperSrc));
        assertTrue(moveInlineOut.applied(), () -> "MOVE_AND_INLINE_METHOD failed: " + moveInlineOut);
        String callerAfterMoveInline = moveInlineOut.changes().stream()
                .filter(c -> c.path().equals(callerPath)).findFirst().orElseThrow().afterText();
        assertTrue(callerAfterMoveInline.contains("amt + 5"));

        // 25. SPRING_FIX_SELF_INVOCATION_AOP
        String aopPath = "src/main/java/com/acme/LedgerService.java";
        String aopSrc = """
                package com.acme;
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;
                @Service
                public class LedgerService {
                    public void processBatch(String id) {
                        saveEntry(id);
                    }
                    @Transactional
                    public void saveEntry(String id) {
                        System.out.println(id);
                    }
                }
                """;
        var aopFile = citedFile(aopPath, aopSrc, 9, 5, 12, 6);
        var aopCands = JavaRepairRecipes.multiFileCandidates(
                JavaRepairRecipes.Recipe.SPRING_FIX_SELF_INVOCATION_AOP,
                aopFile, JavaRepairSyntax.parse(aopSrc, JAVA_21),
                Map.of(aopPath, aopFile), new JavaRepairSyntax.ContextProfile("demo", "MAIN", JAVA_21, Map.of()));
        assertEquals(1, aopCands.size());
        assertTrue(aopCands.getFirst().changes().stream()
                .anyMatch(c -> c.created() && c.path().endsWith("LedgerServiceAopDelegate.java")
                        && c.afterText().contains("@Transactional")));
        assertTrue(aopCands.getFirst().changes().stream()
                .anyMatch(c -> c.path().equals(aopPath) && c.afterText().contains("ledgerServiceAopDelegate.saveEntry(id)")));

        // 26. SPRING_FIX_SINGLETON_PROTOTYPE_SCOPE
        String protoPath = "src/main/java/com/acme/SingletonWorker.java";
        String protoSrc = """
                package com.acme;
                import org.springframework.beans.factory.annotation.Autowired;
                public class SingletonWorker {
                    @Autowired
                    private PrototypeTask task;
                    public void run() {
                        task.execute();
                    }
                }
                """;
        var protoFile = citedFile(protoPath, protoSrc, 4, 5, 5, 32);
        var protoCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.SPRING_FIX_SINGLETON_PROTOTYPE_SCOPE,
                protoFile, JavaRepairSyntax.parse(protoSrc, JAVA_21));
        assertEquals(1, protoCands.size());
        assertTrue(protoCands.getFirst().contains("ObjectProvider<PrototypeTask> task"));
        assertTrue(protoCands.getFirst().contains("task.getObject().execute()"));

        // 27. SPRING_QUALIFIER_DISAMBIGUATION
        String qualPath = "src/main/java/com/acme/PaymentClient.java";
        String qualSrc = """
                package com.acme;
                import org.springframework.beans.factory.annotation.Autowired;
                public class PaymentClient {
                    @Autowired
                    private Gateway primaryGateway;
                }
                """;
        var qualFile = citedFile(qualPath, qualSrc, 4, 5, 5, 36);
        var qualCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.SPRING_QUALIFIER_DISAMBIGUATION,
                qualFile, JavaRepairSyntax.parse(qualSrc, JAVA_21));
        assertEquals(1, qualCands.size());
        assertTrue(qualCands.getFirst().contains("@Qualifier(\"primaryGateway\")"));
        assertTrue(qualCands.getFirst().contains("import org.springframework.beans.factory.annotation.Qualifier;"));

        // 28. JSPECIFY_NULL_CONTRACT_REPAIR
        String jspecPath = "src/main/java/com/acme/UserLookup.java";
        String jspecNullSrc = """
                package com.acme;
                public class UserLookup {
                    public String findEmail(String id) {
                        return null;
                    }
                }
                """;
        var jspecCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.JSPECIFY_NULL_CONTRACT_REPAIR,
                citedFile(jspecPath, jspecNullSrc, 3, 5, 5, 6),
                JavaRepairSyntax.parse(jspecNullSrc, JAVA_21));
        assertEquals(1, jspecCands.size());
        assertTrue(jspecCands.getFirst().contains("@Nullable"));
        assertTrue(jspecCands.getFirst().contains("import org.jspecify.annotations.Nullable;"));

        // 29. FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE
        String rpcPath = "src/main/java/com/acme/RemoteCaller.java";
        String rpcSrc = """
                package com.acme;
                import java.util.concurrent.CompletableFuture;
                public class RemoteCaller {
                    public String fetch(CompletableFuture<String> fut) throws Exception {
                        return fut.get();
                    }
                }
                """;
        var rpcCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE,
                citedFile(rpcPath, rpcSrc, 4, 5, 6, 6),
                JavaRepairSyntax.parse(rpcSrc, JAVA_21));
        assertEquals(1, rpcCands.size());
        assertTrue(rpcCands.getFirst().contains("fut.get(3L, TimeUnit.SECONDS)"));
        assertTrue(rpcCands.getFirst().contains("import java.util.concurrent.TimeUnit;"));
        assertEquals(JavaRepairSyntax.Status.PASSED, JavaRepairSyntax.parse(rpcCands.getFirst(), JAVA_21).check().status());

        // 30. INTRODUCE_PARAMETER_OBJECT
        String paramPath = "src/main/java/com/acme/ShippingQuote.java";
        String paramSrc = """
                package com.acme;
                public class ShippingQuote {
                    public int quote(String origin, String dest, int weightGrams, boolean express) {
                        return express ? weightGrams * 2 : weightGrams;
                    }
                }
                """;
        var paramCands = JavaRepairRecipes.candidates(
                JavaRepairRecipes.Recipe.INTRODUCE_PARAMETER_OBJECT,
                citedFile(paramPath, paramSrc, 3, 5, 5, 6),
                JavaRepairSyntax.parse(paramSrc, JAVA_21));
        assertEquals(1, paramCands.size());
        assertTrue(paramCands.getFirst().contains("public record QuoteRequest(String origin, String dest, int weightGrams, boolean express)"));
        assertTrue(paramCands.getFirst().contains("quote(QuoteRequest request)"));
        assertEquals(JavaRepairSyntax.Status.PASSED, JavaRepairSyntax.parse(paramCands.getFirst(), JAVA_21).check().status());
    }
}
