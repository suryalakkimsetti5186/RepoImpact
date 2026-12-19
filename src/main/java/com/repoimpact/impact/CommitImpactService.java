package com.repoimpact.impact;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.git.ChangeDetector;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.git.ChangeType;
import com.repoimpact.git.Git;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.graph.GraphComparisonService;
import com.repoimpact.impact.ImpactAnalyzer.Traversal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Connects Phases 1 to 3: detects the changed methods between two commits, then finds the methods
 * that may be affected.
 *
 * <p>Both revisions are analysed because each knows something the other does not. Callers of a
 * deleted method exist only in the old code; calls added to a modified method exist only in the new
 * code. Results are limited to methods that still exist in the new code.
 */
public class CommitImpactService {

    public CommitImpact analyze(Path repo, String oldRev, String newRev) throws IOException {
        ChangeSet changes = new ChangeDetector().detect(repo, oldRev, newRev);

        Path tmp = Files.createTempDirectory("repoimpact-");
        try {
            Path oldDir = Files.createDirectory(tmp.resolve("old"));
            Path newDir = Files.createDirectory(tmp.resolve("new"));
            Git.exportTree(repo, oldRev, oldDir);
            Git.exportTree(repo, newRev, newDir);

            AnalysisResult oldAnalysis = new JavaRepoAnalyzer().analyze(oldDir);
            AnalysisResult newAnalysis = new JavaRepoAnalyzer().analyze(newDir);
            DependencyGraph oldGraph = DependencyGraph.from(oldAnalysis);
            DependencyGraph newGraph = DependencyGraph.from(newAnalysis);

            ImpactAnalyzer engine = new ImpactAnalyzer();
            ImpactResult fromOld = engine.analyze(oldGraph,
                    changes.methodIds(ChangeType.MODIFIED, ChangeType.DELETED), Traversal.BFS);
            ImpactResult fromNew = engine.analyze(newGraph,
                    changes.methodIds(ChangeType.MODIFIED), Traversal.BFS);

            Set<String> changedIds = new HashSet<>(changes.methodIds(ChangeType.values()));
            Map<String, ImpactedMethod> merged = new LinkedHashMap<>();
            Stream.concat(fromOld.impacted().stream(), fromNew.impacted().stream())
                    .filter(m -> newGraph.contains(m.methodId()) && !changedIds.contains(m.methodId()))
                    .forEach(m -> merged.merge(m.methodId(), m, (a, b) -> a.distance() <= b.distance() ? a : b));

            List<ImpactedMethod> impacted = new ArrayList<>(merged.values());
            impacted.sort(Comparator.comparingInt(ImpactedMethod::distance).thenComparing(ImpactedMethod::methodId));
            return new CommitImpact(changes, impacted, new GraphComparisonService().compare(oldGraph, newGraph));
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
