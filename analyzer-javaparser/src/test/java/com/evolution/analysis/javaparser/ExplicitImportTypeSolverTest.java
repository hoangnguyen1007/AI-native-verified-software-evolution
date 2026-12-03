package com.evolution.analysis.javaparser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.evolution.analysis.contract.analysis.*;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.semantic.SemanticStatus;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.contract.source.*;
import com.evolution.analysis.frontend.*;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.logic.MethodResolutionCapability;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplicitImportTypeSolverTest {

    @TempDir
    Path tempDir;

    @Test
    void infersJlsThrowableAutoCloseableIterableWithoutDelegatingNonFinalObjectMethods() {
        String source = """
                package com.example.app;
                import ext.missing.CustomCheckedException;
                import ext.missing.SecondException;
                import ext.missing.MissingResource;
                import ext.missing.CustomBatch;
                import ext.missing.OpaqueClient;
                public class Sample {
                    void checked() throws CustomCheckedException {
                        throw new SecondException();
                    }
                    void run(CustomBatch batch, OpaqueClient client) {
                        try (MissingResource res = new MissingResource()) {
                            res.close();
                        } catch (CustomCheckedException | SecondException ex) {
                            ex.getMessage();
                        }
                        for (Object item : batch) {
                            if (item != null) break;
                        }
                        client.toString();
                        client.getClass();
                    }
                }
                """;
        var request = LombokIngestionTest.recovery(TestInputs.request(source));
        var unit = StaticJavaParser.parse(source);
        var solver = new ExplicitImportTypeSolver();
        solver.observeUnit(unit);
        solver.materialize(Set.of("com.example.app.Sample"), new ResolutionEnvironment(request), false);

        var combined = new com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
                new com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(), solver);

        ResolvedReferenceTypeDeclaration checkedDecl = combined.solveType("ext.missing.CustomCheckedException");
        ResolvedReferenceTypeDeclaration secondDecl = combined.solveType("ext.missing.SecondException");
        ResolvedReferenceTypeDeclaration resDecl = combined.solveType("ext.missing.MissingResource");
        ResolvedReferenceTypeDeclaration batchDecl = combined.solveType("ext.missing.CustomBatch");
        ResolvedReferenceTypeDeclaration clientDecl = combined.solveType("ext.missing.OpaqueClient");

        assertTrue(checkedDecl.getAncestors().stream().anyMatch(a -> "java.lang.Throwable".equals(a.getQualifiedName())));
        assertTrue(secondDecl.getAncestors().stream().anyMatch(a -> "java.lang.Throwable".equals(a.getQualifiedName())));
        assertTrue(resDecl.getAncestors().stream().anyMatch(a -> "java.lang.AutoCloseable".equals(a.getQualifiedName())));
        assertTrue(batchDecl.getAncestors().stream().anyMatch(a -> "java.lang.Iterable".equals(a.getQualifiedName())));

        assertTrue(((MethodResolutionCapability) resDecl).solveMethod("close", List.of(), false).isSolved());
        assertTrue(((MethodResolutionCapability) checkedDecl).solveMethod("getMessage", List.of(), false).isSolved());
        assertTrue(((MethodResolutionCapability) batchDecl).solveMethod("iterator", List.of(), false).isSolved());

        // Non-final Object methods on opaque external types must NEVER falsely resolve to java.lang.Object
        assertFalse(((MethodResolutionCapability) clientDecl).solveMethod("toString", List.of(), false).isSolved());
        assertFalse(((MethodResolutionCapability) clientDecl).solveMethod("hashCode", List.of(), false).isSolved());
        assertFalse(clientDecl.getAllMethods().stream().map(MethodUsage::getName).collect(Collectors.toSet()).contains("toString"));
        // JLS final Object methods remain sound
        assertTrue(((MethodResolutionCapability) clientDecl).solveMethod("getClass", List.of(), false).isSolved());
    }

    @Test
    void jlsSupertypeHintsSurviveIncrementalCacheSerializationAndReplay() {
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/jls-hints-cache.git");
        var mod = ModuleDescriptor.create(repo, "mod", "mod");
        var files = new LinkedHashMap<String, String>();
        files.put("com/example/Worker.java", """
                package com.example;
                import ext.missing.ExternalFault;
                import ext.missing.ExternalStreamResource;
                import ext.missing.ExternalPage;
                public class Worker {
                    public void work(ExternalPage page) {
                        try (ExternalStreamResource r = new ExternalStreamResource()) {
                            for (Object o : page) {
                                if (o == null) break;
                            }
                            r.toString();
                        } catch (ExternalFault err) {
                            err.getMessage();
                        }
                    }
                }
                """);
        files.put("com/example/Helper.java", """
                package com.example;
                public class Helper {
                    public int ping() { return 1; }
                }
                """);
        var req1 = recoveryRequest(repo, mod, files);
        var files2 = new LinkedHashMap<>(files);
        files2.put("com/example/Helper.java", """
                package com.example;
                public class Helper {
                    public int ping() { return 2; }
                }
                """);
        var req2 = recoveryRequest(repo, mod, files2);

        ModuleIncrementalCache.clearInMemoryCache();
        ModuleIncrementalCache.configureDiskDirectory(tempDir.resolve("cache"));
        try {
            var frontend = new JavaParserFrontend();
            FrontendResult cold1 = frontend.analyze(req1);

            ModuleIncrementalCache.clearInMemoryCache();
            FrontendResult warmIncremental = frontend.analyze(req2);

            String prev = System.getProperty("evo.incremental.disabled");
            FrontendResult coldEdited;
            try {
                System.setProperty("evo.incremental.disabled", "true");
                coldEdited = frontend.analyze(req2);
            } finally {
                if (prev == null) System.clearProperty("evo.incremental.disabled");
                else System.setProperty("evo.incremental.disabled", prev);
            }
            assertEquals(CanonicalJson.write(coldEdited), CanonicalJson.write(warmIncremental));
            assertEquals(0L, cold1.observations().stream()
                    .filter(o -> o.category().value().equals("java.calls")
                            && o.reference().contains("r.toString")
                            && o.attribution() == SemanticStatus.RESOLVED)
                    .count());
        } finally {
            ModuleIncrementalCache.clearInMemoryCache();
            ModuleIncrementalCache.configureDiskDirectory(null);
        }
    }

    private static FrontendRequest recoveryRequest(
            RepositoryIdentity repo, ModuleDescriptor mod, Map<String, String> files) {
        var plat = TestInputs.request("class Stub {}").platform();
        var sources = new ArrayList<SourceInput>();
        var docs = new ArrayList<SourceDocument>();
        var snapFiles = new ArrayList<SnapshotFile>();
        for (var e : new TreeMap<>(files).entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var doc = SourceDocument.create(repo, mod, e.getKey(), ContentDigest.sha256(bytes), SourceClassification.MAIN);
            docs.add(doc);
            snapFiles.add(SnapshotFile.from(doc));
            sources.add(new SourceInput(doc, bytes));
        }
        var snapshot = RepositorySnapshot.create(repo, Optional.empty(), false, snapFiles, docs);
        var plan = FrontendPlan.legacy();
        var options = new TreeMap<>(FrontendRequest.options(plan, mod.identity(), SourceClassification.MAIN,
                sources.stream().map(SourceInput::document).toList(), plat, List.of()));
        options.put(FrontendRequest.RESOLUTION_MODE, FrontendRequest.SOURCE_RECOVERY);
        var comp = new ManifestComponent(new VersionedIdentifier("test.explicit", "1"), ContentDigest.sha256Utf8("v1"));
        var manifest = AnalysisManifest.create(
                new VersionedIdentifier("analysis.manifest", "1"),
                snapshot,
                List.of(mod),
                List.of(plat.entry()),
                AnalysisConfiguration.create(new VersionedIdentifier("analysis.configuration", "1"), options),
                comp, comp, comp);
        return new FrontendRequest(manifest, mod.identity(), SourceClassification.MAIN, plan,
                sources, plat, List.of(), List.of());
    }
}
