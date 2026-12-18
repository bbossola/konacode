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
