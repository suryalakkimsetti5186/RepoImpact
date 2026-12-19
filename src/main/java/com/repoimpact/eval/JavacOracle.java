package com.repoimpact.eval;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticListener;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Ground truth for call dependencies, produced by the Java compiler itself.
 *
 * <p>javac knows exactly which declaration every call binds to, so for code that compiles its answer
 * is the reference RepoImpact's analyzer is measured against. Calls are attributed to the code that
 * contains them: a method or constructor (of a named, local or anonymous class), a field initializer
 * or an initializer block. Calls inside lambdas belong to the code containing the lambda. Calls to
 * compiler-generated members are not included.
 *
 * <p>Needs a JDK (the {@code jdk.compiler} module), not just a JRE.
 */
public final class JavacOracle {

    /**
     * @param compilerErrors compile errors, if any; edges are still produced for the code that attributed
     * @param methodIds      ids ({@code pkg.Class#name(erased.param.Types)}) of every method and constructor the
     *                       compiler sees in a top-level or member class, built from the compiler's own type model;
     *                       a check on the analyzer's ids
     */
    public record Result(List<OracleEdge> edges, List<String> compilerErrors, Set<String> methodIds) {

        public Result(List<OracleEdge> edges, List<String> compilerErrors) {
            this(edges, compilerErrors, Set.of());
        }
    }

    private JavacOracle() {
    }

    public static Result analyze(Path root) throws IOException {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(absoluteRoot)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("module-info.java"))
                    .sorted()
                    .toList();
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("The Java compiler is not available: run on a JDK, not a JRE");
        }

        List<String> errors = new ArrayList<>();
        DiagnosticListener<JavaFileObject> listener = d -> {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                String where = d.getSource() == null ? "" : d.getSource().getName() + ":" + d.getLineNumber() + " ";
                errors.add(where + d.getMessage(null));
            }
        };

        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(listener, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, fileManager, listener,
                    List.of("-proc:none", "-Xlint:none"), null, fileManager.getJavaFileObjectsFromPaths(files));
            Iterable<? extends CompilationUnitTree> units = task.parse();
            task.analyze();
            Collector collector = new Collector(task, absoluteRoot);
            List<OracleEdge> edges = collector.collect(units);
            return new Result(edges, errors, collector.methodIds());
        }
    }

    // -----------------------------------------------------------------------

    private record Call(Site caller, ExecutableElement target, TypeMirror receiver, boolean virtual) {
    }

    private static final class Collector {
        private final Trees trees;
        private final Elements elements;
        private final Types types;
        private final Path root;
        private final List<Call> calls = new ArrayList<>();
        private final List<ExecutableElement> declaredMethods = new ArrayList<>();
        private final Deque<Site> callers = new ArrayDeque<>();
        private final Deque<TypeMirror> classes = new ArrayDeque<>();

        Collector(JavacTask task, Path root) {
            this.trees = Trees.instance(task);
            this.elements = task.getElements();
            this.types = task.getTypes();
            this.root = root;
        }

        List<OracleEdge> collect(Iterable<? extends CompilationUnitTree> units) {
            for (CompilationUnitTree unit : units) {
                new Scanner().scan(unit, null);
            }
            Set<OracleEdge> edges = new LinkedHashSet<>();
            for (Call c : calls) {
                Site callee = siteOfDeclaration(c.target());
                if (callee == null) {
                    continue; // JDK, library, or compiler-generated
                }
                edges.add(new OracleEdge(c.caller(), callee, false));
                if (c.virtual() && c.receiver() != null) {
                    for (ExecutableElement m : declaredMethods) {
                        if (m != c.target() && m.getSimpleName().equals(c.target().getSimpleName())
                                && m.getEnclosingElement() instanceof TypeElement owner
                                && elements.overrides(m, c.target(), owner)
                                && types.isSubtype(types.erasure(owner.asType()), types.erasure(c.receiver()))) {
                            Site overrider = siteOfDeclaration(m);
                            if (overrider != null) {
                                edges.add(new OracleEdge(c.caller(), overrider, true));
                            }
                        }
                    }
                }
            }
            return new ArrayList<>(edges);
        }

        /** Ids of all tracked declarations in named member classes, from the compiler's own view of their types. */
        Set<String> methodIds() {
            Set<String> ids = new LinkedHashSet<>();
            for (ExecutableElement m : declaredMethods) {
                if (elements.getOrigin(m) == Elements.Origin.MANDATED
                        || !(m.getEnclosingElement() instanceof TypeElement owner)
                        || owner.getQualifiedName().length() == 0) {
                    continue; // implicit constructors; anonymous and local classes have no canonical name
                }
                List<String> params = new ArrayList<>();
                m.getParameters().forEach(p -> params.add(types.erasure(p.asType()).toString()));
                ids.add(owner.getQualifiedName() + "#" + m.getSimpleName() + "(" + String.join(",", params) + ")");
            }
            return ids;
        }

        private Site siteOfDeclaration(ExecutableElement e) {
            if (elements.getOrigin(e) == Elements.Origin.MANDATED) {
                return null;
            }
            TreePath path = trees.getPath(e);
            if (path == null || !(path.getLeaf() instanceof MethodTree)) {
                return null;
            }
            return siteOf(path);
        }

        private Site siteOf(TreePath path) {
            CompilationUnitTree unit = path.getCompilationUnit();
            long start = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
            if (start < 0) {
                return null;
            }
            Path file = Path.of(unit.getSourceFile().toUri()).toAbsolutePath().normalize();
            return new Site(root.relativize(file).toString().replace('\\', '/'), (int) unit.getLineMap().getLineNumber(start));
        }

        /** Site of the identifier {@code name} at the start of a declaration (a field). */
        private Site siteOfName(TreePath path, String name) {
            CompilationUnitTree unit = path.getCompilationUnit();
            long start = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
            if (start < 0) {
                return null;
            }
            try {
                String text = unit.getSourceFile().getCharContent(true).toString();
                int at = text.indexOf(name, (int) start);
                while (at > 0 && Character.isJavaIdentifierPart(text.charAt(at - 1))) {
                    at = text.indexOf(name, at + 1);
                }
                if (at >= 0) {
                    start = at;
                }
            } catch (IOException e) {
                // fall back to the start of the declaration
            }
            Path file = Path.of(unit.getSourceFile().toUri()).toAbsolutePath().normalize();
            return new Site(root.relativize(file).toString().replace('\\', '/'), (int) unit.getLineMap().getLineNumber(start));
        }

        private final class Scanner extends TreePathScanner<Void, Void> {

            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                Element element = trees.getElement(getCurrentPath());
                boolean pushed = element != null;
                if (pushed) {
                    classes.push(element.asType());
                }
                try {
                    return super.visitClass(tree, unused);
                } finally {
                    if (pushed) {
                        classes.pop();
                    }
                }
            }

            @Override
            public Void visitMethod(MethodTree tree, Void unused) {
                Element element = trees.getElement(getCurrentPath());
                boolean member = getCurrentPath().getParentPath().getLeaf() instanceof ClassTree;
                boolean tracked = member && element instanceof ExecutableElement
                        && elements.getOrigin(element) != Elements.Origin.MANDATED;
                if (tracked) {
                    declaredMethods.add((ExecutableElement) element);
                    Site site = siteOf(getCurrentPath());
                    if (site != null) {
                        callers.push(site);
                    } else {
                        tracked = false;
                    }
                }
                try {
                    return super.visitMethod(tree, unused);
                } finally {
                    if (tracked) {
                        callers.pop();
                    }
                }
            }

            /** A field initializer is its own execution context, identified by the line of the field's name. */
            @Override
            public Void visitVariable(VariableTree tree, Void unused) {
                Element declared = trees.getElement(getCurrentPath());
                boolean field = getCurrentPath().getParentPath().getLeaf() instanceof ClassTree
                        && tree.getInitializer() != null
                        && (declared == null || declared.getKind() != ElementKind.ENUM_CONSTANT); // not tracked
                boolean pushed = false;
                if (field) {
                    Site site = siteOfName(getCurrentPath(), tree.getName().toString());
                    if (site != null) {
                        callers.push(site);
                        pushed = true;
                    }
                }
                try {
                    return super.visitVariable(tree, unused);
                } finally {
                    if (pushed) {
                        callers.pop();
                    }
                }
            }

            /** Static and instance initializer blocks are execution contexts of their own. */
            @Override
            public Void visitBlock(BlockTree tree, Void unused) {
                boolean initializer = getCurrentPath().getParentPath().getLeaf() instanceof ClassTree;
                boolean pushed = false;
                if (initializer) {
                    Site site = siteOf(getCurrentPath());
                    if (site != null) {
                        callers.push(site);
                        pushed = true;
                    }
                }
                try {
                    return super.visitBlock(tree, unused);
                } finally {
                    if (pushed) {
                        callers.pop();
                    }
                }
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                Element target = trees.getElement(getCurrentPath());
                if (target instanceof ExecutableElement ee && !callers.isEmpty()) {
                    ExpressionTree select = tree.getMethodSelect();
                    boolean superCall = select instanceof MemberSelectTree ms && ms.getExpression().toString().equals("super");
                    TypeMirror receiver = null;
                    if (select instanceof MemberSelectTree ms) {
                        TreePath selectPath = new TreePath(getCurrentPath(), select);
                        receiver = trees.getTypeMirror(new TreePath(selectPath, ms.getExpression()));
                    } else if (!classes.isEmpty()) {
                        receiver = classes.peek();
                    }
                    calls.add(new Call(callers.peek(), ee, receiver, isVirtual(ee) && !superCall));
                }
                return super.visitMethodInvocation(tree, unused);
            }

            @Override
            public Void visitNewClass(NewClassTree tree, Void unused) {
                Element target = trees.getElement(getCurrentPath());
                if (target instanceof ExecutableElement ee && !callers.isEmpty()) {
                    calls.add(new Call(callers.peek(), ee, null, false));
                }
                return super.visitNewClass(tree, unused);
            }

            @Override
            public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                Element target = trees.getElement(getCurrentPath());
                if (target instanceof ExecutableElement ee && !callers.isEmpty()) {
                    TypeMirror receiver = null;
                    if (tree.getMode() == MemberReferenceTree.ReferenceMode.INVOKE) {
                        receiver = trees.getTypeMirror(new TreePath(getCurrentPath(), tree.getQualifierExpression()));
                    }
                    calls.add(new Call(callers.peek(), ee, receiver, isVirtual(ee)));
                }
                return super.visitMemberReference(tree, unused);
            }
        }

        private static boolean isVirtual(ExecutableElement e) {
            return e.getKind() == ElementKind.METHOD
                    && !e.getModifiers().contains(Modifier.STATIC)
                    && !e.getModifiers().contains(Modifier.PRIVATE)
                    && !e.getModifiers().contains(Modifier.FINAL);
        }
    }
}
