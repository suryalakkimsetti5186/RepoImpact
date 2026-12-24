package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Calls through generic superclasses and interfaces, bounded type parameters and overrides. Both the symbol
 * solver and the heuristic fallback must reach the same targets; where the type argument decides which
 * override runs, the dispatch target is INFERRED and the statically named method CONFIRMED.
 */
class GenericInheritanceTest {

    private static final Path DIR = Path.of("src/test/resources/generics3");

    private static Map<String, Confidence> from(boolean solver, String caller) throws Exception {
        Map<String, Confidence> out = new TreeMap<>();
        for (CallEdge e : new JavaRepoAnalyzer(solver).analyze(DIR).edges()) {
            if (e.callerId().startsWith(caller + "(") && !e.calleeId().startsWith("java")) {
                out.put(e.calleeId(), e.confidence());
            }
        }
        return out;
    }

    private static void both(String caller, Map<String, Confidence> expected) throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            assertEquals(expected, from(solver, caller), caller + " solver=" + solver);
        }
    }

    @Test
    void aMethodInheritedThroughAGenericSuperclassIsFound() throws Exception {
        both("Client4#direct", Map.of("BaseRepo#save(java.lang.Object)", Confidence.CONFIRMED));
    }

    @Test
    void anOverrideWithTheTypeArgumentBeatsTheGenericInterfaceMethod() throws Exception {
        both("Client4#directFind", Map.of("UserRepo#find(java.lang.Long)", Confidence.CONFIRMED));
    }

    @Test
    void aCallThroughTheGenericInterfaceAlsoReachesTheImplementationAsDispatch() throws Exception {
        both("Client4#viaInterface", Map.of(
                "Repo#find(java.lang.Object)", Confidence.CONFIRMED,
                "UserRepo#find(java.lang.Long)", Confidence.INFERRED));
    }

    @Test
    void aGenericMethodInheritedByTheImplementerIsADispatchTargetOfTheInterface() throws Exception {
        both("Client4#viaInterfaceSave", Map.of(
                "Repo#save(java.lang.Object)", Confidence.CONFIRMED,
                "BaseRepo#save(java.lang.Object)", Confidence.INFERRED));
    }

    @Test
    void aBoundedTypeParameterIsComparedByItsBound() throws Exception {
        both("Client4#boundedPut", Map.of(
                "Box#put(java.lang.Number)", Confidence.CONFIRMED,
                "IntBox#put(java.lang.Integer)", Confidence.INFERRED));
    }

    @Test
    void theSubclassOverrideWinsWhenTheReceiverIsTheSubclass() throws Exception {
        both("Client4#subclassPut", Map.of("IntBox#put(java.lang.Integer)", Confidence.CONFIRMED));
    }

    @Test
    void anOverloadForAnotherTypeIsNotADispatchTargetOfAnObjectMethod() throws Exception {
        // Part.encode(String) overloads Encoder.encode(Object); only Whole.encode(Object) overrides it
        both("Client4#encodeObject", Map.of(
                "Encoder#encode(java.lang.Object)", Confidence.CONFIRMED,
                "Whole#encode(java.lang.Object)", Confidence.INFERRED));
    }

    @Test
    void aTypeVariableOverloadAndAnExactOverloadAreToldApartByTheArgument() throws Exception {
        both("Client4#printStringOverload", Map.of("Printer#out(java.lang.String)", Confidence.CONFIRMED));
    }

    @Test
    void chainedJdkCallsDoNotMatchRepositoryMethodsByName() throws Exception {
        // Appender#append shares a name with StringBuilder.append; the chain stays inside the JDK
        for (boolean solver : new boolean[] {true, false}) {
            Set<String> callees = from(solver, "Sb#go").keySet();
            assertTrue(callees.stream().noneMatch(c -> c.startsWith("Appender#")), "solver=" + solver + " " + callees);
        }
    }

    @Test
    void classRelationshipsAreNotCallEdges() throws Exception {
        // UserRepo extends BaseRepo<User> and implements Repo<User,Long> through it; that is not a call
        for (boolean solver : new boolean[] {true, false}) {
            Set<String> callees = new java.util.TreeSet<>();
            for (CallEdge e : new JavaRepoAnalyzer(solver).analyze(DIR).edges()) {
                if (e.callerId().startsWith("UserRepo#")) {
                    callees.add(e.calleeId());
                }
            }
            assertEquals(Set.of(), callees, "solver=" + solver); // new User() runs only an implicit constructor
        }
    }
}
