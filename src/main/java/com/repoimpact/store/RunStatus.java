package com.repoimpact.store;

public enum RunStatus {
    /** Accepted and waiting for a worker. */
    PENDING,
    RUNNING,
    COMPLETED,
    /** The analysis could not be completed; {@link RunRecord#error()} says why. */
    FAILED,
    /** The process stopped while the run was RUNNING. A redelivery of the same webhook retries it, like FAILED. */
    INTERRUPTED,
    /** An operator cancelled the run before it started. Final: it is not retried and a redelivery does not restart it. */
    CANCELLED
}
