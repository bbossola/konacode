package dev.konacode.cli;

import dev.konacode.agent.Agent;
import dev.konacode.agent.Approvals;
import dev.konacode.agent.Cancellation;
import dev.konacode.agent.Compaction;
import dev.konacode.agent.Conversation;
import dev.konacode.llm.LlmClient;
import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.SystemMessage;
import dev.konacode.llm.ToolSpec;
import dev.konacode.policy.AllowAllPolicy;
import dev.konacode.policy.EffectPolicy;
import dev.konacode.policy.JudgePolicy;
import dev.konacode.policy.SelectedPolicy;
import dev.konacode.skills.SkillRegistry;
import dev.konacode.tools.ToolRegistry;
import dev.konacode.tools.Workspace;
import dev.konacode.tools.ListFiles;
import dev.konacode.tools.StopCheck;
import dev.konacode.trace.Level;
import dev.konacode.trace.Trace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplTest {

    @TempDir
    Path root;

    private static final SystemMessage SYSTEM = new SystemMessage("You are konacode.");

    private Repl repl(RecordingUi ui) {
        return repl(ui, new Cancellation());
    }

    private Repl repl(RecordingUi ui, Cancellation cancellation) {
        LlmClient client = (history, tools) -> new AssistantMessage("the answer", List.of());
        Conversation conversation = new Conversation(SYSTEM);
        Workspace workspace = new Workspace(root);
        ToolRegistry registry = ToolRegistry.of(new ListFiles(workspace, StopCheck.NEVER));
        SkillRegistry skills = new SkillRegistry(new Workspace(root.resolve("skills")));
        Agent agent = new Agent(client, registry, new AllowAllPolicy(), new Approvals(ui),
                conversation, ui, cancellation, 8);
        return new Repl(agent, ui, cancellation,
                new Commands(conversation, List.of(SYSTEM), registry, skills, ui, Level.OFF,
                        new SelectedPolicy(new AllowAllPolicy()),
                        new JudgePolicy(new EffectPolicy(), (ask, userText) -> ask, Trace.NONE),
                        new Compaction(client, List.of(SYSTEM), conversation, cancellation)));
    }

    @Test
    void showsTheBannerBeforeItReadsAnything() {
        RecordingUi ui = new RecordingUi();

        repl(ui).run();

        assertEquals("welcome", ui.events.get(0));
    }

    @Test
    void sendsTheLineToTheAgentAndShowsTheAnswer() {
        RecordingUi ui = new RecordingUi("hello");

        repl(ui).run();

        assertEquals(List.of("the answer"), ui.answers);
    }

    @Test
    void tellsTheInterfaceThatWorkStartedBeforeItAsksTheAgent() {
        RecordingUi ui = new RecordingUi("hello");

        repl(ui).run();

        assertTrue(ui.events.indexOf("thinking") < ui.events.indexOf("answer"), ui.events.toString());
    }

    @Test
    void skipsAnEmptyLine() {
        RecordingUi ui = new RecordingUi("", "   ", "hello");

        repl(ui).run();

        assertEquals(1, ui.answers.size());
    }

    @Test
    void stopsAtTheEndOfInput() {
        RecordingUi ui = new RecordingUi("one", "two");

        repl(ui).run();

        assertEquals(2, ui.answers.size());
    }

    @Test
    void stopsWhenTheUserTypesExit() {
        RecordingUi ui = new RecordingUi("/exit", "never reached");

        repl(ui).run();

        assertEquals(List.of(), ui.answers);
    }

    @Test
    void theReplClearsAStopLeftOverFromThePrompt() {
        RecordingUi ui = new RecordingUi("hello");
        Cancellation cancellation = new Cancellation();
        cancellation.request();

        repl(ui, cancellation).run();

        assertFalse(cancellation.stopped(), "a key pressed at the prompt must not stop the next turn");
    }

    @Test
    void theReplClearsAStopBeforeACommandToo() {
        RecordingUi ui = new RecordingUi("/help");
        Cancellation cancellation = new Cancellation();
        cancellation.request();

        repl(ui, cancellation).run();

        assertFalse(cancellation.stopped(), "a key pressed at the prompt must not stop a command that calls the model");
    }

    @Test
    void sendsACommandToTheCommandsAndNotToTheAgent() {
        RecordingUi ui = new RecordingUi("/help");

        repl(ui).run();

        assertTrue(ui.events.stream().noneMatch("thinking"::equals), ui.events.toString());
    }
}
