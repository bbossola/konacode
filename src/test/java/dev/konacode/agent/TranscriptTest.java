package dev.konacode.agent;

import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.SystemMessage;
import dev.konacode.llm.Message.ToolMessage;
import dev.konacode.llm.Message.UserMessage;
import dev.konacode.llm.ToolCall;
import dev.konacode.trace.TraceEvent;
import dev.konacode.trace.TraceEvent.TranscriptEdited;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.stream.Stream;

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
        byte[] bytes = "{\"messages\":[{\"role\":\"assistant\",\"text\":\"done\"}]}".getBytes(StandardCharsets.UTF_8);

        assertEquals(List.of(new AssistantMessage("done", List.of())), Transcript.decode(bytes));
    }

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
        assertEquals(List.of("<transcript: konacode used your edit. Messages before the edit: 2. Messages after the edit: 1.>"), lines);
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
        String item = "\"reasoning\" : [ \"" + REASONING.replace("\"", "\\\"") + "\" ]";
        edit(new String(Transcript.encode(EVERY_KIND), StandardCharsets.UTF_8).replace(item, "\"reasoning\" : [ ]"));

        transcript.after(1, 1);

        assertEquals(List.of(), ((AssistantMessage) conversation.messages().get(2)).reasoning());
    }

    @Test
    void eachOfTheFourRefusalsKeepsTheConversationAndWritesItAgain() throws Exception {
        String changedReasoning = new String(Transcript.encode(EVERY_KIND), StandardCharsets.UTF_8).replace("gAAAA", "gBBBB");
        List<String> edits = List.of(
                "not json",
                "{\"messages\":[{\"role\":\"tool\",\"toolCallId\":\"c9\",\"content\":\"x\"}]}",
                "{\"messages\":[{\"role\":\"assistant\",\"text\":\"\",\"toolCalls\":[{\"id\":\"c9\",\"name\":\"run_command\",\"arguments\":\"{}\"}]},"
                        + "{\"role\":\"user\",\"text\":\"x\"}]}",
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

    /** A provider refuses two input items with one id, so a copied item would make every later request fail. */
    @Test
    void aReasoningItemThatTheEditCopiesIsRefused() throws Exception {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, EVERY_KIND.toArray(Message[]::new));
        List<Message> copied = new ArrayList<>(EVERY_KIND);
        copied.add(new AssistantMessage("again", List.of(), List.of(REASONING)));
        edit(new String(Transcript.encode(copied), StandardCharsets.UTF_8));

        assertEquals(List.of("<transcript: konacode did not use your edit. Message 5 holds a reasoning item a second time.>"), transcript.after(1, 1));
    }

    @Test
    void aCallWithTheIdOfAnEarlierCallIsRefused() throws Exception {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, EVERY_KIND.toArray(Message[]::new));
        List<Message> repeated = new ArrayList<>(EVERY_KIND);
        repeated.add(new AssistantMessage("", List.of(new ToolCall("call_1", "run_command", "{}"))));
        repeated.add(new ToolMessage("call_1", "x"));
        edit(new String(Transcript.encode(repeated), StandardCharsets.UTF_8));

        assertEquals(List.of("<transcript: konacode did not use your edit. The call in message 5 has the id of an earlier call.>"), transcript.after(1, 1));
    }

    /** A read of a FIFO waits for a writer, and esc cannot stop that wait, so konacode never opens one. */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aFileThatIsNotARegularFileIsRefusedAtOnce() throws Exception {
        Conversation conversation = new Conversation(SYSTEM);
        Transcript transcript = written(conversation, new UserMessage("hello"));
        Files.delete(file());
        assertEquals(0, new ProcessBuilder("mkfifo", file().toString()).start().waitFor());

        assertEquals(List.of("<transcript: konacode did not use your edit. The file is not a regular file.>"), transcript.after(1, 1));
        assertTrue(Files.isRegularFile(file()), "konacode writes a real file again");
    }
}
