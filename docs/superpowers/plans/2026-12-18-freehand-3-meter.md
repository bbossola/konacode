# FreeHand step 3: the meter — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** konacode can add one meter line to the end of the last tool result of each iteration, so the model reads its context size, the tokens, the cost and the time.

**Architecture:** A new interface `ContextNotes` gives the lines, and `Agent` adds them to the last `ToolMessage` of each iteration. `ContextNotes.NONE` gives no line, and every agent of today uses it. `Meter` implements `Trace` and `ContextNotes`: it counts the events of both agents, and writes the line. `Prices` reads `~/.konacode/prices.json`. `Main` does not change in this step; step 5 wires the meter for the FreeHand mode.

**Tech Stack:** Java 21, Jackson, JUnit 5, Maven.

**Design:** `docs/superpowers/specs/2026-12-18-freehand-design.md`, "Part 5 — the meter". Issue #69.

---

## Before you start

- Work in the worktree `.worktree/feat-freehand-meter`, on the branch `feat/freehand-meter`.
- Run `mvn` directly. The default `java` is 21, so `sdk use` is not necessary.
- The suite has 776 tests on `main`. Every test stays offline.
- Write every comment, Javadoc and commit message in ASD-STE100 Simplified Technical English.
- Keep a statement on one line while it fits in 180 columns.

## The files

| File | Change |
|---|---|
| `src/main/java/dev/konacode/agent/ContextNotes.java` | New interface, with `NONE`. |
| `src/main/java/dev/konacode/agent/Agent.java` | Takes a `ContextNotes`, and adds its lines to the last `ToolMessage` of each iteration. |
| `src/main/java/dev/konacode/agent/Prices.java` | New record. Reads `prices.json`. |
| `src/main/java/dev/konacode/agent/Meter.java` | New. Implements `Trace` and `ContextNotes`. |
| `src/test/java/dev/konacode/agent/AgentTest.java` | Two tests. |
| `src/test/java/dev/konacode/agent/PricesTest.java` | New, four tests. |
| `src/test/java/dev/konacode/agent/MeterTest.java` | New, four tests. |
| `CLAUDE.md` | The `Agent` row, three new rows, and the test count. |

## Facts about the trace that this plan uses

- `Main` wraps each event of the main agent and of its client in `FromAgent("kona", event)`, and each event of the judge in `FromAgent("judge", event)`. There is one level of `FromAgent`.
- A client emits `RequestSent(url, model, …)` before it sends, and `TokensUsed(prompt, completion, total, cached)` after it reads the reply.
- An agent emits `TurnStarted(turn, userText)` at the start of each turn. The judge is an agent too, so it emits a `TurnStarted` for each judgement.

---

### Task 1: `ContextNotes`, and the loop adds the notes

**Files:**
- Create: `src/main/java/dev/konacode/agent/ContextNotes.java`
- Modify: `src/main/java/dev/konacode/agent/Agent.java`
- Test: `src/test/java/dev/konacode/agent/AgentTest.java`

- [ ] **Step 1: Write the failing tests**

Add these two tests to `AgentTest`. They use `EchoTool`, `FakeLlmClient`, `refusesToAsk()` and `RecordingTrace`, which the test class has today.

```java
    @Test
    void theNotesGoAtTheEndOfTheLastToolMessageOfEachIteration() {
        FakeLlmClient client = new FakeLlmClient()
                .reply(new AssistantMessage("", List.of(new ToolCall("call_1", "echo", "{\"value\":\"a\"}"), new ToolCall("call_2", "echo", "{\"value\":\"b\"}"))))
                .reply(new AssistantMessage("", List.of(new ToolCall("call_3", "echo", "{\"value\":\"c\"}"))))
                .replyText("done");
        ContextNotes notes = (turn, iteration) -> List.of("<note " + turn + "." + iteration + ">", "<second>");
        Conversation conversation = new Conversation(new SystemMessage("You are konacode."));
        Agent agent = new Agent(client, ToolRegistry.of(new EchoTool("echo")), new AllowAllPolicy(), refusesToAsk(), conversation, new RecordingTrace(), new Cancellation(),
                new TurnBudget(8, 8), notes);

        assertEquals("done", agent.respond("go"));

        List<Message> messages = conversation.messages();
        assertEquals(new ToolMessage("call_1", "echo:a"), messages.get(3));
        assertEquals(new ToolMessage("call_2", "echo:b\n<note 1.1>\n<second>"), messages.get(4));
        assertEquals(new ToolMessage("call_3", "echo:c\n<note 1.2>\n<second>"), messages.get(6));
        assertEquals(new AssistantMessage("done", List.of()), messages.get(7));
    }

    @Test
    void notesThatFailLeaveTheToolMessageAsItWasAndTheTurnGoesOn() {
        FakeLlmClient client = new FakeLlmClient()
                .reply(new AssistantMessage("", List.of(new ToolCall("call_1", "echo", "{\"value\":\"a\"}"))))
                .replyText("done");
        ContextNotes notes = (turn, iteration) -> {
            throw new IllegalStateException("boom");
        };
        Conversation conversation = new Conversation(new SystemMessage("You are konacode."));
        Agent agent = new Agent(client, ToolRegistry.of(new EchoTool("echo")), new AllowAllPolicy(), refusesToAsk(), conversation, new RecordingTrace(), new Cancellation(),
                new TurnBudget(8, 8), notes);

        assertEquals("done", agent.respond("go"));

        assertEquals(new ToolMessage("call_1", "echo:a"), conversation.messages().get(3));
    }
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=AgentTest`
Expected: the compilation fails, because `ContextNotes` does not exist and `Agent` has no constructor with nine arguments.

- [ ] **Step 3: Write the code**

Create `src/main/java/dev/konacode/agent/ContextNotes.java`:

```java
package dev.konacode.agent;

import java.util.List;

/**
 * Lines that konacode adds to the end of the last tool result of an iteration, for the model to
 * read. A line starts with {@code <}, as {@code <exit N>} does, so the model can see that konacode
 * wrote it.
 */
public interface ContextNotes {

    /** No line. Every agent of the default mode uses it. */
    ContextNotes NONE = (turn, iteration) -> List.of();

    List<String> after(int turn, int iteration);
}
```

In `Agent.java`:

1. Add the field `private final ContextNotes notes;` after `private final TurnBudget budget;`.
2. The constructor that takes a `TurnBudget` now gives `ContextNotes.NONE` to a new constructor:

```java
    public Agent(LlmClient client,
                 ToolRegistry registry,
                 ToolPolicy policy,
                 Approvals approvals,
                 Conversation conversation,
                 Trace trace,
                 Cancellation cancellation,
                 TurnBudget budget) {
        this(client, registry, policy, approvals, conversation, trace, cancellation, budget, ContextNotes.NONE);
    }

    public Agent(LlmClient client,
                 ToolRegistry registry,
                 ToolPolicy policy,
                 Approvals approvals,
                 Conversation conversation,
                 Trace trace,
                 Cancellation cancellation,
                 TurnBudget budget,
                 ContextNotes notes) {
        this.client = Objects.requireNonNull(client, "client");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.conversation = Objects.requireNonNull(conversation, "conversation");
        this.trace = Objects.requireNonNull(trace, "trace");
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.notes = Objects.requireNonNull(notes, "notes");
    }
```

3. In `respond`, the two lines that run a call and add its result become:

```java
                    ToolCall call = calls.get(index);
                    ToolResult result = perform(call, userText);
                    String content = index == calls.size() - 1 ? withNotes(result.render(), iterations) : result.render();
                    conversation.add(new ToolMessage(call.id(), content));
```

4. Add this method after `fail(...)`:

```java
    /** A note is a report, and a report must never end a turn, so a note that fails adds nothing. */
    private String withNotes(String content, int iteration) {
        List<String> lines;
        try {
            lines = notes.after(turn, iteration);
        } catch (RuntimeException e) {
            return content;
        }
        return lines.isEmpty() ? content : content + "\n" + String.join("\n", lines);
    }
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=AgentTest`
Expected: PASS. The tests of today use `NONE`, so their messages do not change.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/ContextNotes.java src/main/java/dev/konacode/agent/Agent.java src/test/java/dev/konacode/agent/AgentTest.java
git commit -m "feat: the loop adds context notes to the last tool result of each iteration"
```

---

### Task 2: `Prices`

**Files:**
- Create: `src/main/java/dev/konacode/agent/Prices.java`
- Create: `src/test/java/dev/konacode/agent/PricesTest.java`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/dev/konacode/agent/PricesTest.java`:

```java
package dev.konacode.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PricesTest {

    @TempDir
    Path folder;

    @Test
    void aMissingFileGivesNoPrice() {
        assertEquals(Prices.NONE, Prices.read(folder.resolve("prices.json")));
        assertEquals(Optional.empty(), Prices.NONE.of("gpt-5-mini"));
    }

    @Test
    void readsThePriceOfEachModel() throws IOException {
        Path file = Files.writeString(folder.resolve("prices.json"), "{\"gpt-5-mini\":{\"input\":0.25,\"cached\":0.025,\"output\":2.0},\"m\":{\"input\":1,\"cached\":0,\"output\":3}}");

        Prices prices = Prices.read(file);

        assertEquals(Optional.of(new Prices.Price(0.25, 0.025, 2.0)), prices.of("gpt-5-mini"));
        assertEquals(Optional.of(new Prices.Price(1, 0, 3)), prices.of("m"));
        assertEquals(Optional.empty(), prices.of("gpt-5.5"));
    }

    @Test
    void aFileThatIsNotAJsonObjectIsRefusedWithOneLineThatNamesTheFile() throws IOException {
        for (String text : List.of("{not json", "[]", "")) {
            Path file = Files.writeString(folder.resolve("prices.json"), text);

            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> Prices.read(file), text);

            assertTrue(thrown.getMessage().contains(file.toString()), thrown.getMessage());
            assertFalse(thrown.getMessage().contains("\n"), thrown.getMessage());
        }
    }

    @Test
    void aPriceWithAMissingOrNegativeOrTextValueIsRefused() throws IOException {
        for (String price : List.of("{\"input\":1,\"cached\":0}", "{\"input\":-1,\"cached\":0,\"output\":3}", "{\"input\":\"1\",\"cached\":0,\"output\":3}", "7")) {
            Path file = Files.writeString(folder.resolve("prices.json"), "{\"model-x\":" + price + "}");

            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> Prices.read(file), price);

            assertTrue(thrown.getMessage().contains("model-x"), thrown.getMessage());
            assertFalse(thrown.getMessage().contains("\n"), thrown.getMessage());
        }
    }
}
```

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=PricesTest`
Expected: the compilation fails, because `Prices` does not exist.

- [ ] **Step 3: Write the code**

Create `src/main/java/dev/konacode/agent/Prices.java`:

```java
package dev.konacode.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The price of each model, in dollars for one million tokens. konacode holds no price in its code,
 * because a price changes and a number in the code is wrong on the day it changes.
 */
public record Prices(Map<String, Price> byModel) {

    public record Price(double input, double cached, double output) {}

    public static final Prices NONE = new Prices(Map.of());

    public Prices {
        byModel = Map.copyOf(byModel);
    }

    public Optional<Price> of(String model) {
        return Optional.ofNullable(byModel.get(model));
    }

    /**
     * A missing file gives {@link #NONE}. A file that konacode cannot use is an
     * {@link IllegalArgumentException} with one line, because every wrong value ends konacode that way.
     */
    public static Prices read(Path file) {
        if (!Files.exists(file)) {
            return NONE;
        }
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(file.toFile());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(file + " is not JSON: " + e.getOriginalMessage().replace('\n', ' '));
        } catch (IOException e) {
            throw new IllegalArgumentException(file + " cannot be read: " + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException(file + " must hold one JSON object.");
        }
        Map<String, Price> prices = new HashMap<>();
        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            JsonNode price = entry.getValue();
            prices.put(entry.getKey(), new Price(dollars(file, entry.getKey(), price, "input"), dollars(file, entry.getKey(), price, "cached"),
                    dollars(file, entry.getKey(), price, "output")));
        }
        return new Prices(prices);
    }

    private static double dollars(Path file, String model, JsonNode price, String field) {
        JsonNode value = price.path(field);
        if (!value.isNumber() || value.asDouble() < 0) {
            throw new IllegalArgumentException(file + ": the price of " + model + " needs a number of 0 or more in \"" + field + "\".");
        }
        return value.asDouble();
    }
}
```

Note: Jackson reads an empty file as `null` or as a `MissingNode`. Both fail `isObject()`, so the empty file gives the "must hold one JSON object" line.

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=PricesTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/Prices.java src/test/java/dev/konacode/agent/PricesTest.java
git commit -m "feat: konacode reads the price of each model from prices.json"
```

---

### Task 3: `Meter`

**Files:**
- Create: `src/main/java/dev/konacode/agent/Meter.java`
- Create: `src/test/java/dev/konacode/agent/MeterTest.java`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/dev/konacode/agent/MeterTest.java`. The prices are large, so the cost shows in two decimals.

The arithmetic of the first test, with input 100, cached 10 and output 1000 dollars for one million tokens:

- `kona`, first reply: 600 × 100 + 400 × 10 + 100 × 1000 = 164,000.
- `judge`: 500 × 100 + 0 + 10 × 1000 = 60,000.
- `kona`, second reply: 500 × 100 + 1500 × 10 + 50 × 1000 = 115,000.
- The total is 339,000 ÷ 1,000,000 = $0.339, which shows as `$0.34`.

```java
package dev.konacode.agent;

import dev.konacode.trace.TraceEvent;
import dev.konacode.trace.TraceEvent.FromAgent;
import dev.konacode.trace.TraceEvent.RequestSent;
import dev.konacode.trace.TraceEvent.TokensUsed;
import dev.konacode.trace.TraceEvent.TurnStarted;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MeterTest {

    private static final Prices PRICES = new Prices(Map.of("m", new Prices.Price(100, 10, 1000)));

    private Instant now = Instant.parse("2026-12-18T10:00:00Z");
    private final InstantSource clock = () -> now;

    private static FromAgent kona(TraceEvent event) {
        return new FromAgent("kona", event);
    }

    private static FromAgent judge(TraceEvent event) {
        return new FromAgent("judge", event);
    }

    private static RequestSent request(String model) {
        return new RequestSent("https://example.test/v1", model, 2, 1, "{}");
    }

    private void pass(Duration time) {
        now = now.plus(time);
    }

    @Test
    void countsBothAgentsAndTakesTheContextFromKonaOnly() {
        Meter meter = new Meter(PRICES, clock);

        meter.emit(kona(new TurnStarted(1, "go")));
        meter.emit(kona(request("m")));
        meter.emit(kona(new TokensUsed(1000, 100, 1100, 400)));
        meter.emit(judge(new TurnStarted(1, "judge this")));
        meter.emit(judge(request("m")));
        meter.emit(judge(new TokensUsed(500, 10, 510, 0)));
        meter.emit(kona(request("m")));
        meter.emit(kona(new TokensUsed(2000, 50, 2050, 1500)));
        pass(Duration.ofSeconds(186));

        assertEquals(List.of("<meter: request 2 of turn 1 | context 2,000 tokens | in 3,500 (cached 1,900) out 160 | $0.34 | 3.1 min in this turn>"), meter.after(1, 2));
    }

    @Test
    void givesNoCostWhenAModelHasNoPrice() {
        Meter meter = new Meter(PRICES, clock);

        meter.emit(kona(new TurnStarted(1, "go")));
        meter.emit(kona(request("m")));
        meter.emit(kona(new TokensUsed(1000, 100, 1100, 0)));
        meter.emit(judge(request("unpriced")));
        meter.emit(judge(new TokensUsed(500, 10, 510, 0)));

        assertEquals(List.of("<meter: request 1 of turn 1 | context 1,000 tokens | in 1,500 (cached 0) out 110 | 0.0 min in this turn>"), meter.after(1, 1));
    }

    @Test
    void theTimeStartsAgainAtEachTurnOfKonaAndNotAtAJudgement() {
        Meter meter = new Meter(Prices.NONE, clock);

        meter.emit(kona(new TurnStarted(1, "go")));
        pass(Duration.ofSeconds(120));
        meter.emit(judge(new TurnStarted(1, "judge this")));
        pass(Duration.ofSeconds(60));
        assertEquals(List.of("<meter: request 1 of turn 1 | context 0 tokens | in 0 (cached 0) out 0 | 3.0 min in this turn>"), meter.after(1, 1));

        meter.emit(kona(new TurnStarted(2, "again")));
        pass(Duration.ofSeconds(6));
        assertEquals(List.of("<meter: request 1 of turn 2 | context 0 tokens | in 0 (cached 0) out 0 | 0.1 min in this turn>"), meter.after(2, 1));
    }

    @Test
    void ignoresAnEventWithNoAgent() {
        Meter meter = new Meter(Prices.NONE, clock);

        meter.emit(new TokensUsed(1000, 100, 1100, 0));

        assertEquals(List.of("<meter: request 1 of turn 1 | context 0 tokens | in 0 (cached 0) out 0 | 0.0 min in this turn>"), meter.after(1, 1));
    }
}
```

The last two tests count no reply, so their lines show no cost. A cost needs at least one reply with a price.

- [ ] **Step 2: Run the tests and make sure that they fail**

Run: `mvn -q test -Dtest=MeterTest`
Expected: the compilation fails, because `Meter` does not exist.

- [ ] **Step 3: Write the code**

Create `src/main/java/dev/konacode/agent/Meter.java`:

```java
package dev.konacode.agent;

import dev.konacode.trace.Trace;
import dev.konacode.trace.TraceEvent;
import dev.konacode.trace.TraceEvent.FromAgent;
import dev.konacode.trace.TraceEvent.RequestSent;
import dev.konacode.trace.TraceEvent.TokensUsed;
import dev.konacode.trace.TraceEvent.TurnStarted;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The meter line that the model reads after each iteration. It is a sink of the trace, so it reads
 * every event before a level cuts it. It counts the tokens and the cost of both agents, because the
 * judge spends money too, and it takes the context size from {@code kona} only.
 */
public final class Meter implements Trace, ContextNotes {

    static final String MAIN_AGENT = "kona";

    private final Prices prices;
    private final InstantSource clock;
    private final Map<String, String> modelOf = new HashMap<>();
    private long in;
    private long cached;
    private long out;
    private int context;
    private double dollars;
    private int pricedReplies;
    private boolean unpricedReply;
    private Instant turnStarted;

    public Meter(Prices prices, InstantSource clock) {
        this.prices = Objects.requireNonNull(prices, "prices");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.turnStarted = clock.instant();
    }

    @Override
    public synchronized void emit(TraceEvent event) {
        if (!(event instanceof FromAgent(String agent, TraceEvent inner))) {
            return;
        }
        switch (inner) {
            case TurnStarted ignored when agent.equals(MAIN_AGENT) -> turnStarted = clock.instant();
            case RequestSent sent -> modelOf.put(agent, sent.model());
            case TokensUsed used -> count(agent, used);
            default -> { }
        }
    }

    private void count(String agent, TokensUsed used) {
        in += used.prompt();
        cached += used.cached();
        out += used.completion();
        if (agent.equals(MAIN_AGENT)) {
            context = used.prompt();
        }
        Optional<Prices.Price> price = Optional.ofNullable(modelOf.get(agent)).flatMap(prices::of);
        if (price.isEmpty()) {
            unpricedReply = true;
            return;
        }
        Prices.Price p = price.get();
        dollars += ((double) (used.prompt() - used.cached()) * p.input() + (double) used.cached() * p.cached() + (double) used.completion() * p.output()) / 1_000_000;
        pricedReplies++;
    }

    @Override
    public synchronized List<String> after(int turn, int iteration) {
        StringBuilder line = new StringBuilder("<meter: request ").append(iteration).append(" of turn ").append(turn)
                .append(" | context ").append(grouped(context)).append(" tokens | in ").append(grouped(in))
                .append(" (cached ").append(grouped(cached)).append(") out ").append(grouped(out));
        if (pricedReplies > 0 && !unpricedReply) {
            line.append(String.format(Locale.ROOT, " | $%.2f", dollars));
        }
        double minutes = Duration.between(turnStarted, clock.instant()).toMillis() / 60_000.0;
        line.append(String.format(Locale.ROOT, " | %.1f min in this turn>", minutes));
        return List.of(line.toString());
    }

    private static String grouped(long count) {
        return String.format(Locale.ROOT, "%,d", count);
    }
}
```

- [ ] **Step 4: Run the tests and make sure that they pass**

Run: `mvn -q test -Dtest=MeterTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/dev/konacode/agent/Meter.java src/test/java/dev/konacode/agent/MeterTest.java
git commit -m "feat: the meter counts the tokens, the cost and the time of a session"
```

---

### Task 4: the documents

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: Run the full suite and read the count**

Run: `mvn test 2>&1 | grep "Tests run:" | tail -1`
Expected: `Tests run: 786, Failures: 0, Errors: 0, Skipped: 0`. That is 776 and the 10 new tests.

- [ ] **Step 2: Change `CLAUDE.md`**

1. In the line `mvn test   # 776 tests, all offline, no network`, write 786 in place of 776.
2. In the `dev.konacode.agent` table, the `Agent` row becomes:

   `| `Agent` | final class | `String respond(String userText)`. The loop. Depends only on interfaces. It takes a `ContextNotes`, and adds its lines to the end of the last `ToolMessage` of each iteration. A note that fails adds nothing, because a report must never end a turn. |`

3. Add these three rows immediately after the `Agent` row:

   `| `ContextNotes` | interface | `List<String> after(int turn, int iteration)`. Lines for the model to read at the end of the last tool result of an iteration. `NONE` gives no line, and every agent of the default mode uses it. |`

   `| `Meter` | final class, implements `Trace` and `ContextNotes` | The meter line: the request and the turn, the context size of `kona`, the tokens in, cached and out of both agents, the cost, and the time in this turn. It is a sink of the trace, so it reads every event before a level cuts it. It shows no cost when a reply used a model with no price. |`

   `| `Prices` | record | The price of each model, in dollars for one million tokens, read from `~/.konacode/prices.json`. A missing file gives `NONE`. A file that konacode cannot use is one line and exit 1. konacode holds no price in its code. |`

- [ ] **Step 3: Commit**

```bash
git add CLAUDE.md
git commit -m "docs: the documents name the context notes, the meter and the prices"
```

---

### Task 5: finish the branch

- [ ] **Step 1: Run the full suite**

Run: `mvn test 2>&1 | tail -15`
Expected: `BUILD SUCCESS`, with 786 tests.

- [ ] **Step 2: Push, and open the pull request**

```bash
git push -u origin feat/freehand-meter
gh pr create --base main --title "feat: the meter, the prices and the context notes" --body "..."
```

The body names issue #69, says that no mode uses the meter until step 5, and gives the test count.

- [ ] **Step 3: Remove the worktree after the merge**

```bash
git worktree remove .worktree/feat-freehand-meter
```
