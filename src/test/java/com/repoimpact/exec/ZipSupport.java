package com.repoimpact.exec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds result zips the way the runner script does (and hostile variants of them). */
final class ZipSupport {

    private ZipSupport() {
    }

    static byte[] zip(Map<String, String> entries) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bytes)) {
                for (Map.Entry<String, String> e : entries.entrySet()) {
                    z.putNextEntry(new ZipEntry(e.getKey()));
                    z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                    z.closeEntry();
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, String> result(int exit, String... reports) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("exit-code", Integer.toString(exit));
        for (int i = 0; i < reports.length; i++) {
            m.put("reports/" + (i + 1) + "-TEST-x.xml", reports[i]);
        }
        return m;
    }

    static String suite(String... cases) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><testsuite name=\"s\">" + String.join("", cases) + "</testsuite>";
    }

    static String pass(String cls, String name) {
        return "<testcase classname=\"" + cls + "\" name=\"" + name + "\" time=\"0.25\"/>";
    }

    static String fail(String cls, String name, String message) {
        return "<testcase classname=\"" + cls + "\" name=\"" + name + "\" time=\"0.5\"><failure message=\"" + message
                + "\" type=\"org.opentest4j.AssertionFailedError\">stack line 1\nstack line 2</failure></testcase>";
    }

    static String error(String cls, String name) {
        return "<testcase classname=\"" + cls + "\" name=\"" + name + "\" time=\"0.1\"><error message=\"boom\" type=\"java.lang.IllegalStateException\">trace</error></testcase>";
    }

    static String skipped(String cls, String name) {
        return "<testcase classname=\"" + cls + "\" name=\"" + name + "\" time=\"0\"><skipped/></testcase>";
    }
}
