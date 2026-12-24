package com.repoimpact.it;

import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.TestAbortedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The strict/lenient rule that makes a green integration run mean "the infrastructure tests really ran". */
class ItEnvironmentTest {

    private static void withStrict(String value, Runnable body) {
        String before = System.getProperty("it.strict");
        System.setProperty("it.strict", value);
        try {
            body.run();
        } finally {
            if (before == null) {
                System.clearProperty("it.strict");
            } else {
                System.setProperty("it.strict", before);
            }
        }
    }

    @Test
    void strictModeTurnsMissingInfrastructureIntoAFailure() {
        withStrict("true", () -> {
            AssertionFailedError e = assertThrows(AssertionFailedError.class, () -> ItEnvironment.require(false, "no docker here"));
            assertTrue(e.getMessage().contains("no docker here"));
        });
    }

    @Test
    void lenientModeSkipsWithTheReasonInsteadOfPassing() {
        withStrict("false", () -> assertThrows(TestAbortedException.class, () -> ItEnvironment.require(false, "no docker here")));
    }

    @Test
    void availableInfrastructureNeverSkipsInEitherMode() {
        withStrict("true", () -> ItEnvironment.require(true, "unused"));
        withStrict("false", () -> ItEnvironment.require(true, "unused"));
    }

    @Test
    void optionalExternalSystemsSkipEvenInStrictMode() {
        withStrict("true", () -> assertThrows(TestAbortedException.class, () -> ItEnvironment.optional(false, "no github token")));
    }

    @Test
    void strictFollowsTheSystemProperty() {
        withStrict("true", () -> assertTrue(ItEnvironment.strict()));
        withStrict("false", () -> assertEquals(false, ItEnvironment.strict()));
    }
}
