package com.repoimpact.web;

import com.repoimpact.exec.DockerSandbox;
import com.repoimpact.exec.ExecutionPlanner;
import com.repoimpact.exec.ExecutionSettings;
import com.repoimpact.exec.ExecutionSettingsFactory;
import com.repoimpact.exec.ExecutionWorkers;
import com.repoimpact.exec.ExecutionForkPolicy;
import com.repoimpact.exec.Redactor;
import com.repoimpact.github.SourceHeadResolver;
import com.repoimpact.store.SourceStore;
import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.github.RepositoryManager;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.JdbcTestExecutionStore;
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
import java.util.List;

/**
 * Phase 7.2 wiring. Test execution is OFF unless {@code repoimpact.execution.enabled=true}. While off, no sandbox,
 * planner or Docker setting is built or validated. When on, the settings are validated at start-up, so a weak or
 * incomplete isolation configuration stops the application from starting instead of failing on the first run.
 * Nothing here starts a run by itself: that is wired to the end of the Phase 5 analysis in milestone 7.4.
 */
@Configuration
public class ExecutionWiring {

    @Bean
    public TestExecutionStore testExecutionStore(DataSource dataSource) {
        return new JdbcTestExecutionStore(dataSource);
    }

    @Bean(destroyMethod = "close")
    public ExecutionWorkers executionWorkers(@Value("${repoimpact.execution.max-concurrent:1}") int concurrency,
                                             @Value("${repoimpact.execution.queue-capacity:5}") int queueCapacity) {
        return new ExecutionWorkers(concurrency, queueCapacity);
    }

    @Bean
    public Redactor redactor(@Value("${repoimpact.github.token:}") String githubToken,
                             @Value("${repoimpact.github.webhook-secret:}") String webhookSecret) {
        return new Redactor(List.of(githubToken, webhookSecret));
    }

    @Bean
    public TestExecutionRunner testExecutionRunner(
            AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore store, ExecutionWorkers workers,
            RepositoryManager repositories, Redactor redactor, SourceStore sources,
            @Value("${repoimpact.execution.fork-pull-requests:DENY}") String forkPolicy,
            @Value("${repoimpact.execution.enabled:false}") boolean enabled,
            @Value("${repoimpact.execution.max-concurrent:1}") int concurrency,
            @Value("${repoimpact.execution.queue-capacity:5}") int queueCapacity,
            @Value("${repoimpact.execution.network-mode:OFFLINE_CACHE}") String networkMode,
            @Value("${repoimpact.execution.image:repoimpact/runner:1.0.0}") String image,
            @Value("${repoimpact.execution.cache-volume:}") String cacheVolume,
            @Value("${repoimpact.execution.mirror-network:}") String mirrorNetwork,
            @Value("${repoimpact.execution.mirror-url:}") String mirrorUrl,
            @Value("${repoimpact.execution.docker-binary:}") String dockerBinary,
            @Value("${repoimpact.execution.runtime:}") String runtime,
<<<<<<< HEAD
            @Value("${repoimpact.execution.timeout-minutes:10}") int timeoutMinutes,
            ObjectProvider<com.repoimpact.workflow.LeaseKeeper> leases,
            ObjectProvider<com.repoimpact.workflow.RetryCoordinator> retries) {
=======
            @Value("${repoimpact.execution.timeout-minutes:10}") int timeoutMinutes) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        ExecutionForkPolicy.validate(forkPolicy);
        TestExecutionRunner.Engine engine = null;
        if (enabled) {
            ExecutionSettings settings = ExecutionSettingsFactory.create(networkMode, image, cacheVolume, mirrorNetwork,
                    mirrorUrl, dockerBinary, timeoutMinutes, runtime);
            engine = new TestExecutionRunner.Engine(new DockerSandbox(settings), new ExecutionPlanner(settings));
        }
        TestExecutionRunner.Engine built = engine;
        TestExecutionRunner runner = new TestExecutionRunner(analyses, testImpact, store, workers, enabled, () -> {
            if (built == null) {
                throw new IllegalStateException("test execution is disabled");
            }
            return built;
        }, TestExecutionRunner.mirrorExporter(repositories),
                // The head repository comes from the stored webhook source; unknown or different means fork: not executed.
                new SourceHeadResolver(sources), redactor, Math.max(1, concurrency) + Math.max(0, queueCapacity), null);
        runner.supersededWhen(new com.repoimpact.exec.AnalysisSupersession(analyses));
<<<<<<< HEAD
        com.repoimpact.workflow.LeaseKeeper keeper = leases.getIfAvailable();
        runner.setLeases(keeper);
        runner.setRetries(retries.getIfAvailable());
        if (keeper == null) {
            // Single-instance fallback (repoimpact.lease.enabled=false): everything left active is interrupted and every
            // labelled container removed. With leases on, LeaseWiring recovers only expired runs, one at a time.
            runner.recoverStale();
        }
=======
        runner.recoverStale();
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        return runner;
    }
}
