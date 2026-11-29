package com.evolution.analysis.query.projection;

import com.evolution.analysis.contract.semantic.TrustTier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrustTierPromotionGuardTest {
    @Test
    void passiveSyntheticTierNeverPromotesToCompilerOrSpringSatAndNeverOverridesAdvisory() {
        assertEquals(TrustTier.SYNTHETIC_GENERATED_PASSIVE,
                ContextGraphExtractor.combineTrustTier(TrustTier.COMPILER, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        assertEquals(TrustTier.SYNTHETIC_GENERATED_PASSIVE,
                ContextGraphExtractor.combineTrustTier(TrustTier.SPRING_SAT, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        assertEquals(TrustTier.SYNTHETIC_GENERATED_PASSIVE,
                ContextGraphExtractor.combineTrustTier(TrustTier.SOURCE_SYNTAX, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        assertEquals(TrustTier.SYNTHETIC_GENERATED_PASSIVE,
                ContextGraphExtractor.combineTrustTier(TrustTier.SYNTHETIC_GENERATED_PASSIVE, TrustTier.COMPILER));
        assertEquals(TrustTier.ADVISORY_UNVERIFIED,
                ContextGraphExtractor.combineTrustTier(TrustTier.SYNTHETIC_GENERATED_PASSIVE, TrustTier.ADVISORY_UNVERIFIED));
        assertEquals(TrustTier.ADVISORY_UNVERIFIED,
                ContextGraphExtractor.combineTrustTier(TrustTier.ADVISORY_UNVERIFIED, TrustTier.SYNTHETIC_GENERATED_PASSIVE));
    }
}
