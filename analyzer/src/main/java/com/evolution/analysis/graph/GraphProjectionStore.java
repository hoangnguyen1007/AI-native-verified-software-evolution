package com.evolution.analysis.graph;

import java.util.*;
import java.util.function.Function;

/** Request-local projection workspace. Maps preserve canonical key order and must support
 * bounded iteration while other maps are updated. Storage never chooses domain facts. */
public interface GraphProjectionStore {
    @FunctionalInterface interface Contribution { void project(GraphProjectionStore store) throws java.io.IOException; }

    <T> Map<String,T> records(String space, Function<Object,T> decode);

    default <T> Iterable<T> valuesByKind(String space, Set<String> kinds, Function<Object,T> decode, Function<T,String> kindExtractor) {
        Objects.requireNonNull(space); Objects.requireNonNull(kinds); Objects.requireNonNull(decode); Objects.requireNonNull(kindExtractor);
        if (kinds.isEmpty()) return List.of();
        return () -> records(space, decode).values().stream().filter(v -> kinds.contains(kindExtractor.apply(v))).iterator();
    }

    static GraphProjectionStore memory() {
        var spaces = new HashMap<String, KindIndexedTreeMap>();
        return new GraphProjectionStore() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Map<String, T> records(String space, Function<Object, T> decode) {
                return (Map<String, T>) (Map<String, ?>) spaces.computeIfAbsent(space, k -> new KindIndexedTreeMap());
            }

            @Override
            public <T> Iterable<T> valuesByKind(String space, Set<String> kinds, Function<Object, T> decode, Function<T, String> kindExtractor) {
                Objects.requireNonNull(space);
                Objects.requireNonNull(kinds);
                Objects.requireNonNull(decode);
                Objects.requireNonNull(kindExtractor);
                if (kinds.isEmpty()) return List.of();
                KindIndexedTreeMap map = spaces.get(space);
                if (map == null || map.isEmpty()) return List.of();
                if (!map.allValuesKindIndexed()) {
                    return GraphProjectionStore.super.valuesByKind(space, kinds, decode, kindExtractor);
                }
                List<Object> orderedValues = map.valuesForKinds(kinds);
                if (orderedValues.isEmpty()) return List.of();
                @SuppressWarnings("unchecked")
                List<T> typedValues = (List<T>) (List<?>) orderedValues;
                return () -> typedValues.stream()
                        .filter(v -> kinds.contains(kindExtractor.apply(v)))
                        .iterator();
            }
        };
    }

    /**
     * Canonical key-ordered in-memory map maintaining a secondary index by {@link KnowledgeGraph.Node#kind()}
     * and {@link KnowledgeGraph.Edge#kind()} so multi-pass projections avoid full-table scans.
     */
    final class KindIndexedTreeMap extends AbstractMap<String, Object> {
        private final TreeMap<String, Object> primary = new TreeMap<>();
        private final HashMap<String, TreeMap<String, Object>> byKind = new HashMap<>();
        private int unindexedCount = 0;

        boolean allValuesKindIndexed() {
            return unindexedCount == 0;
        }

        List<Object> valuesForKinds(Set<String> kinds) {
            if (kinds.size() == 1) {
                String only = kinds.iterator().next();
                TreeMap<String, Object> bucket = byKind.get(only);
                return bucket == null || bucket.isEmpty() ? List.of() : List.copyOf(bucket.values());
            }
            var merged = new TreeMap<String, Object>();
            for (String kind : kinds) {
                TreeMap<String, Object> bucket = byKind.get(kind);
                if (bucket != null && !bucket.isEmpty()) {
                    merged.putAll(bucket);
                }
            }
            return merged.isEmpty() ? List.of() : List.copyOf(merged.values());
        }

        @Override
        public int size() {
            return primary.size();
        }

        @Override
        public boolean isEmpty() {
            return primary.isEmpty();
        }

        @Override
        public boolean containsKey(Object key) {
            return primary.containsKey(key);
        }

        @Override
        public Object get(Object key) {
            return primary.get(key);
        }

        @Override
        public Object put(String key, Object value) {
            Object prev = primary.put(key, value);
            if (prev != null) {
                unindexValue(key, prev);
            }
            if (value != null) {
                indexValue(key, value);
            }
            return prev;
        }

        @Override
        public Object remove(Object key) {
            Object prev = primary.remove(key);
            if (prev != null && key instanceof String strKey) {
                unindexValue(strKey, prev);
            }
            return prev;
        }

        @Override
        public void clear() {
            primary.clear();
            byKind.clear();
            unindexedCount = 0;
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<String, Object>> iterator() {
                    Iterator<Entry<String, Object>> delegate = primary.entrySet().iterator();
                    return new Iterator<>() {
                        private Entry<String, Object> current;

                        @Override
                        public boolean hasNext() {
                            return delegate.hasNext();
                        }

                        @Override
                        public Entry<String, Object> next() {
                            current = delegate.next();
                            return current;
                        }

                        @Override
                        public void remove() {
                            if (current != null) {
                                unindexValue(current.getKey(), current.getValue());
                            }
                            delegate.remove();
                            current = null;
                        }
                    };
                }

                @Override
                public int size() {
                    return primary.size();
                }

                @Override
                public void clear() {
                    KindIndexedTreeMap.this.clear();
                }
            };
        }

        private void indexValue(String key, Object value) {
            String kind = extractIndexedKind(value);
            if (kind == null) {
                unindexedCount++;
                return;
            }
            byKind.computeIfAbsent(kind, k -> new TreeMap<>()).put(key, value);
        }

        private void unindexValue(String key, Object value) {
            String kind = extractIndexedKind(value);
            if (kind == null) {
                unindexedCount = Math.max(0, unindexedCount - 1);
                return;
            }
            TreeMap<String, Object> bucket = byKind.get(kind);
            if (bucket != null) {
                bucket.remove(key);
                if (bucket.isEmpty()) {
                    byKind.remove(kind);
                }
            }
        }

        private static String extractIndexedKind(Object value) {
            if (value instanceof KnowledgeGraph.Node node) {
                return node.kind();
            }
            if (value instanceof KnowledgeGraph.Edge edge) {
                return edge.kind();
            }
            return null;
        }
    }
}
