package com.repoimpact.git;

/** How sure the classifier is that a deleted and an added method are the same method renamed or moved. */
public enum RenameConfidence {
    /** Nearly identical code and a unique match. */
    HIGH,
    /** Similar code and a unique match. */
    MEDIUM
}
