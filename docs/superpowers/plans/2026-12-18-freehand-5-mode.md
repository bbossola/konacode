# FreeHand step 5: the mode — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `-Dkonacode.mode=freehand` starts konacode with one bash tool, a prompt that describes the runtime, the context of the project in the first message, a limit of 1000 iterations and the meter line.

**Architecture:** `Main` reads `konacode.mode` and builds one of two sets of parts. `Compaction` and `Commands` keep the opening of the conversation in place of the system message, so `/clear` and `/compact` keep the context block. A new class `ProjectContext` writes the `<context>` block. In FreeHand mode `Main` adds a `Meter` to the trace and gives it to the loop as its `ContextNotes`. The default mode does not change. There is no transcript file yet: that is step 6.

**Tech Stack:** Java 21, Jackson, JUnit 5, Maven.

**Design:** `docs/superpowers/specs/2026-12-18-freehand-design.md`, "Decision", "Part 2", "Part 5 — How the loop gets the line", "Configuration" and "The order of the work", step 5. Issue #69.

---

## Before you start

- Work in the worktree `.worktree/feat-freehand-mode`, on the branch `feat/freehand-mode`.
- Run `mvn` directly. The default `java` is 21.
- The suite has 808 tests on `main`. Every test stays offline.
- Write every comment, Javadoc and commit message in ASD-STE100 Simplified Technical English.
- Keep a statement on one line while it fits in 180 columns.
- A prompt is prompt text. Copy each prompt in this plan exactly.

## The files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/agent/Compaction.java` | Takes the opening. |
| `src/main/java/dev/konacode/cli/Commands.java` | Takes the opening. |
| `src/main/java/dev/konacode/cli/ProjectContext.java` | New. |
| `src/main/java/dev/konacode/cli/Main.java` | The mode, the budget, the bash check, the FreeHand prompt, the second set of parts, the meter. |
| `src/test/java/dev/konacode/agent/CompactionTest.java` | Two tests. |
| `src/test/java/dev/konacode/cli/CommandsTest.java` | One test. |
| `src/test/java/dev/konacode/cli/ProjectContextTest.java` | New. |
| `src/test/java/dev/konacode/cli/MainTest.java` | Twelve tests. |
| `CLAUDE.md`, `README.md`, `CHANGELOG.md` | The mode. |

---

### Task 1: the opening

The opening is the messages before the first message that the user typed. In the default mode it is the system message only, so the default mode does not change.

**Files:**
- Modify: `src/main/java/dev/konacode/agent/Compaction.java`
- Modify: `src/main/java/dev/konacode/cli/Commands.java`
- Modify: `src/main/java/dev/konacode/cli/Main.java` (`build`)
- Test: `src/test/java/dev/konacode/agent/CompactionTest.java`, `src/test/java/dev/konacode/cli/CommandsTest.java`

- [ ] **Step 1: Write the failing tests**

In `CompactionTest`, change every `new Compaction(client, SYSTEM, ` to `new Compaction(client, List.of(SYSTEM), `. There are eight. Add these two tests:

```java
    @Test
    void keepsTheOpeningAndPutsTheSummaryAfterIt() {
        UserMessage context = new UserMessage("<context></context>");
        AssistantMessage understood = new AssistantMessage("Understood.", List.of());
        Conversation conversation = new Conversation(SYSTEM, context, understood);
        conversation.add(new UserMessage("read pom.xml"));
        conversation.add(new AssistantMessage("It is a Maven project.", List.of()));
        FakeLlmClient client = new FakeLlmClient().replyText("The user read pom.xml.");

        new Compaction(client, List.of(SYSTEM, context, understood), conversation, new Cancellation()).compact();

        assertEquals(List.of(SYSTEM, context, understood, new UserMessage(Compaction.FRAME + "The user read pom.xml."), new AssistantMessage(Compaction.ACKNOWLEDGEMENT, List.of())),
                conversation.messages());
    }

    @Test
    void aConversationThatHoldsOnlyTheOpeningSendsNothing() {
        UserMessage context = new UserMessage("<context></context>");
        AssistantMessage understood = new AssistantMessage("Understood.", List.of());
        FakeLlmClient client = new FakeLlmClient();

        Optional<String> summary = new Compaction(client, List.of(SYSTEM, context, understood), new Conversation(SYSTEM, context, understood), new Cancellation()).compact();

        assertEquals(Optional.empty(), summary);
        assertEquals(List.of(), client.receivedHistories());
    }
```

In `CommandsTest`, replace the two helpers `commands(RecordingUi, Conversation)` and `commands(RecordingUi, Conversation, LlmClient)` with these four. The body of the last one is the body of today's second helper, with `opening` in place of `SYSTEM` in the two constructors:

```java
    private Commands commands(RecordingUi ui, Conversation conversation) {
        return commands(ui, conversation, List.of(SYSTEM));
    }

    private Commands commands(RecordingUi ui, Conversation conversation, LlmClient client) {
        return commands(ui, conversation, client, List.of(SYSTEM));
    }

    private Commands commands(RecordingUi ui, Conversation conversation, List<Message> opening) {
        return commands(ui, conversation, (history, tools) -> new AssistantMessage("The summary.", List.of()), opening);
    }

    private Commands commands(RecordingUi ui, Conversation conversation, LlmClient client, List<Message> opening) {
        Workspace workspace = new Workspace(root);
        Workspace skillRoot = new Workspace(root.resolve("skills"));
        selected = new SelectedPolicy(new EffectPolicy());
        JudgePolicy judge = new JudgePolicy(new EffectPolicy(), (ask, userText) -> ask, Trace.NONE);
        Compaction compaction = new Compaction(client, opening, conversation, new Cancellation());
        return new Commands(conversation, opening,
                ToolRegistry.of(new ListFiles(workspace, StopCheck.NEVER),
                        new ReadFile(workspace, StopCheck.NEVER)),
                new SkillRegistry(skillRoot), ui, Level.BASIC, selected, judge, compaction);
    }
```

Add this test after `clearKeepsTheSystemMessageAndRemovesTheRest`. Add the imports that it needs (`dev.konacode.llm.Message`, and `UserMessage` if the file does not import it):

```java
    @Test
    void clearKeepsTheOpeningAndRemovesTheRest() {
        List<Message> opening = List.of(SYSTEM, new UserMessage("<context></context>"), new AssistantMessage("Understood.", List.of()));
        Conversation conversation = new Conversation(opening.toArray(Message[]::new));
        conversation.add(new UserMessage("forget me"));

        commands(new RecordingUi(), conversation, opening).run("/clear");

        assertEquals(opening, conversation.messages());
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='CompactionTest,CommandsTest'`
Expected: the compilation fails, because the constructors take a `Message` and not a `List<Message>`.

- [ ] **Step 3: Write the code**

In `Compaction`:

1. The first line of the class Javadoc becomes: `Replaces the conversation with its opening and a summary the model wrote.`
2. The field `private final Message systemMessage;` becomes `private final List<Message> opening;`.
3. The constructor becomes:

```java
    /** @param opening the messages before the first message the user typed. In the default mode it is the system message only. */
    public Compaction(LlmClient client, List<Message> opening, Conversation conversation, Cancellation cancellation) {
        this.client = Objects.requireNonNull(client, "client");
        this.opening = List.copyOf(opening);
        this.conversation = Objects.requireNonNull(conversation, "conversation");
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
    }
```

4. In `compact`, the `@return` line becomes `@return the summary, or empty when the conversation holds the opening only`. `if (history.size() <= 1)` becomes `if (history.size() <= opening.size())`. The `restart` line becomes:

```java
        List<Message> restarted = new ArrayList<>(opening);
        restarted.add(new UserMessage(FRAME + summary));
        restarted.add(new AssistantMessage(ACKNOWLEDGEMENT, List.of()));
        conversation.restart(restarted);
```

In `Commands`, the field `private final Message systemMessage;` becomes `private final List<Message> opening;`. The constructor parameter `Message systemMessage` becomes `List<Message> opening`, and it stores `this.opening = List.copyOf(opening);`. In `clear()`, `conversation.restart(List.of(systemMessage));` becomes `conversation.restart(opening);`.

In `Main.build`, after the line `SystemMessage system = …`, add `List<Message> opening = List.of(system);`, and pass `opening` in place of `system` to `new Commands(…)` and to `new Compaction(…)`. Add `import dev.konacode.llm.Message;`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='CompactionTest,CommandsTest,MainTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/Compaction.java src/main/java/dev/konacode/cli/Commands.java src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/agent/CompactionTest.java src/test/java/dev/konacode/cli/CommandsTest.java
git commit -m "feat: /clear and /compact keep the opening of the conversation"
```

---

### Task 2: `ProjectContext`

**Files:**
- Create: `src/main/java/dev/konacode/cli/ProjectContext.java`
- Create: `src/test/java/dev/konacode/cli/ProjectContextTest.java`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/dev/konacode/cli/ProjectContextTest.java`:

```java
package dev.konacode.cli;

import dev.konacode.skills.SkillRegistry;
import dev.konacode.tools.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectContextTest {

    private static final String OS = "Linux 6.8.0 (amd64)";
    private static final LocalDate DATE = LocalDate.of(2026, 12, 18);

    @TempDir
    Path tmp;

    private String block(Path directory) {
        Path home = tmp.resolve("home/.konacode");
        return ProjectContext.block(directory, home, new SkillRegistry(new Workspace(home.resolve("skills"))), OS, DATE);
    }

    @Test
    void aFolderWithNothingInItGivesTheEnvironmentOnly() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));

        assertEquals("<context>\n<environment>\ndirectory: " + directory + "\nos: " + OS + "\nshell: bash -c\ndate: 2026-12-18\n</environment>\n</context>", block(directory));
    }

    @Test
    void theProjectFilesGoFromTheGitRootDownAndEachFolderGivesItsFirstFile() throws IOException {
        Path repo = Files.createDirectories(tmp.resolve("repo/.git")).getParent();
        Path sub = Files.createDirectories(repo.resolve("sub"));
        Files.writeString(tmp.resolve("CLAUDE.md"), "above the root");
        Files.writeString(repo.resolve("CLAUDE.md"), "root rules");
        Files.writeString(sub.resolve("AGENTS.md"), "sub agents");
        Files.writeString(sub.resolve("CLAUDE.md"), "sub claude");

        String text = block(sub);

        assertTrue(text.contains("git root: " + repo + "\n"), text);
        String root = "<project_instructions path=\"" + repo.resolve("CLAUDE.md") + "\">\nroot rules\n</project_instructions>\n";
        String agents = "<project_instructions path=\"" + sub.resolve("AGENTS.md") + "\">\nsub agents\n</project_instructions>\n";
        assertTrue(text.contains(root + agents), text);
        assertFalse(text.contains("sub claude"), text);
        assertFalse(text.contains("above the root"), text);
    }

    @Test
    void theUserFileHasItsOwnTag() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path user = Files.createDirectories(tmp.resolve("home/.konacode")).resolve("AGENTS.md");
        Files.writeString(user, "be brief\n");

        assertTrue(block(directory).contains("<user_instructions path=\"" + user + "\">\nbe brief\n</user_instructions>\n"), block(directory));
    }

    @Test
    void aLongFileIsCutAndTheCutNamesThePath() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path file = Files.writeString(directory.resolve("CLAUDE.md"), "a".repeat(40_001));

        String text = block(directory);

        assertTrue(text.contains("a".repeat(40_000) + "\n<cut at 40000 characters. The whole file is " + file + ">\n"), text.substring(text.length() - 300));
        assertFalse(text.contains("a".repeat(40_001)));
    }

    @Test
    void theSkillsGiveOneLineEachWithThePathOfTheirFile() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path skill = Files.createDirectories(tmp.resolve("home/.konacode/skills/review"));
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: review\ndescription: Review a change for bugs\n---\nThe body.\n");

        String text = block(directory);

        assertTrue(text.contains("<skills>\nInstructions for one kind of task, one file each. Read a file when your task matches its description.\n- review: Review a change for bugs ("
                + skill.resolve("SKILL.md") + ")\n</skills>\n"), text);
    }

    @Test
    void aFolderOutsideGitGivesItsOwnFileAndNoGitRoot() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Files.writeString(directory.resolve("AGENTS.md"), "plain rules");

        String text = block(directory);

        assertFalse(text.contains("git root:"), text);
        assertTrue(text.contains("plain rules"), text);
    }
}
```

`@TempDir` lives in `/tmp`. The test `aFolderOutsideGitGivesItsOwnFileAndNoGitRoot` expects that no folder above `/tmp` holds `.git`. If the machine has one, stop and report.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=ProjectContextTest`
Expected: the compilation fails, because `ProjectContext` does not exist.

- [ ] **Step 3: Write the code**

Create `src/main/java/dev/konacode/cli/ProjectContext.java`:

```java
package dev.konacode.cli;

import dev.konacode.skills.Skill;
import dev.konacode.skills.SkillRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The {@code <context>} block of the first message in FreeHand mode: the environment, the
 * instruction files and the skills. It writes no tag for a part that is absent.
 *
 * <p>An instruction file is text that an attacker can write. The judge never reads the
 * conversation, so a file here cannot change a verdict.
 */
final class ProjectContext {

    static final int MAX_CHARS = 40_000;

    /** In each folder konacode reads the first of these that exists. */
    private static final List<String> NAMES = List.of("AGENTS.md", "CLAUDE.md");

    private ProjectContext() {
    }

    /**
     * @param directory the working directory
     * @param konacodeHome the folder {@code ~/.konacode}, which holds the user file {@code AGENTS.md}
     */
    static String block(Path directory, Path konacodeHome, SkillRegistry skills, String os, LocalDate date) {
        StringBuilder text = new StringBuilder("<context>\n<environment>\n");
        text.append("directory: ").append(directory).append('\n');
        text.append("os: ").append(os).append('\n');
        text.append("shell: bash -c\n");
        text.append("date: ").append(date).append('\n');
        Optional<Path> gitRoot = gitRoot(directory);
        gitRoot.ifPresent(root -> text.append("git root: ").append(root).append('\n'));
        text.append("</environment>\n");
        Path user = konacodeHome.resolve("AGENTS.md");
        read(user).ifPresent(body -> tag(text, "user_instructions", user, body));
        for (Path folder : folders(gitRoot.orElse(directory), directory)) {
            for (String name : NAMES) {
                Path file = folder.resolve(name);
                Optional<String> body = read(file);
                if (body.isPresent()) {
                    tag(text, "project_instructions", file, body.get());
                    break;
                }
            }
        }
        List<Skill> all = skills.all();
        if (!all.isEmpty()) {
            text.append("<skills>\nInstructions for one kind of task, one file each. Read a file when your task matches its description.\n");
            for (Skill skill : all) {
                text.append("- ").append(skill.name()).append(": ").append(skill.description()).append(" (").append(skill.folder().resolve("SKILL.md")).append(")\n");
            }
            text.append("</skills>\n");
        }
        return text.append("</context>").toString();
    }

    private static Optional<Path> gitRoot(Path directory) {
        for (Path folder = directory; folder != null; folder = folder.getParent()) {
            if (Files.exists(folder.resolve(".git"))) {
                return Optional.of(folder);
            }
        }
        return Optional.empty();
    }

    /** From {@code top} down to {@code directory}, both included. */
    private static List<Path> folders(Path top, Path directory) {
        List<Path> folders = new ArrayList<>();
        for (Path folder = directory; folder != null && folder.startsWith(top); folder = folder.getParent()) {
            folders.add(0, folder);
        }
        return folders;
    }

    /** A file that konacode cannot read gives no tag, because a missing file is the usual case. */
    private static Optional<String> read(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            String body = Files.readString(file);
            if (body.length() > MAX_CHARS) {
                return Optional.of(body.substring(0, MAX_CHARS) + "\n<cut at " + MAX_CHARS + " characters. The whole file is " + file + ">");
            }
            return Optional.of(body);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static void tag(StringBuilder text, String name, Path path, String body) {
        text.append('<').append(name).append(" path=\"").append(path).append("\">\n").append(body);
        if (!body.endsWith("\n")) {
            text.append('\n');
        }
        text.append("</").append(name).append(">\n");
    }
}
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=ProjectContextTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/cli/ProjectContext.java src/test/java/dev/konacode/cli/ProjectContextTest.java
git commit -m "feat: ProjectContext writes the context block of FreeHand mode"
```

---

### Task 3: the mode, the limit and the bash check

**Files:**
- Modify: `src/main/java/dev/konacode/cli/Main.java`
- Test: `src/test/java/dev/konacode/cli/MainTest.java`

- [ ] **Step 1: Write the failing tests**

Add to `MainTest`. `withProperty` and `requests` exist already:

```java
    @Test
    void theModeIsDefaultWhenNothingIsSet() {
        withProperty("konacode.mode", null, () -> assertEquals(Main.Mode.DEFAULT, Main.mode()));
    }

    @Test
    void freehandSelectsTheFreehandMode() {
        withProperty("konacode.mode", "freehand", () -> assertEquals(Main.Mode.FREEHAND, Main.mode()));
    }

    @Test
    void aWrongModeFailsLoudly() {
        withProperty("konacode.mode", "freehnad", () -> {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, Main::mode);
            assertEquals("konacode.mode must be default or freehand, but was: freehnad", e.getMessage());
        });
    }

    @Test
    void theFreehandLimitDefaultsToOneThousand() {
        withProperty("konacode.maxIterations", null, () -> assertEquals(1000, Main.maxIterations(Main.Mode.FREEHAND)));
    }

    @Test
    void theFreehandBudgetUsesAConfiguredLimitForEveryTurn() {
        withProperty("konacode.maxIterations", "3", () -> withProperty("konacode.maxIterations.whenPlanning", null,
                () -> assertEquals(3, requests(Main.budget(Main.Mode.FREEHAND), readCall("1", root.resolve("missing.txt").toString())))));
    }

    @Test
    void aMaximumWhenPlanningInFreehandModeFailsLoudly() {
        withProperty("konacode.maxIterations.whenPlanning", "40", () -> {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Main.budget(Main.Mode.FREEHAND));
            assertEquals("konacode.maxIterations.whenPlanning has no meaning in FreeHand mode, because there is no plan tool. Remove it.", e.getMessage());
        });
    }

    @Test
    void bashOnThePathPassesTheCheck() throws IOException {
        Path bin = Files.createDirectories(elsewhere.resolve("bin"));
        Path bash = Files.writeString(bin.resolve("bash"), "#!/bin/sh\n");
        bash.toFile().setExecutable(true);

        assertDoesNotThrow(() -> Main.requireBash(root + File.pathSeparator + bin));
    }

    @Test
    void noBashOnThePathFailsLoudly() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Main.requireBash(root.toString()));
        assertEquals("konacode.mode=freehand runs bash -c, but konacode found no bash on the PATH.", e.getMessage());
    }
```

Add the imports `java.io.File` and `java.nio.file.Files` if the file does not have them. In `clearTheProperty()`, add `System.clearProperty("konacode.mode");`.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=MainTest`
Expected: the compilation fails, because `Main.Mode`, `mode()`, `maxIterations(Mode)`, `budget(Mode)` and `requireBash` do not exist.

- [ ] **Step 3: Write the code**

In `Main`, add after `DEFAULT_COMMAND_TIMEOUT`:

```java
    /** The same as FreeHand {@code max_turns}. A pipe has no {@code esc}, so a model that does not stop must end at a limit. */
    static final int DEFAULT_MAX_ITERATIONS_FREEHAND = 1000;

    /** What konacode decides for the model. FreeHand mode leaves the decisions to the model. */
    enum Mode { DEFAULT, FREEHAND }
```

Add these methods after `budget()`:

```java
    /** A wrong value fails loudly, as every property does. */
    static Mode mode() {
        String configured = System.getProperty("konacode.mode", "default");
        return switch (configured.trim()) {
            case "default" -> Mode.DEFAULT;
            case "freehand" -> Mode.FREEHAND;
            default -> throw new IllegalArgumentException("konacode.mode must be default or freehand, but was: " + configured);
        };
    }

    static int maxIterations(Mode mode) {
        return mode == Mode.FREEHAND && System.getProperty("konacode.maxIterations") == null ? DEFAULT_MAX_ITERATIONS_FREEHAND : maxIterations();
    }

    /** FreeHand mode has no plan tool, so every turn has one limit, and a limit for a plan is a value that does nothing. */
    static TurnBudget budget(Mode mode) {
        if (mode == Mode.DEFAULT) {
            return budget();
        }
        if (System.getProperty("konacode.maxIterations.whenPlanning") != null) {
            throw new IllegalArgumentException("konacode.maxIterations.whenPlanning has no meaning in FreeHand mode, because there is no plan tool. Remove it.");
        }
        int max = maxIterations(mode);
        return new TurnBudget(max, max);
    }

    /** FreeHand mode runs {@code bash -c}, so a machine with no bash fails at start and not at the first command. */
    static void requireBash(String path) {
        for (String folder : path == null ? new String[0] : path.split(File.pathSeparator)) {
            if (!folder.isEmpty() && Files.isExecutable(Path.of(folder, "bash"))) {
                return;
            }
        }
        throw new IllegalArgumentException("konacode.mode=freehand runs bash -c, but konacode found no bash on the PATH.");
    }
```

Add the imports `java.io.File` and `java.nio.file.Files`. Do not change `main` in this task.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=MainTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/cli/MainTest.java
git commit -m "feat: konacode.mode, the limit of 1000 and the bash check"
```

---

### Task 4: FreeHand mode builds its own parts

**Files:**
- Modify: `src/main/java/dev/konacode/cli/Main.java`
- Test: `src/test/java/dev/konacode/cli/MainTest.java`

- [ ] **Step 1: Write the failing tests**

In `MainTest`, the `ScriptedClient` records the tools too. Add the field `final List<List<ToolSpec>> tools = new ArrayList<>();`, and add `tools.add(List.copyOf(tools));` in `chat` after `histories.add(…)`. The parameter has the same name as the field, so write `this.tools.add(List.copyOf(tools));`.

Add this helper and these four tests:

```java
    private static final String CONTEXT = "<context>\n</context>";

    private void freehand(LlmClient client, RecordingUi ui, ContextNotes notes) {
        Workspace workspace = new Workspace(root);
        SkillRegistry skills = new SkillRegistry(new Workspace(root.resolve("skills")));
        Main.build(client, new ScriptedClient(), skills, ui, Level.OFF, new Cancellation(), new TurnBudget(1000, 1000), Trace.NONE, workspace, Duration.ofSeconds(600), outputs,
                Main.Mode.FREEHAND, CONTEXT, notes).run();
    }

    @Test
    void theFreehandPromptDescribesTheRuntimeAndGivesNoAdvice() {
        String prompt = Main.freehandPrompt(root);

        assertTrue(prompt.startsWith("You are konacode, a coding agent. You run inside a small loop."), prompt);
        assertTrue(prompt.contains("The working directory is " + root + ". The tool is run_command."), prompt);
        assertTrue(prompt.contains("one line that starts with <meter:"), prompt);
        assertTrue(prompt.contains("When the task is done, reply without a tool call."), prompt);
        assertFalse(prompt.contains("plan"), prompt);
        assertFalse(prompt.contains("edit_file"), prompt);
    }

    @Test
    void theFreehandLoopSendsTheOpeningAndOneBashTool() {
        ScriptedClient client = new ScriptedClient().reply(new AssistantMessage("hi", List.of()));

        freehand(client, new RecordingUi("hello"), ContextNotes.NONE);

        List<Message> history = client.histories.get(0);
        assertEquals(new Message.SystemMessage(Main.freehandPrompt(new Workspace(root).root())), history.get(0));
        assertEquals(new Message.UserMessage(CONTEXT), history.get(1));
        assertEquals(new AssistantMessage("Understood.", List.of()), history.get(2));
        assertEquals(new Message.UserMessage("hello"), history.get(3));
        assertEquals(List.of("run_command"), client.tools.get(0).stream().map(ToolSpec::name).toList());
        assertTrue(client.tools.get(0).get(0).description().contains("The command runs with `bash -c`."), client.tools.get(0).get(0).description());
    }

    @Test
    void theFreehandToolListHoldsOnlyRunCommand() {
        RecordingUi ui = new RecordingUi("/tools");

        freehand(new ScriptedClient(), ui, ContextNotes.NONE);

        String shown = String.join("\n", ui.answers);
        assertTrue(shown.contains("run_command"), shown);
        assertFalse(shown.contains("read_file"), shown);
        assertFalse(shown.contains("plan"), shown);
    }

    @Test
    void theFreehandLoopAddsTheNotesToTheToolResult() {
        ScriptedClient client = new ScriptedClient()
                .reply(new AssistantMessage("", List.of(new ToolCall("1", "run_command", "{\"command\":\"echo hi\",\"timeout_seconds\":null}"))))
                .reply(new AssistantMessage("done", List.of()));

        freehand(client, new RecordingUi("/policy allow-all", "say hi"), (turn, iteration) -> List.of("<meter: test>"));

        String result = lastToolMessage(client.histories.get(1)).content();
        assertTrue(result.startsWith("hi\n"), result);
        assertTrue(result.endsWith("<meter: test>"), result);
    }
```

Add the imports `dev.konacode.agent.ContextNotes` and `dev.konacode.llm.ToolSpec` if the file does not have them.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=MainTest`
Expected: the compilation fails, because `Main.freehandPrompt` and the `build` with fourteen arguments do not exist.

- [ ] **Step 3: Write the code**

In `Main`:

1. Add the FreeHand prompt after `systemPrompt`. It has no part about the transcript file: step 6 adds that part.

```java
    /**
     * The standing instruction of FreeHand mode. It describes the runtime and gives no advice, so
     * every decision about the work stays with the model. {@code MainTest} pins it.
     */
    static String freehandPrompt(Path directory) {
        return """
                You are konacode, a coding agent. You run inside a small loop. The loop sends this conversation to \
                you, runs the tool that you call, and adds the result. How you do the task, and how you use your \
                context, is your decision.

                The working directory is %s. The tool is run_command.

                At the end of the last tool result of each request, konacode adds one line that starts with <meter:. \
                It gives the context size, the tokens and the cost of this session, and the time of this turn.

                When the task is done, reply without a tool call. That reply ends the turn, so say what you made \
                and where.
                """.formatted(directory);
    }
```

2. Replace `build` with these two methods. The first keeps every call of today:

```java
    static Repl build(LlmClient client, LlmClient judgeClient, SkillRegistry skills, Ui ui,
                       Level fileLevel, Cancellation cancellation, TurnBudget budget, Trace trace,
                       Workspace workspace, Duration commandTimeout, Path outputs) {
        return build(client, judgeClient, skills, ui, fileLevel, cancellation, budget, trace, workspace, commandTimeout, outputs, Mode.DEFAULT, "", ContextNotes.NONE);
    }

    /**
     * (keep the Javadoc of today, and add this paragraph)
     *
     * <p>FreeHand mode gives the model one bash tool, a prompt with no advice, an opening that holds
     * {@code context}, and the {@code notes} after each request. The default mode ignores
     * {@code context}.
     */
    static Repl build(LlmClient client, LlmClient judgeClient, SkillRegistry skills, Ui ui,
                       Level fileLevel, Cancellation cancellation, TurnBudget budget, Trace trace,
                       Workspace workspace, Duration commandTimeout, Path outputs, Mode mode, String context, ContextNotes notes) {
        boolean freehand = mode == Mode.FREEHAND;
        ToolRegistry registry = freehand
                ? ToolRegistry.of(new RunCommand(workspace, cancellation, commandTimeout, RunCommand.BASH, RunCommand.DESCRIPTION_WITHOUT_FILE_TOOLS, outputs))
                : ToolRegistry.of(
                        new ListFiles(workspace, cancellation),
                        new ReadFile(workspace, cancellation),
                        new EditFile(workspace, cancellation),
                        new DeleteFile(workspace),
                        new RunCommand(workspace, cancellation, commandTimeout, RunCommand.SH, RunCommand.DESCRIPTION, outputs),
                        new PlanTool(budget));
        SystemMessage system = new SystemMessage(freehand ? freehandPrompt(workspace.root()) : systemPrompt(workspace.root()));
        List<Message> opening = freehand ? List.of(system, new UserMessage(context), new AssistantMessage(ACKNOWLEDGEMENT, List.of())) : List.of(system);
        Conversation conversation = new Conversation(opening.toArray(Message[]::new));
        Trace kona = new NamedTrace("kona", trace);
        Judge judge = new AgentJudge(judgeClient, workspace.root(), outputs, trace, cancellation);
        JudgePolicy judgePolicy = new JudgePolicy(new EffectPolicy(), judge, kona);
        SelectedPolicy policies = new SelectedPolicy(judgePolicy);

        Agent agent = new Agent(client, registry, policies, new Approvals(ui), conversation, kona, cancellation, budget, notes);
        Commands commands = new Commands(conversation, opening, registry, skills, ui, fileLevel,
                policies, judgePolicy, new Compaction(client, opening, conversation, cancellation));

        return new Repl(agent, ui, cancellation, commands);
    }
```

   Add the constant `static final String ACKNOWLEDGEMENT = "Understood.";` beside the other constants, with the Javadoc `/** The reply after the context block, in the shape that Compaction uses for a summary. */`. Add the imports `dev.konacode.agent.ContextNotes`, `dev.konacode.llm.Message.AssistantMessage` and `dev.konacode.llm.Message.UserMessage`.

3. Wire `main`. Inside the first `try`, after `provider = …`, read the mode, and change the budget:

```java
            mode = mode();
            budget = budget(mode);
            if (mode == Mode.FREEHAND) {
                requireBash(System.getenv("PATH"));
            }
            prices = mode == Mode.FREEHAND ? Prices.read(konacodeHome().resolve("prices.json")) : Prices.NONE;
```

   Declare `Mode mode;` and `Prices prices;` beside the other locals. `Prices.read` throws `IllegalArgumentException` for a file it cannot use, so the `catch` that exists prints one line and exits 1.

   Replace the line `Trace trace = Trace.fanOut(ui, file);` with:

```java
        // The meter is a sink, so it reads every event before a level cuts it.
        Meter meter = new Meter(prices, InstantSource.system());
        Trace trace = mode == Mode.FREEHAND ? Trace.fanOut(ui, file, meter) : Trace.fanOut(ui, file);
        ContextNotes notes = mode == Mode.FREEHAND ? meter : ContextNotes.NONE;
```

   Before the `try (ui; file)`, add:

```java
        String context = mode == Mode.FREEHAND ? ProjectContext.block(workspace.root(), konacodeHome(), skills, os(), LocalDate.now()) : "";
```

   Change the call of `build` so that it ends with `…, commandTimeout, outputs, mode, context, notes).run();`.

   Add these two helpers after `skillsRoot()`, and make `skillsRoot()` return `konacodeHome().resolve("skills")`. Also use `konacodeHome()` for the traces folder and the outputs folder in `main`:

```java
    static Path konacodeHome() {
        return Path.of(System.getProperty("user.home"), ".konacode");
    }

    private static String os() {
        return System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")";
    }
```

   Add the imports `dev.konacode.agent.Meter`, `dev.konacode.agent.Prices`, `java.time.InstantSource` and `java.time.LocalDate`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='MainTest,CommandsTest,CompactionTest,ProjectContextTest'`
Expected: PASS.

Then run konacode once in a pipe, with no network, to see that FreeHand mode starts and that `/tools` lists one tool:

```bash
mvn -q package -DskipTests
printf '/tools\n/exit\n' | OPENAI_API_KEY=unused java -Dkonacode.mode=freehand -jar target/konacode.jar
```

Expected: the answer lists `run_command` only, and konacode exits with no request. Report the output.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/cli/MainTest.java
git commit -m "feat: FreeHand mode gives one bash tool, its prompt, the context block and the meter"
```

---

### Task 5: the documents

**Files:**
- Modify: `CLAUDE.md`, `README.md`, `CHANGELOG.md`

- [ ] **Step 1: Run the full suite and read the count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`
Expected: 0 failures. The count is 808 and the new tests: 3, 6, 8 and 4 in Tasks 1 to 4, so 829.

- [ ] **Step 2: Change `CLAUDE.md`**

1. Write the new count in the line `mvn test   # 808 tests, …`.
2. In the configuration table, add after the row of `konacode.ui`:

   `| `konacode.mode` | property | no | `default`. The other value is `freehand`. |`

   The default of `konacode.maxIterations` becomes `` `8`, or `1000` in FreeHand mode ``.
3. In the `Compaction` row, replace `Restarts the conversation with the system message,` with `Restarts the conversation with the opening, the messages before the first message the user typed,` and replace `when the conversation holds the system message only` with `when the conversation holds the opening only`.
4. In the `Commands` row, add after the sentence about `/compact`: `` `/clear` keeps the opening. ``
5. Add this row after the `Commands` row:

   `| `ProjectContext` | final class, package-private | The `<context>` block of the first message in FreeHand mode: the environment, the user file `~/.konacode/AGENTS.md`, the first of `AGENTS.md` and `CLAUDE.md` in each folder from the git root down to the working directory, and the skills. It writes no tag for a part that is absent, and it cuts each file at 40,000 characters with a mark that names the path. |`

6. In the `Main` row, add after the sentence about the outputs folder: `It reads `konacode.mode`. FreeHand mode gives the loop one `RunCommand` with `BASH` and `DESCRIPTION_WITHOUT_FILE_TOOLS`, `freehandPrompt`, an opening with the `ProjectContext` block, one limit of 1000 iterations, and a `Meter` as a sink of the trace and as the notes of the loop. It refuses FreeHand mode with no `bash` on the `PATH`.`

- [ ] **Step 3: Change `README.md`**

Read the section of the README that lists the properties, and add the row of `konacode.mode` in the same format. Add a short section after the section that describes the tools, with this text:

```markdown
### FreeHand mode

`-Dkonacode.mode=freehand` leaves the decisions to the model, as
[microsoft/FreeHand](https://github.com/microsoft/FreeHand) does. The model gets one tool,
`run_command`, which runs `bash -c`. The prompt describes the runtime and gives no advice. The first
message holds the environment, the instruction files of the project and the list of skills. A turn
can use 1000 requests. After each request the model reads a meter line with the context size, the
tokens, the cost and the time.

The judge still sees every command. Each judgement is one more request, so `KONACODE_JUDGE_MODEL`
can name a cheaper model. konacode shows a cost only for a model in `~/.konacode/prices.json`:

    { "example-model": { "input": 1.0, "cached": 0.1, "output": 8.0 } }

The values are dollars for one million tokens. konacode holds no price: copy the prices of your
model from the page of your provider.
```

- [ ] **Step 4: Change `CHANGELOG.md`**

Add this section at the top of `## Unreleased`:

```markdown
### FreeHand mode

`-Dkonacode.mode=freehand` gives the model one bash tool, a prompt with no advice, the context of
the project in the first message, a limit of 1000 requests in a turn, and a meter line after each
request. The default mode does not change. `/clear` and `/compact` keep the context block.
```

- [ ] **Step 5: Commit**

```bash
git add CLAUDE.md README.md CHANGELOG.md
git commit -m "docs: the documents name FreeHand mode"
```

---

### Task 6: finish the branch

- [ ] **Step 1: Run the full suite**

Run: `mvn test 2>&1 | tail -15`
Expected: `BUILD SUCCESS`.

- [ ] **Step 2: Push, and open the pull request**

The body names issue #69, says that the default mode does not change, and gives the test count.
