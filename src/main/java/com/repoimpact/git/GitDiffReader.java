package com.repoimpact.git;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs {@code git diff --unified=0} between two revisions and parses the result into per-file
 * changed line ranges. Renames are reported as a delete plus an add.
 */
public final class GitDiffReader {

    private static final Pattern FILE_HEADER = Pattern.compile("^diff --git a/(.+) b/(.+)$");
    private static final Pattern HUNK_HEADER = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");

    private GitDiffReader() {
    }

    public static List<FileDiff> diff(Path repo, String oldRev, String newRev) {
        String text = Git.run(repo, List.of(
                "diff", "--unified=0", "--no-color", "--no-renames", "--no-ext-diff",
                Git.checkRev(oldRev), Git.checkRev(newRev)));
        return parse(text);
    }

    /** Parses the output of {@code git diff --unified=0 --no-renames}. */
    public static List<FileDiff> parse(String diffText) {
        List<FileDiff> files = new ArrayList<>();
        String path = null;
        ChangeType status = ChangeType.MODIFIED;
        List<FileDiff.Hunk> hunks = new ArrayList<>();

        for (String line : diffText.split("\n")) {
            Matcher header = FILE_HEADER.matcher(line);
            if (header.matches()) {
                if (path != null) {
                    files.add(new FileDiff(path, status, hunks));
                }
                path = header.group(2);
                status = ChangeType.MODIFIED;
                hunks = new ArrayList<>();
            } else if (path == null) {
                continue;
            } else if (line.startsWith("new file mode")) {
                status = ChangeType.ADDED;
            } else if (line.startsWith("deleted file mode")) {
                status = ChangeType.DELETED;
            } else {
                Matcher hunk = HUNK_HEADER.matcher(line);
                if (hunk.matches()) {
                    hunks.add(toHunk(hunk));
                }
            }
        }
        if (path != null) {
            files.add(new FileDiff(path, status, hunks));
        }
        return files;
    }

    private static FileDiff.Hunk toHunk(Matcher m) {
        int oldStart = Integer.parseInt(m.group(1));
        int oldCount = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
        int newStart = Integer.parseInt(m.group(3));
        int newCount = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
        LineRange removed = oldCount > 0 ? new LineRange(oldStart, oldStart + oldCount - 1) : null;
        LineRange added = newCount > 0 ? new LineRange(newStart, newStart + newCount - 1) : null;
        return new FileDiff.Hunk(removed, added);
    }
}
