package com.repoimpact.analysis;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.ObjectCreationExpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the expressions that belong to one piece of code (a method, an initializer, ...) without
 * descending into other code that has its own identity: the body of an anonymous class, or a local
 * class. Lambdas are not separate scopes; their calls belong to the code that contains them.
 */
public final class ExecutionScope {

    private ExecutionScope() {
    }

    public static <T extends Node> List<T> collect(Node root, Class<T> type) {
        List<T> out = new ArrayList<>();
        walk(root, type, out);
        return out;
    }

    private static <T extends Node> void walk(Node n, Class<T> type, List<T> out) {
        if (type.isInstance(n)) {
            out.add(type.cast(n));
        }
        for (Node child : n.getChildNodes()) {
            if (!isSeparateScope(n, child)) {
                walk(child, type, out);
            }
        }
    }

    private static boolean isSeparateScope(Node parent, Node child) {
        if (ClassNames.isLocalDeclaration(child)) {
            return true;
        }
        if (parent instanceof ObjectCreationExpr oce && oce.getAnonymousClassBody().isPresent()) {
            for (Node member : oce.getAnonymousClassBody().get()) {
                if (member == child) {
                    return true;
                }
            }
        }
        if (parent instanceof com.github.javaparser.ast.body.EnumConstantDeclaration c) {
            for (Node member : c.getClassBody()) {
                if (member == child) {
                    return true;
                }
            }
        }
        return false;
    }
}
