package com.evolution.analysis.graph;

import com.evolution.analysis.contract.common.ContentDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GraphProjectionStoreIndexTest {
    private static KnowledgeGraph.Node node(String key, String kind) {
        String id = ContentDigest.sha256Utf8("id:" + key + ":" + kind).value();
        String ctx = ContentDigest.sha256Utf8("ctx:" + key).value();
        ContentDigest ev = ContentDigest.sha256Utf8("ev:" + key);
        return new KnowledgeGraph.Node(id, ctx, kind, List.of(ev));
    }

    private static List<String> keysForKinds(GraphProjectionStore store, Set<String> kinds) {
        var ids = new ArrayList<String>();
        for (KnowledgeGraph.Node n : store.valuesByKind("nodes", kinds, KnowledgeGraph.Node.class::cast, KnowledgeGraph.Node::kind)) {
            ids.add(n.identity());
        }
        return ids;
    }

    @Test
    void secondaryKindIndexMatchesPrimaryMapThroughPutOverwriteRemoveAndClear() {
        GraphProjectionStore store = GraphProjectionStore.memory();
        Map<String, KnowledgeGraph.Node> nodes = store.records("nodes", KnowledgeGraph.Node.class::cast);

        var nC = node("c", "TYPE");
        var nA = node("a", "TYPE");
        var nB = node("b", "METHOD");
        var nD = node("d", "ANNOTATION");

        // Insert out of sorted key order; canonical iteration order must still follow TreeMap keys ("a" < "b" < "c" < "d").
        nodes.put("c", nC);
        nodes.put("a", nA);
        nodes.put("b", nB);
        nodes.put("d", nD);

        assertEquals(List.of(nA.identity(), nC.identity()), keysForKinds(store, Set.of("TYPE")));
        assertEquals(List.of(nA.identity(), nB.identity(), nC.identity()),
                keysForKinds(store, Set.of("METHOD", "TYPE")));
        assertEquals(List.of(), keysForKinds(store, Set.of()));
        assertEquals(List.of(), keysForKinds(store, Set.of("MISSING")));

        // Overwrite key "c" with different kind; old kind bucket must stop returning nC.
        var nCReplaced = node("c", "METHOD");
        nodes.put("c", nCReplaced);
        assertEquals(List.of(nA.identity()), keysForKinds(store, Set.of("TYPE")));
        assertEquals(List.of(nB.identity(), nCReplaced.identity()), keysForKinds(store, Set.of("METHOD")));

        // Direct removal and iterator removal must both update the secondary kind index.
        nodes.remove("a");
        assertEquals(List.of(), keysForKinds(store, Set.of("TYPE")));

        var it = nodes.entrySet().iterator();
        while (it.hasNext()) {
            if ("b".equals(it.next().getKey())) {
                it.remove();
            }
        }
        assertEquals(List.of(nCReplaced.identity()), keysForKinds(store, Set.of("METHOD")));

        // Clear resets all buckets cleanly.
        nodes.clear();
        assertEquals(List.of(), keysForKinds(store, Set.of("TYPE", "METHOD", "ANNOTATION")));

        // Verify valuesByKind never invokes decode() when Node objects are already stored in memory()
        nodes.put("node-a", nA);
        var codecTypes = new ArrayList<String>();
        for (KnowledgeGraph.Node n : store.valuesByKind("nodes", Set.of("TYPE"), GraphSnapshotCodec::node, KnowledgeGraph.Node::kind)) {
            codecTypes.add(n.identity());
        }
        assertEquals(List.of(nA.identity()), codecTypes);
    }

    @Test
    void unindexedFallbackStillReturnsFilteredValuesWhenNonNodeValuesPresent() {
        GraphProjectionStore store = GraphProjectionStore.memory();
        Map<String, Object> mixed = store.records("mixed", Object.class::cast);
        var n1 = node("1", "TYPE");
        mixed.put("1", n1);
        mixed.put("2", Map.of("kind", "CUSTOM_KIND", "id", "2"));

        var types = new ArrayList<String>();
        for (Object obj : store.valuesByKind("mixed", Set.of("TYPE"), Object.class::cast,
                o -> o instanceof KnowledgeGraph.Node n ? n.kind() : String.valueOf(((Map<?, ?>) o).get("kind")))) {
            types.add(((KnowledgeGraph.Node) obj).identity());
        }
        assertEquals(List.of(n1.identity()), types);
    }
}
