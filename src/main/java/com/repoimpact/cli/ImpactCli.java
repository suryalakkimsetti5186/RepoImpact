package com.repoimpact.cli;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.impact.ImpactAnalyzer;
import com.repoimpact.impact.ImpactResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Prints an impact report: {@code ImpactCli <path-to-java-sources> <changedMethodId>...}. */
public final class ImpactCli {

    private ImpactCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: ImpactCli <path-to-java-sources> <changedMethodId>...");
            System.err.println("Example: ImpactCli sample-app \"PaymentService.calculateTotal()\"");
            System.exit(2);
        }
        AnalysisResult analysis = new JavaRepoAnalyzer().analyze(Path.of(args[0]));
        DependencyGraph graph = DependencyGraph.from(analysis);
        ImpactResult result = new ImpactAnalyzer().analyze(
                graph, Arrays.asList(args).subList(1, args.length), ImpactAnalyzer.Traversal.BFS);

        System.out.println("Changed: " + result.changedMethodIds());
        result.notFound().forEach(id -> System.out.println("Not found in graph: " + id));
        System.out.printf("Impacted: %d methods (%d direct, %d indirect) in %d classes%n",
                result.impacted().size(), result.direct().size(), result.indirect().size(),
                result.impactedClasses().size());
        result.impacted().forEach(m -> {
            List<String> chain = new ArrayList<>(m.path());
            Collections.reverse(chain); // impacted method first, changed method last: "A calls B calls C"
            System.out.printf("%-8s %-10s d=%d  %s%n    call chain: %s%n",
                    m.relationship(), m.confidence(), m.distance(), m.methodId(), String.join(" -> ", chain));
        });
    }
}
