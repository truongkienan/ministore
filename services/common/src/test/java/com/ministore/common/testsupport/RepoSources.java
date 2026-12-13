package com.ministore.common.testsupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Walks this repository's service sources for the invariant guards, WITHOUT ever entering a
 * {@code target/} directory.
 *
 * <p><b>This exists because ten guards had the same latent defect and CI finally tripped one.</b>
 * Each of them did {@code Files.walk(services)} and then filtered {@code !contains("/target/")} —
 * which removes target files from the RESULT but does nothing about the TRAVERSAL. {@code
 * Files.walk} still descends into every {@code target/}, and surefire is writing report XML into
 * one of them while the test runs, so an entry can vanish between being listed and being visited.
 * The walk then throws {@code UncheckedIOException: NoSuchFileException:
 * ../common/target/surefire-reports/TEST-...xml}, which has nothing to do with what the guard was
 * checking.
 *
 * <p>It had never fired before, because it needs the race to land. That is the signature of a
 * defect that waits for the least convenient moment: the guard was correct about the system and
 * wrong about how it looked.
 *
 * <p>A second, quieter problem it also fixes: {@code target/classes} holds COPIES of
 * {@code src/main/resources}, so any guard matching on a resource path was matching each file
 * twice — {@code DatabaseDocTest} was counting every migration from both places.
 *
 * <p>So this descends from each service's own {@code src/main} (or {@code src/test}), which
 * contains no build output at all. Nothing to filter, nothing to race.
 */
public final class RepoSources {

    /** Surefire's working directory is {@code services/common}, so the repo root is two up. */
    private static final Path ROOT = Path.of("..", "..").normalize();

    /**
     * {@code ".."}, NOT {@code ROOT.resolve("services")} — the same directory by a different
     * path string, and the difference is load-bearing. Several guards derive a service name with
     * {@code SERVICES.relativize(file).getName(0)}, so a returned path rooted two levels up
     * relativizes to {@code ".."} and every file is attributed to one imaginary service. Seven
     * tests failed that way on the first conversion.
     */
    private static final Path SERVICES = Path.of("..").normalize();

    /** Char code, not an escape: a literal in this file has collapsed before (v14.13). */
    private static final char NEWLINE = (char) 10;

    /** Char code for the same reason NEWLINE is: a `\\` written through a generator
     * collapsed to one here and the file would not compile. */
    private static final char BACKSLASH = (char) 92;

    private RepoSources() {
    }

    public static Path root() {
        return ROOT;
    }

    public static Path services() {
        return SERVICES;
    }

    /** Every regular file under each service's {@code src/<which>}, build output excluded. */
    public static List<Path> under(String which) throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> modules = Files.list(SERVICES)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path subtree = module.resolve("src").resolve(which);
                if (!Files.isDirectory(subtree)) {
                    continue;
                }
                try (Stream<Path> tree = Files.walk(subtree)) {
                    tree.filter(Files::isRegularFile).sorted().forEach(found::add);
                }
            }
        }
        return found;
    }

    /** Every {@code .java} file under each service's {@code src/main}. */
    public static List<Path> mainJava() throws IOException {
        return under("main").stream()
            .filter(p -> p.getFileName().toString().endsWith(".java"))
            .toList();
    }

    /** Every file under each service's {@code src/main} whose name ends with the suffix. */
    public static List<Path> mainFilesNamed(String suffix) throws IOException {
        return under("main").stream()
            .filter(p -> p.getFileName().toString().endsWith(suffix))
            .toList();
    }

    /**
     * Java source with its comments removed and everything else intact.
     *
     * ONE IMPLEMENTATION, replacing six - TASK-217. Four guards carried a regex
     * pair named {@code withoutComments} and two carried a character scanner
     * named {@code code}; both had the same defect, and it is NOT theoretical.
     *
     * <p><b>A {@code //} inside a STRING LITERAL is not a comment, and both old
     * versions treated it as one.</b> Measured across every service's
     * {@code src/main}: three lines in two files, the sharpest being
     * api-gateway's {@code SecurityConfig}, where
     * {@code "http://localhost:4200",} was reduced to {@code "http:} and the
     * rest of the line discarded. That never produced a wrong verdict because
     * no assertion happened to target those lines - which is the signature of a
     * defect waiting for the least convenient moment, exactly as the
     * {@code Files.walk} race was (v14.15).
     *
     * <p>So this tracks literal state rather than pattern-matching. Comments
     * become a single SPACE, never nothing, so that removing one cannot glue
     * two tokens into a third. String, character and text-block contents are
     * kept, because a literal is code: a guard asking whether a service
     * mentions a header name must see it whether it is spelled in an
     * identifier or in a string.
     *
     * <p>Text blocks are handled because this project is full of them - every
     * native query and most multi-line assertions - and inside one, {@code //}
     * and {@code /*} are ordinary characters.
     */
    /**
     * The file as text, with carriage returns dropped.
     *
     * CR by CHAR CODE, not by an escape: this machine writes CRLF and a CI
     * checkout is LF (v13.0), so a guard has to tolerate both - and a literal
     * escape written into this file through a generator is exactly what
     * collapsed twice while this class was being written.
     */
    public static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8)
            .replace(String.valueOf((char) 13), "");
    }

    public static String code(Path file) throws IOException {
        return stripComments(read(file));
    }

    /** The comment-stripping rule itself, exposed for the test that probes it. */
    public static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);

            if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                int stop = end < 0 ? n : end + 3;
                out.append(source, i, stop);
                i = stop;
            } else if (c == '"') {
                int stop = endOfQuoted(source, i, '"');
                out.append(source, i, stop);
                i = stop;
            } else if (c == '\'') {
                int stop = endOfQuoted(source, i, '\'');
                out.append(source, i, stop);
                i = stop;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
            } else if (source.startsWith("//", i)) {
                int end = source.indexOf(NEWLINE, i);
                i = end < 0 ? n : end;
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * The index just past a quoted literal starting at {@code open}.
     *
     * A backslash escapes the NEXT character whatever it is, which is what makes
     * {@code "\\"} a one-character string holding a backslash rather than an
     * unterminated literal - the case a naive "find the next quote" misses, and
     * one this repository contains (every regex written as a Java literal).
     */
    private static int endOfQuoted(String source, int open, char quote) {
        int i = open + 1;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == BACKSLASH) {
                i += 2;
                continue;
            }
            if (c == quote || c == NEWLINE) {
                return i + 1;
            }
            i++;
        }
        return source.length();
    }
}
