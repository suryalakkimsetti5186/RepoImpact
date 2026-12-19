package com.repoimpact.exec;

import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestKind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The bridge from Phase 5 to execution: which discovered tests are to be run. UNMAPPED tests and disabled tests are never included. */
public final class SelectedTests {

    private SelectedTests() {
    }

    /**
     * @param includeOptional also run the LOW-confidence candidates (Phase 5 conservative mode); default is SELECTED only
     */
    public static List<SelectedTest> from(TestImpactReport report, boolean includeOptional) {
        Map<String, DiscoveredTest> byId = new LinkedHashMap<>();
        for (DiscoveredTest t : report.tests()) {
            byId.put(t.testId(), t);
        }
        List<SelectedTest> out = new ArrayList<>();
        for (TestImpact i : report.impacts()) {
            boolean wanted = i.recommendation() == Recommendation.SELECTED
                    || includeOptional && i.recommendation() == Recommendation.OPTIONAL;
            DiscoveredTest t = byId.get(i.testId());
            if (!wanted || t == null || t.disabled()) {
                continue;
            }
            out.add(new SelectedTest(t.testId(), t.className(), t.packageName(), t.methodName(), t.file(),
                    t.kind() != TestKind.STANDARD));
        }
        return List.copyOf(out);
    }
}
