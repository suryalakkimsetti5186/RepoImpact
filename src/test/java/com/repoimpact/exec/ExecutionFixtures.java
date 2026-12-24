package com.repoimpact.exec;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;

import java.util.List;
import java.util.Map;

/** Shared test data for the Phase 7 HTTP tests: a completed analysis with a completed Phase 5 result. */
public final class ExecutionFixtures {

    public static final String BASE = "a".repeat(40);
    public static final String HEAD = "b".repeat(40);

    private ExecutionFixtures() {
    }

    private static DiscoveredTest test(String cls, String method) {
        return new DiscoveredTest(cls + "#" + method + "()", cls, cls, null, method, cls + "#" + method + "()",
                "src/test/java/" + cls.replace('.', '/') + ".java", "shop", TestFramework.JUNIT5, TestKind.STANDARD,
                List.of("Test"), false);
    }

    private static TestImpact impact(DiscoveredTest t, Recommendation r) {
        return new TestImpact(t.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "because", r, 1, List.of(t.testId()));
    }

    /** Two SELECTED tests and one OPTIONAL one. */
    public static TestImpactReport report() {
        DiscoveredTest pay = test("shop.PaymentServiceTest", "processPayment");
        DiscoveredTest order = test("shop.OrderServiceTest", "createOrder");
        DiscoveredTest low = test("shop.ReportTest", "prints");
        TestImpactSummary summary = new TestImpactSummary(3, 0, 1, 2, 2, 1, 0, 0, Map.of(), Map.of(), 0.5, 0.2, 5);
        return new TestImpactReport(List.of(pay, order, low), List.of(),
                List.of(impact(pay, Recommendation.SELECTED), impact(order, Recommendation.SELECTED),
                        impact(low, Recommendation.OPTIONAL)), summary, List.of());
    }

    /** A completed analysis of {@code repository} whose Phase 5 result is complete for the same head commit. */
    public static long completedAnalysis(AnalysisStore runs, TestImpactStore tia, String repository, String delivery) {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, repository, "feature",
                BASE, HEAD, 3, "opened", delivery))).runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        tia.complete(id, HEAD, report());
        return id;
    }
}
