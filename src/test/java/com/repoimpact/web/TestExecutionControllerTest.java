package com.repoimpact.web;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.ExecutionPlanner;
import com.repoimpact.exec.ExecutionSandbox;
import com.repoimpact.exec.ExecutionSettings;
import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.SandboxRequest;
import com.repoimpact.exec.SandboxResult;
import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.store.ExecutionFinish;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.TestExecutionResult;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Phase 7.2 HTTP layer without security (security is covered by TestExecutionSecurityTest): status codes, bodies,
 * pagination and what is and is not exposed. A fake sandbox stands in for Docker.
 */
class TestExecutionControllerTest {

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore store = new InMemoryTestExecutionStore();
    private final List<Runnable> queued = new ArrayList<>();
    private int analyses;

    private final ExecutionSandbox neverRuns = new ExecutionSandbox() {
        @Override
        public SandboxResult run(SandboxRequest request) {
            throw new AssertionError("the controller tests never reach the sandbox");
        }
    };

    private TestExecutionRunner runner(boolean enabled, int maxPending) {
        return new TestExecutionRunner(runs, tia, store, queued::add, enabled,
                () -> new TestExecutionRunner.Engine(neverRuns,
                        new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                (run, target) -> Files.writeString(target.resolve("pom.xml"), "<project/>"),
                run -> Optional.of("acme/shop"), new Redactor(), maxPending, null);
    }

    private MockMvc mvc(TestExecutionRunner runner) {
        return MockMvcBuilders.standaloneSetup(new TestExecutionController(runs, store, runner)).build();
    }

    private long analysis() {
        return ExecutionFixtures.completedAnalysis(runs, tia, "acme/shop", "c-" + (++analyses));
    }

    /** A finished run with three results: passed, failed, not run. */
    private long finishedRun(long analysis) {
        long run = store.enqueue(new NewExecutionRun(analysis, "acme/shop", 3, ExecutionFixtures.HEAD, false,
                ExecutionStatus.QUEUED, null, List.of("shop.A#a()", "shop.A#b()", "shop.A#c()"))).run().id();
        store.markRunning(run);
        store.finish(run, new ExecutionFinish(ExecutionStatus.COMPLETED, "Maven exited with 1", "MAVEN", 3, 2, 1, 1, 0, 0, 1,
                1234, "PRIVATE-BUILD-LOG", "INTERNAL-ERROR-TEXT"),
                List.of(new TestExecutionResult("shop.A#a()", TestOutcome.PASSED, 10, null, null, null),
                        new TestExecutionResult("shop.A#b()", TestOutcome.FAILED, 20, "AssertionFailedError", "expected 1", "trace"),
                        new TestExecutionResult("shop.A#c()", TestOutcome.NOT_RUN, 0, null, null, null)));
        return run;
    }

    // ---- GET status

    @Test
    void statusOfAnUnknownAnalysisIsNotFound() throws Exception {
        mvc(runner(false, 5)).perform(get("/api/analyses/999/test-execution"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void statusBeforeAnyRequestIsNotFoundWithAClearMarker() throws Exception {
        long id = analysis();
        mvc(runner(false, 5)).perform(get("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("NOT_REQUESTED"));
    }

    @Test
    void statusShowsTheLatestRunWithCountsAndWithoutLogOrErrorText() throws Exception {
        long id = analysis();
        long run = finishedRun(id);
        mvc(runner(false, 5)).perform(get("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(run))
                .andExpect(jsonPath("$.analysisId").value(id))
                .andExpect(jsonPath("$.repository").value("acme/shop"))
                .andExpect(jsonPath("$.prNumber").value(3))
                .andExpect(jsonPath("$.headCommit").value(ExecutionFixtures.HEAD))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.reason").value("Maven exited with 1"))
                .andExpect(jsonPath("$.counts.selected").value(3))
                .andExpect(jsonPath("$.counts.executed").value(2))
                .andExpect(jsonPath("$.counts.passed").value(1))
                .andExpect(jsonPath("$.counts.failed").value(1))
                .andExpect(jsonPath("$.counts.notRun").value(1))
                .andExpect(jsonPath("$.selectedTests", hasSize(3)))
                .andExpect(jsonPath("$.queuedAt").isString())
                .andExpect(jsonPath("$.durationMillis").value(1234))
                .andExpect(jsonPath("$.notice").exists())
                .andExpect(content().string(not(containsString("PRIVATE-BUILD-LOG"))))
                .andExpect(content().string(not(containsString("INTERNAL-ERROR-TEXT"))));
    }

    // ---- GET results

    @Test
    void resultsArePagedAndFilteredByOutcome() throws Exception {
        long id = analysis();
        finishedRun(id);
        MockMvc mvc = mvc(runner(false, 5));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?size=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.results", hasSize(2)))
                .andExpect(jsonPath("$.executionStatus").value("COMPLETED"));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?size=2&page=1"))
                .andExpect(jsonPath("$.results", hasSize(1)))
                .andExpect(jsonPath("$.results[0].testId").value("shop.A#c()"));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?outcome=failed"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.outcomeFilter").value("FAILED"))
                .andExpect(jsonPath("$.results[0].failureType").value("AssertionFailedError"))
                .andExpect(jsonPath("$.results[0].failureMessage").value("expected 1"))
                .andExpect(jsonPath("$.results[0].failureExcerpt").value("trace"));
    }

    @Test
    void badResultParametersAreRejected() throws Exception {
        long id = analysis();
        finishedRun(id);
        MockMvc mvc = mvc(runner(false, 5));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?outcome=BOGUS")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?page=-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?size=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results?size=201")).andExpect(status().isBadRequest());
    }

    @Test
    void resultsOfAnUnknownAnalysisOrWithoutARunAreNotFound() throws Exception {
        long id = analysis();
        MockMvc mvc = mvc(runner(false, 5));
        mvc.perform(get("/api/analyses/999/test-execution/results")).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results")).andExpect(status().isNotFound());
    }

    // ---- GET log

    @Test
    void theLogEndpointReturnsTheStoredLogAndError() throws Exception {
        long id = analysis();
        finishedRun(id);
        mvc(runner(false, 5)).perform(get("/api/analyses/" + id + "/test-execution/log"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.log").value("PRIVATE-BUILD-LOG"))
                .andExpect(jsonPath("$.error").value("INTERNAL-ERROR-TEXT"))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc(runner(false, 5)).perform(get("/api/analyses/999/test-execution/log")).andExpect(status().isNotFound());
        long other = analysis();
        mvc(runner(false, 5)).perform(get("/api/analyses/" + other + "/test-execution/log")).andExpect(status().isNotFound());
    }

    // ---- POST

    @Test
    void postOfAnUnknownAnalysisIsNotFound() throws Exception {
        mvc(runner(true, 5)).perform(post("/api/analyses/999/test-execution")).andExpect(status().isNotFound());
    }

    @Test
    void postBeforeTheTestImpactResultExistsIsAConflict() throws Exception {
        long id = runs.accept(com.repoimpact.store.RunRequest.from(new com.repoimpact.github.WebhookEvent(
                com.repoimpact.github.WebhookEvent.Kind.PUSH, "acme/shop", "main", ExecutionFixtures.BASE, ExecutionFixtures.HEAD,
                null, null, "late"))).runId();
        runs.complete(id, new com.repoimpact.impact.CommitImpact(new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(),
                List.of()), List.of()));
        mvc(runner(true, 5)).perform(post("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void whenDisabledPostRecordsNotExecutedAndAnswers200() throws Exception {
        long id = analysis();
        mvc(runner(false, 5)).perform(post("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_EXECUTED"))
                .andExpect(jsonPath("$.reason").value(containsString("EXECUTION_DISABLED")))
                .andExpect(jsonPath("$.counts.selected").value(2))
                .andExpect(jsonPath("$.counts.notRun").value(2))
                .andExpect(jsonPath("$.existingRun").value(false));
        org.junit.jupiter.api.Assertions.assertTrue(queued.isEmpty());
    }

    @Test
    void anAcceptedRequestIs202WithTheQueuedRun() throws Exception {
        long id = analysis();
        mvc(runner(true, 5)).perform(post("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.existingRun").value(false))
                .andExpect(jsonPath("$.counts.selected").value(2))
                .andExpect(jsonPath("$.includeOptional").value(false));
    }

    @Test
    void aDuplicateRequestReturnsTheExistingRunNot409() throws Exception {
        long id = analysis();
        MockMvc mvc = mvc(runner(true, 5));
        String first = mvc.perform(post("/api/analyses/" + id + "/test-execution")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.existingRun").value(true))
                .andExpect(jsonPath("$.status").value("QUEUED"));
        org.junit.jupiter.api.Assertions.assertEquals(1, queued.size());
        org.junit.jupiter.api.Assertions.assertTrue(first.contains("\"runId\""));
    }

    @Test
    void aFullQueueAnswers503AndStoresNothing() throws Exception {
        long a = analysis();
        long b = analysis();
        MockMvc mvc = mvc(runner(true, 1));
        mvc.perform(post("/api/analyses/" + a + "/test-execution")).andExpect(status().isAccepted());
        mvc.perform(post("/api/analyses/" + b + "/test-execution"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").exists());
        org.junit.jupiter.api.Assertions.assertTrue(store.latest(b).isEmpty());
    }

    @Test
    void includeOptionalAddsTheOptionalTests() throws Exception {
        long id = analysis();
        mvc(runner(true, 5)).perform(post("/api/analyses/" + id + "/test-execution?includeOptional=true"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.includeOptional").value(true))
                .andExpect(jsonPath("$.counts.selected").value(3));
    }

    @Test
    void aPullRequestWithAnUnknownHeadRepositoryAnswers200NotExecuted() throws Exception {
        long id = analysis();
        TestExecutionRunner unknownHead = new TestExecutionRunner(runs, tia, store, queued::add, true,
                () -> new TestExecutionRunner.Engine(neverRuns,
                        new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                (run, target) -> { }, run -> Optional.empty(), new Redactor(), 5, null);
        mvc(unknownHead).perform(post("/api/analyses/" + id + "/test-execution"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_EXECUTED"))
                .andExpect(jsonPath("$.reason").value(containsString("HEAD_REPOSITORY_UNKNOWN")));
        org.junit.jupiter.api.Assertions.assertTrue(queued.isEmpty());
    }
}
