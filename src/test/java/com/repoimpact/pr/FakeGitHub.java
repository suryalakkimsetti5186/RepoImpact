package com.repoimpact.pr;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/** A local HTTP server that plays GitHub's comments API from a script. It proves nothing about the real GitHub. */
final class FakeGitHub implements AutoCloseable {

    record Reply(int status, Map<String, String> headers, String body, long delayMillis) {
    }

    record Seen(String method, String pathAndQuery, Map<String, String> headers, String body) {
    }

    private final HttpServer server;
    private final Deque<Reply> script = new ArrayDeque<>();
    final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private Reply fallback = new Reply(500, Map.of(), "{\"message\":\"nothing scripted\"}", 0);

    FakeGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int port() {
        return server.getAddress().getPort();
    }

    FakeGitHub reply(int status, String body) {
        return reply(new Reply(status, Map.of(), body, 0));
    }

    FakeGitHub reply(int status, Map<String, String> headers, String body) {
        return reply(new Reply(status, headers, body, 0));
    }

    synchronized FakeGitHub reply(Reply r) {
        script.add(r);
        return this;
    }

    synchronized FakeGitHub always(Reply r) {
        fallback = r;
        return this;
    }

    private synchronized Reply next() {
        Reply r = script.poll();
        return r != null ? r : fallback;
    }

    private void handle(HttpExchange ex) throws IOException {
        byte[] in = ex.getRequestBody().readAllBytes();
        Map<String, String> headers = new java.util.HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), String.join(",", v)));
        String pathAndQuery = ex.getRequestURI().getRawPath()
                + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
        seen.add(new Seen(ex.getRequestMethod(), pathAndQuery, headers, new String(in, StandardCharsets.UTF_8)));
        Reply r = next();
        if (r.delayMillis() > 0) {
            try {
                Thread.sleep(r.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        r.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
        ex.getResponseHeaders().add("Content-Type", "application/json");
        byte[] out = r.body().getBytes(StandardCharsets.UTF_8);
        try {
            ex.sendResponseHeaders(r.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
        } catch (IOException ignored) {
            // the client gave up (timeout test)
        } finally {
            ex.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    static String comment(long id, String body) {
        return "{\"id\":" + id + ",\"body\":" + quote(body) + ",\"html_url\":\"https://example.test/c/" + id + "\"}";
    }

    static String comments(int count, long firstId) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append(comment(firstId + i, "c" + (firstId + i)));
        }
        return b.append(']').toString();
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
