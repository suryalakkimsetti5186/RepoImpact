package com.repoimpact.store;

import org.junit.jupiter.api.Test;

class InMemorySourceStoreTest {

    private static SourceStore store() {
        return new InMemorySourceStore();
    }

    @Test
    void unknownDeliveryHasNoSource() {
        SourceStoreContract.unknownDeliveryHasNoSource(store());
    }

    @Test
    void savedSourceRoundTrips() {
        SourceStoreContract.savedSourceRoundTrips(store());
    }

    @Test
    void nullsArePreserved() {
        SourceStoreContract.nullsArePreserved(store());
    }

    @Test
    void theFirstWriteWinsSoARedeliveryCannotChangeTheAnswer() {
        SourceStoreContract.theFirstWriteWinsSoARedeliveryCannotChangeTheAnswer(store());
    }

    @Test
    void deliveriesAreKeptApart() {
        SourceStoreContract.deliveriesAreKeptApart(store());
    }
}
