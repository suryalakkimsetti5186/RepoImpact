package com.repoimpact.tia;

import com.repoimpact.model.Confidence;

import java.util.List;

/**
 * The first production method a test reaches on one path: the edge between the test side and the
 * production side. Methods further down are found through the production dependency graph.
 *
 * @param confidence the weakest edge between the test and the production method (CONFIRMED, INFERRED, UNKNOWN)
 * @param callPath   test method, any helper methods, then the production method
 */
public record TestDependency(
        String testId,
        String productionMethodId,
        Confidence confidence,
        MappingStrategy strategy,
        List<String> callPath) {
}
