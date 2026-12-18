package dev.konacode.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ContextNotesTest {

    @Test
    void bothGivesTheFirstLinesThenTheSecond() {
        ContextNotes first = (turn, iteration) -> List.of("<transcript: a>");
        ContextNotes second = (turn, iteration) -> List.of("<meter: " + turn + "." + iteration + ">");

        assertEquals(List.of("<transcript: a>", "<meter: 2.3>"), ContextNotes.both(first, second).after(2, 3));
    }

    @Test
    void aPartThatFailsAddsNothingAndTheOtherPartStays() {
        ContextNotes broken = (turn, iteration) -> {
            throw new IllegalStateException("broken");
        };
        ContextNotes meter = (turn, iteration) -> List.of("<meter>");

        assertEquals(List.of("<meter>"), ContextNotes.both(broken, meter).after(1, 1));
    }
}
