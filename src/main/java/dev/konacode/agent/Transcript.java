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
import dev.konacode.trace.Trace;
import dev.konacode.trace.TraceEvent.TranscriptEdited;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
        byte[] bytes;
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink()) {
                return refuse(turn, "The file is a symbolic link.");
            }
            // A read of a FIFO waits for a writer, and esc cannot stop that wait.
            if (!attributes.isRegularFile()) {
                return refuse(turn, "The file is not a regular file.");
            }
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = in.readNBytes((int) MAX_BYTES + 1);
            }
        } catch (IOException e) {
            return refuse(turn, "konacode cannot read the file.");
        }
        // The bound is on the read and not on the size, so a file that grows after the check cannot pass it.
        if (bytes.length > MAX_BYTES) {
            return refuse(turn, "The file is larger than 16 MB.");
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
        return Optional.of("<transcript: konacode used your edit. Messages before the edit: " + before + ". Messages after the edit: " + edited.size() + ".>");
    }

    /** konacode keeps the messages it had, and writes them again, so a refusal is reported once. */
    private Optional<String> refuse(int turn, String reason) {
        trace.emit(new TranscriptEdited(turn, false, written.size(), 0, reason));
        write();
        return Optional.of("<transcript: konacode did not use your edit. " + reason + ">");
    }

    /**
     * The provider encrypts a reasoning item and refuses one that it did not write, so the model can
     * remove an item and cannot change one. It also refuses two input items with one id, so the
     * model cannot copy one.
     */
    private void checkReasoning(List<Message> edited) throws Refused {
        Set<String> known = new HashSet<>();
        for (Message message : written) {
            if (message instanceof AssistantMessage assistant) {
                known.addAll(assistant.reasoning());
            }
        }
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < edited.size(); index++) {
            if (edited.get(index) instanceof AssistantMessage assistant) {
                for (String item : assistant.reasoning()) {
                    if (!known.contains(item)) {
                        throw new Refused("Message " + (index + 1) + " holds a reasoning item that konacode did not write.");
                    }
                    if (!seen.add(item)) {
                        throw new Refused("Message " + (index + 1) + " holds a reasoning item a second time.");
                    }
                }
            }
        }
    }

    /**
     * A provider refuses a result that does not follow its call, and a call with no result. A call
     * that is open at the end is the call that runs now, so it needs no result yet.
     */
    static Optional<String> pairingFault(List<Message> messages) {
        Set<String> ids = new HashSet<>();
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
                for (ToolCall call : assistant.toolCalls()) {
                    if (!ids.add(call.id())) {
                        return Optional.of("The call in message " + (index + 1) + " has the id of an earlier call.");
                    }
                    open.add(call.id());
                }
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
}
