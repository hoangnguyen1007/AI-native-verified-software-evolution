package com.evolution.benchmark.frontend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

final class FrontendSupport {
    private static final ConcurrentHashMap<String, Boolean> JDK_TYPE_CACHE = new ConcurrentHashMap<>();

    private FrontendSupport() { }

    static List<Path> javaFiles(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".java")).sorted().toList();
        } catch (IOException exception) {
            throw new IllegalArgumentException("cannot enumerate Java files", exception);
        }
    }

    static TargetOrigin origin(String qualifiedName) {
        return origin(qualifiedName, Set.of());
    }

    static TargetOrigin origin(String typeOrSignature, Set<String> projectTypeFqns) {
        String declaring = extractDeclaringTypeFqn(typeOrSignature);
        if (!declaring.isEmpty() && projectTypeFqns.contains(declaring)) {
            return TargetOrigin.PROJECT;
        }
        if (isJdkType(declaring)) {
            return TargetOrigin.JDK;
        }
        return TargetOrigin.DEPENDENCY;
    }

    static String extractDeclaringTypeFqn(String typeOrSignature) {
        if (typeOrSignature == null || typeOrSignature.isBlank()) {
            return "";
        }
        String candidate = typeOrSignature.trim();
        int paren = candidate.indexOf('(');
        if (paren >= 0) {
            candidate = candidate.substring(0, paren);
            int lastDot = candidate.lastIndexOf('.');
            if (lastDot > 0) {
                candidate = candidate.substring(0, lastDot);
            }
        }
        return candidate.replace('$', '.');
    }

    static boolean isJdkType(String typeFqn) {
        if (typeFqn == null || typeFqn.isBlank() || !typeFqn.contains(".")) {
            return false;
        }
        String normalized = typeFqn.replace('$', '.');
        return JDK_TYPE_CACHE.computeIfAbsent(normalized, FrontendSupport::checkPlatformJdkType);
    }

    private static boolean checkPlatformJdkType(String normalizedFqn) {
        ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();
        String binaryName = normalizedFqn;
        while (true) {
            try {
                Class.forName(binaryName, false, platformLoader);
                return true;
            } catch (ClassNotFoundException ignored) {
                int lastDot = binaryName.lastIndexOf('.');
                if (lastDot < 0) {
                    return false;
                }
                binaryName = binaryName.substring(0, lastDot) + '$' + binaryName.substring(lastDot + 1);
            } catch (LinkageError ignored) {
                return false;
            }
        }
    }

    static Span uniqueTextSpan(String source, String text) {
        int start = source.indexOf(text);
        if (start < 0 || source.indexOf(text, start + 1) >= 0) {
            throw new IllegalArgumentException("lossless text cannot be uniquely located without parser offsets: " + text);
        }
        int startLine = 1;
        int startColumn = 1;
        for (int i = 0; i < start; i++) {
            if (source.charAt(i) == '\n') { startLine++; startColumn = 1; } else { startColumn++; }
        }
        int end = start + text.length();
        int endLine = startLine;
        int endColumn = startColumn;
        for (int i = start; i < end; i++) {
            if (source.charAt(i) == '\n') { endLine++; endColumn = 1; } else { endColumn++; }
        }
        return new Span(startLine, startColumn, endLine, endColumn);
    }
}
