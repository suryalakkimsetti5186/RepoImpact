package com.repoimpact.pr;

import com.repoimpact.git.ChangedMethod;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.tia.TestImpactSummary;

import java.util.List;

/**
 * Everything the comment is built from. {@code tia} and {@code execution} are null when that phase has no result for
 * the analysis. {@code failures} are the failed or errored tests of the execution run, already limited by the caller
 * only for size; the renderer applies its own cap.
 */
public record PrCommentInput(
        RunRecord run,
        List<ChangedMethod> changed,
        List<ImpactedMethod> impacted,
        TestImpactSummary tia,
        TestExecutionRun execution,
        List<TestExecutionResult> failures) {

    public PrCommentInput {
        changed = changed == null ? List.of() : List.copyOf(changed);
        impacted = impacted == null ? List.of() : List.copyOf(impacted);
        failures = failures == null ? List.of() : List.copyOf(failures);
    }
}
