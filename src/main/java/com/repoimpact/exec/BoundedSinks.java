package com.repoimpact.exec;

import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Memory-bounded collectors for what a sandbox writes: the first N bytes, or the last N bytes. */
final class BoundedSinks {

    private BoundedSinks() {
    }

    interface Sink {
        void accept(byte[] buffer, int length);
    }

    /** Keeps the first {@code limit} bytes and remembers that more arrived. */
    static final class Head implements Sink {
        private final byte[] data;
        private int size;
        private boolean overflow;

        Head(int limit) {
            data = new byte[limit];
        }

        @Override
        public synchronized void accept(byte[] buffer, int length) {
            int room = data.length - size;
            int take = Math.min(room, length);
            System.arraycopy(buffer, 0, data, size, take);
            size += take;
            if (take < length) {
                overflow = true;
            }
        }

        synchronized byte[] bytes() {
            return java.util.Arrays.copyOf(data, size);
        }

        synchronized boolean overflowed() {
            return overflow;
        }
    }

    /** Keeps the last {@code limit} bytes (a ring buffer). */
    static final class Tail implements Sink {
        private final byte[] ring;
        private long total;

        Tail(int limit) {
            ring = new byte[limit];
        }

        @Override
        public synchronized void accept(byte[] buffer, int length) {
            for (int i = 0; i < length; i++) {
                ring[(int) (total % ring.length)] = buffer[i];
                total++;
            }
        }

        synchronized String text() {
            int n = (int) Math.min(total, ring.length);
            byte[] out = new byte[n];
            long start = total - n;
            for (int i = 0; i < n; i++) {
                out[i] = ring[(int) ((start + i) % ring.length)];
            }
            return new String(out, StandardCharsets.UTF_8);
        }

        synchronized boolean truncated() {
            return total > ring.length;
        }
    }

    /** Reads a stream to its end on a daemon thread, feeding the sink. */
    static Thread drain(InputStream in, Sink sink, String name) {
        Thread t = new Thread(() -> {
            byte[] buffer = new byte[8192];
            try {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    sink.accept(buffer, n);
                }
            } catch (IOException ignored) {
                // the process is gone
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
