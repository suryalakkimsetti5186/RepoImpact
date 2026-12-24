package com.repoimpact.store;

import com.repoimpact.git.ChangedMethod;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.ImpactedMethod;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Keeps everything in memory. For tests and for running without a database. */
public class InMemoryAnalysisStore implements AnalysisStore {

    private final Clock clock;
    private final Map<Long, RunRecord> runs = new HashMap<>();
    private final Map<String, Long> byDelivery = new HashMap<>();
    private final Map<String, Long> byEvent = new HashMap<>();
    private final InMemoryWorkflowHistory history;
<<<<<<< HEAD
    private final LeaseStore leases;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    private final Map<Long, List<ChangedMethod>> changed = new HashMap<>();
    private final Map<Long, List<ImpactedMethod>> affected = new HashMap<>();
    private long nextId = 1;

    public InMemoryAnalysisStore() {
        this(Clock.systemUTC());
    }

    public InMemoryAnalysisStore(Clock clock) {
        this(clock, new InMemoryWorkflowHistory());
    }

    /** Several in-memory stores can share one history, the way the JDBC stores share one table. */
    public InMemoryAnalysisStore(Clock clock, InMemoryWorkflowHistory history) {
<<<<<<< HEAD
        this(clock, history, null);
    }

    /** With a lease store, the fenced methods check the lease; without one they refuse a non-null lease. */
    public InMemoryAnalysisStore(Clock clock, InMemoryWorkflowHistory history, LeaseStore leases) {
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

    private void move(long id, RunStatus from, RunStatus to, String reason) {
        Transitions.require(WorkflowKind.ANALYSIS, id, from.name(), to.name());
        history.record(clock.instant(), WorkflowKind.ANALYSIS, id, id, from.name(), to.name(), reason);
    }

    @Override
    public AcceptResult accept(RunRequest r) {
        return accept(r, false);
    }

    @Override
    public AcceptResult acceptEvent(RunRequest r) {
        return accept(r, true);
    }

    private synchronized AcceptResult accept(RunRequest r, boolean byEventKey) {
        Long existing = byDelivery.get(r.deliveryId());
        if (existing != null) {
            return new AcceptResult(existing, false, runs.get(existing).status());
        }
        String key = byEventKey ? EventKey.of(r) : null;
        Long sameEvent = byEventKey ? byEvent.get(key) : null;
        if (sameEvent != null) {
            return new AcceptResult(sameEvent, false, runs.get(sameEvent).status(), true);
        }
        long id = nextId++;
        runs.put(id, new RunRecord(id, r.deliveryId(), r.kind(), r.repository(), r.branch(), r.prNumber(),
                r.baseSha(), null, r.headSha(), RunStatus.PENDING, null, 0, 0, 0, "", clock.instant(), null, null));
        byDelivery.put(r.deliveryId(), id);
        if (byEventKey) {
            byEvent.put(key, id);
        }
        history.record(clock.instant(), WorkflowKind.ANALYSIS, id, id, null, RunStatus.PENDING.name(), null);
        return new AcceptResult(id, true, RunStatus.PENDING);
    }

    @Override
    public synchronized boolean requeue(long id) {
        RunRecord r = runs.get(id);
        if (r == null || (r.status() != RunStatus.FAILED && r.status() != RunStatus.INTERRUPTED)) {
            return false;
        }
        move(id, r.status(), RunStatus.PENDING, "requeued");
        runs.put(id, copy(r, RunStatus.PENDING, null, r.compareBaseSha(), 0, 0, 0, "", null, null));
        return true;
    }

    @Override
    public synchronized boolean cancel(long id, String reason) {
        RunRecord r = runs.get(id);
        if (r == null || r.status() != RunStatus.PENDING) {
            return false;
        }
        String message = "CANCELLED: " + (reason == null || reason.isBlank() ? "cancelled by an operator" : reason);
        move(id, r.status(), RunStatus.CANCELLED, message);
        runs.put(id, copy(r, RunStatus.CANCELLED, message, r.compareBaseSha(), 0, 0, 0, "", null, clock.instant()));
        return true;
    }

    @Override
<<<<<<< HEAD
    public void markRunning(long id) {
        markRunning(id, null);
    }

    @Override
    public synchronized void markRunning(long id, Lease lease) {
        requireHeld(lease);
=======
    public synchronized void markRunning(long id) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        RunRecord r = require(id);
        move(id, r.status(), RunStatus.RUNNING, null);
        runs.put(id, copy(r, RunStatus.RUNNING, null, r.compareBaseSha(), r.changedFiles(), r.changedMethods(),
                r.affectedMethods(), r.warnings(), clock.instant(), null));
    }

    @Override
    public synchronized void recordCompareBase(long id, String sha) {
        RunRecord r = require(id);
        runs.put(id, copy(r, r.status(), r.error(), sha, r.changedFiles(), r.changedMethods(), r.affectedMethods(),
                r.warnings(), r.startedAt(), r.finishedAt()));
    }

    @Override
<<<<<<< HEAD
    public void complete(long id, CommitImpact impact) {
        complete(id, impact, null);
    }

    @Override
    public synchronized void complete(long id, CommitImpact impact, Lease lease) {
        requireHeld(lease);
=======
    public synchronized void complete(long id, CommitImpact impact) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        RunRecord r = require(id);
        move(id, r.status(), RunStatus.COMPLETED, null);
        changed.put(id, List.copyOf(impact.changes().methods()));
        affected.put(id, List.copyOf(impact.impacted()));
        runs.put(id, copy(r, RunStatus.COMPLETED, null, r.compareBaseSha(), impact.changes().changedFiles().size(),
                impact.changes().methods().size(), impact.impacted().size(),
                String.join("\n", impact.changes().warnings()), r.startedAt(), clock.instant()));
    }

    @Override
<<<<<<< HEAD
    public void fail(long id, String message) {
        fail(id, message, null);
    }

    @Override
    public synchronized void fail(long id, String message, Lease lease) {
        requireHeld(lease);
=======
    public synchronized void fail(long id, String message) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        RunRecord r = require(id);
        move(id, r.status(), RunStatus.FAILED, message);
        runs.put(id, copy(r, RunStatus.FAILED, message, r.compareBaseSha(), 0, 0, 0, "", r.startedAt(), clock.instant()));
    }

    @Override
    public synchronized Optional<RunRecord> find(long id) {
        return Optional.ofNullable(runs.get(id));
    }

    @Override
    public synchronized Optional<StoredReport> report(long id) {
        RunRecord r = runs.get(id);
        if (r == null) {
            return Optional.empty();
        }
        return Optional.of(new StoredReport(r, changed.getOrDefault(id, List.of()), affected.getOrDefault(id, List.of())));
    }

    @Override
    public synchronized List<RunRecord> recent(String repository, int limit) {
        List<RunRecord> out = new ArrayList<>(runs.values().stream()
                .filter(r -> repository == null || r.repository().equalsIgnoreCase(repository))
                .sorted(Comparator.comparingLong(RunRecord::id).reversed())
                .limit(Math.max(limit, 0))
                .toList());
        return out;
    }

    @Override
    public synchronized List<RunRecord> pendingBefore(java.time.Instant cutoff, int limit) {
        return runs.values().stream()
                .filter(r -> r.status() == RunStatus.PENDING && r.createdAt().isBefore(cutoff))
                .sorted(Comparator.comparingLong(RunRecord::id))
                .limit(Math.max(limit, 0))
                .toList();
    }

    @Override
<<<<<<< HEAD
    public synchronized List<RunRecord> running(int limit) {
        return runs.values().stream().filter(r -> r.status() == RunStatus.RUNNING)
                .sorted(java.util.Comparator.comparingLong(RunRecord::id)).limit(limit).toList();
    }

    @Override
    public synchronized boolean interrupt(long id, String message) {
        RunRecord r = runs.get(id);
        if (r == null || r.status() != RunStatus.RUNNING) {
            return false;
        }
        move(id, r.status(), RunStatus.INTERRUPTED, message);
        runs.put(id, copy(r, RunStatus.INTERRUPTED, message, r.compareBaseSha(), r.changedFiles(), r.changedMethods(),
                r.affectedMethods(), r.warnings(), r.startedAt(), clock.instant()));
        return true;
    }

    @Override
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public synchronized List<Long> interruptRunningBefore(java.time.Instant cutoff, String message) {
        List<Long> ids = new ArrayList<>();
        for (RunRecord r : runs.values().stream().sorted(Comparator.comparingLong(RunRecord::id)).toList()) {
            if (r.status() == RunStatus.RUNNING && (r.startedAt() == null || r.startedAt().isBefore(cutoff))) {
                move(r.id(), r.status(), RunStatus.INTERRUPTED, message);
                runs.put(r.id(), copy(r, RunStatus.INTERRUPTED, message, r.compareBaseSha(), 0, 0, 0, "", r.startedAt(),
                        clock.instant()));
                ids.add(r.id());
            }
        }
        return ids;
    }

    private RunRecord require(long id) {
        RunRecord r = runs.get(id);
        if (r == null) {
            throw new IllegalArgumentException("No run " + id);
        }
        return r;
    }

    private static RunRecord copy(RunRecord r, RunStatus status, String error, String compareBase, int files, int changed,
                                  int affected, String warnings, Instant started, Instant finished) {
        return new RunRecord(r.id(), r.deliveryId(), r.kind(), r.repository(), r.branch(), r.prNumber(), r.baseSha(),
                compareBase, r.headSha(), status, error, files, changed, affected, warnings, r.createdAt(), started, finished);
    }
<<<<<<< HEAD

    @Override
    public synchronized java.util.Map<String, Long> countByStatus() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        for (RunRecord r : runs.values()) {
            out.merge(r.status().name(), 1L, Long::sum);
        }
        return out;
    }

    @Override
    public synchronized List<RunRecord> active(int limit) {
        return runs.values().stream()
                .filter(r -> r.status() == RunStatus.PENDING || r.status() == RunStatus.RUNNING)
                .sorted(java.util.Comparator.comparingLong(RunRecord::id))
                .limit(Math.max(limit, 0)).toList();
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
