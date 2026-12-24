package com.repoimpact.analysis;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * JavaParser 3.26's type solver reported the path of {@code Option.java} as {@code option.java} on Windows, so
 * calls into that class were resolved but not matched to a tracked method (96 missing commons-cli links).
 */
class LocationKeyTest {

    @Test
    void aPathInAnotherCaseFindsTheSameMethod() {
        assertEquals(JavaRepoAnalyzer.locationKey(Path.of("/w/org/apache/commons/cli/Option.java"), 637, 5),
                JavaRepoAnalyzer.locationKey(Path.of("/w/org/apache/commons/cli/option.java"), 637, 5));
    }

    @Test
    void differentPositionsStayDifferent() {
        assertNotEquals(JavaRepoAnalyzer.locationKey(Path.of("/w/Option.java"), 637, 5),
                JavaRepoAnalyzer.locationKey(Path.of("/w/Option.java"), 638, 5));
        assertNotEquals(JavaRepoAnalyzer.locationKey(Path.of("/w/Option.java"), 637, 5),
                JavaRepoAnalyzer.locationKey(Path.of("/w/Options.java"), 637, 5));
    }
}
