package com.repoimpact.eval;

import java.util.List;
import java.util.Set;

/**
 * Result of comparing the analyzer with the compiler's ground truth.
 *
 * @param rows             one row per comparison
 * @param missing          real links the analyzer did not report as CONFIRMED or INFERRED ("caller -> callee")
 * @param extra            links reported as CONFIRMED or INFERRED that are not real
 * @param untrackedLinks   real links skipped because an end is not a tracked method (for example, calls
 *                         from a method of an anonymous class)
 * @param compilerErrors   errors from compiling the sources; ground truth is only complete when empty
 */
public record AccuracyReport(
        List<Metrics> rows,
        Set<String> missing,
        Set<String> extra,
        int untrackedLinks,
        List<String> compilerErrors) {

    public Metrics row(String name) {
        return rows.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-44s %9s %9s %8s %9s %8s %6s%n",
                "Comparison", "Reported", "Real", "Correct", "Precision", "Recall", "F1"));
        for (Metrics m : rows) {
            sb.append(String.format("%-44s %9d %9d %8d %9s %8s %6s%n",
                    m.name(), m.predicted(), m.expected(), m.truePositives(),
                    pct(m.precision()), pct(m.recall()), pct(m.f1())));
        }
        if (untrackedLinks > 0) {
            sb.append("Real links skipped (untracked method on one end): ").append(untrackedLinks).append('\n');
        }
        if (!compilerErrors.isEmpty()) {
            sb.append("Compiler errors (ground truth may be incomplete): ").append(compilerErrors.size()).append('\n');
        }
        return sb.toString();
    }

    private static String pct(double v) {
        return Double.isNaN(v) ? "n/a" : String.format("%.1f%%", v * 100);
    }
}
