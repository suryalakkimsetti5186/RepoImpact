package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.TestOutcome;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Keeps execution runs in memory, for tests. */
public class InMemoryTestExecutionStore implements TestExecutionStore {

    private final Clock clock;
    private long nextId = 1;
    private final Map<Long, TestExecutionRun> runs = new HashMap<>();
    private final Map<Long, List<TestExecutionResult>> results = new HashMap<>();
    private final InMemoryWorkflowHistory history;
<<<<<<< HEAD
    private final LeaseStore leases;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768

    public InMemoryTestExecutionStore() {
        this(Clock.systemUTC());
    }

    public InMemoryTestExecutionStore(Clock clock) {
        this(clock, new InMemoryWorkflowHistory());
    }

    /** Several in-memory stores can share one history, the way the JDBC stores share one table. */
    public InMemoryTestExecutionStore(Clock clock, InMemoryWorkflowHistory history) {
<<<<<<< HEAD
        this(clock, history, null);
    }

    /** With a lease store, the fenced methods check the lease; without one they refuse a non-null lease. */
    public InMemoryTestExecutionStore(Clock clock, InMemoryWorkflowHistory history, LeaseStore leases) {
        this.clock = clock;
        this.history = history;
        this.leases = leases;
    }

    private void requireHeld(Lease lease) {
        if (lease == null) {
            return;
        }
        if (leases == null) {
            throw new IllegalStateException("This store has no lease store, so it cannot check a lease");
        }
        if (!leases.isHeld(lease)) {
            throw new LeaseLostException(lease.key());
        }
=======
        this.clock = clock;
        this.history = history;
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    }

    public InMemoryWorkflowHistory history() {
        return history;
    }

    private void move(TestExecutionRun run, ExecutionStatus to, String reason) {
        Transitions.require(WorkflowKind.EXECUTION, run.id(), run.status().name(), to.name());
        history.record(clock.instant(), WorkflowKind.EXECUTION, run.id(), run.analysisId(), run.status().name(), to.name(), reason);
    }

    @Override
    public synchronized EnqueueResult enqueue(NewExecutionRun r) {
        for (TestExecutionRun existing : runs.values()) {
            if (existing.analysisId() == r.analysisId() && existing.status().isActive()) {
                return new EnqueueResult(existing, false);
            }
        }
        for (Map.Entry<Long, TestExecutionRun> e : new ArrayList<>(runs.entrySet())) {
            TestExecutionRun old = e.getValue();
            if (old.analysisId() == r.analysisId() && old.status() != ExecutionStatus.SUPERSEDED) {
                move(old, ExecutionStatus.SUPERSEDED, "replaced by a newer execution run");
                runs.put(e.getKey(), copy(old, ExecutionStatus.SUPERSEDED, old.reason(), old.startedAt(), old.finishedAt()));
            }
        }
        Instant now = clock.instant();
        boolean done = !r.status().isActive();
        int n = r.selectedTestIds().size();
        TestExecutionRun run = new TestExecutionRun(nextId++, r.analysisId(), r.repository(), r.prNumber(), r.headSha(),
                r.status(), r.reason(), null, r.includeOptional(), r.selectedTestIds(), n, 0, 0, 0, 0, 0, done ? n : 0,
                now, null, done ? now : null, done ? 0L : null, null, null);
        runs.put(run.id(), run);
        history.record(now, WorkflowKind.EXECUTION, run.id(), run.analysisId(), null, run.status().name(), run.reason());
        return new EnqueueResult(run, true);
    }

    @Override
    public synchronized Optional<TestExecutionRun> find(long runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    @Override
    public synchronized Optional<TestExecutionRun> latest(long analysisId) {
        return runs.values().stream().filter(r -> r.analysisId() == analysisId)
                .max((a, b) -> Long.compare(a.id(), b.id()));
    }

    @Override
<<<<<<< HEAD
    public boolean markRunning(long runId) {
        return markRunning(runId, null);
    }

    @Override
    public synchronized boolean markRunning(long runId, Lease lease) {
        requireHeld(lease);
=======
    public synchronized boolean markRunning(long runId) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        TestExecutionRun run = runs.get(runId);
        if (run == null || run.status() != ExecutionStatus.QUEUED) {
            return false;
        }
        move(run, ExecutionStatus.RUNNING, null);
        runs.put(runId, copy(run, ExecutionStatus.RUNNING, run.reason(), clock.instant(), null));
        return true;
    }

    @Override
    public synchronized boolean cancel(long runId, String reason) {
        TestExecutionRun run = runs.get(runId);
        if (run == null || run.status() != ExecutionStatus.QUEUED) {
            return false;
        }
        String message = "CANCELLED: " + (reason == null || reason.isBlank() ? "cancelled by an operator" : reason);
        move(run, ExecutionStatus.CANCELLED, message);
        runs.put(runId, copy(run, ExecutionStatus.CANCELLED, message, run.startedAt(), clock.instant()));
        return true;
    }

    @Override
<<<<<<< HEAD
    public boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> rows) {
        return finish(runId, f, rows, null);
    }

    @Override
    public synchronized boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> rows, Lease lease) {
        requireHeld(lease);
=======
    public synchronized boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> rows) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        TestExecutionRun run = runs.get(runId);
        if (run == null || !run.status().isActive()) {
            return false;
        }
        move(run, f.status(), f.reason());
        runs.put(runId, new TestExecutionRun(run.id(), run.analysisId(), run.repository(), run.prNumber(), run.headSha(),
                f.status(), f.reason(), f.buildTool(), run.includeOptional(), run.selectedTestIds(), f.selected(),
                f.executed(), f.passed(), f.failed(), f.errors(), f.skipped(), f.notRun(), run.queuedAt(),
                run.startedAt(), clock.instant(), f.durationMillis(), f.log(), f.error()));
        results.put(runId, List.copyOf(rows));
        return true;
    }

    @Override
    public synchronized ResultPage results(long runId, TestOutcome outcome, int page, int size) {
        List<TestExecutionResult> all = results.getOrDefault(runId, List.of()).stream()
                .filter(x -> outcome == null || x.outcome() == outcome).toList();
        int from = (int) Math.min((long) page * size, all.size());
        int to = Math.min(from + size, all.size());
        return new ResultPage(all.subList(from, to), page, size, all.size());
    }

    @Override
<<<<<<< HEAD
    public synchronized List<TestExecutionRun> active(int limit) {
        return runs.values().stream().filter(r -> r.status().isActive())
                .sorted(java.util.Comparator.comparingLong(TestExecutionRun::id)).limit(limit).toList();
    }

    @Override
    public synchronized boolean interrupt(long runId, String reason) {
        TestExecutionRun run = runs.get(runId);
        if (run == null || !run.status().isActive()) {
            return false;
        }
        move(run, ExecutionStatus.INTERRUPTED, reason);
        runs.put(runId, copy(run, ExecutionStatus.INTERRUPTED, reason, run.startedAt(), clock.instant()));
        return true;
    }

    @Override
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public synchronized int interruptActive(String reason) {
        int changed = 0;
        for (Map.Entry<Long, TestExecutionRun> e : new ArrayList<>(runs.entrySet())) {
            TestExecutionRun run = e.getValue();
            if (run.status().isActive()) {
                move(run, ExecutionStatus.INTERRUPTED, reason);
                runs.put(e.getKey(), copy(run, ExecutionStatus.INTERRUPTED, reason, run.startedAt(), clock.instant()));
                changed++;
            }
        }
        return changed;
    }

    private static TestExecutionRun copy(TestExecutionRun r, ExecutionStatus status, String reason, Instant started,
                                         Instant finished) {
        return new TestExecutionRun(r.id(), r.analysisId(), r.repository(), r.prNumber(), r.headSha(), status, reason,
                r.buildTool(), r.includeOptional(), r.selectedTestIds(), r.selected(), r.executed(), r.passed(),
                r.failed(), r.errors(), r.skipped(), r.notRun(), r.queuedAt(), started, finished, r.durationMillis(),
                r.log(), r.error());
    }
<<<<<<< HEAD

    @Override
    public synchronized java.util.Map<String, Long> countByStatus() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        for (TestExecutionRun r : runs.values()) {
            out.merge(r.status().name(), 1L, Long::sum);
        }
        return out;
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
