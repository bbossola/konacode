# FreeHand step 2: the reasoning and the cache key — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Responses API keeps the reasoning of the model from one request to the next, and every request of a session goes to one cache.

**Architecture:** `AssistantMessage` gains `List<String> reasoning`, with each reasoning item as the raw JSON that the provider wrote. `ResponsesCodec` asks for the encrypted reasoning, keeps each item, and sends it back before the text and the calls of its reply. `ResponsesCodec` also takes a cache key in its constructor and writes it as `prompt_cache_key`. `Main` makes one random UUID for each session. `ChatCompletionsCodec` ignores both.

**Tech Stack:** Java 21, Jackson, JUnit 5, Maven.

**Design:** `docs/superpowers/specs/2026-12-18-freehand-design.md`, "Part 4 — the Responses API". Issue #69.

---

## Before you start

- Work in the worktree `.worktree/feat-freehand-reasoning`, on the branch `feat/freehand-reasoning`.
- Run `mvn` directly. The default `java` is 21, so `sdk use` is not necessary.
- The suite has 765 tests on `main`. Every test stays offline.
- Write every comment, Javadoc and commit message in ASD-STE100 Simplified Technical English.
- Keep a statement on one line while it fits in 180 columns.

## The files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/llm/Message.java` | `AssistantMessage` gains `reasoning`, and a constructor with two arguments. |
| `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java` | Reads the reasoning items, sends them back, asks for them, and sends the cache key. |
| `src/main/java/dev/konacode/llm/openai/OpenAi.java` | `fromEnvironment` takes the cache key and gives it to `ResponsesCodec`. |
| `src/main/java/dev/konacode/cli/Main.java` | Makes one UUID for each session. |
| `src/test/java/dev/konacode/llm/MessageTest.java` | Two tests. |
| `src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java` | Five tests, and one changed test. |
| `src/test/java/dev/konacode/llm/openai/ChatCompletionsCodecTest.java` | One test. |
| `src/test/java/dev/konacode/llm/openai/OpenAiTest.java` | One test. |
| `src/test/java/dev/konacode/cli/MainTest.java` | The constructor of `ResponsesCodec` takes a key. |
| `CLAUDE.md` | The rows of `AssistantMessage`, `OpenAi`, `ChatCompletionsCodec` and `ResponsesCodec`, and the test count. |

---

### Task 1: `AssistantMessage` gains `reasoning`

**Files:**
- Modify: `src/main/java/dev/konacode/llm/Message.java`
- Test: `src/test/java/dev/konacode/llm/MessageTest.java`

- [ ] **Step 1: Write the failing tests**

Add these two tests to `MessageTest`:

```java
    @Test
    void assistantMessageWithNoReasoningHasAnEmptyList() {
        assertEquals(List.of(), new AssistantMessage("hi", List.of()).reasoning());
        assertEquals(List.of(), new AssistantMessage("hi", List.of(), null).reasoning());
    }

    @Test
    void assistantMessageDefensivelyCopiesItsReasoning() {
        List<String> mutable = new ArrayList<>(List.of("{\"type\":\"reasoning\"}"));

        AssistantMessage message = new AssistantMessage("", List.of(), mutable);
        mutable.clear();

        assertEquals(List.of("{\"type\":\"reasoning\"}"), message.reasoning());
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=MessageTest`
Expected: the compilation fails, because `AssistantMessage` has no `reasoning()` and no constructor with three arguments.

- [ ] **Step 3: Write the code**

In `Message.java`, replace the record `AssistantMessage` with:

```java
    /**
     * The model's reply: text, tool calls, or both. {@code reasoning} holds each reasoning item of
     * the reply as the raw JSON that the provider wrote. konacode never reads inside an item, for
     * the same reason that it never parses the arguments of a call.
     */
    record AssistantMessage(String text, List<ToolCall> toolCalls, List<String> reasoning) implements Message {

        public AssistantMessage {
            text = text == null ? "" : text;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            reasoning = reasoning == null ? List.of() : List.copyOf(reasoning);
        }

        public AssistantMessage(String text, List<ToolCall> toolCalls) {
            this(text, toolCalls, List.of());
        }

        public boolean hasToolCalls() {
            return !toolCalls.isEmpty();
        }
    }
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=MessageTest`
Expected: PASS. The 76 call sites with two arguments do not change.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/llm/Message.java src/test/java/dev/konacode/llm/MessageTest.java
git commit -m "feat: an AssistantMessage holds the reasoning items of its reply"
```

---

### Task 2: `ResponsesCodec` keeps each reasoning item of the reply

**Files:**
- Modify: `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java` (`decodeResponse`, `readItem`)
- Test: `src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java`

- [ ] **Step 1: Write the failing test**

Add this constant and this test to `ResponsesCodecTest`. The item is in the compact form that Jackson writes, so the test can compare bytes.

```java
    private static final String REASONING_ITEM = "{\"id\":\"rs_1\",\"type\":\"reasoning\",\"summary\":[],\"encrypted_content\":\"gAAAAB-one\"}";

    /** A reasoning item, a message and a call, in the order that the provider sends them. */
    private static final String REPLY_WITH_REASONING = "data: {\"type\":\"response.output_item.done\",\"item\":" + REASONING_ITEM + "}\n"
            + "data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Listing.\"}]}}\n"
            + "data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"list_files\",\"arguments\":\"{}\"}}\n"
            + "data: {\"type\":\"response.completed\",\"response\":{}}\n";

    @Test
    void keepsEachFinishedReasoningItemAsTheJsonThatTheProviderWrote() {
        AssistantMessage reply = codec.decodeResponse(REPLY_WITH_REASONING);

        assertEquals(List.of(REASONING_ITEM), reply.reasoning());
        assertEquals("Listing.", reply.text());
        assertEquals(List.of(new ToolCall("call_1", "list_files", "{}")), reply.toolCalls());
    }
```

- [ ] **Step 2: Run the test and make sure that it fails**

Run: `mvn -q test -Dtest=ResponsesCodecTest#keepsEachFinishedReasoningItemAsTheJsonThatTheProviderWrote`
Expected: FAIL. `reasoning()` is an empty list, because the codec ignores the item.

- [ ] **Step 3: Write the code**

In `decodeResponse`, add a list, give it to `readItem`, and give it to the reply:

```java
    @Override
    public AssistantMessage decodeResponse(String body) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> toolCalls = new ArrayList<>();
        List<String> reasoning = new ArrayList<>();
        boolean completed = false;
        for (JsonNode event : events(body)) {
            switch (event.path("type").asText("")) {
                case "response.output_item.done" -> readItem(event.path("item"), text, toolCalls, reasoning);
```

The other cases of the switch do not change. The last line of the method becomes:

```java
        return new AssistantMessage(text.toString(), toolCalls, reasoning);
```

Replace `readItem` and its Javadoc with:

```java
    /**
     * A finished message adds its text, a finished call adds a tool call, a finished reasoning item
     * stays whole, and every other item is ignored.
     */
    private static void readItem(JsonNode item, StringBuilder text, List<ToolCall> toolCalls, List<String> reasoning) {
        switch (item.path("type").asText("")) {
            case "message" -> {
                for (JsonNode part : item.path("content")) {
                    if (part.path("type").asText("").equals("output_text")) {
                        text.append(part.path("text").asText(""));
                    }
                }
            }
            case "function_call" -> {
                String id = item.path("call_id").asText("");
                if (id.isBlank()) {
                    throw new LlmException("Provider returned a tool call with no call_id, which cannot be correlated to its result: " + item);
                }
                toolCalls.add(new ToolCall(id, item.path("name").asText(""), item.path("arguments").asText("")));
            }
            case "reasoning" -> reasoning.add(item.toString());
            default -> { }
        }
    }
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=ResponsesCodecTest`
Expected: PASS. The fixtures hold no reasoning item, so the other tests do not change.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/llm/openai/ResponsesCodec.java src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java
git commit -m "feat: the Responses codec keeps each reasoning item of the reply"
```

---

### Task 3: `ResponsesCodec` asks for the reasoning and sends it back

**Files:**
- Modify: `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java` (`encodeRequest`, the class Javadoc, a new private method)
- Test: `src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java`
- Test: `src/test/java/dev/konacode/llm/openai/ChatCompletionsCodecTest.java`

- [ ] **Step 1: Write the failing tests**

In `ResponsesCodecTest`, remove this line from `everyRequestStreamsAndStoresNothing`:

```java
        assertFalse(request.has("include"), request.toString());
```

Keep the line that checks `reasoning`: konacode still sends no reasoning effort. Then add three tests:

```java
    @Test
    void everyRequestAsksForTheEncryptedReasoning() {
        ObjectNode request = codec.encodeRequest("gpt-5.5", List.of(), List.of());

        assertEquals("[\"reasoning.encrypted_content\"]", request.get("include").toString());
    }

    @Test
    void aReasoningItemGoesBackWithTheSameBytesBeforeTheTextAndTheCallsOfItsReply() {
        AssistantMessage reply = codec.decodeResponse(REPLY_WITH_REASONING);
        List<Message> history = List.of(new UserMessage("what is here?"), reply, new ToolMessage("call_1", "pom.xml"));

        JsonNode input = codec.encodeRequest("gpt-5.5", history, List.of()).get("input");

        assertEquals(5, input.size(), input.toString());
        assertEquals("user", input.get(0).get("role").asText());
        assertEquals(REASONING_ITEM, input.get(1).toString());
        assertEquals("assistant", input.get(2).get("role").asText());
        assertEquals("function_call", input.get(3).get("type").asText());
        assertEquals("function_call_output", input.get(4).get("type").asText());
    }

    @Test
    void aReasoningItemThatIsNotAJsonObjectIsAnLlmException() {
        for (String item : List.of("not json", "[]", "")) {
            List<Message> history = List.of(new AssistantMessage("", List.of(), List.of(item)));

            assertThrows(LlmException.class, () -> codec.encodeRequest("gpt-5.5", history, List.of()), item);
        }
    }
```

In `ChatCompletionsCodecTest`, add one test. It passes before the change, and it keeps Chat Completions free of the field later:

```java
    @Test
    void sendsNoReasoningItem() {
        List<Message> with = List.of(new AssistantMessage("hi", List.of(), List.of("{\"type\":\"reasoning\"}")));
        List<Message> without = List.of(new AssistantMessage("hi", List.of()));

        assertEquals(codec.encodeRequest("gpt-5-mini", without, List.of()), codec.encodeRequest("gpt-5-mini", with, List.of()));
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='ResponsesCodecTest,ChatCompletionsCodecTest'`
Expected: three failures in `ResponsesCodecTest`. The request has no `include`, the input has 4 items and not 5, and an item that is not JSON throws nothing. `sendsNoReasoningItem` passes.

- [ ] **Step 3: Write the code**

In `encodeRequest`, the case for `AssistantMessage` sends the items first, in the order that the provider wrote the reply:

```java
                case AssistantMessage assistant -> {
                    for (String item : assistant.reasoning()) {
                        input.add(reasoningItem(item));
                    }
                    if (!assistant.text().isEmpty()) {
                        input.add(message("assistant", "output_text", assistant.text()));
                    }
```

The rest of the case does not change. Immediately before `request.put("store", false);`, add:

```java
        request.putArray("include").add("reasoning.encrypted_content");
```

Add this method after `message(...)`:

```java
    /** The item goes back as the provider wrote it. konacode never reads inside it. */
    private JsonNode reasoningItem(String raw) {
        JsonNode item;
        try {
            item = mapper.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new LlmException("A reasoning item in the conversation is not JSON.", e);
        }
        if (item == null || !item.isObject()) {
            throw new LlmException("A reasoning item in the conversation is not a JSON object.");
        }
        return item;
    }
```

`Agent.respond` catches an `LlmException`, so a bad item ends the turn with a message and never reaches the model.

In the class Javadoc, replace the paragraph that starts with "It sends {@code store: false} and asks for no reasoning item" with:

```java
 * <p>It sends {@code store: false}, so the provider keeps nothing. It asks for the encrypted content
 * of each reasoning item, keeps each item on the {@link AssistantMessage}, and sends it back in the
 * next request. The model then continues its reasoning, and does not start again from zero.
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='ResponsesCodecTest,ChatCompletionsCodecTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/llm/openai/ResponsesCodec.java src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java src/test/java/dev/konacode/llm/openai/ChatCompletionsCodecTest.java
git commit -m "feat: the Responses codec asks for the encrypted reasoning and sends it back"
```

---

### Task 4: the cache key

**Files:**
- Modify: `src/main/java/dev/konacode/llm/openai/ResponsesCodec.java` (the field, the constructor, `encodeRequest`)
- Modify: `src/main/java/dev/konacode/llm/openai/OpenAi.java`
- Modify: `src/main/java/dev/konacode/cli/Main.java:57`
- Test: `src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java`
- Test: `src/test/java/dev/konacode/llm/openai/OpenAiTest.java`
- Test: `src/test/java/dev/konacode/cli/MainTest.java:224`

- [ ] **Step 1: Write the failing tests**

In `ResponsesCodecTest`, change the field, and add one test:

```java
    private final ResponsesCodec codec = new ResponsesCodec(mapper, "session-1");

    @Test
    void everyRequestHoldsTheCacheKeyOfTheSession() {
        assertEquals("session-1", codec.encodeRequest("gpt-5.5", List.of(), List.of()).get("prompt_cache_key").asText());
    }
```

In `OpenAiTest`, change the helper, and add one test. Add the imports `dev.konacode.llm.http.Codec` and `java.util.List`.

```java
    private OpenAi.Provider provider(Map<String, String> environment) {
        return OpenAi.fromEnvironment(environment, home, "session-1", NOW);
    }

    @Test
    void theResponsesCodecSendsTheCacheKeyThatItReceived() throws IOException {
        codexLogin();

        Codec codec = provider(Map.of("KONACODE_AUTH", "codex")).codec();

        assertEquals("session-1", codec.encodeRequest("gpt-5.5", List.of(), List.of()).get("prompt_cache_key").asText());
    }
```

In `MainTest`, line 224, change `new ResponsesCodec(new ObjectMapper())` to `new ResponsesCodec(new ObjectMapper(), "session-1")`.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='ResponsesCodecTest,OpenAiTest,MainTest'`
Expected: the compilation fails. `ResponsesCodec` has no constructor with two arguments, and `fromEnvironment` has no overload with four.

- [ ] **Step 3: Write the code**

In `ResponsesCodec`, add the field and change the constructor. Add the import `java.util.Objects`.

```java
    private final ObjectMapper mapper;
    private final String cacheKey;

    /** {@code cacheKey} goes into every request, so the provider sends each request of a session to one cache. */
    public ResponsesCodec(ObjectMapper mapper, String cacheKey) {
        this.mapper = mapper;
        this.cacheKey = Objects.requireNonNull(cacheKey);
    }
```

In `encodeRequest`, immediately after `request.put("model", model);`, add:

```java
        request.put("prompt_cache_key", cacheKey);
```

In `OpenAi`, both overloads take the key, and the Codex case gives it to the codec:

```java
    /**
     * {@code cacheKey} names the session for the cache of the provider. Only the Responses API
     * sends it, because a local server can refuse a field that it does not know.
     */
    public static Provider fromEnvironment(Map<String, String> environment, Path home, String cacheKey) {
        return fromEnvironment(environment, home, cacheKey, Instant.now());
    }

    /** {@code now} is a parameter, so a test can hold a token that expires at a known time. */
    static Provider fromEnvironment(Map<String, String> environment, Path home, String cacheKey, Instant now) {
```

```java
                codec = new ResponsesCodec(mapper, cacheKey);
```

In `Main`, line 57, add the import `java.util.UUID` and write:

```java
            provider = OpenAi.fromEnvironment(System.getenv(), Path.of(System.getProperty("user.home")), UUID.randomUUID().toString());
```

`kona` and `judge` share the codec, so they share the key. That is correct: the key names the session, and both agents work in one session.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='ResponsesCodecTest,OpenAiTest,MainTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/llm/openai/ResponsesCodec.java src/main/java/dev/konacode/llm/openai/OpenAi.java src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/llm/openai/ResponsesCodecTest.java src/test/java/dev/konacode/llm/openai/OpenAiTest.java src/test/java/dev/konacode/cli/MainTest.java
git commit -m "feat: every request of a session holds one cache key"
```

---

### Task 5: the documents

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: Run the full suite and read the count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`
Expected: `Tests run: 774, Failures: 0, Errors: 0, Skipped: 0`. That is 765 and the 9 new tests.

- [ ] **Step 2: Change `CLAUDE.md`**

1. In the line `mvn test   # 765 tests, all offline, no network`, write 774 in place of 765.
2. The `AssistantMessage` row becomes:

   `| `AssistantMessage` | record `(String text, List<ToolCall> toolCalls, List<String> reasoning)` | The model's reply. Carries text, tool calls, or both. `reasoning` holds each reasoning item as the raw JSON the provider wrote, and is empty for every provider but the Responses API. konacode never reads inside an item. |`
3. In the `OpenAi` row, write `fromEnvironment(env, home, cacheKey)` in place of `fromEnvironment(env, home)`.
4. At the end of the `ChatCompletionsCodec` row, add: `It sends no reasoning item and no cache key.`
5. In the `ResponsesCodec` row, replace `It asks for no reasoning item; the passthrough is the next change.` with: `It asks for the encrypted reasoning, keeps each item on the `AssistantMessage`, and sends it back before the text and the calls of its reply. It writes the cache key it received as `prompt_cache_key`; `Main` makes one key for each session.`

- [ ] **Step 3: Commit**

```bash
git add CLAUDE.md
git commit -m "docs: the documents name the reasoning items and the cache key"
```

---

### Task 6: finish the branch

- [ ] **Step 1: Run the full suite**

Run: `mvn test 2>&1 | tail -15`
Expected: `BUILD SUCCESS`, with 774 tests.

- [ ] **Step 2: Push, and open the pull request**

```bash
git push -u origin feat/freehand-reasoning
gh pr create --base main --title "feat: the Responses API keeps the reasoning, and a session uses one cache" --body "..."
```

The body names issue #69, the two changes and the test count.

- [ ] **Step 3: A manual check for the user**

The suite is offline, so no test proves that the Codex backend accepts the items back. The user runs one turn with `KONACODE_AUTH=codex` and `-Dkonacode.trace=full`, on a task that needs two tool calls. The second request must hold the reasoning item of the first reply, and the provider must answer it with no `400`.

- [ ] **Step 4: Remove the worktree after the merge**

```bash
git worktree remove .worktree/feat-freehand-reasoning
```
