package com.repoimpact.exec;

import com.repoimpact.github.WebhookEvent;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;

import java.util.function.Predicate;

/**
 * Tells whether a pull request has moved on since an analysis was made: a newer analysis (higher id) of the same pull
 * request exists for a different head commit. A redelivery for the same commit does not supersede anything, and pushes
 * are never superseded. Fails open (not superseded) when the store cannot be read, because a lookup failure must not
 * silently block a run; the head-commit checks elsewhere still apply.
 */
public final class AnalysisSupersession implements Predicate<RunRecord> {

    static final int WINDOW = 200;

    private final AnalysisStore runs;

    public AnalysisSupersession(AnalysisStore runs) {
        this.runs = runs;
    }

    @Override
    public boolean test(RunRecord run) {
        if (run.kind() != WebhookEvent.Kind.PULL_REQUEST || run.prNumber() == null) {
            return false;
        }
        try {
            for (RunRecord other : runs.recent(run.repository(), WINDOW)) {
                if (other.id() > run.id() && other.kind() == WebhookEvent.Kind.PULL_REQUEST
                        && run.prNumber().equals(other.prNumber()) && !run.headSha().equalsIgnoreCase(other.headSha())) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        return false;
    }
}
