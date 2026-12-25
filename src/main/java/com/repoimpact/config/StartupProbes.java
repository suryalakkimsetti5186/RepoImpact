package com.repoimpact.config;

import java.io.IOException;
import java.util.Map;

/** What the start-up checks touch outside the process. Real implementation: {@link SystemProbes}; tests use fakes. */
public interface StartupProbes {

    enum DbKind { OK, UNREACHABLE, AUTH_FAILED, UNKNOWN_DATABASE, DRIVER_MISSING, OTHER }

    /** Outcome of a database connection attempt. {@code detail} is a safe short text (SQL state and code), never a URL. */
    record DbResult(DbKind kind, String detail) {
        public boolean ok() {
            return kind == DbKind.OK;
        }
    }

    /** HTTP status and the response headers (names in lower case) of a GitHub API call. */
    record HttpResult(int status, Map<String, String> headers) {
        public String header(String name) {
            return headers.get(name.toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** Never throws: every failure is a {@link DbKind}. */
    DbResult connect(String url, String user, String password);

    /** GET with a bearer token; throws only when no HTTP response came back at all. */
    HttpResult get(String url, String bearerToken) throws IOException;

    boolean workspaceWritable(String path);

    boolean gitAvailable();

    void sleep(long millis);
}
