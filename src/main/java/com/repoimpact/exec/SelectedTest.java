package com.repoimpact.exec;

/**
 * A test chosen by Phase 5.
 *
 * @param testId        Phase 5 id: {@code <concrete class>#<name>(<params>)}
 * @param className     concrete class, nested classes separated by dots as in Phase 5
 * @param packageName   package of {@code className} (may be empty)
 * @param methodName    method name without parameters
 * @param file          source file that declares the method, relative to the repository root
 * @param parameterized parameterized, repeated or generated test (its report names carry an index)
 */
public record SelectedTest(String testId, String className, String packageName, String methodName, String file,
                           boolean parameterized) {

    /** Binary class name as the JVM and Surefire know it: {@code pkg.Outer$Inner}. */
    public String binaryClassName() {
        String rest = className;
        String pkg = packageName == null ? "" : packageName;
        if (!pkg.isEmpty() && className.startsWith(pkg + ".")) {
            rest = className.substring(pkg.length() + 1);
        } else if (pkg.isEmpty()) {
            return className.replace('.', '$');
        }
        String nested = rest.replace('.', '$');
        return pkg.isEmpty() ? nested : pkg + "." + nested;
    }
}
