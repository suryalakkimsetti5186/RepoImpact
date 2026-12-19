package com.repoimpact.analysis;

import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.EdgeKind;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task 2: anonymous classes, field initializers and initializer blocks are tracked. */
class ContextTrackingTest {

    private static final Path SOURCES = Path.of("src/test/resources/contexts");

    private static AnalysisResult analyze(boolean solver) throws Exception {
        return new JavaRepoAnalyzer(solver).analyze(SOURCES);
    }

    private static MethodNode node(AnalysisResult r, String id) {
        return r.methods().stream().filter(m -> m.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no node " + id));
    }

    private static Set<String> callTargets(AnalysisResult r, String caller) {
        return r.edgesFrom(caller).stream().filter(e -> e.kind() == EdgeKind.CALL)
                .map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    @Test
    void anAnonymousClassMethodIsTrackedAndItsCallIsAttributedToIt() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = analyze(solver);
            MethodNode run = node(r, "AnonymousExample$<field:task>$Runnable#run()");
            assertEquals(AnalysisContextType.ANONYMOUS_METHOD, run.context());
            assertEquals("AnonymousExample$<field:task>$Runnable", run.className());
            assertTrue(r.hasEdge(run.id(), "AnonymousExample#helper()", Confidence.CONFIRMED), "solver=" + solver);
        }
    }

    @Test
    void theEnclosingCodeIsNotCreditedWithTheAnonymousClassCalls() throws Exception {
        AnalysisResult r = analyze(true);
        // the field initializer only creates the object; helper() is called by run()
        assertFalse(callTargets(r, "AnonymousExample#<field:task>()").contains("AnonymousExample#helper()"));
        assertEquals(Set.of("AnonymousExample#helper()"), callTargets(r, "AnonymousExample$<field:task>$Runnable#run()"));
    }

    @Test
    void theCodeThatCreatesAnAnonymousObjectIsLinkedToItsMethods() throws Exception {
        AnalysisResult r = analyze(true);
        CallEdge link = r.edgesFrom("AnonymousExample#<field:task>()").stream()
                .filter(e -> e.calleeId().equals("AnonymousExample$<field:task>$Runnable#run()")).findFirst().orElseThrow();
        assertEquals(EdgeKind.CREATION, link.kind());
        assertEquals(Confidence.INFERRED, link.confidence());
    }

    @Test
    void callsAndCreationsInFieldInitializersAreTracked() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = analyze(solver);
            MethodNode result = node(r, "FieldExample#<field:result>()");
            assertEquals(AnalysisContextType.FIELD_INITIALIZER, result.context());
            assertTrue(r.hasEdge(result.id(), "Service#load()", Confidence.CONFIRMED), "solver=" + solver);
            // "Service service = new Service()" creates a class with no declared constructor: no call edge,
            // and a field initializer without calls would not need a node, but this one has a creation.
            assertEquals(AnalysisContextType.FIELD_INITIALIZER, node(r, "FieldExample#<field:service>()").context());
        }
    }

    @Test
    void aFieldInitializerCallIsNotAttributedToAnUnrelatedMethod() throws Exception {
        AnalysisResult r = analyze(true);
        assertEquals(Set.of("Service#load()"), callTargets(r, "FieldExample#execute()"));
        assertEquals(1, r.edgesFrom("FieldExample#execute()").size());
    }

    @Test
    void staticAndInstanceInitializerBlocksAreTracked() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = analyze(solver);
            MethodNode statics = node(r, "InitExample#<static-init:1>()");
            MethodNode instance = node(r, "InitExample#<instance-init:1>()");
            assertEquals(AnalysisContextType.STATIC_INITIALIZER, statics.context());
            assertEquals(AnalysisContextType.INSTANCE_INITIALIZER, instance.context());
            assertTrue(r.hasEdge(statics.id(), "InitExample#initializeStatic()", Confidence.CONFIRMED), "solver=" + solver);
            assertTrue(r.hasEdge(instance.id(), "InitExample#initializeInstance()", Confidence.CONFIRMED), "solver=" + solver);
        }
    }

    @Test
    void constructorsRunInstanceInitializersUnlessTheyDelegateWithThis() throws Exception {
        AnalysisResult r = analyze(true);
        assertTrue(r.hasEdge("InitExample#<init>()", "InitExample#<instance-init:1>()", Confidence.CONFIRMED));
        assertFalse(r.edgesFrom("InitExample#<init>(int)").stream()
                .anyMatch(e -> e.calleeId().equals("InitExample#<instance-init:1>()")));
        assertTrue(r.hasEdge("InitExample#<init>(int)", "InitExample#<init>()", Confidence.CONFIRMED));
    }

    @Test
    void constructorsAndStaticMethodsTriggerStaticInitializers() throws Exception {
        AnalysisResult r = analyze(true);
        assertTrue(r.hasEdge("InitExample#<init>()", "InitExample#<static-init:1>()", Confidence.CONFIRMED));
        assertTrue(r.hasEdge("InitExample#initializeStatic()", "InitExample#<static-init:1>()", Confidence.CONFIRMED));
        r.edgesFrom("InitExample#<init>()").stream()
                .filter(e -> e.calleeId().contains("init:"))
                .forEach(e -> assertEquals(EdgeKind.INITIALIZATION, e.kind()));
    }

    @Test
    void nestedAnonymousClassesGetUniqueIdentitiesAndKeepTheirOwnCalls() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = analyze(solver);
            Set<String> ids = r.methods().stream().map(MethodNode::id).collect(Collectors.toSet());
            assertTrue(ids.containsAll(Set.of("NestedAnonymous$<field:outer>$Runnable#run()", "NestedAnonymous$<field:outer>$Runnable$run$Runnable#run()", "NestedAnonymous$<field:second>$Runnable#run()")),
                    "ids: " + ids);
            assertEquals(Set.of("NestedAnonymous#deep()"), callTargets(r, "NestedAnonymous$<field:outer>$Runnable$run$Runnable#run()"), "solver=" + solver);
            assertEquals(Set.of("NestedAnonymous#shallow()"), callTargets(r, "NestedAnonymous$<field:outer>$Runnable#run()"), "solver=" + solver);
            assertEquals(Set.of("NestedAnonymous#shallow()"), callTargets(r, "NestedAnonymous$<field:second>$Runnable#run()"), "solver=" + solver);
        }
    }

    @Test
    void multipleFieldInitializersEachGetTheirOwnContext() throws Exception {
        AnalysisResult r = analyze(true);
        assertTrue(r.hasEdge("MultiField#<field:b>()", "Service#load()", Confidence.CONFIRMED));
        assertTrue(r.hasEdge("MultiField#<field:SHARED>()", "Factory#build()", Confidence.CONFIRMED));
        assertTrue(r.hasEdge("MultiField#<field:lazy>()", "Service#load()", Confidence.CONFIRMED)); // call inside a lambda
        List<String> ids = r.methods().stream().map(MethodNode::id).toList();
        assertFalse(ids.contains("MultiField#<field:plain>()"), "a field without calls needs no node");
        assertEquals(AnalysisContextType.FIELD_INITIALIZER, node(r, "MultiField#<field:SHARED>()").context());
    }

    @Test
    void creatingAClassWithoutConstructorsRunsItsInitializers() throws Exception {
        AnalysisResult r = analyze(true);
        for (String init : List.of("MultiField#<field:a>()", "MultiField#<field:b>()", "MultiField#<field:lazy>()",
                "MultiField#<field:SHARED>()")) {
            assertTrue(r.hasEdge("Maker#make()", init, Confidence.CONFIRMED), init);
        }
    }

    @Test
    void dispatchThroughAnInterfaceReachesTheAnonymousImplementation() throws Exception {
        AnalysisResult r = analyze(true);
        assertTrue(r.hasEdge("Dispatcher#fire()", "Listener#on()", Confidence.CONFIRMED));
        assertTrue(r.hasEdge("Dispatcher#fire()", "Dispatcher$<field:listener>$Listener#on()", Confidence.INFERRED));
        assertTrue(r.hasEdge("Dispatcher$<field:listener>$Listener#on()", "Dispatcher#react()", Confidence.CONFIRMED));
    }

    @Test
    void positionsAreRecordedForEveryContext() throws Exception {
        AnalysisResult r = analyze(true);
        for (MethodNode m : r.methods()) {
            assertTrue(m.startLine() > 0 && m.endLine() >= m.startLine(), m.id());
            assertTrue(m.startColumn() > 0, m.id());
            assertFalse(m.file().isEmpty(), m.id());
        }
    }

    @Test
    void noCallIsExtractedTwice() throws Exception {
        AnalysisResult r = analyze(true);
        Set<String> keys = r.edges().stream().map(e -> e.callerId() + "->" + e.calleeId()).collect(Collectors.toSet());
        assertEquals(r.edges().size(), keys.size());
    }
}
