package com.ministore.common.kafka;

import com.ministore.common.testsupport.RepoSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every event type a listener branches on must be published by something —
 * TASK-169.
 *
 * ---------------------------------------------------------------------------
 * A CONSUMER WITH NO PRODUCER IS COMPLETELY SILENT, AND ONE SHIPPED.
 * ---------------------------------------------------------------------------
 * `OrderShipped` was consumed by TWO services and published by none.
 * inventory-service branched {@code case "OrderShipped" -> ship(order)} to close
 * a shipped order's stock holds; notification-service mapped it to a despatch
 * notice. order-service published OrderCreated, OrderConfirmed,
 * OrderStatusChanged and OrderDelivered — never OrderShipped — because a comment
 * written at TASK-103 said "nothing consumes it yet", which was true then and
 * false by the time the consumers arrived.
 *
 * Nothing failed. The producer committed exactly as intended, the relay
 * published every row it had, both consumers sat healthy with no lag, and the
 * only symptom was a stock figure that never fell: a purchase run to DELIVERED
 * left the variant at {@code on_hand=100, reserved=2}. Orphaned holds then
 * accumulate against {@code ck_inventories_reserved_within_stock} until the
 * variant cannot be ordered at all — so the wrong number comes first and the
 * outage comes later.
 *
 * ---------------------------------------------------------------------------
 * WHY NO EXISTING GUARD CAUGHT IT.
 * ---------------------------------------------------------------------------
 * This family already checks a lot about events and all of it from one side.
 * `OutboxPairingTest` asks whether a service with an outbox table has a relay.
 * `EnvelopeCoverageTest` asks whether every publish goes through the envelope.
 * `DeadLetterTopicCoverageTest` asks whether a consumer declares its parking
 * space. `BrokerCoverageTest` asks which producers have a relay test. Not one
 * of them compares the set of types CONSUMED against the set PRODUCED, which is
 * the only question that could have found this.
 *
 * It is also the mirror of TASK-152, which found a consumer switched off so that
 * events went to a topic nobody read. Same silence, opposite direction.
 */
@DisplayName("every consumed event type has a producer")
class ProducedEventCoverageTest {

    /** `case "OrderShipped" ->` — how every listener in this project dispatches. */
    private static final Pattern SWITCH_CASE =
        Pattern.compile("case\\s+\"([A-Z][A-Za-z]+)\"\\s*->");

    /** `"OrderShipped", NotificationType.ORDER_SHIPPED` — notification's map form. */
    private static final Pattern MAP_ENTRY =
        Pattern.compile("\"([A-Z][A-Za-z]+)\"\\s*,\\s*NotificationType\\.");

    /** {@code static final String ORDER_SHIPPED = "OrderShipped";} */
    private static final Pattern CONSTANT = Pattern.compile("String\\s+([A-Z_]+)\\s*=\\s*\"([A-Z][A-Za-z]+)\"");

    /** A quoted event-type literal inside an argument list. */
    private static final Pattern QUOTED = Pattern.compile("\"([A-Z][A-Za-z]+)\"");

    @Test
    @DisplayName("no listener branches on an event type nothing publishes")
    void everyConsumedTypeIsProduced() throws IOException {
        List<Path> sources = mainJavaSources();
        assertThat(sources)
            .as("the scan must find sources; an empty list would pass vacuously")
            .hasSizeGreaterThan(100);

        Map<String, List<String>> consumedBy = new LinkedHashMap<>();
        for (Path source : sources) {
            if (!isListener(source)) {
                continue;
            }
            String text = code(source);
            for (Pattern pattern : List.of(SWITCH_CASE, MAP_ENTRY)) {
                Matcher m = pattern.matcher(text);
                while (m.find()) {
                    consumedBy.computeIfAbsent(m.group(1), k -> new ArrayList<>())
                        .add(source.getFileName().toString());
                }
            }
        }

        assertThat(consumedBy.keySet())
            .as("the consumed-type scan found nothing, so this test asserts nothing. "
                + "Either the listeners stopped using `case \"X\" ->` or the scan is broken")
            .hasSizeGreaterThanOrEqualTo(5);

        TreeSet<String> published = publishedTypes(sources);
        assertThat(published)
            .as("no OutboxEvent construction was found at all, so nothing could be "
                + "counted as produced and every type would read as orphaned")
            .isNotEmpty();

        List<String> orphaned = new ArrayList<>();
        for (String eventType : new TreeSet<>(consumedBy.keySet())) {
            if (!published.contains(eventType)) {
                orphaned.add(eventType + " (consumed by " + consumedBy.get(eventType) + ")");
            }
        }

        assertThat(orphaned)
            .as("""
                a listener branches on an event type that nothing publishes. The consumer \
                is healthy, reports no lag, and silently never runs - so the symptom is \
                whatever that branch was supposed to do, not an error. Either publish the \
                event or delete the branch; leaving it is how `OrderShipped` went two \
                phases with a stock figure that never fell.""")
            .isEmpty();
    }

    /**
     * The event types something actually PUBLISHES.
     *
     * TWO WRONG MODELS CAME BEFORE THIS ONE, and both were found by probing
     * rather than by thinking harder.
     *
     * (1) "the literal appears in a non-listener file" - too weak. Removing the
     * publish while leaving {@code ORDER_SHIPPED = "OrderShipped"} behind, which
     * is exactly what a careless refactor produces, left the guard green. The
     * string existing is not something sending it.
     *
     * (2) "the literal or constant appears inside a {@code new OutboxEvent(...)}
     * argument list" - too strong, and wrong in the direction that matters. It
     * reported PaymentSucceeded and PaymentFailed as orphaned when both are
     * published: {@code PaymentEventPublisher} passes its constant to a private
     * {@code publish(...)} helper, so the name never appears beside the
     * construction. **It penalised the tidier producer**, which is v11.96's
     * finding in a new setting - there, matching {@code groupId =} would have
     * skipped exactly the services that factored the name out. A guard that
     * cries wolf gets switched off.
     *
     * So the question is whether the constant is REFERENCED, not where. A
     * declaration contributes one occurrence; anything that uses it contributes
     * another. A type is produced when its constant occurs more than once, or
     * when its literal is passed to an OutboxEvent directly - which is how a
     * producer that skips the constant still counts.
     */
    private static TreeSet<String> publishedTypes(List<Path> sources) throws IOException {
        TreeSet<String> published = new TreeSet<>();
        StringBuilder allProducerCode = new StringBuilder();

        for (Path source : sources) {
            if (isListener(source)) {
                continue;
            }
            String text = code(source);
            allProducerCode.append(text).append((char) 10);

            /*
             * COUNTED WITHIN THE DECLARING FILE, NOT ACROSS ALL OF THEM, and
             * that was the fourth and last mistake in this method. Counting
             * globally made `ORDER_SHIPPED` occur four times with nothing
             * publishing it, because notification-service has an ENUM constant
             * of the same name - `NotificationType.ORDER_SHIPPED` - referenced
             * three times in a different service. A name collision between an
             * enum and a string constant read as a producer.
             *
             * A producer references its own constant, so the declaring file is
             * the right scope and a collision elsewhere cannot reach it.
             */
            Matcher c = CONSTANT.matcher(text);
            while (c.find()) {
                if (occurrences(text, c.group(1)) > 1) {
                    published.add(c.group(2));
                }
            }
        }

        for (String arguments : outboxEventArguments(allProducerCode.toString())) {
            Matcher lit = QUOTED.matcher(arguments);
            while (lit.find()) {
                published.add(lit.group(1));
            }
        }
        return published;
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        int at = haystack.indexOf(needle);
        while (at >= 0) {
            count++;
            at = haystack.indexOf(needle, at + needle.length());
        }
        return count;
    }

    /**
     * The argument text of each {@code new OutboxEvent(...)}, bounded by the
     * statement's semicolon.
     *
     * NOT PAREN-MATCHED, AND THE PAREN VERSION IS WHY A PROBE STAYED UNCAUGHT.
     * Counting brackets looks more precise and is less robust: one unbalanced
     * paren inside a string literal and the span never closes, so it runs to the
     * end of the concatenated sources and swallows every later file. That is
     * what happened - the runaway span reached
     * {@code ORDER_SHIPPED = "OrderShipped"} in a different part of the file and
     * reported the type as published while nothing published it.
     *
     * A statement ends at a semicolon, which needs no counting and cannot run
     * away. The event type is the third argument, so it is always inside.
     */
    private static List<String> outboxEventArguments(String text) {
        List<String> spans = new ArrayList<>();
        String marker = "new OutboxEvent(";
        int from = text.indexOf(marker);
        while (from >= 0) {
            int begin = from + marker.length();
            int semicolon = text.indexOf(';', begin);
            int stop = semicolon < 0 ? text.length() : semicolon;
            spans.add(text.substring(begin, stop));
            from = text.indexOf(marker, stop);
        }
        return spans;
    }

    /**
     * The file with its comments removed.
     *
     * NOT A PRECAUTION - A PROBE WENT UNCAUGHT WITHOUT IT, TWICE OVER. The
     * comment this very test caused to be written in OrderStatusService quotes
     * `case "OrderShipped" -> ship(order)` while explaining the defect, so the
     * literal survived in prose after the publish was removed. v12.3's trap
     * exactly: nine correct services were once accused because each explained
     * the requirement in a comment above satisfying it, and here it reads the
     * other way - a comment made a missing producer look present.
     *
     * Stripping also keeps the paren matcher honest: an unbalanced paren inside
     * a comment would let an OutboxEvent argument span run past the end of its
     * own call and swallow unrelated text.
     *
     * Carries the same `//`-inside-a-string-literal weakness as the project's
     * five other Java comment strippers; TASK-217 tracks fixing them together.
     * No file read here contains such a literal.
     */
    private static String code(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8)
            .replace(String.valueOf((char) 13), "");
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            if (text.startsWith("/*", i)) {
                int close = text.indexOf("*/", i + 2);
                i = close < 0 ? text.length() : close + 1;
                out.append(' ');
            } else if (text.startsWith("//", i)) {
                int eol = text.indexOf((char) 10, i);
                i = eol < 0 ? text.length() : eol - 1;
                out.append(' ');
            } else {
                out.append(text.charAt(i));
            }
        }
        return out.toString();
    }

    private static boolean isListener(Path source) throws IOException {
        return Files.readString(source, StandardCharsets.UTF_8).contains("@KafkaListener");
    }

    private static List<Path> mainJavaSources() throws IOException {
        List<Path> java = new ArrayList<>();
        for (Path file : RepoSources.under("main")) {
            if (Files.isRegularFile(file) && file.toString().endsWith(".java")) {
                java.add(file);
            }
        }
        return java;
    }
}
