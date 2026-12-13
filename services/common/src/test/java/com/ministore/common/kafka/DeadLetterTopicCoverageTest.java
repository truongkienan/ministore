package com.ministore.common.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ministore.common.testsupport.RepoSources;

/**
 * Every consumer declares the dead-letter topic it would park into — TASK-151.
 *
 * ---------------------------------------------------------------------------
 * A MISSING PARKING SPACE TURNS THE SAFETY NET INTO A SECOND WAY TO LOSE THE
 * RECORD.
 * ---------------------------------------------------------------------------
 * TASK-203 built one `DefaultErrorHandler` in `common`: three in-process
 * retries, then `DeadLetterPublishingRecoverer` publishes the failed record to
 * `{topic}.dlt`. That is the whole mechanism standing between a failing
 * consumer and a silently dropped business event.
 *
 * The broker runs with `auto.create.topics.enable=false`. So if the
 * destination does not exist, **the recoverer's own publish fails** — and the
 * record that was about to be parked is dropped instead, for a second and more
 * embarrassing reason than the one that sent it there.
 *
 * ---------------------------------------------------------------------------
 * THE CONSUMER DECLARES ITS OWN PARKING SPACE, NOT THE PRODUCER.
 * ---------------------------------------------------------------------------
 * `{topic}.dlt` cannot say which consumer failed, so it belongs to whoever
 * failed. `TopicDeclarationTest` records that the whole project already
 * followed this rule — and the rule being universal is exactly what made the
 * one exception invisible.
 *
 * TASK-151 found notification-service, the ELEVENTH service, consuming
 * `order-events` and `payment-events` and declaring neither DLT. It had worked
 * since TASK-113 regardless, because `order-events.dlt` is declared by cart,
 * inventory AND payment, and `payment-events.dlt` by order-service. **The rule
 * was being satisfied by coincidence.** TASK-203 built the handler when there
 * were ten services; nobody re-asked the question for the eleventh, and
 * nothing could, because no test inside a service can see what another service
 * failed to declare.
 *
 * That is the same shape as `RouteCoverageTest` (three services unrouted),
 * `OutboxPairingTest` (a table with no relay) and `ControllerHttpCoverageTest`.
 * Seventh guard of that family.
 *
 * ---------------------------------------------------------------------------
 * THE CONSUMED-TOPIC LIST COMES FROM THE GROUP NAMES, WHICH IS THE TRICK.
 * ---------------------------------------------------------------------------
 * There is no declarative list anywhere of "which service consumes which
 * topic" — it is spread across `@KafkaListener` annotations, constants and
 * ymls. But `ConsumerGroupNamingTest` established that every group is named
 * `<service>.<topic>` AND that the service half is the service declaring it.
 * So the group names ARE the consumption map, already asserted correct by that
 * test. This one reads them and asks the next question.
 *
 * `ConsumerGroups` is the shared scanner, and its comment records the false
 * positive this test produced before it existed: a group name in PROSE is not
 * a consumer, and the first version of this guard reported inventory-service
 * as missing a parking space because a comment mentioned a group it
 * deliberately does not have.
 *
 * Source text rather than reflection, for the reason `TopicDeclarationTest`
 * and `RouteCoverageTest` both record: `common` builds first and has none of
 * the services on its test classpath.
 */
@DisplayName("every consumer declares the dead-letter topic it parks into")
class DeadLetterTopicCoverageTest {

    private static final Path SERVICES = Path.of("..");

    /** `public static final String ORDER_EVENTS = "order-events";` */
    private static final Pattern CONSTANT = Pattern.compile(
        "String\\s+([A-Z_]+)\\s*=\\s*\"([^\"]+)\"");

    /** `TopicBuilder.name(ORDER_EVENTS + DLT_SUFFIX)` */
    private static final Pattern DECLARATION = Pattern.compile(
        "TopicBuilder\\.name\\(([^)]*)\\)");

    /** The suffix `KafkaErrorHandlingAutoConfiguration` appends. */
    private static final String DLT_SUFFIX = ".dlt";

    /**
     * Service -> the topics it consumes, read from the group names it declares.
     *
     * Matched on the group NAME rather than on `groupId =`, for the reason
     * `ConsumerGroupNamingTest` records: half the listeners write the name
     * inline and half reference a constant, so an annotation-based match would
     * skip exactly the services that factored the name out.
     */
    private static Map<String, Set<String>> consumedTopics() throws IOException {
        Map<String, Set<String>> consumed = new LinkedHashMap<>();

        for (ConsumerGroups.Declared group : ConsumerGroups.scan(SERVICES)) {
            /*
             * Only groups this service owns. A service naming another service's
             * group is a different defect and ConsumerGroupNamingTest already
             * fails on it — ignoring it here keeps one failure from being
             * reported twice with two different explanations.
             */
            if (group.namedService().equals(group.declaringService())) {
                consumed.computeIfAbsent(group.declaringService(), k -> new TreeSet<>())
                    .add(group.topic());
            }
        }
        return consumed;
    }

    /** Service -> every topic name its own `KafkaConfig` declares as a `NewTopic`. */
    private static Map<String, Set<String>> declaredTopics() throws IOException {
        Map<String, Set<String>> declared = new LinkedHashMap<>();

        try (Stream<Path> tree = RepoSources.under("main").stream()) {
            for (Path config : tree
                .filter(path -> path.getFileName().toString().equals("KafkaConfig.java"))
                .filter(path -> !path.toString().replace('\\', '/').contains("/test/"))
                .toList()) {

                String service = SERVICES.relativize(config).getName(0).toString();
                String source = Files.readString(config);

                Map<String, String> constants = new LinkedHashMap<>();
                Matcher c = CONSTANT.matcher(source);
                while (c.find()) {
                    constants.put(c.group(1), c.group(2));
                }

                Matcher d = DECLARATION.matcher(source);
                while (d.find()) {
                    String resolved = resolve(d.group(1).trim(), constants);
                    if (resolved != null) {
                        declared.computeIfAbsent(service, k -> new TreeSet<>()).add(resolved);
                    }
                }
            }
        }
        return declared;
    }

    /**
     * `ORDER_EVENTS + DLT_SUFFIX` to `order-events.dlt`.
     *
     * BOTH SPELLINGS OF THE SUFFIX CONSTANT HAVE TO WORK, and finding that out
     * is why this method exists rather than a text match. payment-service
     * writes `KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX` where cart-service
     * static-imports it as `DLT_SUFFIX` — so a first pass of this audit, done
     * with a grep for `+ DLT_SUFFIX`, reported payment-service as missing its
     * parking space when it had declared it all along. A guard that cries wolf
     * about a correct service gets switched off.
     */
    private static String resolve(String expression, Map<String, String> constants) {
        boolean dlt = expression.contains("DLT_SUFFIX");
        String base = expression
            .replace("KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX", "")
            .replace("DLT_SUFFIX", "")
            .replace("+", "")
            .trim();

        String literal = constants.get(base);
        if (literal == null) {
            return null;
        }
        return dlt ? literal + DLT_SUFFIX : literal;
    }

    /**
     * THE CHECK: a service that consumes a topic declares that topic's DLT.
     *
     * Failing here means a consumer has nowhere to park. Nothing will fail at
     * startup and nothing will fail while messages succeed — the gap opens only
     * at the moment the error handler reaches for the destination, which is the
     * worst possible moment to discover it.
     */
    @Test
    void everyConsumedTopicHasItsDeadLetterTopicDeclaredByTheConsumer() throws IOException {
        Map<String, Set<String>> declared = declaredTopics();
        List<String> missing = new ArrayList<>();

        consumedTopics().forEach((service, topics) -> {
            Set<String> own = declared.getOrDefault(service, Set.of());
            for (String topic : topics) {
                if (!own.contains(topic + DLT_SUFFIX)) {
                    missing.add("%s consumes %s and does not declare %s%s"
                        .formatted(service, topic, topic, DLT_SUFFIX));
                }
            }
        });

        assertThat(missing)
            .as("""
                A consumer must declare the dead-letter topic it would park into. \
                The broker has auto.create.topics.enable=false, so an undeclared \
                destination makes the recoverer's own publish FAIL - and the record \
                it was parking is dropped instead. Another service declaring the \
                same DLT makes this work by coincidence, which is how \
                notification-service went four tasks without one.""")
            .isEmpty();
    }

    /**
     * The walk found consumers and declarations, so the check above did not
     * pass over two empty maps.
     *
     * A floor rather than an exact count: a twelfth consumer should fail the
     * check above with a useful message, not this one with a confusing one.
     */
    @Test
    void theWalkFoundBothSidesItCompares() throws IOException {
        assertThat(consumedTopics())
            .as("no consumed topics found, so the coverage check proves nothing")
            .hasSizeGreaterThanOrEqualTo(6);
        assertThat(declaredTopics())
            .as("no topic declarations found, so the coverage check proves nothing")
            .hasSizeGreaterThanOrEqualTo(6);
    }

    /**
     * And every declared `.dlt` is one its declarer actually consumes.
     *
     * The reverse direction, and it catches a different mistake: a DLT declared
     * for a topic this service does not consume is a parking space nothing will
     * ever use. Harmless in itself, but it is evidence of a listener that was
     * removed without its topic declaration, or of a copy-paste between
     * services — and the next person reads the declaration as proof that a
     * consumer exists.
     */
    @Test
    void noServiceDeclaresADeadLetterTopicItWouldNeverUse() throws IOException {
        Map<String, Set<String>> consumed = consumedTopics();
        List<String> orphaned = new ArrayList<>();

        declaredTopics().forEach((service, topics) -> {
            Set<String> own = consumed.getOrDefault(service, Set.of());
            for (String topic : topics) {
                if (!topic.endsWith(DLT_SUFFIX)) {
                    continue;
                }
                String source = topic.substring(0, topic.length() - DLT_SUFFIX.length());
                if (!own.contains(source)) {
                    orphaned.add("%s declares %s but consumes no %s"
                        .formatted(service, topic, source));
                }
            }
        });

        assertThat(orphaned)
            .as("a dead-letter topic nothing can park into suggests a listener was "
                + "removed without its declaration, or a copy-paste between services")
            .isEmpty();
    }
}
