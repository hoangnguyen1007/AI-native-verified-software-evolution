package com.evolution.benchmark.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrontendCallResolutionTest {

    @Test
    void bothFrontendsResolveJdkOverloadTargetsWithCompleteSpans() throws URISyntaxException {
        Path sourceRoot = Path.of(getClass().getResource("/fixtures/project").toURI());
        FrontendRequest request = new FrontendRequest(sourceRoot, List.of(), "CONFIG_A");

        for (SemanticFrontend frontend : List.of(new JavaParserFrontend(), new OpenRewriteFrontend())) {
            List<Observation> observations = frontend.analyze(request).observations();
            Observation get = observations.stream().filter(o -> o.targetIdentity().contains("java.util.List.get"))
                    .findFirst().orElseThrow();
            assertTrue(get.state() == ObservationState.RESOLVED, frontend.id());
            assertTrue(get.span().startLine() > 0 && get.span().endColumn() > get.span().startColumn(), frontend.id());
        }
    }

    @Test
    void javaParser328ResolvesAll7CallsOnJava21SealedArchitectureFixture() throws Exception {
        Path fixtures = Path.of("fixtures").toAbsolutePath().normalize();
        if (!Files.isDirectory(fixtures)) {
            fixtures = Path.of("benchmarks/semantic-frontend-evaluation/fixtures").toAbsolutePath().normalize();
        }
        // Compile into target/ rather than JUnit @TempDir because JavaParser JarTypeSolver holds JarFile handles on Windows.
        Path work = fixtures.getParent().resolve("target/test-controlled-classpath");
        Files.createDirectories(work);
        Path external = FixtureClasspath.compileJar(fixtures.resolve("external-api"), work, "external-api");
        Path optional = FixtureClasspath.compileJar(fixtures.resolve("optional-api"), work, "optional-api");
        FrontendResult result = new JavaParserFrontend().analyze(new FrontendRequest(
                fixtures.resolve("project"), List.of(external, optional), "CONFIG_B_EXACT_COMPILE_CLASSPATH"));
        assertTrue(result.diagnostics().isEmpty(), () -> "Unexpected diagnostics: " + result.diagnostics());
        assertEquals(7, result.observations().size());
        assertTrue(result.observations().stream().allMatch(o -> o.state() == ObservationState.RESOLVED),
                () -> "Unresolved calls: " + result.observations());
    }

    @Test
    void configASourceFallbackResolvesSourceMethodsWithExternalImportsAndLeavesExternalCallsUnresolved(@TempDir Path tempDir)
            throws Exception {
        Files.createDirectories(tempDir.resolve("com/example"));
        Files.writeString(tempDir.resolve("com/example/ItemRepo.java"), """
                package com.example;
                import org.example.ext.Page;
                import org.example.ext.Pageable;
                public interface ItemRepo {
                    Page<String> findByTag(String tag, Pageable pageable);
                }
                """);
        Files.writeString(tempDir.resolve("com/example/ItemController.java"), """
                package com.example;
                import org.example.ext.Model;
                import org.example.ext.Page;
                import org.example.ext.Pageable;
                public class ItemController {
                    private final ItemRepo repo;
                    public ItemController(ItemRepo repo) { this.repo = repo; }
                    public void handle(String tag, Pageable pageable, Model model, java.util.List<Page<String>> sink) {
                        Page<String> page = repo.findByTag(tag, pageable);
                        render(page, model);
                        sink.add(page);
                        page.getContent();
                    }
                    private void render(Page<String> page, Model model) {}
                }
                """);

        FrontendResult res = new JavaParserFrontend().analyze(
                new FrontendRequest(tempDir, List.of(), "CONFIG_A_SOURCE_AND_JDK"));
        assertTrue(res.diagnostics().isEmpty(), () -> "Diagnostics: " + res.diagnostics());
        var byText = res.observations();
        Observation repoCall = byText.stream()
                .filter(o -> o.targetIdentity().contains("ItemRepo.findByTag")).findFirst().orElseThrow();
        Observation helperCall = byText.stream()
                .filter(o -> o.targetIdentity().contains("ItemController.render")).findFirst().orElseThrow();
        Observation jdkCall = byText.stream()
                .filter(o -> o.targetIdentity().contains("java.util.List.add")).findFirst().orElseThrow();
        Observation extCall = byText.stream()
                .filter(o -> o.targetIdentity().contains("getContent")).findFirst().orElseThrow();

        assertEquals(ObservationState.RESOLVED, repoCall.state());
        assertEquals(ObservationState.RESOLVED, helperCall.state());
        assertEquals(ObservationState.RESOLVED, jdkCall.state());
        assertEquals(ObservationState.UNRESOLVED, extCall.state());
    }

    @Test
    void configAThrowableCatchInferenceResolvesThrowableGetMessageWithoutFalsePositives(@TempDir Path tempDir)
            throws Exception {
        Files.createDirectories(tempDir.resolve("com/example"));
        Files.writeString(tempDir.resolve("com/example/SaveController.java"), """
                package com.example;
                import org.example.ext.MissingDataException;
                public class SaveController {
                    public String save() {
                        try {
                            return "ok";
                        } catch (MissingDataException ex) {
                            return isDuplicate(ex) ? "dup" : "err";
                        }
                    }
                    private boolean isDuplicate(MissingDataException ex) {
                        String msg = ex.getMessage();
                        return msg != null && msg.contains("dup");
                    }
                }
                """);

        FrontendResult res = new JavaParserFrontend().analyze(
                new FrontendRequest(tempDir, List.of(), "CONFIG_A_SOURCE_AND_JDK"));
        assertTrue(res.diagnostics().isEmpty(), () -> "Diagnostics: " + res.diagnostics());
        Observation getMsg = res.observations().stream()
                .filter(o -> o.targetIdentity().equals("java.lang.Throwable.getMessage()"))
                .findFirst().orElseThrow(() -> new AssertionError("Expected Throwable.getMessage() in " + res.observations()));
        assertEquals(ObservationState.RESOLVED, getMsg.state());
    }

    @Test
    void configAGeneralizedJava21ConstructsResolveWithoutNonFinalObjectFalsePositives(@TempDir Path tempDir)
            throws Exception {
        Files.createDirectories(tempDir.resolve("com/example/util"));
        Files.createDirectories(tempDir.resolve("com/example/app"));
        Files.writeString(tempDir.resolve("com/example/util/StringHelpers.java"), """
                package com.example.util;
                public final class StringHelpers {
                    public static String norm(String raw) { return raw.trim(); }
                }
                """);
        Files.writeString(tempDir.resolve("com/example/app/BaseService.java"), """
                package com.example.app;
                import org.example.ext.MissingDep;
                public class BaseService {
                    protected final HelperDelegate delegate = new HelperDelegate();
                    public String formatCode(String code, MissingDep dep) { return code; }
                }
                """);
        Files.writeString(tempDir.resolve("com/example/app/HelperDelegate.java"), """
                package com.example.app;
                import org.example.ext.MissingDep;
                public record ItemRecord(String label) {
                    public String describe(MissingDep dep) { return label; }
                }
                class HelperDelegate {
                    public ItemRecord loadRecord(String id) { return new ItemRecord(id); }
                }
                """);
        // Put ItemRecord in its own public file cleanly
        Files.writeString(tempDir.resolve("com/example/app/HelperDelegate.java"), """
                package com.example.app;
                public class HelperDelegate {
                    public ItemRecord loadRecord(String id) { return new ItemRecord(id); }
                }
                """);
        Files.writeString(tempDir.resolve("com/example/app/ItemRecord.java"), """
                package com.example.app;
                import org.example.ext.MissingDep;
                public record ItemRecord(String label) {
                    public String describe(MissingDep dep) { return label; }
                }
                """);
        Files.writeString(tempDir.resolve("com/example/app/ChildService.java"), """
                package com.example.app;
                import static com.example.util.StringHelpers.norm;
                import org.example.ext.MissingDep;
                import org.example.ext.MissingResource;
                import org.example.ext.MissingClient;
                import java.util.List;
                import java.util.Map;
                public class ChildService extends BaseService {
                    public void execute(
                            List<ItemRecord> records,
                            Map<String, HelperDelegate> delegates,
                            Object unknown,
                            MissingDep dep,
                            MissingClient opaque) {
                        String sup = super.formatCode("a", dep);
                        for (var r : records) {
                            String d = r.describe(dep);
                            String l = r.label();
                        }
                        var first = delegate.loadRecord("1").label();
                        delegates.put("k", delegate);
                        if (unknown instanceof ItemRecord pat) {
                            pat.describe(dep);
                        }
                        try (MissingResource res = new MissingResource()) {
                            res.close();
                        }
                        norm(sup);
                        opaque.toString();
                    }
                }
                """);

        FrontendResult res = new JavaParserFrontend().analyze(
                new FrontendRequest(tempDir, List.of(), "CONFIG_A_SOURCE_AND_JDK"));
        assertTrue(res.diagnostics().isEmpty(), () -> "Diagnostics: " + res.diagnostics());

        List<Observation> obs = res.observations();
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("com.example.app.BaseService.formatCode(java.lang.String, org.example.ext.MissingDep)")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("com.example.app.ItemRecord.describe(org.example.ext.MissingDep)")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("com.example.app.ItemRecord.label()")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("com.example.app.HelperDelegate.loadRecord(java.lang.String)")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("java.util.Map.put(K, V)")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("java.lang.AutoCloseable.close()")));
        assertTrue(obs.stream().anyMatch(o -> o.state() == ObservationState.RESOLVED
                && o.targetIdentity().equals("com.example.util.StringHelpers.norm(java.lang.String)")));

        // Non-final Object.toString() on opaque external type MUST stay UNRESOLVED (0 FP)
        Observation opaqueToString = obs.stream()
                .filter(o -> o.targetIdentity().contains("toString") || o.targetIdentity().contains("java.lang.Object.toString"))
                .findFirst().orElseThrow();
        assertEquals(ObservationState.UNRESOLVED, opaqueToString.state());
    }

    @Test
    void bothFrontendsClassifyProjectJdkAndDependencyOriginsAccurately(@TempDir Path tempDir) throws Exception {
        Path fixtures = Path.of("fixtures").toAbsolutePath().normalize();
        if (!Files.isDirectory(fixtures)) {
            fixtures = Path.of("benchmarks/semantic-frontend-evaluation/fixtures").toAbsolutePath().normalize();
        }
        Path work = fixtures.getParent().resolve("target/test-controlled-classpath");
        Files.createDirectories(work);
        Path external = FixtureClasspath.compileJar(fixtures.resolve("external-api"), work, "external-api");
        Path optional = FixtureClasspath.compileJar(fixtures.resolve("optional-api"), work, "optional-api");
        List<Path> fullClasspath = List.of(external, optional);

        FrontendResult jpB = new JavaParserFrontend().analyze(new FrontendRequest(
                fixtures.resolve("project"), fullClasspath, "CONFIG_B_EXACT_COMPILE_CLASSPATH"));
        FrontendResult orB = new OpenRewriteFrontend().analyze(new FrontendRequest(
                fixtures.resolve("project"), fullClasspath, "CONFIG_B_EXACT_COMPILE_CLASSPATH"));
        var javacMethodBindings = new JavacOracle().analyze(fixtures.resolve("project"), fullClasspath).stream()
                .filter(b -> !b.targetIdentity().contains(".<init>("))
                .toList();

        assertEquals(javacMethodBindings.size(), jpB.observations().size());
        assertEquals(javacMethodBindings.size(), orB.observations().size());
        assertTrue(jpB.observations().stream().anyMatch(o -> o.targetOrigin() == TargetOrigin.JDK));
        assertTrue(jpB.observations().stream().anyMatch(o -> o.targetOrigin() == TargetOrigin.DEPENDENCY));

        List<String> javacOwnerMethods = javacMethodBindings.stream()
                .map(b -> b.targetIdentity().substring(0, b.targetIdentity().indexOf('(')))
                .sorted().toList();
        List<String> jpOwnerMethodOrigins = jpB.observations().stream()
                .map(o -> o.targetIdentity().substring(0, o.targetIdentity().indexOf('(')) + ":" + o.targetOrigin())
                .sorted().toList();
        List<String> orOwnerMethodOrigins = orB.observations().stream()
                .map(o -> o.targetIdentity().substring(0, o.targetIdentity().indexOf('(')) + ":" + o.targetOrigin())
                .sorted().toList();
        assertEquals(jpOwnerMethodOrigins, orOwnerMethodOrigins,
                "Both frontends must assign identical owner+method and TargetOrigin values on Config B");
        assertEquals(javacOwnerMethods, jpB.observations().stream()
                .map(o -> o.targetIdentity().substring(0, o.targetIdentity().indexOf('(')))
                .sorted().toList());

        // Verify PROJECT (top-level & nested), nested JDK Map.Entry, and non-JDK javax.* classification
        Files.createDirectories(tempDir.resolve("com/example"));
        Files.writeString(tempDir.resolve("com/example/OriginSample.java"), """
                package com.example;
                import java.util.Map;
                public class OriginSample {
                    public static class NestedHelper {
                        public String ping() { return "pong"; }
                    }
                    public String topHelper() { return "ok"; }
                    public String run(Map.Entry<String, String> entry, NestedHelper helper) {
                        return entry.getKey() + helper.ping() + topHelper();
                    }
                }
                """);
        for (SemanticFrontend frontend : List.of(new JavaParserFrontend(), new OpenRewriteFrontend())) {
            FrontendResult res = frontend.analyze(new FrontendRequest(tempDir, List.of(), "CONFIG_A_SOURCE_AND_JDK"));
            Observation entryGetKey = res.observations().stream()
                    .filter(o -> o.targetIdentity().contains("getKey"))
                    .findFirst().orElseThrow();
            Observation helperPing = res.observations().stream()
                    .filter(o -> o.targetIdentity().contains("ping"))
                    .findFirst().orElseThrow();
            Observation topHelper = res.observations().stream()
                    .filter(o -> o.targetIdentity().contains("topHelper"))
                    .findFirst().orElseThrow();
            assertEquals(ObservationState.RESOLVED, entryGetKey.state(), frontend.id());
            assertEquals(TargetOrigin.JDK, entryGetKey.targetOrigin(), frontend.id());
            assertEquals(ObservationState.RESOLVED, helperPing.state(), frontend.id());
            assertEquals(TargetOrigin.PROJECT, helperPing.targetOrigin(), frontend.id());
            assertEquals(ObservationState.RESOLVED, topHelper.state(), frontend.id());
            assertEquals(TargetOrigin.PROJECT, topHelper.targetOrigin(), frontend.id());
        }
        assertEquals(TargetOrigin.JDK, FrontendSupport.origin("java.util.Map$Entry.getKey()", java.util.Set.of()));
        assertEquals(TargetOrigin.DEPENDENCY, FrontendSupport.origin("javax.servlet.http.HttpServletRequest.getMethod()", java.util.Set.of()));
    }
}
