package com.repoimpact.metrics;

import java.util.List;
import java.util.Map;

/** Renders families in the Prometheus text exposition format 0.0.4. */
public final class PrometheusFormat {

    public static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    private PrometheusFormat() {
    }

    public static String render(List<Family> families) {
        StringBuilder sb = new StringBuilder();
        for (Family f : families) {
            sb.append("# HELP ").append(f.name()).append(' ').append(escapeHelp(f.help()))
                    .append(" (source: ").append(f.source()).append(")\n");
            sb.append("# TYPE ").append(f.name()).append(' ').append(f.type()).append('\n');
            for (Family.Sample s : f.samples()) {
                sb.append(f.name()).append(s.suffix());
                if (!s.labels().isEmpty()) {
                    sb.append('{');
                    boolean first = true;
                    for (Map.Entry<String, String> e : s.labels().entrySet()) {
                        sb.append(first ? "" : ",").append(e.getKey()).append("=\"").append(escapeValue(e.getValue())).append('"');
                        first = false;
                    }
                    sb.append('}');
                }
                sb.append(' ').append(number(s.value())).append('\n');
            }
        }
        return sb.toString();
    }

    static String number(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }

    static String escapeValue(String v) {
        return v.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"");
    }

    static String escapeHelp(String v) {
        return v.replace("\\", "\\\\").replace("\n", "\\n");
    }
}
