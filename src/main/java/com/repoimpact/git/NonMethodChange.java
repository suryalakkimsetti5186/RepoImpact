package com.repoimpact.git;

/**
 * Changed lines in a Java file that are not inside any method: fields, imports, class declarations,
 * comments between methods. They can affect many methods, so they are reported instead of dropped.
 * Line numbers refer to the new file, or the old file when lines were only deleted.
 */
public record NonMethodChange(String file, int startLine, int endLine) {
}
