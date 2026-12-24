package com.repoimpact.tia;

import java.util.Map;

/**
 * @param totalTests               executable (not disabled) tests
 * @param disabledTests            discovered tests that are {@code @Disabled} / {@code @Ignore}
 * @param changedMethods           methods added, modified or deleted by the change
 * @param affectedProductionMethods production methods reached by reverse traversal (any evidence level)
 * @param notAffected              mapped tests with no path to the change
 * @param reductionSelective       share of executable tests not run in selective mode (0..1)
 * @param reductionConservative    share not run in conservative mode (0..1)
 * @param analysisMillis           time the test-impact analysis took
 */
public record TestImpactSummary(
        int totalTests,
        int disabledTests,
        int changedMethods,
        int affectedProductionMethods,
        int selected,
        int optional,
        int unmapped,
        int notAffected,
        Map<String, Integer> byConfidence,
        Map<String, Integer> byImpactType,
        double reductionSelective,
        double reductionConservative,
        long analysisMillis) {

    public TestImpactSummary withAnalysisMillis(long millis) {
        return new TestImpactSummary(totalTests, disabledTests, changedMethods, affectedProductionMethods, selected,
                optional, unmapped, notAffected, byConfidence, byImpactType, reductionSelective, reductionConservative, millis);
    }
}
