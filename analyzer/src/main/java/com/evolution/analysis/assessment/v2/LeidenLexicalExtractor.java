package com.evolution.analysis.assessment.v2;

import com.evolution.analysis.graph.GraphEvidence;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;

import java.util.*;

/**
 * Pure read-only extractor of bounded per-entity lexical bags (type, package/module, methods,
 * parameters, fields, annotations, and doc comments) from {@link KnowledgeGraph} evidence
 * ({@code I2}/{@code I4}: zero graph mutation, deterministic ordering, bounded size).
 */
public final class LeidenLexicalExtractor {

    public static final int MAX_LEXICAL_CHARS_PER_ENTITY = 1024;

    private static final Set<String> CONTAINMENT_EDGE_KINDS = Set.of(
            "graph.contains",
            "graph.declares",
            "java.declares",
            "polyglot.declares",
            "syntax.declares"
    );

    private static final List<String> LEXICAL_FIELD_KEYS = List.of(
            "spelling",
            "qualifiedName",
            "name",
            "label",
            "packageName",
            "moduleName",
            "returnType",
            "fieldType",
            "type",
            "annotations",
            "parameterNames",
            "parameterTypes",
            "javadoc",
            "comment",
            "doc",
            "summary",
            "path"
    );

    private LeidenLexicalExtractor() {}

    /**
     * Extracts deterministic, bounded lexical text per entity identity within {@code context}.
     */
    public static Map<String, String> extract(KnowledgeGraph graph, String context) {
        return extract(graph, context, Set.of());
    }

    /**
     * Extracts deterministic, bounded lexical text for entities in {@code allowedEntityIds}
     * (or all entities in {@code context} when {@code allowedEntityIds} is empty).
     */
    public static Map<String, String> extract(
            KnowledgeGraph graph,
            String context,
            Collection<String> allowedEntityIds) {
        if (graph == null) {
            return Map.of();
        }
        var allowed = (allowedEntityIds == null || allowedEntityIds.isEmpty())
                ? Set.<String>of()
                : new HashSet<>(allowedEntityIds);
        var evidenceCache = new HashMap<String, Map<String, Object>>();
        var perNodeTokens = new TreeMap<String, LinkedHashSet<String>>();

        List<KnowledgeGraph.Node> nodes = (context == null || context.isBlank())
                ? graph.nodes()
                : graph.nodes(context);
        for (var node : nodes) {
            var tokens = new LinkedHashSet<String>();
            for (var ref : node.evidence()) {
                GraphEvidence ev = graph.evidence(ref).orElse(null);
                if (ev == null) continue;
                var payload = parseEvidence(ev, evidenceCache);
                collectPayloadTokens(payload, tokens);
            }
            if (!tokens.isEmpty()) {
                perNodeTokens.put(node.identity(), tokens);
            }
        }

        // Fold contained member signatures/annotations/doc comments up into owning project types/units
        var aggregated = new TreeMap<String, LinkedHashSet<String>>();
        for (var entry : perNodeTokens.entrySet()) {
            if (allowed.isEmpty() || allowed.contains(entry.getKey())) {
                aggregated.put(entry.getKey(), new LinkedHashSet<>(entry.getValue()));
            }
        }

        List<KnowledgeGraph.Edge> edges = (context == null || context.isBlank())
                ? graph.edges()
                : graph.edges(context);
        for (var edge : edges) {
            if (!CONTAINMENT_EDGE_KINDS.contains(edge.kind())) continue;
            String parentId = edge.source();
            if (!allowed.isEmpty() && !allowed.contains(parentId)) continue;
            var parentBag = aggregated.computeIfAbsent(parentId, ignored -> new LinkedHashSet<>());
            for (String childId : edge.target().identities()) {
                var childTokens = perNodeTokens.get(childId);
                if (childTokens != null) {
                    parentBag.addAll(childTokens);
                }
            }
        }

        var result = new TreeMap<String, String>();
        for (var entry : aggregated.entrySet()) {
            String joined = joinBounded(entry.getValue(), MAX_LEXICAL_CHARS_PER_ENTITY);
            if (!joined.isEmpty()) {
                result.put(entry.getKey(), joined);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static void collectPayloadTokens(Map<String, Object> payload, Set<String> out) {
        if (payload == null || payload.isEmpty()) return;
        for (String key : LEXICAL_FIELD_KEYS) {
            appendObjectValue(payload.get(key), out);
        }
        if (payload.get("entity") instanceof Map<?, ?> entMap) {
            var ent = GraphJson.object(entMap);
            appendObjectValue(ent.get("canonicalName"), out);
            appendObjectValue(ent.get("kind"), out);
        }
        if (payload.get("fact") instanceof Map<?, ?> factMap) {
            var fact = GraphJson.object(factMap);
            appendObjectValue(fact.get("name"), out);
            if (fact.get("attributes") instanceof Map<?, ?> attrsMap) {
                var attrs = GraphJson.object(attrsMap);
                for (String key : LEXICAL_FIELD_KEYS) {
                    appendObjectValue(attrs.get(key), out);
                }
            }
        }
    }

    private static void appendObjectValue(Object val, Set<String> out) {
        if (val == null) return;
        if (val instanceof String s) {
            String trimmed = s.strip();
            if (!trimmed.isEmpty() && !trimmed.startsWith("sha256:")) {
                out.add(trimmed);
            }
        } else if (val instanceof Collection<?> col) {
            for (Object item : col) {
                if (out.size() >= 128) break;
                appendObjectValue(item, out);
            }
        } else if (val instanceof Map<?, ?> m) {
            for (Object v : m.values()) {
                if (out.size() >= 128) break;
                appendObjectValue(v, out);
            }
        }
    }

    private static String joinBounded(Collection<String> chunks, int maxChars) {
        if (chunks == null || chunks.isEmpty()) return "";
        var sb = new StringBuilder(Math.min(maxChars, 256));
        for (String chunk : chunks) {
            if (chunk == null || chunk.isBlank()) continue;
            int need = sb.isEmpty() ? chunk.length() : chunk.length() + 1;
            if (sb.length() + need > maxChars) {
                int remaining = maxChars - sb.length() - (sb.isEmpty() ? 0 : 1);
                if (remaining > 3) {
                    if (!sb.isEmpty()) sb.append(' ');
                    sb.append(chunk, 0, remaining);
                }
                break;
            }
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(chunk);
        }
        return sb.toString().strip();
    }

    private static Map<String, Object> parseEvidence(
            GraphEvidence ev,
            Map<String, Map<String, Object>> cache) {
        String key = ev.identity().value();
        var cached = cache.get(key);
        if (cached != null) return cached;
        try {
            var parsed = GraphJson.object(
                    GraphJson.read(ev.canonicalJson(), new GraphJson.Limits(2_000_000, 64, 500_000)));
            if (cache.size() < 32_768) {
                cache.put(key, parsed);
            }
            return parsed;
        } catch (IllegalArgumentException malformed) {
            return Map.of();
        }
    }
}
