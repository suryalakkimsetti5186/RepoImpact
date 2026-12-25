package com.repoimpact.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Static guard: no logging call in main code passes a variable whose name says it holds a secret.
 * String literals are removed first, so a message such as "GITHUB_TOKEN is empty" is fine; {@code log.info("x", token)} is not.
 */
class SecretLoggingGuardTest {

    private static final Pattern LOG_CALL = Pattern.compile("\\b(?:log|logger|LOG)\\s*\\.\\s*(?:trace|debug|info|warn|error)\\s*\\(([^;]*)\\)\\s*;", Pattern.DOTALL);
    private static final Pattern SECRET_NAME = Pattern.compile("(?i)\\b\\w*(?:token|secret|password|passwd|credential|authorization|apikey)\\w*\\b");

    @Test
    void noLoggingCallInMainCodePassesASecretNamedVariable() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f);
                Matcher m = LOG_CALL.matcher(src);
                while (m.find()) {
                    String args = m.group(1).replaceAll("\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"");
                    Matcher s = SECRET_NAME.matcher(args);
                    if (s.find()) {
                        offenders.add(f + ": " + m.group().replaceAll("\\s+", " ").trim());
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "logging a secret-named value:\n" + String.join("\n", offenders));
    }

    @Test
    void theGuardRecognisesAnOffendingCall() {
        String bad = "log.info(\"sent with {}\", token);";
        Matcher m = LOG_CALL.matcher(bad);
        assertTrue(m.find());
        assertTrue(SECRET_NAME.matcher(m.group(1).replaceAll("\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"")).find());
        String good = "log.warn(\"GITHUB_TOKEN is empty\");";
        Matcher g = LOG_CALL.matcher(good);
        assertTrue(g.find());
        assertTrue(!SECRET_NAME.matcher(g.group(1).replaceAll("\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"")).find());
    }
}
