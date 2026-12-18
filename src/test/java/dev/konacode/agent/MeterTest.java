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
    void aCachedCountAboveThePromptCountCostsNoInputAtTheFullPrice() {
        Meter meter = new Meter(PRICES, clock);

        meter.emit(kona(request("m")));
        meter.emit(kona(new TokensUsed(1000, 0, 1000, 2000)));

        assertEquals(List.of("<meter: request 1 of turn 1 | context 1,000 tokens | in 1,000 (cached 2,000) out 0 | $0.02 | 0.0 min in this turn>"), meter.after(1, 1));
    }

    @Test
    void ignoresAnEventWithNoAgent() {
        Meter meter = new Meter(Prices.NONE, clock);

        meter.emit(new TokensUsed(1000, 100, 1100, 0));

        assertEquals(List.of("<meter: request 1 of turn 1 | context 0 tokens | in 0 (cached 0) out 0 | 0.0 min in this turn>"), meter.after(1, 1));
    }
}
