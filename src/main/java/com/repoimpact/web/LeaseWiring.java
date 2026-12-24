package com.repoimpact.web;

import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.JdbcLeaseStore;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.LeaseRecovery;
import com.repoimpact.workflow.LeaseSettings;
import com.repoimpact.workflow.LeaseSweeper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;

/**
 * Phase 7.5b: database leases, heartbeats and lease-based recovery. With repoimpact.lease.enabled=false none of these
 * beans exist and the application keeps the single-instance behaviour of Phase 7.5a (interrupt everything left
 * RUNNING at start-up), which is only safe when exactly one instance uses the database.
 */
@Configuration
public class LeaseWiring {

    /** Always built, so a wrong value fails the start instead of silently turning leases off. */
    @Bean
    public LeaseSettings leaseSettings(@Value("${repoimpact.lease.enabled:true}") String enabled,
                                       @Value("${repoimpact.lease.ttl-seconds:120}") String ttl,
                                       @Value("${repoimpact.lease.heartbeat-seconds:30}") String heartbeat,
                                       @Value("${repoimpact.lease.orphan-grace-seconds:300}") String grace,
                                       @Value("${repoimpact.lease.recovery-interval-seconds:60}") String sweep,
                                       @Value("${repoimpact.instance-id:}") String instanceId) {
        return LeaseSettings.parse(enabled, ttl, heartbeat, grace, sweep, instanceId);
    }

    @Bean
    @ConditionalOnProperty(name = "repoimpact.lease.enabled", havingValue = "true", matchIfMissing = true)
    public LeaseStore leaseStore(DataSource dataSource) {
        return new JdbcLeaseStore(dataSource);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "repoimpact.lease.enabled", havingValue = "true", matchIfMissing = true)
    public LeaseKeeper leaseKeeper(LeaseStore leases, LeaseSettings settings) {
        String id = settings.instanceId() == null || settings.instanceId().isBlank()
                ? LeaseKeeper.newInstanceId() : settings.instanceId();
        LeaseKeeper keeper = new LeaseKeeper(leases, id, settings.ttl(), settings.heartbeat());
        keeper.start();
        return keeper;
    }

    @Bean
    @ConditionalOnProperty(name = "repoimpact.lease.enabled", havingValue = "true", matchIfMissing = true)
    public LeaseRecovery leaseRecovery(AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions,
                                       LeaseStore leases, LeaseKeeper keeper, LeaseSettings settings,
                                       TestExecutionRunner runner) {
        // Containers are removed per run: another instance's containers must never be touched.
        return new LeaseRecovery(analyses, testImpact, executions, leases, keeper, settings.orphanGrace(),
                Clock.systemUTC(), runner::removeLeftovers);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "repoimpact.lease.enabled", havingValue = "true", matchIfMissing = true)
    public LeaseSweeper leaseSweeper(LeaseRecovery recovery, LeaseSettings settings,
                                     org.springframework.beans.factory.ObjectProvider<com.repoimpact.github.PendingRunDispatcher> pending,
                                     org.springframework.beans.factory.ObjectProvider<java.util.concurrent.ThreadPoolExecutor> pool) {
        LeaseSweeper sweeper = new LeaseSweeper(recovery, settings.recoveryInterval());
        sweeper.setAfterSweep(() -> {
            com.repoimpact.github.PendingRunDispatcher dispatcher = pending.getIfAvailable();
            java.util.concurrent.ThreadPoolExecutor workers = pool.getIfAvailable();
            if (dispatcher != null && workers != null) {
                dispatcher.redispatchStale(java.time.Instant.now().minus(settings.orphanGrace()), () -> workers.getQueue().isEmpty());
            }
        });
        sweeper.start();
        return sweeper;
    }

    /** The start-up pass: interrupts only runs whose lease has expired (or that never had one and are old enough). */
    @Bean
    @ConditionalOnProperty(name = "repoimpact.lease.enabled", havingValue = "true", matchIfMissing = true)
    public ApplicationRunner recoverExpiredLeases(LeaseRecovery recovery,
                                                  @Value("${repoimpact.recovery.interrupt-running:true}") boolean enabled) {
        return args -> {
            if (enabled) {
                LeaseRecovery.Result r = recovery.recover();
                if (r.total() > 0) {
                    System.out.println("Marked " + r.analyses().size() + " analyses, " + r.testImpact().size()
                            + " test impact runs and " + r.executions().size() + " test executions as INTERRUPTED (lease expired)");
                }
                if (r.skippedValid() > 0) {
                    System.out.println("Left " + r.skippedValid() + " runs alone: their lease is still held by a live worker");
                }
            }
        };
    }
}
