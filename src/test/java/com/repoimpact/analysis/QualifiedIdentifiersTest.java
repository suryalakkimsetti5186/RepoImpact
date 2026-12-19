package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task 1: methods are identified by fully qualified class and parameter types. */
class QualifiedIdentifiersTest {

    private static final Path QUALIFIED = Path.of("src/test/resources/qualified");

    private static final String SERVICE_SAVE = "com.example.service.UserService#save()";
    private static final String ADMIN_SAVE = "com.example.admin.UserService#save()";

    private static Set<String> ids(AnalysisResult r) {
        return r.methods().stream().map(MethodNode::id).collect(Collectors.toSet());
    }

    private static Set<String> targets(AnalysisResult r, String caller) {
        return r.edgesFrom(caller).stream().map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    @Test
    void twoClassesWithTheSameNameInDifferentPackagesAreDifferentNodes() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        assertTrue(ids(r).contains(SERVICE_SAVE));
        assertTrue(ids(r).contains(ADMIN_SAVE));
        assertTrue(r.warnings().isEmpty(), "warnings: " + r.warnings());
        assertTrue(r.classNames().contains("com.example.service.UserService"));
        assertTrue(r.classNames().contains("com.example.admin.UserService"));
    }

    @Test
    void callersReachTheClassTheyImport_withSolverAndWithTheHeuristic() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(QUALIFIED);
            assertEquals(Set.of(SERVICE_SAVE), targets(r, "com.example.web.Controller#handle()"), "solver=" + solver);
            assertEquals(Set.of(ADMIN_SAVE), targets(r, "com.example.web.AdminController#handle()"), "solver=" + solver);
        }
    }

    @Test
    void anImportedClassIsNeverConfusedWithItsNamesake() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(QUALIFIED);
            Set<String> controllerTargets = r.edges().stream()
                    .filter(e -> e.callerId().startsWith("com.example.web.Controller#"))
                    .map(CallEdge::calleeId).collect(Collectors.toSet());
            assertFalse(controllerTargets.contains(ADMIN_SAVE), "solver=" + solver);
        }
    }

    @Test
    void aFullyQualifiedTypeInsideAMethodBodyPicksTheOverloadOfTheRightClass() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        assertEquals(Set.of(
                "com.example.service.UserService#save(int)",
                "com.example.service.UserService#save(java.lang.String)",
                "com.example.admin.UserService#save()"),
                targets(r, "com.example.admin.UserService#delegate()").stream()
                        .filter(t -> !t.contains("#<init>")).collect(Collectors.toSet()));
    }

    @Test
    void overloadedMethodsGetDistinctIds() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        assertTrue(ids(r).containsAll(Set.of(
                SERVICE_SAVE,
                "com.example.service.UserService#save(int)",
                "com.example.service.UserService#save(java.lang.String)")));
        assertEquals(Set.of("com.example.service.UserService#save(int)"),
                targets(r, "com.example.web.Controller#handleById()"));
    }

    @Test
    void nestedClassesAreQualifiedByTheirEnclosingClass() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(QUALIFIED);
            assertTrue(ids(r).contains("com.example.service.UserService.Audit#record()"));
            assertTrue(targets(r, "com.example.service.UserService#saveAudited()")
                    .contains("com.example.service.UserService.Audit#record()"), "solver=" + solver);
            assertTrue(r.hasEdge("com.example.service.UserService#saveAudited()", SERVICE_SAVE,
                    solver ? Confidence.CONFIRMED : Confidence.CONFIRMED), "solver=" + solver);
        }
    }

    @Test
    void sameMethodNameInDifferentClassesOfOnePackageStaysApart() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        assertTrue(ids(r).contains("com.example.service.Account#save()"));
        assertTrue(ids(r).contains(SERVICE_SAVE));
    }

    @Test
    void everyDistinctMethodHasAUniqueNodeId() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        Set<String> seen = new HashSet<>();
        for (MethodNode m : r.methods()) {
            assertTrue(seen.add(m.id()), "duplicate id " + m.id());
        }
        assertEquals(r.methods().size(), seen.size());
    }

    @Test
    void theSameClassDeclaredInTwoFilesIsReportedNotSilentlyMerged() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(Path.of("src/test/resources/duplicates"));
        long dupNodes = r.methods().stream().filter(m -> m.id().startsWith("same.Dup#")).count();
        assertEquals(1, dupNodes, "only the first declaration is kept: " + ids(r));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("Duplicate class 'same.Dup'")),
                "warnings: " + r.warnings());
    }

    @Test
    void aFileThatCannotBeParsedDoesNotStopTheRest() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(Path.of("src/test/resources/duplicates"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("Broken.java")), "warnings: " + r.warnings());
        assertTrue(ids(r).contains("same.Fine#works()"));
    }

    @Test
    void parameterTypesAreErasedAndQualified() {
        String source = """
                package p;
                import java.util.List;
                import java.util.Map;
                import q.Thing;
                public class K<T extends Number> {
                    void a(List<String> list, Map.Entry<String,Integer> e) {}
                    void b(T value, String[] names, int... counts) {}
                    <U extends Comparable<U>> void c(U u, Thing thing, Local local) {}
                    static class Local {}
                }
                """;
        Map<String, SourceMethods.ParsedMethod> m = SourceMethods.parse(source, "K.java");
        assertEquals(Set.of(
                "p.K#a(java.util.List,java.util.Map.Entry)",
                "p.K#b(java.lang.Number,java.lang.String[],int[])",
                "p.K#c(java.lang.Comparable,q.Thing,p.K.Local)"), m.keySet());
    }

    @Test
    void legacyIdsCanStillBeDerived() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer().analyze(QUALIFIED);
        List<String> legacy = r.methods().stream().map(MethodIds::legacyId).toList();
        assertTrue(legacy.contains("UserService.save(String)"));
        assertTrue(legacy.contains("Audit.record()"));
    }
}
