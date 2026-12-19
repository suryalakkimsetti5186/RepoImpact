package com.repoimpact.model;

/**
 * A method, constructor, anonymous-class method or initializer declared in the analyzed repository.
 *
 * @param id          unique id, e.g. {@code com.shop.PaymentService#calculateTotal(java.lang.String,int)}
 * @param className   fully qualified name of the declaring class (anonymous classes: {@code pkg.Outer$method$Runnable})
 * @param name        method name; {@code <init>} for constructors, {@code <field:x>}, {@code <static-init:1>}
 *                    or {@code <instance-init:1>} for initializers
 * @param file        path of the source file, relative to the repository root
 * @param startLine   first line of the declaration (1-based)
 * @param endLine     last line of the declaration (1-based)
 * @param startColumn first column of the declaration (1-based)
 * @param context     what kind of code this is
 */
public record MethodNode(String id, String className, String name, String file,
                         int startLine, int endLine, int startColumn, AnalysisContextType context) {

    /** Convenience for plain methods when line/column detail is not needed. */
    public MethodNode(String id, String className, String name, String file, int startLine, int endLine) {
        this(id, className, name, file, startLine, endLine, 1, AnalysisContextType.METHOD);
    }

    /** The class name without its package, e.g. {@code Outer.Inner}. */
    public String simpleClassName() {
        String[] parts = className.split("\\.");
        int i = 0;
        while (i < parts.length - 1 && !parts[i].isEmpty() && Character.isLowerCase(parts[i].charAt(0))) {
            i++;
        }
        return String.join(".", java.util.Arrays.copyOfRange(parts, i, parts.length));
    }
}
