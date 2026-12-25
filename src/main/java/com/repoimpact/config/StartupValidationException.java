package com.repoimpact.config;

/** Thrown before the application context is built when a critical setting is missing or wrong. */
public class StartupValidationException extends RuntimeException {

    private final transient StartupReport report;

    public StartupValidationException(StartupReport report) {
        super("RepoImpact cannot start, " + report.errors().size() + " configuration error(s):\n" + report.describeErrors());
        this.report = report;
    }

    public StartupReport report() {
        return report;
    }
}
