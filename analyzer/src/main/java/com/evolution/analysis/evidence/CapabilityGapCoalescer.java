package com.evolution.analysis.evidence;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.source.SourceSpan;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic I2/I3-preserving coalescer that prevents repetitive per-occurrence
 * capability gaps from inflating job ledgers and knowledge graphs beyond bounded limits.
 */
public final class CapabilityGapCoalescer {
    public static final int DEFAULT_MAX_PER_REASON = 10;
    public static final int DEFAULT_MAX_TOTAL = 350;
    private static final int MAX_SAMPLE_SPANS = 3;
    private static final int MAX_SAMPLE_REQUIREMENTS = 3;
    private static final int MAX_SAMPLE_OUTPUTS = 3;
    private static final int MAX_SAMPLE_SUBJECTS = 3;

    private record BucketKey(String providerId, String mechanismCategory, String reasonCode)
            implements Comparable<BucketKey> {
        @Override
        public int compareTo(BucketKey other) {
            int cmp = reasonCode.compareTo(other.reasonCode);
            if (cmp != 0) return cmp;
            cmp = mechanismCategory.compareTo(other.mechanismCategory);
            return cmp != 0 ? cmp : providerId.compareTo(other.providerId);
        }
    }

    public record ContextualGap(String context, CapabilityGapRecord gap) implements Comparable<ContextualGap> {
        public ContextualGap {
            context = Objects.requireNonNull(context, "context");
            gap = Objects.requireNonNull(gap, "gap");
        }

        @Override
        public int compareTo(ContextualGap other) {
            int cmp = context.compareTo(other.context);
            return cmp != 0 ? cmp : gap.compareTo(other.gap);
        }
    }

    private CapabilityGapCoalescer() {}

    public static List<CapabilityGapRecord> coalesce(Collection<CapabilityGapRecord> input) {
        return coalesce(input, DEFAULT_MAX_PER_REASON, DEFAULT_MAX_TOTAL);
    }

    public static List<CapabilityGapRecord> coalesce(
            Collection<CapabilityGapRecord> input, int maxPerReason, int maxTotal) {
        if (maxPerReason < 1 || maxTotal < 1) {
            throw new IllegalArgumentException("Positive coalescing limits required");
        }
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        var deduped = new TreeMap<CapabilityGapIdentity, CapabilityGapRecord>();
        for (CapabilityGapRecord gap : input) {
            if (gap != null) {
                deduped.putIfAbsent(gap.gapIdentity(), gap);
            }
        }
        if (deduped.isEmpty()) {
            return List.of();
        }
        var buckets = new TreeMap<BucketKey, List<CapabilityGapRecord>>();
        for (CapabilityGapRecord gap : deduped.values()) {
            buckets.computeIfAbsent(bucketKey(gap), ignored -> new ArrayList<>()).add(gap);
        }
        if (deduped.size() <= maxTotal && buckets.values().stream().allMatch(b -> b.size() <= maxPerReason)) {
            return List.copyOf(deduped.values());
        }

        int cap = computeEffectiveBucketCap(buckets.values(), maxPerReason, maxTotal);
        var result = new TreeMap<CapabilityGapIdentity, CapabilityGapRecord>();
        for (var entry : buckets.entrySet()) {
            List<CapabilityGapRecord> group = entry.getValue();
            if (group.size() <= cap) {
                for (CapabilityGapRecord gap : group) {
                    result.putIfAbsent(gap.gapIdentity(), gap);
                }
                continue;
            }
            var pinned = new ArrayList<CapabilityGapRecord>();
            var coalesceable = new ArrayList<CapabilityGapRecord>();
            for (CapabilityGapRecord gap : group) {
                if (!gap.acquisitionAttemptReferences().isEmpty()) {
                    pinned.add(gap);
                } else {
                    coalesceable.add(gap);
                }
            }
            int remainingBudget = Math.max(0, cap - pinned.size());
            if (pinned.size() > cap) {
                // Keep all attempt-referenced records when possible; total cap enforcement runs below if needed.
                pinned.forEach(gap -> result.putIfAbsent(gap.gapIdentity(), gap));
                if (!coalesceable.isEmpty()) {
                    CapabilityGapRecord agg = summarizeGroup(entry.getKey(), coalesceable);
                    result.putIfAbsent(agg.gapIdentity(), agg);
                }
            } else {
                pinned.forEach(gap -> result.putIfAbsent(gap.gapIdentity(), gap));
                if (coalesceable.size() <= remainingBudget) {
                    coalesceable.forEach(gap -> result.putIfAbsent(gap.gapIdentity(), gap));
                } else {
                    int keepVerbatim = Math.max(0, remainingBudget - 1);
                    for (int i = 0; i < keepVerbatim; i++) {
                        CapabilityGapRecord gap = coalesceable.get(i);
                        result.putIfAbsent(gap.gapIdentity(), gap);
                    }
                    List<CapabilityGapRecord> folded = coalesceable.subList(keepVerbatim, coalesceable.size());
                    CapabilityGapRecord agg = summarizeGroup(entry.getKey(), folded);
                    result.putIfAbsent(agg.gapIdentity(), agg);
                }
            }
        }

        if (result.size() <= maxTotal) {
            return List.copyOf(result.values());
        }
        return enforceHardCeiling(result.values(), maxTotal);
    }

    public static List<ContextualGap> coalesceByContext(Collection<ContextualGap> input) {
        return coalesceByContext(input, DEFAULT_MAX_PER_REASON, DEFAULT_MAX_TOTAL);
    }

    public static List<ContextualGap> coalesceByContext(
            Collection<ContextualGap> input, int maxPerReason, int maxTotal) {
        if (maxPerReason < 1 || maxTotal < 1) {
            throw new IllegalArgumentException("Positive coalescing limits required");
        }
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        var deduped = new TreeMap<String, ContextualGap>();
        for (ContextualGap entry : input) {
            if (entry != null) {
                deduped.putIfAbsent(entry.context() + "|" + entry.gap().gapIdentity().value(), entry);
            }
        }
        if (deduped.isEmpty()) {
            return List.of();
        }
        var byContextAndBucket = new TreeMap<String, List<ContextualGap>>();
        for (ContextualGap entry : deduped.values()) {
            String key = entry.context() + "|" + entry.gap().reasonCode() + "|"
                    + entry.gap().mechanismCategory() + "|" + entry.gap().detectingProvider().id();
            byContextAndBucket.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        if (deduped.size() <= maxTotal
                && byContextAndBucket.values().stream().allMatch(list -> list.size() <= maxPerReason)) {
            return List.copyOf(deduped.values());
        }

        int cap = computeEffectiveBucketCap(byContextAndBucket.values(), maxPerReason, maxTotal);
        var out = new ArrayList<ContextualGap>();
        for (var list : byContextAndBucket.values()) {
            if (list.size() <= cap) {
                out.addAll(list);
                continue;
            }
            String context = list.getFirst().context();
            var rawGaps = new ArrayList<CapabilityGapRecord>(list.size());
            for (ContextualGap cg : list) {
                rawGaps.add(cg.gap());
            }
            for (CapabilityGapRecord coalesced : coalesce(rawGaps, cap, Math.max(1, cap))) {
                out.add(new ContextualGap(context, coalesced));
            }
        }
        if (out.size() <= maxTotal) {
            out.sort(Comparator.naturalOrder());
            return List.copyOf(out);
        }
        // Group overflow across contexts by (context, reasonCode) with cap 1, then hard-cap to maxTotal.
        var byReason = new TreeMap<String, List<ContextualGap>>();
        for (ContextualGap cg : out) {
            byReason.computeIfAbsent(cg.gap().reasonCode() + "|" + cg.gap().mechanismCategory(), ignored -> new ArrayList<>())
                    .add(cg);
        }
        var reduced = new ArrayList<ContextualGap>(maxTotal);
        for (var group : byReason.values()) {
            if (reduced.size() >= maxTotal) break;
            if (group.size() == 1) {
                reduced.add(group.getFirst());
            } else {
                var gapsOnly = new ArrayList<CapabilityGapRecord>(group.size());
                for (ContextualGap cg : group) gapsOnly.add(cg.gap());
                CapabilityGapRecord merged = summarizeGroup(bucketKey(gapsOnly.getFirst()), gapsOnly);
                reduced.add(new ContextualGap(group.getFirst().context(), merged));
            }
        }
        if (reduced.size() > maxTotal) {
            reduced = new ArrayList<>(reduced.subList(0, maxTotal));
        }
        reduced.sort(Comparator.naturalOrder());
        return List.copyOf(reduced);
    }

    private static List<CapabilityGapRecord> enforceHardCeiling(
            Collection<CapabilityGapRecord> items, int maxTotal) {
        var byCategoryAndReason = new TreeMap<String, List<CapabilityGapRecord>>();
        for (CapabilityGapRecord gap : items) {
            String key = gap.reasonCode() + "|" + gap.mechanismCategory();
            byCategoryAndReason.computeIfAbsent(key, ignored -> new ArrayList<>()).add(gap);
        }
        var out = new TreeMap<CapabilityGapIdentity, CapabilityGapRecord>();
        for (var list : byCategoryAndReason.values()) {
            if (out.size() >= maxTotal) break;
            if (list.size() == 1) {
                CapabilityGapRecord single = list.getFirst();
                out.putIfAbsent(single.gapIdentity(), single);
            } else {
                CapabilityGapRecord merged = summarizeGroup(bucketKey(list.getFirst()), list);
                out.putIfAbsent(merged.gapIdentity(), merged);
            }
        }
        if (out.size() <= maxTotal) {
            return List.copyOf(out.values());
        }
        var bounded = new ArrayList<CapabilityGapRecord>(maxTotal);
        int i = 0;
        for (CapabilityGapRecord gap : out.values()) {
            if (i++ >= maxTotal) break;
            bounded.add(gap);
        }
        return List.copyOf(bounded);
    }

    private static <T> int computeEffectiveBucketCap(
            Collection<List<T>> groups, int maxPerReason, int maxTotal) {
        for (int cap = maxPerReason; cap >= 1; cap--) {
            long total = 0L;
            for (List<T> group : groups) {
                total += Math.min(group.size(), cap);
                if (total > maxTotal) break;
            }
            if (total <= maxTotal) {
                return cap;
            }
        }
        return 1;
    }

    private static BucketKey bucketKey(CapabilityGapRecord gap) {
        return new BucketKey(gap.detectingProvider().id(), gap.mechanismCategory(), gap.reasonCode());
    }

    private static CapabilityGapRecord summarizeGroup(BucketKey key, List<CapabilityGapRecord> folded) {
        var sorted = new ArrayList<>(folded);
        sorted.sort(Comparator.naturalOrder());
        CapabilityGapRecord first = sorted.getFirst();
        VersionedIdentifier provider = first.detectingProvider();

        var spans = new TreeSet<SourceSpan>();
        var reqs = new TreeSet<EvidenceRequirement>();
        var outputs = new TreeSet<AffectedOutput>();
        var attemptRefs = new TreeSet<AcquisitionAttemptRecord.Identity>();
        var sampleSubjects = new ArrayList<String>(MAX_SAMPLE_SUBJECTS);
        var hashInput = new StringBuilder();
        hashInput.append("coalesced:").append(provider.id()).append(':').append(provider.version())
                .append(':').append(key.mechanismCategory()).append(':').append(key.reasonCode())
                .append(':').append(sorted.size());
        for (CapabilityGapRecord g : sorted) {
            hashInput.append('|').append(g.gapIdentity().value());
            if (spans.size() < MAX_SAMPLE_SPANS) {
                for (SourceSpan span : g.sourceSpans()) {
                    if (spans.size() >= MAX_SAMPLE_SPANS) break;
                    spans.add(span);
                }
            }
            if (reqs.size() < MAX_SAMPLE_REQUIREMENTS) {
                for (EvidenceRequirement req : g.evidenceRequirements()) {
                    if (reqs.size() >= MAX_SAMPLE_REQUIREMENTS) break;
                    reqs.add(req);
                }
            }
            if (outputs.size() < MAX_SAMPLE_OUTPUTS) {
                for (AffectedOutput out : g.affectedOutputs()) {
                    if (outputs.size() >= MAX_SAMPLE_OUTPUTS) break;
                    outputs.add(out);
                }
            }
            attemptRefs.addAll(g.acquisitionAttemptReferences());
            if (sampleSubjects.size() < MAX_SAMPLE_SUBJECTS) {
                String id = g.subject().identity();
                if (!id.isBlank() && !sampleSubjects.contains(id)) {
                    sampleSubjects.add(id);
                }
            }
        }
        ContentDigest groupDigest = ContentDigest.sha256Utf8(hashInput.toString());
        ProviderObservationReference obs = ProviderObservationReference.create(
                provider,
                "evidence.coalesced-gap",
                first.observationReferences().getFirst().sourceResultIdentity(),
                groupDigest);
        EvidenceSubject subject = EvidenceSubject.observation(obs.identity());

        // Rewrite sample EvidenceRequirements to cite the coalesced observation subject if needed,
        // keeping requirement kind, question, authorizationClass, and criteria intact.
        var mergedReqs = new ArrayList<EvidenceRequirement>(reqs.size());
        for (EvidenceRequirement req : reqs) {
            mergedReqs.add(new EvidenceRequirement(
                    req.kind(),
                    req.question(),
                    List.of(subject),
                    req.authorizationClass(),
                    req.satisfactionCriteria()));
        }

        var limitations = new ArrayList<String>();
        limitations.add("Coalesced " + sorted.size() + " occurrences of " + key.reasonCode()
                + " (" + key.mechanismCategory() + "); closed denominator preserved.");
        if (!sampleSubjects.isEmpty()) {
            limitations.add("Sample subjects: " + String.join(", ", sampleSubjects));
        }

        return CapabilityGapRecord.create(
                first.catalog(),
                first.context(),
                provider,
                key.mechanismCategory(),
                key.reasonCode(),
                subject,
                List.copyOf(spans),
                List.of(obs),
                mergedReqs,
                List.of(),
                List.copyOf(outputs),
                List.copyOf(attemptRefs),
                List.of(),
                limitations);
    }
}
