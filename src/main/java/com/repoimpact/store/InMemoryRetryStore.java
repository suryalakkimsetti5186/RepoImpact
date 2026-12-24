package com.repoimpact.store;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Retry state in memory, with the same rules as {@link JdbcRetryStore}; time comes from the clock. */
public class InMemoryRetryStore implements RetryStore {

    private record Key(RetryKind kind, long runId) {
    }

    private final Map<Key, RetryRecord> records = new HashMap<>();
    private final Clock clock;
    private final LeaseStore leases;

    public InMemoryRetryStore() {
        this(Clock.systemUTC(), null);
    }

    public InMemoryRetryStore(Clock clock, LeaseStore leases) {
        this.clock = clock;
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
    }

    @Override
    public synchronized RetryRecord record(RetryKind kind, long runId, RetryDecision d, Lease lease) {
        requireHeld(lease);
        Instant now = clock.instant();
        RetryRecord old = records.get(new Key(kind, runId));
        Instant next = d.state() == RetryState.SCHEDULED ? now.plusSeconds(d.delaySeconds()) : null;
        RetryRecord created = new RetryRecord(kind, runId, d.state(), d.attempt(), d.maxAttempts(), d.category(), d.reason(), next,
                old == null ? now : old.createdAt(), now);
        records.put(new Key(kind, runId), created);
        return created;
    }

    @Override
    public synchronized Optional<RetryRecord> find(RetryKind kind, long runId) {
        return Optional.ofNullable(records.get(new Key(kind, runId)));
    }

    @Override
    public synchronized int attemptsInProgress(RetryKind kind, long runId) {
        RetryRecord r = records.get(new Key(kind, runId));
        return r != null && r.state() == RetryState.DISPATCHED ? r.attempt() : 0;
    }

    @Override
    public synchronized List<RetryRecord> claimDue(int limit, long staleDispatchSeconds) {
        Instant now = clock.instant();
        Instant staleBefore = now.minusSeconds(staleDispatchSeconds);
        List<RetryRecord> due = new ArrayList<>();
        for (RetryRecord r : records.values()) {
            boolean scheduled = r.state() == RetryState.SCHEDULED && !r.nextRetryAt().isAfter(now);
            boolean abandoned = r.state() == RetryState.DISPATCHED && !r.updatedAt().isAfter(staleBefore);
            if (scheduled || abandoned) {
                due.add(r);
            }
        }
        due.sort(Comparator.comparing((RetryRecord r) -> r.state() == RetryState.SCHEDULED ? r.nextRetryAt() : r.updatedAt())
                .thenComparing(RetryRecord::kind).thenComparingLong(RetryRecord::runId));
        List<RetryRecord> claimed = new ArrayList<>();
        for (RetryRecord r : due.subList(0, Math.min(limit, due.size()))) {
            RetryRecord now2 = new RetryRecord(r.kind(), r.runId(), RetryState.DISPATCHED, r.attempt(), r.maxAttempts(),
                    r.category(), r.reason(), r.nextRetryAt(), r.createdAt(), now);
            records.put(new Key(r.kind(), r.runId()), now2);
            claimed.add(now2);
        }
        return claimed;
    }

    private synchronized boolean change(RetryKind kind, long runId, java.util.function.Predicate<RetryRecord> when,
                                        java.util.function.UnaryOperator<RetryRecord> to) {
        RetryRecord r = records.get(new Key(kind, runId));
        if (r == null || !when.test(r)) {
            return false;
        }
        records.put(new Key(kind, runId), to.apply(r));
        return true;
    }

    private RetryRecord with(RetryRecord r, RetryState state, Instant next, String reason) {
        return new RetryRecord(r.kind(), r.runId(), state, r.attempt(), r.maxAttempts(), r.category(),
                reason == null ? r.reason() : reason, next, r.createdAt(), clock.instant());
    }

    @Override
    public boolean markSucceeded(RetryKind kind, long runId) {
        return change(kind, runId, r -> r.state() == RetryState.DISPATCHED, r -> with(r, RetryState.SUCCEEDED, null, null));
    }

    @Override
    public boolean cancel(RetryKind kind, long runId, String code) {
        return change(kind, runId, r -> !r.state().terminal(), r -> with(r, RetryState.CANCELLED, null, "CANCELLED: " + code));
    }

    @Override
    public boolean reschedule(RetryKind kind, long runId, long delaySeconds) {
        return change(kind, runId, r -> r.state() == RetryState.DISPATCHED,
                r -> with(r, RetryState.SCHEDULED, clock.instant().plusSeconds(delaySeconds), null));
    }

    @Override
    public boolean touch(RetryKind kind, long runId) {
        return change(kind, runId, r -> r.state() == RetryState.DISPATCHED, r -> with(r, RetryState.DISPATCHED, r.nextRetryAt(), null));
    }

    @Override
    public synchronized List<RetryRecord> byState(RetryState state, int limit) {
        return records.values().stream().filter(r -> r.state() == state)
                .sorted(Comparator.comparing(RetryRecord::kind).thenComparingLong(RetryRecord::runId)).limit(limit).toList();
    }

    @Override
    public synchronized java.util.Map<String, Long> countByKindAndState() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        for (RetryRecord r : records.values()) {
            out.merge(r.kind().name() + "/" + r.state().name(), 1L, Long::sum);
        }
        return out;
    }
}
