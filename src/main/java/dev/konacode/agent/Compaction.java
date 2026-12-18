package dev.konacode.agent;

import dev.konacode.llm.LlmClient;
import dev.konacode.llm.LlmException;
import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.UserMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Replaces the conversation with its opening and a summary the model wrote.
 *
 * <p>It lives here because {@link Cancellation#arm} is package-private: only this package decides
 * where an interrupt is safe. It sends no tool, so the model cannot act while it summarizes. It
 * lets an {@link LlmException} through, so the caller reads a typed failure, and the conversation
 * stays as it was.
 */
public final class Compaction {

    /** Prompt text, and not a comment. A test pins it. */
    static final String PROMPT = """
            Summarize this conversation for yourself, so that you can continue the work from the summary alone.
            Answer with text only. Do not call a tool.
            Include what the user asked for, what is done, and what is not done.
            Include every file you changed, and what you changed in it.
            Include the facts a next step needs: paths, names, and decisions.
            Leave out the contents of files and the output of commands.
            """;

    /** The user turn that carries the summary. The pair below is the shape {@code /skill} uses. */
    static final String FRAME = "This is the summary of the conversation so far. Continue from it.\n\n";

    /** Public, because the opening of FreeHand mode uses the same reply after its context block. */
    public static final String ACKNOWLEDGEMENT = "Understood.";

    private final LlmClient client;
    private final List<Message> opening;
    private final Conversation conversation;
    private final Cancellation cancellation;

    /** @param opening the messages before the first message the user typed. In the default mode it is the system message only. */
    public Compaction(LlmClient client, List<Message> opening, Conversation conversation, Cancellation cancellation) {
        this.client = Objects.requireNonNull(client, "client");
        this.opening = List.copyOf(opening);
        this.conversation = Objects.requireNonNull(conversation, "conversation");
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
    }

    /**
     * Asks the model for the summary, and restarts the conversation with it.
     *
     * @return the summary, or empty when the conversation holds the opening only
     * @throws LlmException when the provider fails, or when the reply holds no summary
     */
    public Optional<String> compact() {
        List<Message> history = conversation.messages();
        if (history.size() <= opening.size()) {
            return Optional.empty();
        }
        List<Message> request = new ArrayList<>(history);
        request.add(new UserMessage(PROMPT));
        AssistantMessage reply = chat(request);
        if (reply.hasToolCalls() || reply.text().isBlank()) {
            throw new LlmException("The model gave no summary.");
        }
        String summary = reply.text().strip();
        List<Message> restarted = new ArrayList<>(opening);
        restarted.add(new UserMessage(FRAME + summary));
        restarted.add(new AssistantMessage(ACKNOWLEDGEMENT, List.of()));
        conversation.restart(restarted);
        return Optional.of(summary);
    }

    /** Arms the interrupt for the length of the provider call and no longer, the way {@code Agent.chat} does. */
    private AssistantMessage chat(List<Message> request) {
        cancellation.arm();
        try {
            return client.chat(request, List.of());
        } finally {
            cancellation.disarm();
        }
    }
}
