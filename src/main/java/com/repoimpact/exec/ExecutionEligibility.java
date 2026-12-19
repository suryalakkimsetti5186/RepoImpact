package com.repoimpact.exec;

import java.util.Optional;

/**
 * The rules that decide whether a test execution may start, as a pure function of facts the caller has already
 * gathered. Every refusal has a stable code, so a refusal can be stored, shown and, later, recognised by recovery as
 * "deliberately not run" rather than "missing".
 *
 * <p>The order of the checks is part of the contract: the first failing rule decides.
 */
public final class ExecutionEligibility {

    public static final String EXECUTION_DISABLED = "EXECUTION_DISABLED";
    public static final String TEST_IMPACT_NOT_READY = "TEST_IMPACT_NOT_READY";
    public static final String TEST_IMPACT_STALE = "TEST_IMPACT_STALE";
    public static final String HEAD_REPOSITORY_UNKNOWN = "HEAD_REPOSITORY_UNKNOWN";
    public static final String FORK_PR_NOT_ALLOWED = "FORK_PR_NOT_ALLOWED";
    public static final String PUSH_EXECUTION_DISABLED = "PUSH_EXECUTION_DISABLED";
    public static final String NOTHING_SELECTED = "NOTHING_SELECTED";
    public static final String SUPERSEDED_BY_NEWER_ANALYSIS = "SUPERSEDED_BY_NEWER_ANALYSIS";
    public static final String QUEUE_FULL = "QUEUE_FULL";

    /** RUN: start it. NOT_READY: a prerequisite is still missing, nothing is recorded. DECLINE: a final decision not to run. */
    public enum Outcome { RUN, NOT_READY, DECLINE }

    /**
     * @param enabled              test execution is turned on for this server
     * @param pullRequest          the analysis belongs to a pull request (otherwise a push)
     * @param pushExecutionAllowed pushes may be executed (off by default; manual requests are not affected by 7.4b)
     * @param impactReady          the test impact result of the analysis is complete
     * @param impactHeadMatches    the test impact result belongs to the analysed head commit
     * @param headRepository       the repository the pull request's head lives in, empty when it cannot be confirmed
     * @param baseRepository       the repository the analysis belongs to
     * @param selectedTests        how many tests the impact result selects
     * @param superseded           a newer analysis of the same pull request exists
     * @param queueHasRoom         the execution queue can take one more run
     */
    public record Facts(boolean enabled, boolean pullRequest, boolean pushExecutionAllowed, boolean impactReady,
                        boolean impactHeadMatches, Optional<String> headRepository, String baseRepository,
                        int selectedTests, boolean superseded, boolean queueHasRoom) {
        public Facts {
            headRepository = headRepository == null ? Optional.empty() : headRepository;
        }
    }

    public record Decision(Outcome outcome, String code, String message) {
        public boolean run() {
            return outcome == Outcome.RUN;
        }

        /** The stored form, "CODE: text". */
        public String reason() {
            return code == null ? null : code + ": " + message;
        }
    }

    private static final Decision RUN = new Decision(Outcome.RUN, null, null);

    private ExecutionEligibility() {
    }

    public static Decision decide(Facts f) {
        if (!f.enabled()) {
            return decline(EXECUTION_DISABLED, "test execution is turned off on this server");
        }
        if (!f.impactReady()) {
            return new Decision(Outcome.NOT_READY, TEST_IMPACT_NOT_READY, "test impact analysis has not completed");
        }
        if (!f.impactHeadMatches()) {
            return new Decision(Outcome.NOT_READY, TEST_IMPACT_STALE,
                    "the test impact result is for a different commit than the analysed head");
        }
        if (f.pullRequest()) {
            String head = f.headRepository().orElse("");
            if (head.isBlank()) {
                return decline(HEAD_REPOSITORY_UNKNOWN, "the pull request's head repository is not known, so it may be a "
                        + "fork; fork code is not executed");
            }
            if (!head.equalsIgnoreCase(f.baseRepository())) {
                return decline(FORK_PR_NOT_ALLOWED, "the pull request comes from another repository; fork code is not executed");
            }
        } else if (!f.pushExecutionAllowed()) {
            return decline(PUSH_EXECUTION_DISABLED, "tests of pushes are not executed on this server");
        }
        if (f.selectedTests() <= 0) {
            return decline(NOTHING_SELECTED, "Phase 5 selected no tests to run");
        }
        if (f.superseded()) {
            return decline(SUPERSEDED_BY_NEWER_ANALYSIS, "a newer analysis of this pull request exists");
        }
        if (!f.queueHasRoom()) {
            return decline(QUEUE_FULL, "too many test executions are queued");
        }
        return RUN;
    }

    private static Decision decline(String code, String message) {
        return new Decision(Outcome.DECLINE, code, message);
    }
}
