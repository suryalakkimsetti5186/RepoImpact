package com.repoimpact.git;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Methods that move between classes, files and packages, overloads among them. A move is reported as RENAMED with
 * the MOVED_CLASS flag (see docs: no separate MOVED type); an ambiguous move is never claimed twice.
 */
class MethodMoveTest {

    private static final String FORMAT_TEXT = """
                public String format(String text) {
                    String trimmed = text.trim();
                    String upper = trimmed.toUpperCase();
                    return "[" + upper + "]";
                }
            """;
    private static final String FORMAT_NUMBER = """
                public String format(int number) {
                    String digits = String.valueOf(number);
                    String padded = "000" + digits;
                    return padded.substring(padded.length() - 4);
                }
            """;

    private final MethodChangeClassifier classifier = new MethodChangeClassifier();

    private MethodChangeReport run(String[] before, String[] after) throws Exception {
        try (GitFixture repo = new GitFixture()) {
            for (int i = 0; i < before.length; i += 2) {
                repo.write(before[i], before[i + 1]);
            }
            String c1 = repo.commit("first");
            for (int i = 0; i < after.length; i += 2) {
                if (after[i + 1] == null) {
                    repo.delete(after[i]);
                } else {
                    repo.write(after[i], after[i + 1]);
                }
            }
            String c2 = repo.commit("second");
            return classifier.classify(repo.dir, c1, c2);
        }
    }

    private static MethodChange byNew(MethodChangeReport r, String id) {
        return r.changes().stream().filter(c -> id.equals(c.newId())).findFirst()
                .orElseThrow(() -> new AssertionError("no change with new id " + id + " in " + r.changes()));
    }

    private static MethodChange byOld(MethodChangeReport r, String id) {
        return r.changes().stream().filter(c -> id.equals(c.oldId())).findFirst()
                .orElseThrow(() -> new AssertionError("no change with old id " + id + " in " + r.changes()));
    }

    @Test
    void oneOverloadMovesAndTheOtherStays() throws Exception {
        String before = "public class Fmt {\n" + FORMAT_TEXT + "\n" + FORMAT_NUMBER + "}\n";
        String after = "public class Fmt {\n" + FORMAT_NUMBER + "}\n";
        String tools = "public class Tools {\n    public int keep() { return 1; }\n}\n";
        MethodChangeReport r = run(new String[] {"Fmt.java", before, "Tools.java", tools},
                new String[] {"Fmt.java", after, "Tools.java",
                        "public class Tools {\n    public int keep() { return 1; }\n\n" + FORMAT_TEXT + "}\n"});
        MethodChange moved = byNew(r, "Tools#format(java.lang.String)");
        assertEquals(MethodChangeType.RENAMED, moved.type());
        assertEquals("Fmt#format(java.lang.String)", moved.oldId());
        assertTrue(moved.flags().contains(ChangeFlag.MOVED_CLASS));
        assertEquals(MethodChangeType.UNCHANGED, byNew(r, "Fmt#format(int)").type(),
                "the overload that stayed is not touched by the move");
    }

    @Test
    void bothOverloadsMoveAndEachIsPairedWithItsOwnBody() throws Exception {
        String before = "public class Fmt {\n" + FORMAT_TEXT + "\n" + FORMAT_NUMBER + "}\n";
        MethodChangeReport r = run(new String[] {"Fmt.java", before},
                new String[] {"Fmt.java", null, "Formatter.java",
                        "public class Formatter {\n" + FORMAT_NUMBER + "\n" + FORMAT_TEXT + "}\n"});
        assertEquals("Fmt#format(java.lang.String)", byNew(r, "Formatter#format(java.lang.String)").oldId());
        assertEquals("Fmt#format(int)", byNew(r, "Formatter#format(int)").oldId());
        assertTrue(r.changes().stream().filter(c -> c.type() == MethodChangeType.RENAMED)
                .allMatch(c -> c.flags().contains(ChangeFlag.MOVED_CLASS)));
    }

    @Test
    void aMoveAcrossPackagesKeepsQualifiedIds() throws Exception {
        String before = "package billing;\n\npublic class Fmt {\n" + FORMAT_TEXT + "}\n";
        String after = "package reporting;\n\npublic class Fmt {\n" + FORMAT_TEXT + "}\n";
        MethodChangeReport r = run(new String[] {"billing/Fmt.java", before},
                new String[] {"billing/Fmt.java", null, "reporting/Fmt.java", after});
        MethodChange c = byNew(r, "reporting.Fmt#format(java.lang.String)");
        assertEquals("billing.Fmt#format(java.lang.String)", c.oldId());
        assertEquals(MethodChangeType.RENAMED, c.type(), "same simple class name but another package is a move");
        assertTrue(c.flags().contains(ChangeFlag.MOVED_CLASS));
        assertTrue(c.flags().contains(ChangeFlag.FILE_MOVED) || !c.oldFile().equals(c.newFile()));
    }

    @Test
    void aMoveToAnotherFileOfTheSamePackageIsFound() throws Exception {
        String before = "package billing;\n\npublic class Fmt {\n" + FORMAT_TEXT + "}\n";
        String after = "package billing;\n\npublic class Text {\n" + FORMAT_TEXT + "}\n";
        MethodChangeReport r = run(new String[] {"billing/Fmt.java", before},
                new String[] {"billing/Fmt.java", "package billing;\n\npublic class Fmt {\n}\n", "billing/Text.java", after});
        MethodChange c = byNew(r, "billing.Text#format(java.lang.String)");
        assertEquals("billing.Fmt#format(java.lang.String)", c.oldId());
        assertEquals(MethodChangeType.RENAMED, c.type());
    }

    @Test
    void anAmbiguousMoveIsNeverClaimedByTwoDestinations() throws Exception {
        String before = "public class Fmt {\n" + FORMAT_TEXT + "}\n";
        MethodChangeReport r = run(new String[] {"Fmt.java", before},
                new String[] {"Fmt.java", "public class Fmt {\n}\n",
                        "A.java", "public class A {\n" + FORMAT_TEXT + "}\n",
                        "B.java", "public class B {\n" + FORMAT_TEXT + "}\n"});
        List<MethodChange> claims = r.changes().stream()
                .filter(c -> "Fmt#format(java.lang.String)".equals(c.oldId()) && c.type() == MethodChangeType.RENAMED)
                .toList();
        // two equally good destinations: the classifier does not guess, so nothing is paired
        assertEquals(List.of(), claims, "an ambiguous move is not claimed by either destination");
        assertEquals(MethodChangeType.DELETED, byOld(r, "Fmt#format(java.lang.String)").type());
        assertEquals(2, r.changes().stream().filter(c -> c.type() == MethodChangeType.ADDED).count(),
                r.changes().stream().map(c -> c.type() + ":" + c.currentId()).collect(Collectors.joining(", ")));
    }

    @Test
    void aMovedMethodWithAChangedBodyIsStillAMoveWhenSimilarEnough() throws Exception {
        String before = "public class Fmt {\n" + FORMAT_TEXT + "}\n";
        String edited = FORMAT_TEXT.replace("toUpperCase()", "toLowerCase()");
        MethodChangeReport r = run(new String[] {"Fmt.java", before},
                new String[] {"Fmt.java", null, "Text.java", "public class Text {\n" + edited + "}\n"});
        MethodChange c = byNew(r, "Text#format(java.lang.String)");
        assertEquals("Fmt#format(java.lang.String)", c.oldId());
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertTrue(c.flags().contains(ChangeFlag.MOVED_CLASS));
        assertEquals(RenameConfidence.MEDIUM, byNew(r, "Text#format(java.lang.String)").renameConfidence());
        assertEquals("Fmt#format(java.lang.String)", byOld(r, "Fmt#format(java.lang.String)").oldId());
    }
}
