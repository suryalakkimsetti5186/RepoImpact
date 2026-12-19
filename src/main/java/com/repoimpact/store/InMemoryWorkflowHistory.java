package com.repoimpact.store;

import com.repoimpact.exec.Redactor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Keeps the events in memory; shared by the in-memory stores that should write to the same history. */
public class InMemoryWorkflowHistory implements WorkflowHistory {

    private final List<WorkflowEvent> events = new ArrayList<>();
    private long nextId = 1;

    public synchronized void record(Instant at, WorkflowKind kind, long runId, long analysisId, String from, String to,
                                    String reason) {
        events.add(new WorkflowEvent(nextId++, kind, runId, analysisId, from, to, clean(reason), at));
    }

    @Override
    public synchronized List<WorkflowEvent> forAnalysis(long analysisId) {
        return events.stream().filter(e -> e.analysisId() == analysisId).toList();
    }

    @Override
    public synchronized List<WorkflowEvent> forRun(WorkflowKind kind, long runId) {
        return events.stream().filter(e -> e.kind() == kind && e.runId() == runId).toList();
    }

    /** Redacts secrets and bounds the length, the same way for every implementation. */
    static String clean(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String redacted = new Redactor().redact(reason);
        return redacted.length() > 1000 ? redacted.substring(0, 1000) : redacted;
    }
}
