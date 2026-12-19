package com.repoimpact.impact;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Outcome of one impact analysis.
 *
 * @param changedMethodIds   the changed methods that were found in the graph
 * @param notFound           requested ids that are not in the graph (typos, or code added in the change)
 * @param impacted           affected methods, closest first
 */
public record ImpactResult(
        List<String> changedMethodIds,
        List<String> notFound,
        List<ImpactedMethod> impacted) {

    public List<ImpactedMethod> direct() {
        return impacted.stream().filter(m -> m.relationship() == ImpactedMethod.Relationship.DIRECT).toList();
    }

    public List<ImpactedMethod> indirect() {
        return impacted.stream().filter(m -> m.relationship() == ImpactedMethod.Relationship.INDIRECT).toList();
    }

    /** Classes containing at least one impacted method. */
    public Set<String> impactedClasses() {
        return impacted.stream().map(ImpactedMethod::className).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Source files containing at least one impacted method. */
    public Set<String> impactedFiles() {
        return impacted.stream().map(ImpactedMethod::file).collect(Collectors.toCollection(TreeSet::new));
    }
}
