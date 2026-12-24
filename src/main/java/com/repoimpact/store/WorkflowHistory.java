package com.repoimpact.store;

import java.util.List;

/** Read access to the recorded status changes, oldest first. Writing happens inside the stores, in the same transaction as the change. */
public interface WorkflowHistory {

    /** Every event of the analysis and of the runs that belong to it, in the order they happened. */
    List<WorkflowEvent> forAnalysis(long analysisId);

    /** The events of one run. */
    List<WorkflowEvent> forRun(WorkflowKind kind, long runId);
}
