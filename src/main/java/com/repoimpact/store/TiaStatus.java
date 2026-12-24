package com.repoimpact.store;

public enum TiaStatus {
    RUNNING, COMPLETED, FAILED,
    /** The process stopped while the run was RUNNING; a recomputation starts it again. */
    INTERRUPTED
}
