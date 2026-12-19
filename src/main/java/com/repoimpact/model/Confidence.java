package com.repoimpact.model;

/**
 * How sure the analyzer is about a dependency edge. Declared best-first so
 * a lower ordinal means a stronger edge.
 */
public enum Confidence {
    /** Receiver type and method were both resolved directly from the source. */
    CONFIRMED,
    /** Suggested by evidence (name match, overriding method, overload) but not fully resolved. */
    INFERRED,
    /** Several equally plausible targets; cannot be resolved confidently. */
    UNKNOWN
}
