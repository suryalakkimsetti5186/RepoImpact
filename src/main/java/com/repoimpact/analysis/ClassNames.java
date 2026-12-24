package com.repoimpact.analysis;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.ObjectCreationExpr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Fully qualified names for classes, nested classes, local classes and anonymous classes.
 *
 * <ul>
 *   <li>top level: {@code com.shop.Order}</li>
 *   <li>nested: {@code com.shop.Order.Line}</li>
 *   <li>anonymous: named after where it is written, not after a running number:
 *       {@code com.shop.Order$process$Runnable} for a {@code new Runnable() {...}} in method
 *       {@code process}; overloaded methods add their parameter types ({@code $process-int$Runnable});
 *       constructors use {@code <init>}, field initializers {@code <field:name>}, initializer blocks
 *       {@code <static-init:1>} / {@code <instance-init:1>}; a second anonymous class of the same type in the
 *       same member gets {@code $2}. An anonymous class inside it is
 *       {@code com.shop.Order$process$Runnable$run$Callback}. Adding or removing an anonymous class elsewhere
 *       in the file never renames this one, and the names do not depend on javac's numbering.</li>
 *   <li>enum constant with its own body: {@code com.shop.Op$ADD}, named after the constant, so it does
 *       not depend on source order</li>
 *   <li>local (declared inside a method): {@code com.shop.Order$1Helper}</li>
 * </ul>
 * The names depend only on the source text, so they are the same when the same file is analysed in
 * the old and the new revision.
 */
public final class ClassNames {

    private ClassNames() {
    }

    /** A named type or an anonymous class body. */
    public static boolean isOwner(Node n) {
        return n instanceof TypeDeclaration<?> || isAnonymous(n);
    }

    /**
     * A class body with no name of its own: an anonymous class, or the body of an enum constant such as
     * {@code ADD { ... }}.
     */
    public static boolean isAnonymous(Node n) {
        return n instanceof ObjectCreationExpr oce && oce.getAnonymousClassBody().isPresent()
                || isEnumConstantBody(n);
    }

    public static boolean isEnumConstantBody(Node n) {
        return n instanceof EnumConstantDeclaration c && !c.getClassBody().isEmpty();
    }

    /** The members declared in the body of an anonymous class, enum constant body, or named type. */
    public static List<? extends BodyDeclaration<?>> bodyOf(Node owner) {
        if (owner instanceof ObjectCreationExpr oce) {
            return oce.getAnonymousClassBody().orElseThrow();
        }
        if (owner instanceof EnumConstantDeclaration c) {
            return c.getClassBody();
        }
        return ((TypeDeclaration<?>) owner).getMembers();
    }

    /** Every named and anonymous class of the file, in source order. */
    public static List<Node> owners(CompilationUnit cu) {
        List<Node> out = new ArrayList<>();
        for (Node n : cu.findAll(Node.class, ClassNames::isOwner)) {
            out.add(n);
        }
        return out;
    }

    /** The class or anonymous class whose body directly contains {@code owner}, or null at top level. */
    public static Node container(Node owner) {
        Node child = owner;
        Node parent = owner.getParentNode().orElse(null);
        while (parent != null) {
            if (parent instanceof TypeDeclaration<?>) {
                return parent;
            }
            if (parent instanceof ObjectCreationExpr oce && oce.getAnonymousClassBody().isPresent()
                    && containsIdentity(oce.getAnonymousClassBody().get(), child)) {
                return parent; // only the body counts, not the constructor arguments
            }
            if (parent instanceof EnumConstantDeclaration c && containsIdentity(c.getClassBody(), child)) {
                return parent;
            }
            child = parent;
            parent = parent.getParentNode().orElse(null);
        }
        return null;
    }

    private static boolean containsIdentity(List<? extends Node> list, Node n) {
        for (Node x : list) {
            if (x == n) {
                return true;
            }
        }
        return false;
    }

    public static String qualifiedName(Node owner) {
        Node container = container(owner);
        if (owner instanceof TypeDeclaration<?> td) {
            if (container == null) {
                String pkg = packageOf(owner);
                return pkg.isEmpty() ? td.getNameAsString() : pkg + "." + td.getNameAsString();
            }
            boolean member = owner.getParentNode().filter(p -> p == container).isPresent();
            return member
                    ? qualifiedName(container) + "." + td.getNameAsString()
                    : qualifiedName(container) + "$1" + td.getNameAsString(); // local class
        }
        if (owner instanceof EnumConstantDeclaration c) {
            return qualifiedName(container) + "$" + c.getNameAsString();
        }
        ObjectCreationExpr creation = (ObjectCreationExpr) owner;
        String type = creation.getType().getNameAsString();
        String base = qualifiedName(container) + "$" + memberKey(owner, container) + "$" + type;
        int ordinal = ordinalAmongSiblings(creation, container, type);
        return ordinal == 1 ? base : base + "$" + ordinal;
    }

    /** The member of {@code container} inside which {@code node} is written, as a name that survives edits elsewhere. */
    private static String memberKey(Node node, Node container) {
        Node member = node;
        while (member.getParentNode().isPresent() && member.getParentNode().get() != container) {
            member = member.getParentNode().get();
        }
        List<? extends BodyDeclaration<?>> siblings = container instanceof EnumConstantDeclaration || isAnonymous(container)
                || container instanceof TypeDeclaration<?> ? bodyOf(container) : List.of();
        if (member instanceof EnumConstantDeclaration c) {
            return c.getNameAsString();
        }
        if (member instanceof CallableDeclaration<?> c) {
            String name = c instanceof com.github.javaparser.ast.body.ConstructorDeclaration ? "<init>" : c.getNameAsString();
            return overloaded(name, c, siblings) ? name + "-" + parameterKey(c) : name;
        }
        if (SourceMethods.isCompactConstructor(member)) {
            return "<init>";
        }
        if (member instanceof InitializerDeclaration init) {
            int index = 0;
            for (BodyDeclaration<?> b : siblings) {
                if (b instanceof InitializerDeclaration other && other.isStatic() == init.isStatic()) {
                    index++;
                    if (b == init) {
                        break;
                    }
                }
            }
            return (init.isStatic() ? "<static-init:" : "<instance-init:") + index + ">";
        }
        if (member instanceof FieldDeclaration f) {
            Node cursor = node;
            while (cursor != null && cursor.getParentNode().orElse(null) != f) {
                cursor = cursor.getParentNode().orElse(null);
            }
            String field = cursor instanceof VariableDeclarator v ? v.getNameAsString() : f.getVariables().get(0).getNameAsString();
            return "<field:" + field + ">";
        }
        return "?";
    }

    private static boolean overloaded(String name, CallableDeclaration<?> self, List<? extends BodyDeclaration<?>> siblings) {
        boolean selfIsConstructor = self instanceof com.github.javaparser.ast.body.ConstructorDeclaration;
        for (BodyDeclaration<?> b : siblings) {
            if (b != self && b instanceof CallableDeclaration<?> other) {
                boolean otherIsConstructor = other instanceof com.github.javaparser.ast.body.ConstructorDeclaration;
                if (selfIsConstructor ? otherIsConstructor : !otherIsConstructor && other.getNameAsString().equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String parameterKey(CallableDeclaration<?> c) {
        List<String> parts = new ArrayList<>();
        c.getParameters().forEach(p -> {
            String t = TypeNames.parameterType(p);
            parts.add(t.substring(t.lastIndexOf('.') + 1));
        });
        return String.join("-", parts);
    }

    /** 1 for the first anonymous class of this type written in the same member, 2 for the second, and so on. */
    private static int ordinalAmongSiblings(ObjectCreationExpr anonymous, Node container, String type) {
        String key = memberKey(anonymous, container);
        List<ObjectCreationExpr> same = new ArrayList<>();
        for (ObjectCreationExpr x : container.findAll(ObjectCreationExpr.class, ClassNames::isAnonymous)) {
            if (container(x) == container && x.getType().getNameAsString().equals(type) && memberKey(x, container).equals(key)) {
                same.add(x);
            }
        }
        same.sort(Comparator.comparing((Node n) -> n.getBegin().map(p -> p.line).orElse(0))
                .thenComparing(n -> n.getBegin().map(p -> p.column).orElse(0)));
        for (int i = 0; i < same.size(); i++) {
            if (same.get(i) == anonymous) {
                return i + 1;
            }
        }
        return 1;
    }

    public static String packageOf(Node n) {
        return n.findCompilationUnit()
                .flatMap(CompilationUnit::getPackageDeclaration)
                .map(p -> p.getNameAsString())
                .orElse("");
    }

    /** True if a local class declaration statement wraps this node. */
    public static boolean isLocalDeclaration(Node n) {
        // LocalClassDeclarationStmt, and LocalRecordDeclarationStmt in newer JavaParser versions
        String type = n.getClass().getSimpleName();
        return type.startsWith("Local") && type.endsWith("DeclarationStmt");
    }
}
