package com.repoimpact.pr;

import java.util.Optional;

/** Keeps one {@link PrCommentState} per pull request. */
public interface PrCommentStore {

    Optional<PrCommentState> find(String repository, int prNumber);

    /**
     * Inserts or replaces the state of the pull request, but only if no newer analysis has been recorded for it
     * already: a state whose analysis id is lower than the stored one is refused. This is the last line of defence for
     * "an older analysis must not overwrite the comment of a newer one".
     *
     * @return false (and no change) when the stored state belongs to a newer analysis
     */
    boolean save(PrCommentState state);
}
