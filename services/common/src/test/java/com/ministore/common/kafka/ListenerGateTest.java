package com.ministore.common.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ministore.common.testsupport.RepoSources;

/**
 * A listener gated off by default must have its gate explicitly set —
 * TASK-152.
 *
 * ---------------------------------------------------------------------------
 * THIS GUARD EXISTS BECAUSE THE GATE IT DESCRIBES WAS LEFT SHUT FOR A WHOLE
 * PHASE.
 * ---------------------------------------------------------------------------
 * `order-service`'s `PaymentEventListener` carries
 * `autoStartup = "${ministore.payment-events.enabled:false}"`. TASK-099 wrote
 * that deliberately and correctly: `payment-events` had no producer until
 * Phase 10, and with `auto.create.topics.enable=false` a running listener would
 * have logged UNKNOWN_TOPIC_OR_PARTITION on every metadata refresh forever.
 * The javadoc even said what should happen next — *"Phase 10 sets it true in
 * application.yml and nothing else changes."*
 *
 * Phase 10 completed at TASK-109. Nobody set it. **Kafka is the only route
 * between payment-service and order-service** — there is no REST call in that
 * direction — so `PaymentSucceeded`, `PaymentFailed` and `PaymentRefunded` were
 * published into a topic order-service was not listening to. A captured PayPal
 * payment left the order at PENDING, and nothing failed anywhere.
 *
 * ---------------------------------------------------------------------------
 * AND 200-ODD GREEN TESTS COULD NOT SEE IT, BY CONSTRUCTION.
 * ---------------------------------------------------------------------------
 * Every consumer test in this project invokes the listener METHOD directly —
 * `payments.onPaymentEvent(succeeded(orderId))` — which is the right way to
 * test the logic and bypasses `autoStartup` entirely. `PaymentEventTest`'s own
 * javadoc states the limit it could not cross: *"What is NOT proven here, and
 * cannot be until payment-service ships, is that a real PaymentSucceeded on a
 * real topic reaches this code."*
 *
 * So the gate is config, the tests are logic, and nothing compared the two.
 * That is what this does.
 *
 * ---------------------------------------------------------------------------
 * FAIL-CLOSED VERSUS FAIL-SAFE IS THE REAL LESSON.
 * ---------------------------------------------------------------------------
 * The outbox relays are gated too — `@ConditionalOnProperty(name =
 * "ministore.outbox.relay.enabled", havingValue = "true", matchIfMissing =
 * true)`. **Absent configuration leaves a relay ON.** Forgetting it costs
 * nothing.
 *
 * A `${...:false}` default is the opposite: absent configuration silently
 * disables a consumer, and a disabled consumer is invisible to every form of
 * monitoring TASK-152 adds — it has no lag, because lag is reported per
 * assigned partition and it has none. **Absent is not zero**, and a dashboard
 * cannot tell them apart.
 *
 * So a fail-closed gate is allowed, but it must be a decision written in the
 * service's own configuration rather than a default nobody revisited.
 */
@DisplayName("a listener gated off by default has its gate explicitly set")
class ListenerGateTest {

    private static final Path SERVICES = Path.of("..");

    /** `autoStartup = "${ministore.payment-events.enabled:false}"` */
    private static final Pattern GATE = Pattern.compile(
        "autoStartup\\s*=\\s*\"\\$\\{([a-zA-Z0-9.\\-]+)\\s*:\\s*([a-zA-Z]+)}\"");

    private record Gate(String service, String property, String defaultValue) {
    }

    private static List<Gate> gates() throws IOException {
        List<Gate> found = new ArrayList<>();

        try (Stream<Path> tree = RepoSources.under("main").stream()) {
            for (Path source : tree
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String p = path.toString().replace('\\', '/');
                    return p.endsWith(".java")
                        && p.contains("/src/main/")
                        && !p.contains("/target/");
                })
                .toList()) {

                String text = Files.readString(source);
                if (!text.contains("autoStartup")) {
                    continue;
                }
                String service = SERVICES.relativize(source).getName(0).toString();

                Matcher matcher = GATE.matcher(text);
                while (matcher.find()) {
                    found.add(new Gate(service, matcher.group(1), matcher.group(2)));
                }
            }
        }
        return found;
    }

    /**
     * Whether a service's own `src/main` yaml assigns the property.
     *
     * The MAIN yaml specifically. A `src/test` yaml shadows rather than merges
     * (v11.75), so a value there says nothing about what production does — and
     * in this case the test ymls deliberately leave the gate at its default so
     * that a suite pointed at `localhost:1` does not start a real consumer.
     */
    private static boolean assignedInMainConfig(Gate gate) throws IOException {
        Path resources = SERVICES.resolve(gate.service()).resolve("src/main/resources");
        if (!Files.isDirectory(resources)) {
            return false;
        }

        // `ministore.payment-events.enabled` -> the leaf key `enabled:`, under
        // a path whose segments all appear. Nested yaml cannot be matched by the
        // dotted name, so this looks for every segment plus an assignment to the
        // leaf, which is enough to tell "someone set this" from "nobody did".
        String[] segments = gate.property().split("\\.");
        String leaf = segments[segments.length - 1];

        try (Stream<Path> files = Files.list(resources)) {
            for (Path yml : files.filter(p -> p.getFileName().toString().endsWith(".yml")).toList()) {
                String text = Files.readString(yml);
                boolean allSegments = true;
                for (int i = 0; i < segments.length - 1; i++) {
                    if (!text.contains(segments[i] + ":")) {
                        allSegments = false;
                        break;
                    }
                }
                if (allSegments && text.matches("(?s).*\\n\\s*" + Pattern.quote(leaf) + ":\\s*\\S.*")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * THE CHECK: a gate defaulting to false is set explicitly, or it is not a
     * decision.
     *
     * A gate defaulting to TRUE needs nothing — forgetting it leaves the
     * listener running, which is the fail-safe direction the outbox relays
     * take.
     */
    @Test
    void everyFailClosedListenerGateIsSetInItsServiceConfiguration() throws IOException {
        List<String> unset = new ArrayList<>();

        for (Gate gate : gates()) {
            if (!"false".equalsIgnoreCase(gate.defaultValue())) {
                continue;
            }
            if (!assignedInMainConfig(gate)) {
                unset.add("%s gates a listener on %s, which defaults to false and is set nowhere"
                    .formatted(gate.service(), gate.property()));
            }
        }

        assertThat(unset)
            .as("""
                A listener whose autoStartup defaults to false and whose property \
                is never set is OFF in production, and no test can see it: every \
                consumer test here calls the listener method directly, which \
                bypasses autoStartup. A disabled consumer also has NO lag metric \
                at all - absent is not zero - so monitoring cannot see it either. \
                order-service's PaymentEventListener sat off for the whole of \
                Phase 10 this way. Set it deliberately, or make the default true.""")
            .isEmpty();
    }

    /**
     * The scan found the gate it was written for.
     *
     * One today. If this drops to zero the regex has stopped matching and the
     * check above passes over an empty list — the vacuous-pass shape every
     * guard in this family carries a test for.
     */
    @Test
    void theScanFoundTheGateItWasWrittenFor() throws IOException {
        assertThat(gates())
            .as("no autoStartup gate found at all; order-service's "
                + "PaymentEventListener has one, so this scan is broken")
            .isNotEmpty();
    }
}
