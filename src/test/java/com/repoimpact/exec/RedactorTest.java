package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedactorTest {

    private final Redactor redactor = new Redactor();

    @Test
    void nullAndEmptyPassThrough() {
        assertNull(redactor.redact(null));
        assertEquals("", redactor.redact(""));
    }

    @Test
    void githubTokensAreMasked() {
        String out = redactor.redact("clone https with ghp_abcdefghijklmnopqrstuvwxyz0123456789 and github_pat_11AAAAAAAAAAAAAAAAAAAA_bbbbbbbbbbbb");
        assertFalse(out.contains("ghp_"));
        assertFalse(out.contains("github_pat_"));
        assertTrue(out.contains(Redactor.MASK));
    }

    @Test
    void authorizationHeadersAndBearerTokensAreMasked() {
        assertEquals("Authorization: " + Redactor.MASK, redactor.redact("Authorization: Bearer abc.def-ghi123456"));
        assertEquals("Authorization: " + Redactor.MASK, redactor.redact("Authorization: Basic dXNlcjpwYXNz"));
        assertFalse(redactor.redact("sent header bearer abcdefghijkl1234").contains("abcdefghijkl1234"));
    }

    @Test
    void keyValueSecretsKeepTheKeyAndLoseTheValue() {
        assertEquals("db.password=" + Redactor.MASK, redactor.redact("db.password=hunter2"));
        assertEquals("API_KEY: " + Redactor.MASK, redactor.redact("API_KEY: s3cr3t-value"));
        assertEquals("client_secret=" + Redactor.MASK + " next", redactor.redact("client_secret=abc123 next"));
        assertEquals("GITHUB_TOKEN=" + Redactor.MASK, redactor.redact("GITHUB_TOKEN=whatever"));
    }

    @Test
    void credentialsInsideUrlsAreMasked() {
        String out = redactor.redact("fetching https://user:pw123@example.com/repo.git and http://tok@host/x");
        assertFalse(out.contains("pw123"));
        assertFalse(out.contains("tok@"));
        assertTrue(out.contains("https://" + Redactor.MASK + "@example.com/repo.git"));
    }

    @Test
    void privateKeyBlocksAreMasked() {
        String out = redactor.redact("before\n-----BEGIN RSA PRIVATE KEY-----\nMIIabc\ndef\n-----END RSA PRIVATE KEY-----\nafter");
        assertFalse(out.contains("MIIabc"));
        assertTrue(out.contains("before"));
        assertTrue(out.contains("after"));
    }

    @Test
    void cloudAndJwtTokensAreMasked() {
        assertFalse(redactor.redact("key AKIAABCDEFGHIJKLMNOP end").contains("AKIAABCDEFGHIJKLMNOP"));
        assertFalse(redactor.redact("jwt eyJhbGciOiJIUzI1.eyJzdWIiOiIxMjM0.SflKxwRJSMeKKF2QT4 end").contains("eyJzdWIi"));
    }

    @Test
    void configuredSecretValuesAreMaskedEverywhereAndShortOnesAreIgnored() {
        Redactor r = new Redactor(java.util.Arrays.asList("my-webhook-secret-value", "abc", null));
        assertEquals("x " + Redactor.MASK + " y " + Redactor.MASK, r.redact("x my-webhook-secret-value y my-webhook-secret-value"));
        assertEquals("abc stays", r.redact("abc stays"));
    }

    @Test
    void ordinaryBuildOutputIsLeftAlone() {
        String text = "[INFO] Tests run: 5, Failures: 1\n[ERROR] OrderTest.totals:42 expected:<10> but was:<12>";
        assertEquals(text, redactor.redact(text));
    }
}
