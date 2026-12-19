package com.repoimpact.analysis;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.MethodNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts the trackable code of a single source file: methods, constructors, anonymous-class
 * methods, field initializers and initializer blocks, each with a fully qualified id.
 */
public final class SourceMethods {

    /**
     * A piece of trackable code together with its syntax tree, so callers can compare bodies.
     *
     * @param node        the graph node
     * @param declaration the method, constructor, initializer block or variable declarator
     * @param owner       the class or anonymous class that declares it
     */
    public record ParsedMethod(MethodNode node, Node declaration, Node owner) {

        /**
         * The code printed without comments and with normalised whitespace. Two versions with the
         * same text differ only in formatting or comments.
         */
        public String normalizedText() {
            Node copy = declaration.clone();
            copy.getAllContainedComments().forEach(Comment::remove);
            copy.removeComment();
            return copy.toString();
        }
    }

    private SourceMethods() {
    }

    /** Everything trackable in the file: per class (source order), methods, constructors, then initializers. */
    public static List<ParsedMethod> extract(CompilationUnit cu, String file) {
        List<ParsedMethod> all = new ArrayList<>();
        for (Node owner : ClassNames.owners(cu)) {
            all.addAll(extractOwner(owner, file));
        }
        return all;
    }

    public static List<ParsedMethod> extractOwner(Node owner, String file) {
        String qn = ClassNames.qualifiedName(owner);
        boolean anonymous = ClassNames.isAnonymous(owner);
        List<? extends BodyDeclaration<?>> members = ClassNames.bodyOf(owner);

        List<ParsedMethod> methods = new ArrayList<>();
        List<ParsedMethod> constructors = new ArrayList<>();
        List<ParsedMethod> initializers = new ArrayList<>();
        int staticBlocks = 0;
        int instanceBlocks = 0;
        for (BodyDeclaration<?> m : members) {
            if (m instanceof MethodDeclaration md) {
                methods.add(callable(qn, md, owner, file,
                        anonymous ? AnalysisContextType.ANONYMOUS_METHOD : AnalysisContextType.METHOD));
            } else if (m instanceof ConstructorDeclaration cd) {
                constructors.add(callable(qn, cd, owner, file, AnalysisContextType.CONSTRUCTOR));
            } else if (isCompactConstructor(m)) {
                constructors.add(compactConstructor(qn, m, owner, file));
            } else if (m instanceof InitializerDeclaration init) {
                boolean isStatic = init.isStatic();
                int index = isStatic ? ++staticBlocks : ++instanceBlocks;
                String name = (isStatic ? "<static-init:" : "<instance-init:") + index + ">";
                initializers.add(initializer(qn, name, init, owner, file,
                        isStatic ? AnalysisContextType.STATIC_INITIALIZER : AnalysisContextType.INSTANCE_INITIALIZER));
            } else if (m instanceof FieldDeclaration f) {
                for (VariableDeclarator v : f.getVariables()) {
                    if (v.getInitializer().filter(SourceMethods::containsCalls).isPresent()) {
                        initializers.add(initializer(qn, "<field:" + v.getNameAsString() + ">", v, owner, file,
                                AnalysisContextType.FIELD_INITIALIZER));
                    }
                }
            }
        }
        List<ParsedMethod> all = new ArrayList<>(methods);
        all.addAll(constructors);
        all.addAll(initializers);
        return all;
    }

    // ---- record compact constructors ----------------------------------------------------------
    // Looked up by class name so that this code compiles against any JavaParser version, including
    // ones that predate records.

    public static boolean isCompactConstructor(Node n) {
        return n.getClass().getSimpleName().equals("CompactConstructorDeclaration");
    }

    /**
     * A compact constructor {@code User { ... }} declares no parameters of its own: it has those of the
     * record header, so its id is the canonical constructor's, e.g. {@code User#<init>(java.lang.String,int)}.
     */
    private static ParsedMethod compactConstructor(String qn, BodyDeclaration<?> m, Node owner, String file) {
        List<String> params = new ArrayList<>();
        recordParameters(owner).forEach(p -> params.add(TypeNames.parameterType(p)));
        String id = MethodIds.of(qn, MethodIds.CONSTRUCTOR_NAME, params);
        return new ParsedMethod(node(id, qn, MethodIds.CONSTRUCTOR_NAME, m, file, AnalysisContextType.CONSTRUCTOR), m, owner);
    }

    /** The components of a record header, or an empty list for anything else. */
    @SuppressWarnings("unchecked")
    public static List<Parameter> recordParameters(Node owner) {
        if (owner.getClass().getSimpleName().equals("RecordDeclaration")) {
            try {
                return (List<Parameter>) owner.getClass().getMethod("getParameters").invoke(owner);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("cannot read record components of " + owner, e);
            }
        }
        return List.of();
    }

    /** The body of a constructor, ordinary or compact; null for anything else. */
    public static BlockStmt constructorBody(Node declaration) {
        if (declaration instanceof ConstructorDeclaration cd) {
            return cd.getBody();
        }
        if (isCompactConstructor(declaration)) {
            try {
                return (BlockStmt) declaration.getClass().getMethod("getBody").invoke(declaration);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("cannot read the body of " + declaration, e);
            }
        }
        return null;
    }

    private static boolean containsCalls(Expression init) {
        return !ExecutionScope.collect(init, MethodCallExpr.class).isEmpty()
                || !ExecutionScope.collect(init, ObjectCreationExpr.class).isEmpty()
                || !ExecutionScope.collect(init, MethodReferenceExpr.class).isEmpty();
    }

    private static ParsedMethod callable(String qn, CallableDeclaration<?> c, Node owner, String file,
                                         AnalysisContextType context) {
        String id = MethodIds.of(qn, c);
        return new ParsedMethod(node(id, qn, MethodIds.nameOf(c), c, file, context), c, owner);
    }

    private static ParsedMethod initializer(String qn, String name, Node body, Node owner, String file,
                                            AnalysisContextType context) {
        String id = MethodIds.of(qn, name, List.of());
        return new ParsedMethod(node(id, qn, name, body, file, context), body, owner);
    }

    private static MethodNode node(String id, String qn, String name, Node n, String file, AnalysisContextType context) {
        return new MethodNode(id, qn, name, file,
                n.getBegin().map(p -> p.line).orElse(-1),
                n.getEnd().map(p -> p.line).orElse(-1),
                n.getBegin().map(p -> p.column).orElse(1),
                context);
    }

    /** @throws RuntimeException if the source cannot be parsed */
    public static Map<String, ParsedMethod> parse(String source, String file) {
        CompilationUnit cu = Parsers.parse(source);
        Map<String, ParsedMethod> methods = new LinkedHashMap<>();
        for (ParsedMethod p : extract(cu, file)) {
            methods.putIfAbsent(p.node().id(), p);
        }
        return methods;
    }
}
