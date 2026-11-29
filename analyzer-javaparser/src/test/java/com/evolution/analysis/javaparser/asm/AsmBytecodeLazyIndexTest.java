package com.evolution.analysis.javaparser.asm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AsmBytecodeLazyIndexTest {
    @TempDir Path tempDir;

    @Test
    void compactArchiveDefersClassParsingUntilLookupAndParsesModuleInfoEagerly() throws Exception {
        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(srcDir.resolve("com/example"));
        Files.createDirectories(outDir);

        Path moduleInfo = srcDir.resolve("module-info.java");
        Path goodJava = srcDir.resolve("com/example/Good.java");
        Files.writeString(moduleInfo, "module com.example.lazy { exports com.example; }\n", StandardCharsets.UTF_8);
        Files.writeString(goodJava, "package com.example; public final class Good { public String greet() { return \"hi\"; } }\n", StandardCharsets.UTF_8);

        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            boolean ok = compiler.getTask(null, fm, diagnostics,
                    List.of("--release", "21", "-proc:none", "-d", outDir.toString()),
                    null, fm.getJavaFileObjectsFromPaths(List.of(moduleInfo, goodJava))).call();
            assertTrue(ok, () -> "javac failed: " + diagnostics.getDiagnostics());
        }

        byte[] moduleBytes = Files.readAllBytes(outDir.resolve("module-info.class"));
        byte[] goodBytes = Files.readAllBytes(outDir.resolve("com/example/Good.class"));
        byte[] corruptBrokenBytes = new byte[]{0x00, 0x01, 0x02, 0x03};

        var compactEntries = new LinkedHashMap<String, byte[]>();
        compactEntries.put("module-info.class", moduleBytes);
        compactEntries.put("com/example/Good.class", goodBytes);
        compactEntries.put("com/example/Broken.class", corruptBrokenBytes);

        var entryToPhysical = new LinkedHashMap<String, String>();
        entryToPhysical.put("module-info.class", "module-info.class");
        entryToPhysical.put("com/example/Good.class", "com/example/Good.class");
        entryToPhysical.put("com/example/Broken.class", "com/example/Broken.class");

        // Building index must NOT eagerly fail or waste work parsing class stubs other than module-info.
        AsmBytecodeIndex index = AsmBytecodeIndex.fromCompactArchiveEntries(
                tempDir.resolve("lazy.jar"), compactEntries, entryToPhysical, Optional.empty());

        var modExports = index.moduleToExportedPackages();
        assertTrue(modExports.isPresent());
        assertEquals("com.example.lazy", modExports.orElseThrow().a);
        assertEquals(List.of("com.example"), modExports.orElseThrow().b);

        assertEquals("com.example.Good", index.knownClasses().get("com.example.Good"));
        assertEquals("com.example.Broken", index.knownClasses().get("com.example.Broken"));

        // Lazy parse of Good succeeds and is cached across calls.
        AsmClassStub firstStub = index.loadStub("com.example.Good").orElseThrow();
        AsmClassStub secondStub = index.loadStub("com.example.Good").orElseThrow();
        assertSame(firstStub, secondStub);
        assertEquals("com.example.Good", firstStub.qualifiedName());

        // Lazy parse of corrupt entry degrades to Optional.empty() safely without throwing.
        assertTrue(index.loadStub("com.example.Broken").isEmpty());
    }
}
