package com.repoimpact.tia;

import java.util.List;
import java.util.Map;

/**
 * Module 2 output: for every test, where its code enters the production code.
 *
 * @param byTestId keyed by {@link DiscoveredTest#testId()}
 */
public record TestMappings(Map<String, TestMapping> byTestId) {

    /**
     * @param boundaries   production methods the test reaches directly, each at the best confidence available
     * @param testSideRank per test-side node reachable from the test (itself, helpers, setup code): the best
     *                     confidence rank (0 CONFIRMED, 1 INFERRED, 2 UNKNOWN) of a path to it
     * @param testSidePath per test-side node: that path, starting at the test method or the fixture it came from
     */
    public record TestMapping(
            DiscoveredTest test,
            List<Boundary> boundaries,
            Map<String, Integer> testSideRank,
            Map<String, List<String>> testSidePath) {
    }

    /**
     * @param rank 0 when every edge on the way is CONFIRMED, 1 when an INFERRED edge is involved, 2 for UNKNOWN
     * @param path test-side nodes from the entry point to the one that calls {@code productionId}
     */
    public record Boundary(String productionId, int rank, MappingStrategy strategy, List<String> path) {

        public List<String> fullPath() {
            List<String> full = new java.util.ArrayList<>(path);
            full.add(productionId);
            return full;
        }
    }

    public List<TestDependency> dependencies() {
        List<TestDependency> out = new java.util.ArrayList<>();
        for (TestMapping m : byTestId.values()) {
            for (Boundary b : m.boundaries()) {
                out.add(new TestDependency(m.test().testId(), b.productionId(),
                        com.repoimpact.model.Confidence.values()[b.rank()], b.strategy(), b.fullPath()));
            }
        }
        return out;
    }
}
