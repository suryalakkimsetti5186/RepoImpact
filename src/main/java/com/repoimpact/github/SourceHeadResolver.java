package com.repoimpact.github;

import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.SourceStore;

import java.util.Optional;

/**
 * Tells the execution runner which repository a pull request's commits come from, from the stored webhook source.
 *
 * <ul>
 *   <li>no stored source, or ids missing: empty ("unknown", which the runner treats as a possible fork);</li>
 *   <li>same repository id: the base repository's current name (names can change, ids cannot);</li>
 *   <li>different repository id: {@code fork:<name>}. The prefix guarantees the value never equals the base repository
 *       name, even if a fork carries the same name.</li>
 * </ul>
 */
public final class SourceHeadResolver implements TestExecutionRunner.HeadRepositoryResolver {

    static final String FORK_PREFIX = "fork:";

    private final SourceStore sources;

    public SourceHeadResolver(SourceStore sources) {
        this.sources = sources;
    }

    @Override
    public Optional<String> headRepository(RunRecord run) {
        Optional<PullRequestSource> found = sources.find(run.deliveryId());
        if (found.isEmpty() || !found.get().known()) {
            return Optional.empty();
        }
        PullRequestSource source = found.get();
        if (source.sameRepository()) {
            return Optional.of(run.repository());
        }
        return Optional.of(FORK_PREFIX + (source.headRepository() == null ? "(deleted repository)" : source.headRepository()));
    }
}
