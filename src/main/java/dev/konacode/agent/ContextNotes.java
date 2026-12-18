package dev.konacode.agent;

import java.util.ArrayList;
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

    /** The lines of {@code first}, then the lines of {@code second}. A part that fails adds nothing, and the other part stays. */
    static ContextNotes both(ContextNotes first, ContextNotes second) {
        return (turn, iteration) -> {
            List<String> lines = new ArrayList<>(safely(first, turn, iteration));
            lines.addAll(safely(second, turn, iteration));
            return lines;
        };
    }

    private static List<String> safely(ContextNotes notes, int turn, int iteration) {
        try {
            return notes.after(turn, iteration);
        } catch (RuntimeException e) {
            return List.of();
        }
    }
}
