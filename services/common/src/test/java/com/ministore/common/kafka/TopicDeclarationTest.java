package com.ministore.common.kafka;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
