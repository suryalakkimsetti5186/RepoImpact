package com.repoimpact.store;

/** The piece of work a retry record belongs to. {@code run_id} is the analysis id for every kind except EXECUTION. */
public enum RetryKind {
    ANALYSIS,
    TEST_IMPACT,
    /** A pull request comment for an analysis. Publishing is idempotent (the body hash decides), so repeating is safe. */
    COMMENT,
    /** Recorded for observability only. A test execution is never retried automatically. */
    EXECUTION
}
