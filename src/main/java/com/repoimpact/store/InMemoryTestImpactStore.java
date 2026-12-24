package com.repoimpact.store;

import com.repoimpact.tia.TestImpactReport;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Keeps results in memory, for tests. */
public class InMemoryTestImpactStore implements TestImpactStore {

    private final Clock clock;
    private final Map<Long, TiaRun> runs = new HashMap<>();
    private final Map<Long, TestImpactReport> reports = new HashMap<>();

    public InMemoryTestImpactStore() {
        this(Clock.systemUTC());
    }

    public InMemoryTestImpactStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Optional<TiaRun> findRun(long analysisId) {
        return Optional.ofNullable(runs.get(analysisId));
    }

    @Override
    public synchronized void markRunning(long analysisId, String headSha) {
        TiaRun old = runs.get(analysisId);
        runs.put(analysisId, new TiaRun(analysisId, TiaStatus.RUNNING, null, headSha,
                old == null ? null : old.summary(), clock.instant(), null));
    }

    @Override
    public synchronized void complete(long analysisId, String headSha, TestImpactReport report) {
        TiaRun old = runs.get(analysisId);
        reports.put(analysisId, report);
        runs.put(analysisId, new TiaRun(analysisId, TiaStatus.COMPLETED, null, headSha, report.summary(),
                old == null ? clock.instant() : old.startedAt(), clock.instant()));
    }

    @Override
    public synchronized void fail(long analysisId, String headSha, String message) {
        TiaRun old = runs.get(analysisId);
        runs.put(analysisId, new TiaRun(analysisId, TiaStatus.FAILED, message, headSha,
                old == null ? null : old.summary(), old == null ? clock.instant() : old.startedAt(), clock.instant()));
    }

    @Override
    public synchronized java.util.List<Long> interruptRunningBefore(java.time.Instant cutoff, String message) {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (TiaRun r : runs.values().stream().sorted(java.util.Comparator.comparingLong(TiaRun::analysisId)).toList()) {
            if (r.status() == TiaStatus.RUNNING && (r.startedAt() == null || r.startedAt().isBefore(cutoff))) {
                runs.put(r.analysisId(), new TiaRun(r.analysisId(), TiaStatus.INTERRUPTED, message, r.headSha(),
                        r.summary(), r.startedAt(), clock.instant()));
                ids.add(r.analysisId());
            }
        }
        return ids;
    }

    @Override
<<<<<<< HEAD
    public synchronized java.util.List<TiaRun> running(int limit) {
        return runs.values().stream().filter(r -> r.status() == TiaStatus.RUNNING)
                .sorted(java.util.Comparator.comparingLong(TiaRun::analysisId)).limit(limit).toList();
    }

    @Override
    public synchronized boolean interrupt(long analysisId, String message) {
        TiaRun r = runs.get(analysisId);
        if (r == null || r.status() != TiaStatus.RUNNING) {
            return false;
        }
        runs.put(analysisId, new TiaRun(analysisId, TiaStatus.INTERRUPTED, message, r.headSha(), r.summary(),
                r.startedAt(), clock.instant()));
        return true;
    }

    @Override
    public synchronized Optional<TestImpactReport> report(long analysisId) {
        return Optional.ofNullable(reports.get(analysisId));
    }

    @Override
    public synchronized java.util.Map<String, Long> countByStatus() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        for (TiaRun r : runs.values()) {
            out.merge(r.status().name(), 1L, Long::sum);
        }
        return out;
    }
=======
    public synchronized Optional<TestImpactReport> report(long analysisId) {
        return Optional.ofNullable(reports.get(analysisId));
    }
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
