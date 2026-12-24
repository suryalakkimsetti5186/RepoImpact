package com.repoimpact.web;

import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.PendingRunDispatcher;
import com.repoimpact.github.RepositoryManager;
import com.repoimpact.github.WebhookService;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.JdbcAnalysisStore;
import com.repoimpact.store.JdbcTestImpactStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.workflow.StaleRunRecovery;
import com.repoimpact.store.JdbcSourceStore;
import com.repoimpact.store.SourceStore;
<<<<<<< HEAD
import org.springframework.beans.factory.ObjectProvider;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import org.springframework.boot.ApplicationRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Builds the webhook pipeline from configuration. */
@Configuration
public class WebhookWiring {

    @Bean
    public AnalysisStore analysisStore(DataSource dataSource) {
        return new JdbcAnalysisStore(dataSource);
    }

    @Bean
    public TestImpactStore testImpactStore(DataSource dataSource) {
        return new JdbcTestImpactStore(dataSource);
    }

    @Bean
    public RepositoryManager repositoryManager(@Value("${repoimpact.workspace}") String workspace,
                                               @Value("${repoimpact.github.base-url}") String baseUrl,
                                               @Value("${repoimpact.github.token:}") String token) {
        return new RepositoryManager(Path.of(workspace), baseUrl, token);
    }

    /** A bounded queue: when it is full the webhook answers 503 and GitHub can redeliver. */
    @Bean(destroyMethod = "shutdown")
    public ThreadPoolExecutor analysisExecutor(@Value("${repoimpact.worker-threads:2}") int threads,
                                               @Value("${repoimpact.queue-capacity:50}") int capacity) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity),
                r -> {
                    Thread t = new Thread(r, "impact-analysis");
                    t.setDaemon(true);
                    return t;
                });
    }

    @Bean
    public TestImpactRunner testImpactRunner(AnalysisStore store, TestImpactStore testImpactStore,
<<<<<<< HEAD
                                             RepositoryManager repositories, ThreadPoolExecutor analysisExecutor,
                                             ObjectProvider<com.repoimpact.workflow.LeaseKeeper> leases,
                                             ObjectProvider<com.repoimpact.workflow.RetryCoordinator> retries) {
        TestImpactRunner runner = new TestImpactRunner(store, testImpactStore, repositories, analysisExecutor);
        runner.setLeases(leases.getIfAvailable());
        runner.setRetries(retries.getIfAvailable());
        return runner;
=======
                                             RepositoryManager repositories, ThreadPoolExecutor analysisExecutor) {
        return new TestImpactRunner(store, testImpactStore, repositories, analysisExecutor);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    }

    @Bean
    public SourceStore sourceStore(DataSource dataSource) {
        return new JdbcSourceStore(dataSource);
    }

    @Bean
    public ImpactJob impactJob(AnalysisStore store, RepositoryManager repositories, TestImpactRunner testImpactRunner,
<<<<<<< HEAD
                               com.repoimpact.workflow.PipelineCoordinator coordinator,
                               ObjectProvider<com.repoimpact.workflow.LeaseKeeper> leases,
                               ObjectProvider<com.repoimpact.workflow.RetryCoordinator> retries) {
        ImpactJob job = new ImpactJob(repositories, store);
        job.setLeases(leases.getIfAvailable());
        job.setRetries(retries.getIfAvailable());
=======
                               com.repoimpact.workflow.PipelineCoordinator coordinator) {
        ImpactJob job = new ImpactJob(repositories, store);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        job.setAfterAnalysis((runId, prepared) -> {
            testImpactRunner.afterAnalysis(runId, prepared);
            coordinator.afterImpact(runId); // does nothing unless auto-run-tests or auto-comment is on
        });
        return job;
    }

    @Bean
    public WebhookService webhookService(@Value("${repoimpact.github.webhook-secret:}") String secret,
                                         @Value("${repoimpact.github.allowed-repositories:}") String allowed,
                                         AnalysisStore store, ImpactJob job, SourceStore sources,
                                         ThreadPoolExecutor analysisExecutor) {
        Set<String> repos = Arrays.stream(allowed.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        return new WebhookService(secret, repos, store, job, analysisExecutor, sources);
    }

    /**
     * Crash safety: webhooks that were accepted but never analysed (the process died in between) are handed to the
     * workers again once the application is up. Runs created after this bean was built are never touched.
     */
    @Bean
    public PendingRunDispatcher pendingRunDispatcher(AnalysisStore store, ImpactJob job, ThreadPoolExecutor analysisExecutor) {
        return new PendingRunDispatcher(store, job, analysisExecutor, Instant.now());
    }

    @Bean
    public ApplicationRunner redispatchPendingRuns(PendingRunDispatcher dispatcher,
                                                   @Value("${repoimpact.recovery.redispatch-pending:true}") boolean enabled) {
        return args -> {
            if (enabled) {
                int started = dispatcher.dispatchOrphans();
                if (started > 0) {
                    System.out.println("Re-dispatched " + started + " analyses that were accepted before the last shutdown");
                }
            }
        };
    }

    /** Built once at start-up: RUNNING rows started before this instant have no worker any more. */
    @Bean
    public StaleRunRecovery staleRunRecovery(AnalysisStore store, TestImpactStore testImpactStore) {
        return new StaleRunRecovery(store, testImpactStore, Instant.now());
    }

    @Bean
    public ApplicationRunner interruptStaleRuns(StaleRunRecovery recovery,
<<<<<<< HEAD
                                                @Value("${repoimpact.recovery.interrupt-running:true}") boolean enabled,
                                                ObjectProvider<com.repoimpact.workflow.LeaseKeeper> leases) {
        // With leases on, LeaseWiring recovers only runs whose lease expired; interrupting every RUNNING row here would
        // kill runs of other live instances.
        boolean leasesOn = leases.getIfAvailable() != null;
        return args -> {
            if (enabled && !leasesOn) {
=======
                                                @Value("${repoimpact.recovery.interrupt-running:true}") boolean enabled) {
        return args -> {
            if (enabled) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                StaleRunRecovery.Result r = recovery.recover();
                if (r.total() > 0) {
                    System.out.println("Marked " + r.analyses().size() + " analyses and " + r.testImpact().size()
                            + " test impact runs as INTERRUPTED after the last shutdown");
                }
            }
        };
    }
}
