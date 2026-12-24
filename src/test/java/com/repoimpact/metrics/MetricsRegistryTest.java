package com.repoimpact.metrics;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The built-in registry: counting, histograms, the bounded-label guard and thread safety. */
class MetricsRegistryTest {

    private final MetricsRegistry registry = new MetricsRegistry();

    private static Family family(List<Family> all, String name) {
        return all.stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void countersStartAtZeroAndCountPerLabelSet() {
        assertEquals(0, registry.counter(Metrics.JOBS_SUBMITTED, "analysis"));
        registry.inc(Metrics.JOBS_SUBMITTED, "analysis");
        registry.inc(Metrics.JOBS_SUBMITTED, "analysis");
        registry.inc(Metrics.JOBS_SUBMITTED, "execution");
        assertEquals(2, registry.counter(Metrics.JOBS_SUBMITTED, "analysis"));
        assertEquals(1, registry.counter(Metrics.JOBS_SUBMITTED, "execution"));
    }

    @Test
    void unknownMetricsAreIgnoredAndNeverThrow() {
        registry.inc("not_a_metric", "x");
        registry.observe("not_a_metric", 1.0, "x");
        assertEquals(0, registry.counter("not_a_metric", "x"));
    }

    @Test
    void labelValuesThatAreNotFixedWordsBecomeOther() {
        registry.inc(Metrics.JOBS_SUBMITTED, "acme/shop");          // a repository name must never become a label
        registry.inc(Metrics.JOBS_SUBMITTED, "A1B2C3");              // nor an id or a commit
        registry.inc(Metrics.JOBS_SUBMITTED, (String) null);
        registry.inc(Metrics.JOBS_SUBMITTED, "x".repeat(40));
        assertEquals(4, registry.counter(Metrics.JOBS_SUBMITTED, "other"));
        for (Family.Sample s : family(registry.snapshot(), Metrics.JOBS_SUBMITTED).samples()) {
            assertEquals("other", s.labels().get("kind"));
        }
    }

    @Test
    void missingLabelValuesBecomeOther() {
        registry.inc(Metrics.JOBS_FINISHED, "analysis");
        assertEquals(1, registry.counter(Metrics.JOBS_FINISHED, "analysis", "other"));
    }

    @Test
    void theNumberOfSeriesIsBoundedAndTheOverflowIsCounted() {
        // 100 distinct valid values is the cap; none of them is "other" so every one is a new series
        for (int i = 0; i < 150; i++) {
            registry.inc(Metrics.JOBS_SUBMITTED, "k" + "abcdefghij".charAt(i % 10) + "_".repeat(i / 10 % 15 + 1));
        }
        Family f = family(registry.snapshot(), Metrics.JOBS_SUBMITTED);
        assertTrue(f.samples().size() <= MetricsRegistry.MAX_SERIES);
        long counted = f.samples().stream().mapToLong(x -> (long) x.value()).sum();
        long dropped = (long) family(registry.snapshot(), Metrics.DROPPED).samples().get(0).value();
        assertEquals(150, counted + dropped, "every update is either counted or reported as dropped");
        assertTrue(dropped > 0);
    }

    @Test
    void histogramsCountSumAndBucketCumulatively() {
        registry.observe(Metrics.JOB_DURATION, 0.2, "analysis", "completed");
        registry.observe(Metrics.JOB_DURATION, 3, "analysis", "completed");
        registry.observe(Metrics.JOB_DURATION, 100000, "analysis", "completed");
        registry.observe(Metrics.JOB_DURATION, -5, "analysis", "completed"); // counts as zero
        assertEquals(4, registry.observations(Metrics.JOB_DURATION, "analysis", "completed"));
        Family f = family(registry.snapshot(), Metrics.JOB_DURATION);
        assertEquals("histogram", f.type());
        double le05 = 0, le5 = 0, inf = 0, count = 0, sum = 0;
        for (Family.Sample s : f.samples()) {
            if (s.suffix().equals("_bucket") && "0.5".equals(s.labels().get("le"))) le05 = s.value();
            if (s.suffix().equals("_bucket") && "5".equals(s.labels().get("le"))) le5 = s.value();
            if (s.suffix().equals("_bucket") && "+Inf".equals(s.labels().get("le"))) inf = s.value();
            if (s.suffix().equals("_count")) count = s.value();
            if (s.suffix().equals("_sum")) sum = s.value();
        }
        assertEquals(2.0, le05, "0.2 and the negative value");
        assertEquals(3.0, le5, "buckets are cumulative");
        assertEquals(4.0, inf);
        assertEquals(4.0, count);
        assertEquals(100003.2, sum, 0.001);
    }

    @Test
    void everyDeclaredMetricIsPresentInTheSnapshotEvenWithoutSamples() {
        List<Family> all = registry.snapshot();
        for (String name : Metrics.COUNTERS.keySet()) {
            assertEquals("instance", family(all, name).source());
        }
        for (String name : Metrics.HISTOGRAMS.keySet()) {
            assertEquals("histogram", family(all, name).type());
        }
        assertFalse(family(all, Metrics.DROPPED).samples().isEmpty());
    }

    @Test
    void nullRegistryHelpersDoNothing() {
        MetricsRegistry.count(null, Metrics.JOBS_SUBMITTED, "analysis");
        MetricsRegistry.time(null, Metrics.JOB_DURATION, 1, "analysis", "completed");
    }

    @Test
    void countingIsThreadSafe() throws Exception {
        int threads = 8;
        int each = 5000;
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            ts[i] = new Thread(() -> {
                try {
                    go.await();
                    for (int j = 0; j < each; j++) {
                        registry.inc(Metrics.JOBS_SUBMITTED, "analysis");
                        registry.observe(Metrics.JOB_QUEUE_WAIT, 1, "analysis");
                    }
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        assertNull(failure.get());
        assertEquals((long) threads * each, registry.counter(Metrics.JOBS_SUBMITTED, "analysis"));
        assertEquals((long) threads * each, registry.observations(Metrics.JOB_QUEUE_WAIT, "analysis"));
    }

    @Test
    void aFreshRegistryStartsEmptyLikeARestart() {
        registry.inc(Metrics.JOBS_SUBMITTED, "analysis");
        assertEquals(0, new MetricsRegistry().counter(Metrics.JOBS_SUBMITTED, "analysis"));
    }

    @Test
    void labelMapsAreInDeclaredOrder() {
        registry.inc(Metrics.RETRIES_SCHEDULED, "analysis", "transient");
        Family.Sample s = family(registry.snapshot(), Metrics.RETRIES_SCHEDULED).samples().get(0);
        assertEquals(List.of("kind", "category"), List.copyOf(s.labels().keySet()));
        assertEquals(Map.of("kind", "analysis", "category", "transient"), s.labels());
    }
}
