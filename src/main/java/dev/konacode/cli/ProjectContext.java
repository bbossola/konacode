package dev.konacode.cli;

import dev.konacode.skills.Skill;
import dev.konacode.skills.SkillRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * The {@code <context>} block of the first message in FreeHand mode: the environment, the
 * instruction files and the skills. It writes no tag for a part that is absent.
 *
 * <p>An instruction file is text that an attacker can write. A file here does not reach the judge
 * directly, because the judge never reads the conversation. It can still steer the main model, so the
 * walk up to the git root stops at a folder that another user owns, as git does with
 * {@code safe.directory}.
 */
final class ProjectContext {

    static final int MAX_CHARS = 40_000;

    /** In each folder konacode reads the first of these that exists. */
    private static final List<String> NAMES = List.of("AGENTS.md", "CLAUDE.md");

    private ProjectContext() {
    }

    /**
     * @param directory the working directory
     * @param konacodeHome the folder {@code ~/.konacode}, which holds the user file {@code AGENTS.md}
     */
    static String block(Path directory, Path konacodeHome, SkillRegistry skills, String os, LocalDate date) {
        StringBuilder text = new StringBuilder("<context>\n<environment>\n");
        text.append("directory: ").append(directory).append('\n');
        text.append("os: ").append(os).append('\n');
        text.append("shell: bash -c\n");
        text.append("date: ").append(date).append('\n');
        Optional<Path> gitRoot = gitRoot(directory, ProjectContext::owner);
        gitRoot.ifPresent(root -> text.append("git root: ").append(root).append('\n'));
        text.append("</environment>\n");
        Path user = konacodeHome.resolve("AGENTS.md");
        read(user).ifPresent(body -> tag(text, "user_instructions", user, body));
        for (Path folder : folders(gitRoot.orElse(directory), directory)) {
            for (String name : NAMES) {
                Path file = folder.resolve(name);
                Optional<String> body = read(file);
                if (body.isPresent()) {
                    tag(text, "project_instructions", file, body.get());
                    break;
                }
            }
        }
        List<Skill> all = skills.all();
        if (!all.isEmpty()) {
            text.append("<skills>\nInstructions for one kind of task, one file each. Read a file when your task matches its description.\n");
            for (Skill skill : all) {
                text.append("- ").append(skill.name()).append(": ").append(skill.description()).append(" (").append(skill.folder().resolve("SKILL.md")).append(")\n");
            }
            text.append("</skills>\n");
        }
        return text.append("</context>").toString();
    }

    /** The nearest folder with a {@code .git}, among the folders that the owner of {@code directory} owns. */
    static Optional<Path> gitRoot(Path directory, Function<Path, String> owner) {
        String mine = owner.apply(directory);
        for (Path folder = directory; folder != null; folder = folder.getParent()) {
            String theirs = owner.apply(folder);
            if (mine == null || !mine.equals(theirs)) {
                return Optional.empty();
            }
            if (Files.exists(folder.resolve(".git"))) {
                return Optional.of(folder);
            }
        }
        return Optional.empty();
    }

    /** From {@code top} down to {@code directory}, both included. */
    private static List<Path> folders(Path top, Path directory) {
        List<Path> folders = new ArrayList<>();
        for (Path folder = directory; folder != null && folder.startsWith(top); folder = folder.getParent()) {
            folders.add(0, folder);
        }
        return folders;
    }

    /** The name of the owner, or null when konacode cannot read it. */
    private static String owner(Path path) {
        try {
            return Files.getOwner(path).getName();
        } catch (IOException | UnsupportedOperationException e) {
            return null;
        }
    }

    /**
     * A file that konacode cannot read gives no tag, because a missing file is the usual case. It
     * reads a bounded number of bytes, so a large file costs no memory, and it replaces a byte that
     * is not UTF-8, so a file in another encoding still gives its text.
     */
    private static Optional<String> read(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        String body;
        try (InputStream in = Files.newInputStream(file)) {
            body = new String(in.readNBytes(4 * MAX_CHARS), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (body.length() <= MAX_CHARS) {
            return Optional.of(body);
        }
        int end = Character.isHighSurrogate(body.charAt(MAX_CHARS - 1)) ? MAX_CHARS - 1 : MAX_CHARS;
        return Optional.of(body.substring(0, end) + "\n<cut at " + MAX_CHARS + " characters. The whole file is " + file + ">");
    }

    private static void tag(StringBuilder text, String name, Path path, String body) {
        text.append('<').append(name).append(" path=\"").append(path).append("\">\n").append(body);
        if (!body.endsWith("\n")) {
            text.append('\n');
        }
        text.append("</").append(name).append(">\n");
    }
}
