package com.repoimpact.ops;

import com.repoimpact.metrics.Family;
import com.repoimpact.metrics.MetricsRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * What the metrics endpoints expose: the in-memory per-instance metrics plus the database-derived gauges. A database
 * failure never fails a scrape: the in-memory metrics are still returned, with {@code repoimpact_metrics_db_error 1}.
 */
public final class OpsMetrics {

    private final MetricsRegistry registry;
    private final DatabaseMetrics database;
    private final String instanceId;

    public OpsMetrics(MetricsRegistry registry, DatabaseMetrics database, String instanceId) {
        this.registry = registry;
        this.database = database;
        this.instanceId = instanceId;
    }

    public String instanceId() {
        return instanceId;
    }

    public List<Family> scrape() {
        List<Family> out = new ArrayList<>(registry.snapshot());
        boolean failed = false;
        try {
            out.addAll(database.families());
        } catch (RuntimeException e) {
            failed = true;
        }
        out.add(new Family("repoimpact_metrics_db_error", "gauge",
                "1 when the database-derived metrics could not be read in this scrape.", "instance",
                List.of(new Family.Sample("", Map.of(), failed ? 1 : 0))));
        out.sort(Comparator.comparing(Family::name));
        return out;
    }
}
