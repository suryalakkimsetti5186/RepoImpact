package com.repoimpact.web;

import com.repoimpact.exec.Redactor;
import com.repoimpact.pr.GitHubApiClient;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.JdbcPrCommentStore;
import com.repoimpact.pr.PrCommentRenderer;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.pr.PrCommentStore;
import com.repoimpact.pr.PullRequestCommentApi;
import com.repoimpact.pr.Deadline;
import com.repoimpact.pr.RemoteComment;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import org.springframework.beans.factory.annotation.Value;
<<<<<<< HEAD
import org.springframework.beans.factory.ObjectProvider;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Phase 7.3 wiring. GitHub comments are OFF unless {@code repoimpact.github.comments.enabled=true}. While off, no
 * GitHub client is built and no URL or token is validated, so an unset token never stops the application. When on, a
 * missing token or an unsafe API URL stops the start-up with a message that never contains the token.
 * Nothing here calls the service automatically: automatic posting is milestone 7.4.
 */
@Configuration
public class PrCommentWiring {

    @Bean
    public PrCommentStore prCommentStore(DataSource dataSource) {
        return new JdbcPrCommentStore(dataSource);
    }

    @Bean
    public PrCommentService prCommentService(
            AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions, PrCommentStore states,
            @Value("${repoimpact.github.comments.enabled:false}") boolean enabled,
            @Value("${repoimpact.github.api-base-url:https://api.github.com}") String apiBaseUrl,
            @Value("${repoimpact.github.comments.token:}") String commentToken,
            @Value("${repoimpact.github.token:}") String githubToken,
            @Value("${repoimpact.github.webhook-secret:}") String webhookSecret,
            @Value("${repoimpact.github.comments.connect-timeout-seconds:5}") int connectSeconds,
            @Value("${repoimpact.github.comments.request-timeout-seconds:10}") int requestSeconds,
            @Value("${repoimpact.github.comments.max-attempts:3}") int maxAttempts,
            @Value("${repoimpact.github.comments.max-rate-limit-wait-seconds:5}") int maxRateLimitWaitSeconds,
<<<<<<< HEAD
            @Value("${repoimpact.github.comments.total-budget-seconds:20}") int budgetSeconds,
            ObjectProvider<com.repoimpact.workflow.LeaseKeeper> leases) {
=======
            @Value("${repoimpact.github.comments.total-budget-seconds:20}") int budgetSeconds) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        String token = commentToken == null || commentToken.isBlank() ? githubToken : commentToken;
        PullRequestCommentApi api;
        if (enabled) {
            if (token == null || token.isBlank()) {
                throw new IllegalStateException("GitHub comments are enabled but no token is configured: set GITHUB_COMMENT_TOKEN "
                        + "(or GITHUB_TOKEN)");
            }
            api = new GitHubApiClient(apiBaseUrl, token, Duration.ofSeconds(clamp(connectSeconds, 1, 30)),
                    Duration.ofSeconds(clamp(requestSeconds, 1, 60)), clamp(maxAttempts, 1, 5),
                    Duration.ofSeconds(clamp(maxRateLimitWaitSeconds, 0, 30)));
        } else {
            api = new DisabledApi();
        }
        Redactor redactor = new Redactor(List.of(nullToEmpty(commentToken), nullToEmpty(githubToken), nullToEmpty(webhookSecret)));
<<<<<<< HEAD
        PrCommentService service = new PrCommentService(analyses, testImpact, executions, states, api,
                new PrCommentRenderer(redactor), redactor, enabled, Duration.ofSeconds(clamp(budgetSeconds, 5, 60)),
                Clock.systemUTC());
        service.commentLocks(leases.getIfAvailable());
        return service;
=======
        return new PrCommentService(analyses, testImpact, executions, states, api, new PrCommentRenderer(redactor), redactor,
                enabled, Duration.ofSeconds(clamp(budgetSeconds, 5, 60)), Clock.systemUTC());
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** Used while comments are disabled. The service never reaches it; if it ever does, nothing is sent. */
    private static final class DisabledApi implements PullRequestCommentApi {

        private static GitHubApiException off() {
            return new GitHubApiException(GitHubApiException.Kind.NOT_CONFIGURED, "GitHub comments are disabled");
        }

        @Override
        public List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException {
            throw off();
        }

        @Override
        public RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException {
            throw off();
        }

        @Override
        public RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException {
            throw off();
        }
    }
}
