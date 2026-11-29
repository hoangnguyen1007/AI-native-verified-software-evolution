package com.evolution.backend.analysis;

import java.util.Locale;

/**
 * Explicit analysis execution profile.
 * FULL preserves 100% bit-for-bit canonical deep evidence.
 * FAST_ARCHITECTURE skips intra-method micro-syntax and raw source base64 bloat
 * while preserving full architectural structure, Spring wiring, routes, cross-module dependencies,
 * policy evaluation, metrics, and explicit scope provenance.
 * SYNTAX_FAST runs 2-pass Tree-Sitter/polyglot structural + config indexing only (skipping JDK/Maven/JavaParser).
 * TOPOLOGY_FAST runs declarative/syntax polyglot topology projection only (skipping JDK/Maven/JavaParser/Spring SAT).
 */
public enum AnalysisMode {
    FULL,
    FAST_ARCHITECTURE,
    SYNTAX_FAST,
    TOPOLOGY_FAST;

    public static AnalysisMode parse(String value) {
        if (value == null || value.isBlank()) return FULL;
        return switch (value.trim().toUpperCase(Locale.ROOT).replace('-', '_')) {
            case "FULL", "FULL_SEMANTIC", "DEEP", "COMPLETE" -> FULL;
            case "FAST", "FAST_ARCHITECTURE", "TURBO" -> FAST_ARCHITECTURE;
            case "SYNTAX_FAST", "SYNTAXFAST" -> SYNTAX_FAST;
            case "TOPOLOGY_FAST", "TOPOLOGYFAST" -> TOPOLOGY_FAST;
            default -> throw new IllegalArgumentException("Unsupported analysis mode: " + value);
        };
    }

    public boolean isFastArchitecture() {
        return this != FULL;
    }

    public boolean isSyntaxFast() {
        return this == SYNTAX_FAST;
    }

    public boolean isTopologyFast() {
        return this == TOPOLOGY_FAST;
    }

    public boolean skipsJavaSemanticAnalysis() {
        return this == SYNTAX_FAST || this == TOPOLOGY_FAST;
    }
}
