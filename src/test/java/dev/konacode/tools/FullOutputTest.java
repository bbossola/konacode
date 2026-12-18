package dev.konacode.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FullOutputTest {

    @TempDir
    Path folder;

    private static void write(FullOutput output, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        output.write(bytes, bytes.length);
    }

    @Test
    void keepsEveryByteAndTheNoteNamesTheFile() throws IOException {
        Path file = folder.resolve("session/1.log");
        FullOutput output = new FullOutput(file, 100);

        write(output, "hello ");
        write(output, "world");

        assertEquals(". The whole output is in " + file, output.keep());
        assertEquals("hello world", Files.readString(file));
    }

    @Test
    void stopsAtTheLimitAndTheNoteSaysSo() throws IOException {
        Path file = folder.resolve("1.log");
        FullOutput output = new FullOutput(file, 4);

        write(output, "hel");
        write(output, "lo");
        write(output, "!");

        assertEquals(". The first 4 bytes of the output are in " + file, output.keep());
        assertEquals("hell", Files.readString(file));
    }

    @Test
    void discardRemovesTheFile() {
        Path file = folder.resolve("1.log");
        FullOutput output = new FullOutput(file, 100);
        write(output, "hello");

        output.discard();

        assertFalse(Files.exists(file));
    }

    @Test
    void aFileThatCannotBeOpenedGivesNoNote() throws IOException {
        Path notAFolder = Files.writeString(folder.resolve("plain"), "x");
        FullOutput output = new FullOutput(notAFolder.resolve("1.log"), 100);

        write(output, "hello");

        assertEquals("", output.keep());
    }

    @Test
    void theSessionFolderIsNewAndTheOldestFoldersGo() throws IOException {
        for (String name : List.of("2026-01-01T00-00-00-000", "2026-01-02T00-00-00-000", "2026-01-03T00-00-00-000", "2026-01-04T00-00-00-000")) {
            Files.writeString(Files.createDirectories(folder.resolve(name)).resolve("1.log"), "x");
        }

        Path session = FullOutput.sessionFolder(folder, 3, Instant.parse("2026-12-18T10:00:00Z"));

        try (Stream<Path> left = Files.list(folder)) {
            assertEquals(List.of("2026-01-03T00-00-00-000", "2026-01-04T00-00-00-000"), left.map(path -> path.getFileName().toString()).sorted().toList());
        }
        assertEquals(folder, session.getParent());
        assertFalse(Files.exists(session));
    }
}
