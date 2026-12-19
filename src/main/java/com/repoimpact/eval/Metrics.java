package com.repoimpact.eval;

/**
 * Precision and recall for one comparison.
 *
 * @param truePositives predicted links that are real
 * @param predicted     links the analyzer reported
 * @param expected      links that really exist
 */
public record Metrics(String name, int truePositives, int predicted, int expected) {

    /** Of the links reported, the share that are real. NaN when nothing was reported. */
    public double precision() {
        return predicted == 0 ? Double.NaN : (double) truePositives / predicted;
    }

    /** Of the real links, the share that were found. NaN when there are none. */
    public double recall() {
        return expected == 0 ? Double.NaN : (double) truePositives / expected;
    }

    public double f1() {
        double p = precision();
        double r = recall();
        return Double.isNaN(p) || Double.isNaN(r) || p + r == 0 ? Double.NaN : 2 * p * r / (p + r);
    }

    public int falsePositives() {
        return predicted - truePositives;
    }

    public int falseNegatives() {
        return expected - truePositives;
    }
}
