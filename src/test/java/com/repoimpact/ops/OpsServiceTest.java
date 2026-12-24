package com.repoimpact.ops;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.metrics.Family;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.ops.OpsService.InvalidFilterException;
import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.StoreFixtures;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Status, retries, events, jobs and health, against in-memory stores and a hand-moved clock. */
class OpsServiceTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock, history);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore(clock);
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore(clock, history);
    private final InMemoryRetryStore retryStore = new InMemoryRetryStore(clock, null);

    private OpsService service(boolean withRetries, boolean withLeases, OpsSettings settings) {
        return new OpsService(analyses, tia, executions, history,
                () -> withRetries ? Optional.of(retryStore) : Optional.empty(),
                () -> withLeases ? Optional.of(leases) : Optional.empty(), settings,
                new OpsService.Components(withLeases, withRetries, false, false), clock);
    }

    private OpsService service() {
        return service(true, true, OpsSettings.defaults());
    }

    private long pending(String d) {
        return analyses.accept(StoreFixtures.pullRequest(d)).runId();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    // ------------------------------------------------------------------ status

    @Test
    void statusOfAnUnknownAnalysisIsEmpty() {
        assertTrue(service().status(42).isEmpty());
        assertTrue(service().retries(42).isEmpty());
        assertTrue(service().events(42, 10).isEmpty());
    }

    @Test
    void statusOfAPendingAnalysisIsActiveAndCancellable() {
        long id = pending("d1");
        Map<String, Object> s = service().status(id).orElseThrow();
        assertEquals("PENDING", map(s.get("analysis")).get("status"));
        assertEquals(true, s.get("active"));
        assertEquals(true, map(s.get("cancellable")).get("analysis"));
        assertEquals(false, map(s.get("cancellable")).get("execution"));
        assertEquals(null, s.get("execution"));
    }

    @Test
    void statusOfARunningAnalysisIsActiveButNotCancellable() {
        long id = pending("d1");
        analyses.markRunning(id);
        Map<String, Object> s = service().status(id).orElseThrow();
        assertEquals(true, s.get("active"));
        assertEquals(false, map(s.get("cancellable")).get("analysis"));
    }

    @Test
    void aFailedAnalysisWithAPendingRetryIsCancellableButNotActive() {
        long id = pending("d1");
        analyses.markRunning(id);
        analyses.fail(id, "boom", null);
        retryStore.record(RetryKind.ANALYSIS, id, new RetryDecision(1, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 30, "NETWORK_TIMEOUT", "IOException"), null);
        Map<String, Object> s = service().status(id).orElseThrow();
        assertEquals(false, s.get("active"));
        assertEquals(true, map(s.get("cancellable")).get("analysis"));
        assertEquals(false, map(service(false, true, OpsSettings.defaults()).status(id).orElseThrow().get("cancellable")).get("analysis"),
                "without a retry store there is no retry to cancel");
    }

    @Test
    void statusShowsAQueuedExecutionAsCancellableAndARunningOneNot() {
        long id = pending("d1");
        long run = executions.enqueue(new NewExecutionRun(id, "acme/shop", 3, "b".repeat(40), false, ExecutionStatus.QUEUED, null,
                List.of("shop.ATest#one()"))).run().id();
        assertEquals(true, map(service().status(id).orElseThrow().get("cancellable")).get("execution"));
        executions.markRunning(run);
        Map<String, Object> s = service().status(id).orElseThrow();
        assertEquals(false, map(s.get("cancellable")).get("execution"));
        assertEquals("RUNNING", map(s.get("execution")).get("status"));
        assertEquals(true, s.get("active"));
    }

    // ------------------------------------------------------------------ retries

    @Test
    void retriesListsTheRecordsOfTheAnalysis() {
        long id = pending("d1");
        retryStore.record(RetryKind.ANALYSIS, id, new RetryDecision(2, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 60, "NETWORK_TIMEOUT", "IOException"), null);
        Map<String, Object> r = service().retries(id).orElseThrow();
        assertEquals(true, r.get("retriesEnabled"));
        List<Map<String, Object>> items = list(r.get("retries"));
        assertEquals(1, items.size());
        assertEquals("ANALYSIS", items.get(0).get("kind"));
        assertEquals("SCHEDULED", items.get(0).get("state"));
        assertEquals(2, items.get(0).get("attempt"));
        assertFalse(items.get(0).toString().contains("acme/shop"));
    }

    @Test
    void retriesReportsDisabledWhenThereIsNoStore() {
        long id = pending("d1");
        Map<String, Object> r = service(false, true, OpsSettings.defaults()).retries(id).orElseThrow();
        assertEquals(false, r.get("retriesEnabled"));
        assertTrue(list(r.get("retries")).isEmpty());
    }

    // ------------------------------------------------------------------ events

    @Test
    void eventsAreChronologicalAndLimited() {
        long id = pending("d1");
        analyses.markRunning(id);
        analyses.fail(id, "boom", null);
        Map<String, Object> e = service().events(id, 10).orElseThrow();
        List<Map<String, Object>> items = list(e.get("events"));
        assertEquals(3, items.size());
        assertEquals(3, e.get("total"));
        long previous = -1;
        for (Map<String, Object> item : items) {
            long eventId = ((Number) item.get("id")).longValue();
            assertTrue(eventId > previous, "oldest first");
            previous = eventId;
        }
        assertEquals("PENDING", items.get(0).get("to"));
        assertEquals("FAILED", items.get(2).get("to"));
        assertEquals(2, list(service().events(id, 2).orElseThrow().get("events")).size());
        assertEquals(1, list(service().events(id, 0).orElseThrow().get("events")).size(), "the limit is at least 1");
        assertEquals(3, service().events(id, 100000).orElseThrow().get("total"));
    }

    // ------------------------------------------------------------------ jobs

    @Test
    void jobsListsPendingAndRunningAnalysesOldestFirstWithLeaseOwner() {
        long a = pending("d1");
        clock.advance(Duration.ofSeconds(10));
        long b = pending("d2");
        analyses.markRunning(b);
        leases.acquire(LeaseKeys.analysis(b), "worker-1", Duration.ofMinutes(2));
        Map<String, Object> jobs = service().jobs(null, null, 50);
        List<Map<String, Object>> rows = list(jobs.get("jobs"));
        assertEquals(2, rows.size());
        assertEquals(2, jobs.get("count"));
        assertEquals(a, rows.get(0).get("runId"));
        assertEquals("PENDING", rows.get(0).get("status"));
        assertEquals(null, rows.get(0).get("leaseOwner"));
        assertEquals("worker-1", rows.get(1).get("leaseOwner"));
        assertTrue(((Number) rows.get(0).get("ageSeconds")).longValue() >= 0);
        for (Map<String, Object> row : rows) {
            assertFalse(row.containsKey("repository"));
            assertFalse(row.containsKey("headSha"));
            assertFalse(row.containsKey("commit"));
        }
    }

    @Test
    void jobsFiltersAndBoundsAreEnforced() {
        for (int i = 0; i < 5; i++) {
            pending("d" + i);
        }
        assertEquals(2, service().jobs("analysis", "pending", 2).get("count"));
        assertEquals(5, service().jobs("ANALYSIS", "PENDING", 100000).get("count"));
        assertEquals(1, service().jobs(null, null, -5).get("count"), "the limit is at least 1");
        assertEquals(0, service().jobs("execution", null, 10).get("count"));
        assertEquals(0, service().jobs("analysis", "RUNNING", 10).get("count"));
        assertThrows(InvalidFilterException.class, () -> service().jobs("bogus", null, 10));
        assertThrows(InvalidFilterException.class, () -> service().jobs(null, "COMPLETED", 10));
        assertThrows(InvalidFilterException.class, () -> service().jobs("analysis; drop table", null, 10));
    }

    // ------------------------------------------------------------------ health

    @Test
    void healthIsOkWhenIdle() {
        Map<String, Object> h = service().health();
        assertEquals("OK", h.get("status"));
        assertEquals("UP", h.get("database"));
        assertTrue(list(h.get("degradedReasons")).isEmpty() || ((List<?>) h.get("degradedReasons")).isEmpty());
        assertEquals("DISABLED", map(h.get("components")).get("execution"));
        assertEquals("ENABLED", map(h.get("components")).get("leases"));
    }

    @Test
    void healthIsDegradedWhenSomethingStaysPendingTooLong() {
        pending("d1");
        clock.advance(Duration.ofSeconds(901));
        Map<String, Object> h = service().health();
        assertEquals("DEGRADED", h.get("status"));
        assertTrue(((List<?>) h.get("degradedReasons")).contains("PENDING_TOO_LONG"));
        assertEquals("OK", service(true, true, new OpsSettings(true, 3600)).health().get("status"));
    }

    @Test
    void healthFlagsRunningWorkWithoutALiveLease() {
        long id = pending("d1");
        analyses.markRunning(id);
        assertTrue(((List<?>) service().health().get("degradedReasons")).contains("RUNNING_WITHOUT_LIVE_LEASE"));
        leases.acquire(LeaseKeys.analysis(id), "w", Duration.ofMinutes(2));
        assertEquals("OK", service().health().get("status"));
        clock.advance(Duration.ofMinutes(3));
        assertTrue(((List<?>) service().health().get("degradedReasons")).contains("RUNNING_WITHOUT_LIVE_LEASE"));
    }

    @Test
    void healthNeverThrowsWhenTheDatabaseIsDown() {
        var failing = new InMemoryAnalysisStore(clock, history) {
            @Override
            public Map<String, Long> countByStatus() {
                throw new IllegalStateException("jdbc:mysql://secret-host password=hunter2");
            }
        };
        OpsService svc = new OpsService(failing, tia, executions, history, Optional::empty, Optional::empty,
                OpsSettings.defaults(), new OpsService.Components(false, false, false, false), clock);
        Map<String, Object> h = svc.health();
        assertEquals("DOWN", h.get("database"));
        assertEquals("DEGRADED", h.get("status"));
        assertFalse(h.toString().contains("hunter2"));
    }

    // ------------------------------------------------------------------ metrics scrape

    @Test
    void scrapeCombinesInstanceAndDatabaseFamiliesAndLabelsTheirSource() {
        pending("d1");
        MetricsRegistry registry = new MetricsRegistry();
        var db = new DatabaseMetrics(analyses, tia, executions, () -> Optional.of(retryStore), clock);
        OpsMetrics metrics = new OpsMetrics(registry, db, "node-a");
        List<Family> families = metrics.scrape();
        Family jobs = families.stream().filter(f -> f.name().equals("repoimpact_jobs")).findFirst().orElseThrow();
        assertEquals("database", jobs.source());
        assertEquals("gauge", jobs.type());
        assertTrue(jobs.samples().stream().anyMatch(s -> "analysis".equals(s.labels().get("kind"))
                && "pending".equals(s.labels().get("status")) && s.value() == 1.0));
        assertTrue(families.stream().anyMatch(f -> f.name().equals("repoimpact_jobs_submitted_total") && f.source().equals("instance")));
        Family err = families.stream().filter(f -> f.name().equals("repoimpact_metrics_db_error")).findFirst().orElseThrow();
        assertEquals(0.0, err.samples().get(0).value());
        assertEquals("node-a", metrics.instanceId());
    }

    @Test
    void aDatabaseFailureDoesNotFailTheScrape() {
        var failing = new InMemoryAnalysisStore(clock, history) {
            @Override
            public Map<String, Long> countByStatus() {
                throw new IllegalStateException("down");
            }
        };
        var db = new DatabaseMetrics(failing, tia, executions, Optional::empty, clock);
        OpsMetrics metrics = new OpsMetrics(new MetricsRegistry(), db, "n");
        List<Family> families = metrics.scrape();
        assertTrue(families.stream().noneMatch(f -> f.name().equals("repoimpact_jobs")));
        Family err = families.stream().filter(f -> f.name().equals("repoimpact_metrics_db_error")).findFirst().orElseThrow();
        assertEquals(1.0, err.samples().get(0).value());
        assertTrue(families.stream().anyMatch(f -> f.name().equals("repoimpact_jobs_submitted_total")));
    }

    @Test
    void databaseMetricLabelsAreFixedWordsOnly() {
        pending("d1");
        var db = new DatabaseMetrics(analyses, tia, executions, () -> Optional.of(retryStore), clock);
        for (Family f : db.families()) {
            assertEquals("database", f.source());
            for (Family.Sample s : f.samples()) {
                for (String v : s.labels().values()) {
                    assertTrue(v.matches("[a-z_]{1,32}"), "label value " + v);
                }
            }
        }
    }
}
