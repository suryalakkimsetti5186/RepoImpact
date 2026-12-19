package com.repoimpact.exec;

/**
 * State of one test execution run. This is about the execution, not about the tests: {@code COMPLETED} means the tests
 * ran (some may have failed); a broken build, a timeout or an infrastructure error are different statuses and are never
 * reported as success.
 */
public enum ExecutionStatus {
    /** Nothing was run, for a stated reason (disabled, fork policy, unsupported build tool, nothing selected, ...). */
    NOT_EXECUTED,
    QUEUED,
    RUNNING,
    /** Tests ran and produced reports. Individual tests may have failed. */
    COMPLETED,
    /** The build failed before or without producing test reports (compile error, missing dependency, ...). */
    BUILD_FAILED,
    TIMED_OUT,
    /** RepoImpact or its sandbox failed (container could not start, no readable result, killed, ...). */
    FAILED,
    /** The application stopped while the run was in progress. */
    INTERRUPTED,
    /** A newer run of the same analysis was requested after this one finished; its results stay readable by run id. */
    SUPERSEDED,
    /** An operator cancelled the run while it was still queued. Never started, never rerun automatically. */
    CANCELLED;

    /** Queued or running: at most one such run exists per analysis. */
    public boolean isActive() {
        return this == QUEUED || this == RUNNING;
    }
}
