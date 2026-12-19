package com.repoimpact.tia;

import java.util.List;

/**
 * What the mapper needs to know about a class that is, or helps, a test class.
 *
 * @param enclosing        qualified name of the enclosing class, or null for a top-level class
 * @param nested           an inner class that JUnit 5 runs inside its enclosing class ({@code @Nested})
 * @param superQualified   the superclass when it is a class of the repository, otherwise null
 * @param methods          every method the class declares, in source order
 * @param initializerIds   field initializers and initializer blocks (they run for every test instance)
 * @param constructorId    the constructor a test instance is built with, or null (implicit constructor)
 */
public record TestClassInfo(
        String qualifiedName,
        String file,
        String packageName,
        String enclosing,
        boolean isAbstract,
        boolean nested,
        String superQualified,
        List<DeclaredMethod> methods,
        List<String> initializerIds,
        String constructorId) {

    /**
     * @param key       {@code name(erased params)}, identical for an override
     * @param lifecycle set when the method is a setup or teardown method
     * @param test      set when the method is annotated as a test
     */
    public record DeclaredMethod(String nodeId, String key, String name, LifecycleKind lifecycle, TestInfo test) {
    }

    public record TestInfo(TestFramework framework, TestKind kind, List<String> annotations, boolean disabled) {
    }
}
