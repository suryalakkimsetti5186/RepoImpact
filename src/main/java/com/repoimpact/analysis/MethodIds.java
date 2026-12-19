package com.repoimpact.analysis;

import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.repoimpact.model.MethodNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the id used for a method or constructor everywhere in RepoImpact:
 * {@code <fully qualified class>#<name>(<erased fully qualified parameter types>)}, e.g.
 * {@code com.shop.Order#add(java.lang.String,int)} or {@code com.shop.Order#<init>(java.lang.String)}.
 */
public final class MethodIds {

    public static final String CONSTRUCTOR_NAME = "<init>";
    public static final char SEPARATOR = '#';

    private MethodIds() {
    }

    public static String nameOf(CallableDeclaration<?> c) {
        return c instanceof ConstructorDeclaration ? CONSTRUCTOR_NAME : c.getNameAsString();
    }

    public static String of(String qualifiedClass, CallableDeclaration<?> c) {
        List<String> params = new ArrayList<>();
        c.getParameters().forEach(p -> params.add(TypeNames.parameterType(p)));
        return of(qualifiedClass, nameOf(c), params);
    }

    public static String of(String qualifiedClass, String name, List<String> paramTypes) {
        return qualifiedClass + SEPARATOR + name + "(" + String.join(",", paramTypes) + ")";
    }

    /** The id the earlier versions of RepoImpact used, e.g. {@code Order.add(String,int)}. */
    public static String legacyId(MethodNode node) {
        String id = node.id();
        String params = id.substring(id.indexOf('(') + 1, id.lastIndexOf(')'));
        List<String> simple = new ArrayList<>();
        if (!params.isEmpty()) {
            for (String p : params.split(",")) {
                int cut = p.lastIndexOf('.');
                simple.add(cut < 0 ? p : p.substring(cut + 1));
            }
        }
        String cls = node.simpleClassName();
        cls = cls.substring(cls.lastIndexOf('.') + 1);
        return cls + "." + node.name() + "(" + String.join(",", simple) + ")";
    }
}
