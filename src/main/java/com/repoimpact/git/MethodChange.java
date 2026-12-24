package com.repoimpact.git;

import java.util.Set;

/**
 * One method's fate between two commits.
 *
 * @param type             the classification
 * @param oldId            id in the old commit (null for ADDED)
 * @param newId            id in the new commit (null for DELETED); differs from oldId for RENAMED and for signature changes
 * @param oldFile          source file in the old commit (null for ADDED)
 * @param newFile          source file in the new commit (null for DELETED)
 * @param startLine        first line, in the new file (old file for DELETED)
 * @param endLine          last line, in the new file (old file for DELETED)
 * @param similarity       0..1 body similarity between old and new code; 1 for UNCHANGED, 0 when there is no counterpart
 * @param renameConfidence set for RENAMED, otherwise null
 * @param flags            extra facts about the change
 * @param oldRevision      the revision the old side was read from
 * @param newRevision      the revision the new side was read from
 */
public record MethodChange(MethodChangeType type, String oldId, String newId, String oldFile, String newFile,
                           int startLine, int endLine, double similarity, RenameConfidence renameConfidence,
                           Set<ChangeFlag> flags, String oldRevision, String newRevision) {

    /** The id to use when asking "what is this method called now" (the new id, or the old one for deletions). */
    public String currentId() {
        return newId != null ? newId : oldId;
    }
}
