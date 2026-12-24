package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Outer.this.m()} inside an anonymous class calls the enclosing instance's method, never the anonymous
 * class's own method of the same name as the statically named target (JavaParser 3.26 can resolve it that way, which
 * loses the real target and everything that overrides it). The anonymous override is still a possible dispatch
 * target, because the enclosing instance may itself be such an anonymous object.
 */
class QualifiedThisTest {

    private static final Path DIR = Path.of("src/test/resources/outerthis");
    private static final String ANON = "Adapter$safe$Adapter#read(java.lang.String)";

    @Test
    void aQualifiedThisCallReachesTheEnclosingInstanceAndItsOverriders() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            Set<String> callees = new TreeSet<>();
            for (CallEdge e : new JavaRepoAnalyzer(solver).analyze(DIR).edges()) {
                if (e.callerId().equals(ANON)) {
                    callees.add(e.calleeId());
                }
            }
            assertTrue(callees.contains("Adapter#read(java.lang.String)"), "solver=" + solver + ": " + callees);
            assertTrue(callees.contains("Impl#read(java.lang.String)"), "solver=" + solver + ": overrider is a dispatch target: " + callees);
            // the anonymous class itself is a possible dispatch target too (the enclosing instance may be another one)
            assertEquals(Set.of("Adapter#read(java.lang.String)", "Impl#read(java.lang.String)", ANON), callees, "solver=" + solver);
        }
    }
}
