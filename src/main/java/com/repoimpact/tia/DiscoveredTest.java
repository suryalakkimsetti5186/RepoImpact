package com.repoimpact.tia;

import java.util.List;

/**
 * A test method as it runs: the class JUnit runs plus the method. A test declared in an abstract base
 * class appears once for every concrete subclass.
 *
 * @param testId         {@code <concrete class>#<name>(<params>)}, unique per run
 * @param className      the class that is run
 * @param declaringClass the class that declares the method (equals {@code className} unless inherited)
 * @param inheritedFrom  {@code declaringClass} when the method is inherited, otherwise null
 * @param nodeId         id of the declaring method in the dependency graph
 * @param file           source file of the declaring method, relative to the repository root
 * @param annotations    test-related annotations on the method, as written without {@code @}
 * @param disabled       the method or an enclosing class is {@code @Disabled} / {@code @Ignore}
 */
public record DiscoveredTest(
        String testId,
        String className,
        String declaringClass,
        String inheritedFrom,
        String methodName,
        String nodeId,
        String file,
        String packageName,
        TestFramework framework,
        TestKind kind,
        List<String> annotations,
        boolean disabled) {
}
