package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.Confidence;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.tia.TestImpactSummary;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Plain data for the Phase 7.3 tests. */
final class PrFixtures {

    static final String HEAD = "b".repeat(40);

    private PrFixtures() {
    }

    static RunRecord run(RunStatus status) {
        return new RunRecord(1L, "delivery-1", com.repoimpact.github.WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", 3, "a".repeat(40), null, HEAD, status,
                null, 4, 2, 5, "", Instant.parse("2026-01-01T00:00:00Z"), null, null);
    }

    static List<ChangedMethod> changed(int n) {
        List<ChangedMethod> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(new ChangedMethod("p.C#m" + i + "()", "p.C", "p/C.java", ChangeType.MODIFIED, 1, 2));
        }
        return l;
    }

    static List<ImpactedMethod> impacted(int n) {
        List<ImpactedMethod> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(new ImpactedMethod("p.D#u" + i + "()", "p.D", "p/D.java", ImpactedMethod.Relationship.DIRECT, 1, Confidence.CONFIRMED, List.of()));
        }
        return l;
    }

    static TestImpactSummary tia() {
        return new TestImpactSummary(30, 1, 2, 5, 7, 3, 2, 17, Map.of(), Map.of(), 0.5, 0.2, 5);
    }

    static TestExecutionRun execution(ExecutionStatus status, String reason) {
        return new TestExecutionRun(9L, 1L, "acme/shop", 3, HEAD, status, reason, "MAVEN", false, List.of(), 7, 7, 5, 1, 1, 0, 0,
                Instant.parse("2026-01-01T00:00:00Z"), null, null, null, "secret build log", null);
    }

    static TestExecutionResult failure(String id, String message, TestOutcome outcome) {
        return new TestExecutionResult(id, outcome, 5, "java.lang.AssertionError", message, "at com.secret.Stack(Foo.java:1)");
    }

    static PrCommentInput input(TestExecutionRun ex, List<TestExecutionResult> failures) {
        return new PrCommentInput(run(RunStatus.COMPLETED), changed(2), impacted(2), tia(), ex, failures);
    }
}
