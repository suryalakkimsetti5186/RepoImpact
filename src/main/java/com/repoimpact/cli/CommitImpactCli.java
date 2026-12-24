package com.repoimpact.cli;

import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.CommitImpactService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Prints the impact of a change: {@code CommitImpactCli <git-repo> <oldRev> <newRev>}. */
public final class CommitImpactCli {

    private CommitImpactCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("Usage: CommitImpactCli <git-repo> <oldRev> <newRev>");
            System.err.println("Example: CommitImpactCli . HEAD~1 HEAD");
            System.exit(2);
        }
        CommitImpact result = new CommitImpactService().analyze(Path.of(args[0]), args[1], args[2]);

        System.out.println("Changed files: " + result.changes().changedFiles().size());
        System.out.println("Changed methods:");
        result.changes().methods().forEach(m ->
                System.out.printf("  %-9s %s  (%s:%d-%d)%n", m.type(), m.methodId(), m.file(), m.startLine(), m.endLine()));
        if (!result.changes().nonMethodChanges().isEmpty()) {
            System.out.println("Changes outside methods (fields, imports, class declarations):");
            result.changes().nonMethodChanges().forEach(c ->
                    System.out.printf("  %s lines %d-%d%n", c.file(), c.startLine(), c.endLine()));
        }
        System.out.println("Possibly affected methods: " + result.impacted().size());
        result.impacted().forEach(m -> {
            List<String> chain = new ArrayList<>(m.path());
            Collections.reverse(chain);
            System.out.printf("  %-8s %-10s d=%d  %s%n      call chain: %s%n",
                    m.relationship(), m.confidence(), m.distance(), m.methodId(), String.join(" -> ", chain));
        });
        result.changes().warnings().forEach(w -> System.out.println("WARNING: " + w));
    }
}
