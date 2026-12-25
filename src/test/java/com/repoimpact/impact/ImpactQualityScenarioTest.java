package com.repoimpact.impact;

import com.repoimpact.git.Git;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measures the real analysis pipeline against a hand-written ground truth (evaluation/live-scenario).
 * The two commits are made in a real local git repository; this is NOT a GitHub event. The same trees are meant to be
 * pushed to a test repository for the live run described in docs/phase-9-java-impact-analysis.md.
 */
class ImpactQualityScenarioTest {

    private static final Path SCENARIO = Path.of("evaluation", "live-scenario");

    private record Truth(Set<String> changed, Set<String> affected, Set<String> unaffected) {
    }

    private static Truth readTruth() throws IOException {
        Set<String> changed = new TreeSet<>();
        Set<String> affected = new TreeSet<>();
        Set<String> unaffected = new TreeSet<>();
        for (String line : Files.readAllLines(SCENARIO.resolve("ground-truth.txt"), StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split(" ", 2);
            switch (parts[0]) {
                case "CHANGED" -> changed.add(parts[1].strip());
                case "AFFECTED" -> affected.add(parts[1].strip());
                case "UNAFFECTED" -> unaffected.add(parts[1].strip());
                default -> throw new IllegalStateException("bad ground-truth line: " + line);
            }
        }
        return new Truth(changed, affected, unaffected);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void wipeWorkingTree(Path repo) throws IOException {
        try (Stream<Path> children = Files.list(repo)) {
            for (Path p : children.filter(c -> !c.getFileName().toString().equals(".git")).toList()) {
                deleteRecursively(p);
            }
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }

    private static String commit(Path repo, String message) throws IOException {
        Git.run(repo, List.of("add", "-A"));
        Git.run(repo, List.of("commit", "-q", "-m", message));
        return Git.run(repo, List.of("rev-parse", "HEAD")).strip();
    }

    @Test
    void measuredPrecisionAndRecallAgainstTheHandWrittenGroundTruth() throws Exception {
        Truth truth = readTruth();
        Path repo = Files.createTempDirectory("repoimpact-quality-");
        try {
            Git.run(repo, List.of("init", "-q"));
            Git.run(repo, List.of("config", "user.email", "test@example.com"));
            Git.run(repo, List.of("config", "user.name", "Test"));
            Git.run(repo, List.of("config", "commit.gpgsign", "false"));
            copyTree(SCENARIO.resolve("base"), repo);
            String base = commit(repo, "base");
            wipeWorkingTree(repo);
            copyTree(SCENARIO.resolve("head"), repo);
            String head = commit(repo, "head");

            long start = System.nanoTime();
            CommitImpact result = new CommitImpactService().analyze(repo, base, head);
            long millis = (System.nanoTime() - start) / 1_000_000;

            Set<String> changed = result.changes().methods().stream().map(m -> m.methodId()).collect(Collectors.toCollection(TreeSet::new));
            Set<String> reported = result.impacted().stream().map(ImpactedMethod::methodId).collect(Collectors.toCollection(TreeSet::new));

            Set<String> tp = new TreeSet<>(reported);
            tp.retainAll(truth.affected());
            Set<String> fp = new TreeSet<>(reported);
            fp.removeAll(truth.affected());
            Set<String> fn = new TreeSet<>(truth.affected());
            fn.removeAll(reported);
            double precision = reported.isEmpty() ? 1.0 : (double) tp.size() / (tp.size() + fp.size());
            double recall = truth.affected().isEmpty() ? 1.0 : (double) tp.size() / (tp.size() + fn.size());

            String summary = "changed=" + changed + "\nreported=" + reported + "\nTP=" + tp.size() + " FP=" + fp.size() + " FN=" + fn.size()
                    + "\nprecision=" + precision + " recall=" + recall + "\nanalysisMillis=" + millis
                    + "\nFP=" + fp + "\nFN=" + fn;
            System.out.println("IMPACT-QUALITY\n" + summary);
            Path out = Path.of("target", "impact-quality.txt");
            try {
                Files.createDirectories(out.getParent());
                Files.writeString(out, summary + "\n", StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // the measurement above is the test; the file is a convenience
            }

            assertEquals(truth.changed(), changed, "changed methods\n" + summary);
            assertTrue(fn.isEmpty(), "missed affected methods\n" + summary);
            assertTrue(fp.isEmpty(), "false positives\n" + summary);
            Set<String> wronglyReported = new HashSet<>(reported);
            wronglyReported.retainAll(truth.unaffected());
            assertTrue(wronglyReported.isEmpty(), "unaffected methods were reported: " + wronglyReported);
        } finally {
            deleteRecursively(repo);
        }
    }
}
