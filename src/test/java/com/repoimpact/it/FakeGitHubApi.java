package com.repoimpact.it;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A stateful stand-in for the GitHub REST API's pull request comment endpoints, with fault injection. It listens on
 * loopback only, keeps the comments of each pull request in memory, records every request, and checks the bearer token.
 */
public final class FakeGitHubApi implements AutoCloseable {

    /** One scripted fault, consumed by the next request that reaches the API (any method). */
    public record Fault(int status, Map<String, String> headers, String body, boolean dropConnection, long delayMillis) {
        public static Fault status(int status, String body) {
            return new Fault(status, Map.of(), body, false, 0);
        }

        public static Fault rateLimited(long retryAfterSeconds) {
            return new Fault(429, Map.of("Retry-After", String.valueOf(retryAfterSeconds), "x-ratelimit-remaining", "0"),
                    "{\"message\":\"API rate limit exceeded\"}", false, 0);
        }

        public static Fault drop() {
            return new Fault(0, Map.of(), "", true, 0);
        }
    }

    public record Request(String method, String path, String authorization, String body) {
    }

    private static final Pattern LIST = Pattern.compile("^/repos/([^/]+/[^/]+)/issues/(\\d+)/comments(?:\\?.*)?$");
    private static final Pattern ONE = Pattern.compile("^/repos/([^/]+/[^/]+)/issues/comments/(\\d+)$");

    private final HttpServer server;
    private final String expectedToken;
    private final List<Request> requests = new ArrayList<>();
    private final Map<String, List<long[]>> idsByPr = new LinkedHashMap<>();
    private final Map<Long, String> bodies = new LinkedHashMap<>();
    private final Deque<Fault> faults = new ArrayDeque<>();
    private volatile Fault persistent;
    private long nextId = 5000;

    public FakeGitHubApi(String expectedToken) throws IOException {
        this.expectedToken = expectedToken;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public synchronized void failNext(Fault... fs) {
        faults.addAll(List.of(fs));
    }

    /** Every request fails like this until {@link #clearFaults()}. */
    public void failAlways(Fault f) {
        persistent = f;
    }

    public synchronized void clearFaults() {
        persistent = null;
        faults.clear();
    }

    /** A comment that someone else wrote and that is not ours, to prove it is never edited. */
    public synchronized long addForeignComment(String repo, int pr, String body) {
        long id = nextId++;
        idsByPr.computeIfAbsent(repo + "#" + pr, k -> new ArrayList<>()).add(new long[] {id});
        bodies.put(id, body);
        return id;
    }

    public synchronized List<Request> requests() {
        return List.copyOf(requests);
    }

    public synchronized long writes() {
        return requests.stream().filter(r -> !r.method().equals("GET")).count();
    }

    public synchronized List<String> commentBodies(String repo, int pr) {
        List<String> out = new ArrayList<>();
        for (long[] id : idsByPr.getOrDefault(repo + "#" + pr, List.of())) {
            out.add(bodies.get(id[0]));
        }
        return out;
    }

    public synchronized long commentId(String repo, int pr, int index) {
        return idsByPr.get(repo + "#" + pr).get(index)[0];
    }

    private void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        Fault fault;
        synchronized (this) {
            requests.add(new Request(ex.getRequestMethod(), path, auth, body));
            fault = faults.poll();
            if (fault == null) {
                fault = persistent;
            }
        }
        if (fault != null) {
            if (fault.delayMillis() > 0) {
                try {
                    Thread.sleep(fault.delayMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (fault.dropConnection()) {
                ex.close(); // no answer at all
                return;
            }
            fault.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
            send(ex, fault.status(), fault.body());
            return;
        }
        if (!("Bearer " + expectedToken).equals(auth)) {
            send(ex, 401, "{\"message\":\"Bad credentials\"}");
            return;
        }
        Matcher list = LIST.matcher(path);
        Matcher one = ONE.matcher(path);
        synchronized (this) {
            if (list.matches() && ex.getRequestMethod().equals("GET")) {
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                for (long[] id : idsByPr.getOrDefault(list.group(1) + "#" + list.group(2), List.of())) {
                    sb.append(first ? "" : ",").append(json(id[0], bodies.get(id[0]), list.group(1)));
                    first = false;
                }
                send(ex, 200, sb.append("]").toString());
            } else if (list.matches() && ex.getRequestMethod().equals("POST")) {
                long id = nextId++;
                idsByPr.computeIfAbsent(list.group(1) + "#" + list.group(2), k -> new ArrayList<>()).add(new long[] {id});
                bodies.put(id, bodyOf(body));
                send(ex, 201, json(id, bodies.get(id), list.group(1)));
            } else if (one.matches() && ex.getRequestMethod().equals("PATCH")) {
                long id = Long.parseLong(one.group(2));
                if (!bodies.containsKey(id)) {
                    send(ex, 404, "{\"message\":\"Not Found\"}");
                } else {
                    bodies.put(id, bodyOf(body));
                    send(ex, 200, json(id, bodies.get(id), one.group(1)));
                }
            } else {
                send(ex, 404, "{\"message\":\"Not Found\"}");
            }
        }
    }

    private static String bodyOf(String requestJson) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(requestJson).path("body").asText();
        } catch (IOException e) {
            return "";
        }
    }

    private static String json(long id, String body, String repo) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    Map.of("id", id, "body", body, "html_url", "https://github.example/" + repo + "/comments/" + id));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
