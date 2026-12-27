package com.repoimpact.exec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Turns the tests Phase 5 selected into a Maven command for the sandbox. Only exactly the selected tests are named;
 * a test that cannot be named safely makes the whole plan NOT_EXECUTED rather than running something else.
 *
 * <p>Gradle and other builds are reported as NOT_EXECUTED (unsupported), never as success.
 */
public final class ExecutionPlanner {

    private static final Pattern CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Pattern METHOD = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern MODULE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_./-]*");

    private final ExecutionSettings settings;

    public ExecutionPlanner(ExecutionSettings settings) {
        this.settings = settings.validate();
    }

    /** @param tree the exported source tree of the analysed commit */
    public ExecutionPlan plan(Path tree, List<SelectedTest> selected) {
        if (selected.isEmpty()) {
            return ExecutionPlan.notExecuted("NOTHING_SELECTED: Phase 5 selected no tests to run",
                    ExecutionPlan.BuildTool.UNKNOWN, selected);
        }
        if (selected.size() > settings.maxSelectedTests()) {
            return ExecutionPlan.notExecuted("TOO_MANY_SELECTED: " + selected.size() + " tests selected, the limit is "
                    + settings.maxSelectedTests(), ExecutionPlan.BuildTool.UNKNOWN, selected);
        }
        ExecutionPlan.BuildTool tool = detect(tree);
        if (tool == ExecutionPlan.BuildTool.GRADLE) {
            return ExecutionPlan.notExecuted("UNSUPPORTED_BUILD_TOOL: Gradle projects are not supported yet", tool, selected);
        }
        if (tool != ExecutionPlan.BuildTool.MAVEN) {
            return ExecutionPlan.notExecuted("UNSUPPORTED_BUILD_TOOL: no pom.xml found at the repository root", tool, selected);
        }
        Map<String, Set<String>> methodsByClass = new LinkedHashMap<>();
        Set<String> modules = new TreeSet<>();
        for (SelectedTest t : selected) {
            String cls = t.binaryClassName();
            if (!CLASS.matcher(cls).matches() || !METHOD.matcher(t.methodName()).matches()) {
                return ExecutionPlan.notExecuted("INVALID_TEST_NAME: a selected test has a name that cannot be passed safely",
                        tool, selected);
            }
            String module = moduleOf(tree, t.file());
            if (!module.equals(".") && !MODULE.matcher(module).matches()) {
                return ExecutionPlan.notExecuted("INVALID_MODULE: a test lives in a module path that cannot be passed safely",
                        tool, selected);
            }
            modules.add(module);
            methodsByClass.computeIfAbsent(cls, k -> new LinkedHashSet<>()).add(t.methodName());
        }
        List<String> args = new ArrayList<>();
        boolean onlyRoot = modules.size() == 1 && modules.contains(".");
        if (!onlyRoot) {
            args.add("-pl");
            args.add(String.join(",", modules));
            args.add("-am");
        }
        StringBuilder filter = new StringBuilder("-Dtest=");
        boolean first = true;
        for (Map.Entry<String, Set<String>> e : methodsByClass.entrySet()) {
            if (!first) {
                filter.append(',');
            }
            first = false;
            filter.append(e.getKey()).append('#').append(String.join("+", e.getValue()));
        }
        args.add(filter.toString());
        args.add("-Dsurefire.failIfNoSpecifiedTests=false");
        args.add("-DfailIfNoTests=false");
        args.add("-fae");
        args.add("test");
        return ExecutionPlan.ready(tool, args, new ArrayList<>(modules), selected);
    }

    static ExecutionPlan.BuildTool detect(Path tree) {
        if (Files.isRegularFile(tree.resolve("pom.xml"))) {
            return ExecutionPlan.BuildTool.MAVEN;
        }
        for (String f : List.of("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")) {
            if (Files.isRegularFile(tree.resolve(f))) {
                return ExecutionPlan.BuildTool.GRADLE;
            }
        }
        return ExecutionPlan.BuildTool.UNKNOWN;
    }

    /** Nearest directory at or above the test file that has a pom.xml, relative to the root; "." for the root module. */
    static String moduleOf(Path tree, String file) {
        if (file == null || file.isBlank()) {
            return ".";
        }
        Path dir = tree.resolve(file).normalize().getParent();
        while (dir != null && dir.startsWith(tree) && !dir.equals(tree)) {
            if (Files.isRegularFile(dir.resolve("pom.xml"))) {
                return tree.relativize(dir).toString().replace('\\', '/');
            }
            dir = dir.getParent();
        }
        return ".";
    }
}
