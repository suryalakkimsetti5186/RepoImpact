package com.repoimpact.store;

import java.util.Locale;

/** The names under which leases are stored. One table serves runs and pull request comment locks. */
public final class LeaseKeys {

    private LeaseKeys() {
    }

    public static String analysis(long runId) {
        return "ANALYSIS:" + runId;
    }

    /** Test impact runs are identified by their analysis. */
    public static String testImpact(long analysisId) {
        return "TEST_IMPACT:" + analysisId;
    }

    public static String execution(long runId) {
        return "EXECUTION:" + runId;
    }

    public static String comment(String repository, int prNumber) {
        return "COMMENT:" + repository.toLowerCase(Locale.ROOT) + "#" + prNumber;
    }

    public static String of(WorkflowKind kind, long id) {
        return switch (kind) {
            case ANALYSIS -> analysis(id);
            case TEST_IMPACT -> testImpact(id);
            case EXECUTION -> execution(id);
        };
    }
}
