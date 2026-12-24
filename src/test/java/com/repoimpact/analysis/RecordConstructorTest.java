package com.repoimpact.analysis;

import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Records need a JavaParser that knows them (the project uses 3.26.2). */
class RecordConstructorTest {

    private static final Path DIR = Path.of("src/test/resources/records");
    private static final String COMPACT = "com.acme.records.User#<init>(java.lang.String,int)";
    private static final String SHORT = "com.acme.records.User#<init>(java.lang.String)";

    private static Set<String> callees(AnalysisResult r, String caller) {
        return r.edgesFrom(caller).stream().map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    @Test
    void compactConstructorIsTrackedOnceWithTheRecordComponentsAsItsParameters() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            MethodNode compact = r.methods().stream().filter(m -> m.id().equals(COMPACT)).findFirst().orElse(null);
            assertTrue(compact != null, "compact constructor missing, solver=" + solver);
            assertEquals(AnalysisContextType.CONSTRUCTOR, compact.context());
            assertEquals(7, compact.startLine()); // the line of "User {"
            assertTrue(compact.startColumn() > 1);
            assertEquals(2, r.methods().stream().filter(m -> m.className().equals("com.acme.records.User")
                    && m.name().equals("<init>")).count(), "no duplicate constructors, solver=" + solver);
            assertEquals(r.methods().size(), r.methods().stream().map(MethodNode::id).distinct().count());
        }
    }

    @Test
    void callsInsideTheCompactConstructorBecomeEdges() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of("com.acme.records.User#validate(java.lang.String)", "com.acme.records.User#register()"),
                    callees(r, COMPACT), "solver=" + solver);
            for (CallEdge e : r.edgesFrom(COMPACT)) {
                assertEquals(Confidence.CONFIRMED, e.confidence(), e.calleeId() + " solver=" + solver);
            }
        }
    }

    @Test
    void ordinaryConstructorsAndCallersStillLinkToTheCompactOne() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        assertTrue(callees(r, SHORT).contains(COMPACT), "this(...) reaches the compact constructor");
        assertTrue(callees(r, "com.acme.records.Factory#make()").contains(COMPACT), "new User(..) reaches it");
    }

    @Test
    void recordsWithoutCompactConstructorsStillWork() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        assertTrue(r.methods().stream().anyMatch(m -> m.id().equals("com.acme.records.Point#sum()")));
        assertTrue(r.methods().stream().noneMatch(m -> m.id().startsWith("com.acme.records.Point#<init>")),
                "the implicit canonical constructor is not source code and is not tracked");
    }
}
