package dev.konacode.tools;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The whole output of one command, in a file, so the model can search the middle that
 * {@link CappedOutput} removes.
 *
 * <p>It writes {@link #MAX_BYTES} at most, so one command that does not stop cannot fill the disk.
 * A failure to write is never a failure of the command: the command then has no file, and the mark
 * names none.
 */
public final class FullOutput {

    static final long MAX_BYTES = 20_000_000;

    /** UTC, so the order of the names is the order of the sessions at every change of the clock. */
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss-SSS").withZone(ZoneOffset.UTC);

    private static final Pattern SESSION = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}-\\d{3}");

    private final Path file;
    private final long maxBytes;
    private OutputStream out;
    private long written;
    private boolean complete = true;

    FullOutput(Path file, long maxBytes) {
        this.file = file;
        this.maxBytes = maxBytes;
        try {
            Files.createDirectories(file.getParent());
            // CREATE_NEW never follows a symbolic link, and never empties a file that another konacode wrote.
            out = new BufferedOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
        } catch (IOException e) {
            out = null;
        }
    }

    /** Adds the first {@code length} bytes of {@code buffer}, up to the limit. */
    void write(byte[] buffer, int length) {
        if (out == null) {
            return;
        }
        int room = (int) Math.min(length, maxBytes - written);
        if (room < length) {
            complete = false;
        }
        if (room <= 0) {
            return;
        }
        try {
            out.write(buffer, 0, room);
            written += room;
        } catch (IOException e) {
            abandon();
        }
    }

    /** Closes the file, and gives the words for the removal mark. With no file the words are empty. */
    String keep() {
        if (!close()) {
            return "";
        }
        String search = ". Search the output with a command such as grep or sed -n. ";
        return search + (complete ? "The whole output is in " : "Its first " + maxBytes + " bytes are in ") + file;
    }

    /** The cap removed nothing, so the model needs no file. */
    void discard() {
        close();
        deleteQuietly(file);
    }

    private boolean close() {
        if (out == null) {
            return false;
        }
        try {
            out.close();
            out = null;
            return true;
        } catch (IOException e) {
            abandon();
            return false;
        }
    }

    private void abandon() {
        try {
            out.close();
        } catch (IOException ignored) {
            // The file goes next, so a failed close changes nothing.
        }
        out = null;
        deleteQuietly(file);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A file that stays costs disk space only, and the next sweep removes its folder.
        }
    }

    /**
     * The folder for the full outputs of this session. It removes the oldest folders first, so
     * {@code root} keeps {@code keep} folders with this one. It removes only a folder with the name of
     * a session. It does not make the folder: the first command makes it. A failure here is no failure
     * of konacode, because another konacode can sweep the same folders at the same time.
     */
    public static Path sessionFolder(Path root, int keep, Instant now) {
        List<Path> old;
        try (Stream<Path> folders = Files.list(root)) {
            old = folders.filter(Files::isDirectory).filter(path -> SESSION.matcher(path.getFileName().toString()).matches()).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            old = List.of();
        }
        for (int index = 0; index < old.size() - (keep - 1); index++) {
            try {
                deleteTree(old.get(index));
            } catch (IOException | UncheckedIOException ignored) {
                // The next session tries this folder again.
            }
        }
        return root.resolve(NAME.format(now));
    }

    private static void deleteTree(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
