# FreeHand, step 1: the cached count — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Each reply reports how many prompt tokens the provider read from its cache, and the trace shows that count.

**Architecture:** `Usage` gains a field `cached`. Each codec reads it from the reply. `Client` copies it into `TokensUsed`, and the two trace sinks show it. The field goes last in both records, so no existing argument moves to a new position.

**Tech Stack:** Java 21, Jackson, JUnit 5. Run `sdk use java 21.0.2-open` first: the default java on this machine is 11.

**Design:** [docs/superpowers/specs/2026-12-18-freehand-design.md](../specs/2026-12-18-freehand-design.md), "The order of the work", step 1. **Issue:** #69.

---

## Before you start

Work in a worktree. The branch is `feat/freehand-cached-count`.

```bash
cd /home/bbossola/projects/ai/konacode
git fetch origin
git worktree add .worktree/feat-freehand-cached-count -b feat/freehand-cached-count origin/main
cd .worktree/feat-freehand-cached-count
sdk use java 21.0.2-open
mvn -q test
```

Expected: the build passes. Every later command runs in `.worktree/feat-freehand-cached-count`.

**Why the field goes last.** All four counts are `int`. A new field in the middle compiles at every
call site that now passes four values, and two counts change places with no error. A field at the end
makes every call site with three values fail to compile, and nothing else moves.

## Files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/llm/http/Usage.java` | Gains `cached`, last. |
| `src/main/java/dev/konacode/llm/openai/ChatCompletionsCodec.java` | Reads `usage.prompt_tokens_details.cached_tokens`. |
| `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java` | Reads `usage.input_tokens_details.cached_tokens`. |
| `src/main/java/dev/konacode/trace/TraceEvent.java` | `TokensUsed` gains `cached`, last. |
| `src/main/java/dev/konacode/llm/http/Client.java` | Copies `cached` into `TokensUsed`. |
| `src/main/java/dev/konacode/trace/JsonlTrace.java` | Writes `cached`. |
| `src/main/java/dev/konacode/cli/TraceLine.java` | Shows `cached`. |
| Tests | `ChatCompletionsCodecTest`, `ResponsesCodecTest`, `ClientTest`, `JsonlTraceTest`, `TraceLineTest`, `LevelTest`, `NamedTraceTest`, `TraceTest`. |
| `CLAUDE.md`, `ARCHITECTURE.md` | Name the new field. |

---

### Task 1: `Usage` and the Chat Completions codec

**Files:**
- Modify: `src/main/java/dev/konacode/llm/http/Usage.java`
- Modify: `src/main/java/dev/konacode/llm/openai/ChatCompletionsCodec.java:159-176`
- Modify: `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java:206`
- Test: `src/test/java/dev/konacode/llm/openai/ChatCompletionsCodecTest.java:146-153`
- Test: `src/test/java/dev/konacode/llm/http/ClientTest.java:500`

- [ ] **Step 1: Write the failing tests**

In `ChatCompletionsCodecTest`, replace the test `readsTheTokenCounts` with these two tests:

```java
    @Test
    void readsTheTokenCounts() {
        String body = """
                {"choices":[{"message":{"content":"hi"}}],
                 "usage":{"prompt_tokens":11,"completion_tokens":22,"total_tokens":33,
                          "prompt_tokens_details":{"cached_tokens":8}}}""";

        assertEquals(Optional.of(new Usage(11, 22, 33, 8)), codec.decodeUsage(body));
    }

    @Test
    void theCachedCountIsZeroWhenTheReplyGivesNone() {
        String body = """
                {"choices":[{"message":{"content":"hi"}}],
                 "usage":{"prompt_tokens":11,"completion_tokens":22,"total_tokens":33}}""";

        assertEquals(Optional.of(new Usage(11, 22, 33, 0)), codec.decodeUsage(body));
    }
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `mvn -q test -Dtest=ChatCompletionsCodecTest`
Expected: a compile error, because `Usage` has no constructor with four arguments.

- [ ] **Step 3: Add the field**

Replace the whole of `Usage.java`:

```java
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
```

- [ ] **Step 4: Read the count in `ChatCompletionsCodec`**

In `ChatCompletionsCodec.decodeUsage`, replace the `return` statement at the end of the method:

```java
        return Optional.of(new Usage(
                usage.path("prompt_tokens").asInt(0),
                usage.path("completion_tokens").asInt(0),
                usage.path("total_tokens").asInt(0)));
```

with:

```java
        return Optional.of(new Usage(usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0), usage.path("total_tokens").asInt(0),
                usage.path("prompt_tokens_details").path("cached_tokens").asInt(0)));
```

Read the method first. If the existing `return` has a different line layout, replace the whole
statement and keep the rest of the method.

- [ ] **Step 5: Keep the other two call sites compiling**

In `ResponsesCodec.decodeUsage`, line 206, add a fourth argument `0` for now. Task 2 replaces it.

```java
                    return Optional.of(new Usage(usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0), usage.path("total_tokens").asInt(0), 0));
```

In `ClientTest`, the test codec at line 500, add the fourth argument:

```java
                return Optional.of(new Usage(usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt(), usage.path("total_tokens").asInt(),
                        usage.path("prompt_tokens_details").path("cached_tokens").asInt()));
```

- [ ] **Step 6: Run the tests to see them pass**

Run: `mvn -q test -Dtest='ChatCompletionsCodecTest,ClientTest'`
Expected: PASS. `Client.java` still compiles, because it reads the three old accessors only.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/dev/konacode/llm/http/Usage.java src/main/java/dev/konacode/llm/openai/ChatCompletionsCodec.java src/main/java/dev/konacode/llm/openai/ResponsesCodec.java src/test/java/dev/konacode/llm/openai/ChatCompletionsCodecTest.java src/test/java/dev/konacode/llm/http/ClientTest.java
git commit -m "feat: Usage carries the cached count, and Chat Completions reads it

Refs #69

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: the Responses codec

**Files:**
- Modify: `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java:206`
- Test: `src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java:229-232`

The fixture `responses-text.sse` reports `"cached_tokens":0`, so it cannot tell a count that konacode
read from a count that konacode left at zero. The new test uses an inline stream with a count that
is not zero.

- [ ] **Step 1: Write the failing tests**

In `ResponsesCodecTest`, replace the test `readsTheUsageFromTheCompletedEvent` with these two tests:

```java
    @Test
    void readsTheUsageFromTheCompletedEvent() throws IOException {
        assertEquals(Optional.of(new Usage(964, 86, 1050, 0)), codec.decodeUsage(fixture("responses-text.sse")));
    }

    @Test
    void readsTheCachedCountFromTheCompletedEvent() {
        String body = """
                data: {"type":"response.completed","response":{"usage":{"input_tokens":900,"input_tokens_details":{"cached_tokens":640},"output_tokens":50,"total_tokens":950}}}
                """;

        assertEquals(Optional.of(new Usage(900, 50, 950, 640)), codec.decodeUsage(body));
    }
```

- [ ] **Step 2: Run the tests to see one fail**

Run: `mvn -q test -Dtest=ResponsesCodecTest`
Expected: FAIL in `readsTheCachedCountFromTheCompletedEvent`: expected `cached=640`, but was `cached=0`.

- [ ] **Step 3: Read the count**

In `ResponsesCodec.decodeUsage`, replace the `return` line from Task 1, step 5:

```java
                    return Optional.of(new Usage(usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0), usage.path("total_tokens").asInt(0),
                            usage.path("input_tokens_details").path("cached_tokens").asInt(0)));
```

- [ ] **Step 4: Run the tests to see them pass**

Run: `mvn -q test -Dtest=ResponsesCodecTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/llm/openai/ResponsesCodec.java src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java
git commit -m "feat: the Responses codec reads the cached count

Refs #69

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: `TokensUsed` carries the count to the trace

**Files:**
- Modify: `src/main/java/dev/konacode/trace/TraceEvent.java` (`TokensUsed`)
- Modify: `src/main/java/dev/konacode/llm/http/Client.java:170-171`
- Modify: `src/main/java/dev/konacode/trace/JsonlTrace.java:180-185`
- Modify: `src/main/java/dev/konacode/cli/TraceLine.java:47`
- Test: `src/test/java/dev/konacode/llm/http/ClientTest.java:387-405`
- Test: `src/test/java/dev/konacode/trace/JsonlTraceTest.java`
- Test: `src/test/java/dev/konacode/cli/TraceLineTest.java:30`
- Test: `src/test/java/dev/konacode/trace/LevelTest.java:22,83`
- Test: `src/test/java/dev/konacode/trace/NamedTraceTest.java:29,32`
- Test: `src/test/java/dev/konacode/trace/TraceTest.java:32,59`

- [ ] **Step 1: Write the failing tests**

In `ClientTest`, replace the test `tokensUsedCarriesTheCountsTheReplyReported`:

```java
    @Test
    void tokensUsedCarriesTheCountsTheReplyReported() throws Exception {
        stubHttpToReturn(200, """
                {"choices":[{"message":{"content":"hi"}}],
                 "usage":{"prompt_tokens":5,"completion_tokens":7,"total_tokens":12,
                          "prompt_tokens_details":{"cached_tokens":3}}}""");
        List<TraceEvent> events = new ArrayList<>();
        Client client = clientWithMockedHttp(events);

        client.chat(List.of(), List.of());

        TokensUsed tokensUsed = events.stream()
                .filter(TokensUsed.class::isInstance)
                .map(TokensUsed.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(new TokensUsed(5, 7, 12, 3), tokensUsed);
    }
```

In `JsonlTraceTest`, add `import dev.konacode.trace.TraceEvent.TokensUsed;` beside the other
imports of `TraceEvent`, and add this test after `writesWhatTheJudgeAnswered`:

```java
    @Test
    void writesTheTokenCounts() throws IOException {
        trace(Level.FULL).emit(new TokensUsed(11, 22, 33, 8));

        JsonNode line = onlyLine();
        assertEquals("tokens_used", line.get("event").asText());
        assertEquals(11, line.get("prompt").asInt());
        assertEquals(22, line.get("completion").asInt());
        assertEquals(33, line.get("total").asInt());
        assertEquals(8, line.get("cached").asInt());
    }
```

In `TraceLineTest`, replace line 30:

```java
        assertEquals("tokens 11 + 22 = 33, 8 cached", TraceLine.of(new TokensUsed(11, 22, 33, 8)));
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `mvn -q test -Dtest='ClientTest,JsonlTraceTest,TraceLineTest'`
Expected: a compile error, because `TokensUsed` has no constructor with four arguments.

- [ ] **Step 3: Add the field to the event**

In `TraceEvent.java`, replace the record `TokensUsed`:

```java
    /** The counts of one reply. {@code cached} is the part of {@code prompt} the provider read from its cache. */
    record TokensUsed(int prompt, int completion, int total, int cached) implements TraceEvent {}
```

- [ ] **Step 4: Copy the count in `Client`**

In `Client.java`, replace lines 170-171:

```java
        codec.decodeUsage(response.body()).ifPresent(usage ->
                trace.emit(new TokensUsed(usage.prompt(), usage.completion(), usage.total(), usage.cached())));
```

- [ ] **Step 5: Write the count in the file trace**

In `JsonlTrace.java`, replace the arm `case TokensUsed e`:

```java
            case TokensUsed e -> {
                node.put("event", "tokens_used");
                node.put("prompt", e.prompt());
                node.put("completion", e.completion());
                node.put("total", e.total());
                node.put("cached", e.cached());
            }
```

- [ ] **Step 6: Show the count on the screen**

In `TraceLine.java`, replace line 47:

```java
            case TokensUsed e -> "tokens " + e.prompt() + " + " + e.completion() + " = " + e.total() + ", " + e.cached() + " cached";
```

- [ ] **Step 7: Make the other tests compile**

Each of these tests builds a `TokensUsed` only as a sample event, so the count does not matter. Add
a fourth argument `0` at each place:

- `LevelTest.java:22`: `new TokensUsed(1, 2, 3, 0)`
- `LevelTest.java:83`: `new TokensUsed(1, 2, 3, 0)`
- `NamedTraceTest.java:29`: `new TokensUsed(1, 2, 3, 0)`
- `NamedTraceTest.java:32`: `new TokensUsed(1, 2, 3, 0)`
- `TraceTest.java:32`: `new TokensUsed(10, 20, 30, 0)`
- `TraceTest.java:59`: `new TokensUsed(10, 20, 30, 0)`

Then search for a place that this list misses:

Run: `grep -rn "new TokensUsed(" src | grep -v ", 0)" | grep -v "usage.cached()" | grep -v "11, 22, 33, 8\|5, 7, 12, 3"`
Expected: no output.

- [ ] **Step 8: Run the whole suite**

Run: `mvn -q test`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/dev/konacode/trace/TraceEvent.java src/main/java/dev/konacode/llm/http/Client.java src/main/java/dev/konacode/trace/JsonlTrace.java src/main/java/dev/konacode/cli/TraceLine.java src/test/java
git commit -m "feat: the trace shows the cached count of each reply

Refs #69

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: the documents

**Files:**
- Modify: `CLAUDE.md:104` and the test count in "Commands"
- Modify: `ARCHITECTURE.md:129`

- [ ] **Step 1: Name the field in `CLAUDE.md`**

Replace the row of `Usage` in the table of `dev.konacode.llm.http`:

```markdown
| `Usage` | record `(prompt, completion, total, cached)` | The token counts of one reply. `cached` is the part of `prompt` that the provider read from its cache, and it is last so that no count changes place. Each codec reads them in `decodeUsage`, and never throws: a count is a diagnostic, so a reply konacode cannot read here has no counts and is not a failed turn. |
```

- [ ] **Step 2: Name the field in `ARCHITECTURE.md`**

Replace line 129:

```markdown
- `TokensUsed` — the provider reports the token counts of the reply, and how many prompt tokens it
  read from its cache.
```

- [ ] **Step 3: Update the test count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`

Write the number of tests in the line `mvn test  # N tests, all offline, no network` of the section
"Commands" in `CLAUDE.md`.

- [ ] **Step 4: Commit**

```bash
git add CLAUDE.md ARCHITECTURE.md
git commit -m "docs: the documents name the cached count

Refs #69

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: the pull request

- [ ] **Step 1: Push and open the pull request**

```bash
git push -u origin feat/freehand-cached-count
gh pr create --base main --title "feat: the trace shows the cached count of each reply" --body "Step 1 of the FreeHand mode, #69. \`Usage\` and \`TokensUsed\` gain \`cached\`. Both codecs read it, and both trace sinks show it.

Refs #69

🤖 Generated with [Claude Code](https://claude.com/claude-code)"
```

- [ ] **Step 2: Remove the worktree after the merge**

```bash
cd /home/bbossola/projects/ai/konacode
git worktree remove .worktree/feat-freehand-cached-count
```
