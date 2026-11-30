package com.ministore.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.boot.env.YamlPropertySourceLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every `application.yml` in this repository can actually be loaded by Spring
 * Boot — TASK-104.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS: A DUPLICATE TOP-LEVEL KEY IS FATAL AND LOOKS FINE.
 * ---------------------------------------------------------------------------
 * TASK-104 added a `ministore.paypal` block to payment-service's test yml by
 * appending a SECOND top-level `ministore:` rather than extending the existing
 * one. Spring Boot's `OriginTrackedYamlLoader` rejects that outright:
 *
 *     found duplicate key ministore
 *
 * The context then failed to load, and because Spring's context cache records
 * the failure, **every other `@SpringBootTest` in the module failed too** with
 * "ApplicationContext failure threshold (1) exceeded" — 23 tests red from one
 * stray line, none of whose messages named the yaml.
 *
 * ---------------------------------------------------------------------------
 * AND A PARSE CHECK WOULD NOT HAVE CAUGHT IT.
 * ---------------------------------------------------------------------------
 * Duplicate keys are legal in most YAML tooling, which silently keeps the last
 * occurrence. Python's `yaml.safe_load` accepts the broken file without
 * complaint, and so would any editor's syntax highlighting. **The only thing
 * that reproduces Spring Boot's verdict is Spring Boot's own loader**, which is
 * why this test goes through `YamlPropertySourceLoader` rather than a YAML
 * library of its own choosing. `OriginTrackedYamlLoader`, which does the
 * actual rejecting, is package-private; `YamlPropertySourceLoader` is the
 * public entry point that delegates to it.
 *
 * ---------------------------------------------------------------------------
 * IT INCLUDES src/test, UNLIKE EnvExampleCoverageTest NEXT DOOR.
 * ---------------------------------------------------------------------------
 * That test deliberately looks at `src/main` only, because a test yml shadows
 * the main one and its placeholders are not a runtime requirement. Here the
 * opposite holds: the file that broke WAS a test yml, and a test yml that
 * cannot be loaded takes its whole module's suite down. Loadability is required
 * of every one of them.
 *
 * ---------------------------------------------------------------------------
 * THE DEFECT WAS INVISIBLE LOCALLY, WHICH IS THE OTHER HALF OF THE LESSON.
 * ---------------------------------------------------------------------------
 * On a machine with Docker stopped, Testcontainers fails in a static
 * initializer BEFORE Spring reads any configuration — so the local run showed
 * "Could not find a valid Docker environment" and nothing about the yaml. This
 * test needs no Docker and no Spring context, so it fails in under a second
 * wherever it runs.
 */
@DisplayName("every application.yml can be loaded by Spring Boot")
class YamlLoadableTest {

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    /** Every `application*.yml` under `services/`, test ymls included. */
    private static List<Path> configurations() throws IOException {
        Path services = repositoryRoot().resolve("services");

        try (Stream<Path> tree = Files.walk(services)) {
            return tree
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String name = path.getFileName().toString();
                    return name.startsWith("application") && name.endsWith(".yml");
                })
                // `target/` holds copies of the same files; loading them proves
                // nothing and makes a failure point at a build artifact.
                .filter(path -> !path.toString().replace('\\', '/').contains("/target/"))
                .sorted()
                .toList();
        }
    }

    @Test
    void everyConfigurationLoads() throws IOException {
        List<String> broken = new ArrayList<>();

        for (Path configuration : configurations()) {
            try {
                new YamlPropertySourceLoader().load(
                    configuration.toString(), new FileSystemResource(configuration));
            } catch (RuntimeException | IOException e) {
                Throwable cause = e;
                while (cause.getCause() != null) {
                    cause = cause.getCause();
                }
                broken.add("%s%n    %s".formatted(
                    repositoryRoot().relativize(configuration),
                    cause.getMessage().replace("\n", " ").trim()));
            }
        }

        assertThat(broken)
            .as("""
                These yaml files cannot be loaded by Spring Boot, so every \
                @SpringBootTest in their module will fail with an \
                ApplicationContext error that does not mention yaml. The \
                commonest cause is a DUPLICATE TOP-LEVEL KEY - two `ministore:` \
                blocks, say - which most YAML tooling accepts silently.""")
            .isEmpty();
    }

    /**
     * The walk found files, so the check above was not vacuously true.
     *
     * Without this, a wrong `repositoryRoot()` or a changed layout would make
     * `everyConfigurationLoads` pass over an empty list — the failure mode this
     * project has hit repeatedly, most recently with a scanner that counted a
     * mention as the thing it was looking for.
     */
    @Test
    void theWalkActuallyFindsConfigurations() throws IOException {
        List<Path> found = configurations();

        assertThat(found)
            .as("no application*.yml was found, so the load check proves nothing")
            .hasSizeGreaterThan(10);

        assertThat(found.stream().map(Path::toString).map(p -> p.replace('\\', '/')))
            .as("both src/main and src/test ymls must be in scope - the file that "
                + "caused TASK-104's failure was a TEST yml")
            .anyMatch(p -> p.contains("/src/main/"))
            .anyMatch(p -> p.contains("/src/test/"));
    }
}
