package com.repoimpact.store;

import com.repoimpact.git.ChangedMethod;
import com.repoimpact.impact.ImpactedMethod;

import java.util.List;

/** A run together with the methods found: the impact report of one push or pull request. */
public record StoredReport(RunRecord run, List<ChangedMethod> changedMethods, List<ImpactedMethod> affectedMethods) {
}
