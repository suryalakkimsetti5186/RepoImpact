package com.repoimpact.tia;

import java.util.List;

/**
 * Why one test is, or may be, affected.
 *
 * @param distance number of calls from the test to the changed method (0 when the test itself changed)
 * @param path     the call path: test method, helpers, production methods, down to the changed method
 */
public record TestImpact(
        String testId,
        ImpactType impactType,
        TestConfidence confidence,
        String reason,
        Recommendation recommendation,
        int distance,
        List<String> path) {
}
