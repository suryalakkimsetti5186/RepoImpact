package com.repoimpact.tia;

/**
 * How strong the evidence is that a test is affected by a change. This is not the probability that the
 * test fails.
 */
public enum TestConfidence {
    /** A call path from the test to the changed code exists and every edge on it is CONFIRMED. */
    HIGH,
    /** The path is plausible but includes INFERRED edges (overriding methods, fallback resolution). */
    MEDIUM,
    /** No reliable path: an UNKNOWN edge, reflection by name, or only a naming convention. */
    LOW;

    public static TestConfidence fromRank(int rank) {
        return values()[Math.min(rank, 2)];
    }
}
