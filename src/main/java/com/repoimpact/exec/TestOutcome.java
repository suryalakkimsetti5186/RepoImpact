package com.repoimpact.exec;

/** What happened to one selected test. {@code NOT_RUN} means it was selected but no report for it was found. */
public enum TestOutcome {
    PASSED, FAILED, ERROR, SKIPPED, NOT_RUN
}
