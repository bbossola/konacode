# Architecture

How a turn actually runs, in domain terms. No transport, no serialization, no provider —
those are implementation details of one collaborator.

For what each element *is*, see [CLAUDE.md](CLAUDE.md). For why it is shaped this way, see
[CONTEXT.md](CONTEXT.md).

## Who talks to whom

```
                    ┌──────────────────┐
                    │   Conversation   │   an ordered sequence of Message
                    │  append / read   │   ── the agent's only state
                    └────────┬─────────┘
                             │
                             │ appends every turn, reads the whole thing
                             │
   ToolRegistry              │                          LlmClient
   ────────────              ▼                          ─────────
   name → Tool   ──specs──►  Agent  ──(Messages, ToolSpecs)──►
   enumerate                 loop   ◄──── AssistantMessage ────
                              │
          ┌───────────────────┼────────────────────┐
          ▼                   ▼                    ▼
      ToolPolicy            Tool                  Trace
      ──────────            ────                  ─────
      → Decision            → ToolResult     emit(TraceEvent); changes nothing
        Allow | Ask | Deny    Ok | Err
```

Three of those collaborators are interfaces with a default implementation: the tools, the LLM
provider, and the tool policy. `Conversation` is a class. A caller changes the history through
`messages()` and `restart(List)`, so a second implementation buys nothing.

`Agent` names no implementation. The CLI decides what they are, and it is the only place that
does.

## One turn

```
   UserMessage
        │
        ▼
   append to Conversation
        │
        ▼
 ┌─► ask LlmClient  ⟨every Message so far, every ToolSpec⟩
 │      │
 │      ▼
 │  AssistantMessage
 │      │
 │      ▼
 │  append to Conversation      ← always, and before anything is run
 │      │
 │      ├── carries NO ToolCall ────────────►  its text is the answer.  DONE
 │      │
 │      └── carries ToolCalls
 │             │   for each ToolCall ⟨id, name, arguments⟩
 │             ▼
 │        ToolRegistry: is there a Tool by that name?
 │             │  no ──────────────────────────► Err
 │             │  yes
 │             ▼
 │        are the arguments well formed?
 │             │  no ──────────────────────────► Err
 │             │  yes
 │             ▼
 │        Tool.computeAction → Action
 │             │
 │             ▼
 │        does a standing permission cover the Action?
 │             │  yes ─────────────────────────► Tool.execute
 │             │  no
 │             ▼
 │        ToolPolicy → Decision
 │             │  Deny ────────────────────────► Err
 │             │  Ask ──► ask the user
 │             │             │  refused ────────► Err
 │             │             │  approved
 │             │  Allow ◄────┘
 │             ▼
 │        Tool.execute  ─────────────────────►  Ok | Err
 │             │
 │             ▼
 │        ToolMessage ⟨correlated to that ToolCall's id⟩
 │             │
 │             ▼
 │        append to Conversation
 │             │
 └─────────────┘  unless the iteration budget is spent
```

The iteration budget is a `TurnBudget`, and it holds two numbers. A turn starts at the ordinary
maximum. The `plan` tool raises the maximum for the turn in which the model calls it. The loop puts
the number back at the start of the next turn.

In FreeHand mode the loop writes the transcript before each request, and reads an edit at the end of
an iteration. An edit goes back through `Conversation.restart`, so the conversation stays the only
state.

Nothing in that picture teaches the model to list a directory before reading a file, or to
re-read a file after a failed edit. That behaviour emerges from the loop and the tool
descriptions alone.

## The judge

**A call inside this project reaches no judge.** `EffectPolicy` allows a read and a write inside the
launch directory, so it writes no `Ask`, and `JudgePolicy` calls the judge for an `Ask` only. A
session on the judge still reads, writes and deletes a file inside this project with no judgement.
The judge sees a read or a write outside this project, and a command. That is the boundary of the
whole feature, and a user must know it before they trust a piped session.

The judge is a second agent, with no tool, no history and one iteration. `JudgePolicy` calls it for
every question `EffectPolicy` writes, and it gives it five fields: the name of the tool, what the
call does, what the call acts on, the message the user typed, and the project root. The judge
answers one word — `allow`, `ask` or `deny` — and one sentence of reason. It never reads the
conversation, because the conversation holds what `read_file` returned, and a file in the repository
is text an attacker can write. When it answers nothing konacode can read, konacode puts the question
to the user with the sentence "The judge did not answer, so konacode asks."

## The trace

Every turn reports itself into one event stream. `Trace` carries each `TraceEvent` to two
sinks: a JSON-lines file, and the screen. Each sink holds its own level. The file can show more
than the screen, or less.

- `TurnStarted` — the loop starts a turn.
- `IterationStarted` — one for each round of the loop.
- `ToolCalled` and `ToolFinished` — one pair for each tool the model calls.
- `TurnEnded` — the loop ends a turn, with the outcome.
- `RequestSent` and `ReplyReceived` — the provider sends the request and reads the reply.
- `TokensUsed` — the provider reports the token counts of the reply, and how many prompt tokens it
  read from its cache.
- `RetryRequested` — the provider sends the same request again. The reply carried a tool call
  written as prose, or the transport failed in a way another attempt may pass.
- `Judged` — the judge answers about one call, with the tool name, the operand and the verdict.
  The verdict is one word, and the line ends with the operand, so nothing the model wrote is
  followed by a word the reader trusts.
- `FromAgent` — one other event, and the name of the agent that made it.

`JudgePolicy` emits a `Judged` for every question it puts to the judge. A call the judge allows runs
with no question, so without this event a user cannot tell it from a call inside the project. Both
interfaces show it at every level, the way they show a `ToolCalled`, because a fact the user must
see is not a diagnostic. The level `BASIC` keeps it too, so the file records it as well.

konacode runs more than one agent, and the two share one stream. `NamedTrace` puts each event of
one agent inside a `FromAgent`, so the screen shows `kona> turn 1 started`. The name travels in the
data, and not in a thread local: a turn on another thread would take the wrong name, and nothing
would fail.

## Invariants

**The Conversation is the only state.** The loop keeps no memory of its own. Everything the
model will see next turn is something appended to the Conversation this turn.

**Every ToolCall is answered by exactly one ToolMessage**, correlated by id. Unknown tool,
malformed arguments, a policy denial, a tool that throws — all four still produce a
ToolMessage. Nothing is left dangling, because a provider rejects a conversation where a call
has no result. The last ToolMessage of an iteration can also end with the lines of `ContextNotes`,
such as the meter line. They go into the result, and never into a message of their own.

**The assistant's message is appended before any tool runs.** Providers reject a tool result
whose originating assistant message is absent from the history. Reversing these two lines
produces an error that looks like a serialization bug and is miserable to diagnose.

**Failure is data, not control flow.** An `Err` is an ordinary value that flows back into the
Conversation and is read by the model, which is how it recovers. Promoting one to an exception
would take a situation the model can fix and hand it to the human instead.

**A tool states one `Action`: what the call does, what it acts on, and what a standing "always"
would cover.** A tool that gives no permission says that no standing "always" can describe this
call. `run_command` gives none for a line that expands, because that line means something else on
another day.

**A call that a standing permission covers never reaches a policy.** The loop tests the permission
the user gave, and it runs the tool. No policy can refuse a call the user approved with `a`. The
user decided once, and konacode does not pay a model to reconsider it.

**The judge is an agent with no tool, and its failure never ends a turn.** Its `ToolRegistry` is
empty, so it answers and never acts. Its policy asks about every call and its approval throws, so a
tool that someone adds later fails loudly rather than running unjudged. When the judge does not
answer, konacode puts the question to the user and the turn goes on.

**Four ways a turn ends**, and all four return text: an AssistantMessage with no ToolCalls, an
exhausted iteration budget, a transport failure, or the user pressing ESC. None of them throws.
Pressing ESC at an approval question requests the same stop, so it is not a fifth way.

A stopped turn stays in the history, so the model can read what it did and reverse it when the
user asks. Every ToolCall that never ran is answered with an Err saying the user stopped the turn
before it ran, so the dangling call invariant above holds with no special case.

## Stopping a turn

The user presses ESC. `EscapeWatcher` reads the byte from the terminal and calls
`Cancellation.request()`. That does two things at once: it sets a flag the loop reads, and it
interrupts the thread the loop armed. `Repl` clears the flag before each command and each turn, so a key pressed at
the prompt does not stop the next turn.

```
User         Watcher    Cancellation      Agent     Conversation    LlmClient
  │             │             │             │             │             │
  │             │             │             │─add(user)──►│             │
  │             │             │◄────arm()───│             │             │
  │             │             │             │───chat(history, tools)───►│
  │             │             │             │             │             ┃
  │─────ESC────►│             │             │             │             ┃  blocked
  │             │─request()──►│             │             │             ┃  in HTTP
  │             │             │─interrupt()►│             │             ┃
  │             │             │             │◄╌╌ LlmException ╌╌╌╌╌╌╌╌╌╌┃
  │             │             │◄──disarm()──│             │             │
  │             │             │◄─stopped()──│             │             │
  │             │             │╌╌╌╌true╌╌╌╌►│             │             │
  │             │             │             │  add(AssistantMessage)    │
  │             │             │             │────────────►│             │
  │◄╌╌╌╌╌╌╌╌╌╌ "Stopped." ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌│             │             │
```

The loop arms the interrupt around the provider call and around a tool that answers
`stopsOnInterrupt()` with true. Around nothing else. A tool that has not said an interrupt is safe
is never interrupted, because arming every tool would rest the safety of the loop on every tool
author writing correct cleanup, for ever.

A tool that works in many steps stops itself instead. It reads a `StopCheck` between the steps and
returns an `Err` that says what it changed. `EditFile` reads it on one side of `writeAtomic` and
never inside, which is what makes its guarantee hold: the edit is fully applied and the model gets
an `Ok`, or the file is untouched and the model gets an `Err` that says so.

```
User         Watcher    Cancellation      Agent     Conversation      Tool
  │             │             │             │             │             │
  │             │             │◄─stopped()──│             │             │
  │             │             │╌╌╌╌false╌╌╌►│             │             │
  │             │             │             │─────execute(args)────────►│
  │             │             │             │             │             ┃
  │─────ESC────►│             │             │             │             ┃  tool 1
  │             │─request()──►│             │             │             ┃  runs on
  │             │             │             │             │             ┃
  │             │             │◄──── stopped() ─────────────────────────┃
  │             │             │╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ true ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌►┃
  │             │             │             │             │             ┃
  │             │             │             │◄╌╌╌ ToolResult.Err ╌╌╌╌╌╌╌┃
  │             │             │             │  add(ToolMessage)         │
  │             │             │             │────────────►│             │
  │             │             │◄─stopped()──│             │             │
  │             │             │╌╌╌╌true╌╌╌╌►│             │             │
  │             │             │             │             │             │
  │             │             │        tool 2 never starts              │
  │             │             │             │  add(ToolMessage) that    │
  │             │             │             │  says it was stopped      │
  │             │             │             │────────────►│             │
  │             │             │             │  add(AssistantMessage)    │
  │             │             │             │────────────►│             │
  │◄╌╌╌╌╌╌╌╌╌╌ "Stopped." ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌│             │             │
```

The loop asks `stopped()` **before** each tool call, and once more after the policy answers. A tool
that has already started therefore runs to the end and its real result is appended the normal way.
The check that ends the turn happens where the next tool would have started. The second check is
there because a policy can make its own model call, so the user can press ESC while the check runs,
and konacode must not then put an approval question to a user who asked it to stop.

A thread interrupt stops none of the four file tools. This was measured on JDK 21.0.2:
`Files.list`, `Files.newInputStream`, `Files.readAllBytes`, `Files.writeString`, `Files.move` and
`Files.deleteIfExists` all run to the end with the interrupt status already set. So those four
answer `stopsOnInterrupt()` with false, and asking is the only mechanism that works for them.
`run_command` answers true. It waits for the process in short steps, and both the interrupt and
the `StopCheck` end that wait. It then ends the process and every process it still owns.

## A reply that lies about being finished

The invariants above contain one that does more work than it looks:

> **An AssistantMessage that carries no ToolCalls means the model is done.**

The loop has no other test for completion. A model can write a tool call as prose. The reply then
carries no ToolCalls. That reply is correct in form and it means "done". The model meant the
opposite. Some local models do this. qwen3-coder does it in about one turn in four.

konacode treats this as a provider defect. It is not a domain idea. `LlmClient` promises text or
tool calls, and it promises them faithfully. A model that writes the call as prose gives a broken
response from that provider. Therefore the transport repairs it. `Client` finds such a reply
and sends the same request again, one time. The loop never learns that this happens.

The detector misses cases on purpose. A wrong refusal costs more than a missed one. konacode reads
its own repository, which contains many tool call formats. A model that quotes one of them is
correct, and konacode must not refuse that reply. See
[the design](docs/superpowers/specs/2026-08-21-reply-validation-design.md).
