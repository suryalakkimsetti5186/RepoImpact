package com.repoimpact.config;

import java.util.List;
import java.util.stream.Collectors;

/** Everything the start-up checks found. Any ERROR means the application must not start. */
public record StartupReport(List<Finding> findings) {

    public StartupReport {
        findings = List.copyOf(findings);
    }

    public List<Finding> errors() {
        return of(Finding.Severity.ERROR);
    }

    public List<Finding> warnings() {
        return of(Finding.Severity.WARN);
    }

    public boolean hasErrors() {
        return !errors().isEmpty();
    }

    public boolean has(String code) {
        return findings.stream().anyMatch(f -> f.code().equals(code));
    }

    public String describeErrors() {
        return errors().stream().map(f -> f.code() + ": " + f.message()).collect(Collectors.joining("\n"));
    }

    public String actions() {
        return errors().stream().filter(f -> !f.action().isEmpty()).map(f -> f.code() + ": " + f.action())
                .collect(Collectors.joining("\n"));
    }

    public String render() {
        return findings.stream().map(Finding::render).collect(Collectors.joining("\n"));
    }

    private List<Finding> of(Finding.Severity severity) {
        return findings.stream().filter(f -> f.severity() == severity).toList();
    }
}
