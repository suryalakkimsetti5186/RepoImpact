package com.repoimpact.web;

import com.repoimpact.exec.AnalysisSupersession;
import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.PendingRunDispatcher;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.JdbcRetryStore;
import com.repoimpact.store.RetryStore;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.workflow.CommentScheduler;
import com.repoimpact.workflow.FailureClassifier;
import com.repoimpact.workflow.RetryCoordinator;
import com.repoimpact.workflow.RetryDispatcher;
import com.repoimpact.workflow.RetryPolicy;
import com.repoimpact.workflow.RetrySettings;
import com.repoimpact.workflow.RetrySweeper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Phase 7.5c: failure classification and bounded retries. With repoimpact.retry.enabled=false none of these beans
 * exist, nothing is classified or recorded, and every failure stays final exactly as in Phase 7.5b. Test executions are
 * never retried automatically in either mode.
 */
@Configuration
public class RetryWiring {

    /** Always built, so a wrong value fails the start instead of silently changing how often work is repeated. */
    @Bean
    public RetrySettings retrySettings(@Value("${repoimpact.retry.enabled:true}") String enabled,
                                       @Value("${repoimpact.retry.max-attempts:3}") String maxAttempts,
                                       @Value("${repoimpact.retry.initial-delay-seconds:30}") String initial,
                                       @Value("${repoimpact.retry.max-delay-seconds:600}") String max,
                                       @Value("${repoimpact.retry.multiplier:2.0}") String multiplier,
                                       @Value("${repoimpact.retry.jitter:0.2}") String jitter,
                                       @Value("${repoimpact.retry.retry-unknown:false}") String retryUnknown,
                                       @Value("${repoimpact.retry.sweep-interval-seconds:15}") String sweep,
                                       @Value("${repoimpact.retry.stale-dispatch-seconds:300}") String stale) {
        return RetrySettings.parse(enabled, maxAttempts, initial, max, multiplier, jitter, retryUnknown, sweep, stale);
    }

    @Bean
    @ConditionalOnProperty(name = "repoimpact.retry.enabled", havingValue = "true", matchIfMissing = true)
    public RetryStore retryStore(DataSource dataSource) {
        return new JdbcRetryStore(dataSource);
    }

    @Bean
    @ConditionalOnProperty(name = "repoimpact.retry.enabled", havingValue = "true", matchIfMissing = true)
    public RetryCoordinator retryCoordinator(RetryStore store, RetrySettings settings) {
        return new RetryCoordinator(store, new RetryPolicy(settings), new FailureClassifier());
    }

    @Bean
    @ConditionalOnProperty(name = "repoimpact.retry.enabled", havingValue = "true", matchIfMissing = true)
    public RetryDispatcher retryDispatcher(RetryStore store, AnalysisStore analyses, ImpactJob job,
                                           ThreadPoolExecutor analysisExecutor, TestImpactRunner testImpact,
                                           CommentScheduler comments, RetrySettings settings) {
        return new RetryDispatcher(store, analyses,
                run -> analysisExecutor.execute(() -> job.run(run.id(), PendingRunDispatcher.eventOf(run))),
                testImpact::recompute, comments::schedule, new AnalysisSupersession(analyses), settings);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "repoimpact.retry.enabled", havingValue = "true", matchIfMissing = true)
    public RetrySweeper retrySweeper(RetryDispatcher dispatcher, RetrySettings settings) {
        RetrySweeper sweeper = new RetrySweeper(dispatcher, settings.sweepInterval());
        sweeper.start();
        return sweeper;
    }

    /** Starts retries that were already due when the application came up (scheduled before a restart). */
    @Bean
    @ConditionalOnProperty(name = "repoimpact.retry.enabled", havingValue = "true", matchIfMissing = true)
    public ApplicationRunner startPendingRetries(RetrySweeper sweeper) {
        return args -> sweeper.sweep();
    }
}
