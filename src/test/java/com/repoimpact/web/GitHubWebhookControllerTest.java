package com.repoimpact.web;

import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.WebhookService;
import com.repoimpact.github.WebhookSignature;
import com.repoimpact.store.InMemoryAnalysisStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP layer only: headers are read, the raw body reaches the signature check, and statuses are mapped. */
class GitHubWebhookControllerTest {

    private static final String SECRET = "s3cret";
    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String PUSH = "{\"ref\":\"refs/heads/main\",\"before\":\"" + A + "\",\"after\":\"" + B
            + "\",\"repository\":{\"full_name\":\"acme/shop\"}}";

    private MockMvc mvc() {
        InMemoryAnalysisStore store = new InMemoryAnalysisStore();
        ImpactJob noop = new ImpactJob(null, null) {
            @Override
            public void run(long runId, com.repoimpact.github.WebhookEvent event) {
                // analysis is covered elsewhere
            }
        };
        WebhookService service = new WebhookService(SECRET, Set.of(), store, noop, Runnable::run);
        return MockMvcBuilders.standaloneSetup(new GitHubWebhookController(service)).build();
    }

    private static String sign(String body) {
        return WebhookSignature.sign(SECRET, body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void signedPushIsAccepted() throws Exception {
        mvc().perform(post("/api/webhooks/github")
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", "delivery-1")
                        .header("X-Hub-Signature-256", sign(PUSH))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PUSH.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void wrongSignatureIsUnauthorized() throws Exception {
        mvc().perform(post("/api/webhooks/github")
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", "delivery-1")
                        .header("X-Hub-Signature-256", "sha256=" + "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PUSH.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingSignatureHeaderIsUnauthorized() throws Exception {
        mvc().perform(post("/api/webhooks/github")
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", "delivery-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PUSH.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void duplicateDeliveryAnswersOkWithoutQueueingAgain() throws Exception {
        MockMvc mvc = mvc();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/webhooks/github")
                            .header("X-GitHub-Event", "push")
                            .header("X-GitHub-Delivery", "same")
                            .header("X-Hub-Signature-256", sign(PUSH))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(PUSH.getBytes(StandardCharsets.UTF_8)))
                    .andExpect(i == 0 ? status().isAccepted() : status().isOk());
        }
    }

    @Test
    void pingIsAnsweredOk() throws Exception {
        String body = "{\"zen\":\"hi\"}";
        mvc().perform(post("/api/webhooks/github")
                        .header("X-GitHub-Event", "ping")
                        .header("X-GitHub-Delivery", "p1")
                        .header("X-Hub-Signature-256", sign(body))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());
    }
}
