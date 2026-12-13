package com.ministore.common.testsupport;

import java.io.IOException;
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
}
