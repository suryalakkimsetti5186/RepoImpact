package com.repoimpact.pr;

/** A comment on a pull request as GitHub returns it. {@code body} may be null if GitHub sent none. */
public record RemoteComment(long id, String body, String htmlUrl) {
}
