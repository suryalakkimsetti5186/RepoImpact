package com.repoimpact.store;

import com.repoimpact.impact.CommitImpact;

/** Public access to the store contract fixtures, for tests in other packages. */
public final class StoreFixtures {

    private StoreFixtures() {
    }

    public static RunRequest pullRequest(String delivery) {
        return StoreContract.pullRequest(delivery);
    }

    public static CommitImpact sampleImpact() {
        return StoreContract.sampleImpact();
    }
}
