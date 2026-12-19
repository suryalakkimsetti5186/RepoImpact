package com.repoimpact.github;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebhookSignatureTest {

    private static final byte[] BODY = "{\"zen\":\"Keep it logically awesome.\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void matchesTheExampleFromGitHubsDocumentation() {
        byte[] payload = "Hello, World!".getBytes(StandardCharsets.UTF_8);
        String header = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";
        assertTrue(WebhookSignature.verify("It's a Secret to Everybody", payload, header));
    }

    @Test
    void acceptsASignatureMadeWithTheSameSecret() {
        assertTrue(WebhookSignature.verify("s3cret", BODY, WebhookSignature.sign("s3cret", BODY)));
    }

    @Test
    void rejectsAWrongSecret() {
        assertFalse(WebhookSignature.verify("s3cret", BODY, WebhookSignature.sign("other", BODY)));
    }

    @Test
    void rejectsATamperedBody() {
        String header = WebhookSignature.sign("s3cret", BODY);
        byte[] changed = "{\"zen\":\"Keep it logically awesome!\"}".getBytes(StandardCharsets.UTF_8);
        assertFalse(WebhookSignature.verify("s3cret", changed, header));
    }

    @Test
    void rejectsMissingOrMalformedHeaders() {
        String valid = WebhookSignature.sign("s3cret", BODY);
        assertFalse(WebhookSignature.verify("s3cret", BODY, null));
        assertFalse(WebhookSignature.verify("s3cret", BODY, ""));
        assertFalse(WebhookSignature.verify("s3cret", BODY, valid.substring("sha256=".length())));
        assertFalse(WebhookSignature.verify("s3cret", BODY, "sha1=" + valid.substring("sha256=".length())));
        assertFalse(WebhookSignature.verify("s3cret", BODY, "sha256=zzzz"));
        assertFalse(WebhookSignature.verify("s3cret", BODY, "sha256=abc"));
        assertFalse(WebhookSignature.verify("s3cret", BODY, valid.substring(0, valid.length() - 2)));
        assertFalse(WebhookSignature.verify("s3cret", BODY, "sha256="));
    }

    @Test
    void neverAcceptsAnEmptySecret() {
        // What an HMAC over an empty key would produce is still refused.
        String forged = WebhookSignature.sign("x", BODY);
        assertFalse(WebhookSignature.verify("", BODY, forged));
        assertFalse(WebhookSignature.verify(null, BODY, forged));
    }

    @Test
    void signatureIsOverTheRawBytes() {
        byte[] spaced = "{ \"a\": 1 }".getBytes(StandardCharsets.UTF_8);
        byte[] compact = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        assertFalse(WebhookSignature.verify("k", compact, WebhookSignature.sign("k", spaced)));
        assertEquals(WebhookSignature.sign("k", spaced), WebhookSignature.sign("k", spaced));
    }
}
