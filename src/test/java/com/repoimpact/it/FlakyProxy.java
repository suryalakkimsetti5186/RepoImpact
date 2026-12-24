package com.repoimpact.it;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A TCP proxy between an application and MySQL that the test can cut and restore, to simulate a database connection
 * interruption without needing control over the MySQL server (it works with Testcontainers and with an external server).
 */
public final class FlakyProxy implements AutoCloseable {

    private final String targetHost;
    private final int targetPort;
    private final ServerSocket server;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean up = true;
    private volatile boolean closed;

    public FlakyProxy(String targetHost, int targetPort) throws IOException {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::accept, "flaky-proxy-accept");
        t.setDaemon(true);
        t.start();
    }

    /** The JDBC url the application should use instead of {@code realUrl}. */
    public static FlakyProxy forJdbcUrl(String realUrl) throws IOException {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^jdbc:mysql://([^:/]+)(?::(\\d+))?/").matcher(realUrl);
        if (!m.find()) {
            throw new IllegalArgumentException("not a jdbc:mysql url");
        }
        return new FlakyProxy(m.group(1), m.group(2) == null ? 3306 : Integer.parseInt(m.group(2)));
    }

    public String proxiedUrl(String realUrl) {
        return realUrl.replaceFirst("^jdbc:mysql://[^/]+/", "jdbc:mysql://127.0.0.1:" + server.getLocalPort() + "/");
    }

    /** Drops every connection and refuses new ones until {@link #restore()}. */
    public void sever() {
        up = false;
        for (Socket s : open) {
            closeQuietly(s);
        }
        open.clear();
    }

    public void restore() {
        up = true;
    }

    private void accept() {
        while (!closed) {
            try {
                Socket client = server.accept();
                if (!up) {
                    closeQuietly(client);
                    continue;
                }
                Socket upstream;
                try {
                    upstream = new Socket(targetHost, targetPort);
                } catch (IOException e) {
                    closeQuietly(client);
                    continue;
                }
                open.add(client);
                open.add(upstream);
                pump(client, upstream);
                pump(upstream, client);
            } catch (IOException e) {
                if (closed) {
                    return;
                }
            }
        }
    }

    private void pump(Socket from, Socket to) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[16 * 1024];
            try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            } catch (IOException ignored) {
                // a cut connection ends the pump
            } finally {
                closeQuietly(from);
                closeQuietly(to);
                open.remove(from);
                open.remove(to);
            }
        }, "flaky-proxy-pump");
        t.setDaemon(true);
        t.start();
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        sever();
        server.close();
    }
}
