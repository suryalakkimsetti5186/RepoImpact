package com.repoimpact.git;

import java.util.List;

/**
 * @param changes  every method of every changed Java file, classified
 * @param warnings files that could not be read or parsed (their methods are not classified)
 */
public record MethodChangeReport(List<MethodChange> changes, List<String> warnings) {

    public List<MethodChange> ofType(MethodChangeType type) {
        return changes.stream().filter(c -> c.type() == type).toList();
    }
}
