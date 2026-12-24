package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionForkPolicyTest {

    @Test
    void denyIsAcceptedInAnyCaseWithSpaces() {
        assertEquals("DENY", ExecutionForkPolicy.validate("DENY"));
        assertEquals("DENY", ExecutionForkPolicy.validate("deny"));
        assertEquals("DENY", ExecutionForkPolicy.validate("  Deny "));
    }

    @Test
    void everythingElseIsRefusedWithAClearMessage() {
        for (String bad : new String[] {"ALLOW", "SANDBOX", "true", "", "  ", null, "DENY,ALLOW", "NONE"}) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> ExecutionForkPolicy.validate(bad), String.valueOf(bad));
            assertTrue(e.getMessage().contains("fork-pull-requests"));
            assertTrue(e.getMessage().contains("DENY"));
        }
    }
}
