package com.repoimpact.eval;

/** Where a method or constructor starts: file path relative to the analyzed root, and 1-based line. */
public record Site(String file, int line) {

    String key() {
        return file + ":" + line;
    }
}
