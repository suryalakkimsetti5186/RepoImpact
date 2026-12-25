package com.repoimpact.config;

/** One result of a start-up check. {@code message} and {@code action} never contain a secret. */
public record Finding(Severity severity, String code, String message, String action) {

    public enum Severity { ERROR, WARN, INFO }

    public static Finding error(String code, String message, String action) {
        return new Finding(Severity.ERROR, code, message, action);
    }

    public static Finding warn(String code, String message, String action) {
        return new Finding(Severity.WARN, code, message, action);
    }

    public static Finding info(String code, String message) {
        return new Finding(Severity.INFO, code, message, "");
    }

    public String render() {
        String line = "[" + severity + "] " + code + ": " + message;
        return action.isEmpty() ? line : line + "\n        Action: " + action;
    }
}
