package com.repoimpact.git;

/** Inclusive range of 1-based line numbers. */
public record LineRange(int start, int end) {

    public boolean overlaps(int otherStart, int otherEnd) {
        return start <= otherEnd && otherStart <= end;
    }

    public boolean contains(int line) {
        return line >= start && line <= end;
    }
}
