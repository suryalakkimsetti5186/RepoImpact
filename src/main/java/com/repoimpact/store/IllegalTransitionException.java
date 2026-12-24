package com.repoimpact.store;

/**
 * A status change that the lifecycle rules do not allow, for example completing a run that was cancelled. The stored run
 * is left exactly as it was. This is not a database failure, so it is not a {@link StoreException}.
 */
public class IllegalTransitionException extends IllegalStateException {

    private final WorkflowKind kind;
    private final long runId;
    private final String from;
    private final String to;

    public IllegalTransitionException(WorkflowKind kind, long runId, String from, String to) {
        super(kind + " run " + runId + " cannot change from " + from + " to " + to);
        this.kind = kind;
        this.runId = runId;
        this.from = from;
        this.to = to;
    }

    public WorkflowKind kind() {
        return kind;
    }

    public long runId() {
        return runId;
    }

    public String from() {
        return from;
    }

    public String to() {
        return to;
    }
}
