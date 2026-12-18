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
