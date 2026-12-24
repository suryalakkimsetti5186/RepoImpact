package com.repoimpact.security;

import java.util.LinkedHashMap;
import java.util.Map;

/** The one error body every API error uses. Messages are fixed text: never exception messages. */
public final class ApiErrors {

    private ApiErrors() {
    }

    public static String messageFor(int status) {
        return switch (status) {
            case 400 -> "The request is invalid.";
            case 401 -> "Authentication is required.";
            case 403 -> "You do not have permission to do this.";
            case 404 -> "Not found.";
            case 405 -> "This method is not supported here.";
            case 415 -> "Unsupported content type.";
            case 500 -> "Internal server error.";
            default -> status >= 500 ? "The server could not handle the request." : "The request could not be processed.";
        };
    }

    public static String reason(int status) {
        return switch (status) {
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 415 -> "Unsupported Media Type";
            case 500 -> "Internal Server Error";
            default -> status >= 500 ? "Server Error" : "Client Error";
        };
    }

    public static Map<String, Object> body(int status) {
        return body(status, messageFor(status));
    }

    public static Map<String, Object> body(int status, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        m.put("error", reason(status));
        m.put("message", message);
        return m;
    }

    /** Same body as JSON text, for servlet-level handlers that run before Spring MVC. Inputs are fixed strings. */
    public static String json(int status, String message) {
        return "{\"status\":" + status + ",\"error\":\"" + reason(status) + "\",\"message\":\"" + message + "\"}";
    }
}
