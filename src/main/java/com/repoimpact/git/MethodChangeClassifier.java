package com.repoimpact.git;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.comments.Comment;
import com.repoimpact.analysis.SourceMethods;
import com.repoimpact.analysis.SourceMethods.ParsedMethod;
import com.repoimpact.model.AnalysisContextType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies every method of every changed Java file as ADDED, DELETED, MODIFIED, RENAMED or UNCHANGED.
 *
 * <p>Methods are first matched by id (qualified class + name + parameter types): the same id with the
 * same code is UNCHANGED (comment and formatting edits do not count), with different code MODIFIED.
 * The leftovers are deleted or added methods. A deleted and an added method are paired as a rename or
 * move only when their code is similar enough <em>and</em> the pairing is unambiguous: they must be
 * each other's best match and clearly better than the runner-up. Anything less certain is reported
 * as a deletion plus an addition rather than an invented rename.
 *
 * <p>Rename score = 0.60 body similarity + 0.15 same class + 0.10 same parameter types
 * + 0.10 same return type + 0.05 old and new code lie in the same diff hunk. HIGH at 0.90 and above,
 * MEDIUM at 0.75 and above. A method whose class and name stay but whose parameters change is
 * MODIFIED with {@link ChangeFlag#SIGNATURE_CHANGED}.
 *
 * <p>Only methods in files the commit touched are classified; files that did not change contain only
 * unchanged methods. Methods tracked are those of {@link SourceMethods} (including anonymous-class
 * methods, field initializers and initializer blocks; the latter two are never rename candidates).
 */
public class MethodChangeClassifier {

    private static final Logger log = LoggerFactory.getLogger(MethodChangeClassifier.class);

    static final double HIGH_THRESHOLD = 0.90;
    static final double MEDIUM_THRESHOLD = 0.75;
    /** The best match must beat the runner-up by more than this, or the pairing is considered ambiguous. */
    static final double AMBIGUITY_MARGIN = 0.05;
    /** Bodies shorter than this many tokens carry too little evidence to identify a method. */
    static final int MIN_BODY_TOKENS = 6;
    private static final int MAX_LCS_TOKENS = 1500;
    private static final Pattern TOKEN = Pattern.compile(
            "[A-Za-z_$][\\w$]*|\\d+(?:\\.\\d+)?|\"(?:\\\\.|[^\"\\\\])*\"|\\S");

    private record Side(ParsedMethod method, String file, ChangeType fileStatus, List<FileDiff.Hunk> hunks,
                        List<String> tokens) {
        String id() {
            return method.node().id();
        }
    }

    public MethodChangeReport classify(Path repo, String oldRev, String newRev) {
        List<FileDiff> diffs = GitDiffReader.diff(repo, oldRev, newRev);
        List<String> warnings = new ArrayList<>();
        Map<String, Side> oldSide = new LinkedHashMap<>();
        Map<String, Side> newSide = new LinkedHashMap<>();

        for (FileDiff fd : diffs) {
            if (!fd.path().endsWith(".java")) {
                continue;
            }
            if (fd.status() != ChangeType.ADDED) {
                read(repo, oldRev, fd, oldSide, warnings, "old");
            }
            if (fd.status() != ChangeType.DELETED) {
                read(repo, newRev, fd, newSide, warnings, "new");
            }
        }
        List<MethodChange> changes = classify(oldSide, newSide, oldRev, newRev);
        log.debug("classified {} methods between {} and {}", changes.size(), oldRev, newRev);
        return new MethodChangeReport(changes, warnings);
    }

    private void read(Path repo, String rev, FileDiff fd, Map<String, Side> into, List<String> warnings, String which) {
        try {
            String source = Git.fileAt(repo, rev, fd.path());
            for (ParsedMethod pm : SourceMethods.extract(com.repoimpact.analysis.Parsers.parse(source), fd.path())) {
                into.putIfAbsent(pm.node().id(), new Side(pm, fd.path(), fd.status(), fd.hunks(), bodyTokens(pm)));
            }
        } catch (RuntimeException e) {
            log.warn("Could not read {} version of {}: {}", which, fd.path(), e.getMessage());
            warnings.add("Could not read the " + which + " version of " + fd.path() + ": " + e.getMessage());
        }
    }

    // ---- classification ---------------------------------------------------------

    private List<MethodChange> classify(Map<String, Side> oldSide, Map<String, Side> newSide, String oldRev, String newRev) {
        List<MethodChange> out = new ArrayList<>();
        List<Side> oldOnly = new ArrayList<>();
        List<Side> newOnly = new ArrayList<>();

        for (Side o : oldSide.values()) {
            Side n = newSide.get(o.id());
            if (n == null) {
                oldOnly.add(o);
            } else {
                out.add(sameId(o, n, oldRev, newRev));
            }
        }
        for (Side n : newSide.values()) {
            if (!oldSide.containsKey(n.id())) {
                newOnly.add(n);
            }
        }

        Map<Side, Match> matches = matchRenames(oldOnly, newOnly);
        Set<Side> matchedNew = new HashSet<>();
        for (Side o : oldOnly) {
            Match m = matches.get(o);
            if (m == null) {
                out.add(deleted(o, oldRev, newRev));
            } else {
                matchedNew.add(m.newSide());
                out.add(paired(o, m, oldRev, newRev));
            }
        }
        for (Side n : newOnly) {
            if (!matchedNew.contains(n)) {
                out.add(added(n, oldRev, newRev));
            }
        }
        out.sort(Comparator.comparing((MethodChange c) -> c.newFile() != null ? c.newFile() : c.oldFile())
                .thenComparingInt(MethodChange::startLine).thenComparing(MethodChange::currentId));
        return out;
    }

    private MethodChange sameId(Side o, Side n, String oldRev, String newRev) {
        Set<ChangeFlag> flags = baseFlags(n.method());
        if (!o.file().equals(n.file())) {
            flags.add(ChangeFlag.FILE_MOVED);
        }
        boolean sameText = o.method().normalizedText().equals(n.method().normalizedText());
        if (sameText) {
            if (touches(n.hunks(), n, false) || touches(o.hunks(), o, true)) {
                flags.add(ChangeFlag.FORMATTING_ONLY);
            }
            return change(MethodChangeType.UNCHANGED, o, n, 1.0, null, flags, oldRev, newRev);
        }
        if (!returnType(o.method()).equals(returnType(n.method()))) {
            flags.add(ChangeFlag.RETURN_TYPE_CHANGED);
        }
        return change(MethodChangeType.MODIFIED, o, n, similarity(o, n), null, flags, oldRev, newRev);
    }

    private static boolean touches(List<FileDiff.Hunk> hunks, Side s, boolean oldSide) {
        for (FileDiff.Hunk h : hunks) {
            LineRange r = oldSide ? h.removed() : h.added();
            if (r != null && r.overlaps(s.method().node().startLine(), s.method().node().endLine())) {
                return true;
            }
        }
        return false;
    }

    private MethodChange deleted(Side o, String oldRev, String newRev) {
        Set<ChangeFlag> flags = baseFlags(o.method());
        if (o.fileStatus() == ChangeType.DELETED) {
            flags.add(ChangeFlag.FILE_DELETED);
        }
        return change(MethodChangeType.DELETED, o, null, 0, null, flags, oldRev, newRev);
    }

    private MethodChange added(Side n, String oldRev, String newRev) {
        Set<ChangeFlag> flags = baseFlags(n.method());
        if (n.fileStatus() == ChangeType.ADDED) {
            flags.add(ChangeFlag.FILE_ADDED);
        }
        return change(MethodChangeType.ADDED, null, n, 0, null, flags, oldRev, newRev);
    }

    private MethodChange paired(Side o, Match m, String oldRev, String newRev) {
        Side n = m.newSide();
        Set<ChangeFlag> flags = baseFlags(n.method());
        if (!paramsOf(o).equals(paramsOf(n))) {
            flags.add(ChangeFlag.SIGNATURE_CHANGED);
        }
        if (!returnType(o.method()).equals(returnType(n.method()))) {
            flags.add(ChangeFlag.RETURN_TYPE_CHANGED);
        }
        if (!o.method().node().className().equals(n.method().node().className())) {
            flags.add(ChangeFlag.MOVED_CLASS);
        }
        boolean sameIdentity = o.method().node().className().equals(n.method().node().className())
                && o.method().node().name().equals(n.method().node().name());
        if (sameIdentity) { // only the parameters changed
            return change(MethodChangeType.MODIFIED, o, n, m.body(), null, flags, oldRev, newRev);
        }
        RenameConfidence confidence = m.score() >= HIGH_THRESHOLD ? RenameConfidence.HIGH : RenameConfidence.MEDIUM;
        return change(MethodChangeType.RENAMED, o, n, m.body(), confidence, flags, oldRev, newRev);
    }

    private static Set<ChangeFlag> baseFlags(ParsedMethod pm) {
        Set<ChangeFlag> flags = EnumSet.noneOf(ChangeFlag.class);
        AnalysisContextType c = pm.node().context();
        if (c == AnalysisContextType.CONSTRUCTOR) {
            flags.add(ChangeFlag.CONSTRUCTOR);
        }
        if (c.isInitializer()) {
            flags.add(ChangeFlag.INITIALIZER);
        }
        return flags;
    }

    private static MethodChange change(MethodChangeType type, Side o, Side n, double similarity,
                                       RenameConfidence confidence, Set<ChangeFlag> flags, String oldRev, String newRev) {
        Side positioned = n != null ? n : o;
        return new MethodChange(type,
                o == null ? null : o.id(), n == null ? null : n.id(),
                o == null ? null : o.file(), n == null ? null : n.file(),
                positioned.method().node().startLine(), positioned.method().node().endLine(),
                similarity, confidence, flags, oldRev, newRev);
    }

    // ---- rename detection -------------------------------------------------------

    private record Match(Side newSide, double score, double body) {
    }

    private record Candidate(Side oldSide, Side newSide, double score, double body) {
    }

    private Map<Side, Match> matchRenames(List<Side> oldOnly, List<Side> newOnly) {
        List<Candidate> candidates = new ArrayList<>();
        for (Side o : oldOnly) {
            for (Side n : newOnly) {
                if (!comparable(o, n)) {
                    continue;
                }
                double body = bodySimilarity(o, n);
                double score = score(o, n, body);
                if (score >= MEDIUM_THRESHOLD) {
                    candidates.add(new Candidate(o, n, score, body));
                }
            }
        }
        // for every method: its best and second-best score over all candidates
        Map<Side, double[]> bestOld = new HashMap<>();
        Map<Side, double[]> bestNew = new HashMap<>();
        for (Candidate c : candidates) {
            record(bestOld, c.oldSide(), c.score());
            record(bestNew, c.newSide(), c.score());
        }
        Map<Side, Match> result = new HashMap<>();
        for (Candidate c : candidates) {
            double[] o = bestOld.get(c.oldSide());
            double[] n = bestNew.get(c.newSide());
            boolean bestForBoth = c.score() >= o[0] && c.score() >= n[0];
            boolean clearForOld = o[1] < 0 || c.score() - o[1] > AMBIGUITY_MARGIN;
            boolean clearForNew = n[1] < 0 || c.score() - n[1] > AMBIGUITY_MARGIN;
            if (bestForBoth && clearForOld && clearForNew) {
                result.put(c.oldSide(), new Match(c.newSide(), c.score(), c.body()));
            }
        }
        return result;
    }

    /** Keeps [best, second best] (second is -1 when there is only one). */
    private static void record(Map<Side, double[]> map, Side key, double score) {
        double[] v = map.computeIfAbsent(key, k -> new double[] {-1, -1});
        if (score > v[0]) {
            v[1] = v[0];
            v[0] = score;
        } else if (score > v[1]) {
            v[1] = score;
        }
    }

    private static boolean comparable(Side o, Side n) {
        AnalysisContextType a = o.method().node().context();
        AnalysisContextType b = n.method().node().context();
        return a == b && !a.isInitializer(); // constructors only with constructors; initializers never
    }

    private double score(Side o, Side n, double body) {
        boolean trivial = o.tokens().size() < MIN_BODY_TOKENS || n.tokens().size() < MIN_BODY_TOKENS;
        boolean sameClass = o.method().node().className().equals(n.method().node().className());
        boolean sameParams = paramsOf(o).equals(paramsOf(n));
        boolean sameReturn = returnType(o.method()).equals(returnType(n.method()));
        if (trivial && !(sameClass && sameParams && sameReturn && body >= 0.999 && !o.tokens().isEmpty())) {
            return 0; // too little code to say two small methods are the same method
        }
        double hunk = sharesHunk(o, n) ? 1 : 0;
        return 0.60 * body + 0.15 * (sameClass ? 1 : 0) + 0.10 * (sameParams ? 1 : 0)
                + 0.10 * (sameReturn ? 1 : 0) + 0.05 * hunk;
    }

    private static boolean sharesHunk(Side o, Side n) {
        if (!o.file().equals(n.file())) {
            return false;
        }
        for (FileDiff.Hunk h : o.hunks()) {
            if (h.removed() != null && h.added() != null
                    && h.removed().overlaps(o.method().node().startLine(), o.method().node().endLine())
                    && h.added().overlaps(n.method().node().startLine(), n.method().node().endLine())) {
                return true;
            }
        }
        return false;
    }

    private static double similarity(Side o, Side n) {
        return bodySimilarity(o, n);
    }

    private static double bodySimilarity(Side o, Side n) {
        List<String> a = o.tokens();
        List<String> b = n.tokens();
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() && b.isEmpty() ? 0 : 0;
        }
        double bag = bagDice(a, b);
        if (bag < 0.5 || a.size() > MAX_LCS_TOKENS || b.size() > MAX_LCS_TOKENS) {
            return bag;
        }
        return 2.0 * lcs(a, b) / (a.size() + b.size());
    }

    private static double bagDice(List<String> a, List<String> b) {
        Map<String, Integer> counts = new HashMap<>();
        a.forEach(t -> counts.merge(t, 1, Integer::sum));
        int common = 0;
        for (String t : b) {
            Integer c = counts.get(t);
            if (c != null && c > 0) {
                counts.put(t, c - 1);
                common++;
            }
        }
        return 2.0 * common / (a.size() + b.size());
    }

    private static int lcs(List<String> a, List<String> b) {
        int[] prev = new int[b.size() + 1];
        int[] cur = new int[b.size() + 1];
        for (String x : a) {
            for (int j = 1; j <= b.size(); j++) {
                cur[j] = x.equals(b.get(j - 1)) ? prev[j - 1] + 1 : Math.max(prev[j], cur[j - 1]);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.size()];
    }

    // ---- small helpers ----------------------------------------------------------

    private static List<String> bodyTokens(ParsedMethod pm) {
        Node body = null;
        if (pm.declaration() instanceof MethodDeclaration md) {
            body = md.getBody().orElse(null);
        } else if (pm.declaration() instanceof ConstructorDeclaration cd) {
            body = cd.getBody();
        }
        if (body == null) {
            return List.of();
        }
        Node copy = body.clone();
        copy.getAllContainedComments().forEach(Comment::remove);
        String self = pm.node().name();
        List<String> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(copy.toString());
        while (m.find()) {
            String t = m.group();
            tokens.add(t.equals(self) ? "$SELF" : t); // a method calling itself keeps matching after a rename
        }
        return tokens;
    }

    private static String paramsOf(Side s) {
        String id = s.id();
        return id.substring(id.indexOf('(') + 1, id.lastIndexOf(')'));
    }

    private static String returnType(ParsedMethod pm) {
        return pm.declaration() instanceof MethodDeclaration md ? md.getType().asString() : "";
    }
}
