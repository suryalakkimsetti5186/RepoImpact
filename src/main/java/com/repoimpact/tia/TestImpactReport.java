package com.repoimpact.tia;

import java.util.List;

/** Everything Phase 5 produces for one analysis run. */
public record TestImpactReport(
        List<DiscoveredTest> tests,
        List<TestDependency> dependencies,
        List<TestImpact> impacts,
        TestImpactSummary summary,
        List<String> warnings) {

    /** Shown with every recommendation: static analysis cannot prove that no other test is affected. */
    public static final String NOTICE = "Test selection is based on static analysis. It cannot prove that the tests"
            + " left out are unaffected, so selective mode is not guaranteed safe. Confidence describes the evidence"
            + " that a test is affected, not the chance that it fails.";
}
