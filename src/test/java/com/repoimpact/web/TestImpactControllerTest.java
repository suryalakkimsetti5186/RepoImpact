package com.repoimpact.web;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRequest;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The Phase 5 HTTP layer: lookups, filtering, status codes and recomputation. */
class TestImpactControllerTest {

    private final AnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final List<Runnable> queued = new ArrayList<>();
    private final TestImpactRunner runner = new TestImpactRunner(runs, tia, null, queued::add,
            (dir, changed, impacted) -> null);

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new TestImpactController(runs, tia, runner)).build();
    }

    private static DiscoveredTest test(String cls, String method) {
        return new DiscoveredTest(cls + "#" + method + "()", cls, cls, null, method, cls + "#" + method + "()",
                "src/test/java/x.java", "shop", TestFramework.JUNIT5, TestKind.STANDARD, List.of("Test"), false);
    }

    private static TestImpact impact(DiscoveredTest t, ImpactType type, TestConfidence c, Recommendation r) {
        return new TestImpact(t.testId(), type, c, "because", r, 1, List.of(t.testId(), "shop.A#a()"));
    }

    /** A completed run with four tests: HIGH, MEDIUM, a LOW candidate, and one unmapped. */
    private long completedAnalysis() {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature",
                "a".repeat(40), "b".repeat(40), 3, "opened", "d-" + runs.recent(null, 100).size()))).runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        DiscoveredTest high = test("shop.PaymentServiceTest", "processPayment");
        DiscoveredTest medium = test("shop.OrderServiceTest", "createOrder");
        DiscoveredTest low = test("shop.ReportTest", "prints");
        DiscoveredTest unmapped = test("shop.PureTest", "math");
        Map<String, Integer> byConfidence = new LinkedHashMap<>();
        byConfidence.put("HIGH", 1);
        byConfidence.put("MEDIUM", 1);
        byConfidence.put("LOW", 1);
        Map<String, Integer> byType = new LinkedHashMap<>();
        byType.put("DIRECT", 1);
        byType.put("INDIRECT", 1);
        byType.put("CANDIDATE", 1);
        TestImpactSummary summary = new TestImpactSummary(4, 0, 3, 5, 2, 1, 1, 0, byConfidence, byType, 0.5, 0.25, 12);
        tia.complete(id, "b".repeat(40), new TestImpactReport(List.of(high, medium, low, unmapped), List.of(),
                List.of(impact(high, ImpactType.DIRECT, TestConfidence.HIGH, Recommendation.SELECTED),
                        impact(medium, ImpactType.INDIRECT, TestConfidence.MEDIUM, Recommendation.SELECTED),
                        impact(low, ImpactType.CANDIDATE, TestConfidence.LOW, Recommendation.OPTIONAL),
                        impact(unmapped, ImpactType.CANDIDATE, TestConfidence.LOW, Recommendation.UNMAPPED)),
                summary, List.of()));
        return id;
    }

    @Test
    void missingAnalysisIsNotFound() throws Exception {
        mvc().perform(get("/api/analyses/999/test-impact")).andExpect(status().isNotFound());
        mvc().perform(get("/api/analyses/999/tests")).andExpect(status().isNotFound());
        mvc().perform(get("/api/analyses/999/test-impact/summary")).andExpect(status().isNotFound());
        mvc().perform(post("/api/analyses/999/test-impact/recompute")).andExpect(status().isNotFound());
    }

    @Test
    void analysisWithoutTestImpactYetIsAConflictWithAClearStatus() throws Exception {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", null,
                "b".repeat(40), null, null, "d-none"))).runId();
        mvc().perform(get("/api/analyses/" + id + "/test-impact"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("NOT_COMPUTED"));
    }

    @Test
    void runningAndFailedStatesAreReported() throws Exception {
        long id = completedAnalysis();
        tia.markRunning(id, "b".repeat(40));
        mvc().perform(get("/api/analyses/" + id + "/test-impact"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.status").value("RUNNING"));
        tia.fail(id, "b".repeat(40), "git exploded");
        mvc().perform(get("/api/analyses/" + id + "/test-impact"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.detail").value("git exploded"));
    }

    @Test
    void listsTheDiscoveredTests() throws Exception {
        long id = completedAnalysis();
        mvc().perform(get("/api/analyses/" + id + "/tests"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(4))
                .andExpect(jsonPath("$.tests[0].className").value("shop.PaymentServiceTest"))
                .andExpect(jsonPath("$.tests[0].methodName").value("processPayment"))
                .andExpect(jsonPath("$.tests[0].framework").value("JUNIT5"));
    }

    @Test
    void testImpactSeparatesRecommendedCandidatesAndUnmapped() throws Exception {
        long id = completedAnalysis();
        mvc().perform(get("/api/analyses/" + id + "/test-impact"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.analysisId").value(id))
                .andExpect(jsonPath("$.baseCommit").value("a".repeat(40)))
                .andExpect(jsonPath("$.headCommit").value("b".repeat(40)))
                .andExpect(jsonPath("$.changedMethods").value(3))
                .andExpect(jsonPath("$.affectedTests").value(3))
                .andExpect(jsonPath("$.recommendedTests.length()").value(2))
                .andExpect(jsonPath("$.recommendedTests[0].className").value("shop.PaymentServiceTest"))
                .andExpect(jsonPath("$.recommendedTests[0].impactType").value("DIRECT"))
                .andExpect(jsonPath("$.recommendedTests[0].confidence").value("HIGH"))
                .andExpect(jsonPath("$.additionalCandidates").value(1))
                .andExpect(jsonPath("$.candidateTests[0].confidence").value("LOW"))
                .andExpect(jsonPath("$.unmappedTests.length()").value(1))
                .andExpect(jsonPath("$.mode").value("SELECTIVE"))
                .andExpect(jsonPath("$.executionList.length()").value(2))
                .andExpect(jsonPath("$.notice").exists());
    }

    @Test
    void confidenceFilterNarrowsTheLists() throws Exception {
        long id = completedAnalysis();
        mvc().perform(get("/api/analyses/" + id + "/test-impact?confidence=HIGH"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recommendedTests.length()").value(1))
                .andExpect(jsonPath("$.recommendedTests[0].confidence").value("HIGH"))
                .andExpect(jsonPath("$.additionalCandidates").value(0));
        mvc().perform(get("/api/analyses/" + id + "/test-impact?confidence=low"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recommendedTests.length()").value(0))
                .andExpect(jsonPath("$.additionalCandidates").value(1));
        mvc().perform(get("/api/analyses/" + id + "/test-impact?confidence=BANANA")).andExpect(status().isBadRequest());
    }

    @Test
    void conservativeModeAddsTheCandidatesToTheExecutionList() throws Exception {
        long id = completedAnalysis();
        mvc().perform(get("/api/analyses/" + id + "/test-impact?mode=conservative"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("CONSERVATIVE"))
                .andExpect(jsonPath("$.executionList.length()").value(3));
        mvc().perform(get("/api/analyses/" + id + "/test-impact?mode=reckless")).andExpect(status().isBadRequest());
    }

    @Test
    void summaryReturnsTheStatistics() throws Exception {
        long id = completedAnalysis();
        mvc().perform(get("/api/analyses/" + id + "/test-impact/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.totalTests").value(4))
                .andExpect(jsonPath("$.summary.selected").value(2))
                .andExpect(jsonPath("$.summary.optional").value(1))
                .andExpect(jsonPath("$.summary.unmapped").value(1))
                .andExpect(jsonPath("$.summary.reductionSelective").value(0.5))
                .andExpect(jsonPath("$.notice").exists());
    }

    @Test
    void recomputeIsAcceptedOnceAndDuplicatesReportItIsAlreadyRunning() throws Exception {
        long id = completedAnalysis();
        MockMvc mvc = mvc();
        mvc.perform(post("/api/analyses/" + id + "/test-impact/recompute"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("STARTED"));
        mvc.perform(post("/api/analyses/" + id + "/test-impact/recompute"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void recomputeOfAnUnfinishedRunIsAConflict() throws Exception {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", null,
                "b".repeat(40), null, null, "d-pending"))).runId();
        mvc().perform(post("/api/analyses/" + id + "/test-impact/recompute")).andExpect(status().isConflict());
    }
}
