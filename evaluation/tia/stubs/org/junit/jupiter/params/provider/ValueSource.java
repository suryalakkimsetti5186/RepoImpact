package org.junit.jupiter.params.provider;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface ValueSource { String[] strings() default {}; }
