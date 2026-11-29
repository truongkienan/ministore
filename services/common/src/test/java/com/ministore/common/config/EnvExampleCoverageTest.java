package com.ministore.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every environment variable a service REQUIRES is documented in
 * `infra/.env.example` — TASK-209-equivalent housekeeping, added 2026-11-29.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS. A SERVICE WAS UNSTARTABLE FROM A FRESH CLONE FOR WEEKS.
 * ---------------------------------------------------------------------------
 * `infra/.env.example` is the file a new clone copies to `infra/.env`, and
 * `infra/.env` is git-ignored — so the example is the ONLY documentation of
 * what the system needs to run. payment-service has read `${PAYMENT_DB_URL}`
 * and `${PAYMENT_DB_USER}` since TASK-101, with NO DEFAULT for either, and
 * neither was ever added to the example. Only `PAYMENT_DB_PASSWORD` was there,
 * because the password group was written in Phase 3 before the service existed.
 *
 * So anyone following the setup instructions got a service that failed at
 * startup with nothing pointing at the cause. v11.42 recorded the gap and did
 * not close it; closing it by hand would leave the next service free to repeat
 * it, which is why this test exists rather than just the fix.
 *
 * ---------------------------------------------------------------------------
 * REQUIRED MEANS "NO DEFAULT", AND THAT DISTINCTION IS THE WHOLE TEST.
 * ---------------------------------------------------------------------------
 * `${PAYMENT_PORT:8099}` carries a default, so a missing value is harmless —
 * the service starts on 8099. `${PAYMENT_DB_URL}` does not, so a missing value
 * is fatal. Only the second kind must be documented, and demanding the first
 * kind too would turn this into a nag that people silence.
 *
 * The services deliberately leave datasource URLs undefaulted: a service that
 * cannot reach its database should fail to start rather than come up pointing
 * somewhere unintended. That decision is what makes this file load-bearing.
 *
 * ---------------------------------------------------------------------------
 * READ AS TEXT, like RouteCoverageTest and ServicePortTest.
 * ---------------------------------------------------------------------------
 * Resolving the yaml would substitute the placeholders and hide exactly what is
 * being looked for. And `.env.example` is not yaml at all.
 *
 * COMMENTED LINES DO NOT COUNT AS DOCUMENTATION. `# PAYMENT_DB_URL=...` tells a
 * reader something and tells `source infra/.env` nothing, so only assignments
 * at the start of a line are accepted — TASK-205 and TASK-206 both shipped
 * scanners that mistook a mention in a comment for the thing itself, three
 * times between them, and this is the same trap one file over.
 */
@DisplayName("every required environment variable is documented in .env.example")
class EnvExampleCoverageTest {

    /**
     * `${VAR}` with no `:default`.
     *
     * The negative lookahead on `:` is the entire discrimination. `[A-Z0-9_]+`
     * rather than `\w+` keeps Spring's own `${spring.something}` placeholders
     * out: environment variables are upper-case by convention here, and a
     * property reference is not one.
     */
    private static final Pattern REQUIRED =
        Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)}");

    /** The repository root, from this module's own location. */
    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static Set<String> documentedVariables() throws IOException {
        Path example = repositoryRoot().resolve("infra/.env.example");

        assertThat(example)
            .as("infra/.env.example is the only documentation of what the system "
                + "needs to run, since infra/.env is git-ignored")
            .exists();

        Set<String> names = new TreeSet<>();
        for (String line : Files.readAllLines(example)) {
            // Assignments only — see the class comment on comments.
            Matcher assignment = Pattern.compile("^([A-Z][A-Z0-9_]*)=").matcher(line);
            if (assignment.find()) {
                names.add(assignment.group(1));
            }
        }
        return names;
    }

    private static List<Path> serviceConfigurations() throws IOException {
        Path services = repositoryRoot().resolve("services");

        try (Stream<Path> tree = Files.walk(services)) {
            return tree
                .filter(path -> path.endsWith("application.yml"))
                // src/main only. A test yml SHADOWS the main one and supplies
                // its own values, so its placeholders are not a runtime
                // requirement — and src/test/resources/application.yml exists
                // in several services for exactly that reason.
                .filter(path -> path.toString().replace('\\', '/').contains("/src/main/"))
                .toList();
        }
    }

    @Test
    void everyUndefaultedPlaceholderAppearsInTheExampleFile() throws IOException {
        Set<String> documented = documentedVariables();
        List<String> undocumented = new ArrayList<>();

        for (Path configuration : serviceConfigurations()) {
            String yaml = Files.readString(configuration);
            Matcher matcher = REQUIRED.matcher(yaml);

            while (matcher.find()) {
                String name = matcher.group(1);
                if (!documented.contains(name)) {
                    undocumented.add(name + " (required by "
                        + repositoryRoot().relativize(configuration).toString().replace('\\', '/')
                        + ")");
                }
            }
        }

        assertThat(undocumented)
            .as("these have NO DEFAULT and are absent from infra/.env.example, so a "
                + "fresh clone that copies that file cannot start the service")
            .isEmpty();
    }

    /**
     * NOT VACUOUS, and this is the assertion that would have caught a scan that
     * silently matched nothing — the failure v11.41 recorded for a check that
     * could not read its input and v11.58 hit twice more.
     */
    @Test
    void theScanFindsTheFilesAndTheVariablesItDependsOn() throws IOException {
        assertThat(serviceConfigurations())
            .as("no src/main application.yml was found, so the check above proves nothing")
            .hasSizeGreaterThanOrEqualTo(11);

        assertThat(documentedVariables())
            .as("no assignments parsed out of .env.example")
            .hasSizeGreaterThan(20)
            // The one this test was written for, and one from another service so
            // a payment-only regression cannot make it pass.
            .contains("PAYMENT_DB_URL", "ORDER_DB_URL");
    }

    /**
     * A DEFAULTED PLACEHOLDER IS NOT REQUIRED, asserted so the distinction
     * cannot be quietly dropped. Without it, someone "simplifying" the pattern
     * to `\\$\\{([A-Z][A-Z0-9_]*)` would make this test demand every optional
     * variable too, and the usual response to a nagging test is to weaken it.
     */
    @Test
    void aPlaceholderWithADefaultIsNotTreatedAsRequired() {
        assertThat(REQUIRED.matcher("port: ${PAYMENT_PORT:8099}").find())
            .as("a defaulted placeholder must not count as required")
            .isFalse();

        assertThat(REQUIRED.matcher("url: ${PAYMENT_DB_URL}").find())
            .as("an undefaulted placeholder must count as required")
            .isTrue();
    }
}
