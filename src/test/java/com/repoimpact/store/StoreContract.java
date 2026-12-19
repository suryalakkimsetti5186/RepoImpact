package com.repoimpact.store;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.Confidence;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Behaviour every {@link AnalysisStore} must have; run against each implementation. */
final class StoreContract {

    private StoreContract() {
    }

    static RunRequest pullRequest(String delivery) {
        return new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", 7,
                "a".repeat(40), "b".repeat(40));
    }

    static RunRequest push(String delivery) {
        return new RunRequest(delivery, WebhookEvent.Kind.PUSH, "acme/shop", "main", null, null, "c".repeat(40));
    }

    static CommitImpact sampleImpact() {
        List<ChangedMethod> changed = List.of(
                new ChangedMethod("p.Calc#add(int,int)", "p.Calc", "p/Calc.java", ChangeType.MODIFIED, 10, 14),
                new ChangedMethod("p.Calc#sub(int,int)", "p.Calc", "p/Calc.java", ChangeType.ADDED, 16, 18),
                new ChangedMethod("p.Calc#old()", "p.Calc", "p/Calc.java", ChangeType.DELETED, 20, 22));
        List<ImpactedMethod> impacted = List.of(
                new ImpactedMethod("p.A#run()", "p.A", "p/A.java", ImpactedMethod.Relationship.DIRECT, 1,
                        Confidence.CONFIRMED, List.of("p.Calc#add(int,int)", "p.A#run()")),
                new ImpactedMethod("p.B#go()", "p.B", "p/B.java", ImpactedMethod.Relationship.DIRECT, 1,
                        Confidence.INFERRED, List.of("p.Calc#add(int,int)", "p.B#go()")),
                new ImpactedMethod("p.C#maybe()", "p.C", "p/C.java", ImpactedMethod.Relationship.INDIRECT, 2,
                        Confidence.UNKNOWN, List.of("p.Calc#add(int,int)", "p.B#go()", "p.C#maybe()")));
        ChangeSet changes = new ChangeSet(List.of("p/Calc.java", "README.md"), changed, List.of(), List.of("Could not analyse X.java: boom"));
        return new CommitImpact(changes, impacted);
    }

    static void acceptCreatesAPendingRunOnce(AnalysisStore store) {
        AcceptResult first = store.accept(pullRequest("d1"));
        AcceptResult again = store.accept(pullRequest("d1"));

        assertTrue(first.created());
        assertEquals(RunStatus.PENDING, first.status());
        assertFalse(again.created());
        assertEquals(first.runId(), again.runId());
        assertEquals(1, store.recent(null, 10).size());

        RunRecord run = store.find(first.runId()).orElseThrow();
        assertEquals("acme/shop", run.repository());
        assertEquals(Integer.valueOf(7), run.prNumber());
        assertEquals("a".repeat(40), run.baseSha());
        assertEquals("b".repeat(40), run.headSha());
        assertEquals(WebhookEvent.Kind.PULL_REQUEST, run.kind());
        assertNotNull(run.createdAt());
    }

    static void pushRunsKeepNullBaseAndPrNumber(AnalysisStore store) {
        long id = store.accept(push("d1")).runId();
        RunRecord run = store.find(id).orElseThrow();
        assertNull(run.baseSha());
        assertNull(run.prNumber());
    }

    static void lifecycleEndsInCompleted(AnalysisStore store) {
        long id = store.accept(pullRequest("d1")).runId();
        store.markRunning(id);
        assertEquals(RunStatus.RUNNING, store.find(id).orElseThrow().status());
        assertNotNull(store.find(id).orElseThrow().startedAt());

        store.recordCompareBase(id, "f".repeat(40));
        store.complete(id, sampleImpact());

        RunRecord run = store.find(id).orElseThrow();
        assertEquals(RunStatus.COMPLETED, run.status());
        assertEquals("f".repeat(40), run.compareBaseSha());
        assertEquals(2, run.changedFiles());
        assertEquals(3, run.changedMethods());
        assertEquals(3, run.affectedMethods());
        assertEquals("Could not analyse X.java: boom", run.warnings());
        assertNotNull(run.finishedAt());
        assertNull(run.error());
    }

    static void reportKeepsChangedMethodsAndEveryConfidenceLevel(AnalysisStore store) {
        long id = store.accept(pullRequest("d1")).runId();
        store.complete(id, sampleImpact());

        StoredReport report = store.report(id).orElseThrow();

        assertEquals(sampleImpact().changes().methods(), report.changedMethods());
        assertEquals(sampleImpact().impacted(), report.affectedMethods());
        assertEquals(List.of(Confidence.CONFIRMED, Confidence.INFERRED, Confidence.UNKNOWN),
                report.affectedMethods().stream().map(ImpactedMethod::confidence).toList());
        assertEquals(List.of("p.Calc#add(int,int)", "p.B#go()", "p.C#maybe()"), report.affectedMethods().get(2).path());
    }

    static void failureKeepsTheReason(AnalysisStore store) {
        long id = store.accept(pullRequest("d1")).runId();
        store.fail(id, "The base commit is gone");
        RunRecord run = store.find(id).orElseThrow();
        assertEquals(RunStatus.FAILED, run.status());
        assertEquals("The base commit is gone", run.error());
        assertTrue(store.report(id).orElseThrow().changedMethods().isEmpty());
    }

    static void requeueOnlyAppliesToFailedRunsAndRerunReplacesTheReport(AnalysisStore store) {
        long id = store.accept(pullRequest("d1")).runId();
        assertFalse(store.requeue(id), "a pending run is not requeued");
        store.complete(id, sampleImpact());
        assertFalse(store.requeue(id), "a completed run is not requeued");

        long failed = store.accept(pullRequest("d2")).runId();
        store.fail(failed, "boom");
        assertTrue(store.requeue(failed));
        RunRecord run = store.find(failed).orElseThrow();
        assertEquals(RunStatus.PENDING, run.status());
        assertNull(run.error());

        store.complete(failed, sampleImpact());
        store.complete(failed, sampleImpact());
        assertEquals(3, store.report(failed).orElseThrow().changedMethods().size(), "no duplicate rows after a second completion");
        assertEquals(3, store.report(failed).orElseThrow().affectedMethods().size());
    }

    static void recentListsNewestFirstAndFiltersByRepository(AnalysisStore store) {
        long a = store.accept(pullRequest("d1")).runId();
        long b = store.accept(push("d2")).runId();
        store.accept(new RunRequest("d3", WebhookEvent.Kind.PUSH, "acme/other", "main", null, null, "d".repeat(40)));

        assertEquals(3, store.recent(null, 10).size());
        assertEquals(2, store.recent("ACME/SHOP", 10).size());
        assertEquals(List.of(b, a), store.recent("acme/shop", 10).stream().map(RunRecord::id).toList());
        assertEquals(1, store.recent(null, 1).size());
    }

    static void unknownRunsAreEmpty(AnalysisStore store) {
        assertTrue(store.find(999).isEmpty());
        assertTrue(store.report(999).isEmpty());
    }
}
