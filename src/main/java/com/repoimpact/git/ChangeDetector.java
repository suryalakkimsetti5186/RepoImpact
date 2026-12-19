package com.repoimpact.git;

import com.repoimpact.analysis.SourceMethods;
import com.repoimpact.analysis.SourceMethods.ParsedMethod;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Phase 3: works out which methods changed between two commits.
 *
 * <p>The diff says which lines changed. Both versions of each changed Java file are parsed, and a
 * method counts as changed when it overlaps a changed line <em>and</em> its code really differs
 * (comment and formatting edits are ignored). Compared by id, so a method whose parameter types
 * change shows up as one deleted method and one added method.
 */
public class ChangeDetector {

    public ChangeSet detect(Path repo, String oldRev, String newRev) {
        List<FileDiff> diffs = GitDiffReader.diff(repo, oldRev, newRev);

        List<String> changedFiles = new ArrayList<>();
        List<ChangedMethod> changed = new ArrayList<>();
        List<NonMethodChange> nonMethod = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (FileDiff fd : diffs) {
            changedFiles.add(fd.path());
            if (fd.path().endsWith(".java")) {
                detectInFile(repo, oldRev, newRev, fd, changed, nonMethod, warnings);
            }
        }

        changed.sort(Comparator.comparing(ChangedMethod::file).thenComparingInt(ChangedMethod::startLine));
        return new ChangeSet(changedFiles, changed, nonMethod, warnings);
    }

    private void detectInFile(Path repo, String oldRev, String newRev, FileDiff fd,
                              List<ChangedMethod> changed, List<NonMethodChange> nonMethod, List<String> warnings) {
        Map<String, ParsedMethod> oldMethods;
        Map<String, ParsedMethod> newMethods;
        try {
            oldMethods = fd.status() == ChangeType.ADDED
                    ? Map.of() : SourceMethods.parse(Git.fileAt(repo, oldRev, fd.path()), fd.path());
            newMethods = fd.status() == ChangeType.DELETED
                    ? Map.of() : SourceMethods.parse(Git.fileAt(repo, newRev, fd.path()), fd.path());
        } catch (RuntimeException e) {
            warnings.add("Could not analyse " + fd.path() + ": " + firstLine(e.getMessage()));
            return;
        }

        // Methods that overlap a changed line on the side where those lines exist.
        Set<String> candidates = new TreeSet<>();
        for (FileDiff.Hunk h : fd.hunks()) {
            if (h.added() != null) {
                newMethods.values().stream()
                        .filter(p -> h.added().overlaps(p.node().startLine(), p.node().endLine()))
                        .forEach(p -> candidates.add(p.node().id()));
            }
            if (h.removed() != null) {
                oldMethods.values().stream()
                        .filter(p -> h.removed().overlaps(p.node().startLine(), p.node().endLine()))
                        .forEach(p -> candidates.add(p.node().id()));
            }
        }

        for (String id : candidates) {
            ParsedMethod before = oldMethods.get(id);
            ParsedMethod after = newMethods.get(id);
            if (before != null && after != null) {
                if (!before.normalizedText().equals(after.normalizedText())) {
                    changed.add(entry(after, ChangeType.MODIFIED));
                }
            } else if (after != null) {
                changed.add(entry(after, ChangeType.ADDED));
            } else if (before != null) {
                changed.add(entry(before, ChangeType.DELETED));
            }
        }

        if (fd.status() == ChangeType.MODIFIED) {
            findNonMethodChanges(fd, oldMethods, newMethods, nonMethod);
        }
    }

    private static ChangedMethod entry(ParsedMethod p, ChangeType type) {
        return new ChangedMethod(p.node().id(), p.node().className(), p.node().file(), type,
                p.node().startLine(), p.node().endLine());
    }

    private static void findNonMethodChanges(FileDiff fd, Map<String, ParsedMethod> oldMethods,
                                             Map<String, ParsedMethod> newMethods, List<NonMethodChange> out) {
        Set<NonMethodChange> found = new LinkedHashSet<>();
        for (FileDiff.Hunk h : fd.hunks()) {
            // Look at the new file when lines were added, otherwise at the old file (pure deletion).
            LineRange range = h.added() != null ? h.added() : h.removed();
            Map<String, ParsedMethod> methods = h.added() != null ? newMethods : oldMethods;
            int runStart = -1;
            for (int line = range.start(); line <= range.end() + 1; line++) {
                boolean outside = line <= range.end() && !insideAnyMethod(methods, line);
                if (outside && runStart < 0) {
                    runStart = line;
                } else if (!outside && runStart >= 0) {
                    found.add(new NonMethodChange(fd.path(), runStart, line - 1));
                    runStart = -1;
                }
            }
        }
        out.addAll(found);
    }

    private static boolean insideAnyMethod(Map<String, ParsedMethod> methods, int line) {
        for (ParsedMethod p : methods.values()) {
            if (line >= p.node().startLine() && line <= p.node().endLine()) {
                return true;
            }
        }
        return false;
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "unknown error";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
