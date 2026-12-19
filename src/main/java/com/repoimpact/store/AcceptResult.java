package com.repoimpact.store;

/**
 * Outcome of registering a delivery.
 *
 * @param runId   the new run, or the existing run for a delivery seen before
 * @param created false when the delivery id already had a run
 * @param status  status of that run at the time of the call
 * @param sameEvent true when the run was found by its logical event (same repository, pull request or branch, and head
 *                  commit) under another delivery id, not by the delivery id itself
 */
public record AcceptResult(long runId, boolean created, RunStatus status, boolean sameEvent) {

    public AcceptResult(long runId, boolean created, RunStatus status) {
        this(runId, created, status, false);
    }
}
