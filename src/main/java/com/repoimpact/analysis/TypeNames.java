package com.repoimpact.analysis;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;

import java.util.HashMap;
import java.util.Map;

/**
 * Turns a parameter type written in source into its erased, fully qualified name, the way it appears
 * in method ids: {@code String} becomes {@code java.lang.String}, {@code List<Item>} becomes
 * {@code java.util.List}, {@code T extends Number} becomes {@code java.lang.Number}.
 *
 * <p>Only the file itself is consulted (imports, types declared in it, the package), never the rest
 * of the repository. That keeps ids identical whether a file is analysed on its own (change detection)
 * or as part of a whole repository. A type that is only reachable through a wildcard import of a
 * non-JDK package may live in that package or in the file's own, which this file alone cannot tell, so
 * it keeps the simple name as written; no package is invented. (Type resolution during analysis, which
 * does see the whole repository, resolves such types and reports ambiguity separately.)
 */
public final class TypeNames {

    private static final Map<String, Boolean> JDK_CLASS_CACHE = new HashMap<>();

    private TypeNames() {
    }

    /** The erased qualified type of one parameter; varargs {@code T...} count as {@code T[]}. */
    public static String parameterType(Parameter p) {
        String t = erase(p.getType(), p);
        return p.isVarArgs() ? t + "[]" : t;
    }

    public static String erase(Type type, Node context) {
        return erase(type, context, 0);
    }

    private static String erase(Type type, Node context, int depth) {
        if (type instanceof ArrayType a) {
            return erase(a.getComponentType(), context, depth) + "[]";
        }
        if (type.isPrimitiveType()) {
            return type.asPrimitiveType().asString();
        }
        if (type.isVoidType()) {
            return "void";
        }
        if (type instanceof ClassOrInterfaceType c) {
            String written = c.getNameWithScope();
            if (c.getScope().isEmpty()) {
                TypeParameter tp = findTypeParameter(written, context);
                if (tp != null) {
                    if (depth < 5 && !tp.getTypeBound().isEmpty()) {
                        return erase(tp.getTypeBound().get(0), context, depth + 1);
                    }
                    return "java.lang.Object";
                }
            }
            return resolveClass(written, context);
        }
        return type.asString();
    }

    private static TypeParameter findTypeParameter(String name, Node context) {
        for (Node n = context; n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof NodeWithTypeParameters<?> generic) {
                for (TypeParameter tp : generic.getTypeParameters()) {
                    if (tp.getNameAsString().equals(name)) {
                        return tp;
                    }
                }
            }
        }
        return null;
    }

    private static String resolveClass(String written, Node context) {
        int dot = written.indexOf('.');
        if (dot < 0) {
            return resolveSimple(written, context);
        }
        String first = written.substring(0, dot);
        if (Character.isLowerCase(first.charAt(0))) {
            return written; // already a package-qualified name
        }
        return resolveSimple(first, context) + written.substring(dot);
    }

    private static String resolveSimple(String simple, Node context) {
        CompilationUnit cu = context.findCompilationUnit().orElse(null);
        if (cu == null) {
            return simple;
        }
        for (ImportDeclaration imp : cu.getImports()) {
            if (!imp.isAsterisk() && !imp.isStatic() && lastSegment(imp.getNameAsString()).equals(simple)) {
                return imp.getNameAsString();
            }
        }
        for (TypeDeclaration<?> td : cu.findAll(TypeDeclaration.class)) {
            if (td.getNameAsString().equals(simple)) {
                return ClassNames.qualifiedName(td);
            }
        }
        if (isJdkClass("java.lang." + simple)) {
            return "java.lang." + simple;
        }
        for (ImportDeclaration imp : cu.getImports()) {
            if (imp.isAsterisk() && !imp.isStatic() && isJdkClass(imp.getNameAsString() + "." + simple)) {
                return imp.getNameAsString() + "." + simple;
            }
        }
        // Not imported by name, not in this file, not java.lang or a JDK on-demand import. With an on-demand
        // import of some other package the type may live there or in this package, and this file alone cannot
        // tell: no package is invented, the name stays as written.
        for (ImportDeclaration imp : cu.getImports()) {
            if (imp.isAsterisk() && !imp.isStatic()) {
                return simple;
            }
        }
        String pkg = ClassNames.packageOf(cu);
        return pkg.isEmpty() ? simple : pkg + "." + simple;
    }

    private static String lastSegment(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static boolean isJdkClass(String qualified) {
        synchronized (JDK_CLASS_CACHE) {
            return JDK_CLASS_CACHE.computeIfAbsent(qualified, q -> {
                try {
                    Class.forName(q, false, ClassLoader.getPlatformClassLoader());
                    return true;
                } catch (ClassNotFoundException | LinkageError e) {
                    return false;
                }
            });
        }
    }
}
