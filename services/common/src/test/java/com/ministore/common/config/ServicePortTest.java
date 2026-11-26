package com.ministore.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EVERY SERVICE'S PORT IS ASSIGNED BY HAND IN THREE PLACES, and nothing checked
 * they agree — TASK-110, which made the eleventh such assignment.
 *
 * A port lives in the service's {@code application.yml} as a
 * {@code ${X_PORT:nnnn}} default, in {@code start-all.sh}'s SERVICES array, and
 * in {@code infra/.env.example}. Two failure modes follow, and only one of them
 * is loud:
 *
 * <ul>
 *   <li>TWO SERVICES ON ONE PORT is loud — the second fails to bind and
 *       {@code start-all.sh} reports it unhealthy.</li>
 *   <li>THE THREE FILES DISAGREEING IS NOT. If the yaml defaults to 8101 while
 *       {@code start-all.sh} waits on 8100, the service starts perfectly and the
 *       launcher reports it dead; and v11.4's lesson is that this project's
 *       expensive defects are the quiet ones. The symptom points at the service,
 *       which is the one place the fault is not.</li>
 * </ul>
 *
 * THIS IS THE SAME SHAPE {@code RouteCoverageTest} GUARDS, and it was added for
 * the same reason: hand-maintained configuration duplicated across files, with
 * no single place that would notice a divergence. That test exists because
 * order-service and cart-service both shipped unrouted; this one exists before
 * the equivalent happens to a port, because the eleventh assignment is where
 * the odds stop being negligible.
 *
 * <p>NO SPRING CONTEXT. Everything here is text: a started context would
 * resolve the placeholder and hide the very thing being checked — exactly the
 * argument {@code RouteCoverageTest} makes about reading the yaml rather than
 * the live route table.
 *
 * <p>IT LIVES IN {@code common} BECAUSE THE INVARIANT IS CROSS-SERVICE. No
 * single service can see the others' ports, so this joins
 * {@code ChangeLogVersionTest}, {@code TopicDeclarationTest} and
 * {@code KafkaTestIsolationTest} — the guards whose subject is the project
 * rather than a module.
 */
@DisplayName("every service's port is unique and consistently declared")
class ServicePortTest {

    /** common/ -> the repository root. Resolved rather than assumed. */
    private static final Path ROOT = Path.of("..", "..").normalize();

    /**
     * The launcher is the authority on which services exist and what port each
     * is expected to answer on, because it is the file a developer actually
     * runs. Entries look like {@code "payment:8099:services/payment-service"}.
     */
    private static Map<String, Integer> portsFromLauncher() throws IOException {
        String script = Files.readString(ROOT.resolve("start-all.sh"));
        String block = script.substring(script.indexOf("SERVICES=("));
        block = block.substring(0, block.indexOf(')'));

        Map<String, Integer> ports = new LinkedHashMap<>();
        Matcher m = Pattern.compile("\"([a-z-]+):(\\d+):(services/[a-z-]+)\"").matcher(block);
        while (m.find()) {
            ports.put(m.group(3), Integer.parseInt(m.group(2)));
        }
        return ports;
    }

    @Test
    @DisplayName("no two services claim the same port")
    void portsAreUnique() throws IOException {
        Map<String, Integer> ports = portsFromLauncher();

        /*
         * Eleven services, eleven ports. Asserting the COUNT as well as the
         * uniqueness matters: a regex that silently stopped matching would make
         * an empty map trivially unique, which is how a guard stops guarding.
         */
        assertThat(ports).hasSize(11);

        List<Integer> duplicates = ports.values().stream()
            .collect(Collectors.groupingBy(p -> p, Collectors.counting()))
            .entrySet().stream()
            .filter(e -> e.getValue() > 1)
            .map(Map.Entry::getKey)
            .toList();

        assertThat(duplicates)
            .as("these ports are claimed by more than one service in start-all.sh, "
                + "so whichever starts second will fail to bind")
            .isEmpty();
    }

    /**
     * THE QUIET FAILURE. A yaml default that disagrees with the launcher means
     * the service is healthy on a port nobody is watching.
     */
    @Test
    @DisplayName("each service's application.yml defaults to the port the launcher waits on")
    void yamlDefaultMatchesTheLauncher() throws IOException {
        Map<String, Integer> expected = portsFromLauncher();
        Map<String, String> wrong = new LinkedHashMap<>();

        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            Path yaml = ROOT.resolve(entry.getKey()).resolve("src/main/resources/application.yml");
            assertThat(yaml).as("%s has no application.yml", entry.getKey()).exists();

            String text = Files.readString(yaml);
            Matcher m = Pattern.compile("port:\\s*\\$\\{[A-Z_]+:(\\d+)}").matcher(text);
            if (!m.find()) {
                /*
                 * The gateway is the one service whose port may be declared
                 * without a placeholder default, so an absent match is reported
                 * rather than assumed wrong — but it must be absent for a
                 * reason, not because the line was edited into a shape this
                 * regex no longer sees.
                 */
                wrong.put(entry.getKey(), "no `port: ${X_PORT:nnnn}` default found");
                continue;
            }
            int declared = Integer.parseInt(m.group(1));
            if (declared != entry.getValue()) {
                wrong.put(entry.getKey(), "yaml says " + declared + ", launcher waits on " + entry.getValue());
            }
        }

        assertThat(wrong)
            .as("start-all.sh would report these services unhealthy while they ran perfectly "
                + "on a different port")
            .isEmpty();
    }

    /**
     * THE THIRD FILE, added because a break probe found it missing.
     *
     * This test was written to guard a port declared in three places and
     * covered only two of them. Removing {@code notification-service} from the
     * parent pom while leaving it in {@code start-all.sh} passed everything:
     * the launcher then runs {@code ./mvnw -pl services/notification-service}
     * against a module Maven has never heard of, which fails with a reactor
     * error naming a path rather than the omission that caused it.
     *
     * <p>That is not hypothetical for this project — {@code notification-service}
     * sat commented out in the parent pom from TASK-019 until TASK-110, so the
     * launcher and the pom have genuinely disagreed about it for eighteen
     * phases.
     */
    @Test
    @DisplayName("every service the launcher starts is a module the parent pom builds")
    void launcherAgreesWithTheReactor() throws IOException {
        String parent = Files.readString(ROOT.resolve("pom.xml"));

        List<String> missing = portsFromLauncher().keySet().stream()
            .filter(module -> !parent.contains("<module>" + module + "</module>"))
            .toList();

        assertThat(missing)
            .as("start-all.sh starts these, but the parent pom does not build them — "
                + "`./mvnw -pl <module>` will fail on a module that is absent or "
                + "still commented out")
            .isEmpty();
    }
}
