package com.repoimpact.analysis;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithImplements;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.EdgeKind;
import com.repoimpact.model.MethodNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Parses every .java file under a directory and extracts classes, methods, constructors,
 * anonymous-class methods, field initializers, initializer blocks and the calls between them.
 *
 * <p><b>Identity.</b> A method is identified by its fully qualified class and its erased, fully
 * qualified parameter types ({@link MethodIds}), so two classes with the same simple name in
 * different packages never collide. Anonymous classes are named after where they are written, e.g. {@code pkg.Outer$method$Runnable} (see ClassNames)
 *
 * <p><b>Execution contexts.</b> Every call belongs to the code that contains it: a method, a
 * constructor, an anonymous-class method, a field initializer ({@code <field:x>}) or an initializer
 * block ({@code <static-init:1>}, {@code <instance-init:1>}). Constructors are linked to the instance
 * initializers they run, and constructors and static methods to the static initializers.
 *
 * <p><b>How a call is resolved</b>
 * <ol>
 *   <li>JavaSymbolSolver resolves the call to its exact declaration (overloads, generics, lambdas,
 *       inheritance and chained calls included). A declaration inside the repository gives a
 *       CONFIRMED edge. Calls to the JDK or libraries are not dependencies and are dropped.</li>
 *   <li>If the solver cannot resolve a call (missing libraries, unusual code), a simpler fallback
 *       reads types from declarations and picks overloads by argument types. Its results are never
 *       better than INFERRED when the solver is on; when several targets remain they are UNKNOWN.</li>
 * </ol>
 * A call through a supertype may run an overriding method in a subtype, so each overriding method
 * also gets an INFERRED edge.
 *
 * <p>Known limits: reflection and dependency injection are invisible; enum constant bodies and
 * record compact constructors are not tracked; a type reachable only through a wildcard import of
 * a non-JDK package is assumed to be in the file's own package when building parameter ids.
 */
public class JavaRepoAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(JavaRepoAnalyzer.class);

    private static final class ClassInfo {
        final String qname;
        final String simpleName;
        final Node node;
        final CompilationUnit cu;
        final String file;
        final boolean anonymous;
        boolean isInterface;
        ClassInfo parent;
        /** Canonical key of the class this one extends (null for interfaces, enums and plain Object subclasses). */
        String superclass;
        final List<String> supertypes = new ArrayList<>();
        final Map<String, String> fieldTypes = new HashMap<>();
        final List<MethodNode> methods = new ArrayList<>();
        final List<MethodNode> instanceInitializers = new ArrayList<>();
        final List<MethodNode> staticInitializers = new ArrayList<>();
        boolean hasConstructor;

        ClassInfo(String qname, String simpleName, Node node, CompilationUnit cu, String file, boolean anonymous) {
            this.qname = qname;
            this.simpleName = simpleName;
            this.node = node;
            this.cu = cu;
            this.file = file;
            this.anonymous = anonymous;
        }
    }

    private record Declared(Node body, MethodNode node, ClassInfo owner) {
    }

    private enum Status { IN_REPO, EXTERNAL, UNTRACKED, FAILED }

    private record Resolution(Status status, MethodNode node) {
        static final Resolution FAILED = new Resolution(Status.FAILED, null);
        static final Resolution EXTERNAL = new Resolution(Status.EXTERNAL, null);
        static final Resolution UNTRACKED = new Resolution(Status.UNTRACKED, null);
    }

    private final boolean useSymbolSolver;

    private final Map<String, ClassInfo> classes = new LinkedHashMap<>();
    private final Map<Node, ClassInfo> infoByNode = new IdentityHashMap<>();
    private final Map<String, List<ClassInfo>> bySimpleName = new HashMap<>();
    private final Map<String, Set<String>> directSubtypes = new HashMap<>();
    private final Map<String, CallEdge> edges = new LinkedHashMap<>();
    private final Map<String, MethodNode> byLocation = new HashMap<>();
    private final Map<String, List<MethodNode>> byFileAndLine = new HashMap<>();
    private final List<String> untrackedSamples = new ArrayList<>();
    private final Map<String, String> returnTypes = new HashMap<>();
    /** Parameter types of each method as the heuristic sees them (repository classes by qualified name). */
    private final Map<String, List<String>> heuristicParams = new HashMap<>();
    private final Set<String> nonVirtual = new HashSet<>();
    /** Private and static methods never override anything, even with the same signature. */
    private final Set<String> cannotOverride = new HashSet<>();
    private final Set<String> staticMethods = new HashSet<>();
    /** Ids of methods with a parameter whose declared type is a type variable (its erasure is a bound, often Object). */
    private final Set<String> typeVariableParams = new HashSet<>();
    /** Ids of methods and constructors whose last parameter is {@code T...}. */
    private final Set<String> varargsMethods = new HashSet<>();
    /** Per class: static fields whose value is not a compile-time constant (reading one initializes the class). */
    private final Map<String, Set<String>> initializingStaticFields = new HashMap<>();
    private final List<String> warnings = new ArrayList<>();
    private int solverResolved;
    private int solverExternal;
    private int solverUntracked;
    private int solverFailed;

    /** Uses JavaSymbolSolver, with the heuristic fallback for calls it cannot resolve. */
    public JavaRepoAnalyzer() {
        this(true);
    }

    /** @param useSymbolSolver false to use only the heuristic resolver (for comparison and tests) */
    public JavaRepoAnalyzer(boolean useSymbolSolver) {
        this.useSymbolSolver = useSymbolSolver;
    }

    public AnalysisResult analyze(Path root) throws IOException {
        classes.clear();
        infoByNode.clear();
        bySimpleName.clear();
        directSubtypes.clear();
        edges.clear();
        byLocation.clear();
        byFileAndLine.clear();
        untrackedSamples.clear();
        returnTypes.clear();
        heuristicParams.clear();
        nonVirtual.clear();
        cannotOverride.clear();
        staticMethods.clear();
        typeVariableParams.clear();
        varargsMethods.clear();
        initializingStaticFields.clear();
        solverResolved = 0;
        solverExternal = 0;
        solverUntracked = 0;
        solverFailed = 0;

        warnings.clear();
        List<CompilationUnit> units = new ArrayList<>();
        Set<Path> sourceRoots = new LinkedHashSet<>();
        Map<CompilationUnit, Path> absolutePaths = new IdentityHashMap<>();
        ParserConfiguration config = Parsers.configuration();
        JavaParser parser = new JavaParser(config);

        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }

        // Pass 1a: register every class, nested class and anonymous class under its qualified name.
        int parsed = 0;
        List<ClassInfo> registered = new ArrayList<>();
        for (Path file : files) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            Path absolute = file.toAbsolutePath().normalize();
            ParseResult<CompilationUnit> result;
            try {
                result = parser.parse(absolute);
            } catch (IOException e) {
                warnings.add("Could not read " + rel + ": " + e.getMessage());
                continue;
            }
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                warnings.add("Could not parse " + rel + ": " + Parsers.firstProblem(result));
                continue;
            }
            CompilationUnit cu = result.getResult().get();
            parsed++;
            units.add(cu);
            absolutePaths.put(cu, absolute);
            sourceRoots.add(sourceRootOf(absolute, cu));

            for (Node owner : ClassNames.owners(cu)) {
                String qname = ClassNames.qualifiedName(owner);
                if (classes.containsKey(qname)) {
                    warnings.add("Duplicate class '" + qname + "' in " + rel + " skipped");
                    continue;
                }
                boolean anonymous = ClassNames.isAnonymous(owner);
                String simple = anonymous ? qname.substring(qname.lastIndexOf('$')) : ((TypeDeclaration<?>) owner).getNameAsString();
                ClassInfo info = new ClassInfo(qname, simple, owner, cu, rel, anonymous);
                info.isInterface = owner instanceof ClassOrInterfaceDeclaration c && c.isInterface();
                classes.put(qname, info);
                infoByNode.put(owner, info);
                registered.add(info);
                if (!anonymous) {
                    bySimpleName.computeIfAbsent(simple, k -> new ArrayList<>()).add(info);
                }
            }
        }

        // Pass 1b: supertypes, fields and members (needs every class registered to resolve type names).
        List<Declared> declared = new ArrayList<>();
        for (ClassInfo info : registered) {
            Node container = ClassNames.container(info.node);
            info.parent = container == null ? null : infoByNode.get(container);
        }
        for (ClassInfo info : registered) {
            readSupertypes(info);
        }
        for (ClassInfo info : registered) {
            Path absolute = absolutePaths.get(info.cu);
            readMembers(info, absolute, declared);
        }
        for (ClassInfo info : registered) {
            for (String sup : info.supertypes) {
                directSubtypes.computeIfAbsent(sup, k -> new LinkedHashSet<>()).add(info.qname);
            }
        }

        if (useSymbolSolver) {
            CombinedTypeSolver typeSolver = new CombinedTypeSolver();
            typeSolver.add(new ReflectionTypeSolver(true)); // the JDK
            for (Path sourceRoot : sourceRoots) {
                typeSolver.add(new JavaParserTypeSolver(sourceRoot, config));
            }
            JavaSymbolSolver solver = new JavaSymbolSolver(typeSolver);
            units.forEach(solver::inject);
        }

        // Pass 2: the calls inside each piece of code.
        for (Declared d : declared) {
            Node body = d.body();
            addImplicitSuperConstructorCall(d);
            addInitializerLinks(d);
            addStaticFieldInitializationLinks(d);
            for (MethodCallExpr call : ExecutionScope.collect(body, MethodCallExpr.class)) {
                resolveMethodCall(call, body, d.node(), d.owner());
            }
            for (ObjectCreationExpr creation : ExecutionScope.collect(body, ObjectCreationExpr.class)) {
                resolveConstructorCall(creation, body, d.node(), d.owner());
                addCreationLinks(creation, d.node(), d.owner());
            }
            for (ExplicitConstructorInvocationStmt stmt : ExecutionScope.collect(body, ExplicitConstructorInvocationStmt.class)) {
                Resolution r = solve(() -> stmt.resolve().toAst());
                if (r.status() == Status.IN_REPO) {
                    addEdge(d.node(), r.node(), Confidence.CONFIRMED);
                } else if (r.status() == Status.FAILED) {
                    resolveExplicitConstructorFallback(stmt, body, d.node(), d.owner());
                }
            }
            for (MethodReferenceExpr ref : ExecutionScope.collect(body, MethodReferenceExpr.class)) {
                Resolution r = solve(() -> ref.resolve().toAst());
                if (r.status() == Status.IN_REPO) {
                    addEdge(d.node(), r.node(), Confidence.CONFIRMED);
                    if (!(ref.getScope() instanceof SuperExpr)) { // super::m is not virtual
                        addDispatchEdges(d.node(), r.node(), null);
                    }
                } else if (r.status() == Status.FAILED) {
                    resolveMethodReferenceByHeuristic(ref, body, d.node(), d.owner());
                }
            }
        }

        warnings.addAll(untrackedSamples);
        warnings.forEach(w -> log.warn("analysis warning: {}", w));
        log.info("analyzed {} files: {} classes, {} calls resolved by solver, {} fell back to heuristic",
                parsed, classes.size(), solverResolved, solverFailed);
        List<MethodNode> allMethods = classes.values().stream().flatMap(c -> c.methods.stream()).toList();
        return new AnalysisResult(
                parsed,
                new ArrayList<>(classes.keySet()),
                allMethods,
                new ArrayList<>(edges.values()),
                new ArrayList<>(warnings),
                new AnalysisResult.Stats(solverResolved, solverExternal, solverUntracked, solverFailed));
    }

    private void readSupertypes(ClassInfo info) {
        if (info.node instanceof ClassOrInterfaceDeclaration c) {
            for (ClassOrInterfaceType t : c.getExtendedTypes()) {
                info.supertypes.add(canon(t.getNameWithScope(), info));
            }
            if (!c.isInterface() && !c.getExtendedTypes().isEmpty()) {
                info.superclass = canon(c.getExtendedTypes().get(0).getNameWithScope(), info);
            }
        }
        if (info.node instanceof NodeWithImplements<?> impl) {
            for (ClassOrInterfaceType t : impl.getImplementedTypes()) {
                info.supertypes.add(canon(t.getNameWithScope(), info));
            }
        }
        if (info.anonymous && info.node instanceof com.github.javaparser.ast.body.EnumConstantDeclaration) {
            // the body of an enum constant is a subclass of the enum it belongs to
            Node enclosing = ClassNames.container(info.node);
            ClassInfo enumInfo = enclosing == null ? null : infoByNode.get(enclosing);
            if (enumInfo != null) {
                info.supertypes.add(enumInfo.qname);
                info.superclass = enumInfo.qname;
            }
        } else if (info.anonymous) {
            String sup = canon(((ObjectCreationExpr) info.node).getType().getNameWithScope(), info);
            info.supertypes.add(sup);
            ClassInfo supInfo = classes.get(sup);
            if (supInfo != null && !supInfo.isInterface) {
                info.superclass = sup;
            }
        }
    }

    private void readMembers(ClassInfo info, Path absolute, List<Declared> declared) {
        List<? extends BodyDeclaration<?>> members = ClassNames.bodyOf(info.node);
        Set<String> classTypeParams = typeParameterNames(info.node);
        for (BodyDeclaration<?> m : members) {
            if (m instanceof FieldDeclaration f) {
                for (VariableDeclarator v : f.getVariables()) {
                    typeName(v.getType(), info).ifPresent(t -> info.fieldTypes.put(v.getNameAsString(), t));
                    if ((f.isStatic() || info.isInterface) && !isConstantVariable(f, v)) {
                        initializingStaticFields.computeIfAbsent(info.qname, k -> new HashSet<>()).add(v.getNameAsString());
                    }
                }
            }
        }
        for (SourceMethods.ParsedMethod pm : SourceMethods.extractOwner(info.node, info.file)) {
            MethodNode node = pm.node();
            Node decl = pm.declaration();
            info.methods.add(node);
            declared.add(new Declared(decl, node, info));
            byLocation.put(locationKey(absolute, node.startLine(), node.startColumn()), node);
            byFileAndLine.computeIfAbsent((absolute.getFileName() + ":" + node.startLine()).toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>()).add(node);
            switch (node.context()) {
                case INSTANCE_INITIALIZER -> info.instanceInitializers.add(node);
                case STATIC_INITIALIZER -> info.staticInitializers.add(node);
                case FIELD_INITIALIZER -> {
                    boolean isStatic = ((FieldDeclaration) decl.getParentNode().orElseThrow()).isStatic();
                    (isStatic ? info.staticInitializers : info.instanceInitializers).add(node);
                }
                case CONSTRUCTOR -> {
                    info.hasConstructor = true;
                    nonVirtual.add(node.id());
                    if (decl instanceof CallableDeclaration<?> callable) {
                        registerParams(node, callable, info);
                    } else {
                        registerParams(node, SourceMethods.recordParameters(info.node), info); // compact constructor
                    }
                }
                default -> {
                    MethodDeclaration md = (MethodDeclaration) decl;
                    registerParams(node, md, info);
                    if (md.isStatic() || md.isPrivate() || md.isFinal()) {
                        nonVirtual.add(node.id());
                    }
                    if (md.isStatic() || md.isPrivate()) {
                        cannotOverride.add(node.id());
                    }
                    if (md.isStatic()) {
                        staticMethods.add(node.id());
                    }
                    Set<String> typeParams = new HashSet<>(classTypeParams);
                    typeParams.addAll(typeParameterNames(md));
                    for (Parameter mp : md.getParameters()) {
                        if (mp.getType().isClassOrInterfaceType()
                                && typeParams.contains(mp.getType().asClassOrInterfaceType().getNameAsString())) {
                            typeVariableParams.add(node.id());
                        }
                    }
                    String written = md.getType().isVoidType() ? "void" : typeName(md.getType(), info).orElse(null);
                    String writtenSimple = md.getType().isClassOrInterfaceType()
                            ? md.getType().asClassOrInterfaceType().getNameAsString() : written;
                    if (written != null && !typeParams.contains(writtenSimple)) {
                        returnTypes.put(node.id(), written);
                    }
                }
            }
        }
    }

    private void registerParams(MethodNode node, CallableDeclaration<?> decl, ClassInfo info) {
        registerParams(node, decl.getParameters(), info);
    }

    private void registerParams(MethodNode node, List<Parameter> parameters, ClassInfo info) {
        if (!parameters.isEmpty() && parameters.get(parameters.size() - 1).isVarArgs()) {
            varargsMethods.add(node.id());
        }
        List<String> params = new ArrayList<>();
        for (Parameter p : parameters) {
            params.add(erasedTypeVariable(p, info).orElseGet(() -> heuristicType(p.getType(), info)));
        }
        heuristicParams.put(node.id(), params);
    }

    /**
     * If the parameter is declared with a class or method type variable, its erasure: the first bound, or Object.
     * Comparing erasures lets {@code put(T)} (T extends Number) compete with {@code put(Integer)} by the Java rules.
     */
    private Optional<String> erasedTypeVariable(Parameter p, ClassInfo info) {
        if (!p.getType().isClassOrInterfaceType() || p.getType().asClassOrInterfaceType().getScope().isPresent()) {
            return Optional.empty();
        }
        String name = p.getType().asClassOrInterfaceType().getNameAsString();
        for (Node n = p.getParentNode().orElse(null); n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof NodeWithTypeParameters<?> generic) {
                for (var tp : generic.getTypeParameters()) {
                    if (tp.getNameAsString().equals(name)) {
                        return Optional.of(tp.getTypeBound().isEmpty() ? "Object"
                                : heuristicType(tp.getTypeBound().get(0), info));
                    }
                }
            }
        }
        return Optional.empty();
    }

    // ---- names of types in source -------------------------------------------

    /**
     * The key of the repository class that {@code written} refers to from inside {@code ctx}
     * (nested classes, imports, same package, wildcard imports, then a unique simple name), or the
     * name as written when it is not a repository class (JDK, libraries, type variables, primitives).
     */
    private String canon(String written, ClassInfo ctx) {
        int dot = written.indexOf('.');
        if (dot >= 0) {
            String first = written.substring(0, dot);
            if (Character.isLowerCase(first.charAt(0))) {
                return written; // already package-qualified
            }
            return canon(first, ctx) + written.substring(dot);
        }
        for (ClassInfo ci = ctx; ci != null; ci = ci.parent) {
            if (!ci.anonymous && ci.simpleName.equals(written)) {
                return ci.qname;
            }
            String member = memberClass(ci, written, new HashSet<>());
            if (member != null) {
                return member;
            }
            if (classes.containsKey(ci.qname + "$1" + written)) {
                return ci.qname + "$1" + written;
            }
        }
        for (ImportDeclaration imp : ctx.cu.getImports()) {
            if (!imp.isAsterisk() && !imp.isStatic()
                    && imp.getNameAsString().endsWith("." + written)) {
                return classes.containsKey(imp.getNameAsString()) ? imp.getNameAsString() : written;
            }
        }
        String pkg = ClassNames.packageOf(ctx.node);
        String samePackage = pkg.isEmpty() ? written : pkg + "." + written;
        if (classes.containsKey(samePackage)) {
            return samePackage;
        }
        // On-demand imports (import a.b.*): every package that really contains such a class is a candidate.
        // Two candidates mean the name is ambiguous (javac rejects such code), so none is chosen.
        List<String> wildcardMatches = wildcardMatches(written, ctx);
        boolean externalWildcard = hasExternalWildcard(written, ctx);
        if (wildcardMatches.size() == 1) {
            return wildcardMatches.get(0);
        }
        if (wildcardMatches.size() > 1) {
            String warning = "Ambiguous type '" + written + "' in " + ctx.file + ": could be "
                    + String.join(" or ", wildcardMatches) + "; no package was assumed";
            if (!warnings.contains(warning)) {
                warnings.add(warning);
            }
            return written;
        }
        // Guess from the simple name only when nothing in the imports could have supplied the class.
        List<ClassInfo> sameName = bySimpleName.getOrDefault(written, List.of());
        return sameName.size() == 1 && !externalWildcard ? sameName.get(0).qname : written;
    }

    /** Repository classes called {@code simple} that an on-demand import of {@code ctx}'s file could supply. */
    private List<String> wildcardMatches(String simple, ClassInfo ctx) {
        List<String> out = new ArrayList<>();
        for (ImportDeclaration imp : ctx.cu.getImports()) {
            if (imp.isAsterisk() && !imp.isStatic()) {
                String candidate = imp.getNameAsString() + "." + simple;
                if (classes.containsKey(candidate) && !out.contains(candidate)) {
                    out.add(candidate);
                }
            }
        }
        return out;
    }

    /** True if some on-demand import names a package that is neither in the repository nor the JDK. */
    private boolean hasExternalWildcard(String simple, ClassInfo ctx) {
        for (ImportDeclaration imp : ctx.cu.getImports()) {
            if (imp.isAsterisk() && !imp.isStatic() && !classes.containsKey(imp.getNameAsString() + "." + simple)
                    && !isRepositoryPackage(imp.getNameAsString()) && !isJdkPackage(imp.getNameAsString())) {
                return true; // a library package we have no source for
            }
        }
        return false;
    }

    /**
     * When the callee's class is only reachable through two or more on-demand imports (and nothing in the file,
     * an explicit import or the package picks one), the candidates; otherwise an empty list.
     */
    private List<String> ambiguousWildcardCandidates(MethodNode callee, ClassInfo owner) {
        ClassInfo declaring = classes.get(callee.className());
        if (declaring == null || declaring.parent != null || declaring.anonymous) {
            return List.of();
        }
        String simple = declaring.simpleName;
        List<String> matches = wildcardMatches(simple, owner);
        if (matches.size() < 2 || !matches.contains(declaring.qname) || !canon(simple, owner).equals(simple)) {
            return List.of();
        }
        return matches;
    }

    private boolean isRepositoryPackage(String pkg) {
        return classes.values().stream().anyMatch(c -> !c.anonymous && ClassNames.packageOf(c.node).equals(pkg));
    }

    private static boolean isJdkPackage(String pkg) {
        return pkg.startsWith("java.") || pkg.startsWith("javax.");
    }

    /** A member class called {@code simple} declared in {@code ci} or inherited from its supertypes. */
    private String memberClass(ClassInfo ci, String simple, Set<String> seen) {
        if (!seen.add(ci.qname)) {
            return null;
        }
        String direct = ci.qname + "." + simple;
        if (classes.containsKey(direct)) {
            return direct;
        }
        for (String sup : ci.supertypes) {
            ClassInfo supInfo = classes.get(sup);
            if (supInfo != null) {
                String inherited = memberClass(supInfo, simple, seen);
                if (inherited != null) {
                    return inherited;
                }
            }
        }
        return null;
    }

    private Optional<String> typeName(Type t, ClassInfo ctx) {
        if (t.isClassOrInterfaceType()) {
            return Optional.of(canon(t.asClassOrInterfaceType().getNameWithScope(), ctx));
        }
        if (t.isPrimitiveType()) {
            return Optional.of(t.asPrimitiveType().asString());
        }
        return Optional.empty();
    }

    /** Parameter type for overload matching: repository classes by key, everything else as written without generics. */
    private String heuristicType(Type t, ClassInfo ctx) {
        return typeName(t, ctx).orElseGet(() -> stripGenerics(t.asString()));
    }

    private static String stripGenerics(String type) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        for (char ch : type.toCharArray()) {
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (depth == 0) {
                out.append(ch);
            }
        }
        return out.toString().trim();
    }

    // ---- links the language guarantees ---------------------------------------

    /**
     * A constructor that does not start with {@code this(...)} or {@code super(...)} calls the
     * superclass's no-argument constructor first. The language fixes that target, so it is CONFIRMED.
     */
    private void addImplicitSuperConstructorCall(Declared d) {
        var block = SourceMethods.constructorBody(d.body());
        if (block == null || d.owner().superclass == null) {
            return;
        }
        var statements = block.getStatements();
        if (!statements.isEmpty() && statements.get(0) instanceof ExplicitConstructorInvocationStmt e
                && (e.isThis() || !e.getArguments().isEmpty())) {
            return; // this(...) delegates; super(args) names its constructor, which is resolved as a call
        }
        linkImplicitSuperChain(d.node(), d.owner());
    }

    /**
     * Running a constructor first runs the superclass's no-argument constructor. A superclass that declares
     * no constructor still has a default one, which runs that class's instance initializers and then the next
     * superclass's constructor, so the walk goes up until a class with a declared constructor is reached.
     * The edge to that constructor is CONFIRMED (the language fixes the target); the initializer links of the
     * classes skipped on the way are INITIALIZATION links.
     */
    private void linkImplicitSuperChain(MethodNode from, ClassInfo cls) {
        ClassInfo sup = cls.superclass == null ? null : classes.get(cls.superclass);
        for (int depth = 0; sup != null && depth < 64; depth++) {
            if (sup.hasConstructor) {
                List<MethodNode> noArg = methodsNamed(sup.qname, MethodIds.CONSTRUCTOR_NAME, 0);
                if (noArg.size() == 1) {
                    // A direct super() call is an ordinary call. Past a default constructor (which is not source code)
                    // the call is made by that default constructor, so from here it is an initialization link.
                    addEdge(from, noArg.get(0), Confidence.CONFIRMED, depth == 0 ? EdgeKind.CALL : EdgeKind.INITIALIZATION);
                }
                return;
            }
            sup.instanceInitializers.forEach(init -> addEdge(from, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            sup = sup.superclass == null ? null : classes.get(sup.superclass);
        }
    }

    /** Initializing a class first initializes its superclasses: their static initializers run before its own. */
    private void linkSuperclassStaticInitializers(MethodNode from, ClassInfo cls) {
        ClassInfo sup = cls.superclass == null ? null : classes.get(cls.superclass);
        for (int depth = 0; sup != null && depth < 64; depth++) {
            sup.staticInitializers.forEach(init -> addEdge(from, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            sup = sup.superclass == null ? null : classes.get(sup.superclass);
        }
    }

    /** A static field is a compile-time constant, and reading it does not initialize the class, when final with a literal. */
    private static boolean isConstantVariable(FieldDeclaration f, VariableDeclarator v) {
        return (f.isFinal() || f.getParentNode().filter(p -> p instanceof ClassOrInterfaceDeclaration c && c.isInterface()).isPresent())
                && v.getInitializer().filter(i -> i.isLiteralExpr() && !i.isNullLiteralExpr()).isPresent();
    }

    /**
     * Reading or writing a static field of another class ({@code Config.VALUE}) initializes the class that
     * declares the field, unless the field is a compile-time constant. INFERRED: the name in front of the dot is
     * taken to be that class.
     */
    private void addStaticFieldInitializationLinks(Declared d) {
        for (com.github.javaparser.ast.expr.FieldAccessExpr access
                : ExecutionScope.collect(d.body(), com.github.javaparser.ast.expr.FieldAccessExpr.class)) {
            String written = access.getScope().toString();
            if (written.isEmpty() || !Character.isUpperCase(written.charAt(0))) {
                continue;
            }
            ClassInfo target = classes.get(canon(written, d.owner()));
            if (target == null || target == d.owner()) {
                continue;
            }
            ClassInfo declaring = declaringClassOfStaticField(target, access.getNameAsString());
            if (declaring == null || declaring == d.owner()) {
                continue;
            }
            declaring.staticInitializers.forEach(init -> addEdge(d.node(), init, Confidence.INFERRED, EdgeKind.INITIALIZATION));
            linkSuperclassStaticInitializersInferred(d.node(), declaring);
        }
    }

    private void linkSuperclassStaticInitializersInferred(MethodNode from, ClassInfo cls) {
        ClassInfo sup = cls.superclass == null ? null : classes.get(cls.superclass);
        for (int depth = 0; sup != null && depth < 64; depth++) {
            sup.staticInitializers.forEach(init -> addEdge(from, init, Confidence.INFERRED, EdgeKind.INITIALIZATION));
            sup = sup.superclass == null ? null : classes.get(sup.superclass);
        }
    }

    private ClassInfo declaringClassOfStaticField(ClassInfo cls, String field) {
        ClassInfo c = cls;
        for (int depth = 0; c != null && depth < 64; depth++) {
            if (initializingStaticFields.getOrDefault(c.qname, Set.of()).contains(field)) {
                return c;
            }
            c = c.superclass == null ? null : classes.get(c.superclass);
        }
        return null;
    }

    /**
     * Constructors run the instance initializers of their class (unless they start with
     * {@code this(...)}, which delegates); constructors and static methods trigger the static
     * initializers. Both are fixed by the language, so the edges are CONFIRMED.
     */
    private void addInitializerLinks(Declared d) {
        ClassInfo owner = d.owner();
        MethodNode node = d.node();
        if (node.context() == AnalysisContextType.CONSTRUCTOR) {
            var statements = SourceMethods.constructorBody(d.body()).getStatements();
            boolean delegates = !statements.isEmpty()
                    && statements.get(0) instanceof ExplicitConstructorInvocationStmt e && e.isThis();
            if (!delegates) {
                owner.instanceInitializers.forEach(init -> addEdge(node, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            }
            owner.staticInitializers.forEach(init -> addEdge(node, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            linkSuperclassStaticInitializers(node, owner);
        } else if (staticMethods.contains(node.id())) {
            owner.staticInitializers.forEach(init -> addEdge(node, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            linkSuperclassStaticInitializers(node, owner);
        }
    }

    /**
     * {@code new X(...)}: when X declares no constructor its instance initializers run right here;
     * an anonymous class body is created here, so the code that creates it is linked to its methods
     * (INFERRED: they run when the object is used, which may be elsewhere).
     */
    private void addCreationLinks(ObjectCreationExpr creation, MethodNode creator, ClassInfo owner) {
        ClassInfo anonymous = infoByNode.get(creation);
        if (anonymous != null) {
            anonymous.instanceInitializers.forEach(init -> addEdge(creator, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            for (MethodNode m : anonymous.methods) {
                if (m.context() == AnalysisContextType.ANONYMOUS_METHOD) {
                    addEdge(creator, m, Confidence.INFERRED, EdgeKind.CREATION);
                }
            }
            return;
        }
        ClassInfo created = classes.get(canon(creation.getType().getNameWithScope(), owner));
        if (created != null && !created.hasConstructor) {
            created.instanceInitializers.forEach(init -> addEdge(creator, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            created.staticInitializers.forEach(init -> addEdge(creator, init, Confidence.CONFIRMED, EdgeKind.INITIALIZATION));
            linkSuperclassStaticInitializers(creator, created);
            linkImplicitSuperChain(creator, created); // the default constructor calls super() as well
        }
    }

    // ---- resolution with JavaSymbolSolver ---------------------------------

    private Resolution solve(Supplier<Optional<? extends Node>> declarationOfTarget) {
        if (!useSymbolSolver) {
            return Resolution.FAILED;
        }
        try {
            Optional<? extends Node> ast = declarationOfTarget.get();
            if (ast.isEmpty()) {
                solverExternal++; // declared in the JDK or a library: no source in the repository
                return Resolution.EXTERNAL;
            }
            Node n = ast.get();
            Optional<Path> path = n.findCompilationUnit().flatMap(CompilationUnit::getStorage).map(s -> s.getPath());
            Optional<Integer> line = n.getBegin().map(p -> p.line);
            Optional<Integer> column = n.getBegin().map(p -> p.column);
            if (path.isPresent() && line.isPresent() && column.isPresent()) {
                MethodNode node = byLocation.get(locationKey(path.get().toAbsolutePath().normalize(), line.get(), column.get()));
                if (node != null) {
                    solverResolved++;
                    return new Resolution(Status.IN_REPO, node);
                }
            }
            MethodNode byLine = path.isPresent() && line.isPresent() ? uniqueByFileAndLine(path.get(), line.get(), n) : null;
            if (byLine != null) {
                solverResolved++;
                return new Resolution(Status.IN_REPO, byLine);
            }
            solverUntracked++;
            if (untrackedSamples.size() < 10) {
                untrackedSamples.add("symbol solver resolved a call to " + n.getClass().getSimpleName() + " at "
                        + path.map(Path::toString).orElse("?") + ":" + line.orElse(-1) + ":" + column.orElse(-1)
                        + " which is not a tracked method");
            }
            return Resolution.UNTRACKED;
        } catch (RuntimeException | StackOverflowError e) {
            solverFailed++;
            return Resolution.FAILED;
        }
    }

    private void resolveMethodCall(MethodCallExpr call, Node enclosing, MethodNode caller, ClassInfo owner) {
        Resolution r = solve(() -> call.resolve().toAst());
        if (r.status() == Status.IN_REPO && disagreesWithQualifiedThis(call, r.node(), owner)) {
            // JavaParser 3.26 can resolve Outer.this.m() to a method of the innermost (anonymous) class
            solverResolved--;
            solverFailed++;
            r = Resolution.FAILED;
        }
        switch (r.status()) {
            case IN_REPO -> {
                List<String> ambiguous = ambiguousWildcardCandidates(r.node(), owner);
                if (!ambiguous.isEmpty()) {
                    // The solver picked one of several classes that on-demand imports make equally valid. Java would
                    // reject this code; we keep every candidate as UNKNOWN rather than confirm an arbitrary one.
                    for (String candidate : ambiguous) {
                        for (MethodNode m : findInHierarchy(candidate, call.getNameAsString(), call.getArguments().size(), new HashSet<>())) {
                            addEdge(caller, m, Confidence.UNKNOWN);
                        }
                    }
                    break;
                }
                addEdge(caller, r.node(), Confidence.CONFIRMED);
                boolean superCall = call.getScope().filter(s -> s instanceof SuperExpr).isPresent();
                if (!superCall) {
                    addDispatchEdges(caller, r.node(), receiverClass(call, owner));
                }
            }
            case EXTERNAL, UNTRACKED -> {
                // not a dependency on tracked code
            }
            case FAILED -> resolveMethodCallByHeuristic(call, enclosing, caller, owner);
        }
    }

    /** True if the call is {@code Outer.this.m(...)} and the solver chose a method that Outer does not have or inherit. */
    private boolean disagreesWithQualifiedThis(MethodCallExpr call, MethodNode chosen, ClassInfo owner) {
        if (call.getScope().isEmpty() || !(call.getScope().get() instanceof ThisExpr te) || te.getTypeName().isEmpty()) {
            return false;
        }
        String named = canon(te.getTypeName().get().asString(), owner);
        if (!classes.containsKey(named)) {
            return false;
        }
        return findInHierarchy(named, call.getNameAsString(), call.getArguments().size(), new HashSet<>()).stream()
                .noneMatch(m -> m.id().equals(chosen.id()));
    }

    private void resolveConstructorCall(ObjectCreationExpr creation, Node enclosing, MethodNode caller, ClassInfo owner) {
        Resolution r = solve(() -> creation.resolve().toAst());
        switch (r.status()) {
            case IN_REPO -> addEdge(caller, r.node(), Confidence.CONFIRMED);
            case EXTERNAL, UNTRACKED -> {
            }
            case FAILED -> {
                String type = canon(creation.getType().getNameWithScope(), owner);
                List<MethodNode> ctors = methodsNamed(type, MethodIds.CONSTRUCTOR_NAME, creation.getArguments().size());
                if (ctors.size() > 1) {
                    ctors = narrowByArguments(ctors, creation.getArguments(), enclosing, owner).targets();
                }
                Confidence c = ctors.size() > 1 ? Confidence.UNKNOWN : Confidence.INFERRED;
                for (MethodNode target : ctors) {
                    addEdge(caller, target, c);
                }
            }
        }
    }

    /**
     * {@code this(...)} / {@code super(...)} that the symbol solver could not resolve (it cannot point at a
     * record's compact constructor, for example): choose among the constructors of the target class by
     * argument count and types. The choice is INFERRED, never CONFIRMED.
     */
    private void resolveExplicitConstructorFallback(ExplicitConstructorInvocationStmt stmt, Node enclosing,
                                                    MethodNode caller, ClassInfo owner) {
        String target = stmt.isThis() ? owner.qname : owner.superclass;
        if (target == null) {
            return;
        }
        List<MethodNode> ctors = methodsNamed(target, MethodIds.CONSTRUCTOR_NAME, stmt.getArguments().size());
        if (ctors.size() > 1) {
            ctors = narrowByArguments(ctors, stmt.getArguments(), enclosing, owner).targets();
        }
        for (MethodNode ctor : ctors) {
            if (!ctor.id().equals(caller.id())) {
                addEdge(caller, ctor, Confidence.INFERRED);
            }
        }
    }

    /** The class of the object a call is made on, or null if it cannot be determined. */
    private String receiverClass(MethodCallExpr call, ClassInfo owner) {
        if (call.getScope().isEmpty()) {
            return owner.qname;
        }
        try {
            ResolvedType t = call.getScope().get().calculateResolvedType();
            if (t.isReferenceType()) {
                return t.asReferenceType().getQualifiedName();
            }
        } catch (RuntimeException | StackOverflowError e) {
            // static call on a class name, or the type could not be computed
        }
        return null;
    }

    /**
     * A call on a supertype can run an overriding method in any subtype of the receiver. Those
     * methods get INFERRED edges: likely, but which one runs depends on the object at run time.
     */
    private void addDispatchEdges(MethodNode caller, MethodNode target, String receiverClass) {
        if (nonVirtual.contains(target.id())) {
            return;
        }
        String receiver = receiverClass != null && classes.containsKey(receiverClass) ? receiverClass : target.className();
        int arity = paramCount(target.id());
        String targetParams = String.join(",", paramsOf(target.id()));
        for (String sub : allSubtypes(receiver)) {
            List<MethodNode> overrides = methodsNamed(sub, target.name(), arity).stream()
                    .filter(o -> !cannotOverride.contains(o.id())).toList();
            boolean generic = typeVariableParams.contains(target.id());
            for (MethodNode o : overrides) {
                // An override has the target's parameter types, except that a type variable in the target may be
                // replaced by a concrete type in the subtype (Comparable<T>.compareTo(T) -> compareTo(String)).
                // Anything else with the same name and arity is an overload, not an override.
                if (String.join(",", paramsOf(o.id())).equals(targetParams)
                        || (generic && overrides.size() == 1 && substitutesTypeVariables(o, target))) {
                    addEdge(caller, o, Confidence.INFERRED);
                }
            }
        }
    }

    /** True if every parameter of {@code o} could be what a type-variable parameter of {@code target} became. */
    private boolean substitutesTypeVariables(MethodNode o, MethodNode target) {
        List<String> po = paramsOf(o.id());
        List<String> pt = paramsOf(target.id());
        if (po.size() != pt.size()) {
            return false;
        }
        for (int i = 0; i < po.size(); i++) {
            if (!po.get(i).equals(pt.get(i))
                    && compat(Optional.of(po.get(i)), pt.get(i), classes.get(o.className()), classes.get(target.className())) == Compat.INCOMPATIBLE) {
                return false;
            }
        }
        return true;
    }

    // ---- heuristic fallback -----------------------------------------------

    /**
     * A method reference the symbol solver could not resolve ({@code this::m}, {@code super::m}, {@code Type::m},
     * {@code expr::m}, {@code Outer.this::m}, {@code Type::new}). The target interface is unknown here, so the
     * parameter count cannot be used: every method of that name in the receiver's hierarchy is a candidate. One
     * candidate is the answer (INFERRED while the solver is on); several are all UNKNOWN.
     */
    private void resolveMethodReferenceByHeuristic(MethodReferenceExpr ref, Node enclosing, MethodNode caller, ClassInfo owner) {
        Expression scope = ref.getScope();
        Optional<String> type;
        if (scope instanceof TypeExpr te) {
            // JavaParser reads the scope of u::m as a TYPE even when u is a variable; a plain name is a variable first
            // (local, parameter, field), a class otherwise
            type = te.getType().isClassOrInterfaceType() && te.getType().asClassOrInterfaceType().getScope().isEmpty()
                    && te.getType().asClassOrInterfaceType().getTypeArguments().isEmpty()
                    ? typeOf(new com.github.javaparser.ast.expr.NameExpr(te.getType().asClassOrInterfaceType().getNameAsString()), enclosing, owner)
                    : typeName(te.getType(), owner);
        } else {
            type = typeOf(scope, enclosing, owner);
        }
        if (type.isEmpty() || !classes.containsKey(type.get())) {
            return; // JDK or library type: outside the analyzed repository
        }
        boolean constructor = ref.getIdentifier().equals("new");
        List<MethodNode> found = new ArrayList<>();
        collectByName(type.get(), constructor ? MethodIds.CONSTRUCTOR_NAME : ref.getIdentifier(), constructor,
                found, new HashSet<>(), new HashSet<>());
        if (found.isEmpty()) {
            return;
        }
        Confidence c = found.size() == 1 ? fallbackConfidence(Confidence.CONFIRMED) : Confidence.UNKNOWN;
        boolean superRef = scope instanceof SuperExpr;
        for (MethodNode target : found) {
            addEdge(caller, target, c);
            if (!superRef && !constructor) {
                addDispatchEdges(caller, target, type.get());
            }
        }
    }

    /** Methods called {@code name} in the class and its supertypes, whatever their parameters; an override hides what it overrides. */
    private void collectByName(String cls, String name, boolean ownOnly, List<MethodNode> out, Set<String> signatures, Set<String> visited) {
        ClassInfo info = classes.get(cls);
        if (info == null || !visited.add(cls)) {
            return;
        }
        for (MethodNode m : info.methods) {
            if (m.name().equals(name) && signatures.add(String.join(",", paramsOf(m.id())))) {
                out.add(m);
            }
        }
        if (!ownOnly) {
            for (String sup : info.supertypes) {
                collectByName(sup, name, false, out, signatures, visited);
            }
        }
    }

    private void resolveMethodCallByHeuristic(MethodCallExpr call, Node enclosing, MethodNode caller, ClassInfo owner) {
        String name = call.getNameAsString();
        int arity = call.getArguments().size();

        Optional<String> receiver = call.getScope().isEmpty()
                ? Optional.of(implicitReceiver(name, arity, owner))
                : typeOf(call.getScope().get(), enclosing, owner);

        if (receiver.isPresent()) {
            String type = receiver.get();
            if (!classes.containsKey(type)) {
                return; // JDK / library type: outside the analyzed repository
            }
            List<MethodNode> found = overloadCandidates(type, name, arity);
            if (found.isEmpty()) {
                return;
            }
            List<MethodNode> targets = found;
            Confidence c = fallbackConfidence(Confidence.CONFIRMED);
            if (found.size() > 1) {
                Narrowing n = narrowByArguments(found, call.getArguments(), enclosing, owner);
                targets = n.targets();
                c = overloadConfidence(n);
            }
            for (MethodNode target : targets) {
                addEdge(caller, target, c);
                if (call.getScope().filter(s -> s instanceof SuperExpr).isEmpty()) {
                    addDispatchEdges(caller, target, type);
                }
            }
            return;
        }

        // Receiver type could not be determined: match by name, then by argument types.
        List<MethodNode> candidates = new ArrayList<>();
        for (ClassInfo info : classes.values()) {
            candidates.addAll(methodsNamed(info.qname, name, arity));
        }
        if (candidates.isEmpty()) {
            return;
        }
        if (candidates.size() > 1) {
            candidates = narrowByArguments(candidates, call.getArguments(), enclosing, owner).targets();
        }
        Confidence c = candidates.size() == 1 ? Confidence.INFERRED : Confidence.UNKNOWN;
        for (MethodNode target : candidates) {
            addEdge(caller, target, c);
        }
    }

    /**
     * The class a call without a receiver goes to: the innermost enclosing class (anonymous classes
     * and nested classes included) that has or inherits a method of that name.
     */
    private String implicitReceiver(String name, int arity, ClassInfo owner) {
        for (ClassInfo ci = owner; ci != null; ci = ci.parent) {
            if (!findInHierarchy(ci.qname, name, arity, new HashSet<>()).isEmpty()) {
                return ci.qname;
            }
        }
        // import static a.B.name;  /  import static a.B.*;  (only when exactly one class supplies the method)
        Set<String> viaStaticImport = new LinkedHashSet<>();
        for (ImportDeclaration imp : owner.cu.getImports()) {
            if (!imp.isStatic()) {
                continue;
            }
            String cls = imp.isAsterisk() ? imp.getNameAsString()
                    : imp.getNameAsString().contains(".") && imp.getName().getIdentifier().equals(name)
                    ? imp.getNameAsString().substring(0, imp.getNameAsString().lastIndexOf('.')) : null;
            if (cls != null && classes.containsKey(cls) && staticMethodExists(cls, name, arity)) {
                viaStaticImport.add(cls);
            }
        }
        return viaStaticImport.size() == 1 ? viaStaticImport.iterator().next() : owner.qname;
    }

    private boolean staticMethodExists(String cls, String name, int arity) {
        return findInHierarchy(cls, name, arity, new HashSet<>()).stream().anyMatch(m -> staticMethods.contains(m.id()));
    }

    /**
     * What a narrowed overload choice may be called: one clear winner is as good as the fallback gets, a single
     * applicable overload is INFERRED, and several remaining overloads are UNKNOWN. Listing every overload as
     * INFERRED would claim more than the evidence supports; as UNKNOWN they are kept, so impact analysis does not
     * lose the call, but they are not presented as likely.
     */
    private Confidence overloadConfidence(Narrowing n) {
        if (n.targets().size() > 1) {
            return Confidence.UNKNOWN;
        }
        return fallbackConfidence(n.certain() ? Confidence.CONFIRMED : Confidence.INFERRED);
    }

    /** With the solver on, a fallback result is never as trustworthy as one the solver confirmed. */
    private Confidence fallbackConfidence(Confidence c) {
        return useSymbolSolver && c == Confidence.CONFIRMED ? Confidence.INFERRED : c;
    }

    private Optional<String> typeOf(Expression e, Node enclosing, ClassInfo owner) {
        if (e instanceof ThisExpr te) {
            if (te.getTypeName().isPresent()) { // Outer.this: the enclosing instance, not the innermost class
                String named = canon(te.getTypeName().get().asString(), owner);
                if (classes.containsKey(named)) {
                    return Optional.of(named);
                }
            }
            return Optional.of(owner.qname);
        }
        if (e instanceof SuperExpr) {
            return owner.supertypes.stream().filter(classes::containsKey).findFirst();
        }
        if (e instanceof ObjectCreationExpr oce) {
            return Optional.of(canon(oce.getType().getNameWithScope(), owner));
        }
        if (e instanceof CastExpr cast) {
            return typeName(cast.getType(), owner);
        }
        if (e instanceof EnclosedExpr enclosed) {
            return typeOf(enclosed.getInner(), enclosing, owner);
        }
        if (e instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr) {
            return fieldType(owner.qname, fa.getNameAsString(), new HashSet<>());
        }
        if (e instanceof MethodCallExpr inner) { // chained call: use the declared return type
            Optional<String> receiver = inner.getScope().isEmpty()
                    ? Optional.of(implicitReceiver(inner.getNameAsString(), inner.getArguments().size(), owner))
                    : typeOf(inner.getScope().get(), enclosing, owner);
            if (receiver.isPresent() && !classes.containsKey(receiver.get())) {
                return jdkReturnType(receiver.get(), inner.getNameAsString(), inner.getArguments().size(), owner);
            }
            if (receiver.isEmpty() || !classes.containsKey(receiver.get())) {
                return Optional.empty();
            }
            List<MethodNode> found = findInHierarchy(receiver.get(), inner.getNameAsString(), inner.getArguments().size(), new HashSet<>());
            if (found.size() > 1) {
                found = narrowByArguments(found, inner.getArguments(), enclosing, owner).targets();
            }
            if (found.size() != 1) {
                return Optional.empty();
            }
            return Optional.ofNullable(returnTypes.get(found.get(0).id())).filter(t -> !t.equals("void"));
        }
        if (e instanceof NameExpr ne) {
            String n = ne.getNameAsString();
            Optional<Optional<String>> local = localType(enclosing, n, owner);
            if (local.isPresent()) {
                return local.get();
            }
            Optional<String> field = fieldType(owner.qname, n, new HashSet<>());
            if (field.isPresent()) {
                return field;
            }
            String asClass = canon(n, owner);
            if (classes.containsKey(asClass)) {
                return Optional.of(asClass); // static call on a class
            }
            return jdkClass(n, owner).map(Class::getSimpleName); // static call on a JDK class, e.g. String.valueOf(x)
        }
        return Optional.empty(); // array access, conditional expressions, etc.
    }

    /**
     * Looks for a parameter (including lambda and catch parameters) or local variable called
     * {@code name}. Returns empty if there is none, otherwise its type (which may itself be empty,
     * e.g. {@code var x = foo();} or an untyped lambda parameter).
     */
    private Optional<Optional<String>> localType(Node decl, String name, ClassInfo owner) {
        for (Parameter p : ExecutionScope.collect(decl, Parameter.class)) {
            if (p.getNameAsString().equals(name)) {
                return Optional.of(typeName(p.getType(), owner));
            }
        }
        for (VariableDeclarator v : ExecutionScope.collect(decl, VariableDeclarator.class)) {
            if (v.getNameAsString().equals(name)) {
                Type t = v.getType();
                if (t.isVarType()) {
                    Optional<String> inferred = v.getInitializer()
                            .filter(i -> i instanceof ObjectCreationExpr)
                            .map(i -> canon(((ObjectCreationExpr) i).getType().getNameWithScope(), owner));
                    return Optional.of(inferred);
                }
                return Optional.of(typeName(t, owner));
            }
        }
        return Optional.empty();
    }

    private Optional<String> fieldType(String className, String field, Set<String> visited) {
        ClassInfo info = classes.get(className);
        if (info == null || !visited.add(className)) {
            return Optional.empty();
        }
        String t = info.fieldTypes.get(field);
        if (t != null) {
            return Optional.of(t);
        }
        for (String sup : info.supertypes) {
            Optional<String> inherited = fieldType(sup, field, visited);
            if (inherited.isPresent()) {
                return inherited;
            }
        }
        return Optional.empty();
    }

    // ---- overload resolution by argument types (fallback only) -----------

    /** BOXING: applicable only after boxing or unboxing (a later phase of overload resolution than widening). */
    private enum Compat { EXACT, COMPATIBLE, BOXING, UNKNOWN, INCOMPATIBLE }

    /** Candidates left after looking at argument types; {@code certain} when one clear winner remains. */
    private record Narrowing(List<MethodNode> targets, boolean certain) {
    }

    private static final Set<String> PRIMITIVES =
            Set.of("byte", "short", "char", "int", "long", "float", "double", "boolean");
    private static final Map<String, String> BOXES = Map.of(
            "Byte", "byte", "Short", "short", "Character", "char", "Integer", "int",
            "Long", "long", "Float", "float", "Double", "double", "Boolean", "boolean");
    private static final Map<String, Integer> RANK =
            Map.of("byte", 0, "short", 1, "char", 1, "int", 2, "long", 3, "float", 4, "double", 5);

    /**
     * Drops overloads whose parameter types cannot accept the call's arguments (allowing widening,
     * boxing and subtyping). When every candidate is ruled out the original list is returned
     * unchanged, so edges are never lost to a wrong elimination.
     */
    private Narrowing narrowByArguments(List<MethodNode> candidates, List<Expression> arguments,
                                        Node enclosing, ClassInfo owner) {
        List<Optional<String>> argTypes = new ArrayList<>();
        for (Expression a : arguments) {
            argTypes.add(argType(a, enclosing, owner));
        }

        record Scored(MethodNode method, int exact, int unknown, boolean boxed) {
        }
        List<Scored> survivors = new ArrayList<>();
        for (MethodNode m : candidates) {
            List<String> params = paramsOf(m.id());
            boolean varargs = varargsMethods.contains(m.id());
            int exact = 0;
            int unknown = 0;
            boolean boxed = false;
            boolean ok = true;
            for (int i = 0; i < argTypes.size() && ok; i++) {
                String param;
                if (varargs && i >= params.size() - 1) {
                    param = componentOf(params.get(params.size() - 1));
                    // a lone argument may also be the array itself, which this comparison cannot tell apart
                    if (argTypes.size() == params.size() && compat(argTypes.get(i), params.get(params.size() - 1)) != Compat.INCOMPATIBLE
                            && argTypes.get(i).isPresent() && argTypes.get(i).get().endsWith("[]")) {
                        param = params.get(params.size() - 1);
                    }
                } else if (i < params.size()) {
                    param = params.get(i);
                } else {
                    break;
                }
                switch (compat(argTypes.get(i), param, owner, classes.get(m.className()))) {
                    case INCOMPATIBLE -> ok = false;
                    case EXACT -> exact++;
                    case UNKNOWN -> unknown++;
                    case BOXING -> boxed = true;
                    case COMPATIBLE -> {
                    }
                }
            }
            if (ok) {
                survivors.add(new Scored(m, exact, unknown, boxed));
            }
        }

        if (survivors.isEmpty()) {
            return new Narrowing(candidates, false);
        }
        // JLS 15.12.2: first the methods applicable without boxing (widening and subtyping only), then with
        // boxing, then variable arity. A later phase only counts when an earlier one found nothing.
        if (survivors.stream().anyMatch(sc -> !sc.boxed()) && survivors.stream().anyMatch(Scored::boxed)
                && argTypes.stream().allMatch(Optional::isPresent)) {
            survivors.removeIf(Scored::boxed);
        }
        // Overload resolution tries fixed-arity applicability before variable arity (JLS 15.12.2): a varargs method
        // only competes when no fixed-arity method is applicable.
        if (survivors.stream().anyMatch(sc -> !varargsMethods.contains(sc.method().id()))
                && survivors.stream().anyMatch(sc -> varargsMethods.contains(sc.method().id()))) {
            survivors.removeIf(sc -> varargsMethods.contains(sc.method().id()));
        }
        if (survivors.size() == 1) {
            Scored s = survivors.get(0);
            return new Narrowing(List.of(s.method()), s.unknown() == 0);
        }
        if (argTypes.stream().allMatch(Optional::isPresent) && survivors.stream().allMatch(sc -> sc.unknown() == 0)) {
            // every argument type is known: the applicable overload that is more specific than all the others wins
            List<Scored> mostSpecific = survivors.stream()
                    .filter(a -> survivors.stream().allMatch(b -> a == b || moreSpecific(a.method(), b.method())))
                    .toList();
            if (mostSpecific.size() == 1) {
                return new Narrowing(List.of(mostSpecific.get(0).method()), true);
            }
        }
        int best = survivors.stream().mapToInt(Scored::exact).max().orElse(0);
        List<Scored> top = survivors.stream().filter(s -> s.exact() == best).toList();
        if (top.size() == 1 && top.get(0).unknown() == 0) {
            return new Narrowing(List.of(top.get(0).method()), true);
        }
        return new Narrowing(survivors.stream().map(Scored::method).toList(), false);
    }

    /** True if every parameter of {@code a} can be passed where {@code b} takes it, so {@code a} is the more specific. */
    private boolean moreSpecific(MethodNode a, MethodNode b) {
        List<String> pa = paramsOf(a.id());
        List<String> pb = paramsOf(b.id());
        if (pa.size() != pb.size()) {
            return false;
        }
        for (int i = 0; i < pa.size(); i++) {
            Compat c = compat(Optional.of(pa.get(i)), pb.get(i), classes.get(a.className()), classes.get(b.className()));
            if (c != Compat.EXACT && c != Compat.COMPATIBLE) {
                return false;
            }
        }
        return true;
    }

    private static String componentOf(String arrayType) {
        return arrayType.endsWith("[]") ? arrayType.substring(0, arrayType.length() - 2) : arrayType;
    }

    private Compat compat(Optional<String> argType, String param) {
        return compat(argType, param, null, null);
    }

    /**
     * @param argContext   class whose imports give the meaning of simple type names in {@code argType}
     * @param paramContext class whose imports give the meaning of simple type names in {@code param}
     */
    private Compat compat(Optional<String> argType, String param, ClassInfo argContext, ClassInfo paramContext) {
        if (argType.isEmpty()) {
            return Compat.UNKNOWN;
        }
        String a = argType.get();
        if (a.equals(param)) {
            return Compat.EXACT;
        }
        if (a.equals("null")) {
            return PRIMITIVES.contains(param) ? Compat.INCOMPATIBLE : Compat.COMPATIBLE;
        }
        if (param.equals("Object")) {
            return PRIMITIVES.contains(a) ? Compat.BOXING : Compat.COMPATIBLE;
        }
        String aBase = PRIMITIVES.contains(a) ? a : BOXES.get(a);
        String pBase = PRIMITIVES.contains(param) ? param : BOXES.get(param);
        if (aBase != null && pBase != null) {
            if (aBase.equals(pBase)) {
                return Compat.BOXING; // boxing or unboxing of the same type
            }
            if (aBase.equals("boolean") || pBase.equals("boolean") || !PRIMITIVES.contains(param)) {
                return Compat.INCOMPATIBLE; // e.g. int -> Long is not allowed
            }
            boolean charShort = (aBase.equals("char") && (pBase.equals("short") || pBase.equals("byte")))
                    || ((aBase.equals("short") || aBase.equals("byte")) && pBase.equals("char"));
            if (charShort || RANK.get(aBase) > RANK.get(pBase)) {
                return Compat.INCOMPATIBLE;
            }
            return BOXES.containsKey(a) ? Compat.BOXING : Compat.COMPATIBLE; // Integer -> long unboxes first
        }
        if (param.equals("Number") && aBase != null && !aBase.equals("boolean") && !aBase.equals("char")) {
            return PRIMITIVES.contains(a) ? Compat.BOXING : Compat.COMPATIBLE;
        }
        boolean aKnown = aBase != null || a.equals("String");
        boolean pKnown = pBase != null || param.equals("String");
        if (aKnown && pKnown) {
            return Compat.INCOMPATIBLE; // e.g. String vs int
        }
        boolean aRepo = classes.containsKey(a);
        boolean pRepo = classes.containsKey(param);
        if (aRepo && pRepo) {
            return isSubtypeOf(a, param, new HashSet<>()) ? Compat.COMPATIBLE : Compat.INCOMPATIBLE;
        }
        if ((aKnown && pRepo) || (aRepo && pKnown)) {
            return Compat.INCOMPATIBLE;
        }
        // JDK types on either side: the JDK itself says whether one is a subtype of the other.
        Optional<Class<?>> paramJdk = jdkClass(param, paramContext);
        Optional<Class<?>> argJdk = PRIMITIVES.contains(a) ? Optional.empty() : jdkClass(a, argContext);
        if (argJdk.isPresent() && pRepo) {
            return Compat.INCOMPATIBLE; // a JDK class can never be a subtype of a class declared in the repository
        }
        if (paramJdk.isPresent()) {
            if (PRIMITIVES.contains(a)) {
                Class<?> boxed = jdkClass(boxOf(a), null).orElse(null);
                return boxed == null ? Compat.UNKNOWN
                        : paramJdk.get().isAssignableFrom(boxed) ? Compat.BOXING : Compat.INCOMPATIBLE;
            }
            if (argJdk.isPresent()) {
                return paramJdk.get().isAssignableFrom(argJdk.get()) ? Compat.COMPATIBLE : Compat.INCOMPATIBLE;
            }
            if (aRepo) {
                return repoClassVersusJdk(a, paramJdk.get());
            }
        }
        return Compat.UNKNOWN; // library types, type variables, arrays: cannot tell
    }

    /**
     * The return type of a JDK method, when every public overload with that name and parameter count agrees on one
     * type that is not Object (an Object return may be a type variable, so it tells us nothing).
     */
    private Optional<String> jdkReturnType(String receiverType, String method, int arity, ClassInfo ctx) {
        Optional<Class<?>> cls = jdkClass(receiverType, ctx);
        if (cls.isEmpty()) {
            return Optional.empty();
        }
        Set<Class<?>> returns = new HashSet<>();
        for (java.lang.reflect.Method m : cls.get().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == arity && !m.isBridge() && !m.isSynthetic()) {
                returns.add(m.getReturnType());
            }
        }
        if (returns.size() != 1) {
            return Optional.empty();
        }
        Class<?> r = returns.iterator().next();
        if (r == Object.class || r == void.class || r.isArray()) {
            return Optional.empty();
        }
        return Optional.of(r.getSimpleName());
    }

    private static String boxOf(String primitive) {
        return switch (primitive) {
            case "int" -> "Integer";
            case "char" -> "Character";
            default -> Character.toUpperCase(primitive.charAt(0)) + primitive.substring(1);
        };
    }

    private final Map<String, Optional<Class<?>>> jdkClassCache = new HashMap<>();

    /**
     * The JDK class a type name written in {@code ctx}'s file stands for, or empty if it is not a JDK class
     * (a repository class, a library class, a type variable...). Resolution follows the language: a qualified
     * name, the file's single-type imports, java.lang, then its on-demand imports. Only java.* and javax.* are
     * loaded, without initializing them.
     */
    private Optional<Class<?>> jdkClass(String name, ClassInfo ctx) {
        if (name.endsWith("[]") || classes.containsKey(name)) {
            return Optional.empty();
        }
        List<String> candidates = new ArrayList<>();
        if (name.contains(".")) {
            candidates.add(name);
        } else {
            if (ctx != null) {
                for (ImportDeclaration imp : ctx.cu.getImports()) {
                    if (!imp.isStatic() && !imp.isAsterisk() && imp.getName().getIdentifier().equals(name)) {
                        candidates.add(imp.getNameAsString());
                    }
                }
            }
            candidates.add("java.lang." + name);
            if (ctx != null) {
                for (ImportDeclaration imp : ctx.cu.getImports()) {
                    if (!imp.isStatic() && imp.isAsterisk()) {
                        candidates.add(imp.getNameAsString() + "." + name);
                    }
                }
            }
        }
        for (String candidate : candidates) {
            if (!(candidate.startsWith("java.") || candidate.startsWith("javax."))) {
                continue;
            }
            Optional<Class<?>> found = jdkClassCache.computeIfAbsent(candidate, c -> {
                try {
                    return Optional.of(Class.forName(c, false, ClassLoader.getPlatformClassLoader()));
                } catch (ClassNotFoundException | LinkageError e) {
                    return Optional.empty();
                }
            });
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /**
     * Whether a repository class can be passed where the JDK type {@code target} is expected: its supertypes are
     * followed through the repository and into the JDK. A supertype that is neither (a library class) leaves the
     * answer open.
     */
    private Compat repoClassVersusJdk(String repoClass, Class<?> target) {
        Deque<String> work = new ArrayDeque<>(List.of(repoClass));
        Set<String> seen = new HashSet<>();
        boolean open = false;
        while (!work.isEmpty()) {
            String current = work.poll();
            if (!seen.add(current)) {
                continue;
            }
            ClassInfo info = classes.get(current);
            if (info == null) {
                continue;
            }
            for (String sup : info.supertypes) {
                if (classes.containsKey(sup)) {
                    work.add(sup);
                    continue;
                }
                Optional<Class<?>> jdk = jdkClass(sup, info);
                if (jdk.isEmpty()) {
                    open = true; // a library or unresolvable supertype
                } else if (target.isAssignableFrom(jdk.get())) {
                    return Compat.COMPATIBLE;
                }
            }
        }
        // every class is an Object; interfaces are Objects too
        if (target == Object.class) {
            return Compat.COMPATIBLE;
        }
        return open ? Compat.UNKNOWN : Compat.INCOMPATIBLE;
    }

    private boolean isSubtypeOf(String sub, String sup, Set<String> seen) {
        if (sub.equals(sup)) {
            return true;
        }
        ClassInfo info = classes.get(sub);
        if (info == null || !seen.add(sub)) {
            return false;
        }
        for (String s : info.supertypes) {
            if (isSubtypeOf(s, sup, seen)) {
                return true;
            }
        }
        return false;
    }

    /** Static type of an argument expression when it is obvious from the source; empty otherwise. */
    private Optional<String> argType(Expression e, Node enclosing, ClassInfo owner) {
        if (e instanceof StringLiteralExpr) {
            return Optional.of("String");
        }
        if (e instanceof IntegerLiteralExpr) {
            return Optional.of("int");
        }
        if (e instanceof LongLiteralExpr) {
            return Optional.of("long");
        }
        if (e instanceof DoubleLiteralExpr d) {
            char last = d.getValue().charAt(d.getValue().length() - 1);
            return Optional.of(last == 'f' || last == 'F' ? "float" : "double");
        }
        if (e instanceof CharLiteralExpr) {
            return Optional.of("char");
        }
        if (e instanceof BooleanLiteralExpr) {
            return Optional.of("boolean");
        }
        if (e instanceof NullLiteralExpr) {
            return Optional.of("null");
        }
        if (e instanceof EnclosedExpr enclosed) {
            return argType(enclosed.getInner(), enclosing, owner);
        }
        if (e instanceof MethodCallExpr mc) { // methods every object has, whatever the receiver's type
            if (mc.getArguments().isEmpty() && mc.getNameAsString().equals("toString")) {
                return Optional.of("String");
            }
            if (mc.getArguments().isEmpty() && mc.getNameAsString().equals("hashCode")) {
                return Optional.of("int");
            }
            if (mc.getArguments().size() == 1 && mc.getNameAsString().equals("equals")) {
                return Optional.of("boolean");
            }
        }
        if (e instanceof UnaryExpr u
                && (u.getOperator() == UnaryExpr.Operator.MINUS || u.getOperator() == UnaryExpr.Operator.PLUS)) {
            return argType(u.getExpression(), enclosing, owner);
        }
        if (e instanceof ConditionalExpr c) { // cond ? a : b  (null on one side takes the other side's type)
            Optional<String> a = argType(c.getThenExpr(), enclosing, owner);
            Optional<String> b = argType(c.getElseExpr(), enclosing, owner);
            if (a.isPresent() && a.get().equals("null")) {
                return b;
            }
            if (b.isPresent() && b.get().equals("null")) {
                return a;
            }
            return a.isPresent() && a.equals(b) ? a : Optional.empty();
        }
        if (e instanceof BinaryExpr b) {
            boolean concat = b.getOperator() == BinaryExpr.Operator.PLUS
                    && (argType(b.getLeft(), enclosing, owner).filter("String"::equals).isPresent()
                    || argType(b.getRight(), enclosing, owner).filter("String"::equals).isPresent());
            return concat ? Optional.of("String") : Optional.empty();
        }
        Optional<String> obvious = typeOf(e, enclosing, owner);
        return obvious.isPresent() ? obvious : solverArgType(e);
    }

    /**
     * The type JavaSymbolSolver computes for an argument, in the form the overload comparison uses (primitives,
     * repository classes by key, other classes by simple name). Used only when the source alone does not reveal
     * the type, for example {@code String.valueOf(x)} or {@code map.get(key)}; empty if it cannot be computed.
     */
    private Optional<String> solverArgType(Expression e) {
        if (!useSymbolSolver) {
            return Optional.empty();
        }
        try {
            ResolvedType t = e.calculateResolvedType();
            if (t.isPrimitive()) {
                return Optional.of(t.describe());
            }
            if (t.isReferenceType()) {
                String qualified = t.asReferenceType().getQualifiedName();
                if (classes.containsKey(qualified)) {
                    return Optional.of(qualified);
                }
                return Optional.of(qualified.substring(qualified.lastIndexOf('.') + 1));
            }
        } catch (RuntimeException | StackOverflowError ex) {
            // not computable: leave the argument's type unknown
        }
        return Optional.empty();
    }

    // ---- hierarchy helpers -----------------------------------------------

    private List<MethodNode> findInHierarchy(String className, String name, int arity, Set<String> visited) {
        ClassInfo info = classes.get(className);
        if (info == null || !visited.add(className)) {
            return List.of();
        }
        List<MethodNode> own = methodsNamed(className, name, arity);
        if (!own.isEmpty()) {
            return own;
        }
        for (String sup : info.supertypes) {
            List<MethodNode> inherited = findInHierarchy(sup, name, arity, visited);
            if (!inherited.isEmpty()) {
                return inherited;
            }
        }
        return List.of();
    }

    /**
     * Every method a call {@code type.name(...)} could mean: those declared in the class and the inherited ones
     * (superclasses and interfaces) that the class does not override. Overloads declared in different classes
     * of one hierarchy compete with each other.
     */
    private List<MethodNode> overloadCandidates(String type, String name, int arity) {
        List<MethodNode> out = new ArrayList<>();
        Set<String> signatures = new HashSet<>();
        collectOverloads(type, name, arity, out, signatures, new HashSet<>());
        return out;
    }

    private void collectOverloads(String cls, String name, int arity, List<MethodNode> out, Set<String> signatures,
                                  Set<String> visited) {
        ClassInfo info = classes.get(cls);
        if (info == null || !visited.add(cls)) {
            return;
        }
        for (MethodNode m : methodsNamed(cls, name, arity)) {
            if (signatures.add(String.join(",", paramsOf(m.id())))) { // a subclass's version hides the inherited one
                out.add(m);
            }
        }
        for (String sup : info.supertypes) {
            collectOverloads(sup, name, arity, out, signatures, visited);
        }
    }

    private List<MethodNode> methodsNamed(String className, String name, int arity) {
        ClassInfo info = classes.get(className);
        if (info == null) {
            return List.of();
        }
        return info.methods.stream()
                .filter(m -> m.name().equals(name) && acceptsArity(m, arity))
                .toList();
    }

    /** A varargs method accepts any number of arguments from one fewer than its parameter count upwards. */
    private boolean acceptsArity(MethodNode m, int arity) {
        int params = paramCount(m.id());
        return params == arity || (varargsMethods.contains(m.id()) && arity >= params - 1);
    }

    private Set<String> allSubtypes(String type) {
        Set<String> result = new LinkedHashSet<>();
        List<String> queue = new ArrayList<>(directSubtypes.getOrDefault(type, Set.of()));
        while (!queue.isEmpty()) {
            String next = queue.remove(0);
            if (result.add(next)) {
                queue.addAll(directSubtypes.getOrDefault(next, Set.of()));
            }
        }
        return result;
    }

    // ---- small utilities --------------------------------------------------

    private void addEdge(MethodNode caller, MethodNode callee, Confidence confidence) {
        addEdge(caller, callee, confidence, EdgeKind.CALL);
    }

    /**
     * One edge per caller/callee pair. A real call replaces an implicit link between the same pair;
     * between equal kinds the more certain confidence wins.
     */
    private void addEdge(MethodNode caller, MethodNode callee, Confidence confidence, EdgeKind kind) {
        String key = caller.id() + "->" + callee.id();
        CallEdge existing = edges.get(key);
        boolean replace;
        if (existing == null) {
            replace = true;
        } else if (existing.kind() != kind) {
            replace = kind == EdgeKind.CALL;
        } else {
            replace = confidence.ordinal() < existing.confidence().ordinal();
        }
        if (replace) {
            edges.put(key, new CallEdge(caller.id(), callee.id(), confidence, kind));
        }
    }

    /**
     * Fallback when the solver's declaration does not sit at exactly the position recorded for the method (a
     * different parse of the same file can disagree about the column): the one method of that file and line that
     * has the declaration's name.
     */
    private MethodNode uniqueByFileAndLine(Path file, int line, Node declaration) {
        String fileName = file.getFileName() == null ? "" : file.getFileName().toString();
        String name = declaration instanceof com.github.javaparser.ast.body.ConstructorDeclaration
                ? MethodIds.CONSTRUCTOR_NAME
                : declaration instanceof com.github.javaparser.ast.body.MethodDeclaration md ? md.getNameAsString() : null;
        if (name == null) {
            return null;
        }
        List<MethodNode> same = byFileAndLine.getOrDefault((fileName + ":" + line).toLowerCase(java.util.Locale.ROOT), List.of()).stream()
                .filter(m -> m.name().equals(name)).toList();
        return same.size() == 1 ? same.get(0) : null;
    }

    static String locationKey(Path absoluteFile, int line, int column) {
        // lower case: JavaParser's type solver can report a file name in another case than it has on disk
        // (Windows: ...\option.java for Option.java), and such a path must still find the method
        return (absoluteFile + ":" + line + ":" + column).toLowerCase(java.util.Locale.ROOT);
    }

    /** The folder the package structure starts from, so the type solver can find other classes. */
    private static Path sourceRootOf(Path file, CompilationUnit cu) {
        Path dir = file.getParent();
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        if (pkg.isEmpty()) {
            return dir;
        }
        String[] parts = pkg.split("\\.");
        Path candidate = dir;
        for (int i = parts.length - 1; i >= 0; i--) {
            if (candidate == null || candidate.getFileName() == null || !candidate.getFileName().toString().equals(parts[i])) {
                return dir; // folders do not match the package: treat this folder as the root
            }
            candidate = candidate.getParent();
        }
        return candidate == null ? dir : candidate;
    }

    private static Set<String> typeParameterNames(Node node) {
        Set<String> names = new HashSet<>();
        if (node instanceof NodeWithTypeParameters<?> generic) {
            generic.getTypeParameters().forEach(tp -> names.add(tp.getNameAsString()));
        }
        return names;
    }

    /** Counts parameters in an id like {@code Class.method(String,int)}. */
    private static int paramCount(String id) {
        return paramTypes(id).size();
    }

    /** Parameter types from an id like {@code Class.method(List<String>,int)}: generics removed. */
    private static List<String> paramTypes(String id) {
        String params = id.substring(id.indexOf('(') + 1, id.lastIndexOf(')'));
        List<String> out = new ArrayList<>();
        if (params.isEmpty()) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (char ch : params.toCharArray()) {
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else if (depth == 0) {
                cur.append(ch);
            }
        }
        out.add(cur.toString().trim());
        return out;
    }

    /** Parameter types of a tracked method as the heuristic compares them. */
    private List<String> paramsOf(String id) {
        List<String> params = heuristicParams.get(id);
        return params != null ? params : paramTypes(id);
    }
}
