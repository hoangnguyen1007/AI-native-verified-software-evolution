package com.evolution.analysis.evidence;

import static org.junit.jupiter.api.Assertions.*;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.common.VersionedIdentifier;
import com.evolution.analysis.contract.identity.RepositoryIdentity;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.identity.SourceDocumentIdentity;
import com.evolution.analysis.contract.source.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CapabilityGapCoalescerTest {
    private static final RepositoryIdentity REPO =
            RepositoryIdentity.fromCanonicalCoordinate("https://example.test/coalescer.git");
    private static final SnapshotIdentity SNAPSHOT =
            SnapshotIdentity.from(REPO, ContentDigest.sha256Utf8("coalescer-test-snapshot"));
    private static final EvidenceContext CONTEXT = EvidenceContext.forSnapshot(SNAPSHOT);

    @Test
    void smallListsPassThroughUnchanged() {
        List<CapabilityGapRecord> input = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            input.add(sampleGap("provider.a", "spring.condition", "OPAQUE_CONDITION", i));
        }
        List<CapabilityGapRecord> out = CapabilityGapCoalescer.coalesce(input);
        assertEquals(input.size(), out.size());
        assertEquals(Set.copyOf(input), Set.copyOf(out));
    }

    @Test
    void repetitiveGapsCoalesceDeterministicallyBelowCapWithProvenance() {
        List<CapabilityGapRecord> input = new ArrayList<>();
        for (int r = 0; r < 5; r++) {
            for (int i = 0; i < 400; i++) {
                input.add(sampleGap("provider." + r, "category." + r, "REASON_" + r, i));
            }
        }
        List<CapabilityGapRecord> first = CapabilityGapCoalescer.coalesce(input);
        List<CapabilityGapRecord> second = CapabilityGapCoalescer.coalesce(input.reversed());

        assertTrue(first.size() <= 5 * CapabilityGapCoalescer.DEFAULT_MAX_PER_REASON,
                "Expected <= 50 coalesced gaps, got " + first.size());
        assertTrue(first.size() < 500);
        assertEquals(first, second, "Coalescing must be bit-identical regardless of input order");

        Set<String> reasons = first.stream().map(CapabilityGapRecord::reasonCode).collect(Collectors.toSet());
        assertEquals(Set.of("REASON_0", "REASON_1", "REASON_2", "REASON_3", "REASON_4"), reasons);
        assertTrue(first.stream().anyMatch(g -> g.limitations().stream()
                .anyMatch(note -> note.contains("Coalesced 391 occurrences"))));
    }

    @Test
    void manyDistinctReasonsRespectHardTotalCeilingUnder500() {
        List<CapabilityGapRecord> input = new ArrayList<>();
        for (int r = 0; r < 500; r++) {
            for (int i = 0; i < 2; i++) {
                input.add(sampleGap("provider.p" + r, "cat.c" + r, "REASON_" + r, i));
            }
        }
        List<CapabilityGapRecord> out = CapabilityGapCoalescer.coalesce(input);
        assertTrue(out.size() <= CapabilityGapCoalescer.DEFAULT_MAX_TOTAL,
                "Expected <= " + CapabilityGapCoalescer.DEFAULT_MAX_TOTAL + ", got " + out.size());
        assertTrue(out.size() < 500);
    }

    private static CapabilityGapRecord sampleGap(String providerId, String category, String reason, int index) {
        VersionedIdentifier provider = new VersionedIdentifier(providerId, "v1");
        ContentDigest artifact = ContentDigest.sha256Utf8(providerId + ":" + category + ":" + reason + ":" + index);
        ProviderObservationReference obs = ProviderObservationReference.create(
                provider, category, artifact, ContentDigest.sha256Utf8("obs:" + index));
        EvidenceSubject subject = new EvidenceSubject(EvidenceSubject.Kind.ENTITY, "subject-" + reason + "-" + index);
        SourceDocumentIdentity doc = SourceDocumentIdentity.from(REPO, "src/Main" + (index % 5) + ".java");
        SourceSpan span = new SourceSpan(doc, index + 1, 1, index + 1, 10);
        EvidenceRequirement req = new EvidenceRequirement(
                EvidenceRequirement.Kind.DEPENDENCY_ARTIFACT,
                "resolve.sample",
                List.of(subject),
                EvidenceRequirement.AuthorizationClass.PASSIVE,
                List.of("Sample requirement"));
        return CapabilityGapRecord.create(
                CONTEXT,
                provider,
                category,
                reason,
                subject,
                List.of(span),
                List.of(obs),
                List.of(req),
                List.of(),
                List.of(new AffectedOutput(AffectedOutput.Kind.ANALYSIS_COVERAGE, category)),
                List.of(),
                List.of(),
                List.of("Sample gap limitation"));
    }
}
