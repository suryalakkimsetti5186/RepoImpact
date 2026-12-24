package com.repoimpact.tia;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.repoimpact.analysis.ClassNames;
import com.repoimpact.analysis.Parsers;
import com.repoimpact.analysis.SourceMethods;
import com.repoimpact.analysis.SourceMethods.ParsedMethod;
import com.repoimpact.model.AnalysisContextType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Module 1: finds the executable test methods of a source tree.
 *
 * <p>A class is a test class only if it (or a superclass) has a method carrying a real JUnit
 * annotation, found by resolving the annotation through the file's imports. The file or class name
 * alone proves nothing: a {@code FooTest} helper without {@code @Test} methods is not a test class.
 * Supports JUnit 5 ({@code @Test}, {@code @ParameterizedTest}, {@code @RepeatedTest},
 * {@code @TestFactory}, {@code @TestTemplate}, {@code @Nested}, lifecycle methods) and JUnit 4
 * ({@code @Test}, {@code @Before}/{@code @After}, {@code @BeforeClass}/{@code @AfterClass},
 * {@code @RunWith(Parameterized.class)}). TestNG is recognised and skipped with a warning.
 */
public final class TestDiscovery {

    private static final Pattern TEST_ROOT = Pattern.compile("(^|/)src/(test|it|integrationTest|testFixtures)/");
    private static final Pattern TEST_FILE_NAME = Pattern.compile(".*(Test|Tests|IT|ITCase|TestCase)\\.java");
    private static final Pattern ANNOTATION_TEXT = Pattern.compile("@(Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\\b");

    private static final Set<String> J5_API = Set.of("Test", "RepeatedTest", "TestFactory", "TestTemplate",
            "BeforeEach", "AfterEach", "BeforeAll", "AfterAll", "Nested", "Disabled");
    private static final Set<String> J4 = Set.of("Test", "Before", "After", "BeforeClass", "AfterClass", "Ignore");

    private TestDiscovery() {
    }

    /**
     * @param tests      every test as it runs (inherited tests once per concrete class)
     * @param classes    every parsed class by qualified name
     * @param testFiles  files that hold test code: test source roots plus any file declaring tests
     * @param reflection methods looked up by name through reflection, per graph node id
     * @param warnings   problems that limited discovery
     */
    public record Result(
            List<DiscoveredTest> tests,
            Map<String, TestClassInfo> classes,
            Set<String> testFiles,
            Map<String, List<ReflectiveRef>> reflection,
            List<String> warnings) {
    }

    /** True for paths under {@code src/test}, {@code src/it}, {@code src/integrationTest} or {@code src/testFixtures}. */
    public static boolean isTestPath(String relativePath) {
        return TEST_ROOT.matcher(relativePath.replace('\\', '/')).find();
    }

    public static Result discover(Path root) throws IOException {
        List<String> warnings = new ArrayList<>();
        JavaParser parser = new JavaParser(Parsers.configuration());

        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }

        Map<String, TestClassInfo> classes = new LinkedHashMap<>();
        Map<String, Raw> raws = new LinkedHashMap<>();
        Set<String> testFiles = new LinkedHashSet<>();
        Map<String, List<ReflectiveRef>> reflection = new HashMap<>();
        int unsupported = 0;

        for (Path file : files) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            boolean inTestRoot = isTestPath(rel);
            String text;
            try {
                text = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                warnings.add("Could not read " + rel + ": " + e.getMessage());
                continue;
            }
            if (inTestRoot) {
                testFiles.add(rel);
            }
            // Only parse what could hold tests: test roots, annotated files, conventionally named files.
            if (!inTestRoot && !ANNOTATION_TEXT.matcher(text).find() && !TEST_FILE_NAME.matcher(rel).matches()) {
                continue;
            }
            ParseResult<CompilationUnit> parsed = parser.parse(text);
            if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                warnings.add("Could not parse " + rel + ": " + Parsers.firstProblem(parsed));
                continue;
            }
            CompilationUnit cu = parsed.getResult().get();
            Imports imports = new Imports(cu);
            Map<Node, ParsedMethodsOfClass> perClass = new IdentityHashMap<>();
            for (ParsedMethod pm : SourceMethods.extract(cu, rel)) {
                perClass.computeIfAbsent(pm.owner(), k -> new ParsedMethodsOfClass()).all.add(pm);
                collectReflection(pm, reflection);
            }
            for (Node owner : ClassNames.owners(cu)) {
                if (!(owner instanceof ClassOrInterfaceDeclaration decl) || decl.isInterface()
                        || ClassNames.isLocalDeclaration(owner) || ClassNames.isAnonymous(owner)) {
                    continue;
                }
                String qname = ClassNames.qualifiedName(owner);
                if (classes.containsKey(qname)) {
                    continue;
                }
                ClassScan scan = scanClass(decl, qname, rel, perClass.getOrDefault(owner, new ParsedMethodsOfClass()), imports);
                unsupported += scan.unsupported;
                classes.put(qname, scan.info);
                raws.put(qname, new Raw(decl, imports, scan));
            }
        }
        if (unsupported > 0) {
            warnings.add(unsupported + " method(s) use TestNG annotations; TestNG is not supported and they were skipped");
        }

        // Resolve superclasses now that every class is known.
        Map<String, TestClassInfo> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, TestClassInfo> e : classes.entrySet()) {
            Raw raw = raws.get(e.getKey());
            String sup = resolveSuper(raw.decl, raw.imports, e.getValue(), classes);
            TestClassInfo i = e.getValue();
            resolved.put(e.getKey(), new TestClassInfo(i.qualifiedName(), i.file(), i.packageName(), i.enclosing(),
                    i.isAbstract(), i.nested(), sup, i.methods(), i.initializerIds(), i.constructorId()));
        }

        List<DiscoveredTest> tests = effectiveTests(resolved, raws);
        for (TestClassInfo c : resolved.values()) {
            if (c.methods().stream().anyMatch(m -> m.test() != null || m.lifecycle() != null)) {
                testFiles.add(c.file());
            }
        }
        return new Result(tests, resolved, testFiles, reflection, warnings);
    }

    // ------------------------------------------------------------------ per class

    private static final class ParsedMethodsOfClass {
        final List<ParsedMethod> all = new ArrayList<>();
    }

    private record Raw(ClassOrInterfaceDeclaration decl, Imports imports, ClassScan scan) {
    }

    private static final class ClassScan {
        TestClassInfo info;
        int unsupported;
        boolean disabledClass;
        boolean parameterizedRunner;
    }

    private static ClassScan scanClass(ClassOrInterfaceDeclaration decl, String qname, String file,
                                       ParsedMethodsOfClass parsed, Imports imports) {
        ClassScan scan = new ClassScan();
        boolean nested = false;
        boolean disabledClass = false;
        boolean parameterized = false;
        for (AnnotationExpr a : decl.getAnnotations()) {
            Ann ann = imports.resolve(a);
            if (ann != null && ann.framework == TestFramework.JUNIT5 && ann.name.equals("Nested")) {
                nested = true;
            }
            if (ann != null && ann.name.equals("Disabled") || ann != null && ann.name.equals("Ignore")) {
                disabledClass = true;
            }
            if (a.getNameAsString().equals("RunWith") && a.toString().contains("Parameterized")) {
                parameterized = true;
            }
        }
        scan.disabledClass = disabledClass;
        scan.parameterizedRunner = parameterized;

        List<TestClassInfo.DeclaredMethod> methods = new ArrayList<>();
        List<String> initializers = new ArrayList<>();
        List<String> constructors = new ArrayList<>();
        int noArgConstructor = 0;
        String noArgId = null;
        for (ParsedMethod pm : parsed.all) {
            AnalysisContextType ctx = pm.node().context();
            if (ctx.isInitializer()) {
                initializers.add(pm.node().id());
                continue;
            }
            if (ctx == AnalysisContextType.CONSTRUCTOR) {
                constructors.add(pm.node().id());
                if (pm.node().id().endsWith("()")) {
                    noArgConstructor++;
                    noArgId = pm.node().id();
                }
                continue;
            }
            if (!(pm.declaration() instanceof MethodDeclaration md)) {
                continue;
            }
            String id = pm.node().id();
            String key = id.substring(id.indexOf('#') + 1);
            LifecycleKind lifecycle = null;
            TestClassInfo.TestInfo test = null;
            boolean disabled = disabledClass;
            List<String> testAnnotations = new ArrayList<>();
            TestFramework framework = null;
            TestKind kind = TestKind.STANDARD;
            for (AnnotationExpr a : md.getAnnotations()) {
                Ann ann = imports.resolve(a);
                if (ann == null) {
                    continue;
                }
                if (ann.testng) {
                    scan.unsupported++;
                    continue;
                }
                switch (ann.name) {
                    case "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate" -> {
                        framework = ann.framework;
                        testAnnotations.add(ann.name);
                        kind = switch (ann.name) {
                            case "ParameterizedTest" -> TestKind.PARAMETERIZED;
                            case "RepeatedTest" -> TestKind.REPEATED;
                            case "TestFactory", "TestTemplate" -> TestKind.DYNAMIC;
                            default -> kind;
                        };
                    }
                    case "BeforeEach", "Before" -> lifecycle = LifecycleKind.BEFORE_EACH;
                    case "AfterEach", "After" -> lifecycle = LifecycleKind.AFTER_EACH;
                    case "BeforeAll", "BeforeClass" -> lifecycle = LifecycleKind.BEFORE_ALL;
                    case "AfterAll", "AfterClass" -> lifecycle = LifecycleKind.AFTER_ALL;
                    case "Disabled", "Ignore" -> disabled = true;
                    default -> {
                    }
                }
                if (lifecycle != null) {
                    testAnnotations.add(ann.name);
                }
            }
            if (framework != null && (md.hasModifier(Modifier.Keyword.PRIVATE) || md.hasModifier(Modifier.Keyword.STATIC))) {
                framework = null; // JUnit does not run private or static test methods
            }
            if (framework != null) {
                if (parameterized && framework == TestFramework.JUNIT4) {
                    kind = TestKind.PARAMETERIZED;
                }
                test = new TestClassInfo.TestInfo(framework, kind, List.copyOf(testAnnotations), disabled);
            }
            methods.add(new TestClassInfo.DeclaredMethod(id, key, md.getNameAsString(), lifecycle, test));
        }

        String ctor = noArgConstructor == 1 ? noArgId : constructors.size() == 1 ? constructors.get(0) : null;
        Node enclosingNode = ClassNames.container(decl);
        String enclosing = enclosingNode instanceof ClassOrInterfaceDeclaration ? ClassNames.qualifiedName(enclosingNode) : null;
        scan.info = new TestClassInfo(qname, file, ClassNames.packageOf(decl), enclosing,
                decl.isAbstract(), nested, null, methods, initializers, ctor);
        return scan;
    }

    private static void collectReflection(ParsedMethod pm, Map<String, List<ReflectiveRef>> out) {
        List<ReflectiveRef> found = new ArrayList<>();
        for (MethodCallExpr call : pm.declaration().findAll(MethodCallExpr.class)) {
            String name = call.getNameAsString();
            if ((name.equals("getMethod") || name.equals("getDeclaredMethod")) && !call.getArguments().isEmpty()
                    && call.getArgument(0) instanceof StringLiteralExpr s) {
                String cls = call.getScope().filter(ClassExpr.class::isInstance).map(ClassExpr.class::cast)
                        .map(c -> c.getType().asString()).orElse(null);
                found.add(new ReflectiveRef(cls, s.asString()));
            }
        }
        if (!found.isEmpty()) {
            out.computeIfAbsent(pm.node().id(), k -> new ArrayList<>()).addAll(found);
        }
    }

    // ------------------------------------------------------------------ hierarchy

    private static String resolveSuper(ClassOrInterfaceDeclaration decl, Imports imports, TestClassInfo info,
                                       Map<String, TestClassInfo> all) {
        if (decl.getExtendedTypes().isEmpty()) {
            return null;
        }
        String written = decl.getExtendedTypes().get(0).getNameWithScope();
        List<String> candidates = new ArrayList<>();
        if (written.contains(".")) {
            candidates.add(written);
        }
        // sibling or inherited member class of an enclosing class
        for (String outer = info.enclosing(); outer != null; outer = all.containsKey(outer) ? all.get(outer).enclosing() : null) {
            candidates.add(outer + "." + written);
        }
        if (!info.packageName().isEmpty()) {
            candidates.add(info.packageName() + "." + written);
        } else {
            candidates.add(written);
        }
        for (String imp : imports.explicit) {
            if (imp.endsWith("." + written)) {
                candidates.add(imp);
            }
        }
        for (String pkg : imports.wildcard) {
            candidates.add(pkg + "." + written);
        }
        for (String c : candidates) {
            if (all.containsKey(c) && !c.equals(info.qualifiedName())) {
                return c;
            }
        }
        // a unique simple name anywhere in the tree
        String simple = written.substring(written.lastIndexOf('.') + 1);
        String only = null;
        for (String q : all.keySet()) {
            if (q.equals(simple) || q.endsWith("." + simple)) {
                if (only != null) {
                    return null;
                }
                only = q;
            }
        }
        return only != null && !only.equals(info.qualifiedName()) ? only : null;
    }

    private static List<DiscoveredTest> effectiveTests(Map<String, TestClassInfo> classes, Map<String, Raw> raws) {
        List<DiscoveredTest> tests = new ArrayList<>();
        for (TestClassInfo c : classes.values()) {
            if (c.isAbstract()) {
                continue; // run through its concrete subclasses
            }
            List<TestClassInfo> chain = chain(c, classes);
            Map<String, TestClassInfo.DeclaredMethod> closest = new LinkedHashMap<>();
            Map<String, TestClassInfo> declaredIn = new HashMap<>();
            for (TestClassInfo k : chain) {
                for (TestClassInfo.DeclaredMethod m : k.methods()) {
                    if (closest.putIfAbsent(m.key(), m) == null) {
                        declaredIn.put(m.key(), k);
                    }
                }
            }
            boolean disabledByEnclosing = false;
            for (String outer = c.enclosing(); outer != null && classes.containsKey(outer); outer = classes.get(outer).enclosing()) {
                Raw r = raws.get(outer);
                if (r != null && r.scan.disabledClass) {
                    disabledByEnclosing = true;
                }
            }
            for (TestClassInfo.DeclaredMethod m : closest.values()) {
                if (m.test() == null) {
                    continue;
                }
                TestClassInfo owner = declaredIn.get(m.key());
                boolean inherited = !owner.qualifiedName().equals(c.qualifiedName());
                TestClassInfo.TestInfo t = m.test();
                boolean parameterized = false;
                for (TestClassInfo k : chain) {
                    Raw r = raws.get(k.qualifiedName());
                    parameterized |= r != null && r.scan.parameterizedRunner;
                }
                TestKind kind = t.framework() == TestFramework.JUNIT4 && parameterized ? TestKind.PARAMETERIZED : t.kind();
                boolean disabled = t.disabled() || disabledByEnclosing
                        || chain.stream().anyMatch(k -> raws.get(k.qualifiedName()) != null && raws.get(k.qualifiedName()).scan.disabledClass);
                tests.add(new DiscoveredTest(c.qualifiedName() + "#" + m.key(), c.qualifiedName(), owner.qualifiedName(),
                        inherited ? owner.qualifiedName() : null, m.name(), m.nodeId(), owner.file(), c.packageName(),
                        t.framework(), kind, t.annotations(), disabled));
            }
        }
        return tests;
    }

    /** The class and its superclasses, nearest first (cycle-safe). */
    public static List<TestClassInfo> chain(TestClassInfo c, Map<String, TestClassInfo> classes) {
        List<TestClassInfo> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (TestClassInfo k = c; k != null && seen.add(k.qualifiedName()); k = k.superQualified() == null ? null : classes.get(k.superQualified())) {
            chain.add(k);
        }
        return chain;
    }

    // ------------------------------------------------------------------ annotations

    private record Ann(String name, TestFramework framework, boolean testng) {
    }

    private static final class Imports {
        final List<String> explicit = new ArrayList<>();
        final List<String> wildcard = new ArrayList<>();

        Imports(CompilationUnit cu) {
            for (ImportDeclaration i : cu.getImports()) {
                if (i.isStatic()) {
                    continue;
                }
                (i.isAsterisk() ? wildcard : explicit).add(i.getNameAsString());
            }
        }

        Ann resolve(AnnotationExpr a) {
            String written = a.getNameAsString();
            int dot = written.lastIndexOf('.');
            if (dot >= 0) {
                return classify(written.substring(0, dot), written.substring(dot + 1));
            }
            for (String imp : explicit) {
                if (imp.endsWith("." + written)) {
                    Ann c = classify(imp.substring(0, imp.length() - written.length() - 1), written);
                    if (c != null) {
                        return c;
                    }
                }
            }
            for (String pkg : wildcard) {
                Ann c = classify(pkg, written);
                if (c != null) {
                    return c;
                }
            }
            return null;
        }

        private static Ann classify(String pkg, String simple) {
            if (pkg.equals("org.junit.jupiter.api") && J5_API.contains(simple)) {
                return new Ann(simple, TestFramework.JUNIT5, false);
            }
            if (pkg.equals("org.junit.jupiter.params") && simple.equals("ParameterizedTest")) {
                return new Ann(simple, TestFramework.JUNIT5, false);
            }
            if (pkg.equals("org.junit") && J4.contains(simple)) {
                return new Ann(simple, TestFramework.JUNIT4, false);
            }
            if (pkg.equals("org.testng.annotations")) {
                return new Ann(simple, null, true);
            }
            return null;
        }
    }
}
