package com.repoimpact.tia;

import java.util.List;

/** Module 5: turns the ranked impacts into the list of tests to run. */
public final class TestSelector {

    private TestSelector() {
    }

    public static List<TestImpact> select(List<TestImpact> impacts, SelectionMode mode) {
        return impacts.stream()
                .filter(i -> i.recommendation() == Recommendation.SELECTED
                        || mode == SelectionMode.CONSERVATIVE && i.recommendation() == Recommendation.OPTIONAL)
                .toList();
    }
}
