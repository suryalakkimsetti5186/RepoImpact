package com.repoimpact.web;

import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Liveness for load balancers and the Docker health check. The start-up checks run before the web server exists, so a
 * running instance has passed them; this endpoint still refuses to say "ok" when the recorded start-up state is anything but
 * VALIDATED. Without a recorded state (a context built by a test) it answers as before.
 */
@RestController
public class HealthController implements EnvironmentAware {

    private volatile String startupState = "";

    @Override
    public void setEnvironment(Environment environment) {
        String state = environment.getProperty("repoimpact.startup.state", "");
        this.startupState = state == null ? "" : state;
    }

    @GetMapping("/api/health")
    public ResponseEntity<Map<String, String>> health() {
        String state = startupState;
        if (state.isEmpty()) {
            return ResponseEntity.ok(Map.of("status", "ok", "service", "repoimpact"));
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("service", "repoimpact");
        body.put("startup", state.toLowerCase(java.util.Locale.ROOT));
        if ("VALIDATED".equals(state)) {
            body.put("status", "ok");
            return ResponseEntity.ok(body);
        }
        body.put("status", "unhealthy");
        return ResponseEntity.status(503).body(body);
    }
}
