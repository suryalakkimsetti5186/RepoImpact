package com.repoimpact.git;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitDiffReaderTest {

    private static final String DIFF = """
            diff --git a/A.java b/A.java
            index 111..222 100644
            --- a/A.java
            +++ b/A.java
            @@ -5 +5 @@ public void x() {
            -old
            +new
            @@ -10,0 +11,3 @@
            +a
            +b
            +c
            @@ -20,2 +22,0 @@
            -d
            -e
            diff --git a/B.java b/B.java
            new file mode 100644
            index 0000000..333
            --- /dev/null
            +++ b/B.java
            @@ -0,0 +1,4 @@
            +1
            +2
            +3
            +4
            diff --git a/notes/C.txt b/notes/C.txt
            deleted file mode 100644
            index 444..0000000
            --- a/notes/C.txt
            +++ /dev/null
            @@ -1,2 +0,0 @@
            -x
            -y
            """;

    @Test
    void parsesFilesAndStatuses() {
        List<FileDiff> files = GitDiffReader.parse(DIFF);
        assertEquals(3, files.size());
        assertEquals("A.java", files.get(0).path());
        assertEquals(ChangeType.MODIFIED, files.get(0).status());
        assertEquals("B.java", files.get(1).path());
        assertEquals(ChangeType.ADDED, files.get(1).status());
        assertEquals("notes/C.txt", files.get(2).path());
        assertEquals(ChangeType.DELETED, files.get(2).status());
    }

    @Test
    void parsesHunkRangesIncludingOmittedCountsAndPureInsertAndDelete() {
        List<FileDiff.Hunk> hunks = GitDiffReader.parse(DIFF).get(0).hunks();
        assertEquals(3, hunks.size());

        // "-5 +5": the count is omitted, which means one line
        assertEquals(new LineRange(5, 5), hunks.get(0).removed());
        assertEquals(new LineRange(5, 5), hunks.get(0).added());

        // "-10,0 +11,3": pure insertion, nothing removed
        assertEquals(null, hunks.get(1).removed());
        assertEquals(new LineRange(11, 13), hunks.get(1).added());

        // "-20,2 +22,0": pure deletion, nothing added
        assertEquals(new LineRange(20, 21), hunks.get(2).removed());
        assertEquals(null, hunks.get(2).added());
    }

    @Test
    void addedAndDeletedFilesHaveOneSidedHunks() {
        List<FileDiff> files = GitDiffReader.parse(DIFF);
        assertEquals(new LineRange(1, 4), files.get(1).hunks().get(0).added());
        assertEquals(new LineRange(1, 2), files.get(2).hunks().get(0).removed());
    }

    @Test
    void emptyDiffHasNoFiles() {
        assertTrue(GitDiffReader.parse("").isEmpty());
    }

    @Test
    void rejectsRevisionsThatLookLikeOptions() {
        for (String bad : List.of("--output=/tmp/x", "-p", "a b", "HEAD;rm", "")) {
            boolean threw = false;
            try {
                Git.checkRev(bad);
            } catch (GitException e) {
                threw = true;
            }
            assertTrue(threw, "should reject: " + bad);
        }
        assertEquals("HEAD~1", Git.checkRev("HEAD~1"));
        assertEquals("feature/add-tax", Git.checkRev("feature/add-tax"));
    }
}
