package com.ministore.common.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ministore.common.testsupport.RepoSources;

/**
 * That every Kafka topic is declared consistently, wherever it is declared —
 * TASK-202 follow-up.
 *
 * THE HAZARD IS DIVERGENCE, NOT DUPLICATION, and TASK-202's description has it
 * the other way round. It says "two services declaring the same topic at all
 * means whichever starts first wins — the owning service should be the only
 * declarer". That premise holds only if the broker will auto-create what nobody
 * declares. THIS BROKER WILL NOT: auto.create.topics.enable=false, verified
 * against the running cluster. A topic exists only because some service's
 * KafkaAdmin declared it.
 *
 * And the startup order makes the second declarer load-bearing. order-service
 * starts NINTH in start-all.sh, while inventory-service consumes order-events
 * from sixth and cart-service from eighth. Were order-service the only
 * declarer, two consumers would sit subscribed to a topic that does not exist
 * for three startup positions — and a consumer that failed in that window would
 * have no order-events.dlt to park into, so the recoverer's publish would fail
 * outright rather than parking the record.
 *
 * The DLT pattern across the whole project already follows a different and
 * better rule than the one TASK-202 states: THE CONSUMER DECLARES ITS OWN
 * PARKING SPACE. audit-events.dlt is declared by internal-identity,
 * customer-events.dlt by customer-service, inventory-events.dlt by
 * order-service, product-events.dlt by inventory-service — in every case the
 * consumer, never the topic's owner. order-events.dlt has two declarers only
 * because order-events has two consumers. That is the rule applied twice, not
 * an oversight.
 *
 * So this test does not forbid a second declarer. It requires that co-declarers
 * AGREE, because agreement is what currently makes the duplication safe and
 * nothing was checking it. The failure it guards has already happened once:
 * TASK-202 records order-service declaring order-events with 3 partitions
 * against the 6 kafka-events.md specifies, harmless only because
 * inventory-service created the topic first with the correct 6 — which made the
 * other declaration a silent no-op. Kafka never shrinks a topic, so whichever
 * service wins the race wins permanently.
 *
 * A SOURCE SCAN, for the same reason KafkaTestIsolationTest is one: common
 * builds before the services and has none of them on its classpath, so it
 * cannot read their NewTopic beans reflectively. Surefire runs with the module
 * directory as the working directory, so `..` is the services directory and
 * `../..` the repository root.
 */
class TopicDeclarationTest {

    private static final Path SERVICES = Path.of("..");
    private static final Path REPO_ROOT = Path.of("..", "..");

    /** `public static final String ORDER_EVENTS = "order-events";` */
    private static final Pattern CONSTANT = Pattern.compile(
        "String\\s+([A-Z_]+)\\s*=\\s*\"([^\"]+)\"");

    /** `TopicBuilder.name(X)` through the terminating semicolon. */
    private static final Pattern DECLARATION = Pattern.compile(
        "TopicBuilder\\.name\\(([^)]*)\\)(.*?);", Pattern.DOTALL);

    private static final Pattern PARTITIONS = Pattern.compile("\\.partitions\\((\\d+)\\)");
    private static final Pattern REPLICAS = Pattern.compile("\\.replicas\\((\\d+)\\)");

    /** `| `order-events` | `orderId` | … | 6 | 30 days |` — partitions is column 5. */
    private static final Pattern SPEC_ROW = Pattern.compile(
        "^\\|\\s*`([a-z-]+-events)`\\s*\\|[^|]*\\|[^|]*\\|[^|]*\\|\\s*(\\d+)\\s*\\|",
        Pattern.MULTILINE);

    /** The same row, column 6: `| ... | 6 | 30 days |`. */
    private static final Pattern SPEC_RETENTION = Pattern.compile(
        "^\\|\\s*`([a-z-]+-events)`\\s*\\|[^|]*\\|[^|]*\\|[^|]*\\|[^|]*\\|\\s*(\\d+) days\\s*\\|",
        Pattern.MULTILINE);

    /** The suffix KafkaErrorHandlingAutoConfiguration appends. */
    private static final String DLT_SUFFIX = ".dlt";

    private record Declaration(String service, int partitions, int replicas) {
    }

    @Test
    void everyTopicDeclaredTwiceIsDeclaredIdentically() throws IOException {
        Map<String, List<Declaration>> byTopic = declarations();

        Map<String, String> conflicts = new TreeMap<>();
        for (var entry : byTopic.entrySet()) {
            Set<String> settings = entry.getValue().stream()
                .map(d -> d.partitions() + "p/" + d.replicas() + "r")
                .collect(Collectors.toSet());

            if (settings.size() > 1) {
                conflicts.put(entry.getKey(), entry.getValue().stream()
                    .map(d -> d.service() + " says " + d.partitions() + "p/" + d.replicas() + "r")
                    .collect(Collectors.joining(", ")));
            }
        }

        assertThat(conflicts)
            .as("co-declarers of a topic must agree. Kafka never shrinks a topic, so "
                + "whichever service starts first wins permanently and the other's "
                + "NewTopic becomes a silent no-op — the defect TASK-202 recorded when "
                + "order-events was declared with 3 partitions against the specified 6")
            .isEmpty();
    }

    @Test
    void everyDeclaredTopicMatchesTheCountKafkaEventsSpecifies() throws IOException {
        Map<String, Integer> spec = specifiedPartitions();
        assertThat(spec)
            .as("partition counts parsed from docs/kafka-events.md — zero means this "
                + "scan is broken, not that the table is empty")
            .isNotEmpty();

        Map<String, String> wrong = new TreeMap<>();
        declarations().forEach((topic, declarations) -> {
            Integer specified = spec.get(topic);
            if (specified == null) {
                // Dead-letter topics are not in the table; they are sized for human
                // inspection, not for throughput, and one partition is deliberate.
                return;
            }
            for (Declaration d : declarations) {
                if (d.partitions() != specified) {
                    wrong.put(topic + " in " + d.service(),
                        "declares " + d.partitions() + " but kafka-events.md specifies "
                            + specified);
                }
            }
        });

        assertThat(wrong)
            .as("a declaration that disagrees with kafka-events.md is either a typo or "
                + "an undocumented decision; both should fail here rather than depend "
                + "on another service creating the topic first")
            .isEmpty();
    }

    /** Resolved topic name -> every declaration of it, across all services. */
    /**
     * EVERY DECLARATION ASKS FOR ITS RETENTION RATHER THAN CHOOSING ONE - TASK-214.
     *
     * Four topics are declared by more than one service and `order-events.dlt`
     * by four of them, so two declarers disagreeing about retention is a silent
     * coin toss: Kafka applies a topic config only at CREATION, and whichever
     * declaration wins the race wins permanently. That is the same property this
     * class already guards for partition counts, and the cheapest way to hold it
     * is to let nobody choose - every builder calls
     * {@code TopicRetention.forTopic(name)}, so agreement is by construction and
     * this test only has to check that none has opted out.
     *
     * Before TASK-214 **no declaration called `.config(...)` at all**, so the
     * broker default of seven days applied to all twelve topics - including
     * `audit-events`, which the document gives a year, and every dead-letter
     * topic, which it gives thirty days.
     */
    @Test
    @DisplayName("every topic declaration takes its retention from the shared source")
    void everyDeclarationTakesItsRetentionFromTheSharedSource() throws IOException {
        List<String> missing = new ArrayList<>();

        for (Path config : kafkaConfigs()) {
            String source = Files.readString(config, StandardCharsets.UTF_8);
            Matcher m = DECLARATION.matcher(source);
            while (m.find()) {
                if (!m.group(2).contains("TopicRetention.forTopic(")) {
                    missing.add(config.getFileName() + " -> " + m.group(1).trim());
                }
            }
        }

        assertThat(missing)
            .as("""
                a NewTopic is declared without TopicRetention.forTopic(...), so it takes                 the broker default - seven days - whatever docs/kafka-events.md says. A                 wrong retention is invisible until the day someone needs to replay, and                 for a dead-letter topic it silently deletes the parked records TASK-152                 made alertable.""")
            .isEmpty();
    }

    /**
     * THE SHARED SOURCE AND THE DOCUMENT AGREE - TASK-214.
     *
     * {@code TopicRetention} is where the values live and `kafka-events.md`'s
     * table is where they are specified; this is the only thing stopping the two
     * from drifting. Asserted in milliseconds rather than by eye, because "30
     * days" and 2592000000 are easy to write inconsistently and impossible to
     * notice afterwards.
     */
    @Test
    @DisplayName("the shared retention matches the document, topic for topic")
    void theSharedRetentionMatchesTheDocument() throws IOException {
        String doc = Files.readString(REPO_ROOT.resolve("docs/kafka-events.md"),
            StandardCharsets.UTF_8);

        Map<String, Long> specified = new LinkedHashMap<>();
        Matcher m = SPEC_RETENTION.matcher(doc);
        while (m.find()) {
            specified.put(m.group(1), Long.parseLong(m.group(2)));
        }

        assertThat(specified)
            .as("the retention column was not parsed from the topic table, so this test "
                + "would compare nothing - check the table's shape before trusting a pass")
            .hasSize(TopicRetention.declared().size());

        List<String> wrong = new ArrayList<>();
        specified.forEach((topic, days) -> {
            String expected = Long.toString(Duration.ofDays(days).toMillis());
            String actual = TopicRetention.forTopic(topic);
            if (!expected.equals(actual)) {
                wrong.add(topic + ": the document says " + days + " days (" + expected
                    + "ms) and TopicRetention says " + actual + "ms");
            }
        });

        assertThat(wrong).isEmpty();

        assertThat(TopicRetention.forTopic("order-events" + DLT_SUFFIX))
            .as("every {topic}.dlt keeps 30 days, which the document states in prose "
                + "rather than in the table")
            .isEqualTo(Long.toString(Duration.ofDays(30).toMillis()));
    }

    private static List<Path> kafkaConfigs() throws IOException {
        List<Path> configs = new ArrayList<>();
        for (Path file : RepoSources.under("main")) {
            if (file.getFileName().toString().equals("KafkaConfig.java")) {
                configs.add(file);
            }
        }
        return configs;
    }

    private static Map<String, List<Declaration>> declarations() throws IOException {
        Map<String, List<Declaration>> byTopic = new LinkedHashMap<>();

        try (Stream<Path> files = RepoSources.under("main").stream()) {
            for (Path f : files
                .filter(p -> p.getFileName().toString().equals("KafkaConfig.java"))
                .filter(p -> !p.toString().replace('\\', '/').contains("/test/"))
                .toList()) {

                String service = SERVICES.relativize(f).getName(0).toString();
                String source = Files.readString(f);
                Map<String, String> constants = constantsIn(source);

                Matcher m = DECLARATION.matcher(source);
                while (m.find()) {
                    String topic = resolve(m.group(1).trim(), constants);
                    if (topic == null) {
                        continue;
                    }
                    Matcher p = PARTITIONS.matcher(m.group(2));
                    Matcher r = REPLICAS.matcher(m.group(2));
                    if (p.find() && r.find()) {
                        byTopic.computeIfAbsent(topic, k -> new ArrayList<>()).add(
                            new Declaration(service,
                                Integer.parseInt(p.group(1)),
                                Integer.parseInt(r.group(1))));
                    }
                }
            }
        }

        assertThat(byTopic)
            .as("topic declarations found — zero means this scan is broken, not that "
                + "the project declares no topics")
            .isNotEmpty();
        return byTopic;
    }

    private static Map<String, String> constantsIn(String source) {
        Map<String, String> constants = new LinkedHashMap<>();
        Matcher m = CONSTANT.matcher(source);
        while (m.find()) {
            constants.put(m.group(1), m.group(2));
        }
        return constants;
    }

    /**
     * `ORDER_EVENTS` or `ORDER_EVENTS + DLT_SUFFIX` to a literal topic name.
     *
     * Resolved rather than compared as text, because two services could name the
     * same topic through differently named constants and a text comparison would
     * then miss the divergence entirely — the exact case this test exists for.
     */
    private static String resolve(String expression, Map<String, String> constants) {
        boolean dlt = expression.contains("DLT_SUFFIX");
        String base = expression.replace("+ DLT_SUFFIX", "").replace("+DLT_SUFFIX", "").trim();

        String literal = constants.get(base);
        if (literal == null) {
            return null;
        }
        return dlt ? literal + DLT_SUFFIX : literal;
    }

    private static Map<String, Integer> specifiedPartitions() throws IOException {
        String doc = Files.readString(REPO_ROOT.resolve("docs/kafka-events.md"));
        Map<String, Integer> spec = new LinkedHashMap<>();
        Matcher m = SPEC_ROW.matcher(doc);
        while (m.find()) {
            spec.put(m.group(1), Integer.parseInt(m.group(2)));
        }
        return spec;
    }
}
