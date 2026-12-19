package com.repoimpact.cli;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.eval.AccuracyEvaluator;
import com.repoimpact.eval.AccuracyReport;
import com.repoimpact.eval.JavacOracle;

import java.nio.file.Path;
import java.util.Arrays;

/**
 * Measures analyzer accuracy on code that compiles: {@code EvaluateCli <java-source-root> [--heuristic] [--details]}.
 * Compares RepoImpact's links with the Java compiler's own answer and prints precision and recall.
 */
public final class EvaluateCli {

    private EvaluateCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: EvaluateCli <java-source-root> [--heuristic] [--details]");
            System.exit(2);
        }
        boolean heuristicOnly = Arrays.asList(args).contains("--heuristic");
        boolean details = Arrays.asList(args).contains("--details");
        Path root = Path.of(args[0]);

        long t0 = System.currentTimeMillis();
        AnalysisResult analysis = new JavaRepoAnalyzer(!heuristicOnly).analyze(root);
        long t1 = System.currentTimeMillis();
        JavacOracle.Result oracle = JavacOracle.analyze(root);
        AccuracyReport report = AccuracyEvaluator.evaluate(analysis, oracle);

        System.out.printf("Resolver: %s | files: %d, methods: %d, links: %d | analysis %.1fs%n",
                heuristicOnly ? "heuristic only" : "JavaSymbolSolver + fallback",
                analysis.filesParsed(), analysis.methods().size(), analysis.edges().size(), (t1 - t0) / 1000.0);
        AnalysisResult.Stats s = analysis.stats();
        if (!heuristicOnly) {
            System.out.printf("Calls: %d resolved by solver, %d to JDK/libraries, %d untracked, %d fell back to heuristic%n",
                    s.solverResolved(), s.external(), s.untracked(), s.solverFailed());
        }
        System.out.println();
        System.out.print(report.format());
        if (details) {
            System.out.println("\nMissing (real but not reported as CONFIRMED/INFERRED): " + report.missing().size());
            report.missing().stream().limit(25).forEach(l -> System.out.println("  " + l));
            System.out.println("Extra (reported as CONFIRMED/INFERRED but not real): " + report.extra().size());
            report.extra().stream().limit(25).forEach(l -> System.out.println("  " + l));
            report.compilerErrors().stream().limit(5).forEach(e -> System.out.println("compiler: " + e));
        }
    }
}
