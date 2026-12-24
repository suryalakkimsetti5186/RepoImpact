package com.repoimpact.exec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TreeZipperTest {

    @TempDir
    Path root;

    private void file(String rel, String content) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private List<String> names(byte[] zip) throws Exception {
        List<String> n = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e = z.getNextEntry(); e != null; e = z.getNextEntry()) {
                n.add(e.getName());
            }
        }
        return n;
    }

    private byte[] zipOf(List<Path> files) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TreeZipper.write(root, files, out);
        return out.toByteArray();
    }

    @Test
    void regularFilesAreKeptWithRelativeForwardSlashNames() throws Exception {
        file("pom.xml", "<project/>");
        file("src/test/java/a/BTest.java", "class BTest {}");
        List<String> n = names(zipOf(TreeZipper.collect(root, 100, 1_000_000)));
        assertTrue(n.contains("pom.xml"));
        assertTrue(n.contains("src/test/java/a/BTest.java"));
    }

    @Test
    void gitDirectoryIsNeverSent() throws Exception {
        file("pom.xml", "x");
        file(".git/config", "[remote] token=secret");
        file("module/.git/HEAD", "ref");
        List<String> n = names(zipOf(TreeZipper.collect(root, 100, 1_000_000)));
        assertEquals(List.of("pom.xml"), n);
    }

    @Test
    void symlinksAreNeverFollowedOrSent() throws Exception {
        file("pom.xml", "x");
        Path outside = Files.createTempFile("outside", ".txt");
        try {
            Files.createSymbolicLink(root.resolve("link.txt"), outside);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            assumeTrue(false, "symlinks not available here");
        }
        try {
            List<String> n = names(zipOf(TreeZipper.collect(root, 100, 1_000_000)));
            assertFalse(n.contains("link.txt"));
            assertTrue(n.contains("pom.xml"));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void tooManyFilesAreRefused() throws Exception {
        for (int i = 0; i < 6; i++) {
            file("f" + i + ".txt", "x");
        }
        assertThrows(TreeTooLargeException.class, () -> TreeZipper.collect(root, 5, 1_000_000));
    }

    @Test
    void tooManyBytesAreRefused() throws Exception {
        file("a.bin", "x".repeat(600));
        file("b.bin", "x".repeat(600));
        assertThrows(TreeTooLargeException.class, () -> TreeZipper.collect(root, 100, 1000));
    }
}
