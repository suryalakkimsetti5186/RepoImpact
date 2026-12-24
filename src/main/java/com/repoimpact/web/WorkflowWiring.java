package com.repoimpact.web;

import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.workflow.CommentScheduler;
import com.repoimpact.workflow.PipelineCoordinator;
import com.repoimpact.workflow.StartupReconciler;
import com.repoimpact.workflow.WorkflowSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Milestone 7.4c wiring of the automatic workflow. All three switches default to false, so a default installation
 * behaves exactly as before: nothing is executed and nothing is commented automatically.
 *
 * <pre>
 * repoimpact.auto-run-tests=false      request execution of the selected tests after analysis and test impact
 * repoimpact.auto-comment=false        publish pull request comments for finished results
 * repoimpact.run-tests-on-push=false   let push events take part in automatic execution (needs auto-run-tests)
 * </pre>
 *
 * Automatic commenting additionally needs the Phase 7.3 settings ({@code repoimpact.github.comments.enabled=true}
 * and a token); without them the scheduler does nothing.
 */
@Configuration
public class WorkflowWiring {

    @Bean
    public WorkflowSettings workflowSettings(@Value("${repoimpact.auto-run-tests:false}") String autoRunTests,
                                             @Value("${repoimpact.auto-comment:false}") String autoComment,
                                             @Value("${repoimpact.run-tests-on-push:false}") String runTestsOnPush) {
        return WorkflowSettings.parse(autoRunTests, autoComment, runTestsOnPush);
    }

    @Bean
    public CommentScheduler commentScheduler(WorkflowSettings settings, PrCommentService comments,
<<<<<<< HEAD
                                             @Value("${repoimpact.comment-queue-capacity:50}") int queueCapacity,
                                             org.springframework.beans.factory.ObjectProvider<com.repoimpact.workflow.RetryCoordinator> retries) {
=======
                                             @Value("${repoimpact.comment-queue-capacity:50}") int queueCapacity) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        if (settings.autoComment() && !comments.enabled()) {
            System.err.println("repoimpact.auto-comment is on but repoimpact.github.comments.enabled is off: "
                    + "no comments will be published");
        }
        CommentScheduler.Publisher publisher = new CommentScheduler.Publisher() {
            @Override
            public boolean enabled() {
                return comments.enabled();
            }

            @Override
            public PrCommentService.Result publish(long analysisId) throws GitHubApiException {
                return comments.publish(analysisId);
            }
        };
<<<<<<< HEAD
        CommentScheduler scheduler = CommentScheduler.withOwnWorker(publisher, settings.autoComment(), queueCapacity, System.err::println);
        scheduler.setRetries(retries.getIfAvailable());
        return scheduler;
=======
        return CommentScheduler.withOwnWorker(publisher, settings.autoComment(), queueCapacity, System.err::println);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    }

    @Bean
    public PipelineCoordinator pipelineCoordinator(WorkflowSettings settings, AnalysisStore analyses,
                                                   TestImpactStore testImpact, TestExecutionStore executions,
                                                   TestExecutionRunner runner, CommentScheduler comments) {
        runner.automaticPushes(settings.runTestsOnPush());
        PipelineCoordinator coordinator = new PipelineCoordinator(settings, analyses, testImpact, executions,
                runner::requestAutomatic, comments, System.err::println);
        runner.onFinished(coordinator::executionFinished);
        return coordinator;
    }

    /**
     * Fills in workflow steps that have no record after a restart (see {@link StartupReconciler}). It runs once, on its
     * own thread, after the application is up, and does nothing unless auto-run-tests or auto-comment is on.
     */
    @Bean
    public StartupReconciler startupReconciler(WorkflowSettings settings, AnalysisStore analyses,
                                               TestExecutionStore executions, PipelineCoordinator coordinator,
                                               CommentScheduler scheduler, PrCommentService comments,
                                               @Value("${repoimpact.reconcile.lookback-hours:24}") long lookbackHours,
                                               @Value("${repoimpact.reconcile.max-items:20}") int maxItems,
                                               @Value("${repoimpact.reconcile.max-comment-attempts:3}") int maxCommentAttempts) {
        return new StartupReconciler(settings, analyses, executions, coordinator, scheduler,
                StartupReconciler.Comments.of(comments),
                new StartupReconciler.Limits(java.time.Duration.ofHours(lookbackHours), maxItems, maxCommentAttempts),
                java.time.Clock.systemUTC(), System.err::println);
    }

    @Bean
    public ApplicationRunner reconcileAtStartup(StartupReconciler reconciler,
                                                @Value("${repoimpact.reconcile.enabled:true}") boolean enabled) {
        return args -> {
            if (!enabled) {
                return;
            }
            java.util.concurrent.ExecutorService single = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "startup-reconcile");
                t.setDaemon(true);
                return t;
            });
            reconciler.startIn(single);
            single.shutdown(); // the one task still runs to the end
        };
    }
}
