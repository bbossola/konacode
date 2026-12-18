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
        dollars += ((double) Math.max(0, used.prompt() - used.cached()) * p.input() + (double) used.cached() * p.cached() + (double) used.completion() * p.output()) / 1_000_000;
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
