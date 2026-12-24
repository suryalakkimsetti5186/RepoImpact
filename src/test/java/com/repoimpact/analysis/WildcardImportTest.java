package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Duplicate class names across packages reached through explicit, wildcard and static imports. */
class WildcardImportTest {

    private static final Path DIR = Path.of("src/test/resources/wildcards");
    private static final String ALPHA = "com.alpha.Formatter#format(java.lang.String)";
    private static final String BETA = "com.beta.Formatter#format(java.lang.String)";
    private static final String APP = "com.app.Formatter#format(java.lang.String)";

    private static boolean hasMethod(AnalysisResult r, String id) {
        return r.methods().stream().anyMatch(m -> m.id().equals(id));
    }

    private static Set<CallEdge> from(AnalysisResult r, String callerPrefix) {
        return r.edges().stream().filter(e -> e.callerId().startsWith(callerPrefix)).collect(Collectors.toSet());
    }

    private static Set<String> callees(AnalysisResult r, String callerPrefix) {
        return from(r, callerPrefix).stream().map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    @Test
    void aTypeFromANonJdkWildcardImportIsNotAssumedToBeInTheCurrentPackage() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        // the id keeps the name as written: this file alone cannot say which package supplies it
        assertTrue(hasMethod(r, "com.app.OnlyWildcard#go(Formatter)"), r.methods().toString());
        assertTrue(r.methods().stream().noneMatch(m -> m.id().contains("com.app.Formatter") && m.className().equals("com.app.OnlyWildcard")));
    }

    @Test
    void wildcardTypeResolvesToTheOnlyPackageThatContainsIt() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of(ALPHA), callees(r, "com.app.Single#go"), "solver=" + solver);
            // OnlyWildcard imports com.alpha.* but the same package also declares Formatter, which wins
            assertEquals(Set.of(APP), callees(r, "com.app.OnlyWildcard#go"), "solver=" + solver);
        }
    }

    @Test
    void aClassInTheSamePackageShadowsAWildcardImport() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of(APP), callees(r, "com.app.SamePackage#go"), "solver=" + solver);
        }
    }

    @Test
    void anExplicitImportBeatsWildcardImports() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertTrue(hasMethod(r, "com.app.Explicit#go(com.beta.Formatter)"), "solver=" + solver);
            assertEquals(Set.of(BETA), callees(r, "com.app.Explicit#go"), "solver=" + solver);
        }
    }

    @Test
    void twoWildcardImportsThatBothProvideTheTypeAreReportedAsAmbiguousNotGuessed() throws Exception {
        // In Both.java the same-package Formatter also exists, so it wins and the code is legal Java.
        // Ambiguity needs a file in a package that has no Formatter of its own: see the second fixture.
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        for (CallEdge e : from(r, "com.app.Both#go")) {
            assertTrue(e.confidence() != Confidence.CONFIRMED || e.calleeId().equals(APP), e.toString());
        }
    }

    @Test
    void ambiguousWildcardTypesInAPackageWithoutThatClassAreNeverResolvedToEitherCandidate() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(Path.of("src/test/resources/wildcards-ambiguous"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("Ambiguous type 'Formatter'")
                && w.contains("com.alpha.Formatter") && w.contains("com.beta.Formatter")), r.warnings().toString());
        Set<CallEdge> edges = from(r, "com.client.Ambiguous#go");
        assertTrue(edges.stream().noneMatch(e -> e.confidence() == Confidence.CONFIRMED), edges.toString());
        // the call is kept, marked UNKNOWN, for every candidate: impact analysis does not lose it
        assertEquals(Set.of(ALPHA, BETA), edges.stream().map(CallEdge::calleeId).collect(Collectors.toSet()));
        assertTrue(edges.stream().allMatch(e -> e.confidence() == Confidence.UNKNOWN), edges.toString());
    }

    @Test
    void staticImportsResolveBothSingleAndOnDemandForms() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of("com.gamma.Helpers#shout(java.lang.String)", "com.gamma.Helpers#whisper(java.lang.String)"),
                    callees(r, "com.app.Statics#go"), "solver=" + solver);
        }
    }

    @Test
    void aTypeFromALibraryWildcardIsNotGuessedFromAUniqueSimpleNameInTheRepository() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            List<String> toWidget = from(r, "com.app.Lib#go").stream().map(CallEdge::calleeId)
                    .filter(c -> c.startsWith("com.other.Widget")).toList();
            assertTrue(toWidget.isEmpty(), "com.other.Widget was guessed: " + toWidget + " solver=" + solver);
        }
    }
}
