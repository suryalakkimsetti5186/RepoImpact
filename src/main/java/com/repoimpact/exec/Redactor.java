package com.repoimpact.exec;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes things that look like credentials from text before it is stored or shown (build logs, error messages, test
 * failure details). Best effort: it recognises common token formats, authorization headers, {@code key=value} secrets,
 * credentials inside URLs, private key blocks and the exact secret values it was given. It cannot recognise an
 * arbitrary secret that matches none of those, so the sandbox must never be given secrets in the first place.
 */
public final class Redactor {

    public static final String MASK = "[REDACTED]";

    private static final List<Pattern> WHOLE = List.of(
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(-----END [A-Z ]*PRIVATE KEY-----|\\z)", Pattern.DOTALL),
            Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{16,}"),
            Pattern.compile("\\bgithub_pat_[A-Za-z0-9_]{16,}"),
            Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b"),
            Pattern.compile("\\bxox[abprs]-[A-Za-z0-9-]{10,}"),
            Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{8,}"),
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}"));

    /** Keeps the key and masks the value. */
    private static final List<Pattern> VALUE_AFTER_KEY = List.of(
            Pattern.compile("(?i)(\\bauthorization\\s*[:=]\\s*)(?:(?:basic|bearer|token)\\s+)?[^\\s\"',;]+"),
            Pattern.compile("(?i)(\\b(?:x-access-token|private-token|x-api-key)\\s*[:=]\\s*)[^\\s\"',;]+"),
            Pattern.compile("(?i)(\\b[\\w.-]*(?:password|passwd|secret|token|api[_-]?key|access[_-]?key)[\\w.-]*\\s*[=:]\\s*)[^\\s\"',;]+"));

    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^/\\s:@]+(?::[^/\\s@]*)?@");

    private final List<String> secrets;

    /** @param secrets exact values to mask wherever they appear; values shorter than 6 characters are ignored */
    public Redactor(List<String> secrets) {
        this.secrets = secrets == null ? List.of() : secrets.stream().filter(s -> s != null && s.length() >= 6).toList();
    }

    public Redactor() {
        this(List.of());
    }

    /** Null stays null. */
    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (String secret : secrets) {
            out = out.replace(secret, MASK);
        }
        for (Pattern p : WHOLE) {
            out = p.matcher(out).replaceAll(MASK);
        }
        out = URL_CREDENTIALS.matcher(out).replaceAll("$1" + MASK + "@");
        for (Pattern p : VALUE_AFTER_KEY) {
            Matcher m = p.matcher(out);
            out = m.replaceAll(r -> Matcher.quoteReplacement(r.group(1) + MASK));
        }
        return out;
    }
}
