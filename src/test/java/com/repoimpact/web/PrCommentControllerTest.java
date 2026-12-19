package com.repoimpact.web;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.Redactor;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.pr.Deadline;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.GitHubApiException.Kind;
import com.repoimpact.pr.InMemoryPrCommentStore;
import com.repoimpact.pr.PrCommentRenderer;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.pr.PullRequestCommentApi;
import com.repoimpact.pr.RemoteComment;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The Phase 7.3 HTTP layer without security (see PrCommentSecurityTest): status codes and bodies. No real GitHub. */
class PrCommentControllerTest {

    private static final String TOKEN = "ghp_" + "Q".repeat(36);

    static final class ScriptedApi implements PullRequestCommentApi {
        final List<String> calls = new ArrayList<>();
        final List<RemoteComment> comments = new ArrayList<>();
        GitHubApiException fail;
        private long next = 500;

        @Override
        public synchronized List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException {
            calls.add("list");
            return List.copyOf(comments);
        }

        @Override
        public synchronized RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException {
            calls.add("create");
            if (fail != null) {
                throw fail;
            }
            RemoteComment c = new RemoteComment(++next, body, "https://example.test/c/" + next);
            comments.add(c);
            return c;
        }

        @Override
        public synchronized RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException {
            calls.add("update");
            throw new GitHubApiException(Kind.NOT_FOUND, 404, 0, "gone");
        }
    }

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    private final ScriptedApi api = new ScriptedApi();
    private int deliveries;

    private MockMvc mvc(boolean enabled) {
        PrCommentService service = new PrCommentService(runs, tia, executions, new InMemoryPrCommentStore(), api,
                new PrCommentRenderer(), new Redactor(List.of(TOKEN)), enabled, Duration.ofSeconds(20), Clock.systemUTC());
        return MockMvcBuilders.standaloneSetup(new PrCommentController(service)).build();
    }

    private long analysis() {
        return ExecutionFixtures.completedAnalysis(runs, tia, "acme/shop", "pc-" + (++deliveries));
    }

    @Test
    void stateOfAnAnalysisThatWasNeverCommentedIsNotFoundWithAMarker() throws Exception {
        long id = analysis();
        mvc(true).perform(get("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("NOT_POSTED"))
                .andExpect(jsonPath("$.commentsEnabled").value(true));
        mvc(false).perform(get("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.commentsEnabled").value(false));
    }

    @Test
    void postingCreatesTheCommentAndTheStateIsReadable() throws Exception {
        long id = analysis();
        MockMvc mvc = mvc(true);
        mvc.perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("POSTED"))
                .andExpect(jsonPath("$.commentUrl").value("https://example.test/c/501"))
                .andExpect(jsonPath("$.analysisId").value((int) id));
        mvc.perform(get("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.repository").value("acme/shop"))
                .andExpect(jsonPath("$.prNumber").value(3))
                .andExpect(jsonPath("$.attempts").value(1))
                .andExpect(jsonPath("$.commentUrl").value("https://example.test/c/501"))
                .andExpect(content().string(not(containsString("repoimpact:pr-report"))));
    }

    @Test
    void postingTheSameReportAgainIsUnchanged() throws Exception {
        long id = analysis();
        MockMvc mvc = mvc(true);
        mvc.perform(post("/api/analyses/" + id + "/pr-comment")).andExpect(status().isOk());
        api.calls.clear();
        mvc.perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("UNCHANGED"));
        assertEquals(List.of(), api.calls);
    }

    @Test
    void whileDisabledNothingIsSentAndTheAnswerSaysWhy() throws Exception {
        long id = analysis();
        mvc(false).perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NOT_POSTED"))
                .andExpect(jsonPath("$.reason").value("COMMENTS_DISABLED"));
        assertEquals(List.of(), api.calls);
    }

    @Test
    void aPushAnalysisIsNotAPullRequest() throws Exception {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", "a".repeat(40),
                "b".repeat(40), null, "push", "push-1"))).runId();
        runs.complete(id, new com.repoimpact.impact.CommitImpact(
                new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        mvc(true).perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NOT_POSTED"))
                .andExpect(jsonPath("$.reason").value("NOT_A_PULL_REQUEST"));
        assertEquals(List.of(), api.calls);
    }

    @Test
    void anUnknownAnalysisIsNotFound() throws Exception {
        mvc(true).perform(post("/api/analyses/99999/pr-comment"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void anAnalysisThatIsNotCompleteIsAConflict() throws Exception {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", "a".repeat(40),
                "b".repeat(40), 3, "opened", "pending-1"))).runId();
        mvc(true).perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
        assertEquals(List.of(), api.calls);
    }

    @Test
    void anOlderAnalysisIsReportedAsNotPostedBecauseANewerOneExists() throws Exception {
        long older = analysis();
        analysis();
        mvc(true).perform(post("/api/analyses/" + older + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NOT_POSTED"))
                .andExpect(jsonPath("$.reason").value("SUPERSEDED_BY_NEWER_ANALYSIS"));
        assertEquals(List.of(), api.calls);
    }

    @Test
    void aRateLimitIs503WithRetryAfter() throws Exception {
        long id = analysis();
        api.fail = new GitHubApiException(Kind.RATE_LIMITED, 429, 120, "GitHub rate limit reached");
        mvc(true).perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "120"))
                .andExpect(jsonPath("$.error").value("GitHub rate limit reached"));
    }

    @Test
    void aTemporaryGitHubProblemIs503WithADefaultRetryAfter() throws Exception {
        long id = analysis();
        api.fail = new GitHubApiException(Kind.TEMPORARY_FAILURE, 502, 0, "GitHub did not answer");
        mvc(true).perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "30"));
    }

    @Test
    void aMissingConfigurationIs503() throws Exception {
        long id = analysis();
        api.fail = new GitHubApiException(Kind.NOT_CONFIGURED, "No GitHub token is configured");
        mvc(true).perform(post("/api/analyses/" + id + "/pr-comment")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void aGitHubRefusalIs502AndNeverShowsTheToken() throws Exception {
        long id = analysis();
        api.fail = new GitHubApiException(Kind.FORBIDDEN, 403, 0, "GitHub answered 403 for " + TOKEN);
        MockMvc mvc = mvc(true);
        mvc.perform(post("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isBadGateway())
                .andExpect(content().string(not(containsString(TOKEN))))
                .andExpect(jsonPath("$.error").value(containsString("403")));
        mvc.perform(get("/api/analyses/" + id + "/pr-comment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(content().string(not(containsString(TOKEN))))
                .andExpect(jsonPath("$.lastError").value(containsString("403")));
    }
}
