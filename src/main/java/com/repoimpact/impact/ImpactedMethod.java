package com.repoimpact.impact;

import com.repoimpact.model.Confidence;

import java.util.List;

/**
 * A method that may be affected by a change.
 *
 * @param distance   number of call steps from the changed method (1 = calls it directly)
 * @param confidence the weakest edge on {@code path}: the chain is only as certain as its least certain link
 * @param path       dependency chain from the changed method up to this method
 */
public record ImpactedMethod(
        String methodId,
        String className,
        String file,
        Relationship relationship,
        int distance,
        Confidence confidence,
        List<String> path) {

    public enum Relationship {
        /** Calls a changed method itself. */
        DIRECT,
        /** Reaches a changed method only through other methods. */
        INDIRECT
    }
}
