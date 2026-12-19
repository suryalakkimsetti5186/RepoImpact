package com.repoimpact.pr;

import java.util.List;

/** The three GitHub operations the report comment needs. Replaceable so the service can be tested without HTTP. */
public interface PullRequestCommentApi {

    /** All comments of the pull request, oldest first. */
    List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException;

    RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException;

    RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException;
}
