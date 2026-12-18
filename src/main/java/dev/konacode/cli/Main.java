package dev.konacode.cli;

import dev.konacode.agent.Agent;
import dev.konacode.agent.AgentJudge;
import dev.konacode.agent.Approvals;
import dev.konacode.agent.Cancellation;
import dev.konacode.agent.Compaction;
import dev.konacode.agent.ContextNotes;
import dev.konacode.agent.Conversation;
import dev.konacode.agent.Meter;
import dev.konacode.agent.PlanTool;
import dev.konacode.agent.Prices;
import dev.konacode.agent.Transcript;
import dev.konacode.agent.TurnBudget;
import dev.konacode.llm.LlmClient;
import dev.konacode.llm.Message;
import dev.konacode.llm.Message.AssistantMessage;
import dev.konacode.llm.Message.SystemMessage;
import dev.konacode.llm.Message.UserMessage;
import dev.konacode.llm.http.Client;
import dev.konacode.llm.openai.OpenAi;
import dev.konacode.policy.EffectPolicy;
import dev.konacode.policy.Judge;
import dev.konacode.policy.JudgePolicy;
import dev.konacode.policy.SelectedPolicy;
import dev.konacode.skills.SkillRegistry;
import dev.konacode.tools.DeleteFile;
import dev.konacode.tools.EditFile;
import dev.konacode.tools.FullOutput;
import dev.konacode.tools.ListFiles;
import dev.konacode.tools.ReadFile;
import dev.konacode.tools.RunCommand;
import dev.konacode.tools.ToolRegistry;
import dev.konacode.tools.Workspace;
import dev.konacode.trace.JsonlTrace;
import dev.konacode.trace.Level;
import dev.konacode.trace.NamedTrace;
import dev.konacode.trace.Trace;

import java.io.File;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class Main {

    static final int DEFAULT_MAX_ITERATIONS = 8;
    static final int DEFAULT_MAX_ITERATIONS_WHEN_PLANNING = 24;
    static final int DEFAULT_MAX_TRACE_FILES = 100;
    static final int DEFAULT_MAX_OUTPUT_FOLDERS = 100;
    static final int DEFAULT_MAX_TRANSCRIPTS = 100;
    static final Duration DEFAULT_COMMAND_TIMEOUT = Duration.ofSeconds(600);

    /** The same as FreeHand {@code max_turns}. A pipe has no {@code esc}, so a model that does not stop must end at a limit. */
    static final int DEFAULT_MAX_ITERATIONS_FREEHAND = 1000;

    /** What konacode decides for the model. FreeHand mode leaves the decisions to the model. */
    enum Mode { DEFAULT, FREEHAND }

    private Main() {
    }

    public static void main(String[] args) {
        Cancellation cancellation = new Cancellation();
        OpenAi.Provider provider;
        Mode mode;
        TurnBudget budget;
        Prices prices;
        Level traceLevel;
        int maxTraceFiles;
        Duration commandTimeout;
        Ui ui;
        try {
            provider = OpenAi.fromEnvironment(System.getenv(), Path.of(System.getProperty("user.home")), UUID.randomUUID().toString());
            mode = mode();
            budget = budget(mode);
            if (mode == Mode.FREEHAND) {
                requireBash(System.getenv("PATH"));
            }
            prices = mode == Mode.FREEHAND ? Prices.read(konacodeHome().resolve("prices.json")) : Prices.NONE;
            traceLevel = Level.configured();
            maxTraceFiles = maxTraceFiles();
            commandTimeout = commandTimeout();
            ui = selectUi(cancellation);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }

        Trace file = JsonlTrace.open(traceLevel,
                konacodeHome().resolve("traces"),
                maxTraceFiles, System.err);
        Trace trace = Trace.fanOut(ui, file);
        ContextNotes notes = ContextNotes.NONE;
        if (mode == Mode.FREEHAND) {
            // The meter is a sink, so it reads every event before a level cuts it.
            Meter meter = new Meter(prices, InstantSource.system());
            trace = Trace.fanOut(ui, file, meter);
            notes = meter;
        }
        // JsonlTrace.open falls back to Trace.NONE when it cannot open the file, so the
        // configured level is not always the level the file got.
        Level fileLevel = file == Trace.NONE ? Level.OFF : traceLevel;

        Workspace workspace = workspace();
        SkillRegistry skills = new SkillRegistry(new Workspace(skillsRoot()));

        Path outputs = FullOutput.sessionFolder(konacodeHome().resolve("outputs"), DEFAULT_MAX_OUTPUT_FOLDERS, Instant.now());

        Optional<Path> transcript = mode == Mode.FREEHAND
                ? Optional.of(Transcript.file(konacodeHome().resolve("transcripts"), DEFAULT_MAX_TRANSCRIPTS, Instant.now()))
                : Optional.empty();

        try (ui; file) {
            // Inside the try, so a failure to read the folders closes the interface and the trace file.
            String context = mode == Mode.FREEHAND ? ProjectContext.block(workspace.root(), konacodeHome(), skills, os(), LocalDate.now()) : "";
            HttpClient http = HttpClient.newBuilder().connectTimeout(provider.config().timeout()).build();
            Clients clients = clients(provider, http, trace);
            build(clients.loop(), clients.judge(), skills, ui, fileLevel, cancellation,
                    budget, trace, workspace, commandTimeout, outputs, mode, context, notes, transcript).run();
        } catch (Exception e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    static Repl build(LlmClient client, LlmClient judgeClient, SkillRegistry skills, Ui ui,
                       Level fileLevel, Cancellation cancellation, TurnBudget budget, Trace trace,
                       Workspace workspace, Duration commandTimeout, Path outputs) {
        return build(client, judgeClient, skills, ui, fileLevel, cancellation, budget, trace, workspace, commandTimeout, outputs, Mode.DEFAULT, "", ContextNotes.NONE,
                Optional.empty());
    }

    /**
     * Builds the loop and the commands around one {@link SelectedPolicy} and one
     * {@link ToolRegistry}, both rooted at the same {@code workspace}. A registry built anywhere
     * else could resolve a call the policy allowed to a different place. A test gives this its own
     * collaborators to prove the loop and the command share the policy.
     *
     * <p>FreeHand mode gives the model one bash tool, a prompt with no advice, an opening that holds
     * {@code context}, and the {@code notes} after each request. The default mode ignores
     * {@code context}.
     */
    static Repl build(LlmClient client, LlmClient judgeClient, SkillRegistry skills, Ui ui,
                       Level fileLevel, Cancellation cancellation, TurnBudget budget, Trace trace,
                       Workspace workspace, Duration commandTimeout, Path outputs, Mode mode, String context, ContextNotes notes,
                       Optional<Path> transcript) {
        boolean freehand = mode == Mode.FREEHAND;
        if (freehand && transcript.isEmpty()) {
            throw new IllegalArgumentException("FreeHand mode needs a transcript file.");
        }
        ToolRegistry registry = freehand
                ? ToolRegistry.of(new RunCommand(workspace, cancellation, commandTimeout, RunCommand.BASH, RunCommand.DESCRIPTION_WITHOUT_FILE_TOOLS, outputs))
                : ToolRegistry.of(
                        new ListFiles(workspace, cancellation),
                        new ReadFile(workspace, cancellation),
                        new EditFile(workspace, cancellation),
                        new DeleteFile(workspace),
                        new RunCommand(workspace, cancellation, commandTimeout, RunCommand.SH, RunCommand.DESCRIPTION, outputs),
                        new PlanTool(budget));
        SystemMessage system = new SystemMessage(freehand ? freehandPrompt(workspace.root(), transcript.get()) : systemPrompt(workspace.root()));
        List<Message> opening = freehand ? List.of(system, new UserMessage(context), new AssistantMessage(Compaction.ACKNOWLEDGEMENT, List.of())) : List.of(system);
        Conversation conversation = new Conversation(opening.toArray(Message[]::new));
        Trace kona = new NamedTrace("kona", trace);
        Transcript file = freehand ? new Transcript(transcript.get(), conversation, kona) : null;
        Judge judge = new AgentJudge(judgeClient, workspace.root(), outputs, transcript, trace, cancellation);
        JudgePolicy judgePolicy = new JudgePolicy(new EffectPolicy(), judge, kona);
        SelectedPolicy policies = new SelectedPolicy(judgePolicy);

        Agent agent = new Agent(client, registry, policies, new Approvals(ui), conversation, kona, cancellation, budget,
                freehand ? ContextNotes.both(file, notes) : notes, freehand ? Optional.of(file) : Optional.empty());
        Commands commands = new Commands(conversation, opening, registry, skills, ui, fileLevel,
                policies, judgePolicy, new Compaction(client, opening, conversation, cancellation));

        return new Repl(agent, ui, cancellation, commands);
    }

    /**
     * The standing instruction. It stays short, because every turn pays for it. Each line after the
     * first answers a question the model would otherwise answer with a failed tool call.
     */
    static String systemPrompt(Path directory) {
        return """
                You are konacode, a concise CLI assistant.
                The working directory is %s.
                Use the plan tool before work that has several steps.
                Read a file before you edit the file, because edit_file needs the exact text of old_str.
                An <error> reports a failed tool call. Read the reason and try a different approach.
                """.formatted(directory);
    }

    /**
     * The standing instruction of FreeHand mode. It describes the runtime and gives no advice, so
     * every decision about the work stays with the model. {@code MainTest} pins it.
     */
    static String freehandPrompt(Path directory, Path transcript) {
        return """
                You are konacode, a coding agent. You run inside a small loop. The loop sends this conversation to \
                you, runs the tool that you call, and adds the result. How you do the task, and how you use your \
                context, is your decision.

                The working directory is %s. The tool is run_command.

                Your context is in the file %s. It holds every message after this one, as JSON. konacode writes it \
                before each request. You can edit it to remove, shorten or reorder any message. konacode checks an \
                edit at the end of the request in which you made it. It then uses your version, followed by the \
                messages that came after its last write, or it keeps its own version. A line that starts with \
                <transcript: in the last tool result says which. Keep each tool result after the call that made it. \
                You can remove a reasoning item, and you cannot change or copy one. A good context holds \
                only what the task needs.

                At the end of the last tool result of each request, konacode adds one line that starts with <meter:. \
                It gives the context size and the tokens of this session, the cost when konacode knows the price \
                of the model, and the time of this turn.

                When the task is done, reply without a tool call. That reply ends the turn, so say what you made \
                and where.
                """.formatted(directory, transcript);
    }

    /**
     * Eight is enough for read-read-edit and too few for anything that plans.
     *
     * <p>A malformed value is an error rather than a silent fall back to the default: this is set
     * once in a shell script or a unit file, and a typo that quietly does nothing would go
     * unnoticed indefinitely.
     */
    static int maxIterations() {
        String configured = System.getProperty("konacode.maxIterations");
        if (configured == null) {
            return DEFAULT_MAX_ITERATIONS;
        }
        try {
            return Integer.parseInt(configured.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("konacode.maxIterations must be a whole number, but was: " + configured);
        }
    }

    /**
     * The maximum for a turn in which the model records a plan. Work of several steps needs more
     * iterations than a read and one edit. A turn that records no plan keeps the smaller maximum.
     *
     * <p>The default follows a raised {@code konacode.maxIterations}, because a default must never
     * refuse a value the user did set.
     */
    static int maxIterationsWhenPlanning() {
        String configured = System.getProperty("konacode.maxIterations.whenPlanning");
        if (configured == null) {
            return Math.max(DEFAULT_MAX_ITERATIONS_WHEN_PLANNING, maxIterations());
        }
        try {
            return Integer.parseInt(configured.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("konacode.maxIterations.whenPlanning must be a whole number, but was: " + configured);
        }
    }

    /**
     * The two maximums of one turn.
     *
     * <p>{@link TurnBudget} makes the same check, because it owns both numbers. This one names both
     * properties, so the user reads the name of the value they typed.
     */
    static TurnBudget budget() {
        int ordinary = maxIterations();
        int whenPlanning = maxIterationsWhenPlanning();
        if (whenPlanning < ordinary) {
            throw new IllegalArgumentException("konacode.maxIterations.whenPlanning (" + whenPlanning
                    + ") must be at least konacode.maxIterations (" + ordinary + ").");
        }
        return new TurnBudget(ordinary, whenPlanning);
    }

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

    /** How many trace files konacode keeps. A wrong value is an error, as every property is. */
    static int maxTraceFiles() {
        String configured = System.getProperty("konacode.trace.maxFiles");
        if (configured == null) {
            return DEFAULT_MAX_TRACE_FILES;
        }
        int value;
        try {
            value = Integer.parseInt(configured.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("konacode.trace.maxFiles must be a whole number, but was: " + configured);
        }
        if (value < 1) {
            throw new IllegalArgumentException("konacode.trace.maxFiles must be 1 or more, but was: " + configured);
        }
        return value;
    }

    /**
     * How long konacode waits for one command.
     *
     * <p>The user owns this value, and the model does not: a model that could raise it would
     * escape the limit.
     */
    static Duration commandTimeout() {
        String configured = System.getProperty("konacode.command.timeoutSeconds");
        if (configured == null) {
            return DEFAULT_COMMAND_TIMEOUT;
        }
        long seconds;
        try {
            seconds = Long.parseLong(configured.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("konacode.command.timeoutSeconds must be a whole number of seconds, but was: " + configured);
        }
        if (seconds < 1) {
            throw new IllegalArgumentException("konacode.command.timeoutSeconds must be at least 1, but was: " + configured);
        }
        return Duration.ofSeconds(seconds);
    }

    /** The loop's client and the judge's client. Each names its own events, so the two stay apart. */
    record Clients(LlmClient loop, LlmClient judge) {
    }

    /**
     * Builds the two clients on one {@link HttpClient} and the codec the provider chose. Both are
     * stateless for a request, and one connection pool serves both agents.
     *
     * <p>Each client gets its own name, because a judgement makes its own request and reports its
     * own token counts. Without the name a user cannot tell the cost of a judgement from the cost
     * of the turn.
     */
    static Clients clients(OpenAi.Provider provider, HttpClient http, Trace trace) {
        return new Clients(new Client(provider.config(), http, provider.codec(), new NamedTrace("kona", trace)),
                new Client(provider.config().forJudge(), http, provider.codec(), new NamedTrace("judge", trace)));
    }

    static Path skillsRoot() {
        return konacodeHome().resolve("skills");
    }

    static Path konacodeHome() {
        return Path.of(System.getProperty("user.home"), ".konacode");
    }

    private static String os() {
        return System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")";
    }

    /** The launch directory, and the skills folder, which a tool may read and never write. */
    static Workspace workspace() {
        return new Workspace(Path.of(System.getProperty("user.dir")), List.of(skillsRoot()));
    }

    static Ui selectUi(Cancellation cancellation) throws IOException {
        String choice = System.getProperty("konacode.ui", "auto");
        return switch (choice) {
            case "plain" -> PlainUi.open();
            case "rich" -> RichUi.open(cancellation);
            case "auto" -> System.console() == null
                    ? PlainUi.open()
                    : openRichOrFallBack(cancellation);
            default -> throw new IllegalArgumentException(
                    "konacode.ui must be auto, plain or rich, but was: " + choice);
        };
    }

    private static Ui openRichOrFallBack(Cancellation cancellation) {
        try {
            return RichUi.open(cancellation);
        } catch (IOException e) {
            return PlainUi.open();
        }
    }
}
