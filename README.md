```
 █████
░░███
 ░███ █████  ██████  ████████    ██████
 ░███░░███  ███░░███░░███░░███  ░░░░░███
 ░██████░  ░███ ░███ ░███ ░███   ███████
 ░███░░███ ░███ ░███ ░███ ░███  ███░░███
 ████ █████░░██████  ████ █████░░████████
░░░░ ░░░░░  ░░░░░░  ░░░░ ░░░░░  ░░░░░░░░
```

**A coding agent in Java 21.** No framework, no orchestration library, no magic — a loop, six
tools, and a language model with opinions.

## The whole trick

Watching an agent chain file reads together, spot a bug and fix it feels like watching something
think. Underneath, it is this:

1. Send the conversation — *all of it, every time* — to the model, along with descriptions of
   the tools it is allowed to call.
2. If the model answers with text, print it. Done.
3. If it answers with a tool call instead, run the tool, append the result to the conversation,
   and go back to step 1.

That is `Agent.respond()`. Nobody taught the model to list a directory before reading a file, or
to re-read a file after a failed edit. That behavior emerges from the loop and the tool
descriptions alone.

## The six tools

| Tool | What it does | Guardrail |
|---|---|---|
| `list_files` | Snapshot of a directory | Capped at 200 entries |
| `read_file` | Return a file's contents | Capped at 100 KB |
| `edit_file` | Exact-match string replacement (creates the file when `old_str` is empty) | Refuses ambiguous matches |
| `delete_file` | Remove a file | Refuses a directory |
| `run_command` | Run a shell line in the project directory | Stopped by the timeout, default 600 seconds |
| `plan` | Record the steps of the work, and give the list back | Capped at 20 steps of 200 characters |

A tool is a name, a description the model reads, a JSON schema, and a function that runs when
the model asks for it. Adding a seventh means writing one class and registering it.

FreeHand mode gives the model `run_command` only. See [FreeHand mode](#freehand-mode).

## Approval

konacode reads and writes inside this project with no question. A call to `plan` records the steps
of the work, and it reaches nothing outside the session, so that call needs no question either. For
a read or a write outside this project, and for a command, a judge decides. The judge is a second agent. It reads the name of the
tool, what the call does, what the call acts on, where the project is, and the message you typed,
and it answers allow, ask or deny. It answers ask when it is not sure, and konacode then puts the
question to you. In the rich interface the question looks like this:

```

read_file wants to read outside this project.

  /etc/passwd

  y  read it once
  n  refuse
  a  always, for read_file in /etc
```

Answer `y`, `n` or `a`. `y` runs the call once. `n` refuses it, and konacode asks again the next
time, because one answer covers one call. `a` runs it, and every later call the same tool makes in
the same folder, for the rest of this session. `esc` refuses and stops the turn. A pipe cannot ask a
question, so it refuses every call outside this project, and every command, that the judge does not
allow.

**A call inside this project reaches no judge.** konacode reads, writes and deletes a file inside
this project with no question and no judgement, in a terminal and in a pipe. The judge sees a read
or a write outside this project, and a command. Read that sentence before you trust a piped
session.

konacode prints a `judged:` line for every call the judge answered, because a call the judge allowed
runs with no question. When the judge denies a call, konacode refuses it and tells the model why.
`/policy` shows or changes what konacode asks:

```
/policy allow-all    allow every call
/policy effect       ask about every read and write outside this project, and every command
/policy judge        ask the judge, and ask you about what it does not clear
```

`judge` is the setting konacode starts with, in a terminal and in a pipe.

`run_command` asks about the command line, and `a` then covers that exact line. A line that holds
`$`, `` ` ``, `*`, `?`, `[` or `~` means something else on another day, so konacode offers `y` and
`n` only.

## Skills

A skill is a folder inside `~/.konacode/skills/`, with a `SKILL.md` file that names it and
describes it.

```
/skill                    list the skills
/skill commit-message     load one into the conversation
```

`/skill` lists every skill, with its description. `/skill <name>` loads one skill into the
conversation. You can load several skills at the same time, and `/clear` removes them all. The
model reads a reference file in the skill folder with `read_file`, only when it needs it.

## FreeHand mode

FreeHand mode gives the decisions to the model. The default mode decides a lot before the model
sees the task: six tools, a fixed command timeout, a limit of 8 requests, and a context that only
you can compact. The model cannot see how large its context is, or what the turn costs. FreeHand
mode removes those decisions, and shows the model those numbers.

> **Use FreeHand mode at your own risk.** FreeHand mode is an experiment. The model writes every
> command, and `bash` can reach every file that your user can reach. The judge is a second model,
> and it can make a mistake: it can allow a command that does damage. The answers of the judge can
> also change from one session to the next. konacode gives no warranty, as the [MIT license](LICENSE)
> says. Start FreeHand mode only in a folder that git or a backup protects, and with no secret in
> the environment. A container or a virtual machine is safer. Read each question before you answer
> it.

### The inspiration

[microsoft/FreeHand](https://github.com/microsoft/FreeHand) tests the opposite approach to a
harness with many rules. It gives a frontier model four things, and leaves every other decision to
the model:

1. One `bash` tool, with a timeout that the model sets.
2. A short prompt. It describes the runtime and gives no rules.
3. A transcript file. The model edits the file to remove, shorten or reorder its own context.
4. A meter. After each request, the model reads the context size, the tokens, the cost and the time.

Its paper reports a higher score and a lower cost than the first-party harnesses on five
benchmarks. It also reports that smaller models do worse with this approach. Use a strong model.

konacode implements the four ideas in its own loop. FreeHand mode is a mode, and not a fork. The
loop, the transport, the trace, the judge and the two interfaces stay the same.

### Start it

```bash
OPENAI_API_KEY=sk-... java -Dkonacode.mode=freehand -jar target/konacode.jar
```

With a [ChatGPT subscription](#a-chatgpt-subscription):

```bash
KONACODE_AUTH=codex java -Dkonacode.mode=freehand -jar target/konacode.jar
```

konacode needs `bash` on the `PATH` in this mode. It prints one line and exits when `bash` is not
there. It also exits when `konacode.maxIterations.whenPlanning` is set, because FreeHand mode has no
`plan` tool. Type `/tools` to see the one tool.

### What changes

| Part | Default mode | FreeHand mode |
|---|---|---|
| The tools | six | `run_command` only |
| The shell | `sh -c` | `bash -c` |
| The system prompt | four lines of advice | a description of the runtime, with no advice |
| The first message | none | the environment, the instruction files and the skills |
| The requests in a turn | 8, or 24 with a plan | 1000 |
| The context | in memory only | in memory, and in a file that the model edits |
| The meter | none | one line after each request |

### How a turn works

1. konacode writes the conversation to the transcript file.
2. konacode sends the conversation and the one tool to the model.
3. The model calls `run_command`. The judge reads the command and allows it, refuses it, or
   gives the question to you.
4. konacode runs the command with `bash -c`, and adds the result to the conversation.
5. konacode reads the transcript file. If the model edited it, konacode checks the edit.
6. konacode adds the meter line to the end of the last result, and a transcript line when the model
   edited the file.
7. konacode goes back to step 1. The turn ends when the model replies with no tool call, or after
   1000 requests.

The meter line looks like this:

```
<meter: request 1 of turn 3 | context 4,391 tokens | in 18,063 (cached 6,747) out 747 | 0.1 min in this turn>
```

The tokens include the judge. The line holds a cost only for a model in
`~/.konacode/prices.json`:

    { "example-model": { "input": 1.0, "cached": 0.1, "output": 8.0 } }

The values are dollars for one million tokens. konacode holds no price: copy the prices of your
model from the page of your provider.

### The first message

The first message holds a `<context>` block, and the model reads it before your first message:

- the environment: the directory, the operating system, the shell, the date and the git root;
- your own instructions, from `~/.konacode/AGENTS.md`;
- the instructions of the project: the first of `AGENTS.md` and `CLAUDE.md` in each folder, from
  the git root down to the working directory;
- the list of [skills](#skills), with the path of each `SKILL.md`.

konacode cuts each file at 40,000 characters, and the cut names the path of the whole file. The
walk up to the git root stops at a folder that another user owns, as git does. `/clear` and
`/compact` keep this block.

### The transcript

konacode writes the conversation to `~/.konacode/transcripts/<session>.json` before each request.
The file holds every message after the system message:

```json
{
  "messages" : [ {
    "role" : "user",
    "text" : "Run the tests, and fix the failure."
  }, {
    "role" : "assistant",
    "text" : "",
    "toolCalls" : [ { "id" : "call_1", "name" : "run_command", "arguments" : "{\"command\":\"python3 -m unittest\"}" } ]
  }, {
    "role" : "tool",
    "toolCallId" : "call_1",
    "content" : "FAIL: test_add ...\n<exit 1>"
  } ]
}
```

The model edits the file with a command, to remove, shorten or reorder messages. It can edit your
messages too. At the end of that request, konacode reads the file. konacode uses the edit, then adds
the messages that came after its last write. Or it refuses the edit, keeps its own conversation,
and writes the file again. A line in the last tool result tells the model which:

```
<transcript: konacode used your edit. Messages before the edit: 27. Messages after the edit: 27.>
<transcript: konacode did not use your edit. The call in message 4 has no result.>
```

konacode refuses an edit that the provider would refuse:

- a file larger than 16 MB, a symbolic link, or a file that is not a regular file;
- a file that is not UTF-8, or not valid JSON;
- an unknown role, or a missing field;
- a tool result that does not follow its call, a call with no result, or a call with the id of an
  earlier call;
- a reasoning item that konacode did not write, or a reasoning item a second time.

The model can remove a reasoning item. It cannot change one, because the provider encrypts it.
konacode never repairs an edit. The trace records each edit as `transcript_edited`, at the level
`basic` too.

### The judge and the cost

The judge reads every command, because `bash` can reach anything. Each judgement is one more
request, so `KONACODE_JUDGE_MODEL` can name a cheaper model. The judge knows two routine cases: a
command that only reads the kept output of a long command, and a command that only reads or writes
the transcript file. `/policy allow-all` removes the judge. Do that only in a folder that you can
lose.

To see what happened, start konacode with `-Dkonacode.trace=basic`. The trace file then holds each
judgement, each edit of the transcript and the tokens of each request. `/trace basic` shows the same
lines on the screen.

## What is new in 0.3.0

0.2.0 put a control layer around the loop. 0.3.0 adds a second way to run the same loop.

- **[FreeHand mode](#freehand-mode).** The model gets one bash tool, a prompt with no advice, a
  meter, and a file that holds its context, which it can edit.
- **A plan tool.** A turn that records a plan can use 24 requests in place of 8.
- **`/compact`** replaces the conversation with a summary that the model writes.
- **[A ChatGPT subscription](#a-chatgpt-subscription)** can pay for the requests.
- **Long output stays.** When konacode cuts the middle of an output, the whole output stays in
  `~/.konacode/outputs/`, and the cut names the file.

[CHANGELOG.md](CHANGELOG.md) has the whole list.

## Run it

You will need Java 21 and an OpenAI API key.

Take the jar from the [latest release](https://github.com/bbossola/konacode/releases/latest):

```bash
OPENAI_API_KEY=sk-... java -jar konacode.jar
```

Or build it:

```bash
git clone git@github.com:bbossola/konacode.git
cd konacode
mvn package
OPENAI_API_KEY=sk-... java -jar target/konacode.jar
```

Add `-Dkonacode.mode=freehand` to start [FreeHand mode](#freehand-mode).

Then chat:

```
Chat with konacode (use 'ctrl-c' to quit)

You: what does this project do?
tool: list_files({"path":"."})
tool: read_file({"path":"pom.xml"})
tool: read_file({"path":"src/main/java/dev/konacode/agent/Agent.java"})
konacode: It's a Java CLI agent that answers questions by calling tools...
```

Every `tool:` line is the model deciding, on its own, that it needs more context before it can
answer.

Things worth trying:

- *"Find the TODO comments in this codebase and tell me which one looks most urgent."*
- *"Write a Java class that plays an emoji guessing game, then improve the hints."*
- *"Rename this method across the project"* — and watch it chain list → read → edit without being
  told to.

## Configuration

| Variable | Required | Default |
|---|---|---|
| `KONACODE_AUTH` | no | `key` |
| `OPENAI_API_KEY` | with `KONACODE_AUTH=key` | — |
| `KONACODE_MODEL` | no | `gpt-5-mini` |
| `KONACODE_JUDGE_MODEL` | no | the value of `KONACODE_MODEL` |
| `KONACODE_BASE_URL` | no | `https://api.openai.com/v1` |

The judge uses the same credential and the same base URL. It runs on every call outside this project and
on every command, so a large main model can have a small fast judge.

`KONACODE_AUTH=codex` uses a ChatGPT subscription in place of the key. See
[A ChatGPT subscription](#a-chatgpt-subscription). The defaults then change: the base URL is
`https://chatgpt.com/backend-api/codex`, and the model is `gpt-6.1-terra`.

Plus seven system properties.

| Property | Values | Purpose |
|---|---|---|
| `konacode.maxIterations` | a whole number, default `8`, or `1000` in FreeHand mode | the ceiling on tool calls for one message |
| `konacode.maxIterations.whenPlanning` | a whole number, default `24` | the ceiling for a turn in which the model records a plan. FreeHand mode has no plan tool, and refuses this property |
| `konacode.ui` | `auto`, `plain`, `rich`, default `auto` | which interface to use |
| `konacode.mode` | `default`, `freehand`, default `default` | whether konacode or the model makes the decisions. See [FreeHand mode](#freehand-mode) |
| `konacode.trace` | `off`, `basic`, `full`, default `off` | how much the trace file records |
| `konacode.trace.maxFiles` | a whole number, default `100` | how many trace files konacode keeps |
| `konacode.command.timeoutSeconds` | a whole number, default `600` | how long one command may run, and the most the model can ask for |

konacode looks for a terminal. It uses the rich interface when it finds one, and the plain
interface otherwise. A pipe therefore gets the plain interface.

The rich interface gives line editing and history, with the arrow keys, `ctrl-a`, `ctrl-e` and
`ctrl-r`. It saves the history in `~/.konacode/chat_history`. Press `alt-enter` to add a second
line, and `enter` to send. It renders markdown, and it turns a spinner while the model thinks.

Press `esc` to stop a turn. konacode stops at the next safe point, prints `Stopped.`, and gives
you the prompt back. The conversation keeps what happened, so you can then ask konacode to undo
what it did.

`ctrl-c` behaves as it always has, and `esc` did not change it: at the prompt it clears the line,
and during a turn it ends konacode. `ctrl-d` quits.

Eight commands work in both interfaces.

| Command | Action |
|---|---|
| `/help` | show the commands |
| `/tools` | show the tools the model can call |
| `/skill` | show the skills, or load one by name |
| `/policy` | show or set what konacode asks before it acts |
| `/trace` | show or set how much the screen reports |
| `/clear` | forget the conversation and start again |
| `/compact` | replace the conversation with a summary the model writes |
| `/exit` | end the session |

Set `konacode.trace=basic` or `konacode.trace=full` and konacode writes a trace of the session
to `~/.konacode/traces/`, one JSON line for each event. The default is `off`, and konacode then
writes no file. `basic` records the loop, the times, the outcome of each turn and the token
counts. `full` adds the request and the reply, so you can replay a call. `/trace basic` shows the
same events on the screen while the session runs, whether or not the file is on.

### Running without an API key

`KONACODE_BASE_URL` points at any OpenAI-compatible endpoint, so a local model works with no
code changes. With [Ollama](https://ollama.com):

```bash
ollama pull qwen2.5-coder:32b
export KONACODE_BASE_URL=http://localhost:11434/v1
export KONACODE_MODEL=qwen2.5-coder:32b
export OPENAI_API_KEY=ollama          # required non-empty; Ollama ignores it
java -jar target/konacode.jar
```

Pick a model that is genuinely good at function calling — `qwen2.5-coder` and `qwen3-coder` both
are. Smaller general-purpose models will emit a single tool call and then fail to chain, which
is the one thing an agent needs them to do well.

A Claude Pro or Max subscription cannot be used here. Anthropic bans the OAuth token of a Free,
Pro or Max account in every third-party tool since 4 April 2026, and konacode is one.

### A ChatGPT subscription

A ChatGPT subscription pays for the Codex CLI, and konacode can use the same login.

```bash
codex login                     # once; it writes ~/.codex/auth.json
export KONACODE_AUTH=codex
java -jar target/konacode.jar
```

konacode reads the token that `codex login` wrote, and it speaks the Responses API of the Codex
backend. The default model is `gpt-6.1-terra`. `KONACODE_MODEL` picks another one; `codex` shows the
list your plan allows. When the token is stale, konacode prints one line that says to run
`codex login` again. konacode refreshes nothing, and it writes nothing into that file.

Four things to know before you use this:

- No page we could read permits or prohibits it. OpenAI staff said in public that a subscriber
  may use the subscription in the tool they prefer, for personal use of their own subscription.
  A pooled account or a shared credential is not that. Read the terms yourself.
- The endpoint has no SLA, and it can change with no notice.
- OpenAI recommends an API key for production work.
- This route can close. Anthropic tolerated the same thing, then banned it on 4 April 2026.
  `OPENAI_API_KEY` stays the supported route.

konacode names itself in the `originator` and `User-Agent` headers. It never claims to be the
Codex CLI.

## How it is put together

```
src/main/java/dev/konacode/
├── cli/        the two interfaces, the loop, the commands
│   └── markdown/   the renderer
├── agent/      the conversation and the tool loop
├── tools/      the Tool interface, the registry, the five tools
├── policy/     what the agent is allowed to do
└── llm/        the provider interface
    ├── http/       the transport, and the codec and credential contracts
    └── openai/     what OpenAI wrote: two codecs, two credentials
```

Dependencies run strictly downhill: `cli → agent → {llm, tools, policy}`.
[ARCHITECTURE.md](ARCHITECTURE.md) diagrams how a turn actually runs. Three things are
interfaces with a default implementation rather than hardcoded — the tools, the LLM provider,
and the tool policy — so extending any of them is a new class rather than a rewrite. The
conversation is a plain class, because reading all of the history and writing all of it back
covers every change to it. [CLAUDE.md](CLAUDE.md) defines every element; [CONTEXT.md](CONTEXT.md) records why the
design is shaped this way.

## Safety rails

A loop where the model decides when the loop ends deserves some skepticism. konacode keeps
things honest with:

- **A ceiling on tool iterations** per user message, so a confused model cannot run without an
  end. The `plan` tool raises the ceiling of one turn, and konacode puts it back at the start of
  the next turn. Both numbers are yours: `konacode.maxIterations` and
  `konacode.maxIterations.whenPlanning`. In FreeHand mode the ceiling is 1000.
- **Output caps** on reads and listings, so one stray `target/` does not flood the context
  window — or the bill.
- **Unambiguous edits only** — `edit_file` fails loudly rather than guessing when the search
  string matches more than once.
- **A policy** consulted before every tool call. The default policy allows a read and a write
  inside this project, and it asks a judge about everything else. A call to `plan` reaches nothing
  outside the session, so no judge reads it. See [Approval](#approval).
- **Files on disk that you control.** konacode keeps these files in `~/.konacode/`, and each can
  hold a secret that a command printed:
  - `outputs/`: the whole output of a long command, up to 20 MB for each command, for the newest
    100 sessions;
  - `transcripts/`: the whole conversation of a FreeHand session, for the newest 100 sessions;
  - `traces/`: the trace, when `konacode.trace` is not `off`. The level `full` keeps each request
    and each reply;
  - `chat_history`: the lines that you typed.

  konacode sends none of these files anywhere. To remove them, run
  `rm -rf ~/.konacode/outputs ~/.konacode/transcripts ~/.konacode/traces`.

Production agents add sandboxing, token budgets, rate limiting and permission prompts on top.
Same skeleton, more armor. [FOLLOWUP.md](FOLLOWUP.md) tracks what is coming.

## License

MIT.

---

*Inspired by [Nimbo](https://github.com/gscalzo/Nimbo) by Gio Scalzo, and its companion essay
[Demystifying AI Coding Agents in Swift](https://gioscalzo.com/blog/demystifying-ai-coding-agents-in-swift/).*
