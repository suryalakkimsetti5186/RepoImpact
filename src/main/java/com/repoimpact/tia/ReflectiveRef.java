package com.repoimpact.tia;

/**
 * A method that code looks up by name through reflection, e.g. {@code Foo.class.getDeclaredMethod("bar")}.
 *
 * @param className simple or qualified class name as written, or null when the receiver is not a class literal
 */
public record ReflectiveRef(String className, String methodName) {
}
