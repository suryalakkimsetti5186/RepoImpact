package com.repoimpact.tia;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.impact.ImpactedMethod;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;

/** Phase 5 on a source tree: analyse it, find its tests, map them, and rank them against a change. */
public class TestImpactAnalyzer {

    /**
     * @param headDir        the source tree of the head commit (an export of exactly that commit)
     * @param changed        the Phase 4 changed methods
     * @param phase4Impacted the Phase 4 affected methods (used for callers of deleted methods)
     */
    public TestImpactReport analyze(Path headDir, Collection<ChangedMethod> changed,
                                    Collection<ImpactedMethod> phase4Impacted) throws IOException {
        long start = System.nanoTime();
        AnalysisResult analysis = new JavaRepoAnalyzer().analyze(headDir);
        DependencyGraph graph = DependencyGraph.from(analysis);
        TestDiscovery.Result discovery = TestDiscovery.discover(headDir);
        TestMappings mappings = TestMapper.map(graph, discovery);
        TestImpactReport report = TestImpactEngine.compute(graph, discovery, mappings, changed, phase4Impacted);
        long millis = (System.nanoTime() - start) / 1_000_000;
        return new TestImpactReport(report.tests(), report.dependencies(), report.impacts(),
                report.summary().withAnalysisMillis(millis), report.warnings());
    }
}
