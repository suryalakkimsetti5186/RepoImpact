package com.repoimpact.tia;

/** How a test method is run. All kinds are treated as one test for selection. */
public enum TestKind {
    STANDARD,
    /** {@code @ParameterizedTest}, or a JUnit 4 test in a {@code @RunWith(Parameterized.class)} class. */
    PARAMETERIZED,
    REPEATED,
    /** {@code @TestFactory} and {@code @TestTemplate}: tests generated at run time. */
    DYNAMIC
}
