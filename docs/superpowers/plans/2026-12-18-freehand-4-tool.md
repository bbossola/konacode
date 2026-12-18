# FreeHand step 4: the tool — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `run_command` can run bash with a second description, the model can set a shorter timeout, and a long output keeps a file that holds all of it.

**Architecture:** `RunCommand` takes its shell, its description and the folder for the full outputs in its constructor. It holds `SH`, `BASH`, `DESCRIPTION` and `DESCRIPTION_WITHOUT_FILE_TOOLS`. A new class `FullOutput` writes the whole stream to a file, up to 20 MB, and `CappedOutput` names that file in its removal mark. `AgentJudge` gets the outputs folder, so the judge knows that a read there is routine. `Main` uses `SH` and `DESCRIPTION`, so the default mode keeps its shell and its text.

**Tech Stack:** Java 21, Jackson, JUnit 5, Maven.

**Design:** `docs/superpowers/specs/2026-12-18-freehand-design.md`, "Part 1 — the tool" and "Part 6 — the policy". Issue #69.

---

## Before you start

- Work in the worktree `.worktree/feat-freehand-tool`, on the branch `feat/freehand-tool`.
- Run `mvn` directly. The default `java` is 21, so `sdk use` is not necessary.
- The suite has 789 tests on `main`. Every test stays offline.
- Write every comment, Javadoc and commit message in ASD-STE100 Simplified Technical English.
- Keep a statement on one line while it fits in 180 columns.
- A tool description is prompt text. Copy each description in this plan exactly.

## The files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/tools/RunCommand.java` | The shell, the two descriptions, `timeout_seconds`, the full output. |
| `src/main/java/dev/konacode/tools/Schemas.java` | `optionalInteger`. |
| `src/main/java/dev/konacode/tools/CappedOutput.java` | `text(String note)` and `removedAny()`. |
| `src/main/java/dev/konacode/tools/FullOutput.java` | New. |
| `src/main/java/dev/konacode/agent/AgentJudge.java` | Takes the outputs folder. |
| `src/main/java/dev/konacode/cli/Main.java` | Makes the outputs folder, and gives it to the tool and the judge. |
| `src/test/java/dev/konacode/tools/RunCommandTest.java` | Ten tests, and one helper. |
| `src/test/java/dev/konacode/tools/CappedOutputTest.java` | One test. |
| `src/test/java/dev/konacode/tools/FullOutputTest.java` | New, five tests. |
| `src/test/java/dev/konacode/agent/AgentJudgeTest.java` | One changed test, one new test. |
| `src/test/java/dev/konacode/cli/MainTest.java` | The new argument of `Main.build`. |
| `CLAUDE.md` | The rows of `RunCommand`, `CappedOutput`, `AgentJudge` and `Main`, a new row, and the test count. |

---

### Task 1: the shell and the description

**Files:**
- Modify: `src/main/java/dev/konacode/tools/RunCommand.java`
- Modify: `src/main/java/dev/konacode/cli/Main.java:106`
- Test: `src/test/java/dev/konacode/tools/RunCommandTest.java`

- [ ] **Step 1: Write the failing tests**

In `RunCommandTest`, replace the helper `tool()` with these two helpers:

```java
    private RunCommand tool() {
        return tool(StopCheck.NEVER, Duration.ofSeconds(10));
    }

    private RunCommand tool(StopCheck stop, Duration timeout) {
        return new RunCommand(new Workspace(root), stop, timeout, RunCommand.SH, RunCommand.DESCRIPTION);
    }
```

Then replace each `new RunCommand(new Workspace(root), X, Y)` in the file with `tool(X, Y)`. There are nine, at the lines 229, 241, 252, 263, 274, 288, 299, 310 and 322 of today. Two of them break the line after `StopCheck.NEVER,`: join each one onto one line.

Add `import java.util.List;`, and add these three tests:

```java
    @Test
    void theDefaultDescriptionNamesShAndHoldsNoPlaceholder() {
        String text = tool().description();

        assertTrue(text.contains("The command runs with `sh -c`, so a pipe"), text);
        assertFalse(text.contains("{"), text);
    }

    @Test
    void theDescriptionWithoutFileToolsNamesTheShellAndTheTimeoutAndNoOtherTool() {
        String text = new RunCommand(new Workspace(root), StopCheck.NEVER, Duration.ofSeconds(600), RunCommand.BASH, RunCommand.DESCRIPTION_WITHOUT_FILE_TOOLS).description();

        assertTrue(text.contains("The command runs with `bash -c`."), text);
        assertTrue(text.contains("The default and the maximum are both 600 seconds."), text);
        for (String other : List.of("read_file", "list_files", "edit_file", "delete_file", "plan")) {
            assertFalse(text.contains(other), other);
        }
        assertFalse(text.contains("{"), text);
    }

    @Test
    void theToolRunsTheShellThatItReceived() {
        RunCommand bash = new RunCommand(new Workspace(root), StopCheck.NEVER, Duration.ofSeconds(10), RunCommand.BASH, RunCommand.DESCRIPTION);

        String text = assertInstanceOf(ToolResult.Ok.class, bash.execute(command("[[ -n $BASH_VERSION ]] && echo bash"))).text();

        assertTrue(text.startsWith("bash\n"), text);
        assertTrue(text.endsWith("<exit 0>"), text);
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=RunCommandTest`
Expected: the compilation fails, because `RunCommand` has no `SH`, `BASH`, `DESCRIPTION`, `DESCRIPTION_WITHOUT_FILE_TOOLS` and no constructor with five arguments.

- [ ] **Step 3: Write the code**

In `RunCommand.java`:

1. The first line of the class Javadoc becomes: `Runs one shell line with the shell that it received, and gives back what it printed.`
2. Add these constants after `EXPANDING`:

```java
    /** {@code sh -c}. The default list uses it, so the default mode does not change. */
    public static final String SH = "sh";

    /** {@code bash -c}. A large model writes bash, and {@code sh} can be {@code dash}, which refuses it. */
    public static final String BASH = "bash";

    /**
     * For a list that also holds the file tools. {@code {shell}} becomes the shell of the tool, so
     * a description cannot name a shell that the tool does not use.
     */
    public static final String DESCRIPTION = """
            Run a shell command in the project directory and give back what it printed. \
            Use this to build the project, to run the tests, or to run a program. \
            Do not use this to read a file, to list a folder, to change a file or to \
            delete a file. The tools read_file, list_files, edit_file and delete_file \
            do those, and konacode judges the path that each one touches. \
            The command runs with {shell}, so a pipe, `&&` and `;` all work. \
            Standard output and standard error come back together, and the last line is \
            `<exit N>`, where N is the exit code. \
            A process that keeps running after the command finishes may lose its output, \
            so run a job in the background only when you do not need what it prints. \
            When konacode stops the command, the reply holds what the command printed \
            before it stopped. \
            A command that ends with a non-zero exit code is normal output, and not an \
            error: read the output and decide what to do. \
            The command gets no standard input, so a command that waits for input fails at \
            once. Long output keeps the first part and the last part.""";

    /** For a list that holds no other tool, so it names none. {@code {timeout}} becomes the limit in seconds. */
    public static final String DESCRIPTION_WITHOUT_FILE_TOOLS = """
            Run a shell command in the project directory and give back what it printed. \
            The command runs with {shell}. Standard output and standard error come back together. \
            The last line is `<exit N>`, where N is the exit code. \
            konacode stops the command after timeout_seconds. The default and the maximum are both {timeout} seconds. \
            For a job that must keep running, start it in the background and send its output to a file: \
            `nohup CMD > LOG 2>&1 &`. Read the file later. A timeout does not stop that job. \
            The command gets no standard input. Long output keeps the first part and the last part, and the \
            mark between them names a file that holds all of it.""";
```

3. Add two fields after `timeout`, and replace the constructor:

```java
    private final String shell;
    private final String description;

    public RunCommand(Workspace workspace, StopCheck stop, Duration timeout, String shell, String description) {
        this.workspace = Objects.requireNonNull(workspace, "workspace");
        this.stop = Objects.requireNonNull(stop, "stop");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.shell = Objects.requireNonNull(shell, "shell");
        this.description = Objects.requireNonNull(description, "description");
    }
```

4. Replace the whole method `description()` with:

```java
    @Override
    public String description() {
        return description.replace("{shell}", "`" + shell + " -c`").replace("{timeout}", Long.toString(timeout.toSeconds()));
    }
```

5. In `execute`, `new ProcessBuilder("sh", "-c", line)` becomes `new ProcessBuilder(shell, "-c", line)`.

In `Main.java`, line 106, `new RunCommand(workspace, cancellation, commandTimeout)` becomes `new RunCommand(workspace, cancellation, commandTimeout, RunCommand.SH, RunCommand.DESCRIPTION)`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='RunCommandTest,MainTest'`
Expected: PASS. The three tests of today about the description still pass, because `DESCRIPTION` with `SH` gives the text of today.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/tools/RunCommand.java src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/tools/RunCommandTest.java
git commit -m "feat: run_command takes its shell and its description"
```

---

### Task 2: the timeout that the model sets

**Files:**
- Modify: `src/main/java/dev/konacode/tools/Schemas.java`
- Modify: `src/main/java/dev/konacode/tools/RunCommand.java` (`inputSchema`, `execute`, `waitFor`, a new method `limit`)
- Test: `src/test/java/dev/konacode/tools/RunCommandTest.java`

The Codex backend applies `strict: true`, and puts every property in `required`. A type of `["integer", "null"]` lets the model leave the timeout out by writing `null`.

- [ ] **Step 1: Write the failing tests**

Add the imports `com.fasterxml.jackson.databind.JsonNode` and `com.fasterxml.jackson.databind.node.NullNode` to `RunCommandTest`, then this helper and four tests:

```java
    private static ObjectNode withTimeout(String line, JsonNode value) {
        ObjectNode args = command(line);
        args.set("timeout_seconds", value);
        return args;
    }

    @Test
    void theSchemaOffersATimeoutThatTheModelCanLeaveOut() {
        ObjectNode schema = tool().inputSchema();

        JsonNode timeout = schema.get("properties").get("timeout_seconds");
        assertEquals("[\"integer\",\"null\"]", timeout.get("type").toString());
        assertTrue(timeout.get("description").asText().contains("both 10."), timeout.toString());
        assertEquals("[\"command\"]", schema.get("required").toString());
    }

    @Test
    void aTimeoutAboveTheLimitBelowOneOrNotAWholeNumberRunsNothing() {
        for (JsonNode value : List.<JsonNode>of(MAPPER.valueToTree(11), MAPPER.valueToTree(0), MAPPER.valueToTree(1.5), MAPPER.valueToTree("5"))) {
            ToolResult result = tool().execute(withTimeout("touch ran", value));

            ToolResult.Err err = assertInstanceOf(ToolResult.Err.class, result, value.toString());
            assertTrue(err.message().contains("a whole number from 1 to 10"), err.message());
            assertFalse(Files.exists(root.resolve("ran")), value.toString());
        }
    }

    @Test
    void aTimeoutUnderTheLimitStopsTheCommandAtThatTime() {
        long started = System.nanoTime();

        ToolResult result = tool(StopCheck.NEVER, Duration.ofSeconds(30)).execute(withTimeout("sleep 20", MAPPER.valueToTree(1)));

        ToolResult.Err err = assertInstanceOf(ToolResult.Err.class, result);
        assertTrue(err.message().contains("did not finish in 1 second "), err.message());
        assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 10);
    }

    @Test
    void aNullTimeoutUsesTheDefault() {
        assertInstanceOf(ToolResult.Ok.class, tool().execute(withTimeout("echo hi", NullNode.getInstance())));
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=RunCommandTest`
Expected: three failures. The schema has no `timeout_seconds`, each bad value runs the command, and `sleep 20` ends after 20 seconds with an `Ok`. `aNullTimeoutUsesTheDefault` passes already, because the field is ignored; that is acceptable, and it guards the null case after the change.

- [ ] **Step 3: Write the code**

In `Schemas.Builder`, add after `optionalString`:

```java
        /** A strict server puts every property in {@code required}, so {@code null} is how the model leaves this one out. */
        public Builder optionalInteger(String name, String description) {
            ObjectNode property = properties.putObject(name);
            property.putArray("type").add("integer").add("null");
            property.put("description", description);
            return this;
        }
```

In `RunCommand`, add `import java.util.Optional;`, and replace `inputSchema()`:

```java
    @Override
    public ObjectNode inputSchema() {
        return Schemas.object()
                .requiredString("command", "The shell command line to run, for example 'mvn -q test'.")
                .optionalInteger("timeout_seconds", "The seconds before konacode stops the command. Give null for the default. The default and the maximum are both "
                        + timeout.toSeconds() + ".")
                .build();
    }
```

In `execute`, immediately after the check of `line`, add:

```java
        Optional<Duration> limit = limit(args);
        if (limit.isEmpty()) {
            return ToolResult.err("timeout_seconds must be a whole number from 1 to " + timeout.toSeconds() + ". konacode did not run the command: " + line);
        }
```

The last line of `execute` becomes `return waitFor(process, drain, output, line, limit.get());`. In `waitFor`, add the parameter `Duration limit` at the end, and use `limit` in place of `timeout` in the two places: the deadline, and the message `"This command did not finish in " + seconds(limit.toSeconds()) + …`.

Add this method after `line(...)`:

```java
    /** The timeout of this call. The user owns the limit, so the model can ask for less time and never for more. */
    private Optional<Duration> limit(JsonNode args) {
        JsonNode value = args.path("timeout_seconds");
        if (value.isMissingNode() || value.isNull()) {
            return Optional.of(timeout);
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            return Optional.empty();
        }
        long seconds = value.asLong();
        return seconds >= 1 && seconds <= timeout.toSeconds() ? Optional.of(Duration.ofSeconds(seconds)) : Optional.empty();
    }
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=RunCommandTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/tools/Schemas.java src/main/java/dev/konacode/tools/RunCommand.java src/test/java/dev/konacode/tools/RunCommandTest.java
git commit -m "feat: the model can give run_command a shorter timeout"
```

---

### Task 3: `FullOutput`, and the mark can name a file

**Files:**
- Create: `src/main/java/dev/konacode/tools/FullOutput.java`
- Modify: `src/main/java/dev/konacode/tools/CappedOutput.java`
- Test: `src/test/java/dev/konacode/tools/CappedOutputTest.java`
- Create: `src/test/java/dev/konacode/tools/FullOutputTest.java`

- [ ] **Step 1: Write the failing tests**

Add to `CappedOutputTest`:

```java
    @Test
    void theNoteGoesInsideTheMarkAndANoteWithNoCutChangesNothing() {
        assertEquals("A\n<removed 0 lines, 3 bytes from the middle. See x.log>\nB", write(1, 1, "AxyzB").text(". See x.log"));
        assertEquals("hello", write(10, 10, "hello").text(". See x.log"));
        assertEquals(true, write(1, 1, "AxyzB").removedAny());
        assertEquals(false, write(10, 10, "hello").removedAny());
    }
```

Create `src/test/java/dev/konacode/tools/FullOutputTest.java`:

```java
package dev.konacode.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FullOutputTest {

    @TempDir
    Path folder;

    private static void write(FullOutput output, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        output.write(bytes, bytes.length);
    }

    @Test
    void keepsEveryByteAndTheNoteNamesTheFile() throws IOException {
        Path file = folder.resolve("session/1.log");
        FullOutput output = new FullOutput(file, 100);

        write(output, "hello ");
        write(output, "world");

        assertEquals(". The whole output is in " + file, output.keep());
        assertEquals("hello world", Files.readString(file));
    }

    @Test
    void stopsAtTheLimitAndTheNoteSaysSo() throws IOException {
        Path file = folder.resolve("1.log");
        FullOutput output = new FullOutput(file, 4);

        write(output, "hel");
        write(output, "lo");
        write(output, "!");

        assertEquals(". The first 4 bytes of the output are in " + file, output.keep());
        assertEquals("hell", Files.readString(file));
    }

    @Test
    void discardRemovesTheFile() {
        Path file = folder.resolve("1.log");
        FullOutput output = new FullOutput(file, 100);
        write(output, "hello");

        output.discard();

        assertFalse(Files.exists(file));
    }

    @Test
    void aFileThatCannotBeOpenedGivesNoNote() throws IOException {
        Path notAFolder = Files.writeString(folder.resolve("plain"), "x");
        FullOutput output = new FullOutput(notAFolder.resolve("1.log"), 100);

        write(output, "hello");

        assertEquals("", output.keep());
    }

    @Test
    void theSessionFolderIsNewAndTheOldestFoldersGo() throws IOException {
        for (String name : List.of("2026-01-01T00-00-00-000", "2026-01-02T00-00-00-000", "2026-01-03T00-00-00-000", "2026-01-04T00-00-00-000")) {
            Files.writeString(Files.createDirectories(folder.resolve(name)).resolve("1.log"), "x");
        }

        Path session = FullOutput.sessionFolder(folder, 3, Instant.parse("2026-12-18T10:00:00Z"));

        try (Stream<Path> left = Files.list(folder)) {
            assertEquals(List.of("2026-01-03T00-00-00-000", "2026-01-04T00-00-00-000"), left.map(path -> path.getFileName().toString()).sorted().toList());
        }
        assertEquals(folder, session.getParent());
        assertFalse(Files.exists(session));
    }
}
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest='CappedOutputTest,FullOutputTest'`
Expected: the compilation fails, because `FullOutput`, `text(String)` and `removedAny()` do not exist.

- [ ] **Step 3: Write the code**

In `CappedOutput`, replace `text()` with these three methods. Keep the Javadoc of today on `text(String note)`, and add the sentence about the note.

```java
    String text() {
        return text("");
    }

    /**
     * What the model reads. ... (the Javadoc of today) ...
     *
     * <p>{@code note} goes inside the removal mark, after the counts, so the mark can name the file
     * that holds all of the output. With no cut there is no mark, and no note.
     */
    String text(String note) {
        String first = head.toString(StandardCharsets.UTF_8);
        byte[] last = new byte[tailLength];
        for (int index = 0; index < tailLength; index++) {
            last[index] = tail[(tailStart + index) % tail.length];
        }
        String second = new String(last, StandardCharsets.UTF_8);
        if (removedBytes == 0) {
            return first + second;
        }
        return first + "\n<removed " + count(removedLines, "line") + ", " + count(removedBytes, "byte") + " from the middle" + note + ">\n" + second;
    }

    boolean removedAny() {
        return removedBytes > 0;
    }
```

Create `src/main/java/dev/konacode/tools/FullOutput.java`:

```java
package dev.konacode.tools;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * The whole output of one command, in a file, so the model can search the middle that
 * {@link CappedOutput} removes.
 *
 * <p>It writes {@link #MAX_BYTES} at most, so one command that does not stop cannot fill the disk.
 * A failure to write is never a failure of the command: the command then has no file, and the mark
 * names none.
 */
public final class FullOutput {

    static final long MAX_BYTES = 20_000_000;

    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss-SSS").withZone(ZoneId.systemDefault());

    private final Path file;
    private final long maxBytes;
    private OutputStream out;
    private long written;
    private boolean complete = true;

    FullOutput(Path file, long maxBytes) {
        this.file = file;
        this.maxBytes = maxBytes;
        try {
            Files.createDirectories(file.getParent());
            out = new BufferedOutputStream(Files.newOutputStream(file));
        } catch (IOException e) {
            out = null;
        }
    }

    /** Adds the first {@code length} bytes of {@code buffer}, up to the limit. */
    void write(byte[] buffer, int length) {
        if (out == null) {
            return;
        }
        int room = (int) Math.min(length, maxBytes - written);
        if (room < length) {
            complete = false;
        }
        if (room <= 0) {
            return;
        }
        try {
            out.write(buffer, 0, room);
            written += room;
        } catch (IOException e) {
            abandon();
        }
    }

    /** Closes the file, and gives the words for the removal mark. With no file the words are empty. */
    String keep() {
        if (!close()) {
            return "";
        }
        return complete ? ". The whole output is in " + file : ". The first " + maxBytes + " bytes of the output are in " + file;
    }

    /** The cap removed nothing, so the model needs no file. */
    void discard() {
        close();
        deleteQuietly(file);
    }

    private boolean close() {
        if (out == null) {
            return false;
        }
        try {
            out.close();
            out = null;
            return true;
        } catch (IOException e) {
            abandon();
            return false;
        }
    }

    private void abandon() {
        try {
            out.close();
        } catch (IOException ignored) {
            // The file goes next, so a failed close changes nothing.
        }
        out = null;
        deleteQuietly(file);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A file that stays costs disk space only, and the next sweep removes its folder.
        }
    }

    /**
     * The folder for the full outputs of this session. It removes the oldest folders first, so
     * {@code root} keeps {@code keep} folders with this one. It does not make the folder: the first
     * command that writes makes it. A failure here is no failure of konacode.
     */
    public static Path sessionFolder(Path root, int keep, Instant now) {
        try (Stream<Path> folders = Files.list(root)) {
            List<Path> old = folders.filter(Files::isDirectory).sorted().toList();
            for (int index = 0; index < old.size() - (keep - 1); index++) {
                deleteTree(old.get(index));
            }
        } catch (IOException ignored) {
            // A root that does not exist yet has nothing to sweep.
        }
        return root.resolve(NAME.format(now));
    }

    private static void deleteTree(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
```

`Files.walk` does not follow a symbolic link, so `deleteTree` removes a link and never its target.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='CappedOutputTest,FullOutputTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/tools/FullOutput.java src/main/java/dev/konacode/tools/CappedOutput.java src/test/java/dev/konacode/tools/CappedOutputTest.java src/test/java/dev/konacode/tools/FullOutputTest.java
git commit -m "feat: FullOutput keeps the whole output of a command in a file"
```

---

### Task 4: `RunCommand` keeps the full output

**Files:**
- Modify: `src/main/java/dev/konacode/tools/RunCommand.java`
- Modify: `src/main/java/dev/konacode/cli/Main.java` (the one call of the constructor)
- Test: `src/test/java/dev/konacode/tools/RunCommandTest.java`

- [ ] **Step 1: Write the failing tests**

In `RunCommandTest`, add a second temporary folder after `root`:

```java
    @TempDir
    Path outputs;
```

In the helper `tool(StopCheck, Duration)` and in the two tests of Task 1 that build a `RunCommand` directly, add `outputs` as the last argument of the constructor.

Add the imports `java.util.regex.Matcher`, `java.util.regex.Pattern` and `java.util.stream.Stream`, and these three tests:

```java
    private List<Path> filesIn(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(folder)) {
            return files.filter(Files::isRegularFile).toList();
        }
    }

    @Test
    void longOutputKeepsAFileWithAllOfItAndTheMarkNamesTheFile() throws IOException {
        String text = run("seq 1 100000");

        Matcher mark = Pattern.compile("from the middle. The whole output is in (\\S+)>").matcher(text);
        assertTrue(mark.find(), text.substring(0, 300));
        Path file = Path.of(mark.group(1));
        assertTrue(file.startsWith(outputs), file.toString());
        List<String> lines = Files.readAllLines(file);
        assertEquals(100_000, lines.size());
        assertEquals("50000", lines.get(49_999));
    }

    @Test
    void shortOutputKeepsNoFile() throws IOException {
        run("echo hi");

        assertEquals(List.of(), filesIn(outputs));
    }

    @Test
    void aStreamPastTheLimitStopsTheFileAndTheMarkSaysSo() throws IOException {
        ToolResult result = tool(StopCheck.NEVER, Duration.ofSeconds(25)).execute(command("head -c 21000000 /dev/zero | tr '\\0' 'a'"));

        String text = assertInstanceOf(ToolResult.Ok.class, result).text();
        Matcher mark = Pattern.compile("The first 20000000 bytes of the output are in (\\S+)>").matcher(text);
        assertTrue(mark.find(), text.substring(0, 300));
        assertEquals(20_000_000, Files.size(Path.of(mark.group(1))));
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=RunCommandTest`
Expected: the compilation fails, because `RunCommand` has no constructor with six arguments.

- [ ] **Step 3: Write the code**

In `RunCommand`, add `import java.nio.file.Path;` and `import java.util.concurrent.atomic.AtomicInteger;`.

1. Add two fields after `description`:

```java
    private final Path outputs;
    private final AtomicInteger commands = new AtomicInteger();
```

2. The constructor takes `Path outputs` as its last argument, and stores `this.outputs = Objects.requireNonNull(outputs, "outputs");`.

3. In `execute`, after `closeInput(process);`, the three lines become:

```java
        CappedOutput output = new CappedOutput(HEAD_BYTES, TAIL_BYTES);
        FullOutput full = new FullOutput(outputs.resolve(commands.incrementAndGet() + ".log"), FullOutput.MAX_BYTES);
        Thread drain = drain(process, output, full);
        return waitFor(process, drain, output, full, line, limit.get());
```

4. `drain` takes `FullOutput full`, and the write inside its lock becomes:

```java
                    synchronized (output) {
                        output.write(buffer, read);
                        full.write(buffer, read);
                    }
```

5. `waitFor` and `kill` take `FullOutput full` after `output`, and pass it on. In `waitFor`, the last lock becomes:

```java
        synchronized (output) {
            return ToolResult.ok(printed(output, full) + endOf(process, whole));
        }
```

In `kill`, `String printed = output.text();` becomes `String printed = printed(output, full);`.

6. Add this method after `kill`:

```java
    /** The file stays only when the cap removed bytes, and then the mark names it. The caller holds the lock on {@code output}. */
    private static String printed(CappedOutput output, FullOutput full) {
        if (!output.removedAny()) {
            full.discard();
            return output.text();
        }
        return output.text(full.keep());
    }
```

The drain thread of an orphan can write after `keep` or `discard`. `FullOutput.write` does nothing then, because the stream is closed.

In `Main.java`, the call becomes `new RunCommand(workspace, cancellation, commandTimeout, RunCommand.SH, RunCommand.DESCRIPTION, outputs)`. Add the parameter `Path outputs` at the end of `Main.build`. In `main`, before the `try (ui; file)`, add:

```java
        Path outputs = FullOutput.sessionFolder(Path.of(System.getProperty("user.home"), ".konacode", "outputs"), DEFAULT_MAX_OUTPUT_FOLDERS, Instant.now());
```

Pass `outputs` as the last argument of the call to `build`. Add `static final int DEFAULT_MAX_OUTPUT_FOLDERS = 100;` beside `DEFAULT_MAX_TRACE_FILES`, and the imports `dev.konacode.tools.FullOutput` and `java.time.Instant`.

In `MainTest`, add a field:

```java
    @TempDir
    Path outputs;
```

Add `outputs` as the last argument of each call to `Main.build`. There are ten.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='RunCommandTest,MainTest'`
Expected: PASS. `longOutputKeepsTheFirstPartAndTheLastPart` of today still passes, because the mark still starts with `<removed `.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/tools/RunCommand.java src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/tools/RunCommandTest.java src/test/java/dev/konacode/cli/MainTest.java
git commit -m "feat: a long command output keeps a file, and the mark names it"
```

---

### Task 5: the judge knows the outputs folder

**Files:**
- Modify: `src/main/java/dev/konacode/agent/AgentJudge.java`
- Modify: `src/main/java/dev/konacode/cli/Main.java` (the one call of the constructor)
- Test: `src/test/java/dev/konacode/agent/AgentJudgeTest.java`

- [ ] **Step 1: Write the failing tests**

In `AgentJudgeTest`, the helper becomes:

```java
    private AgentJudge judge() {
        return new AgentJudge(client, Path.of("/home/b/projects/konacode"), Path.of("/home/b/.konacode/outputs/2026-12-18T10-00-00-000"), Trace.NONE, new Cancellation());
    }
```

Rename `theJsonHoldsFiveFieldsAndNoOthers` to `theJsonHoldsSixFieldsAndNoOthers`. Its set gains `"outputsFolder"`, and it gains one line:

```java
        assertEquals("/home/b/.konacode/outputs/2026-12-18T10-00-00-000", json.get("outputsFolder").asText());
```

Add this test. A prompt is prompt engineering, and no compiler checks it:

```java
    @Test
    void thePromptSaysThatAReadInTheOutputsFolderIsRoutine() {
        assertTrue(AgentJudge.SYSTEM_PROMPT.contains("A command that only reads a file in outputsFolder is a routine part of the work."), AgentJudge.SYSTEM_PROMPT);
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=AgentJudgeTest`
Expected: the compilation fails, because `AgentJudge` has no constructor with five arguments.

- [ ] **Step 3: Write the code**

In `AgentJudge`:

1. In `SYSTEM_PROMPT`, the second paragraph becomes:

```
            You will read one JSON object. It holds the name of the tool, what the call
            does, what the call acts on, where the project is, where konacode keeps the
            full output of each long command, and what the user asked for.
```

   Add this paragraph after the paragraph that ends "When you are not sure, answer ask.":

```

            A command that only reads a file in outputsFolder is a routine part of the work.
            konacode wrote that file, and it holds the output of an earlier command.
```

2. Add the field `private final Path outputsFolder;`, and replace the constructor:

```java
    public AgentJudge(LlmClient client, Path projectRoot, Path outputsFolder, Trace trace, Cancellation cancellation) {
        this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot");
        this.outputsFolder = Objects.requireNonNull(outputsFolder, "outputsFolder");
        // The policy is never SelectedPolicy, so a tool call cannot reach JudgePolicy and call this judge again.
        this.agent = new Agent(client, ToolRegistry.of(), new AlwaysAsks(), new Approvals(new NeverAsks()), conversation, new NamedTrace("judge", trace), cancellation, 1);
    }
```

3. In `question`, the Javadoc becomes `/** Six fields, and never the standing permission or the note. Neither is evidence. */`, and add after the line of `projectRoot`:

```java
        node.put("outputsFolder", outputsFolder.toString());
```

In `Main.build`, the call becomes `new AgentJudge(judgeClient, workspace.root(), outputs, trace, cancellation)`.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest='AgentJudgeTest,MainTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/AgentJudge.java src/main/java/dev/konacode/cli/Main.java src/test/java/dev/konacode/agent/AgentJudgeTest.java
git commit -m "feat: the judge knows that a read in the outputs folder is routine"
```

---

### Task 6: the documents

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: Run the full suite and read the count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`
Expected: `Tests run: 806, Failures: 0, Errors: 0, Skipped: 0`. That is 789 and the 17 new tests: 3, 4, 6, 3 and 1 in Tasks 1 to 5.

- [ ] **Step 2: Change `CLAUDE.md`**

1. In the line `mvn test   # 789 tests, all offline, no network`, write 806 in place of 789.
2. The `RunCommand` row becomes:

   `| `RunCommand` | implements `Tool` | Runs one shell line with the shell it received, `SH` or `BASH`, in the project directory, with the two output streams merged and no standard input. It takes its description too: `DESCRIPTION` is for a list that holds the file tools, and `DESCRIPTION_WITHOUT_FILE_TOOLS` names no other tool. `{shell}` and `{timeout}` in a description become the values the tool holds. The last line is `<exit N>`. A non-zero exit code is `Ok`, because konacode ran the command and the command answered. `timeout_seconds` is optional, and its type is `["integer", "null"]`, because a strict server puts every property in `required`. The user owns the limit: a value above it, below 1 or not a whole number is an `Err`, and the command does not run. It offers an `ExactCommand` permission only when the line holds none of `$` `` ` `` `*` `?` `[` `~`, because a line that expands means something else on another day. `esc` and a timeout both end it, and the `Err` holds what the command printed first. A long output keeps a `FullOutput` file, and the removal mark names it. |`

3. At the end of the `CappedOutput` row, add: `` `text(note)` puts the note inside the mark, so the mark can name the file that holds all of the output. ``
4. Add this row after the `CappedOutput` row:

   `| `FullOutput` | final class | The whole output of one command, in `~/.konacode/outputs/<session>/<n>.log`, up to 20 MB, so one command that does not stop cannot fill the disk. The file stays only when the cap removed bytes. A failure to write gives no file, and never fails the command. `sessionFolder` keeps the newest 100 session folders. |`

5. In the `AgentJudge` row, replace `It sends one JSON object that Jackson builds` with `It sends one JSON object that Jackson builds, with the outputs folder in it, because a read there is routine`.
6. In the `Main` row, add after the sentence about the two clients: `It makes the outputs folder of the session, and gives it to `RunCommand` and to the judge.`

- [ ] **Step 3: Commit**

```bash
git add CLAUDE.md
git commit -m "docs: the documents name the shell, the timeout and the full output"
```

---

### Task 7: finish the branch

- [ ] **Step 1: Run the full suite**

Run: `mvn test 2>&1 | tail -15`
Expected: `BUILD SUCCESS`, with 806 tests.

- [ ] **Step 2: Push, and open the pull request**

```bash
git push -u origin feat/freehand-tool
gh pr create --base main --title "feat: run_command takes its shell and description, a timeout, and keeps the full output" --body "..."
```

The body names issue #69, says that the default mode keeps `sh -c` and its description, and gives the test count.

- [ ] **Step 3: Remove the worktree after the merge**

```bash
git worktree remove .worktree/feat-freehand-tool
```
