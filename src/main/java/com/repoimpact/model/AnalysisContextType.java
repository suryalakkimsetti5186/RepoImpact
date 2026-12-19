package com.repoimpact.model;

/** Where a tracked piece of code lives, i.e. the execution context its calls belong to. */
public enum AnalysisContextType {
    METHOD,
    CONSTRUCTOR,
    ANONYMOUS_METHOD,
    FIELD_INITIALIZER,
    STATIC_INITIALIZER,
    INSTANCE_INITIALIZER;

    /** True for field initializers and initializer blocks (code that is not a method or constructor). */
    public boolean isInitializer() {
        return this == FIELD_INITIALIZER || this == STATIC_INITIALIZER || this == INSTANCE_INITIALIZER;
    }
}
