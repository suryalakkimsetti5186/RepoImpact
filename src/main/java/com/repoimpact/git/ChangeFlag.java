package com.repoimpact.git;

/** Extra facts about a classified change. */
public enum ChangeFlag {
    /** The parameter types changed, so the method id changed. */
    SIGNATURE_CHANGED,
    /** The return type changed. */
    RETURN_TYPE_CHANGED,
    /** The method now lives in a different class (another package, outer class or a renamed class). */
    MOVED_CLASS,
    /** The method's lines were touched but only comments or formatting changed. */
    FORMATTING_ONLY,
    /** The method is in a source file that was added in this commit. */
    FILE_ADDED,
    /** The method was in a source file that was deleted in this commit. */
    FILE_DELETED,
    /** The method stayed in the same class but its source file has a different path. */
    FILE_MOVED,
    /** The method is a constructor. */
    CONSTRUCTOR,
    /** The method is a field initializer or an initializer block. */
    INITIALIZER
}
