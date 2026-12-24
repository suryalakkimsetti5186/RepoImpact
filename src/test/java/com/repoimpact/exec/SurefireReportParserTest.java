package com.repoimpact.exec;

import com.repoimpact.exec.SurefireReportParser.Parsed;
import com.repoimpact.exec.SurefireReportParser.ResultFormatException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.repoimpact.exec.ZipSupport.error;
import static com.repoimpact.exec.ZipSupport.fail;
import static com.repoimpact.exec.ZipSupport.pass;
import static com.repoimpact.exec.ZipSupport.result;
import static com.repoimpact.exec.ZipSupport.skipped;
import static com.repoimpact.exec.ZipSupport.suite;
import static com.repoimpact.exec.ZipSupport.zip;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurefireReportParserTest {

    @Test
    void readsPassFailErrorAndSkip() throws Exception {
        Parsed p = SurefireReportParser.parse(zip(result(1, suite(pass("a.B", "ok"), fail("a.B", "bad", "expected 1"),
                error("a.B", "oops"), skipped("a.B", "later")))));
        assertEquals(Integer.valueOf(1), p.exitCode());
        assertEquals(1, p.reportFiles());
        assertEquals(4, p.cases().size());
        assertEquals(TestOutcome.PASSED, p.cases().get(0).outcome());
        assertEquals(TestOutcome.FAILED, p.cases().get(1).outcome());
        assertEquals("expected 1", p.cases().get(1).failureMessage());
        assertEquals("org.opentest4j.AssertionFailedError", p.cases().get(1).failureType());
        assertTrue(p.cases().get(1).failureExcerpt().contains("stack line 1"));
        assertEquals(500L, p.cases().get(1).durationMillis());
        assertEquals(TestOutcome.ERROR, p.cases().get(2).outcome());
        assertEquals(TestOutcome.SKIPPED, p.cases().get(3).outcome());
    }

    @Test
    void exitCodeOnlyIsAcceptedBecauseABuildCanFailBeforeAnyTest() throws Exception {
        Parsed p = SurefireReportParser.parse(zip(result(1)));
        assertEquals(Integer.valueOf(1), p.exitCode());
        assertEquals(0, p.cases().size());
    }

    @Test
    void emptyOrNonZipResultsAreRefused() {
        assertThrows(ResultFormatException.class, () -> SurefireReportParser.parse(null));
        assertThrows(ResultFormatException.class, () -> SurefireReportParser.parse(new byte[0]));
        assertThrows(ResultFormatException.class, () -> SurefireReportParser.parse("not a zip".getBytes()));
        assertThrows(ResultFormatException.class, () -> SurefireReportParser.parse(zip(Map.of("other.txt", "x"))));
    }

    @Test
    void doctypeAndExternalEntitiesAreRefusedNotResolved() throws Exception {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE s [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<testsuite><testcase classname=\"a.B\" name=\"&x;\"/></testsuite>";
        Parsed p = SurefireReportParser.parse(zip(result(0, xxe)));
        assertEquals(0, p.cases().size());
        assertEquals(0, p.reportFiles());
        assertTrue(p.warnings().stream().anyMatch(w -> w.contains("could not be read")));
        assertFalse(p.cases().toString().contains("root:"));
    }

    @Test
    void billionLaughsStyleExpansionIsRefused() throws Exception {
        String bomb = "<?xml version=\"1.0\"?><!DOCTYPE l [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]>"
                + "<testsuite><testcase classname=\"a.B\" name=\"&b;\"/></testsuite>";
        Parsed p = SurefireReportParser.parse(zip(result(0, bomb)));
        assertEquals(0, p.cases().size());
    }

    @Test
    void unexpectedEntryNamesAreIgnoredIncludingPathTricks() throws Exception {
        Map<String, String> m = new LinkedHashMap<>(result(0, suite(pass("a.B", "ok"))));
        m.put("reports/../../etc/evil.xml", suite(pass("x.Y", "evil")));
        m.put("/abs/TEST.xml", suite(pass("x.Y", "evil")));
        m.put("reports/sub/dir.xml", suite(pass("x.Y", "evil")));
        m.put("notes.txt", "hi");
        Parsed p = SurefireReportParser.parse(zip(m));
        assertEquals(1, p.cases().size());
        assertEquals("a.B", p.cases().get(0).className());
        assertEquals(4, p.warnings().size());
    }

    @Test
    void oversizedEntriesAreSkippedNotLoaded() throws Exception {
        String big = suite(pass("a.B", "ok")) + " ".repeat((int) SurefireReportParser.MAX_ENTRY_BYTES + 10);
        Map<String, String> m = new LinkedHashMap<>(result(0, suite(pass("c.D", "fine"))));
        m.put("reports/9-TEST-big.xml", big);
        Parsed p = SurefireReportParser.parse(zip(m));
        assertEquals(1, p.cases().size());
        assertTrue(p.warnings().stream().anyMatch(w -> w.contains("oversized")));
    }

    @Test
    void tooManyEntriesStopTheRead() throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("exit-code", "0");
        for (int i = 0; i < SurefireReportParser.MAX_ENTRIES + 20; i++) {
            m.put("reports/" + i + "-TEST-x.xml", suite());
        }
        Parsed p = SurefireReportParser.parse(zip(m));
        assertTrue(p.warnings().stream().anyMatch(w -> w.contains("more than")));
        assertTrue(p.reportFiles() <= SurefireReportParser.MAX_ENTRIES);
    }

    @Test
    void failureTextIsBoundedAndControlCharactersAreRemoved() throws Exception {
        String longMessage = "x".repeat(5000);
        String xml = suite("<testcase classname=\"a.B\" name=\"t\"><failure message=\"" + longMessage + "\">"
                + "y".repeat(9000) + "</failure></testcase>");
        Parsed p = SurefireReportParser.parse(zip(result(1, xml)));
        assertEquals(1000, p.cases().get(0).failureMessage().length());
        assertEquals(4000, p.cases().get(0).failureExcerpt().length());
        assertEquals("a b", SurefireReportParser.clean("a\u0007b", 10));
    }

    @Test
    void errorWinsOverSkippedInsideOneTestcase() throws Exception {
        String xml = suite("<testcase classname=\"a.B\" name=\"t\"><skipped/><error message=\"m\" type=\"T\">x</error></testcase>");
        assertEquals(TestOutcome.ERROR, SurefireReportParser.parse(zip(result(1, xml))).cases().get(0).outcome());
    }

    @Test
    void brokenXmlIsReportedAsUnreadableNotAsPassing() throws Exception {
        Parsed p = SurefireReportParser.parse(zip(result(0, "<testsuite><testcase classname=\"a.B\" name=\"t\"", suite(pass("c.D", "ok")))));
        assertEquals(1, p.cases().size());
        assertEquals(1, p.reportFiles());
        assertTrue(p.warnings().stream().anyMatch(w -> w.contains("could not be read")));
    }

    @Test
    void unreadableExitCodeBecomesNull() throws Exception {
        Map<String, String> m = new LinkedHashMap<>(result(0, suite(pass("a.B", "ok"))));
        m.put("exit-code", "not a number");
        assertNull(SurefireReportParser.parse(zip(m)).exitCode());
    }
}
