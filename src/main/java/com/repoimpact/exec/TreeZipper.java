package com.repoimpact.exec;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Packs the exported source tree into a zip stream for the sandbox. Only regular files are sent: symbolic links (which could
 * point at files of the RepoImpact host), devices and a {@code .git} folder are left out.
 */
public final class TreeZipper {

    private TreeZipper() {
    }

    /** Lists the files that would be sent and checks the limits. */
    public static List<Path> collect(Path root, int maxFiles, long maxBytes) throws IOException {
        List<Path> files = new ArrayList<>();
        long[] total = {0};
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(root) && dir.getFileName().toString().equals(".git")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return attrs.isSymbolicLink() ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    return FileVisitResult.CONTINUE;
                }
                if (files.size() + 1 > maxFiles) {
                    throw new TreeTooLargeException("source tree has more than " + maxFiles + " files");
                }
                total[0] += attrs.size();
                if (total[0] > maxBytes) {
                    throw new TreeTooLargeException("source tree is larger than " + maxBytes + " bytes");
                }
                files.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    /** Writes {@code files} (from {@link #collect}) as a zip; entry names are relative with forward slashes. */
    public static void write(Path root, List<Path> files, OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Path file : files) {
                String name = root.relativize(file).toString().replace('\\', '/');
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(0L);
                zip.putNextEntry(entry);
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }
}
