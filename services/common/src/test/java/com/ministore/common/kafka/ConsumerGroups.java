package com.ministore.common.kafka;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Where consumer groups are DECLARED, as opposed to merely mentioned —
 * TASK-150's scan, corrected and shared by TASK-151.
 *
 * ---------------------------------------------------------------------------
 * A GROUP NAME IN A COMMENT IS NOT A CONSUMER, AND THAT COST A FALSE POSITIVE.
 * ---------------------------------------------------------------------------
 * TASK-150 matched the bare `<service>.<topic>` shape anywhere in a service's
 * sources, and deliberately so: half the listeners write `groupId = "..."`
 * inline and half reference a constant, so matching on `groupId =` would skip
 * exactly the services that factored the name out.
 *
 * What that missed is PROSE. `inventory-service/OrderEventListener.java` has a
 * comment reading "defines no inventory-service.payment-events group" — a
 * sentence stating the NEGATIVE — and TASK-151's first dead-letter guard read
 * it as a declaration and reported inventory-service as missing a parking
 * space it has no use for. **A guard that cries wolf about a correct service
 * gets switched off**, which would have cost more than the defect it was built
 * to find.
 *
 * ---------------------------------------------------------------------------
 * SO MATCH HOW EACH FORMAT ACTUALLY DECLARES ONE.
 * ---------------------------------------------------------------------------
 * In Java a group id is a STRING LITERAL — `groupId = "cart-service.order-events"`
 * or `String ORDER_EVENTS_GROUP = "notification-service.order-events"`. Both are
 * quoted; neither needs the annotation to be matched, which keeps TASK-150's
 * insight intact. Prose is not quoted.
 *
 * In yaml it is the value of a `group-id:` key, unquoted. There is no prose
 * risk there in principle, but keying on the property name costs nothing and
 * makes the two halves symmetrical: in both cases this matches the one
 * syntactic position that MEANS "this service joins this group".
 *
 * ---------------------------------------------------------------------------
 * EXTRACTED AT TWO USERS.
 * ---------------------------------------------------------------------------
 * `ConsumerGroupNamingTest` and `DeadLetterTopicCoverageTest` both need the
 * same map, and the correction above had to be made in both. Duplicating a
 * scan whose subtlety is which matches to EXCLUDE is how one copy gets fixed
 * and the other does not.
 */
final class ConsumerGroups {

    private ConsumerGroups() {
    }

    /** `"cart-service.order-events"` — quoted, as every Java group id is. */
    private static final Pattern IN_JAVA = Pattern.compile(
        "\"([a-z-]+-service)\\.([a-z-]+-events)\"");

    /** `group-id: cart-service.order-events` — the yaml property, unquoted. */
    private static final Pattern IN_YAML = Pattern.compile(
        "group-id:\\s*\"?([a-z-]+-service)\\.([a-z-]+-events)\"?");

    /** One `<service>.<topic>` group as some service's source declares it. */
    record Declared(String declaringService, String group, String namedService, String topic) {
    }

    /**
     * Every consumer group declared anywhere under `services/`.
     *
     * @param services the services directory — `Path.of("..")` under Surefire,
     *                 which runs with the module directory as its working
     *                 directory.
     */
    static List<Declared> scan(Path services) throws IOException {
        List<Declared> found = new ArrayList<>();

        try (Stream<Path> tree = Files.walk(services)) {
            for (Path source : tree
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String p = path.toString().replace('\\', '/');
                    return (p.endsWith(".java") || p.endsWith(".yml"))
                        && p.contains("/src/main/")
                        && !p.contains("/target/");
                })
                .toList()) {

                String owner = services.relativize(source).getName(0).toString();
                String text = Files.readString(source);
                Pattern pattern = source.toString().endsWith(".java") ? IN_JAVA : IN_YAML;

                Matcher matcher = pattern.matcher(text);
                while (matcher.find()) {
                    found.add(new Declared(owner,
                        matcher.group(1) + "." + matcher.group(2),
                        matcher.group(1),
                        matcher.group(2)));
                }
            }
        }
        return found;
    }
}
