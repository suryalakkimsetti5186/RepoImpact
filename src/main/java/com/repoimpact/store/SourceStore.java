package com.repoimpact.store;

import com.repoimpact.github.PullRequestSource;

import java.util.Optional;

/**
 * Remembers where the commits of a pull request delivery come from. Keyed by the GitHub delivery id, not by the run id,
 * so it can be written <em>before</em> the run exists: once a run exists its source is already on record.
 */
public interface SourceStore {

    /** Stores the source of a delivery unless one is already stored (the first write wins; a redelivery carries the same data). */
    void save(String deliveryId, PullRequestSource source);

    Optional<PullRequestSource> find(String deliveryId);

    /** Used when no source is kept: pushes only, tests, and the compatibility constructor of the webhook service. */
    SourceStore NONE = new SourceStore() {
        @Override
        public void save(String deliveryId, PullRequestSource source) {
        }

        @Override
        public Optional<PullRequestSource> find(String deliveryId) {
            return Optional.empty();
        }
    };
}
