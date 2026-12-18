# Follow-up

Deferred work that carries a design consequence. Everything here was considered during the
initial design and consciously left out; this is the record of what was left and what it will
cost.

## 1. Opaque provider passthrough on `AssistantMessage`

**Status:** deferred, but it is the item most likely to hurt if it stays deferred.

`AssistantMessage` is currently `(String text, List<ToolCall> toolCalls)`. Every provider field
that is neither of those is dropped on the floor when a response is decoded, and cannot be sent
back on the following request.

The proposal is one extra component — a `JsonNode raw` (or `Map<String, Object> providerExtras`)
that `ChatCompletionsCodec` populates from the response and writes back verbatim on the next
request, and that **nothing else in the codebase ever inspects**. It is not part of the domain
model; it is a courier.

**Cost now:** about ten lines, and it looks like dead weight.

**Cost later:** it touches the sealed `Message` hierarchy, the codec, and `Conversation` — the
three things every other component depends on. That is a wide change made under pressure, at
the moment you are also trying to get something else working.

**What it unblocks:** reasoning-state preservation across tool calls (below), Anthropic
thinking blocks — which must be passed back unchanged when continuing on the same model — and
provider fields not yet encountered. Each becomes a codec-local change instead of a
hierarchy-wide one.

**Recommendation:** add it now, for the Responses codec. The Codex backend returns the reasoning of
the model as an encrypted item when the request asks for `reasoning.encrypted_content`, and a
client that sends it back keeps the reasoning across the tool calls of one turn. `ResponsesCodec`
is the payload this field waited for. The Chat Completions codec fills it with nothing.

## 2. Reasoning

"Reasoning" names two different capabilities that solve different problems. Both are worth
having; they are not substitutes.

### Model-side reasoning

The model thinks before it answers. This improves *single-step* decisions: which tool to call,
with what arguments, whether this is really the right file.

**Basic support is nearly free.** A `reasoningEffort` field on `ClientConfig` and one line in
each codec. Perhaps five lines, no structural impact.

**Doing it properly is where the trap is.** When a reasoning model makes a tool call, its
reasoning for that turn should be carried into the next request, or it re-derives its thinking
from scratch on every iteration of the loop — paying for it twice, in tokens and in coherence.
Preserving it requires the passthrough field from section 1.

**Built for the Responses codec,** in FreeHand step 2 (issue #69). The research on the Codex backend settled the
question for that provider: the CLI sends `store: false` with `include: ["reasoning.encrypted_content"]`,
the reasoning comes back as an encrypted item, and the CLI sends it back in `input` on the next
request. So the passthrough field of section 1 is sufficient there, and `LlmClient` needs no notion
of conversation state. `ResponsesCodec` asks for the item, keeps it in `AssistantMessage.reasoning`,
and writes it back. Chat Completions has no such item, so that codec fills the field with nothing.

### Harness-side reasoning

Structure the agent imposes on itself: plan before acting, track progress, verify that the last
edit did what it was supposed to, decide when it is finished. This improves *multi-step*
behavior.

The existing loop is already a primitive form of this — observe, act, observe — which is why it
chains tools without being told to. It is also where that stops.

| Capability | Cost | Why |
|---|---|---|
| "Think step by step" in the system prompt | free | it is a string |
| A `plan` tool the model writes into and reads back — **built** | one class, one registration | what the tool registry was for. See [the design](docs/superpowers/specs/2026-08-30-plan-design.md). |
| Reacting to tool failure with corrective guidance | small | `ToolResult.Err` is already typed, so the loop can branch on failure rather than pass a string through untouched |
| Explicit plan-then-act phases | moderate | `Agent` grows a notion of phase; the loop is currently one flat `while` |
| Sub-agents | one class | a `Tool` that owns its own `Agent`. Works because `Agent` depends only on interfaces and does not care that its caller is another agent |

**Note:** `maxIterations` still defaults to 8, and a turn that records a plan runs to
`konacode.maxIterations.whenPlanning`, which defaults to 24. konacode prices the two turns apart,
so a short question does not pay for the room that planning needs.

Three things the `plan` tool does not do. Each one is a standing debt, and not a gap in that
change.

- **Nothing makes the model follow the plan.** konacode checks no step, and it refuses no call
  that the plan does not cover. A plan the model abandons costs the calls and gives nothing.
- **konacode measures nothing about whether planning helps.** The trace already separates the two
  kinds of turn: `IterationStarted` carries the maximum of the turn, and `TurnEnded` carries the
  outcome and the count. So a reader can compare a planned turn with an ordinary one in a JSONL
  file today. Nobody has done it, and no number in this repository says the tool earns its cost.
- **`Effect.NONE` is the first effect that no judge reads.** A call to `plan` raises one konacode
  resource, the number of iterations, with no question to anyone. The bound is
  `konacode.maxIterations.whenPlanning`, so this is a note and not a hole. `NONE` is now the door
  that every later tool acting on the session will use, and the next such tool may reach further.

## 3. Smaller deferred items

- **Path confinement — built.** It became `EffectPolicy`, which asks rather than denies. See
  [the design](docs/superpowers/specs/2026-08-24-approval-design.md).
- **Interactive approval — built.** `Decision` gained the `Ask` case this entry proposed. See
  [the design](docs/superpowers/specs/2026-08-24-approval-design.md).
- **`/compact` — built.** The command asks the model for a summary, and it restarts the
  conversation with the system message and that summary. `Compaction` in `agent` makes the call
  with no tool, under the interrupt, so a failure stays typed and the conversation stays as it
  was. See [the design](docs/superpowers/specs/2026-09-19-compact-design.md). konacode compacts
  nothing on its own: the user asks, and no policy decides.
- **A `run_command` tool — built.** It runs one shell line with `sh -c`. See
  [the design](docs/superpowers/specs/2026-08-27-run-command-design.md).
- **`showAnswer` prints the model's answer with no guard.** Every other place that prints text the
  model wrote goes through `Ansi.oneLine`, because a control character there forges an approval
  question. `RichUi.showAnswer` renders the answer through `Markdown.render`, and an escape code
  reaches the terminal. It is not next to a question, so it forges nothing, and it can still
  repaint the screen. `PlainUi.showAnswer` prints the answer raw. Decide whether an answer is a
  surface konacode must guard, or one the user chose to read.
- **`ToolFinished.output` has no guard, and no printing site shows it yet.** It holds the contents
  of a file, or what a command printed, so konacode did not write it. `TraceLine` prints the name,
  the result and the time, and never the output. `JsonlTrace` writes it through Jackson, which
  escapes a control character. The day a printing site shows it, it needs `Ansi.oneLine` like every
  other such string.
- **`Ansi.visibleLength` counts columns — built.** It counted characters, so a fullwidth character
  passed the cut in `RichUi` with two columns and wrapped into a second line at column 1. A review
  forged a `tool:` line that way, on the `judged:` line, which prints at every trace level.
  `visibleLength` counts columns now, and `cutToColumns` cuts by them, so word wrap, table
  alignment and the cut all read one count.
- **An approved command line can run code written later.** `a` remembers the exact line, and the
  line is honest. Its meaning is not: `make` reads a `Makefile`, and the model may change that file
  inside the project with no question, then run the approved line again with no question. No test
  of the characters in a line can see this. Decide whether an `ExactCommand` permission should end
  when a file inside the project changes. The judge does not close this, because a call a standing
  permission covers never reaches the judge.
- **`AllowAllPolicy` was the default for a piped session — built.** Both interfaces now start with
  `JudgePolicy`, so a pipe refuses every call outside this project, and every command, that the
  judge does not allow. A call inside this project reaches no judge, so a pipe still edits and
  deletes a file there. `AllowAllPolicy` stays, and `/policy allow-all` selects it. See
  [the design](docs/superpowers/specs/2026-08-28-judge-design.md).
- **The judge remembers nothing, so it costs one model call for every judged call.** `AgentJudge`
  restarts its conversation before each judgement, so the same command in one turn is judged twice.
  The user pays the latency and the tokens each time. `KONACODE_JUDGE_MODEL` reduces the price and
  not the count. A judge that remembers its own answers, and a permission written to disk, are both
  out of scope of [the design](docs/superpowers/specs/2026-08-28-judge-design.md).
- **A judge failure refuses the call in a pipe.** The judge answers with the question when it cannot
  decide, and `PlainUi` answers `NO` to every question. So a provider failure in the judge turns a
  routine call into a refusal in a piped session, where a terminal would show the user the question.
  There is no `never` answer either, so a user cannot record a standing refusal.
- **Bounded retry in `Client` — built.** The client made exactly one attempt, so one
  transient `429` or `5xx` discarded a whole turn. `sendUntilDelivered` now makes three attempts,
  and waits 500 ms then 1 s. It retries `429`, `502`, `503`, `504` and a request that did not
  arrive, and nothing else: the model cannot fix a 401. The interrupt ends the retry, so `esc`
  does not wait for the budget. The budget of the transport is not the budget of `ReplyValidator`.
- **`finish_reason` is decoded and discarded.** A completion truncated at the token limit
  (`finish_reason: "length"`) is currently indistinguishable from a complete one. Plain text is
  silently cut off; a truncated tool call usually fails argument parsing and recovers by accident
  rather than by design. Capturing it would make truncation diagnosable.
- **A hard link defeats every path check, for a read.** `toRealPath` resolves a symbolic link and
  not a hard one, so a hard link inside the project to a file outside it is judged inside, and
  `read_file` and `edit_file` return the outside content. The write side is safe, and this was
  verified: `writeAtomic` moves a file onto the path and breaks the hard link, and `delete_file`
  removes one name while the other survives. A path check cannot close this. The answer is a
  check on the file after it is opened.
- **Nothing proves the tools and the policy share a root.** `Main.build` builds both from one
  `Workspace`, so no caller can pass a mismatch. If someone changed `build` to use two, no test
  would notice: both wiring tests use an absolute path outside the project, and
  `Workspace.resolve` ignores the root for an absolute path. A test that reads a relative path
  inside the project through `build` would close it.
- **The disk use of the full outputs has no total limit.** One `FullOutput` file stops at 20 MB,
  and konacode keeps 100 session folders, but no limit covers one session. Fifty long builds can
  keep 1 GB.
- **A file of the full output can say "whole" when an orphan still writes.** When the drain
  thread does not end in time, `keep()` closes the file, and later bytes reach no file. The line
  `<output may be incomplete>` follows the mark, so the reader is told.
- **In FreeHand mode the judge does not know the skills folder.** The context block tells the
  model to read a `SKILL.md` when its task matches. That read is a command, so the judge judges it,
  and in a pipe a question becomes `NO`. Step 6 can add the skills folder to the JSON of the judge,
  beside `outputsFolder`.
- **`/compact` in FreeHand mode can repeat the context block in the summary.** The summary prompt
  reads the block as the first user message, and the block stays in the opening too.
- **No test covers the wiring in `Main.main`.** The tests prove `build` in both modes, but not that
  `main` adds the meter, reads `prices.json` and looks for `bash` only in FreeHand mode.
- **The transcript does not check the order of the roles.** An edit can leave two user messages in
  a row, or no user message. The OpenAI APIs accept that. A server whose chat template needs the
  roles to alternate refuses it.
- **An edit that konacode reads before a request gives the model no line.** That happens when the
  user stops a turn after an edit, or edits the file between two turns. The trace gets the event.
  A refused edit there is written over, and the model is not told.
- **The transcript folder is not checked for a symbolic link,** and a temporary file stays when
  the JVM is killed between the write and the move. The sweep removes only session files.
- **An edit that the provider still refuses makes every later request fail.** konacode checks
  what it knows. A wider fix keeps the conversation from before a used edit, and restores it when
  the first request after the edit fails.

## 4. Streaming, and interrupting a turn

The user interface work left both of these out on purpose. Both change an interface outside the
`cli` package, so neither is a detail of the interface. Interrupting a turn is now built;
streaming is not.

### Streaming

`LlmClient.chat` returns a complete `AssistantMessage`. Streaming changes that contract: an
overload that takes a consumer, or a second method. Every provider then implements it.

Three things follow from that change.

The codec must read server-sent events, and not one JSON body. A tool call arrives in pieces, so
`ChatCompletionsCodec` must join the name and the arguments across several events before it can
build a `ToolCall`.

The markdown renderer needs a whole block. It cannot lay out a table or wrap a paragraph from half
of one. So `RichUi` must print raw text while it arrives and render the block when it closes, or
render nothing until the answer is complete. The second choice gives up most of the benefit.

The spinner then goes away. It exists because nothing appears while the model works.

### Interrupting a turn — **done**

Built. `esc` stops a turn. `ctrl-c` is untouched: it clears the line at the prompt, and it ends
konacode during a turn. See
[the design](docs/superpowers/specs/2026-08-23-interrupt-design.md).

Two notes for anyone reading the original entry, because the built design differs from what this
document proposed.

**The abort is a thread interrupt, not `sendAsync`.** `Client` already translated
`InterruptedException`, so `LlmClient` did not change and no future provider inherits a
cancellation contract. `Cancellation` arms the interrupt around the provider call and around a
tool that answers `stopsOnInterrupt()` with true, and around nothing else.

**The cancel path finishes the results it owes.** This entry offered two options. They are not
equal. Removing the assistant message also removes the model's only record of what it did, and the
first thing a user says after a stop is often "undo that". So a tool call that never ran is
answered with an `Err` saying the user stopped the turn before it ran, and the whole turn stays in
the history.

Two things the built feature leans on, which are worth knowing before changing either:

- **`esc` needs a native JLine terminal provider.** The spike ran on `JniUnixSysTerminal`, where
  `terminal.reader().read(timeout)` delivers a keystroke while `readLine` is not running, and
  `ISIG` can be turned back on. If JLine ever falls back to a provider without that,
  `EscapeWatcher` fails quietly by design — it must not corrupt the screen the agent is writing —
  and the user loses `esc` with no message. Nobody has asked for a fallback yet.
- **`EditFile`'s guarantee leans on `writeAtomic`.** The guarantee is that the edit is fully
  applied or the file is untouched. It holds because the stop check sits on one side of
  `writeAtomic` and never inside. `writeAtomic` itself has two pre-existing paths that predate the
  guarantee and are not covered by it: a non-atomic fallback move that fails part way, and a
  `deleteIfExists` on the temporary file that fails after a successful move. Both are unlikely on
  a real filesystem, where the move is a same-directory rename.

## 5. A native Anthropic provider

Roughly 200 lines, and not a base-URL swap — the Messages API differs structurally from Chat
Completions. `system` is a top-level parameter rather than a message; tool results are
user-role content blocks rather than a `tool` role; completion is signalled by
`stop_reason: "tool_use"`; and thinking blocks must be returned unchanged when continuing on
the same model, which needs the passthrough field from section 1.

The split of `llm.http` from `llm.openai` fixed the shape of that change. It is one package,
`llm.anthropic`, with one `Codec` for the Messages API and one `Credential` for `x-api-key`, and a
second factory that `Main` picks by one environment variable. `Client` does not change.

Two credential details worth handling when it is written:

- An unset `ANTHROPIC_API_KEY` does not mean there are no credentials. `ant auth login` stores
  an OAuth profile that the official SDKs resolve automatically. For hand-rolled HTTP that is
  `Authorization: Bearer <token>` plus an `anthropic-beta: oauth-2025-04-20` header, with the
  token from `ant auth print-credentials --access-token` — note `Authorization`, not
  `x-api-key`. Check for a profile before demanding a key.
- A Claude Pro/Max subscription does **not** grant API access, and cannot be used to
  authenticate konacode. Since 4 April 2026 Anthropic bans the OAuth token of a Free, Pro or Max
  account in every third-party tool, and konacode is one. This comes up often enough to be worth
  stating in the README. A ChatGPT subscription is different: see section 6.

Because the whole conversation is resent on every turn, prompt caching is worth more here than
in most applications. Design the codec so cache breakpoints have somewhere to go.

## 6. A Codex provider on a ChatGPT subscription

**Status:** built. See [the design](docs/superpowers/specs/2026-09-21-codex-design.md) and
[the research](docs/research/2026-09-21-codex-subscription-api.md). Five things stayed out. The reasoning
passthrough (sections 1 and 2) and a stable `prompt_cache_key` are now built. The refresh of the
token, the live model list and a retry on a rate limit inside a stream are still out. The
CLI treats a `response.failed` with the code `rate_limit_exceeded` or `slow_down` as transient;
konacode retries on HTTP `429` only, and a subscription meets a usage limit more often than a key
does.

**The first real run, 2026-09-21.** The backend accepted the plain shape, with `instructions` and
`tools` at the top level, `gpt-5.5`, and `originator: konacode`. One turn called `list_files` and
answered. Three facts from the reply, which echoes the request as the server read it:

- The server applies `strict: true` to every function tool, adds `additionalProperties: false`,
  and puts every property in `required`. The optional `path` of `list_files` became required, and
  the model wrote `{"path":"."}`. A tool with an optional property is a tool with a required one
  under Codex.
- The server assigns a new `prompt_cache_key` to each request, with `prompt_cache_retention:
  24h`, and reports `cached_tokens: 0`. On 2026-12-18 konacode sent one stable key in the body,
  and the server still assigned a new key to each request and reported `cached_tokens: 0`. The
  CLI sends the key in the header `session-id` too, so konacode now sends that header. A live run
  the same day then showed one key in every reply, and 3,203 of 5,772 then 5,769 of 7,736 prompt
  tokens cached. This item is closed.
- The server sets `reasoning.effort: medium` and `reasoning.context: current_turn` when the
  request names neither. `output_tokens_details.reasoning_tokens` was 0 on both replies.

The recorded reply is the fixture `responses-text.sse`, with the safety identifier redacted.

A Claude subscription cannot pay for konacode (section 5). A ChatGPT subscription can. OpenAI
ships a "Sign in with ChatGPT" flow, and its staff said in public that a subscriber may use the
subscription in the tool they prefer. Third-party tools made about 10% of Codex traffic in July
2026. Four caveats, all checked on 2026-09-19:

- The terms of use neither permit nor prohibit it. OpenAI tolerates personal use of your own
  subscription. Pooled accounts and shared credentials are not that.
- The endpoint has no SLA, and it can change with no notice.
- OpenAI recommends an API key for production work.
- Anthropic tolerated the same thing until it did not. The README must say that this route can
  close, and that `OPENAI_API_KEY` stays the supported one.

### What is known

- `codex login` writes `~/.codex/auth.json`. It holds an access token and a refresh token. A copy
  of the file on a headless machine authenticates with no browser, so the file is the whole
  credential.
- The endpoint is `https://chatgpt.com/backend-api/codex/responses`.
- The wire format is the **Responses API**, not Chat Completions. A base URL swap is not enough.
- Streaming may differ from the SSE contract of the public API.

### Verify before implementing

Each item below comes from memory of the Codex CLI, and it moves. Read the source of
`openai/codex` (`codex-rs/login` and `codex-rs/core`) before writing code.

- The headers beside `Authorization: Bearer <access token>`. The CLI sends the account id in a
  `chatgpt-account-id` header, and the id is a claim inside the JWT. There may be an `originator`
  header too.
- Whether the endpoint accepts `stream: false`. If it refuses, the codec must join SSE events,
  and section 4 stops being optional for this provider.
- The refresh: the token endpoint, the client id, and whether a refresh rotates the refresh token.
  A rotated token that konacode does not write back breaks the next `codex` run.
- The exact JSON of `auth.json`.
- Which models the endpoint serves. The default `KONACODE_MODEL` must exist there, or the first
  request fails and the user learns nothing about why.

### Design

**A second codec, not a second client.** `ResponsesCodec` sits beside `ChatCompletionsCodec`.
`Client` keeps the HTTP, the two retry loops and `ReplyValidator`, and takes the codec in
its constructor. The codec is the seam that was built for this, so the change stayed inside
the OpenAI package; the transport has since moved to `dev.konacode.llm.http`. Read the Responses API reference for the shapes; from memory they are:
`input` instead of `messages`, `instructions` for the system prompt, a `function_call` item with
a `call_id` for a tool call, a `function_call_output` item for a tool result, a flat tool
definition with `parameters`, and an `output` list in the reply.

**This is the second provider that section 1 waits for.** A reasoning model on the Responses API
returns `reasoning` items, and it works better when the next request carries them back. That is
the passthrough field. Add it here, against a payload that exercises it, and not before.

**The credential breaks one rule, so make it explicit.** "The environment configures the
provider", but this token comes from a file that another program writes and refreshes.
`KONACODE_AUTH=codex` selects the file. The default stays `OPENAI_API_KEY`. A set `OPENAI_API_KEY`
beside `KONACODE_AUTH=codex` is not an error: the word is the explicit choice, so konacode ignores
the key. A key in a shell profile must not force the user to unset it.

**Fail loudly on an expired token, first.** Read `auth.json` once at start. On a `401`, end the
turn with one line that says to run `codex login`. A refresh inside konacode is a second step,
and only after the rotation question above has an answer.

**The suite stays offline.** Record one real reply of each kind once, and keep them as fixtures
beside the Chat Completions ones. The codec is pure, so that is the whole test.

**Cost:** about 150 lines for the codec and its fixtures, about 40 for the credential, and the
passthrough field from section 1.
