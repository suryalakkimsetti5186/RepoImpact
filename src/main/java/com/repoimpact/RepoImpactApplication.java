
package com.repoimpact;

import com.repoimpact.config.Finding;
import com.repoimpact.config.StartupReport;
import com.repoimpact.config.StartupSettings;
import com.repoimpact.config.StartupValidator;
import com.repoimpact.config.SystemProbes;
import com.repoimpact.config.StartupValidationException;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

@SpringBootApplication
public class RepoImpactApplication {

    private static final Log log =
            LogFactory.getLog(RepoImpactApplication.class);

    public static void main(String[] args) {

        SpringApplication application =
                new SpringApplication(RepoImpactApplication.class);

        application.addListeners(
                (ApplicationListener<ApplicationEnvironmentPreparedEvent>) event -> {

                    StartupSettings settings =
                            StartupSettings.from(
                                    event.getEnvironment()::getProperty
                            );

                    StartupReport report =
                            new StartupValidator(new SystemProbes())
                                    .validate(settings);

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
                }
        );

        application.run(args);
    }
}
