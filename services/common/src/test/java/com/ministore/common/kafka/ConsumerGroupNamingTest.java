package com.ministore.common.kafka;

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
 * Consumer groups are named `<service>.<topic>`, and the service half is the
 * one declaring it — TASK-150.
 *
 * ---------------------------------------------------------------------------
 * TWO SERVICES SHARING A GROUP IS THE FAILURE, AND IT IS SILENT.
 * ---------------------------------------------------------------------------
 * Kafka divides a topic's partitions between the members of a consumer group.
 * If two different services use the same `group-id` — by a copy-paste, or by
 * one service naming a group after another — the partitions are split between
 * them and **each service sees only some of the events**. Nothing errors.
 * Both consumers look healthy, both report lag near zero, and roughly half of
 * every topic quietly goes to the wrong handler.
 *
 * `kafka-events.md` fixes the convention as `<service>.<topic>` precisely so
 * that a group name carries its owner, and this asserts the code agrees with
 * the convention rather than merely resembling it.
 *
 * ---------------------------------------------------------------------------
 * IT READS THE STRING VALUES, NOT THE ANNOTATIONS.
 * ---------------------------------------------------------------------------
 * Half the listeners write `groupId = "cart-service.order-events"` inline and
 * half reference a constant — `KafkaConfig.ORDER_EVENTS_GROUP`. Matching on
 * `groupId =` would therefore miss exactly the services that factored the
 * name out, which are the tidier ones. Matching on the literal `<x>.<y>`
 * shape finds both, because a constant's value is still a literal somewhere
 * in the same service.
 *
 * `common` cannot see other modules on its test classpath, which is why this
 * reads source text — the same reason `RouteCoverageTest` reads configuration.
 */
@DisplayName("consumer groups are named for the service that owns them")
class ConsumerGroupNamingTest {

    /** The six topics `kafka-events.md` declares. */
    private static final Set<String> TOPICS = Set.of(
        "customer-events", "product-events", "inventory-events",
        "order-events", "payment-events", "audit-events");

    /** `cart-service.order-events` and friends, wherever they appear. */
    private static final Pattern GROUP = Pattern.compile(
        "\\b([a-z-]+-service)\\.([a-z-]+-events)\\b");

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    /** Every `service -> group name` pairing found in that service's own sources. */
    private static List<String[]> declaredGroups() throws IOException {
        List<String[]> found = new ArrayList<>();

        try (Stream<Path> tree = Files.walk(repositoryRoot().resolve("services"))) {
            List<Path> sources = tree
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String p = path.toString().replace('\\', '/');
                    return (p.endsWith(".java") || p.endsWith(".yml"))
                        && p.contains("/src/main/")
                        && !p.contains("/target/");
                })
                .toList();

            for (Path source : sources) {
                String p = source.toString().replace('\\', '/');
                String owner = p.split("/services/")[1].split("/")[0];

                Matcher matcher = GROUP.matcher(Files.readString(source));
                while (matcher.find()) {
                    found.add(new String[]{owner, matcher.group(0),
                        matcher.group(1), matcher.group(2)});
                }
            }
        }
        return found;
    }

    /**
     * A GROUP NAME'S SERVICE HALF MUST BE THE SERVICE DECLARING IT.
     *
     * This is what stops two services sharing a group. A copy-paste that
     * carries `payment-service.order-events` into notification-service would
     * split `order-events`' partitions between them, and each would see about
     * half the orders — with nothing failing anywhere.
     */
    @Test
    void everyGroupIsNamedForTheServiceThatDeclaresIt() throws IOException {
        List<String> mismatched = new ArrayList<>();

        for (String[] group : declaredGroups()) {
            if (!group[0].equals(group[2])) {
                mismatched.add("%s declares \"%s\"".formatted(group[0], group[1]));
            }
        }

        assertThat(mismatched)
            .as("""
                A consumer group's name must begin with the service that uses it. \
                Two services sharing a group SPLIT the topic's partitions between \
                them, so each sees only some events - and nothing errors: both \
                report healthy and near-zero lag.""")
            .isEmpty();
    }

    /** And the topic half must be a topic that exists. */
    @Test
    void everyGroupNamesARealTopic() throws IOException {
        List<String> unknown = new ArrayList<>();

        for (String[] group : declaredGroups()) {
            if (!TOPICS.contains(group[3])) {
                unknown.add(group[1]);
            }
        }

        assertThat(new TreeSet<>(unknown))
            .as("these groups name a topic kafka-events.md does not declare; "
                + "auto-create is off, so subscribing to one is a startup failure")
            .isEmpty();
    }

    /** The walk found groups, so neither check above passed vacuously. */
    @Test
    void theWalkActuallyFoundGroups() throws IOException {
        assertThat(declaredGroups())
            .as("no consumer group names were found, so this proves nothing")
            .hasSizeGreaterThanOrEqualTo(9);
    }
}
