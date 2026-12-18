package dev.konacode.cli;

import dev.konacode.skills.Skill;
import dev.konacode.skills.SkillRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The {@code <context>} block of the first message in FreeHand mode: the environment, the
 * instruction files and the skills. It writes no tag for a part that is absent.
 *
 * <p>An instruction file is text that an attacker can write. The judge never reads the
 * conversation, so a file here cannot change a verdict.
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
        Optional<Path> gitRoot = gitRoot(directory);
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

    private static Optional<Path> gitRoot(Path directory) {
        for (Path folder = directory; folder != null; folder = folder.getParent()) {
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

    /** A file that konacode cannot read gives no tag, because a missing file is the usual case. */
    private static Optional<String> read(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            String body = Files.readString(file);
            if (body.length() > MAX_CHARS) {
                return Optional.of(body.substring(0, MAX_CHARS) + "\n<cut at " + MAX_CHARS + " characters. The whole file is " + file + ">");
            }
            return Optional.of(body);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static void tag(StringBuilder text, String name, Path path, String body) {
        text.append('<').append(name).append(" path=\"").append(path).append("\">\n").append(body);
        if (!body.endsWith("\n")) {
            text.append('\n');
        }
        text.append("</").append(name).append(">\n");
    }
}
