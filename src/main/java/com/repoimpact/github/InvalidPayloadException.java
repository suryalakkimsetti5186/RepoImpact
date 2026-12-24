package com.repoimpact.github;

/** The webhook body is not valid JSON or lacks a field the analysis needs. */
public class InvalidPayloadException extends RuntimeException {

    public InvalidPayloadException(String message) {
        super(message);
    }
}
