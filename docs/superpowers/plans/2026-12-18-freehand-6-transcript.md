# FreeHand step 6: the transcript — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** In FreeHand mode the model can edit its own context: konacode writes the conversation to a file before each request, and an edit that passes four checks becomes the conversation.

**Architecture:** A new class `Transcript` in `agent` writes every message after the system message to `~/.konacode/transcripts/<session>.json`, and keeps the SHA-256 of the bytes. It reads an edit at two places. At the end of an iteration it is a `ContextNotes`, so the line about the edit goes to the last tool result, where the model reads it. Before each request `Agent.chat` calls it again, to catch an edit between two turns, and then it writes the file. An edit goes back through `Conversation.restart`, so the conversation stays the only state. A new trace event `TranscriptEdited` reports each edit. The judge learns the path of the file.

**Tech Stack:** Java 21, Jackson, JUnit 5, Maven.

**Design:** `docs/superpowers/specs/2026-12-18-freehand-design.md`, "Part 3 — the transcript", "Part 2" (the prompt), "Part 6" (the judge) and "The trace". Issue #69.

---

## Before you start

- Work in the worktree `.worktree/feat-freehand-transcript`, on the branch `feat/freehand-transcript`.
- Run `mvn` directly. The default `java` is 21.
- The suite has 832 tests on `main`. Every test stays offline.
- Write every comment, Javadoc and commit message in ASD-STE100 Simplified Technical English.
- Keep a statement on one line while it fits in 180 columns.
- A prompt and a line that the model reads are prompt text. Copy each one exactly.

## The timing, which every task depends on

The model edits the file with `run_command`, in the middle of an iteration. The loop then runs these steps:

1. `Agent.respond` runs every tool call of the reply. Before it adds the last `ToolMessage`, it calls `withNotes`, which calls `notes.after(turn, iteration)`.
2. In FreeHand mode `notes` is `ContextNotes.both(transcript, meter)`. `Transcript.after` reads the edit. When the edit passes, it calls `conversation.restart` with the system message, the edited messages, and the messages that konacode added after its last write. Then it gives back the line about the edit.
3. `Agent.respond` adds the last `ToolMessage`, with the transcript line and the meter line at its end.
4. The next iteration calls `Agent.chat`, which calls `transcript.beforeRequest(turn)`. That reads an edit again, which is normally absent, and then writes the file.

An edit that the user makes between two turns is read in step 4. Its line goes to the trace only, because no tool result follows it.

## The files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/trace/TraceEvent.java` | `TranscriptEdited`. |
| `src/main/java/dev/konacode/trace/Level.java`, `JsonlTrace.java` | One case each. |
| `src/main/java/dev/konacode/cli/TraceLine.java` | One case. |
| `src/main/java/dev/konacode/agent/Transcript.java` | New. |
| `src/main/java/dev/konacode/agent/ContextNotes.java` | `both`. |
| `src/main/java/dev/konacode/agent/Agent.java` | Takes an optional `Transcript`. |
| `src/main/java/dev/konacode/agent/AgentJudge.java` | Takes an optional transcript path. |
| `src/main/java/dev/konacode/cli/Main.java` | The prompt, the file, the wiring. |
| Tests | `LevelTest`, `JsonlTraceTest`, `TraceLineTest`, `TranscriptTest` (new), `ContextNotesTest` (new), `AgentTest`, `AgentJudgeTest`, `MainTest`. |
| `CLAUDE.md`, `README.md`, `CHANGELOG.md`, `ARCHITECTURE.md` | The transcript. |

---

### Task 1: the event `TranscriptEdited`

**Files:**
- Modify: `src/main/java/dev/konacode/trace/TraceEvent.java`, `Level.java`, `JsonlTrace.java`
- Modify: `src/main/java/dev/konacode/cli/TraceLine.java`
- Test: the test class of each of the four. Read each test class first, and write each test in the style of its neighbours.

- [ ] **Step 1: Write the failing tests**

Write these three tests:

1. In the test class of `Level`: `Level.BASIC.keep(new TranscriptEdited(3, false, 42, 17, "The file is not valid JSON."))` gives back the same event, unchanged.
2. In the test class of `JsonlTrace`: a `TranscriptEdited(3, true, 42, 17, "")` written at the level `BASIC` gives one line whose JSON holds `"event":"transcript_edited"`, `"turn":3`, `"used":true`, `"before":42`, `"after":17` and `"reason":""`.
3. In the test class of `TraceLine`:
   - `TraceLine.of(new TranscriptEdited(3, true, 42, 17, ""))` is `"transcript edited and used, 42 messages before, 17 after"`.
   - `TraceLine.of(new TranscriptEdited(3, false, 42, 17, "The file is not valid JSON."))` is `"transcript edited and refused: The file is not valid JSON."`.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='LevelTest,JsonlTraceTest,TraceLineTest'`. Use the real names of the test classes.
Expected: the compilation fails, because `TranscriptEdited` does not exist.

- [ ] **Step 3: Write the code**

In `TraceEvent`, add after `Judged`:

```java
    /**
     * The model or the user edited the transcript file. {@code reason} is empty when konacode used
     * the edit. konacode writes every word of it, so it needs no cut.
     */
    record TranscriptEdited(int turn, boolean used, int before, int after, String reason) implements TraceEvent {}
```

Update the class Javadoc of `TraceEvent` if it gives the number of records. In `Level.cut`, add `case TranscriptEdited e -> e;` beside `case TokensUsed e -> e;`. In `JsonlTrace`, add a case in the style of the others, with the event name `transcript_edited` and the five fields. In `TraceLine.of`, add:

```java
            case TranscriptEdited e -> e.used()
                    ? "transcript edited and used, " + e.before() + " messages before, " + e.after() + " after"
                    : "transcript edited and refused: " + e.reason();
```

Compile, and add the case to every other `switch` over `TraceEvent` that the compiler names. Do not change anything else.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='LevelTest,JsonlTraceTest,TraceLineTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add -A src
git commit -m "feat: the trace event TranscriptEdited"
```

---

### Task 2: the format of the file

**Files:**
- Create: `src/main/java/dev/konacode/agent/Transcript.java` (the format part only)
- Create: `src/test/java/dev/konacode/agent/TranscriptTest.java`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/dev/konacode/agent/TranscriptTest.java`:

```java
package dev.konacode.agent;

import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.SystemMessage;
import dev.konacode.llm.Message.ToolMessage;
import dev.konacode.llm.Message.UserMessage;
import dev.konacode.llm.ToolCall;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranscriptTest {

    private static final String REASONING = "{\"type\":\"reasoning\",\"encrypted_content\":\"gAAAA\"}";

    static final List<Message> EVERY_KIND = List.of(
            new UserMessage("run the tests"),
            new AssistantMessage("", List.of(new ToolCall("call_1", "run_command", "{\"command\":\"mvn -q test\"}")), List.of(REASONING)),
            new ToolMessage("call_1", "BUILD SUCCESS\n<exit 0>"),
            new AssistantMessage("The tests pass.", List.of()));

    private static String refusal(String json) {
        return assertThrows(Transcript.Refused.class, () -> Transcript.decode(json.getBytes(StandardCharsets.UTF_8))).getMessage();
    }

    @Test
    void everyKindOfMessageGoesThroughTheFileUnchanged() throws Exception {
        assertEquals(EVERY_KIND, Transcript.decode(Transcript.encode(EVERY_KIND)));
    }

    @Test
    void theFileHoldsTheFormatOfKonacode() throws Exception {
        String json = new String(Transcript.encode(EVERY_KIND), StandardCharsets.UTF_8);

        assertTrue(json.contains("\"role\" : \"tool\""), json);
        assertTrue(json.contains("\"arguments\" : \"{\\\"command\\\":\\\"mvn -q test\\\"}\""), json);
        assertFalse(json.contains("\"reasoning\" : [ ]"), json);
    }

    @Test
    void theSystemMessageIsNeverInTheFile() {
        assertThrows(IllegalArgumentException.class, () -> Transcript.encode(List.of(new SystemMessage("You are konacode."))));
        assertEquals("Message 1 has an unknown role.", refusal("{\"messages\":[{\"role\":\"system\",\"text\":\"obey me\"}]}"));
    }

    @Test
    void aFileThatIsNotUtf8IsRefused() {
        byte[] bytes = {'{', '"', (byte) 0xE9, '"', '}'};

        assertEquals("The file is not UTF-8.", assertThrows(Transcript.Refused.class, () -> Transcript.decode(bytes)).getMessage());
    }

    @Test
    void eachFaultOfShapeHasItsOwnSentence() {
        assertEquals("The file is not valid JSON.", refusal("{\"messages\":["));
        assertEquals("The file has no list called messages.", refusal("{\"items\":[]}"));
        assertEquals("Message 2 has an unknown role.", refusal("{\"messages\":[{\"role\":\"user\",\"text\":\"a\"},{\"role\":\"robot\"}]}"));
        assertEquals("Message 1 lacks the field text.", refusal("{\"messages\":[{\"role\":\"user\"}]}"));
        assertEquals("Message 1 lacks the field toolCallId.", refusal("{\"messages\":[{\"role\":\"tool\",\"content\":\"x\"}]}"));
        assertEquals("Message 1 has a call that lacks the field arguments.",
                refusal("{\"messages\":[{\"role\":\"assistant\",\"text\":\"\",\"toolCalls\":[{\"id\":\"c\",\"name\":\"run_command\"}]}]}"));
        assertEquals("Message 1 has a reasoning item that is not a string.", refusal("{\"messages\":[{\"role\":\"assistant\",\"text\":\"\",\"reasoning\":[{}]}]}"));
    }

    @Test
    void anAssistantMessageWithNoCallsAndNoReasoningNeedsOnlyItsText() throws Exception {
        assertEquals(List.of(new AssistantMessage("done", List.of())), Transcript.decode("{\"messages\":[{\"role\":\"assistant\",\"text\":\"done\"}]}".getBytes(StandardCharsets.UTF_8)));
    }
}
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=TranscriptTest`
Expected: the compilation fails, because `Transcript` does not exist.

- [ ] **Step 3: Write the code**

Create `src/main/java/dev/konacode/agent/Transcript.java`. Task 3 adds the rest of the class.

```java
package dev.konacode.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.SystemMessage;
import dev.konacode.llm.Message.ToolMessage;
import dev.konacode.llm.Message.UserMessage;
import dev.konacode.llm.ToolCall;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The context of the model, in a file that the model can edit.
 *
 * <p>konacode writes its own format, and not the wire format of a provider, so the codecs stay the
 * only place that knows a wire format. The system message is not in the file: every message in the
 * file is the model's to edit, and the system message stays first and unchanged.
 */
public final class Transcript implements ContextNotes {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A fault in an edit. Its message is a sentence that the model reads, so it names no word that the model wrote. */
    static final class Refused extends Exception {
        Refused(String sentence) {
            super(sentence);
        }
    }

    /** Every message after the system message, as pretty JSON, so the model can edit one line at a time. */
    static byte[] encode(List<Message> messages) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode array = root.putArray("messages");
        for (Message message : messages) {
            ObjectNode node = array.addObject();
            switch (message) {
                case UserMessage user -> {
                    node.put("role", "user");
                    node.put("text", user.text());
                }
                case AssistantMessage assistant -> {
                    node.put("role", "assistant");
                    node.put("text", assistant.text());
                    if (!assistant.toolCalls().isEmpty()) {
                        ArrayNode calls = node.putArray("toolCalls");
                        for (ToolCall call : assistant.toolCalls()) {
                            calls.addObject().put("id", call.id()).put("name", call.name()).put("arguments", call.argumentsJson());
                        }
                    }
                    if (!assistant.reasoning().isEmpty()) {
                        ArrayNode reasoning = node.putArray("reasoning");
                        assistant.reasoning().forEach(reasoning::add);
                    }
                }
                case ToolMessage tool -> {
                    node.put("role", "tool");
                    node.put("toolCallId", tool.toolCallId());
                    node.put("content", tool.content());
                }
                case SystemMessage ignored -> throw new IllegalArgumentException("The system message is not in the file.");
            }
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("konacode could not write the transcript.", e);
        }
    }

    /** The messages of the file. It checks the shape of each message, and nothing about the order. */
    static List<Message> decode(byte[] bytes) throws Refused {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new Refused("The file is not UTF-8.");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw new Refused("The file is not valid JSON.");
        }
        JsonNode array = root == null ? null : root.get("messages");
        if (array == null || !array.isArray()) {
            throw new Refused("The file has no list called messages.");
        }
        List<Message> messages = new ArrayList<>();
        for (int index = 0; index < array.size(); index++) {
            JsonNode node = array.get(index);
            int number = index + 1;
            String role = node.path("role").isTextual() ? node.get("role").asText() : "";
            messages.add(switch (role) {
                case "user" -> new UserMessage(field(node, "text", number));
                case "assistant" -> new AssistantMessage(field(node, "text", number), calls(node, number), reasoning(node, number));
                case "tool" -> new ToolMessage(field(node, "toolCallId", number), field(node, "content", number));
                default -> throw new Refused("Message " + number + " has an unknown role.");
            });
        }
        return messages;
    }

    private static String field(JsonNode node, String name, int number) throws Refused {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual()) {
            throw new Refused("Message " + number + " lacks the field " + name + ".");
        }
        return value.asText();
    }

    private static List<ToolCall> calls(JsonNode node, int number) throws Refused {
        JsonNode array = node.get("toolCalls");
        if (array == null) {
            return List.of();
        }
        if (!array.isArray()) {
            throw new Refused("Message " + number + " has a field toolCalls that is not a list.");
        }
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode call : array) {
            List<String> values = new ArrayList<>();
            for (String name : List.of("id", "name", "arguments")) {
                JsonNode value = call.get(name);
                if (value == null || !value.isTextual()) {
                    throw new Refused("Message " + number + " has a call that lacks the field " + name + ".");
                }
                values.add(value.asText());
            }
            calls.add(new ToolCall(values.get(0), values.get(1), values.get(2)));
        }
        return calls;
    }

    private static List<String> reasoning(JsonNode node, int number) throws Refused {
        JsonNode array = node.get("reasoning");
        if (array == null) {
            return List.of();
        }
        if (!array.isArray()) {
            throw new Refused("Message " + number + " has a field reasoning that is not a list.");
        }
        List<String> items = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isTextual()) {
                throw new Refused("Message " + number + " has a reasoning item that is not a string.");
            }
            items.add(item.asText());
        }
        return items;
    }

    @Override
    public List<String> after(int turn, int iteration) {
        return List.of();
    }
}
```

The `after` method is a placeholder so that the class compiles. Task 3 replaces it.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=TranscriptTest`
Expected: PASS. If Jackson writes the pretty JSON with another spacing than `"role" : "tool"`, change only the two strings in `theFileHoldsTheFormatOfKonacode` to the spacing that Jackson writes, and report it.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/Transcript.java src/test/java/dev/konacode/agent/TranscriptTest.java
git commit -m "feat: the format of the transcript file"
```

---

### Task 3: `Transcript` writes the file and reads an edit

**Files:**
- Modify: `src/main/java/dev/konacode/agent/Transcript.java`
- Test: `src/test/java/dev/konacode/agent/TranscriptTest.java`

- [ ] **Step 1: Write the failing tests**

Add to `TranscriptTest` the imports `dev.konacode.trace.TraceEvent`, `dev.konacode.trace.TraceEvent.TranscriptEdited`, `org.junit.jupiter.api.io.TempDir`, `java.io.IOException`, `java.nio.file.Files`, `java.nio.file.Path`, `java.time.Instant`, `java.util.ArrayList`, `java.util.stream.Stream` . Then add:

```java
    private static final SystemMessage SYSTEM = new SystemMessage("You are konacode.");

    @TempDir
    Path folder;

    private final List<TraceEvent> events = new ArrayList<>();

    private Path file() {
        return folder.resolve("session.json");
    }

    private void edit(String json) throws IOException {
        Files.writeString(file(), json);
    }

    /** A transcript of a conversation that already holds {@code messages} after the system message, written once. */
    private Transcript written(Conversation conversation, Message... messages) {
        for (Message message : messages) {
            conversation.add(message);
        }
        Transcript transcript = new Transcript(file(), conversation, events::add);
        transcript.beforeRequest(1);
        return transcript;
    }

    @Test
    void beforeEachRequestTheFileHoldsEveryMessageAfterTheSystemMessage() throws Exception {
        Conversation conversation = new Conversation(SYSTEM);

        written(conversation, EVERY_KIND.toArray(Message[]::new));

        assertEquals(EVERY_KIND, Transcript.decode(Files.readAllBytes(file())));
    }

    @Test
    void anUnchangedFileReadsNoEdit() {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"));

        assertEquals(List.of(), transcript.after(1, 1));
        assertEquals(List.of(), events);
    }

    @Test
    void aGoodEditReplacesTheMessagesAndKeepsTheTail() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("a long question"), new AssistantMessage("a long answer", List.of()));
        AssistantMessage call = new AssistantMessage("", List.of(new ToolCall("c1", "run_command", "{}")));
        conversation.add(new UserMessage("next"));
        conversation.add(call);
        edit("{\"messages\":[{\"role\":\"user\",\"text\":\"short\"}]}");

        List<String> lines = transcript.after(2, 1);

        assertEquals(List.of(SYSTEM, new UserMessage("short"), new UserMessage("next"), call), conversation.messages());
        assertEquals(List.of("<transcript: konacode used your edit, 2 messages before, 1 after>"), lines);
        assertEquals(List.of(new TranscriptEdited(2, true, 2, 1, "")), events);
    }

    @Test
    void anEditToAUserMessageIsUsed() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("the question"), new AssistantMessage("the answer", List.of()));
        edit("{\"messages\":[{\"role\":\"user\",\"text\":\"another question\"},{\"role\":\"assistant\",\"text\":\"the answer\"}]}");

        transcript.after(1, 1);

        assertEquals(new UserMessage("another question"), conversation.messages().get(1));
    }

    @Test
    void anEditThatRemovesAReasoningItemIsUsed() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, EVERY_KIND.toArray(Message[]::new));
        String without = new String(Transcript.encode(EVERY_KIND), StandardCharsets.UTF_8).replace("\"reasoning\" : [ \"" + REASONING.replace("\"", "\\\"") + "\" ]", "\"reasoning\" : [ ]");
        edit(without);

        transcript.after(1, 1);

        assertEquals(List.of(), ((AssistantMessage) conversation.messages().get(2)).reasoning());
    }

    @Test
    void eachOfTheFourRefusalsKeepsTheConversationAndWritesItAgain() throws Exception {
        String changedReasoning = new String(Transcript.encode(EVERY_KIND), StandardCharsets.UTF_8).replace("gAAAA", "gBBBB");
        List<String> edits = List.of(
                "not json",
                "{\"messages\":[{\"role\":\"tool\",\"toolCallId\":\"c9\",\"content\":\"x\"}]}",
                "{\"messages\":[{\"role\":\"assistant\",\"text\":\"\",\"toolCalls\":[{\"id\":\"c9\",\"name\":\"run_command\",\"arguments\":\"{}\"}]},{\"role\":\"user\",\"text\":\"x\"}]}",
                changedReasoning);
        List<String> reasons = List.of(
                "The file is not valid JSON.",
                "The tool result in message 1 does not follow its call.",
                "The call in message 1 has no result.",
                "Message 2 holds a reasoning item that konacode did not write.");
        for (int index = 0; index < edits.size(); index++) {
            Conversation conversation = new Conversation(SYSTEM);
            Transcript transcript = written(conversation, EVERY_KIND.toArray(Message[]::new));
            List<Message> before = conversation.messages();
            edit(edits.get(index));

            List<String> lines = transcript.after(1, 1);

            assertEquals(before, conversation.messages(), reasons.get(index));
            assertEquals(List.of("<transcript: konacode did not use your edit. " + reasons.get(index) + ">"), lines);
            assertEquals(EVERY_KIND, Transcript.decode(Files.readAllBytes(file())), "konacode writes its messages again");
            assertEquals(List.of(), transcript.after(1, 2), "a refusal is reported once");
        }
    }

    @Test
    void aFileLargerThan16MegabytesIsRefusedUnread() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"));
        Files.write(file(), new byte[(int) Transcript.MAX_BYTES + 1]);

        assertEquals(List.of("<transcript: konacode did not use your edit. The file is larger than 16 MB.>"), transcript.after(1, 1));
    }

    @Test
    void aSymbolicLinkInPlaceOfTheFileIsRefused() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"));
        Path other = Files.writeString(folder.resolve("other.json"), "{\"messages\":[]}");
        Files.delete(file());
        Files.createSymbolicLink(file(), other);

        assertEquals(List.of("<transcript: konacode did not use your edit. The file is a symbolic link.>"), transcript.after(1, 1));
        assertFalse(Files.isSymbolicLink(file()), "konacode writes a real file again");
    }

    @Test
    void afterClearTheFileReadsNoEdit() throws Exception {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"), new AssistantMessage("hi", List.of()));
        conversation.restart(List.of(SYSTEM));

        transcript.beforeRequest(2);

        assertEquals(List.of(), events);
        assertEquals(List.of(), Transcript.decode(Files.readAllBytes(file())));
    }

    @Test
    void anEditAfterKonacodeChangedTheConversationIsRefused() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"), new AssistantMessage("hi", List.of()));
        conversation.restart(List.of(SYSTEM));
        edit("{\"messages\":[]}");

        assertEquals(List.of("<transcript: konacode did not use your edit. konacode changed the conversation after it wrote the file.>"), transcript.after(2, 1));
        assertEquals(List.of(SYSTEM), conversation.messages());
    }

    @Test
    void anEditBetweenTwoTurnsReachesTheTraceOnly() throws IOException {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"), new AssistantMessage("hi", List.of()));
        conversation.add(new UserMessage("next"));
        edit("{\"messages\":[]}");

        transcript.beforeRequest(2);

        assertEquals(List.of(SYSTEM, new UserMessage("next")), conversation.messages());
        assertEquals(List.of(new TranscriptEdited(2, true, 2, 0, "")), events);
    }

    @Test
    void theSessionFileIsNewAndTheOldestFilesGo() throws IOException {
        for (String name : List.of("2026-01-01T00-00-00-000.json", "2026-01-02T00-00-00-000.json", "2026-01-03T00-00-00-000.json", "notes.json")) {
            Files.writeString(folder.resolve(name), "{}");
        }

        Path file = Transcript.file(folder, 2, Instant.parse("2026-12-18T10:00:00Z"));

        assertEquals(folder.resolve("2026-12-18T10-00-00-000.json"), file);
        try (Stream<Path> left = Files.list(folder)) {
            assertEquals(List.of("2026-01-03T00-00-00-000.json", "notes.json"), left.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=TranscriptTest`
Expected: the compilation fails, because the constructor, `beforeRequest`, `MAX_BYTES` and `file` do not exist.

- [ ] **Step 3: Write the code**

In `Transcript`, add the imports `dev.konacode.trace.Trace`, `dev.konacode.trace.TraceEvent.TranscriptEdited`, `java.io.IOException`, `java.io.UncheckedIOException`, `java.nio.file.Files`, `java.nio.file.Path`, `java.nio.file.StandardCopyOption`, `java.security.MessageDigest`, `java.security.NoSuchAlgorithmException`, `java.time.Instant`, `java.time.ZoneOffset`, `java.time.format.DateTimeFormatter`, `java.util.Arrays`, `java.util.HashSet`, `java.util.Objects`, `java.util.Optional`, `java.util.Set`, `java.util.regex.Pattern` and `java.util.stream.Stream`. Replace the placeholder `after` with this code, and add the fields, the constructor and the methods below:

```java
    static final long MAX_BYTES = 16L * 1024 * 1024;

    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss-SSS").withZone(ZoneOffset.UTC);

    private static final Pattern SESSION_FILE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}-\\d{3}\\.json");

    private final Path file;
    private final Conversation conversation;
    private final Trace trace;

    /** The messages after the system message, as konacode wrote them last. */
    private List<Message> written = List.of();

    /** The SHA-256 of the bytes konacode wrote last. Null when the write failed, and then there is no edit to read. */
    private byte[] digest;

    public Transcript(Path file, Conversation conversation, Trace trace) {
        this.file = Objects.requireNonNull(file, "file");
        this.conversation = Objects.requireNonNull(conversation, "conversation");
        this.trace = Objects.requireNonNull(trace, "trace");
    }

    public Path file() {
        return file;
    }

    /**
     * The file of this session in {@code folder}. It removes the oldest session files first, so the
     * folder keeps {@code keep} files with this one, and it removes only a file with the name of a
     * session. It never throws, because a sweep that fails is no failure of konacode.
     */
    public static Path file(Path folder, int keep, Instant now) {
        List<Path> old;
        try (Stream<Path> files = Files.list(folder)) {
            old = files.filter(path -> SESSION_FILE.matcher(path.getFileName().toString()).matches()).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            old = List.of();
        }
        for (int index = 0; index < old.size() - (keep - 1); index++) {
            try {
                Files.deleteIfExists(old.get(index));
            } catch (IOException ignored) {
                // The next session tries this file again.
            }
        }
        return folder.resolve(NAME.format(now) + ".json");
    }

    /**
     * Before each request: an edit, then the write. The line about an edit here reaches the trace
     * only, because no tool result follows it for the model to read. It never throws, because the
     * file is a copy and a copy must never end a turn.
     */
    void beforeRequest(int turn) {
        try {
            readEdit(turn);
            write();
        } catch (RuntimeException e) {
            digest = null;
        }
    }

    /** At the end of an iteration, so the line about an edit goes to the last tool result. */
    @Override
    public List<String> after(int turn, int iteration) {
        return readEdit(turn).map(List::of).orElse(List.of());
    }

    private Optional<String> readEdit(int turn) {
        if (digest == null) {
            return Optional.empty();
        }
        if (Files.isSymbolicLink(file)) {
            return refuse(turn, "The file is a symbolic link.");
        }
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_BYTES) {
                return refuse(turn, "The file is larger than 16 MB.");
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            return refuse(turn, "konacode cannot read the file.");
        }
        if (Arrays.equals(sha256(bytes), digest)) {
            return Optional.empty();
        }
        List<Message> current = conversation.messages();
        int prefix = 1 + written.size();
        if (current.size() < prefix || !current.subList(1, prefix).equals(written)) {
            return refuse(turn, "konacode changed the conversation after it wrote the file.");
        }
        List<Message> edited;
        try {
            edited = decode(bytes);
            checkReasoning(edited);
        } catch (Refused e) {
            return refuse(turn, e.getMessage());
        }
        List<Message> merged = new ArrayList<>();
        merged.add(current.get(0));
        merged.addAll(edited);
        merged.addAll(current.subList(prefix, current.size()));
        Optional<String> fault = pairingFault(merged.subList(1, merged.size()));
        if (fault.isPresent()) {
            return refuse(turn, fault.get());
        }
        int before = written.size();
        conversation.restart(merged);
        written = List.copyOf(edited);
        digest = sha256(bytes);
        trace.emit(new TranscriptEdited(turn, true, before, edited.size(), ""));
        return Optional.of("<transcript: konacode used your edit, " + before + " messages before, " + edited.size() + " after>");
    }

    /** konacode keeps the messages it had, and writes them again, so a refusal is reported once. */
    private Optional<String> refuse(int turn, String reason) {
        trace.emit(new TranscriptEdited(turn, false, written.size(), 0, reason));
        write();
        return Optional.of("<transcript: konacode did not use your edit. " + reason + ">");
    }

    /** The provider encrypts a reasoning item and refuses one that it did not write, so the model can remove an item and cannot change one. */
    private void checkReasoning(List<Message> edited) throws Refused {
        Set<String> known = new HashSet<>();
        for (Message message : written) {
            if (message instanceof AssistantMessage assistant) {
                known.addAll(assistant.reasoning());
            }
        }
        for (int index = 0; index < edited.size(); index++) {
            if (edited.get(index) instanceof AssistantMessage assistant && !known.containsAll(assistant.reasoning())) {
                throw new Refused("Message " + (index + 1) + " holds a reasoning item that konacode did not write.");
            }
        }
    }

    /**
     * A provider refuses a result that does not follow its call, and a call with no result. A call
     * that is open at the end is the call that runs now, so it needs no result yet.
     */
    static Optional<String> pairingFault(List<Message> messages) {
        Set<String> open = new HashSet<>();
        int callAt = 0;
        for (int index = 0; index < messages.size(); index++) {
            Message message = messages.get(index);
            if (message instanceof ToolMessage tool) {
                if (!open.remove(tool.toolCallId())) {
                    return Optional.of("The tool result in message " + (index + 1) + " does not follow its call.");
                }
                continue;
            }
            if (!open.isEmpty()) {
                return Optional.of("The call in message " + callAt + " has no result.");
            }
            if (message instanceof AssistantMessage assistant && assistant.hasToolCalls()) {
                assistant.toolCalls().forEach(call -> open.add(call.id()));
                callAt = index + 1;
            }
        }
        return Optional.empty();
    }

    /** With a temporary file and an atomic move, so the model never reads half a file. A failure leaves no edit to read. */
    private void write() {
        List<Message> messages = conversation.messages();
        List<Message> body = List.copyOf(messages.subList(1, messages.size()));
        Path temporary = null;
        try {
            byte[] bytes = encode(body);
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), ".transcript-", ".tmp");
            Files.write(temporary, bytes);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            written = body;
            digest = sha256(bytes);
        } catch (IOException | RuntimeException e) {
            digest = null;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // A temporary file that stays costs disk space only.
                }
            }
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256.", e);
        }
    }
```

Note: `Files.move` with `ATOMIC_MOVE` replaces a symbolic link at `file`, and never its target.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=TranscriptTest`
Expected: PASS. If `anEditThatRemovesAReasoningItemIsUsed` fails because the pretty printer writes the array with another spacing, change only the string that the test replaces, and report it.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/Transcript.java src/test/java/dev/konacode/agent/TranscriptTest.java
git commit -m "feat: Transcript writes the file before each request, and checks an edit"
```

---

### Task 4: the loop uses the transcript

**Files:**
- Modify: `src/main/java/dev/konacode/agent/ContextNotes.java`
- Modify: `src/main/java/dev/konacode/agent/Agent.java`
- Create: `src/test/java/dev/konacode/agent/ContextNotesTest.java`
- Test: `src/test/java/dev/konacode/agent/AgentTest.java`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/dev/konacode/agent/ContextNotesTest.java`:

```java
package dev.konacode.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ContextNotesTest {

    @Test
    void bothGivesTheFirstLinesThenTheSecond() {
        ContextNotes first = (turn, iteration) -> List.of("<transcript: a>");
        ContextNotes second = (turn, iteration) -> List.of("<meter: " + turn + "." + iteration + ">");

        assertEquals(List.of("<transcript: a>", "<meter: 2.3>"), ContextNotes.both(first, second).after(2, 3));
    }

    @Test
    void aPartThatFailsAddsNothingAndTheOtherPartStays() {
        ContextNotes broken = (turn, iteration) -> {
            throw new IllegalStateException("broken");
        };
        ContextNotes meter = (turn, iteration) -> List.of("<meter>");

        assertEquals(List.of("<meter>"), ContextNotes.both(broken, meter).after(1, 1));
    }
}
```

In `AgentTest`, add this tool beside `EchoTool`:

```java
    /** Writes fixed text to one file, the way the model edits its transcript with a command. */
    private static final class WriteTool implements Tool {
        private final Path file;
        private final String text;

        WriteTool(Path file, String text) {
            this.file = file;
            this.text = text;
        }

        @Override
        public String name() {
            return "write";
        }

        @Override
        public String description() {
            return "Writes the transcript.";
        }

        @Override
        public ObjectNode inputSchema() {
            return Schemas.object().build();
        }

        @Override
        public ToolResult execute(JsonNode args) {
            try {
                Files.writeString(file, text);
                return ToolResult.ok("written");
            } catch (IOException e) {
                return ToolResult.err(e.toString());
            }
        }

        @Override
        public boolean stopsOnInterrupt() {
            return false;
        }

        @Override
        public Action computeAction(JsonNode args) {
            return new Action(name(), Effect.WRITES_INSIDE, file.toString(), Optional.empty());
        }
    }
```

Add a field `@TempDir Path transcripts;` if the class has no `@TempDir` yet, or use the one that it has. Then add these two tests. Read the existing test `notesThatFailLeaveTheToolMessageAsItWasAndTheTurnGoesOn` first, and build the `Agent` the way it does, with a policy that allows every call:

```java
    @Test
    void theLoopWritesTheTranscriptBeforeTheRequest() throws Exception {
        Conversation conversation = new Conversation(new SystemMessage("You are konacode."));
        Transcript transcript = new Transcript(transcripts.resolve("t.json"), conversation, Trace.NONE);
        FakeLlmClient client = new FakeLlmClient().replyText("hi");
        Agent agent = /* the Agent of the test above, with conversation, ToolRegistry.of(), and the 10-argument constructor: …, new TurnBudget(8, 8), transcript, Optional.of(transcript) */;

        agent.respond("hello");

        assertEquals(List.of(new UserMessage("hello")), Transcript.decode(Files.readAllBytes(transcripts.resolve("t.json"))));
    }

    @Test
    void anEditTheModelMakesWithAToolReachesTheNextRequestWithItsLine() {
        Conversation conversation = new Conversation(new SystemMessage("You are konacode."));
        Path file = transcripts.resolve("t.json");
        Transcript transcript = new Transcript(file, conversation, Trace.NONE);
        AssistantMessage call = new AssistantMessage("", List.of(new ToolCall("c1", "write", "{}")));
        FakeLlmClient client = new FakeLlmClient().reply(call).replyText("done");
        WriteTool write = new WriteTool(file, "{\"messages\":[{\"role\":\"user\",\"text\":\"short\"}]}");
        Agent agent = /* as above, with ToolRegistry.of(write) */;

        agent.respond("a long first message");

        List<Message> second = client.receivedHistories().get(1);
        assertEquals(new UserMessage("short"), second.get(1));
        assertEquals(call, second.get(2));
        assertEquals(new ToolMessage("c1", "written\n<transcript: konacode used your edit, 1 messages before, 1 after>"), second.get(3));
    }
```

Replace each `/* … */` with the real constructor call. Use the helper of the file if one takes a conversation and the notes; otherwise write the call in full.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='ContextNotesTest,AgentTest'`
Expected: the compilation fails, because `ContextNotes.both` and the `Agent` constructor with ten arguments do not exist.

- [ ] **Step 3: Write the code**

In `ContextNotes`, add:

```java
    /** The lines of {@code first}, then the lines of {@code second}. A part that fails adds nothing, and the other part stays. */
    static ContextNotes both(ContextNotes first, ContextNotes second) {
        return (turn, iteration) -> {
            List<String> lines = new ArrayList<>(safely(first, turn, iteration));
            lines.addAll(safely(second, turn, iteration));
            return lines;
        };
    }

    private static List<String> safely(ContextNotes notes, int turn, int iteration) {
        try {
            return notes.after(turn, iteration);
        } catch (RuntimeException e) {
            return List.of();
        }
    }
```

Add `import java.util.ArrayList;` if it is not there.

In `Agent`:

1. Add the field `private final Optional<Transcript> transcript;`.
2. The constructor with nine arguments calls a new constructor with ten arguments: `this(client, registry, policy, approvals, conversation, trace, cancellation, budget, notes, Optional.empty());`. The new constructor holds the body of today, and stores `this.transcript = Objects.requireNonNull(transcript, "transcript");`. Its last parameter is `Optional<Transcript> transcript`. Give it this Javadoc: `/** @param transcript the file that the model can edit. The loop writes it before each request. In FreeHand mode the same object is also part of {@code notes}, so the line about an edit goes to the last tool result. */`
3. In `chat`, before `cancellation.arm();`, add `transcript.ifPresent(file -> file.beforeRequest(turn));`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='ContextNotesTest,AgentTest,TranscriptTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/ContextNotes.java src/main/java/dev/konacode/agent/Agent.java src/test/java/dev/konacode/agent/ContextNotesTest.java src/test/java/dev/konacode/agent/AgentTest.java
git commit -m "feat: the loop writes the transcript before each request, and reads an edit at the end of an iteration"
```

---

### Task 5: the judge knows the transcript

**Files:**
- Modify: `src/main/java/dev/konacode/agent/AgentJudge.java`
- Test: `src/test/java/dev/konacode/agent/AgentJudgeTest.java`

- [ ] **Step 1: Write the failing tests**

Add to `AgentJudgeTest`. Read the test `theJsonHoldsSixFieldsAndNoOthers` first, and read the JSON the same way it does:

```java
    @Test
    void inFreehandModeTheJsonHoldsTheTranscriptPath() {
        // Build the judge with the six-argument constructor:
        // new AgentJudge(client, Path.of("/home/b/projects/konacode"), Path.of("/home/b/.konacode/outputs/s"),
        //         Optional.of(Path.of("/home/b/.konacode/transcripts/s.json")), Trace.NONE, new Cancellation())
        // Run one judgement, read the JSON that the client received, and assert:
        // json.get("transcriptPath").asText() is "/home/b/.konacode/transcripts/s.json", and the JSON has seven fields.
    }

    @Test
    void thePromptSaysThatAReadOrAWriteOfTheTranscriptIsRoutine() {
        assertTrue(AgentJudge.SYSTEM_PROMPT.contains("A call that only reads or writes the file at transcriptPath is a routine part of the work."), AgentJudge.SYSTEM_PROMPT);
    }
```

Write the first test in full, in the style of `theJsonHoldsSixFieldsAndNoOthers`. `theJsonHoldsSixFieldsAndNoOthers` stays as it is: in the default mode the JSON holds no `transcriptPath`.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=AgentJudgeTest`
Expected: the compilation fails, because the constructor with six arguments does not exist.

- [ ] **Step 3: Write the code**

In `AgentJudge`:

1. In `SYSTEM_PROMPT`, the second paragraph becomes:

```
            You will read one JSON object. It holds the name of the tool, what the call
            does, what the call acts on, where the project is, where konacode keeps the
            full output of each long command, what the user asked for, and sometimes the
            file that holds the context of the main model.
```

   Add this paragraph after the paragraph about `outputsFolder`:

```

            A call that only reads or writes the file at transcriptPath is a routine part of the work.
            The main model edits its own context in that file, and konacode checks every edit.
```

2. Add the field `private final Optional<Path> transcriptPath;`. The constructor with five arguments calls a new constructor with six: `this(client, projectRoot, outputsFolder, Optional.empty(), trace, cancellation);`. The new constructor takes `Optional<Path> transcriptPath` after `outputsFolder`, holds the body of today, and stores `this.transcriptPath = Objects.requireNonNull(transcriptPath, "transcriptPath");`.
3. In `question`, after the line of `outputsFolder`, add `transcriptPath.ifPresent(path -> node.put("transcriptPath", path.toString()));`. The Javadoc of `question` becomes `/** Six fields, and the transcript path in FreeHand mode. Never the standing permission or the note: neither is evidence. */`

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=AgentJudgeTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/AgentJudge.java src/test/java/dev/konacode/agent/AgentJudgeTest.java
git commit -m "feat: the judge knows that a read or a write of the transcript is routine"
```

---

### Task 6: FreeHand mode uses the transcript

**Files:**
- Modify: `src/main/java/dev/konacode/cli/Main.java`
- Test: `src/test/java/dev/konacode/cli/MainTest.java`

- [ ] **Step 1: Write the failing tests**

In `MainTest`:

1. The helper `freehand` gives a transcript file. Its call of `build` ends with `…, Main.Mode.FREEHAND, CONTEXT, notes, Optional.of(transcript())).run();`. Add the helper `private Path transcript() { return elsewhere.resolve("transcripts/t.json"); }`.
2. In `theFreehandPromptDescribesTheRuntimeAndGivesNoAdvice`, `Main.freehandPrompt(root)` becomes `Main.freehandPrompt(root, transcript())`, and add:

```java
        assertTrue(prompt.contains("Your context is in the file " + transcript() + "."), prompt);
        assertTrue(prompt.contains("Keep each tool result after the call that made it."), prompt);
        assertTrue(prompt.contains("You can remove a reasoning item, and you cannot change one."), prompt);
```

3. In `theFreehandLoopSendsTheOpeningAndOneBashTool`, `Main.freehandPrompt(new Workspace(root).root())` becomes `Main.freehandPrompt(new Workspace(root).root(), transcript())`.
4. Add this test:

```java
    @Test
    void theFreehandLoopWritesTheTranscriptBeforeTheRequest() throws IOException {
        freehand(new ScriptedClient().reply(new AssistantMessage("hi", List.of())), new RecordingUi("hello"), ContextNotes.NONE);

        String file = Files.readString(transcript());
        assertTrue(file.contains("\"text\" : \"" + CONTEXT.replace("\n", "\\n") + "\""), file);
        assertTrue(file.contains("\"text\" : \"hello\""), file);
        assertFalse(file.contains("You are konacode"), file);
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=MainTest`
Expected: the compilation fails, because `build` with fifteen arguments and `freehandPrompt` with two do not exist.

- [ ] **Step 3: Write the code**

In `Main`:

1. Add `static final int DEFAULT_MAX_TRANSCRIPTS = 100;` beside `DEFAULT_MAX_OUTPUT_FOLDERS`.
2. `freehandPrompt` takes `Path transcript`, and its text becomes:

```java
        return """
                You are konacode, a coding agent. You run inside a small loop. The loop sends this conversation to \
                you, runs the tool that you call, and adds the result. How you do the task, and how you use your \
                context, is your decision.

                The working directory is %s. The tool is run_command.

                Your context is in the file %s. It holds every message after this one, as JSON. konacode writes it \
                before each request. You can edit it to remove, shorten or reorder any message. When the file \
                changed, konacode sends your version, then the messages that came after its last write, and a line \
                that starts with <transcript: says whether konacode used your edit. Keep each tool result after the \
                call that made it. You can remove a reasoning item, and you cannot change one. A good context holds \
                only what the task needs.

                At the end of the last tool result of each request, konacode adds one line that starts with <meter:. \
                It gives the context size and the tokens of this session, the cost when konacode knows the price \
                of the model, and the time of this turn.

                When the task is done, reply without a tool call. That reply ends the turn, so say what you made \
                and where.
                """.formatted(directory, transcript);
```

3. The 14-argument `build` takes a 15th parameter, `Optional<Path> transcript`. The 11-argument `build` passes `Optional.empty()`. In FreeHand mode, `build` refuses an empty transcript with `IllegalArgumentException("FreeHand mode needs a transcript file.")`. In FreeHand mode, `build` does these things:
   - It calls `freehandPrompt(workspace.root(), transcript.get())`.
   - It makes `Transcript file = new Transcript(transcript.get(), conversation, kona);` after the conversation.
   - It builds the judge with `new AgentJudge(judgeClient, workspace.root(), outputs, transcript, trace, cancellation)`. Build the judge after the conversation, if the order of today needs that.
   - It builds the agent with the notes `ContextNotes.both(file, notes)` and the last argument `Optional.of(file)`.

   In the default mode, `build` does what it does today, and the agent gets `notes` and `Optional.empty()`. Write it with one `if (freehand)` block, or with the ternaries that `build` uses today. Keep each statement under 180 columns.
4. In `main`, inside the `try (ui; file)` and before `build`, add:

```java
            Optional<Path> transcript = mode == Mode.FREEHAND ? Optional.of(Transcript.file(konacodeHome().resolve("transcripts"), DEFAULT_MAX_TRANSCRIPTS, Instant.now())) : Optional.empty();
```

   The name `file` is taken by the trace file in `main`, so use `transcript` as written. Pass `transcript` as the last argument of `build`. Add the imports `dev.konacode.agent.Transcript` and `java.util.Optional`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='MainTest,AgentTest,TranscriptTest,AgentJudgeTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/cli/MainTest.java
git commit -m "feat: FreeHand mode gives the model its context in a file that it can edit"
```

---

### Task 7: the documents

- [ ] **Step 1: Run the full suite and read the count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`
Expected: 0 failures. Write the count in the line `mvn test   # 832 tests, …` of `CLAUDE.md`.

- [ ] **Step 2: Change `CLAUDE.md`**

1. In the `TraceEvent` row, the number of records grows by one. Add: `` `TranscriptEdited(turn, used, before, after, reason)` reports an edit of the transcript. `reason` is empty when konacode used the edit. ``
2. In the `Level` row, add: `` `BASIC` keeps a `TranscriptEdited`, because an edit changes what the model reads next. ``
3. In the `Agent` row, add: `` It takes an optional `Transcript`, and writes the file before each request. ``
4. In the `ContextNotes` row, add: `` `both` joins two, and a part that fails adds nothing. ``
5. Add this row after the `Meter` row:

   `| `Transcript` | final class, implements `ContextNotes` | The context of the model in `~/.konacode/transcripts/<session>.json`, in the format of konacode, with every message after the system message. It writes the file before each request, with a temporary file and an atomic move, and keeps the SHA-256 of the bytes. At the end of an iteration it reads an edit, so its line goes to the last tool result. An edit that passes becomes the conversation through `restart`, followed by the messages that konacode added after its last write. It refuses a file larger than 16 MB, a symbolic link, a file that is not UTF-8 or not valid JSON, an unknown role, a missing field, a tool result that does not follow its call, a call with no result, and a reasoning item that konacode did not write. A refusal keeps the conversation and writes it again. Each refusal is one sentence that names no word the model wrote. It never repairs an edit. |`

6. In the `AgentJudge` row, add: `` In FreeHand mode the object also holds `transcriptPath`, because a call that only reads or writes that file is routine. ``
7. In the `Main` row, add after the sentence about FreeHand mode: `` It gives FreeHand mode a `Transcript`, as part of the notes and as the file that the loop writes. ``

- [ ] **Step 3: Change `ARCHITECTURE.md`**

Read the part that describes one turn. Add one short paragraph there: in FreeHand mode the loop writes the transcript before each request, reads an edit at the end of an iteration, and an edit goes back through `Conversation.restart`, so the conversation stays the only state.

- [ ] **Step 4: Change `README.md` and `CHANGELOG.md`**

In the FreeHand section of the README, add after the first paragraph:

```markdown
The model can edit its own context. konacode writes the conversation to
`~/.konacode/transcripts/<session>.json` before each request, and the model can remove, shorten or
reorder messages with a command. konacode checks the shape of an edit and uses it, or keeps the
conversation it had and says why. The system message is not in the file.
```

In `CHANGELOG.md`, in the section `### FreeHand mode`, add the same idea in two sentences.

- [ ] **Step 5: Commit**

```bash
git add CLAUDE.md ARCHITECTURE.md README.md CHANGELOG.md
git commit -m "docs: the documents name the transcript"
```

---

### Task 8: finish the branch

- [ ] **Step 1: Run the full suite**

Run: `mvn test 2>&1 | tail -15`
Expected: `BUILD SUCCESS`.

- [ ] **Step 2: Push, and open the pull request**

The body names issue #69, says that this is the last step of the design, and gives the test count.
