# The FreeHand mode — design

**Date:** 2026-12-18
**Status:** approved, pending implementation plan
**Issue:** [#69](https://github.com/bbossola/konacode/issues/69)

## Problem

konacode decides a lot before the model sees the task. It gives the model six tools, a fixed
command timeout, a limit of 8 iterations, and a context that only the user can compact. The model
cannot see how large its context is, or what the turn costs.

[microsoft/FreeHand](https://github.com/microsoft/FreeHand) tests the opposite approach. It gives a
frontier model four things, and leaves every other decision to the model:

1. One `bash` tool, with a timeout that the model sets.
2. A prompt of about 200 words. It describes the runtime and gives no rules.
3. A transcript file. The model edits the file to remove, shorten or reorder its own context.
4. A meter. After each request, the model reads the context size, the tokens, the cost and the time.

Its paper reports a higher score and a lower cost than the first-party harnesses on five
benchmarks. It also reports that smaller models do worse with this approach.

## Decision

**FreeHand is a mode of konacode, and not a fork.** The system property `konacode.mode` selects it.
The loop, the transport, the codecs, the trace, the policy seam and the two interfaces stay the
same. The mode changes these things:

| Part | Default mode | FreeHand mode |
|---|---|---|
| The tools | six | `run_command` only |
| The shell | `sh -c` | `bash -c` |
| The system prompt | four lines of advice | a description of the runtime, with no advice |
| The first message | none | the environment, the instruction files and the skills |
| The iteration limit | 8, or 24 with a plan | 1000 |
| The context | in memory only | in memory, and in a file that the model edits |
| The meter | none | one line after each request |

Three changes serve both modes: the full output of a long command, the reasoning that the Responses
API keeps, and the cache key. Each part is a separate change. See "The order of the work".

## Part 1 — the tool

### One tool, two descriptions

`run_command` stays the same class. Its description tells the model to use the file tools for a
file, and the FreeHand list has no file tool. A description is prompt text, so that list needs a
second one.

`RunCommand` takes its description as the last argument of its constructor. `RunCommand` holds the
two texts as constants, because a tool description belongs with the tool, and one test pins both.
Each name says what the text states, and not which mode uses it, so `RunCommand` knows nothing about
FreeHand:

- `DESCRIPTION` — the text of today. It is for a list that also holds the file tools.
- `DESCRIPTION_WITHOUT_FILE_TOOLS` — the new text. It names no other tool.

`RunCommand` also takes its shell, and the folder for the full output. See "The shell" and "The
full output". `Main` builds the two lists:

```java
// The default list
ToolRegistry.of(
        new ListFiles(workspace, cancellation),
        new ReadFile(workspace, cancellation),
        new EditFile(workspace, cancellation),
        new DeleteFile(workspace),
        new RunCommand(workspace, cancellation, commandTimeout, RunCommand.SH, RunCommand.DESCRIPTION, outputs),
        new PlanTool(budget));

// The FreeHand list
ToolRegistry.of(new RunCommand(workspace, cancellation, commandTimeout, RunCommand.BASH, RunCommand.DESCRIPTION_WITHOUT_FILE_TOOLS, outputs));
```

The shell and the description are the two differences. The schema is the same in both lists.

### The shell

FreeHand runs each command with bash. In FreeHand mode the shell is the only way to act, and a
large model writes bash: `[[ ]]`, `source`, arrays and `{a,b}`. Where `sh` is `dash`, those lines
fail.

`RunCommand` holds two constants: `SH` is `sh -c`, and `BASH` is `bash -c`. The default list keeps
`SH`, so the default mode does not change. The FreeHand list uses `BASH`. In FreeHand mode, `Main`
looks for `bash` on the `PATH` at start. When it is absent, konacode prints one line and exits 1.

konacode does not use `-l`, which FreeHand uses. A login shell reads the profile of the user, and a
profile can print text or change the folder. konacode already gives the command its own environment.

A description names the shell and the timeout with `{shell}` and `{timeout}`. `RunCommand` writes
the values that it holds, so a description cannot name a shell that the tool does not use.

### The timeout that the model sets

`timeout_seconds` is optional, and both lists have it. When the model leaves it out, the timeout is
the value of `konacode.command.timeoutSeconds`. The field in the schema explains it, so
`DESCRIPTION` does not change.

**The property stays the upper limit.** `Main.commandTimeout` says that the user owns this value,
because a model that could raise it would escape the limit. That rule holds. A value above the
limit, below 1, or not a whole number is an `Err`, and the command does not run. The `Err` names
the limit, so the model can call again with a smaller value.

In the default mode, the model can now ask for a shorter timeout. It cannot ask for a longer one.

### Jobs in the background

This needs no code. A background job that writes to the pipe keeps the pipe open, and
`RunCommand` already reports this with `<output may be incomplete>`. A job that writes to a file
leaves the pipe alone. `DESCRIPTION_WITHOUT_FILE_TOOLS` says so, the way FreeHand does:

> For a job that must keep running, start it in the background and send its output to a file:
> `nohup CMD > LOG 2>&1 &`. Read the file later.

A detached job outlives the shell, so a timeout and `esc` do not end it. That is the purpose of a
detached job. The description says this too.

### The full output

`CappedOutput` keeps the first 50 KB and the last 50 KB, and the middle is lost. FreeHand saves the
full output to a file, and its cut mark names the file. The model then searches the file when the
middle holds what it needs.

`RunCommand` writes the whole stream to `~/.konacode/outputs/<session>/<n>.log` while the command
runs. konacode keeps the file only when the cap removed bytes, and the `<removed …>` mark ends with
the path. Otherwise konacode deletes the file.

**The file holds at most 20 MB.** After that, konacode stops writing the file, and the mark says
that the file is incomplete. This is the reason that `RunCommand` gives today against a temporary
file: one command that does not stop must not fill the disk. konacode keeps the newest 100 session
folders, the way `JsonlTrace` keeps its files.

Both modes do this, because one code path is simpler than two. In the default mode the file is
outside the project, so a read of it goes to the judge.

### The text of `DESCRIPTION_WITHOUT_FILE_TOOLS`

```
Run a shell command in the project directory and give back what it printed.
The command runs with {shell}. Standard output and standard error come back together.
The last line is `<exit N>`, where N is the exit code.
konacode stops the command after timeout_seconds. The default and the maximum are both {timeout} seconds.
For a job that must keep running, start it in the background and send its output to a file:
`nohup CMD > LOG 2>&1 &`. Read the file later. A timeout does not stop that job.
The command gets no standard input. Long output keeps the first part and the last part, and the
mark between them names a file that holds all of it.
```

## Part 2 — the prompt and the context

`Main.freehandPrompt(directory, transcript)` writes it. `MainTest` pins it, the way it pins the
prompt of today.

```
You are konacode, a coding agent. You run inside a small loop. The loop sends this conversation to
you, runs the tool that you call, and adds the result. How you do the task, and how you use your
context, is your decision.

The working directory is {directory}. The tool is run_command.

Your context is in the file {transcript}. konacode writes it before each request. You can edit it
to remove, shorten or reorder any message. When the file changed, konacode sends your version.
Keep each tool result after the call that made it. A good context holds only what the task needs.

At the end of the last tool result of each request, konacode adds one line that starts with
<meter:. It gives the context size and the tokens of this session, the cost when konacode knows
the price of the model, and the time of this turn.

When the task is done, reply without a tool call. That reply ends the turn, so say what you made
and where.
```

The rule about the tool results is the rule that `Transcript` checks. A prompt that hides a rule
makes the model fail and read an `Err` to learn it.

### The context of the project

FreeHand sends a `<context>` block once, in the first message of a session. konacode does the
same, with the shape that `Compaction` already uses: the conversation starts with the system
message, one `UserMessage` that holds the block, and one `AssistantMessage` that acknowledges it.
The two messages are in the transcript file, so the model can shorten or remove them.

```
<context>
<environment>
directory: /home/b/projects/konacode
os: Linux 6.8.0 (amd64)
shell: bash -c
date: 2026-12-18
git root: /home/b/projects/konacode
</environment>
<user_instructions path="/home/b/.konacode/AGENTS.md">
...
</user_instructions>
<project_instructions path="/home/b/projects/konacode/CLAUDE.md">
...
</project_instructions>
<skills>
Instructions for one kind of task, one file each. Read a file when your task matches its description.
- review: Review a change for bugs (/home/b/.konacode/skills/review/SKILL.md)
</skills>
</context>
```

- konacode writes no tag for a part that is absent.
- The user file is `~/.konacode/AGENTS.md`.
- The project files go from the git root down to the working directory. In each folder konacode
  reads the first of `AGENTS.md` and `CLAUDE.md` that exists.
- konacode cuts each file at 40,000 characters, and the cut names the path.
- `SkillRegistry` gives the skills. The model reads a `SKILL.md` with the shell, and `/skill`
  still works.

**The opening.** `/clear` and `/compact` keep the system message today. They keep the opening
instead: the messages before the first message the user typed. In the default mode the opening is
the system message only, so the default mode does not change. `Commands` and `Compaction` hold a
`List<Message> opening` in place of the `SystemMessage`.

**An instruction file is text that an attacker can write.** The judge never reads the conversation,
so a file in the block cannot change a verdict. The file can still change what the model tries.
FreeHand reads the project files only in a folder that the user trusts. konacode reads them with
no question: the user starts konacode in the folder, and the judge still sees every command.

## Part 3 — the transcript

### Where the file is

`~/.konacode/transcripts/<session>.json`, beside `~/.konacode/traces/`. It is outside the project,
so `git status` does not show it, and a `git clean` does not remove it. `Transcript` keeps the
newest 100 files and removes the older ones when it opens, the way `JsonlTrace` does.

### The format

konacode writes its own format, and not the wire format of a provider. The codecs stay the only
place that knows a wire format, and the file stays the same when the user changes the provider.

```json
{
  "messages": [
    {"role": "user", "text": "run the tests and fix the failure"},
    {"role": "assistant", "text": "", "toolCalls": [
      {"id": "call_1", "name": "run_command", "arguments": "{\"command\":\"mvn -q test\"}"}
    ], "reasoning": ["{\"type\":\"reasoning\",\"encrypted_content\":\"gAAAA...\"}"]},
    {"role": "tool", "toolCallId": "call_1", "content": "...\n<exit 1>"}
  ]
}
```

`arguments` stays a string, because `ToolCall.argumentsJson` is a raw string on purpose.
`reasoning` holds strings for the same reason. See "Part 4".

**The system message is not in the file.** `Transcript` writes every message after it, and puts it
back in front when it reads an edit. Every message in the file is the model's to edit, and the
system message stays first and unchanged, as `SystemMessage` requires. FreeHand does the same: it
sends its prompt beside the transcript, and not in it.

### When konacode reads and writes it

One place, immediately before each request in `Agent.chat`:

1. **Read.** When the bytes of the file differ from the bytes konacode wrote last, the model or the
   user edited the file. konacode checks the edit. An edit that passes becomes the conversation.
2. **Write.** konacode writes the conversation to the file, with a temporary file and an atomic
   move, and it keeps the SHA-256 of the bytes.
3. **Send.** The request goes to the provider.

The model edits the file with `run_command`, in the middle of an iteration. Messages that konacode
added after its last write are not in the file: the reply that held the call, and the results of
the calls. konacode keeps those messages, and adds them after the edited messages. FreeHand does
the same.

`/clear` and `/compact` call `Conversation.restart`, and the file does not change. At the next
request the file still holds the bytes konacode wrote, so konacode reads no edit and writes the new
conversation.

**The conversation stays the only state.** The file is a copy that the model can edit, and an edit
goes back through `Conversation.restart`. The loop holds no second history.

### What konacode refuses

An edit that breaks one of these rules does not change the conversation. konacode keeps the
messages it had, and writes them to the file again.

1. The file is larger than 16 MB, or it is not UTF-8.
2. The JSON does not parse, or a message has an unknown `role` or a missing field. The role
   `system` is unknown in the file.
3. A `tool` message does not follow the `assistant` message that holds its call id, or a call has
   no result. A provider refuses that conversation, so the turn would fail.
4. A `reasoning` item is not one that konacode wrote. The content is encrypted, and the provider
   refuses an item that it did not write. The model can remove an item, but it cannot change one.

konacode does not repair an edit. A repair guesses what the model meant, and a wrong guess sends a
context that nobody wrote.

**The model can edit every message in the file, user messages too.** It can shorten or remove
what the user typed, and it can rewrite its own replies and the tool results. konacode checks the
shape of the file and never its content, except for the encrypted items. An edit to a user message changes no safety decision: the
loop gives the judge the `userText` it received, and not the text in the conversation.

### What the model reads about an edit

konacode adds one line to the end of the last `ToolMessage` of the iteration, the way
`RunCommand` adds `<exit N>`. The angle brackets say that konacode wrote the line.

- `<transcript: konacode used your edit. Messages before the edit: 42. Messages after the edit: 17.>`
- `<transcript: konacode did not use your edit. The tool result for call_7 does not follow its call.>`

The line names one fault, and no word that the model wrote. An `Err` that the model reads is
prompt text, and a message about a kind of edit teaches the model a rule.

When the last message is not a `ToolMessage`, the line goes to the trace only. That happens when
the user edits the file between two turns, and then no model is there to read it.

## Part 4 — the Responses API

### The reasoning

FreeHand keeps the reasoning of the model from one request to the next. The Responses API gives each
step of reasoning as an item with encrypted content. FreeHand stores the items in the transcript and
sends them back. konacode sends `store: false` and asks for no item, so the model reasons again
from zero on each request. `ResponsesCodec` already names this passthrough as the next change.

- `ResponsesCodec` asks for `include: ["reasoning.encrypted_content"]`. It reads each `reasoning`
  item of the reply, and sends it back in `input` before the calls of the same reply.
- `AssistantMessage` gains `List<String> reasoning`. Each element is one item, as the raw JSON that
  the provider wrote. konacode never reads inside an item, the way it never parses `argumentsJson`.
  A constructor with two arguments gives an empty list, so the call sites of today do not change.
- `ChatCompletionsCodec` ignores the field. Chat Completions gives no such item, so with an API key
  the model still reasons again on each request.
- Both modes get it, because it is a change to the codec. A Codex login uses the Responses API in
  both modes.

The items add tokens to each request, and the meter shows them. FreeHand keeps them by default.

### The cache key

FreeHand sends the session ID as `prompt_cache_key`, so the provider sends every request of a
session to the same cache. An edit to the transcript changes the start of the context, so each
cache hit matters more in this mode.

`ResponsesCodec` takes a cache key in its constructor, and writes it in each request. `Main` makes
one random UUID for each session. The interface `Codec` does not change. `ChatCompletionsCodec`
does not send the key, because a local server can refuse a field that it does not know.

## Part 5 — the meter

### The line

konacode adds one line to the end of the last `ToolMessage` of each iteration, after the
transcript line:

```
<meter: request 7 of turn 3 | context 41,200 tokens | in 210,400 (cached 180,300) out 9,300 | $0.42 | 3.1 min in this turn>
```

- **context** is the `prompt` count of the last request of the main agent.
- **in**, **cached** and **out** are totals for the session, for both agents.
- **cost** is the total for the session, for both agents. It is absent when a model has no price.
- **time** is the time since the start of this turn.

An iteration with no tool call ends the turn, so the model reads no meter after its last answer.

### The data

`Meter` implements `Trace`. `Main` adds it to the `fanOut`, so it reads every event before a level
cuts it. It needs four facts, and the trace carries all of them:

| Fact | Event |
|---|---|
| The model of a request | `RequestSent.model` |
| The tokens of a reply | `TokensUsed`, with a new field `cached` |
| The agent that made it | `FromAgent.agent` |
| The start of a turn and the number of a request | `TurnStarted`, `IterationStarted` |

The judge spends money too, so the meter counts both agents. It takes the context size from the
agent `kona` only.

`Usage` gains `cached`. `ChatCompletionsCodec` reads
`usage.prompt_tokens_details.cached_tokens`. `ResponsesCodec` reads
`usage.input_tokens_details.cached_tokens`. A count that is absent is 0, as for the other counts.

### The prices

konacode holds no price. A price changes, and a number in the code is wrong on the day it changes.
`Meter` reads `~/.konacode/prices.json` once, at start:

```json
{ "gpt-5-mini": { "input": 0.25, "cached": 0.025, "output": 2.00 } }
```

The values are dollars for one million tokens. The numbers above show the format only. A missing
file gives no cost, and a file that does not parse ends konacode with one line, as every wrong
value does. A Codex login pays a subscription and not a price for each token, so the user leaves
that model out of the file.

### How the loop gets the line

`Agent` takes one more collaborator, a `ContextNotes` interface with one method:
`List<String> after(int turn, int iteration)`. The loop adds the lines to the last `ToolMessage`
of the iteration. `ContextNotes.NONE` gives no line, and the default mode uses it. In FreeHand mode
one object joins `Transcript` and `Meter`, so the transcript line comes first.

## Part 6 — the policy

**The default stays the judge.** The mode changes what the model can do, and it does not change
what konacode allows.

Every call is a command, so every call is `RUNS`, and `EffectPolicy` gives back an `Ask` for every
call. The judge therefore judges every call, and each judgement is one more request. That costs
time and money, and the meter shows the cost. `KONACODE_JUDGE_MODEL` can name a cheaper model, so
each judgement costs less. A user who runs konacode in a container can type
`/policy allow-all`, as today. konacode does not select it for the user.

**The judge must know about two places.** The model edits the transcript with a command, and it
reads a full output with a command. Both are in `~/.konacode`, and the judge has no reason to allow
a command there. `AgentJudge` gains an optional `transcriptPath` and an `outputsFolder`. The JSON
object that the judge reads holds each one that konacode gives. The system prompt of the judge gains
one sentence: a command that reads or writes the file at `transcriptPath`, or reads a file in
`outputsFolder`, is a routine part of the work. The default mode gives `outputsFolder` only.

## Configuration

| Name | Kind | Default |
|---|---|---|
| `konacode.mode` | property | `default`. The other value is `freehand`. |
| `konacode.maxIterations` | property | `8`, or `1000` in FreeHand mode |

A wrong value of `konacode.mode` prints one line and exits 1. `konacode.maxIterations.whenPlanning`
has no meaning in FreeHand mode, because there is no plan tool. A value of it in FreeHand mode
prints one line and exits 1, so a user does not set a limit that does nothing.

FreeHand has the same limit: its setting `max_turns` is 1000 for each user message. A pipe has no
`esc`, so a model that does not stop must end at a limit. FreeHand also has an optional limit on
cost, `max_cost_usd`. See "Out of scope".

## The trace

One new event, `TranscriptEdited(int turn, boolean used, int before, int after, String reason)`.
`reason` is empty when konacode used the edit. The level `BASIC` keeps it, because an edit changes
what the model reads next, and a user who reads the trace must see that.

`TokensUsed` gains `cached`.

## The classes

| Class | Package | Change |
|---|---|---|
| `RunCommand` | `tools` | Takes its shell, its description and the output folder. Holds `SH`, `BASH`, `DESCRIPTION` and `DESCRIPTION_WITHOUT_FILE_TOOLS`. Gains `timeout_seconds`. |
| `FullOutput` | `tools` | New, public, because `Main` calls `sessionFolder`. Writes the whole stream to one file, up to 20 MB. |
| `AssistantMessage` | `llm` | Gains `reasoning`. |
| `Usage` | `llm.http` | Gains `cached`. |
| `ChatCompletionsCodec`, `ResponsesCodec` | `llm.openai` | Read the cached count. |
| `ResponsesCodec` | `llm.openai` | Asks for the reasoning items and sends them back. Takes the cache key. |
| `Compaction` | `agent` | Keeps the opening in place of the system message. |
| `Commands` | `cli` | Keeps the opening in place of the system message. |
| `ProjectContext` | `cli` | New. Writes the `<context>` block. |
| `TraceEvent` | `trace` | `TokensUsed` gains `cached`. New `TranscriptEdited`. |
| `ContextNotes` | `agent` | New interface, with `NONE`. |
| `Meter` | `agent` | New. Implements `Trace` and gives the meter line. |
| `Prices` | `agent` | New record, read from `prices.json`. |
| `Transcript` | `agent` | New. Writes the file, reads an edit, checks it, and gives the transcript line. |
| `Agent` | `agent` | Takes `ContextNotes` and an optional `Transcript`. Reads and writes the file before each request. |
| `AgentJudge` | `agent` | Takes an optional transcript path and an optional outputs folder. |
| `Main` | `cli` | Reads `konacode.mode`, and builds the registry, the prompt, the opening, the budget and the notes. Looks for `bash` in FreeHand mode. |

`Meter` and `Transcript` are in `agent`, because the loop calls them and `Conversation` is there.
`tools` still does not depend on `llm`.

## The order of the work

Each step is one pull request, and each step is useful alone.

1. **The cached count.** `Usage`, the codecs and `TokensUsed`. The trace shows the cache.
2. **The reasoning and the cache key.** `ResponsesCodec` and `AssistantMessage`. Both modes gain.
3. **The meter.** `Meter`, `Prices` and `ContextNotes`. The default mode can turn it on later.
4. **The tool.** The shell, the description, `timeout_seconds`, the full output, and the outputs
   folder for the judge.
5. **The mode.** `konacode.mode`, the prompt, the opening, the registry and the limit, with no
   transcript file.
6. **The transcript.** `Transcript`, the new trace event, and the change to the judge.

After step 5 the mode runs, and a user can compare it with the default mode on one task.

## Rejected alternatives

**Put `Usage` on `AssistantMessage`.** The loop would read the counts with no new sink. But
`AssistantMessage` is in `llm` and is part of the conversation, so the counts would go into the
transcript file and into every later request. The trace already carries the counts.

**Add the meter as a `UserMessage`.** The user did not type it, and the judge reads `userText` as
what the user asked for. A line at the end of a tool result is a line konacode wrote, as
`<exit N>` is.

**Write the provider wire format to the file.** The model would edit the format it reads. But the
file would change shape when the user changes the provider, and the codecs would stop being the
only place that knows a wire format.

**Repair a broken edit.** FreeHand gives a call with no result an error result. konacode refuses
instead, because a repair sends a context that the model did not write, and the model does not
learn why.

**Rename `run_command` to `bash` in FreeHand mode.** The tool then has two names, and the trace,
the judge and a standing permission name one tool. The description says which shell runs.

**Use bash in the default mode too.** One shell is simpler. But some systems have no bash, and the
default mode works there today.

**Ask once for each folder before konacode reads its instruction files.** FreeHand does this. But
konacode would need a store for the answers, and the judge already sees every command that a file
can lead the model to try.

**Put the context of the project in the system prompt.** It would survive `/clear` with no change to
`Commands`. But the model could not remove it, and an instruction file can hold 40,000 characters
that every request then pays for.

**An enum that selects the description.** It only chooses between two texts, and the text itself
does that job with no new type.

**A second class for the FreeHand list.** It runs a command the same way, so it copies the code of
`RunCommand` or shares it, for a different text only.

**Select `AllowAllPolicy` in FreeHand mode.** FreeHand asks nothing, and the comparison would be
closer. But a mode that the user selects for a different prompt must not also remove the safety
check without a word. `/policy allow-all` is one line, and the user types it.

**Refuse to start until the user names a policy.** Nothing about safety would change without the
user's words. But it adds a property, and the judge already gives a safe default.

**Give `READS_INSIDE` to a command that only reads**, such as `ls` or `git status`, so the judge
does not see it. This needs a shell parser, and `RunCommand.expands` says why konacode parses no
shell line: one bug gives a pass to a line that is not safe.

**Keep the system message in the file, and refuse an edit that changes it.** The model would read
one more rule, and konacode would hold one more refusal. Out of the file, there is nothing to refuse.

**Let the API check the edit.** FreeHand sends the edit, and restores the last accepted copy when
the API refuses it. konacode checks the pairs first, so a broken edit costs no failed request.

## Out of scope

- Images in the transcript.
- A fallback when the context passes the window of the model. A `400` ends the turn as an
  `LlmException` today, and the user can type `/compact`. **This is a risk.** With 1000 iterations,
  a long task can pass the window, and FreeHand compacts at that point.
- The Responses API with an API key, so that the reasoning passes through with a key too.
- The cache key in `ChatCompletionsCodec`.
- The size of the window in the meter. konacode does not know it.
- A trace that the model cannot read. At the level `FULL`, the trace in `~/.konacode/traces` holds
  every request, so the model can read its removed context again. FreeHand keeps its trace outside
  the folder where the model works.
- The prompt part for progress updates that FreeHand adds to an interactive session.
- Resuming a session from its transcript file.
- A limit on the cost of a turn, as FreeHand `max_cost_usd`. The meter gives the data for it.
- Showing the meter on the screen. The trace carries `TokensUsed` at the level `FULL`.
- A benchmark that compares the two modes.

## Tests

- `RunCommandTest`: the tool runs the shell it received, and its description names that shell and
  the timeout. A long output keeps a file, and the mark names it. A short output keeps no file. A
  stream past 20 MB stops the file, and the mark says so. The tool gives the description it received, and the schema holds
  `timeout_seconds`. `DESCRIPTION_WITHOUT_FILE_TOOLS` names no other tool. A `timeout_seconds` above the
  limit, below 1, or not a number is an `Err` and starts no process. A value under the limit stops
  a `sleep` at that time.
- `ChatCompletionsCodecTest`, `ResponsesCodecTest`: the cached count, and 0 when it is absent.
- `ResponsesCodecTest`: the request asks for the encrypted reasoning and holds the cache key. A
  reasoning item of the reply comes back in the next request, before the calls of its reply, with
  the same bytes.
- `ProjectContextTest`: each tag, no tag for an absent part, the order of the project files, the
  cut at 40,000 characters, and the list of skills.
- `CommandsTest`, `CompactionTest`: `/clear` and `/compact` keep the opening.
- `MeterTest`: totals across two agents, the context from `kona` only, no cost for a model with no
  price, and the format of the line.
- `TranscriptTest`: the format round trip for each message kind. The file holds no system
  message, and an edit keeps the system message first. An edit to a user message is used. An edit that removes a reasoning item is used. Each of the four refusals keeps
  the conversation. A good edit replaces the messages and keeps the tail. An unchanged file reads
  no edit. A file after `/clear` reads no edit.
- `AgentTest`: the loop writes the file before each request, sends an edit the model made with a
  tool, and adds the notes to the last `ToolMessage` only.
- `AgentJudgeTest`: the JSON holds `outputsFolder` in both modes. It holds `transcriptPath` in FreeHand mode, and does not hold it in the
  default mode.
- `MainTest`: the FreeHand prompt, the one tool, the limit of 1000, and the refusal of a wrong
  `konacode.mode`, of `konacode.maxIterations.whenPlanning` in FreeHand mode, and of FreeHand mode
  with no `bash`.

Every test stays offline. A test of `Transcript` uses a temporary folder, and a test of `Meter`
uses events it builds.

## Decisions in review

1. The iteration limit is 1000 in FreeHand mode, the same as FreeHand.
2. The judge stays the default policy in FreeHand mode.
3. The model can edit every message in the file, user messages too. The system message is not in
   the file.
4. FreeHand mode runs `bash -c`. The default mode keeps `sh -c`.
5. The model gets the reasoning items, the full output of a long command and the context of the
   project, as in FreeHand.
6. konacode reads the instruction files of the project with no question.
