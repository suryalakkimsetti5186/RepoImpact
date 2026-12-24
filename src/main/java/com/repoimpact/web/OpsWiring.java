package com.repoimpact.web;

import com.repoimpact.exec.Redactor;
import com.repoimpact.github.ImpactJob;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.ops.CancelService;
import com.repoimpact.ops.DatabaseMetrics;
import com.repoimpact.ops.OpsMetrics;
import com.repoimpact.ops.OpsService;
import com.repoimpact.ops.OpsSettings;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.JdbcWorkflowHistory;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.RetryStore;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.WorkflowHistory;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.RetryCoordinator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.Optional;

/**
 * Phase 7.5d: the built-in metrics registry, the operational read service and the cancellation service. No new tables:
 * everything reads or writes what 7.5a to 7.5c already created. Optional components (leases, retries) are looked up
 * lazily, so the endpoints still work, reporting those parts as disabled, when they are switched off.
 */
@Configuration
public class OpsWiring {

    /** Always built, so a wrong value fails the start. */
    @Bean
    public OpsSettings opsSettings(@Value("${repoimpact.ops.metrics.enabled:true}") String metrics,
                                   @Value("${repoimpact.ops.health.stale-pending-seconds:900}") String stale) {
        return OpsSettings.parse(metrics, stale);
    }

    @Bean
    public MetricsRegistry metricsRegistry() {
        return new MetricsRegistry();
    }

    @Bean
    public WorkflowHistory workflowHistory(DataSource dataSource) {
        return new JdbcWorkflowHistory(dataSource);
    }

    @Bean
    public OpsService opsService(AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions,
                                 WorkflowHistory history, ObjectProvider<RetryStore> retries, ObjectProvider<LeaseStore> leases,
                                 OpsSettings settings, @Value("${repoimpact.execution.enabled:false}") boolean execution,
                                 @Value("${repoimpact.github.comments.enabled:false}") boolean comments) {
        var components = new OpsService.Components(leases.getIfAvailable() != null, retries.getIfAvailable() != null, execution, comments);
        return new OpsService(analyses, testImpact, executions, history, () -> Optional.ofNullable(retries.getIfAvailable()),
                () -> Optional.ofNullable(leases.getIfAvailable()), settings, components, Clock.systemUTC());
    }

    @Bean
    public OpsMetrics opsMetrics(MetricsRegistry registry, AnalysisStore analyses, TestImpactStore testImpact,
                                 TestExecutionStore executions, ObjectProvider<RetryStore> retries,
                                 ObjectProvider<LeaseKeeper> keeper, @Value("${repoimpact.instance-id:}") String instanceId) {
        String id = instanceId == null || instanceId.isBlank() ? "local" : instanceId;
        var db = new DatabaseMetrics(analyses, testImpact, executions, () -> Optional.ofNullable(retries.getIfAvailable()), Clock.systemUTC());
        return new OpsMetrics(registry, db, id);
    }

    @Bean
    public CancelService cancelService(AnalysisStore analyses, TestExecutionStore executions, ObjectProvider<RetryCoordinator> retries,
                                       Redactor redactor, MetricsRegistry registry) {
        return new CancelService(analyses, () -> Optional.of(executions), () -> Optional.ofNullable(retries.getIfAvailable()),
                redactor, registry);
    }

    /** After every bean exists, hands the registry to the components that count things. They work without one. */
    @Bean
    public SmartInitializingSingleton attachMetrics(MetricsRegistry registry, ObjectProvider<ImpactJob> job,
                                                    ObjectProvider<TestExecutionRunner> runner,
                                                    ObjectProvider<RetryCoordinator> retries,
                                                    ObjectProvider<LeaseKeeper> keeper,
                                                    ObjectProvider<com.repoimpact.workflow.LeaseRecovery> recovery,
                                                    ObjectProvider<com.repoimpact.workflow.RetryDispatcher> dispatcher) {
        return () -> {
            dispatcher.ifAvailable(d -> d.setMetrics(registry));
            job.ifAvailable(j -> j.setMetrics(registry));
            runner.ifAvailable(r -> r.setMetrics(registry));
            retries.ifAvailable(r -> r.setMetrics(registry));
            keeper.ifAvailable(k -> k.setMetrics(registry));
            recovery.ifAvailable(r -> r.setMetrics(registry));
        };
    }
}
