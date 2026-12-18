package dev.konacode.llm.openai;

import dev.konacode.llm.http.Credential;

import java.util.HashMap;
import java.util.Map;

/**
 * The token that {@code codex login} wrote, and the account it belongs to.
 *
 * <p>konacode names itself in {@code originator} and {@code User-Agent}. It never writes the name
 * of the Codex CLI. If the server refuses a client that is not Codex, that is the answer of the
 * provider, and konacode stops.
 *
 * <p>{@code sessionId} goes into the header {@code session-id}, as the CLI sends it. On 2026-12-18
 * the backend ignored {@code prompt_cache_key} in the body and made a new key for each request. An
 * empty value sends no header.
 */
public record CodexToken(String accessToken, String accountId, String sessionId) implements Credential {

    public CodexToken {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("The Codex access token is blank.");
        }
        if (accountId == null || accountId.isBlank()) {
            throw new IllegalArgumentException("The Codex account id is blank.");
        }
        sessionId = sessionId == null ? "" : sessionId;
    }

    public CodexToken(String accessToken, String accountId) {
        this(accessToken, accountId, "");
    }

    public CodexToken withSession(String session) {
        return new CodexToken(accessToken, accountId, session);
    }

    @Override
    public Map<String, String> headers() {
        Map<String, String> headers = new HashMap<>(Map.of("Authorization", "Bearer " + accessToken, "ChatGPT-Account-ID", accountId, "originator", "konacode", "User-Agent", "konacode"));
        if (!sessionId.isEmpty()) {
            headers.put("session-id", sessionId);
        }
        return Map.copyOf(headers);
    }

    /** A 401 on a Codex token has one repair, and the user reads it in the error and not in a log. */
    @Override
    public String hint(int status) {
        return status == 401 ? CodexAuth.RUN_LOGIN : "";
    }
}
