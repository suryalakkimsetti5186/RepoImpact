package com.repoimpact.store;

import com.repoimpact.exec.TestOutcome;

/** The outcome of one selected test in one execution run. Failure texts are bounded and redacted. */
public record TestExecutionResult(
        String testId,
        TestOutcome outcome,
        long durationMillis,
        String failureType,
        String failureMessage,
        String failureExcerpt) {
}
