package com.repoimpact.store;

import com.repoimpact.github.PullRequestSource;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** For tests and for running without a database. */
public class InMemorySourceStore implements SourceStore {

    private final Map<String, PullRequestSource> sources = new HashMap<>();

    @Override
    public synchronized void save(String deliveryId, PullRequestSource source) {
        sources.putIfAbsent(deliveryId, source);
    }

    @Override
    public synchronized Optional<PullRequestSource> find(String deliveryId) {
        return Optional.ofNullable(sources.get(deliveryId));
    }
}
