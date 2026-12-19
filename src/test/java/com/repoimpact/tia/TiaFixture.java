package com.repoimpact.tia;

import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** A throwaway source tree for test-impact tests. */
final class TiaFixture implements AutoCloseable {

    final Path dir;

    TiaFixture() throws IOException {
        dir = Files.createTempDirectory("repoimpact-tia-");
    }

    TiaFixture write(String path, String content) throws IOException {
        Path file = dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return this;
    }

    static ChangedMethod changed(ChangeType type, String methodId) {
        String cls = methodId.substring(0, methodId.indexOf('#'));
        return new ChangedMethod(methodId, cls, cls.replace('.', '/') + ".java", type, 1, 1);
    }

    TestImpactReport analyze(ChangedMethod... changes) throws IOException {
        return new TestImpactAnalyzer().analyze(dir, List.of(changes), List.of());
    }

    static Map<String, TestImpact> byTest(TestImpactReport r) {
        return r.impacts().stream().collect(Collectors.toMap(TestImpact::testId, i -> i));
    }

    @Override
    public void close() throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
