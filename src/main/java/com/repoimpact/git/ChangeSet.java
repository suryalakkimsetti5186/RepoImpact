package com.repoimpact.git;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What changed between two revisions.
 *
 * @param changedFiles     every file in the diff, Java or not
 * @param methods          methods added, modified or deleted
 * @param nonMethodChanges changed Java lines outside any method
 * @param warnings         files that could not be analysed
 */
public record ChangeSet(
        List<String> changedFiles,
        List<ChangedMethod> methods,
        List<NonMethodChange> nonMethodChanges,
        List<String> warnings) {

    public Set<String> methodIds(ChangeType... types) {
        Set<ChangeType> wanted = Set.of(types);
        return methods.stream()
                .filter(m -> wanted.contains(m.type()))
                .map(ChangedMethod::methodId)
                .collect(Collectors.toSet());
    }
}
