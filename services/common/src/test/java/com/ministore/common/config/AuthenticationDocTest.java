package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.ministore.common.testsupport.RepoSources;

/**
 * Guards TASK-192: {@code docs/authentication.md} states what the system does.
 *
 * <p>This document is the one a reader trusts about security, so a stale claim here is worse than
 * a stale claim anywhere else. Two of its facts can drift silently and are pinned:
 *
 * <ul>
 *   <li><b>The token lifetimes.</b> They come from UNDEFAULTED environment variables, so
 *       {@code infra/.env.example} is the authoritative value and the table is prose beside it.
 *       Change one and nothing fails - the document simply becomes wrong about how long a leaked
 *       token lives.</li>
 *   <li><b>That {@code email_verified} is enforced nowhere.</b> TASK-192 decided it stays unbuilt
 *       <i>because nothing sets it true, so a gate would refuse every customer</i>. If someone
 *       starts enforcing it, that paragraph becomes actively misleading.</li>
 * </ul>
 *
 * <p>The nine sanitised 401 challenges are NOT re-asserted here - {@code
 * BearerChallengeCoverageTest} already owns that, and a second guard on one invariant is two
 * places to update and one to forget.
 */
@DisplayName("the authentication document states what the system does")
class AuthenticationDocTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path AUTH = ROOT.resolve("docs/authentication.md");
    private static final Path ENV_EXAMPLE = ROOT.resolve("infra/.env.example");

    /** The lifetimes the document's table states, against the variable that supplies each. */
    private static final Map<String, String> DOCUMENTED_LIFETIMES = new LinkedHashMap<>(Map.of(
        "CUSTOMER_ACCESS_TOKEN_TTL", "15 min",
        "CUSTOMER_REFRESH_TOKEN_TTL", "30 days",
        "INTERNAL_ACCESS_TOKEN_TTL", "15 min",
        "INTERNAL_REFRESH_TOKEN_TTL", "12 hours",
        "INTERNAL_SERVICE_TOKEN_TTL", "10 min"));

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String humanise(Duration d) {
        if (d.toDays() > 0 && d.toHours() % 24 == 0) {
            return d.toDays() + (d.toDays() == 1 ? " day" : " days");
        }
        if (d.toHours() > 0 && d.toMinutes() % 60 == 0) {
            return d.toHours() + (d.toHours() == 1 ? " hour" : " hours");
        }
        return d.toMinutes() + " min";
    }

    @Test
    @DisplayName("every documented lifetime is the one .env.example actually sets")
    void theLifetimesMatchTheConfiguration() throws IOException {
        String env = read(ENV_EXAMPLE);
        // Emphasis stripped before comparing cells: the table bolds one value
        // (**12 hours**), and asserting the raw cell made a correct document fail.
        String auth = read(AUTH).replace("*", "");

        for (Map.Entry<String, String> entry : DOCUMENTED_LIFETIMES.entrySet()) {
            // ([A-Za-z0-9]+) rather than a backslash class: an ISO-8601 duration has no
            // other characters, and an escape has collapsed through tooling twice today.
            Matcher m = Pattern.compile("(?m)^" + entry.getKey() + "=([A-Za-z0-9]+)$")
                .matcher(env);
            assertThat(m.find())
                .as("%s must be assigned in .env.example - it is undefaulted, so a service "
                    + "cannot start without it", entry.getKey())
                .isTrue();

            String actual = humanise(Duration.parse(m.group(1)));
            assertThat(actual)
                .as("%s is %s in .env.example, and docs/authentication.md's lifetime table says "
                    + "%s. The table is prose beside the authoritative value, so a change here "
                    + "makes the document wrong about how long a leaked token lives (TASK-192)",
                    entry.getKey(), actual, entry.getValue())
                .isEqualTo(entry.getValue());

            assertThat(auth)
                .as("the lifetime table must still state %s for %s", actual, entry.getKey())
                .contains("| " + actual + " |");
        }
    }

    @Test
    @DisplayName("email_verified is still enforced nowhere, as the document says")
    void emailVerifiedIsStillUnenforced() throws IOException {
        /*
         * The column, the field, its initialiser and its getter are expected. What would make the
         * document wrong is a CALLER - something branching on it. The getter's own declaration is
         * excluded by matching the call shape rather than the name.
         */
        int callers = 0;
        try (Stream<Path> paths = RepoSources.under("main").stream()) {
            List<Path> sources = paths.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".java"))
                .filter(p -> p.toString().replace((char) 92, '/').contains("/src/main/"))
                .toList();
            assertThat(sources).as("the scan found the services' sources").isNotEmpty();
            for (Path source : sources) {
                String text = read(source);
                if (text.contains(".isEmailVerified()") || text.contains(".emailVerified()")) {
                    callers++;
                }
            }
        }

        assertThat(callers)
            .as("docs/authentication.md states that email_verified is read nowhere, and decides "
                + "on that basis that enforcing it today would REFUSE EVERY CUSTOMER because "
                + "nothing sets it true. If it is being enforced now, that paragraph is actively "
                + "misleading and must be rewritten (TASK-192)")
            .isZero();
    }

    @Test
    @DisplayName("it no longer defers a decision to a phase that has finished")
    void itDoesNotDeferToCompletedPhases() throws IOException {
        String auth = read(AUTH);
        assertThat(auth)
            .as("all three earlier 'open' items pointed at phases that completed without "
                + "addressing them. A document that defers to finished work reads as a plan")
            .doesNotContain("## Open, not decided here")
            .contains("What is still open, and what has been decided since");
        assertThat(auth)
            .as("the one genuinely open item must keep its measured cost, or the next reader "
                + "picks a rotation cadence without knowing it signs every shopper out")
            .contains("Every shopper signed out");
    }
}
