package com.repoimpact.tia;

/** How a test is tied to a production method. */
public enum MappingStrategy {
    /** The test method's own body calls the production method. */
    DIRECT_CALL,
    /** A helper method of the test code (same class, base class or support class) calls it. */
    HELPER_CALL,
    /** A setup or teardown method, field initializer or constructor of the test class calls it; it runs for every test of the class. */
    LIFECYCLE,
    /** The test looks the method up by name through reflection. Never better than UNKNOWN. */
    REFLECTION
}
