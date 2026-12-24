package com.repoimpact.tia;

import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.MethodNode;
import com.repoimpact.tia.TestClassInfo.DeclaredMethod;
import com.repoimpact.tia.TestMappings.Boundary;
import com.repoimpact.tia.TestMappings.TestMapping;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Module 2: ties each test to the production methods it calls.
 *
 * <p>The test side and the production side stay separate. Starting from the test method, and from the
 * code that runs around it (setup and teardown methods, field initializers, the constructor), the
 * mapper follows calls between test-code methods until a call leaves the test code. That call is a
 * boundary; everything beyond it is the production graph's business. Each edge keeps the confidence
 * the analyzer gave it, and the search runs three times (CONFIRMED edges only, then INFERRED too,
 * then everything) so each boundary gets the strongest evidence that exists, never an inflated one.
 *
 * <p>A test inherited from an abstract base class is followed as the concrete class runs it: a call
 * the base class makes to a method that the concrete class overrides goes to the override, and
 * overrides in sibling subclasses are ignored.
 */
public final class TestMapper {

    private TestMapper() {
    }

    public static TestMappings map(DependencyGraph graph, TestDiscovery.Result discovery) {
        Map<String, TestMapping> byTest = new LinkedHashMap<>();
        for (DiscoveredTest test : discovery.tests()) {
            byTest.put(test.testId(), mapTest(graph, discovery, test));
        }
        return new TestMappings(byTest);
    }

    private static TestMapping mapTest(DependencyGraph graph, TestDiscovery.Result d, DiscoveredTest test) {
        TestClassInfo cls = d.classes().get(test.className());
        List<TestClassInfo> chain = cls == null ? List.of() : TestDiscovery.chain(cls, d.classes());
        Set<String> allowed = new HashSet<>();
        Map<String, String> closestByKey = new HashMap<>();
        Map<String, Integer> chainIndex = new HashMap<>();
        for (int i = 0; i < chain.size(); i++) {
            allowed.add(chain.get(i).qualifiedName());
            chainIndex.put(chain.get(i).qualifiedName(), i);
            for (DeclaredMethod m : chain.get(i).methods()) {
                closestByKey.putIfAbsent(m.key(), m.nodeId());
            }
        }
        List<String> fixtures = cls == null ? List.of() : fixtureNodes(cls, d.classes(), allowed);

        Map<String, String> entryStrategy = new LinkedHashMap<>(); // entry node -> TEST or FIXTURE
        entryStrategy.put(test.nodeId(), "TEST");
        for (String f : fixtures) {
            entryStrategy.putIfAbsent(f, "FIXTURE");
        }

        Map<String, Boundary> boundaries = new LinkedHashMap<>();
        Map<String, Integer> sideRank = new LinkedHashMap<>();
        Map<String, List<String>> sidePath = new LinkedHashMap<>();

        for (int rank = 0; rank <= 2; rank++) {
            Map<String, List<String>> pathTo = new LinkedHashMap<>();
            Deque<String> queue = new ArrayDeque<>();
            for (String entry : entryStrategy.keySet()) {
                if (graph.contains(entry)) {
                    pathTo.put(entry, List.of(entry));
                    queue.add(entry);
                }
            }
            while (!queue.isEmpty()) {
                String u = queue.poll();
                List<String> path = pathTo.get(u);
                for (CallEdge edge : graph.outgoing(u)) {
                    if (edge.confidence().ordinal() > rank) {
                        continue;
                    }
                    String v = edge.calleeId();
                    if (isTestSide(graph, d, v)) {
                        String target = substitute(graph, v, closestByKey, chainIndex);
                        if (!acceptable(graph, d, target, allowed)) {
                            continue;
                        }
                        if (pathTo.containsKey(target) || !graph.contains(target)) {
                            continue;
                        }
                        List<String> next = new ArrayList<>(path);
                        next.add(target);
                        pathTo.put(target, next);
                        queue.add(target);
                    } else if (!boundaries.containsKey(v)) {
                        boundaries.put(v, new Boundary(v, rank, strategy(path, entryStrategy), path));
                    }
                }
            }
            for (Map.Entry<String, List<String>> e : pathTo.entrySet()) {
                if (!sideRank.containsKey(e.getKey())) {
                    sideRank.put(e.getKey(), rank);
                    sidePath.put(e.getKey(), e.getValue());
                }
            }
        }

        addReflection(graph, d, sideRank, sidePath, boundaries);
        return new TestMapping(test, new ArrayList<>(boundaries.values()), sideRank, sidePath);
    }

    private static MappingStrategy strategy(List<String> path, Map<String, String> entryStrategy) {
        if ("FIXTURE".equals(entryStrategy.get(path.get(0)))) {
            return MappingStrategy.LIFECYCLE;
        }
        return path.size() == 1 ? MappingStrategy.DIRECT_CALL : MappingStrategy.HELPER_CALL;
    }

    private static boolean isTestSide(DependencyGraph graph, TestDiscovery.Result d, String id) {
        return graph.node(id).map(MethodNode::file).filter(d.testFiles()::contains).isPresent();
    }

    /** A call to a method of an ancestor that the concrete class overrides runs the override. */
    private static String substitute(DependencyGraph graph, String id, Map<String, String> closestByKey, Map<String, Integer> chainIndex) {
        MethodNode n = graph.node(id).orElse(null);
        if (n == null || !chainIndex.containsKey(n.className())) {
            return id;
        }
        String key = id.substring(id.indexOf('#') + 1);
        String closest = closestByKey.get(key);
        if (closest == null) {
            return id;
        }
        MethodNode c = graph.node(closest).orElse(null);
        return c != null && chainIndex.getOrDefault(c.className(), Integer.MAX_VALUE) < chainIndex.get(n.className()) ? closest : id;
    }

    /** Rejects calls into a sibling subclass's overrides (dispatch edges that this concrete class never reaches). */
    private static boolean acceptable(DependencyGraph graph, TestDiscovery.Result d, String id, Set<String> allowed) {
        MethodNode n = graph.node(id).orElse(null);
        if (n == null) {
            return false;
        }
        TestClassInfo k = d.classes().get(n.className());
        if (k == null || allowed.contains(k.qualifiedName())) {
            return true;
        }
        for (TestClassInfo ancestor : TestDiscovery.chain(k, d.classes())) {
            if (!ancestor.qualifiedName().equals(k.qualifiedName()) && allowed.contains(ancestor.qualifiedName())) {
                return false; // k derives from a class in this test's own chain: a sibling or subclass override
            }
        }
        return true;
    }

    /** Code that runs around every test of the class: instance construction, setup, teardown, static setup. */
    private static List<String> fixtureNodes(TestClassInfo cls, Map<String, TestClassInfo> classes, Set<String> allowed) {
        Set<String> out = new LinkedHashSet<>();
        List<List<TestClassInfo>> families = new ArrayList<>();
        families.add(TestDiscovery.chain(cls, classes));
        for (String outer = cls.enclosing(); cls.nested() && outer != null && classes.containsKey(outer); outer = classes.get(outer).enclosing()) {
            families.add(TestDiscovery.chain(classes.get(outer), classes));
            if (!classes.get(outer).nested()) {
                break;
            }
        }
        for (List<TestClassInfo> family : families) {
            if (family.get(0).constructorId() != null) {
                out.add(family.get(0).constructorId());
            }
            Set<String> seenKeys = new HashSet<>();
            for (TestClassInfo k : family) {
                out.addAll(k.initializerIds());
                for (DeclaredMethod m : k.methods()) {
                    if (!seenKeys.add(m.key())) {
                        continue; // overridden by a closer class
                    }
                    boolean lifecycle = family.stream().flatMap(x -> x.methods().stream())
                            .anyMatch(x -> x.key().equals(m.key()) && x.lifecycle() != null);
                    if (lifecycle) {
                        out.add(m.nodeId());
                    }
                }
            }
        }
        allowed.addAll(families.stream().flatMap(List::stream).map(TestClassInfo::qualifiedName).toList());
        return new ArrayList<>(out);
    }

    private static void addReflection(DependencyGraph graph, TestDiscovery.Result d, Map<String, Integer> sideRank,
                                      Map<String, List<String>> sidePath, Map<String, Boundary> boundaries) {
        for (String node : sideRank.keySet()) {
            for (ReflectiveRef ref : d.reflection().getOrDefault(node, List.of())) {
                for (MethodNode p : graph.nodes()) {
                    if (!p.name().equals(ref.methodName()) || isTestSide(graph, d, p.id()) || boundaries.containsKey(p.id())) {
                        continue;
                    }
                    if (ref.className() != null && !sameClass(p, ref.className())) {
                        continue;
                    }
                    if (ref.className() == null) {
                        continue; // a method name alone is too weak to attach to anything
                    }
                    boundaries.put(p.id(), new Boundary(p.id(), 2, MappingStrategy.REFLECTION, sidePath.get(node)));
                }
            }
        }
    }

    private static boolean sameClass(MethodNode p, String written) {
        String simple = written.substring(written.lastIndexOf('.') + 1);
        String mine = p.className().substring(p.className().lastIndexOf('.') + 1);
        return mine.equals(simple) && (!written.contains(".") || p.className().endsWith(written) || p.className().equals(written));
    }
}
