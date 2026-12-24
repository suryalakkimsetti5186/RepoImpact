package com.repoimpact.metrics;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrometheusFormatTest {

    @Test
    void rendersHelpTypeAndSamples() {
        MetricsRegistry r = new MetricsRegistry();
        r.inc(Metrics.JOBS_SUBMITTED, "analysis");
        String text = PrometheusFormat.render(r.snapshot());
        assertTrue(text.contains("# TYPE repoimpact_jobs_submitted_total counter\n"));
        assertTrue(text.contains("# HELP repoimpact_jobs_submitted_total "));
        assertTrue(text.contains("(source: instance)"));
        assertTrue(text.contains("repoimpact_jobs_submitted_total{kind=\"analysis\"} 1\n"));
        assertTrue(text.endsWith("\n"));
    }

    @Test
    void rendersHistogramBucketsSumAndCount() {
        MetricsRegistry r = new MetricsRegistry();
        r.observe(Metrics.JOB_DURATION, 3, "analysis", "completed");
        String text = PrometheusFormat.render(r.snapshot());
        assertTrue(text.contains("repoimpact_job_duration_seconds_bucket{kind=\"analysis\",status=\"completed\",le=\"5\"} 1\n"));
        assertTrue(text.contains("le=\"+Inf\"} 1\n"));
        assertTrue(text.contains("repoimpact_job_duration_seconds_count{kind=\"analysis\",status=\"completed\"} 1\n"));
        assertTrue(text.contains("repoimpact_job_duration_seconds_sum{kind=\"analysis\",status=\"completed\"} 3\n"));
    }

    @Test
    void labelValuesAreEscaped() {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("k", "a\"b\\c\nd");
        String text = PrometheusFormat.render(List.of(new Family("m", "gauge", "h", "database",
                List.of(new Family.Sample("", labels, 2.5)))));
        assertTrue(text.contains("m{k=\"a\\\"b\\\\c\\nd\"} 2.5\n"), text);
        assertTrue(text.contains("(source: database)"));
    }

    @Test
    void wholeNumbersHaveNoDecimalPoint() {
        assertEquals("7", PrometheusFormat.number(7.0));
        assertEquals("0.25", PrometheusFormat.number(0.25));
        assertFalse(PrometheusFormat.CONTENT_TYPE.isEmpty());
        assertTrue(PrometheusFormat.CONTENT_TYPE.startsWith("text/plain; version=0.0.4"));
    }
}
