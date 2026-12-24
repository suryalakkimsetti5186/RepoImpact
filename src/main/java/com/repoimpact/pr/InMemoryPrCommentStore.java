package com.repoimpact.pr;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** For tests and for running without a database. */
public class InMemoryPrCommentStore implements PrCommentStore {

    private final Map<String, PrCommentState> states = new HashMap<>();

    private static String key(String repository, int pr) {
        return repository + "#" + pr;
    }

    @Override
    public synchronized Optional<PrCommentState> find(String repository, int prNumber) {
        return Optional.ofNullable(states.get(key(repository, prNumber)));
    }

    @Override
    public synchronized boolean save(PrCommentState state) {
        String k = key(state.repository(), state.prNumber());
        PrCommentState old = states.get(k);
        if (old != null && old.analysisId() > state.analysisId()) {
            return false;
        }
        states.put(k, state);
        return true;
    }
}
