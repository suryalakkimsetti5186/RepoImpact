package com.repoimpact.metrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/**
 * A small thread-safe in-memory metrics registry (Phase 7.5d). No library is used.
 *
 * <p>Everything held here is <b>per instance and lost when the process restarts</b>. Numbers that must survive a restart
 * or agree between instances are computed from the database instead (see {@code DatabaseMetrics}).
 *
 * <p>Cardinality is bounded by construction:
 * <ul>
 *   <li>only metrics declared in {@link Metrics} can be written; an unknown name is ignored;</li>
 *   <li>a metric accepts exactly its declared label names, and a label value must look like a fixed word
 *       ({@code [a-z_]{1,32}}); anything else (a repository, a commit SHA, an id, a user name, an error text)
 *       is replaced by {@code other};</li>
 *   <li>each metric keeps at most {@link #MAX_SERIES} label combinations; further ones are dropped and counted in
 *       {@code repoimpact_metrics_dropped_total}.</li>
 * </ul>
 * Recording never throws: a metrics problem must not change the outcome of a job.
 */
public final class MetricsRegistry {

    public static final int MAX_SERIES = 100;
    /** Histogram bucket upper bounds in seconds. */
    public static final double[] BUCKETS = {0.5, 1, 2, 5, 10, 30, 60, 120, 300, 600, 1800, 3600};

    private static final Pattern VALUE = Pattern.compile("[a-z_]{1,32}");

    private final Map<String, Map<String, LongAdder>> counters = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Histogram>> histograms = new ConcurrentHashMap<>();
    private final LongAdder dropped = new LongAdder();

    /** Null-safe, never-throwing increment, for workers whose registry is optional. */
    public static void count(MetricsRegistry registry, String name, String... labelValues) {
        if (registry != null) {
            registry.inc(name, labelValues);
        }
    }

    /** Null-safe, never-throwing observation, for workers whose registry is optional. */
    public static void time(MetricsRegistry registry, String name, double seconds, String... labelValues) {
        if (registry != null) {
            registry.observe(name, seconds, labelValues);
        }
    }

    /** Adds one to a counter. {@code labelValues} are in the order the metric declares its labels. */
    public void inc(String name, String... labelValues) {
        try {
            Metrics.Def def = Metrics.COUNTERS.get(name);
            if (def == null) {
                return;
            }
            String key = key(def, labelValues);
            Map<String, LongAdder> series = counters.computeIfAbsent(name, n -> new ConcurrentHashMap<>());
            LongAdder adder = series.get(key);
            if (adder == null) {
                if (series.size() >= MAX_SERIES) {
                    dropped.increment();
                    return;
                }
                adder = series.computeIfAbsent(key, k -> new LongAdder());
            }
            adder.increment();
        } catch (RuntimeException e) {
            dropped.increment();
        }
    }

    /** Records a duration in seconds in a histogram. Negative values count as zero. */
    public void observe(String name, double seconds, String... labelValues) {
        try {
            Metrics.Def def = Metrics.HISTOGRAMS.get(name);
            if (def == null) {
                return;
            }
            String key = key(def, labelValues);
            Map<String, Histogram> series = histograms.computeIfAbsent(name, n -> new ConcurrentHashMap<>());
            Histogram h = series.get(key);
            if (h == null) {
                if (series.size() >= MAX_SERIES) {
                    dropped.increment();
                    return;
                }
                h = series.computeIfAbsent(key, k -> new Histogram());
            }
            h.observe(Math.max(0, seconds));
        } catch (RuntimeException e) {
            dropped.increment();
        }
    }

    /** The current value of one counter series (0 when never incremented). For tests and health rules. */
    public long counter(String name, String... labelValues) {
        Metrics.Def def = Metrics.COUNTERS.get(name);
        if (def == null) {
            return 0;
        }
        Map<String, LongAdder> series = counters.get(name);
        LongAdder a = series == null ? null : series.get(key(def, labelValues));
        return a == null ? 0 : a.sum();
    }

    /** The number of observations of one histogram series. */
    public long observations(String name, String... labelValues) {
        Metrics.Def def = Metrics.HISTOGRAMS.get(name);
        if (def == null) {
            return 0;
        }
        Map<String, Histogram> series = histograms.get(name);
        Histogram h = series == null ? null : series.get(key(def, labelValues));
        return h == null ? 0 : h.count.get();
    }

    /** All in-memory metrics as exposition families (source {@code instance}), every declared metric present. */
    public List<Family> snapshot() {
        List<Family> out = new ArrayList<>();
        for (Metrics.Def def : Metrics.COUNTERS.values()) {
            List<Family.Sample> samples = new ArrayList<>();
            Map<String, LongAdder> series = counters.getOrDefault(def.name(), Map.of());
            new TreeMap<>(series).forEach((k, v) -> samples.add(new Family.Sample("", labels(def, k), v.sum())));
            out.add(new Family(def.name(), "counter", def.help(), "instance", samples));
        }
        for (Metrics.Def def : Metrics.HISTOGRAMS.values()) {
            List<Family.Sample> samples = new ArrayList<>();
            Map<String, Histogram> series = histograms.getOrDefault(def.name(), Map.of());
            new TreeMap<>(series).forEach((k, h) -> h.expose(samples, labels(def, k)));
            out.add(new Family(def.name(), "histogram", def.help(), "instance", samples));
        }
        out.add(new Family(Metrics.DROPPED, "counter", "Metric updates that were dropped (unknown series beyond the cap or a recording error).",
                "instance", List.of(new Family.Sample("", Map.of(), dropped.sum()))));
        out.sort(Comparator.comparing(Family::name));
        return out;
    }

    // ---------------------------------------------------------------------------------------------- internals

    private static String key(Metrics.Def def, String[] values) {
        String[] names = def.labels();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            String v = values != null && i < values.length ? values[i] : null;
            sb.append(i == 0 ? "" : "\u0001").append(v != null && VALUE.matcher(v).matches() ? v : "other");
        }
        return sb.toString();
    }

    private static Map<String, String> labels(Metrics.Def def, String key) {
        Map<String, String> m = new LinkedHashMap<>();
        String[] names = def.labels();
        String[] values = key.isEmpty() ? new String[0] : key.split("\u0001", -1);
        for (int i = 0; i < names.length; i++) {
            m.put(names[i], i < values.length ? values[i] : "other");
        }
        return m;
    }

    private static final class Histogram {
        private final LongAdder[] buckets = new LongAdder[BUCKETS.length];
        private final LongAdder count0 = new LongAdder();
        private final AtomicLong count = new AtomicLong();
        private final DoubleAdderLike sum = new DoubleAdderLike();

        Histogram() {
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongAdder();
            }
        }

        void observe(double seconds) {
            for (int i = 0; i < BUCKETS.length; i++) {
                if (seconds <= BUCKETS[i]) {
                    buckets[i].increment();
                    break;
                }
            }
            count0.increment();
            sum.add(seconds);
            count.incrementAndGet();
        }

        /** Cumulative bucket counts as Prometheus expects them. */
        void expose(List<Family.Sample> out, Map<String, String> base) {
            long cumulative = 0;
            for (int i = 0; i < BUCKETS.length; i++) {
                cumulative += buckets[i].sum();
                out.add(new Family.Sample("_bucket", with(base, "le", format(BUCKETS[i])), cumulative));
            }
            long total = count0.sum();
            out.add(new Family.Sample("_bucket", with(base, "le", "+Inf"), total));
            out.add(new Family.Sample("_sum", base, sum.sum()));
            out.add(new Family.Sample("_count", base, total));
        }

        private static Map<String, String> with(Map<String, String> base, String k, String v) {
            Map<String, String> m = new LinkedHashMap<>(base);
            m.put(k, v);
            return m;
        }

        private static String format(double d) {
            return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
        }
    }

    /** A double sum without a lock: adds are accumulated as fixed-point microseconds in a LongAdder. */
    private static final class DoubleAdderLike {
        private final LongAdder micros = new LongAdder();

        void add(double seconds) {
            micros.add(Math.round(seconds * 1_000_000d));
        }

        double sum() {
            return micros.sum() / 1_000_000d;
        }
    }
}
