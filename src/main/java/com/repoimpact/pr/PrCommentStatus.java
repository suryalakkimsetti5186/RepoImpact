package com.repoimpact.pr;

/** What happened the last time the comment of a pull request was brought up to date. */
public enum PrCommentStatus {
    /** A new comment was created. */
    POSTED,
    /** The existing comment was edited. */
    UPDATED,
    /** The comment already had exactly this text; nothing was sent. */
    UNCHANGED,
    /** The last attempt failed; the previous comment (if any) is untouched. */
    FAILED
}
