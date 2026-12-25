package com.repoimpact.config;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Scripted outside world for the start-up checks: records every call and never touches a network or a database. */
class FakeProbes implements StartupProbes {

    final Deque<DbResult> dbResults = new ArrayDeque<>();
    DbResult dbDefault = new DbResult(DbKind.OK, "");
    final List<String> dbCalls = new ArrayList<>();
    final List<Long> sleeps = new ArrayList<>();

    final Map<String, HttpResult> http = new HashMap<>();
    final Map<String, IOException> httpFailures = new HashMap<>();
    HttpResult httpDefault = new HttpResult(200, Map.of());
    final List<String> httpCalls = new ArrayList<>();
    final List<String> httpTokens = new ArrayList<>();

    boolean workspaceWritable = true;
    boolean gitAvailable = true;

    @Override
    public DbResult connect(String url, String user, String password) {
        dbCalls.add(url + "|" + user);
        return dbResults.isEmpty() ? dbDefault : dbResults.poll();
    }

    @Override
    public HttpResult get(String url, String bearerToken) throws IOException {
        httpCalls.add(url);
        httpTokens.add(bearerToken);
        IOException failure = httpFailures.get(url);
        if (failure != null) {
            throw failure;
        }
        return http.getOrDefault(url, httpDefault);
    }

    @Override
    public boolean workspaceWritable(String path) {
        return workspaceWritable;
    }

    @Override
    public boolean gitAvailable() {
        return gitAvailable;
    }

    @Override
    public void sleep(long millis) {
        sleeps.add(millis);
    }
}
