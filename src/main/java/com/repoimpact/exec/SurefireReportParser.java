package com.repoimpact.exec;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads the runner's result zip. Everything in it was written by the code under test, so it is treated as hostile input:
 * bounded entry count and sizes (zip bombs), no DTDs or external entities (XXE), only flat names under {@code reports/}.
 *
 * <p>Zip layout: {@code exit-code} (the Maven exit status as text) and {@code reports/<n>-TEST-*.xml}.
 */
public final class SurefireReportParser {

    public static final int MAX_ENTRIES = 5000;
    public static final long MAX_ENTRY_BYTES = 5_000_000L;
    public static final long MAX_TOTAL_BYTES = 60_000_000L;
    static final int MAX_MESSAGE = 1000;
    static final int MAX_EXCERPT = 4000;

    /** One {@code <testcase>} of a report. */
    public record CaseResult(String className, String name, TestOutcome outcome, long durationMillis,
                             String failureType, String failureMessage, String failureExcerpt) {
    }

    /**
     * @param exitCode    Maven's exit status as reported by the runner, null if missing or unreadable
     * @param reportFiles number of report files that were read
     */
    public record Parsed(Integer exitCode, List<CaseResult> cases, int reportFiles, List<String> warnings) {
    }

    /** The zip itself is unusable. */
    public static class ResultFormatException extends Exception {
        public ResultFormatException(String message) {
            super(message);
        }
    }

    private SurefireReportParser() {
    }

    public static Parsed parse(byte[] zip) throws ResultFormatException {
        if (zip == null || zip.length == 0) {
            throw new ResultFormatException("empty result");
        }
        Integer exit = null;
        List<CaseResult> cases = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int files = 0;
        int entries = 0;
        long total = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) {
                    warnings.add("result has more than " + MAX_ENTRIES + " entries; the rest was ignored");
                    break;
                }
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                boolean isExit = name.equals("exit-code");
                boolean isReport = name.startsWith("reports/") && name.endsWith(".xml") && name.indexOf('/', 8) < 0
                        && !name.contains("..") && !name.contains("\\");
                if (!isExit && !isReport) {
                    warnings.add("ignored unexpected result entry");
                    continue;
                }
                byte[] data = readLimited(in, isExit ? 32 : MAX_ENTRY_BYTES);
                if (data == null) {
                    warnings.add("ignored an oversized result entry");
                    continue;
                }
                total += data.length;
                if (total > MAX_TOTAL_BYTES) {
                    warnings.add("result is larger than " + MAX_TOTAL_BYTES + " bytes; the rest was ignored");
                    break;
                }
                if (isExit) {
                    exit = parseExit(new String(data, StandardCharsets.UTF_8));
                } else if (readReport(data, cases)) {
                    files++;
                } else {
                    warnings.add("a report file could not be read");
                }
            }
        } catch (IOException e) {
            throw new ResultFormatException("result is not a readable zip");
        }
        if (exit == null && files == 0 && cases.isEmpty()) {
            throw new ResultFormatException("result has neither an exit code nor reports");
        }
        return new Parsed(exit, List.copyOf(cases), files, List.copyOf(warnings));
    }

    private static Integer parseExit(String text) {
        try {
            return Integer.valueOf(text.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static byte[] readLimited(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long read = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            read += n;
            if (read > limit) {
                return null;
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static boolean readReport(byte[] xml, List<CaseResult> out) {
        try {
            DocumentBuilder builder = factory().newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            Document doc = builder.parse(new ByteArrayInputStream(xml));
            NodeList cases = doc.getElementsByTagName("testcase");
            for (int i = 0; i < cases.getLength(); i++) {
                out.add(toCase((Element) cases.item(i)));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static DocumentBuilderFactory factory() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return f;
    }

    private static CaseResult toCase(Element testcase) {
        String cls = clean(testcase.getAttribute("classname"), 500);
        String name = clean(testcase.getAttribute("name"), 500);
        long millis = 0;
        try {
            millis = Math.max(0, Math.round(Double.parseDouble(testcase.getAttribute("time")) * 1000));
        } catch (NumberFormatException ignored) {
            // no or unreadable time
        }
        TestOutcome outcome = TestOutcome.PASSED;
        String type = null;
        String message = null;
        String excerpt = null;
        for (Node n = testcase.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element child)) {
                continue;
            }
            String tag = child.getTagName();
            TestOutcome found = switch (tag) {
                case "failure" -> TestOutcome.FAILED;
                case "error" -> TestOutcome.ERROR;
                case "skipped" -> TestOutcome.SKIPPED;
                default -> null;
            };
            if (found != null && (outcome == TestOutcome.PASSED || found == TestOutcome.ERROR)) {
                outcome = found;
                type = clean(child.getAttribute("type"), 300);
                message = clean(child.getAttribute("message"), MAX_MESSAGE);
                String text = child.getTextContent();
                excerpt = text == null || text.isBlank() ? null : clean(text.strip(), MAX_EXCERPT);
            }
        }
        return new CaseResult(cls, name, outcome, millis, empty(type), empty(message), excerpt);
    }

    private static String empty(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    /** Trims, bounds the length and replaces control characters (a report is untrusted text). */
    static String clean(String s, int max) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(Math.min(s.length(), max));
        for (int i = 0; i < s.length() && b.length() < max; i++) {
            char c = s.charAt(i);
            b.append(c == '\n' || c == '\t' || c >= ' ' && c != 0x7f ? c : ' ');
        }
        return b.toString();
    }
}
