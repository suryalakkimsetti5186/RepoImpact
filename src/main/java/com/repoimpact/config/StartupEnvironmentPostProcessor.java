package com.repoimpact.config;

import org.apache.commons.logging.Log;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Runs the start-up checks once the configuration files are loaded and before any bean (and so before the data source, the
 * schema script and the web server) exists. A critical problem stops the application with one readable report; the
 * application therefore never serves a request, and never reports itself healthy, with a configuration that failed.
 * Registered in {@code META-INF/spring.factories}.
 */
public class StartupEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String STATE_KEY = "repoimpact.startup.state";

    private final Log log;

    public StartupEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(StartupEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        StartupSettings settings = StartupSettings.from(environment::getProperty);
        StartupReport report = new StartupValidator(new SystemProbes()).validate(settings);
        for (Finding finding : report.findings()) {
            switch (finding.severity()) {
                case ERROR -> log.error(finding.render());
                case WARN -> log.warn(finding.render());
                default -> log.info(finding.render());
            }
        }
        if (report.hasErrors()) {
            throw new StartupValidationException(report);
        }
        environment.getPropertySources().addFirst(new MapPropertySource("repoimpactStartup",
                Map.of(STATE_KEY, "VALIDATED", "repoimpact.startup.warnings", String.valueOf(report.warnings().size()))));
    }
}
