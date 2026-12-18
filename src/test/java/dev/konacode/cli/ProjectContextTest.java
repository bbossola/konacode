package dev.konacode.cli;

import dev.konacode.skills.SkillRegistry;
import dev.konacode.tools.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectContextTest {

    private static final String OS = "Linux 6.8.0 (amd64)";
    private static final LocalDate DATE = LocalDate.of(2026, 12, 18);

    @TempDir
    Path tmp;

    private String block(Path directory) {
        Path home = tmp.resolve("home/.konacode");
        return ProjectContext.block(directory, home, new SkillRegistry(new Workspace(home.resolve("skills"))), OS, DATE);
    }

    @Test
    void aFolderWithNothingInItGivesTheEnvironmentOnly() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));

        assertEquals("<context>\n<environment>\ndirectory: " + directory + "\nos: " + OS + "\nshell: bash -c\ndate: 2026-12-18\n</environment>\n</context>", block(directory));
    }

    @Test
    void theProjectFilesGoFromTheGitRootDownAndEachFolderGivesItsFirstFile() throws IOException {
        Path repo = Files.createDirectories(tmp.resolve("repo/.git")).getParent();
        Path sub = Files.createDirectories(repo.resolve("sub"));
        Files.writeString(tmp.resolve("CLAUDE.md"), "above the root");
        Files.writeString(repo.resolve("CLAUDE.md"), "root rules");
        Files.writeString(sub.resolve("AGENTS.md"), "sub agents");
        Files.writeString(sub.resolve("CLAUDE.md"), "sub claude");

        String text = block(sub);

        assertTrue(text.contains("git root: " + repo + "\n"), text);
        String root = "<project_instructions path=\"" + repo.resolve("CLAUDE.md") + "\">\nroot rules\n</project_instructions>\n";
        String agents = "<project_instructions path=\"" + sub.resolve("AGENTS.md") + "\">\nsub agents\n</project_instructions>\n";
        assertTrue(text.contains(root + agents), text);
        assertFalse(text.contains("sub claude"), text);
        assertFalse(text.contains("above the root"), text);
    }

    @Test
    void theUserFileHasItsOwnTag() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path user = Files.createDirectories(tmp.resolve("home/.konacode")).resolve("AGENTS.md");
        Files.writeString(user, "be brief\n");

        assertTrue(block(directory).contains("<user_instructions path=\"" + user + "\">\nbe brief\n</user_instructions>\n"), block(directory));
    }

    @Test
    void aLongFileIsCutAndTheCutNamesThePath() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path file = Files.writeString(directory.resolve("CLAUDE.md"), "a".repeat(40_001));

        String text = block(directory);

        assertTrue(text.contains("a".repeat(40_000) + "\n<cut at 40000 characters. The whole file is " + file + ">\n"), text.substring(text.length() - 300));
        assertFalse(text.contains("a".repeat(40_001)));
    }

    @Test
    void theSkillsGiveOneLineEachWithThePathOfTheirFile() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path skill = Files.createDirectories(tmp.resolve("home/.konacode/skills/review"));
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: review\ndescription: Review a change for bugs\n---\nThe body.\n");

        String text = block(directory);

        String skills = "<skills>\nInstructions for one kind of task, one file each. Read a file when your task matches its description.\n";
        assertTrue(text.contains(skills + "- review: Review a change for bugs (" + skill.resolve("SKILL.md") + ")\n</skills>\n"), text);
    }

    @Test
    void aFolderOutsideGitGivesItsOwnFileAndNoGitRoot() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Files.writeString(directory.resolve("AGENTS.md"), "plain rules");

        String text = block(directory);

        assertFalse(text.contains("git root:"), text);
        assertTrue(text.contains("plain rules"), text);
    }

    @Test
    void aFileThatIsNotUtf8StaysWithAReplacementCharacter() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Files.write(directory.resolve("CLAUDE.md"), new byte[] {'c', 'a', 'f', (byte) 0xE9});

        assertTrue(block(directory).contains(">\ncaf\uFFFD\n</project_instructions>"), block(directory));
    }

    @Test
    void theCutNeverSplitsASurrogatePair() throws IOException {
        Path directory = Files.createDirectories(tmp.resolve("plain"));
        Path file = Files.writeString(directory.resolve("CLAUDE.md"), "a".repeat(39_999) + "\uD83D\uDE00b");

        String text = block(directory);

        assertTrue(text.contains("a".repeat(39_999) + "\n<cut at 40000 characters. The whole file is " + file + ">"), text.substring(text.length() - 300));
        assertFalse(text.contains("\uD83D"));
    }

    @Test
    void theWalkStopsAtAFolderThatAnotherUserOwns() throws IOException {
        Path repo = Files.createDirectories(tmp.resolve("shared/.git")).getParent();
        Path work = Files.createDirectories(repo.resolve("work"));
        Files.writeString(repo.resolve("AGENTS.md"), "planted");

        Function<Path, String> owners = path -> path.startsWith(work) ? "alice" : "mallory";

        assertEquals(Optional.empty(), ProjectContext.gitRoot(work, owners));
        assertEquals(Optional.of(repo), ProjectContext.gitRoot(work, path -> "alice"));
    }
}
