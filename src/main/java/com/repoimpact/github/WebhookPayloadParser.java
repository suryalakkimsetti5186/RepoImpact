package com.repoimpact.github;

import com.repoimpact.eval.Json;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a GitHub webhook body into a {@link WebhookEvent}, or says why the event needs no analysis.
 * Everything taken from the payload is validated, because it ends up in git commands and file paths.
 */
public final class WebhookPayloadParser {

    /** Pull request actions that change the code under review. */
    public static final Set<String> PR_ACTIONS = Set.of("opened", "synchronize", "reopened");

    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern ZERO_SHA = Pattern.compile("0{40}|0{64}");
    private static final Pattern REPO_PART = Pattern.compile("[A-Za-z0-9_.-]{1,100}");

    private WebhookPayloadParser() {
    }

    /**
     * Result of parsing: exactly one of {@code event} and {@code ignoredReason} is set. {@code source} is set only for
     * pull request events (and then always, possibly as "unknown").
     */
    public record Parsed(WebhookEvent event, String ignoredReason, PullRequestSource source) {
        public Parsed(WebhookEvent event, String ignoredReason) {
            this(event, ignoredReason, null);
        }

        static Parsed of(WebhookEvent e) {
            return new Parsed(e, null, null);
        }

        static Parsed of(WebhookEvent e, PullRequestSource source) {
            return new Parsed(e, null, source);
        }

        static Parsed ignored(String reason) {
            return new Parsed(null, reason, null);
        }
    }

    /** @throws InvalidPayloadException when the body is malformed */
    public static Parsed parse(String eventName, String deliveryId, byte[] body) {
        Map<String, Object> root;
        try {
            Object parsed = Json.parse(new String(body, StandardCharsets.UTF_8));
            if (!(parsed instanceof Map)) {
                throw new InvalidPayloadException("Payload is not a JSON object");
            }
            root = Json.object(parsed);
        } catch (InvalidPayloadException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidPayloadException("Payload is not valid JSON");
        }
        return switch (eventName) {
            case "push" -> push(root, deliveryId);
            case "pull_request" -> pullRequest(root, deliveryId);
            default -> Parsed.ignored("event '" + eventName + "' is not analysed");
        };
    }

    private static Parsed push(Map<String, Object> root, String deliveryId) {
        String repo = repository(root);
        String ref = text(root, "ref");
        if (!ref.startsWith("refs/heads/")) {
            return Parsed.ignored("push to " + ref + " is not a branch push");
        }
        if (Boolean.TRUE.equals(root.get("deleted"))) {
            return Parsed.ignored("branch was deleted");
        }
        String after = sha(text(root, "after"), "after");
        if (ZERO_SHA.matcher(after).matches()) {
            return Parsed.ignored("branch was deleted");
        }
        String before = sha(text(root, "before"), "before");
        String base = ZERO_SHA.matcher(before).matches() ? null : before;
        return Parsed.of(new WebhookEvent(WebhookEvent.Kind.PUSH, repo, ref.substring("refs/heads/".length()),
                base, after, null, null, deliveryId));
    }

    private static Parsed pullRequest(Map<String, Object> root, String deliveryId) {
        String action = text(root, "action");
        if (!PR_ACTIONS.contains(action)) {
            return Parsed.ignored("pull request action '" + action + "' is not analysed");
        }
        String repo = repository(root);
        Map<String, Object> pr = object(root, "pull_request");
        Object number = pr.get("number") != null ? pr.get("number") : root.get("number");
        if (!(number instanceof Number n) || n.intValue() <= 0) {
            throw new InvalidPayloadException("Missing pull request number");
        }
        Map<String, Object> head = object(pr, "head");
        Map<String, Object> base = object(pr, "base");
        return Parsed.of(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, repo, branchName(head),
                sha(text(base, "sha"), "base.sha"), sha(text(head, "sha"), "head.sha"),
                n.intValue(), action, deliveryId), source(head, base, root));
    }

    /**
     * Reads which repositories the pull request connects. Never throws: anything missing or odd makes the source
     * "unknown" (or drops just the display name), and unknown is treated as a fork by every caller.
     */
    static PullRequestSource source(Map<String, Object> head, Map<String, Object> base, Map<String, Object> root) {
        Long baseId = repositoryId(base.get("repo"));
        if (baseId == null) {
            baseId = repositoryId(root.get("repository"));
        }
        Object headRepo = head.get("repo");
        Long headId = repositoryId(headRepo);
        if (headId == null || baseId == null) {
            return PullRequestSource.unknown();
        }
        String name = null;
        if (headRepo instanceof Map<?, ?> m && m.get("full_name") instanceof String full) {
            try {
                name = validRepository(full);
            } catch (InvalidPayloadException e) {
                // a head repository with an odd name is not trusted at all
                return PullRequestSource.unknown();
            }
        }
        return new PullRequestSource(name, headId, baseId);
    }

    private static Long repositoryId(Object repo) {
        if (!(repo instanceof Map<?, ?> m) || !(m.get("id") instanceof Number n)) {
            return null;
        }
        long value = n.longValue();
        return value > 0 && n.doubleValue() == (double) value ? value : null;
    }

    /** The repository the event belongs to; for pull requests this is the base repository. */
    private static String repository(Map<String, Object> root) {
        String full = text(object(root, "repository"), "full_name");
        return validRepository(full);
    }

    public static String validRepository(String fullName) {
        String[] parts = fullName.split("/", -1);
        if (parts.length != 2) {
            throw new InvalidPayloadException("Invalid repository name");
        }
        for (String part : parts) {
            if (!REPO_PART.matcher(part).matches() || part.chars().allMatch(c -> c == '.')) {
                throw new InvalidPayloadException("Invalid repository name");
            }
        }
        return fullName;
    }

    private static String branchName(Map<String, Object> side) {
        Object ref = side.get("ref");
        return ref instanceof String s && !s.isBlank() ? s : "";
    }

    private static String sha(String value, String field) {
        if (!SHA.matcher(value).matches()) {
            throw new InvalidPayloadException("Invalid commit id in '" + field + "'");
        }
        return value;
    }

    private static Map<String, Object> object(Map<String, Object> parent, String key) {
        if (!(parent.get(key) instanceof Map)) {
            throw new InvalidPayloadException("Missing '" + key + "'");
        }
        return Json.object(parent.get(key));
    }

    private static String text(Map<String, Object> parent, String key) {
        if (!(parent.get(key) instanceof String s)) {
            throw new InvalidPayloadException("Missing '" + key + "'");
        }
        return s;
    }
}
