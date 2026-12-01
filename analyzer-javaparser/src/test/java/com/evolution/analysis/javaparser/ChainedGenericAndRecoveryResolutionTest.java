package com.evolution.analysis.javaparser;

import com.evolution.analysis.contract.analysis.AnalysisConfiguration;
import com.evolution.analysis.contract.analysis.AnalysisManifest;
import com.evolution.analysis.contract.semantic.EntityOrigin;
import com.evolution.analysis.contract.semantic.SemanticStatus;
import com.evolution.analysis.frontend.FrontendRequest;
import com.evolution.analysis.frontend.FrontendResult;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChainedGenericAndRecoveryResolutionTest {

    @Test
    void resolvesChainedGenericReturnTypesUnderBothFullAndConfigAPartialRecovery() {
        String source = """
                package com.acme;
                import java.util.List;
                import java.util.Map;
                import java.util.Optional;

                public final class GenericChains {
                    public int inspect(List<String> values, Map<String, List<Integer>> matrix, Optional<String> opt) {
                        String trimmed = values.get(0).trim();
                        int val = matrix.get("k").get(0).intValue();
                        String lower = opt.orElse("").toLowerCase();
                        return trimmed.length() + val + lower.length();
                    }
                }
                """;
        var fullReq = TestInputs.request(Map.of("com/acme/GenericChains.java", source), List.of());
        var recoveryReq = LombokIngestionTest.recovery(fullReq);

        for (FrontendRequest req : List.of(fullReq, recoveryReq)) {
            FrontendResult res = new JavaParserFrontend().analyze(req);
            var resolvedCalls = res.occurrences().stream()
                    .filter(o -> o.relationship().kind().value().equals("java.calls")
                            && o.status() == SemanticStatus.RESOLVED)
                    .map(o -> o.relationship().target().toString())
                    .toList();
            assertEquals(9, resolvedCalls.size(),
                    () -> "Expected all 9 chained JDK calls resolved cleanly (mode recovery=" + req.sourceRecovery() + "): " + res.diagnostics());

            var callTargets = res.declarations().stream()
                    .filter(d -> d.entity().kind().name().equals("METHOD"))
                    .map(d -> d.entity().canonicalName())
                    .toList();
            assertTrue(callTargets.stream().anyMatch(n -> n.contains("\"String\"") && n.contains("\"trim\"")), callTargets::toString);
            assertTrue(callTargets.stream().anyMatch(n -> n.contains("\"Integer\"") && n.contains("\"intValue\"")), callTargets::toString);
            assertTrue(callTargets.stream().anyMatch(n -> n.contains("\"String\"") && n.contains("\"toLowerCase\"")), callTargets::toString);

            // Replay determinism (I2)
            assertEquals(res, new JavaParserFrontend().analyze(req));
        }
    }

    @Test
    void configAPartialRecoveryResolvesClosedJdkAndClosedProjectHelpersWhileRejectingOpenPolymorphicHierarchy() {
        String source = """
                package com.acme;
                import java.util.List;
                import missing.external.MissingBase;
                import missing.external.MissingDep;

                final class ClosedHelper {
                    static String formatTag(String prefix, int id) {
                        return (prefix + ":" + id).trim();
                    }
                }

                class OpenHierarchyService extends MissingBase {
                    private MissingDep unresolvedField;

                    String runSafe(List<String> items) {
                        String a = items.get(0).trim();
                        String b = ClosedHelper.formatTag("id", 7);
                        String c = missingInherited(items.size());
                        return a + b + c;
                    }

                    String missingInherited(int count) {
                        return Integer.toString(count);
                    }
                }
                """;
        var recoveryReq = LombokIngestionTest.recovery(
                TestInputs.request(Map.of("com/acme/PartialSample.java", source), List.of()));
        FrontendResult res = new JavaParserFrontend().analyze(recoveryReq);
        assertEquals(FrontendResult.State.PARTIAL, res.state());

        var callObs = res.observations().stream()
                .filter(o -> o.category().value().equals("java.calls"))
                .toList();
        // Resolved: items.get(0), .trim(), (prefix+":"+id).trim(), ClosedHelper.formatTag, items.size(), Integer.toString
        assertTrue(callObs.stream().anyMatch(o -> o.attribution() == SemanticStatus.RESOLVED
                && o.reference() != null && o.reference().contains("items.get(0).trim()")),
                () -> "Expected items.get(0).trim() resolved: " + callObs);
        assertTrue(callObs.stream().anyMatch(o -> o.attribution() == SemanticStatus.RESOLVED
                && o.reference() != null && o.reference().contains("ClosedHelper.formatTag")),
                () -> "Expected ClosedHelper.formatTag resolved: " + callObs);
        // Fail-closed (I3/soundness): missingInherited(items.size()) on OpenHierarchyService extends MissingBase stays UNRESOLVED!
        assertTrue(callObs.stream().anyMatch(o -> o.attribution() == SemanticStatus.UNRESOLVED
                && o.reference() != null && o.reference().contains("missingInherited")),
                () -> "Instance overloadable call on class extending MissingBase must stay UNRESOLVED: " + callObs);

        // Incompatible platform gate must STILL withhold JDK attribution
        var old = recoveryReq.manifest();
        var options = new TreeMap<>(old.configuration().values());
        options.put(FrontendRequest.RECOVERY_PLATFORM_COMPATIBLE, "false");
        var incompatManifest = AnalysisManifest.create(old.manifestVersion(), old.snapshot(), old.modules(), old.classpath(),
                AnalysisConfiguration.create(old.configuration().schema(), options),
                old.analyzer(), old.ruleSet(), old.graphSchema());
        var incompatReq = new FrontendRequest(incompatManifest, recoveryReq.module(), recoveryReq.sourceSet(),
                recoveryReq.plan(), recoveryReq.sources(), recoveryReq.platform(), recoveryReq.dependencies());
        FrontendResult incompatRes = new JavaParserFrontend().analyze(incompatReq);
        assertTrue(incompatRes.declarations().stream().noneMatch(d -> d.entity().origin() == EntityOrigin.JDK),
                "Incompatible platform must withhold JDK attributions even for chained generics");
    }
}
