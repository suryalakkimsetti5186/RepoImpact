package com.repoimpact.exec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionPlannerTest {

    @TempDir
    Path tree;

    private final ExecutionPlanner planner = new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"));

    private void touch(String rel) throws Exception {
        Path p = tree.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "x");
    }

    private static SelectedTest t(String cls, String method, String file) {
        String pkg = cls.contains(".") ? cls.substring(0, cls.lastIndexOf('.')) : "";
        return new SelectedTest(cls + "#" + method + "()", cls, pkg, method, file, false);
    }

    @Test
    void singleModuleMavenBuildsAFilteredCommand() throws Exception {
        touch("pom.xml");
        ExecutionPlan p = planner.plan(tree, List.of(t("a.BTest", "one", "src/test/java/a/BTest.java"),
                t("a.BTest", "two", "src/test/java/a/BTest.java"), t("a.CTest", "x", "src/test/java/a/CTest.java")));
        assertTrue(p.ready());
        assertNull(p.status());
        assertEquals(ExecutionPlan.BuildTool.MAVEN, p.buildTool());
        assertEquals(List.of("-Dtest=a.BTest#one+two,a.CTest#x", "-Dsurefire.failIfNoSpecifiedTests=false",
                "-DfailIfNoTests=false", "-fae", "test"), p.arguments());
    }

    @Test
    void multiModuleUsesProjectListAndAlsoMake() throws Exception {
        touch("pom.xml");
        touch("core/pom.xml");
        touch("web/pom.xml");
        ExecutionPlan p = planner.plan(tree, List.of(t("a.CoreTest", "m", "core/src/test/java/a/CoreTest.java"),
                t("b.WebTest", "m", "web/src/test/java/b/WebTest.java")));
        assertTrue(p.ready());
        assertEquals(List.of("core", "web"), p.modules());
        assertEquals("-pl", p.arguments().get(0));
        assertEquals("core,web", p.arguments().get(1));
        assertEquals("-am", p.arguments().get(2));
    }

    @Test
    void nestedClassesUseTheBinaryName() throws Exception {
        touch("pom.xml");
        SelectedTest nested = new SelectedTest("a.Outer.Inner#m()", "a.Outer.Inner", "a", "m", "src/test/java/a/Outer.java", false);
        ExecutionPlan p = planner.plan(tree, List.of(nested));
        assertTrue(p.arguments().get(0).startsWith("-Dtest=a.Outer$Inner#m"));
    }

    @Test
    void gradleProjectsAreNotExecuted() throws Exception {
        touch("build.gradle");
        ExecutionPlan p = planner.plan(tree, List.of(t("a.B", "m", "src/test/java/a/B.java")));
        assertFalse(p.ready());
        assertEquals(ExecutionStatus.NOT_EXECUTED, p.status());
        assertTrue(p.reason().startsWith("UNSUPPORTED_BUILD_TOOL"));
    }

    @Test
    void noBuildFileIsNotExecuted() {
        ExecutionPlan p = planner.plan(tree, List.of(t("a.B", "m", "src/test/java/a/B.java")));
        assertEquals(ExecutionStatus.NOT_EXECUTED, p.status());
        assertTrue(p.reason().startsWith("UNSUPPORTED_BUILD_TOOL"));
    }

    @Test
    void nothingSelectedIsNotExecuted() throws Exception {
        touch("pom.xml");
        ExecutionPlan p = planner.plan(tree, List.of());
        assertEquals(ExecutionStatus.NOT_EXECUTED, p.status());
        assertTrue(p.reason().startsWith("NOTHING_SELECTED"));
    }

    @Test
    void tooManySelectedIsNotExecuted() throws Exception {
        touch("pom.xml");
        List<SelectedTest> many = new ArrayList<>();
        for (int i = 0; i < 301; i++) {
            many.add(t("a.B" + i, "m", "src/test/java/a/B.java"));
        }
        assertTrue(planner.plan(tree, many).reason().startsWith("TOO_MANY_SELECTED"));
    }

    @Test
    void namesThatCouldInjectOptionsAreRefused() throws Exception {
        touch("pom.xml");
        for (String bad : new String[]{"a.B -Dx=1", "a.B;rm", "a.B,evil", "-Dfoo", "a..B", "a.B#x"}) {
            ExecutionPlan p = planner.plan(tree, List.of(t(bad, "m", "src/test/java/a/B.java")));
            assertEquals(ExecutionStatus.NOT_EXECUTED, p.status(), bad);
            assertTrue(p.reason().startsWith("INVALID_TEST_NAME"), bad);
        }
        ExecutionPlan badMethod = planner.plan(tree, List.of(t("a.B", "m+evil", "src/test/java/a/B.java")));
        assertTrue(badMethod.reason().startsWith("INVALID_TEST_NAME"));
    }

    @Test
    void moduleDirectoriesWithUnsafeCharactersAreRefused() throws Exception {
        touch("pom.xml");
        touch("we ird/pom.xml");
        ExecutionPlan p = planner.plan(tree, List.of(t("a.B", "m", "we ird/src/test/java/a/B.java")));
        assertTrue(p.reason().startsWith("INVALID_MODULE"));
    }

    @Test
    void everyGeneratedArgumentPassesTheSandboxRequestAllowList() throws Exception {
        touch("pom.xml");
        touch("core/pom.xml");
        SelectedTest nested = new SelectedTest("a.Outer.Inner#m()", "a.Outer.Inner", "a", "m", "core/src/test/java/a/O.java", false);
        ExecutionPlan p = planner.plan(tree, List.of(nested));
        new SandboxRequest(1, SandboxRequest.newContainerName(1), tree, p.arguments());
    }
}
