package com.repoimpact.cli;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;

import java.nio.file.Path;

/** Prints the call edges found in a Java source folder: {@code AnalyzerCli <path>}. */
public final class AnalyzerCli {

    private AnalyzerCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("Usage: AnalyzerCli <path-to-java-sources>");
            System.exit(2);
        }
        AnalysisResult r = new JavaRepoAnalyzer().analyze(Path.of(args[0]));
        System.out.printf("Files parsed: %d, classes: %d, methods: %d, edges: %d%n",
                r.filesParsed(), r.classNames().size(), r.methods().size(), r.edges().size());
        r.edges().forEach(e ->
                System.out.printf("%-12s %s -> %s%n", e.confidence(), e.callerId(), e.calleeId()));
        r.warnings().forEach(w -> System.out.println("WARNING: " + w));
    }
}
