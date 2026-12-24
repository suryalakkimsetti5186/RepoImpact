package com.repoimpact.analysis;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Anonymous classes are named after where they are written, so unrelated edits never rename them. */
class AnonymousIdentityTest {

    private static Set<String> ids(String source) {
        return new TreeSet<>(SourceMethods.parse(source, "A.java").keySet());
    }

    private static final String BASE = """
            package p;
            public class A {
                void first() {
                    Runnable r = new Runnable() { public void run() { x(); } };
                }
                void second() {
                    Runnable r = new Runnable() { public void run() { y(); } };
                }
                void x() {}
                void y() {}
            }
            """;

    @Test
    void anonymousClassesInDifferentMethodsHaveDifferentNames() {
        Set<String> ids = ids(BASE);
        assertTrue(ids.contains("p.A$first$Runnable#run()"), ids.toString());
        assertTrue(ids.contains("p.A$second$Runnable#run()"), ids.toString());
    }

    @Test
    void twoAnonymousClassesOfTheSameTypeInOneMethodAreNumberedWithinThatMethodOnly() {
        Set<String> ids = ids("""
                package p;
                public class A {
                    void m() {
                        Runnable a = new Runnable() { public void run() { } };
                        Runnable b = new Runnable() { public void run() { } };
                        Object c = new Object() { public String toString() { return ""; } };
                    }
                }
                """);
        assertTrue(ids.contains("p.A$m$Runnable#run()"), ids.toString());
        assertTrue(ids.contains("p.A$m$Runnable$2#run()"), ids.toString());
        assertTrue(ids.contains("p.A$m$Object#toString()"), ids.toString());
    }

    @Test
    void insertingAnAnonymousClassElsewhereDoesNotRenameTheOthers() {
        String head = BASE.replace("void first() {", """
                void zero() {
                    Runnable z = new Runnable() { public void run() { } };
                    Runnable w = new Thread() { public void run() { } };
                }
                void first() {""");
        Set<String> before = ids(BASE);
        Set<String> after = ids(head);
        assertTrue(after.containsAll(before), "base ids missing after the insertion: " + before + " vs " + after);
        assertTrue(after.contains("p.A$zero$Runnable#run()"));
    }

    @Test
    void reorderingMembersDoesNotChangeTheNames() {
        String reordered = """
                package p;
                public class A {
                    void y() {}
                    void second() {
                        Runnable r = new Runnable() { public void run() { y(); } };
                    }
                    void x() {}
                    void first() {
                        Runnable r = new Runnable() { public void run() { x(); } };
                    }
                }
                """;
        assertEquals(ids(BASE), ids(reordered));
    }

    @Test
    void overloadedMethodsKeepTheirAnonymousClassesApart() {
        Set<String> ids = ids("""
                package p;
                public class A {
                    void go(int n) { Runnable r = new Runnable() { public void run() { } }; }
                    void go(String s) { Runnable r = new Runnable() { public void run() { } }; }
                }
                """);
        assertTrue(ids.contains("p.A$go-int$Runnable#run()"), ids.toString());
        assertTrue(ids.contains("p.A$go-String$Runnable#run()"), ids.toString());
    }

    @Test
    void fieldInitializersConstructorsAndInitializerBlocksAreDistinguished() {
        Set<String> ids = ids("""
                package p;
                public class A {
                    Runnable f = new Runnable() { public void run() { } };
                    Runnable g = new Runnable() { public void run() { } };
                    static Runnable s;
                    static { s = new Runnable() { public void run() { } }; }
                    { Runnable i = new Runnable() { public void run() { } }; }
                    A() { Runnable c = new Runnable() { public void run() { } }; }
                }
                """);
        for (String expected : new String[] {"p.A$<field:f>$Runnable#run()", "p.A$<field:g>$Runnable#run()",
                "p.A$<static-init:1>$Runnable#run()", "p.A$<instance-init:1>$Runnable#run()", "p.A$<init>$Runnable#run()"}) {
            assertTrue(ids.contains(expected), expected + " in " + ids);
        }
    }

    @Test
    void nestedAnonymousClassesAreNamedAfterTheirEnclosingAnonymousMethod() {
        Set<String> ids = ids("""
                package p;
                public class A {
                    void m() {
                        Runnable outer = new Runnable() {
                            public void run() {
                                Runnable inner = new Runnable() { public void run() { } };
                            }
                        };
                    }
                }
                """);
        assertTrue(ids.contains("p.A$m$Runnable#run()"), ids.toString());
        assertTrue(ids.contains("p.A$m$Runnable$run$Runnable#run()"), ids.toString());
    }

    @Test
    void sourceLocationsAreKept() {
        var parsed = SourceMethods.parse(BASE, "A.java").get("p.A$second$Runnable#run()");
        assertEquals(7, parsed.node().startLine());
        assertTrue(parsed.node().startColumn() > 1);
    }
}
