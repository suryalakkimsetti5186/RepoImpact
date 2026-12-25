package com.repoimpact.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Prints a failed start-up check as Spring Boot's "Description / Action" block instead of a stack trace. */
public class StartupFailureAnalyzer extends AbstractFailureAnalyzer<StartupValidationException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, StartupValidationException cause) {
        StartupReport report = cause.report();
        return new FailureAnalysis("RepoImpact cannot start because of its configuration:\n" + report.describeErrors(),
                report.actions(), cause);
    }
}
