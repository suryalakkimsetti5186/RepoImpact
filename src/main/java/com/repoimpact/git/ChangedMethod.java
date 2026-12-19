package com.repoimpact.git;

/**
 * A method that was added, modified or deleted by a change.
 *
 * @param startLine first line of the method: in the new file, or in the old file for deleted methods
 * @param endLine   last line, same file as {@code startLine}
 */
public record ChangedMethod(
        String methodId,
        String className,
        String file,
        ChangeType type,
        int startLine,
        int endLine) {
}
