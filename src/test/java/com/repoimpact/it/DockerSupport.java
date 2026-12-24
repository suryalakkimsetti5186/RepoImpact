package com.repoimpact.it;

import com.repoimpact.exec.ExecutionSettings;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Prepares the real Docker environment for the sandbox ITs: runner image, warmed dependency cache, fixture projects. */
public final class DockerSupport {

    public static final String IMAGE = "repoimpact/runner:1.0.0";
    private static final String MARKER = "/m2-cache/.repoimpact-it-warmed";
    private static boolean prepared;

    private DockerSupport() {
    }

    public static String volume() {
        String v = System.getenv("REPOIMPACT_IT_CACHE_VOLUME");
        return v == null || v.isBlank() ? "repoimpact-it-m2" : v;
    }

    /** Fails (strict) or skips unless Docker works, the image exists and the cache volume is warm. Runs once per JVM. */
    public static synchronized void prepare() throws Exception {
        ItEnvironment.requireDocker();
        if (prepared) {
            return;
        }
        String docker = ItEnvironment.dockerBinary();
        if (ItEnvironment.run(List.of(docker, "image", "inspect", IMAGE), 60).exit() != 0) {
            Path ctx = Path.of("docker", "runner").toAbsolutePath();
            ItEnvironment.require(Files.isDirectory(ctx), "docker/runner not found; run the integration tests from the project folder");
            ItEnvironment.Result r = ItEnvironment.run(List.of(docker, "build", "-t", IMAGE, ctx.toString()), 1500);
            ItEnvironment.require(r.exit() == 0, "could not build " + IMAGE + " (needs network access to pull the Maven base image): " + r.err());
        }
        boolean warm = ItEnvironment.run(List.of(docker, "run", "--rm", "--pull", "never", "--network", "none", "--entrypoint", "test",
                "--mount", "type=volume,source=" + volume() + ",target=/m2-cache,readonly", IMAGE, "-f", MARKER), 120).exit() == 0;
        if (!warm) {
            Path fixture = fixture("ok").toAbsolutePath();
            ItEnvironment.run(List.of(docker, "volume", "create", volume()), 60);
            // Same procedure as docker/runner/warm-cache.sh: a trusted project is built WITH network access, once.
            ItEnvironment.Result r = ItEnvironment.run(List.of(docker, "run", "--rm", "--pull", "never",
                    "--cap-drop", "ALL", "--cap-add", "CHOWN", "--cap-add", "DAC_OVERRIDE", "--cap-add", "FOWNER",
                    "--security-opt", "no-new-privileges", "--memory", "4g", "--pids-limit", "512",
                    "--mount", "type=volume,source=" + volume() + ",target=/m2-cache",
                    "--mount", "type=bind,source=" + fixture + ",target=/src,readonly",
                    "--user", "0:0", "--entrypoint", "/bin/sh", IMAGE, "-c",
                    "set -e; mkdir -p /work && cp -a /src/. /work/ && cd /work && "
                            + "mvn -B -ntp -Dmaven.repo.local=/m2-cache test && touch " + MARKER + " && chown -R 10001:10001 /m2-cache"), 1800);
            ItEnvironment.require(r.exit() == 0, "could not warm the dependency cache (needs Maven Central access once): " + r.err());
        }
        prepared = true;
    }

    public static Path fixture(String name) {
        return Path.of("src", "test", "resources", "fixtures", "docker", name);
    }

    /** A private copy of a fixture project, so a run can never alter the checked-in files. */
    public static Path copyOf(String name) throws IOException {
        Path src = fixture(name).toAbsolutePath();
        Path dst = Files.createTempDirectory("ri-fixture-" + name + "-");
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path target = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
        return dst;
    }

    /** A stable digest of a directory's content, to prove that a run did not change the host's copy. */
    public static String digest(Path dir) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(Files::isRegularFile).sorted(Comparator.comparing(Path::toString)).toList()) {
                md.update(dir.relativize(p).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                md.update(Files.readAllBytes(p));
            }
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    public static ExecutionSettings settings(Duration timeout) {
        ExecutionSettings base = ExecutionSettings.offline(IMAGE, volume());
        return new ExecutionSettings(ItEnvironment.dockerBinary(), base.image(), timeout, base.cpus(), base.memory(), base.pidsLimit(),
                base.maxLogBytes(), base.maxResultBytes(), base.tmpSize(), base.workSize(), base.homeSize(), base.networkMode(),
                base.cacheVolume(), null, null, null, base.maxSelectedTests(), base.maxTreeBytes(), base.maxTreeFiles());
    }

    /** Ids of every RepoImpact container that exists, running or not. */
    public static List<String> containers() throws Exception {
        ItEnvironment.Result r = ItEnvironment.run(List.of(ItEnvironment.dockerBinary(), "ps", "-aq", "--no-trunc", "--filter", "label=repoimpact=1"), 60);
        List<String> ids = new ArrayList<>();
        for (String line : r.out().split("\\R")) {
            if (!line.isBlank()) {
                ids.add(line.strip());
            }
        }
        return ids;
    }

    public static List<String> containersNamed(String prefix) throws Exception {
        ItEnvironment.Result r = ItEnvironment.run(List.of(ItEnvironment.dockerBinary(), "ps", "-aq", "--no-trunc", "--filter", "name=" + prefix), 60);
        List<String> ids = new ArrayList<>();
        for (String line : r.out().split("\\R")) {
            if (!line.isBlank()) {
                ids.add(line.strip());
            }
        }
        return ids;
    }

    /** Waits until a container whose name starts with {@code prefix} exists; returns its id, or null on timeout. */
    public static String awaitContainer(String prefix, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < end) {
            List<String> ids = containersNamed(prefix);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
            Thread.sleep(300);
        }
        return null;
    }

    /** Entries of the runner's result zip: "exit-code" and the surefire reports, by entry name. */
    public static Map<String, String> unzip(byte[] zip) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (!e.isDirectory()) {
                    out.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }
}
