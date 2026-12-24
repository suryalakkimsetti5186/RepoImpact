package com.repoimpact.metrics;

import java.util.List;
import java.util.Map;

/**
 * One metric as exposed: name, type, help text, where its numbers come from and its samples.
 *
 * @param type   {@code counter}, {@code gauge} or {@code histogram}
 * @param source {@code instance} (kept in memory by this process, reset when it restarts, differs per instance) or
 *               {@code database} (computed from the database at scrape time, the same on every instance)
 */
public record Family(String name, String type, String help, String source, List<Sample> samples) {

    /** One line of the exposition. {@code suffix} is empty, or {@code _bucket}, {@code _sum}, {@code _count} for histograms. */
    public record Sample(String suffix, Map<String, String> labels, double value) {
    }
}
