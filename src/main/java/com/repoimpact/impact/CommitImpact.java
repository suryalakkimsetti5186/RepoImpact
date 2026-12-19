package com.repoimpact.impact;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.graph.GraphComparisonResult;

import java.util.List;

/**
 * Full report for one pair of commits.
 *
 * @param changes      methods that were added, modified or deleted
 * @param impacted     existing methods that may be affected, closest first; never includes changed methods
 * @param graphChanges how the dependency graph itself changed between the two commits (may be null when
 *                     the report was built without comparing graphs)
 */
public record CommitImpact(ChangeSet changes, List<ImpactedMethod> impacted, GraphComparisonResult graphChanges) {

    public CommitImpact(ChangeSet changes, List<ImpactedMethod> impacted) {
        this(changes, impacted, null);
    }
}
