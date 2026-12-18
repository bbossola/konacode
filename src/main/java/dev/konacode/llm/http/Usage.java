package dev.konacode.llm.http;

/**
 * The token counts of one reply.
 *
 * <p>{@code cached} is the part of {@code prompt} that the provider read from its cache. It is last,
 * because all four counts are {@code int}: a field in the middle would let two counts change places
 * at a call site with no compile error.
 */
public record Usage(int prompt, int completion, int total, int cached) {
}
