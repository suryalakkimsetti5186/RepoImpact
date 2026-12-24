package fixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Runs INSIDE the sandbox and asserts what the sandbox must guarantee. Maven exits 0 only if every property holds, and
 * each property is its own test case in the surefire report.
 */
class SandboxPropertiesTest {

    private static String status(String key) throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith(key + ":")) {
                return line.substring(key.length() + 1).strip();
            }
        }
        return "";
    }

    private static String firstExisting(String... paths) throws IOException {
        for (String p : paths) {
            if (Files.exists(Path.of(p))) {
                return Files.readString(Path.of(p)).strip();
            }
        }
        return null;
    }

    @Test void thereIsNoNetwork() {
        assertThrows(IOException.class, () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("1.1.1.1", 53), 3000);
            }
        });
        assertThrows(UnknownHostException.class, () -> InetAddress.getByName("repo.maven.apache.org"));
    }

    @Test void theRootFilesystemIsReadOnly() {
        assertThrows(IOException.class, () -> Files.writeString(Path.of("/etc/ri-test"), "x"));
        assertThrows(IOException.class, () -> Files.writeString(Path.of("/opt/repoimpact/run-tests.sh"), "#!/bin/sh\necho pwned\n"));
        assertThrows(IOException.class, () -> Files.writeString(Path.of("/m2-cache/ri-test"), "x"));
    }

    @Test void theDockerSocketAndTheHostAreNotVisible() {
        assertFalse(Files.exists(Path.of("/var/run/docker.sock")));
        assertFalse(Files.exists(Path.of("/run/docker.sock")));
        assertFalse(Files.exists(Path.of("/host")));
        for (String name : System.getenv().keySet()) {
            String n = name.toUpperCase();
            assertFalse(n.contains("TOKEN") || n.contains("SECRET") || n.contains("PASSWORD") || n.startsWith("DOCKER_"), "environment leaks " + name);
        }
    }

    @Test void itRunsAsAnUnprivilegedUserWithoutCapabilities() throws Exception {
        assertFalse(status("Uid").startsWith("0"), "must not be root: " + status("Uid"));
        assertEquals("0000000000000000", status("CapEff"));
        assertEquals("0000000000000000", status("CapPrm"));
        assertEquals("1", status("NoNewPrivs"));
    }

    @Test void theResourceLimitsAreSet() throws Exception {
        String pids = firstExisting("/sys/fs/cgroup/pids.max", "/sys/fs/cgroup/pids/pids.max");
        String memory = firstExisting("/sys/fs/cgroup/memory.max", "/sys/fs/cgroup/memory/memory.limit_in_bytes");
        String cpu = firstExisting("/sys/fs/cgroup/cpu.max");
        assertEquals("256", pids);
        assertEquals("2147483648", memory);
        if (cpu != null) {
            assertTrue(cpu.startsWith("200000 100000"), "cpu.max was " + cpu);
        }
    }

    @Test void theProcessLimitIsEnforced() throws Exception {
        List<Thread> threads = new ArrayList<>();
        CountDownLatch stop = new CountDownLatch(1);
        boolean refused = false;
        try {
            for (int i = 0; i < 600; i++) {
                Thread t = new Thread(() -> {
                    try {
                        stop.await();
                    } catch (InterruptedException ignored) {
                        // end
                    }
                });
                t.start();
                threads.add(t);
            }
        } catch (OutOfMemoryError e) {
            refused = true;
        } finally {
            stop.countDown();
        }
        assertTrue(refused, "600 threads were created: the pids limit is not enforced");
    }

    @Test void theWritableAreasAreSizeBounded() throws Exception {
        // /tmp is a 512m tmpfs: asking for more than that must fail instead of filling the host disk.
        Path big = Path.of("/tmp/ri-big");
        byte[] chunk = new byte[1024 * 1024];
        boolean refused = false;
        try (var out = Files.newOutputStream(big)) {
            for (int i = 0; i < 700; i++) {
                out.write(chunk);
            }
        } catch (IOException e) {
            refused = true;
        } finally {
            Files.deleteIfExists(big);
        }
        assertTrue(refused, "700 MB fitted into /tmp");
    }
}
