package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards TASK-182's scenario catalogue against the system it describes.
 *
 * <p>A specification written before the runs is only worth having if it stays true. The failure
 * mode is not that the document is wrong today - it is that an endpoint gets renamed, the
 * catalogue keeps naming the old one, and the first person to follow it concludes the SYSTEM is
 * broken. A document nobody can trust is worse than no document, because someone acts on it.
 *
 * <p>So: every {@code /api/v1/...} prefix the catalogue names must be routed at the gateway.
 * The gateway is the right oracle rather than the controllers, because it is the door the
 * scenarios actually knock on - a controller can exist and be unreachable, which has happened
 * three times here (v11.34).
 *
 * <p>Text, no Docker, no cluster.
 */
@DisplayName("the end-to-end catalogue describes a system that exists")
class E2EScenarioCatalogueTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path CATALOGUE = ROOT.resolve("docs/e2e-scenarios.md");
    private static final Path GATEWAY_YML =
        ROOT.resolve("services/api-gateway/src/main/resources/application.yml");

    /** The tasks this catalogue is the specification for. */
    private static final List<String> OWNED_TASKS = List.of(
        "TASK-183", "TASK-184", "TASK-185", "TASK-186", "TASK-187", "TASK-188");

    private static final Pattern API_PREFIX = Pattern.compile("/api/v1/[a-z0-9-]+");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("every API prefix it names is routed at the gateway")
    void everyNamedPrefixIsRouted() throws IOException {
        String gateway = read(GATEWAY_YML);
        Set<String> named = new LinkedHashSet<>();
        Matcher m = API_PREFIX.matcher(read(CATALOGUE));
        while (m.find()) {
            named.add(m.group());
        }

        assertThat(named)
            .as("the scan found prefixes - a regex matching none would pass this test for any "
                + "possible document, which is the vacuity v11.30 records")
            .hasSizeGreaterThanOrEqualTo(6);

        for (String prefix : named) {
            assertThat(gateway)
                .as("%s is named in docs/e2e-scenarios.md but no gateway route declares it. "
                    + "Either the catalogue names an endpoint that moved, or a route was lost - "
                    + "and a scenario following a dead path reads as the SYSTEM being broken",
                    prefix)
                .contains("Path=" + prefix);
        }
    }

    @Test
    @DisplayName("it covers every task it is the specification for")
    void itCoversTheTasksItServes() throws IOException {
        String catalogue = read(CATALOGUE);
        for (String task : OWNED_TASKS) {
            assertThat(catalogue)
                .as("%s has no scenario here, so executing it would mean inventing its success "
                    + "criteria after seeing the result - which is what writing this before the "
                    + "runs exists to prevent", task)
                .contains(task);
        }
    }

    @Test
    @DisplayName("it still says the specification was written before the runs")
    void itSaysTheSpecificationPredatesTheRuns() throws IOException {
        /*
         * RE-ANCHORED 2026-12-18. This asserted that the document contains "Nothing here has
         * been executed yet", on v11.78's standard: a catalogue of scenarios reads as a record
         * of passing scenarios unless it says otherwise.
         *
         * THAT SENTENCE EXPIRED THE MOMENT TASK-183 RAN, AND WENT ON BEING ASSERTED FOR FOUR
         * DAYS. E2E-01, -03, -04, -05 and -06 have all executed and E2E-02's capture path has,
         * so the document was asserting something false and this test was enforcing it -- the
         * exact failure mode v14.11 to v14.17 found in four other documents, with a guard
         * holding it in place.
         *
         * The PROPERTY worth guarding never was the word "nothing". It is that no expected
         * result here was written with its outcome already known, which is why a scenario
         * specified after the fact "cannot fail -- success gets redefined to whatever
         * happened" (v14.10). That property survives execution, so the assertion is now on the
         * clause that states it, together with the instruction not to edit the steps to match
         * a run.
         */
        String catalogue = read(CATALOGUE);

        assertThat(catalogue)
            .as("the document must keep saying its scenarios were specified before being run")
            .contains("deliberately written before the runs");

        assertThat(catalogue)
            .as("and must keep forbidding the edit that would quietly redefine success")
            .contains("must not be edited to match what a run did");
    }
}
