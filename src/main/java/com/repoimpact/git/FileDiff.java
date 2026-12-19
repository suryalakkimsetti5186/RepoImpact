package com.repoimpact.git;

import java.util.List;

/**
 * Changes to one file between two revisions.
 *
 * @param path   path relative to the repository root (the new path)
 * @param status whether the file was added, modified or deleted
 * @param hunks  changed regions, in file order
 */
public record FileDiff(String path, ChangeType status, List<Hunk> hunks) {

    /**
     * One changed region. {@code removed} uses line numbers of the old file and {@code added} those
     * of the new file. Either is null when that side has no lines (pure insertion or pure deletion).
     */
    public record Hunk(LineRange removed, LineRange added) {
    }
}
