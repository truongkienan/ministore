package com.ministore.common.kafka;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That no service's test suite can reach the development Kafka broker —
 * TASK-201.
 *
 * THIS GUARDS A DEFECT THAT WAS CAUGHT HAPPENING. A full reactor run with the
 * local stack up moved `customer-events` from 84 records to 89:
 * customer-auth-service's tests published five real events into the development
 * broker. cart-service was connecting to it too, joining the PRODUCTION
 * consumer group `cart-service.order-events` six times in one run — which is
 * the worse half, because a test run that commits offsets on a production group
 * consumes records into a test database and advances past them, so the running
 * service never sees them.
 *
 * THE CAUSE IS THE SAME EVERY TIME and is why this test is in `common` rather
 * than copied per service. `src/test/resources/application.yml` SHADOWS
 * `src/main/resources/application.yml` — classpath:/application.yml resolves to
 * the first match and target/test-classes precedes target/classes — so a main
 * yml's `spring.kafka` block simply does not load during tests. Boot then falls
 * back to the client default `localhost:9092`, which is exactly where the
 * development broker listens. Nothing fails, nothing warns, and the tests
 * quietly talk to real infrastructure. Four of the nine services had this at
 * some point, and it was found three separate times before anyone wrote this
 * assertion.
 *
 * WHY A FILE SCAN RATHER THAN A RESOLVED PROPERTY. Asserting the effective
 * value needs a Spring context per service, which `common` cannot start — it
 * has no services on its classpath and must build before them. The alternative
 * was a copy of the assertion in every service, which is the duplication the
 * extract-at-two rule exists to stop. So this reads the repository instead, and
 * accepts a pin from any of the three places this project legitimately puts one:
 * a test yml, a @DynamicPropertySource registration, or a @TestPropertySource
 * entry.
 *
 * KNOWN LIMITATION, recorded rather than papered over: a pin written as a
 * PER-CLASS @TestPropertySource satisfies this test for the whole service, so a
 * NEW test class in a service that uses that style can still forget it and this
 * will not notice. order-service is that service — it has no test yml and
 * repeats the property on about ten classes, deliberately, so OutboxRelayText
 * can override it. Closing that would mean giving order-service a test yml,
 * which shadows its main yml and is a larger change than this task carries.
 *
 * Surefire runs with the module directory as the working directory, so `..` is
 * the services directory and siblings resolve without any classpath lookup.
 */
class KafkaTestIsolationTest {

    private static final Path SERVICES = Path.of("..");

    /**
     * Matches a pin in Java source, in BOTH forms this project uses. The two
     * differ in where the string literal ends, which is the detail the first
     * version of this pattern got wrong — it handled only the first form and so
     * reported order-service, the service that had already been proved guarded,
     * as an offender:
     *
     *   registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1")
     *   "spring.kafka.bootstrap-servers=localhost:1"
     *
     * In the second the key and value share one literal, so the value is
     * terminated by the closing quote rather than opened by one. Anchored on the
     * full property name either way, so prose mentioning a broker address
     * cannot match.
     */
    private static final Pattern JAVA_PIN = Pattern.compile(
        "spring\\.kafka\\.bootstrap-servers"
            + "(?:"
            + "\"\\s*,\\s*(?:\\(\\s*\\)\\s*->\\s*)?\"([^\"]+)\""
            + "|"
            + "=([^\"]+)\""
            + ")");

    /** A real broker is anything on Kafka's port; the guard value is localhost:1. */
    private static boolean isRealBroker(String target) {
        return target.contains("9092");
    }

    /** Block and line comments removed, so prose cannot satisfy a code check. */
    private static String withoutComments(String source) {
        return source
            .replaceAll("(?s)/\\*.*?\\*/", "")
            .replaceAll("//.*", "");
    }

    /**
     * A service with no test yml has nowhere to put a module-wide pin, so every
     * context-booting class must carry its own — and this is the assertion that
     * says so.
     *
     * THE LIMITATION THIS CLOSES was recorded in v11.2: the test above asks
     * whether a service pins the broker ANYWHERE, so one pinned class satisfies
     * it for the whole module and a new class that forgets is invisible.
     * order-service is the only service in that shape — thirteen classes each
     * carrying the annotation, no test yml — because a value registered in
     * @DynamicPropertySource cannot be overridden by a subclass and
     * OutboxRelayTest must override it to reach its embedded broker.
     *
     * Verified live rather than assumed: removing the pin from OrderApiTest
     * resolves bootstrap-servers to localhost:9092, the development broker.
     * order's AbstractIntegrationTest now asserts the RESOLVED value per test,
     * which catches any class extending it; this catches a future
     * @SpringBootTest class that does not.
     */
    @Test
    void aServiceWithNoTestYmlPinsTheBrokerInEveryContextBootingClass() throws IOException {
        Map<String, String> offenders = new TreeMap<>();

        for (Path service : kafkaServices()) {
            if (Files.exists(service.resolve("src/test/resources/application.yml"))) {
                continue;   // a module-wide pin is possible and the test above checks it
            }
            Path testJava = service.resolve("src/test/java");
            if (!Files.isDirectory(testJava)) {
                continue;
            }
            try (Stream<Path> sources = Files.walk(testJava)) {
                for (Path f : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    // COMMENTS STRIPPED FIRST, and that is not a detail. The first
                    // version of this scan read the raw source and flagged
                    // order-service's GrpcChannelConfigTest, whose doc comment
                    // MENTIONS @SpringBootTest while explaining why it deliberately
                    // uses an ApplicationContextRunner instead — a context with no
                    // Kafka in it at all. Matching prose is the standing hazard of a
                    // source scan; CanonicalCodeExposureTest needed the same fix.
                    String src = withoutComments(Files.readString(f));

                    boolean bootsContext = src.contains("@SpringBootTest")
                        || src.contains("extends AbstractIntegrationTest");
                    if (!bootsContext) {
                        continue;   // a plain unit test has no Environment to get wrong
                    }
                    boolean isBase = f.getFileName().toString().equals("AbstractIntegrationTest.java");
                    if (!isBase && !src.contains("spring.kafka.bootstrap-servers")) {
                        offenders.put(
                            service.getFileName() + "/" + f.getFileName(),
                            "boots a Spring context without pinning "
                                + "spring.kafka.bootstrap-servers, and this service has no "
                                + "test yml to pin it module-wide");
                    }
                }
            }
        }

        assertThat(offenders)
            .as("in a service with no test yml, a context-booting class that does not pin "
                + "the broker resolves the main yml's default and talks to the development "
                + "broker — see Change Log v11.2 for the run where that was measured")
            .isEmpty();
    }

    @Test
    void everyKafkaServicePinsItsTestsAwayFromTheDevelopmentBroker() throws IOException {
        Map<String, String> offenders = new TreeMap<>();

        for (Path service : kafkaServices()) {
            String name = service.getFileName().toString();
            List<String> pins = pinsFor(service);

            if (pins.isEmpty()) {
                offenders.put(name,
                    "declares spring.kafka but no test pins bootstrap-servers, so its "
                        + "tests fall back to localhost:9092 — the development broker");
            } else {
                List<String> real = pins.stream().filter(KafkaTestIsolationTest::isRealBroker).toList();
                if (!real.isEmpty()) {
                    offenders.put(name, "pins its tests at a real broker: " + real);
                }
            }
        }

        assertThat(offenders)
            .as("a test suite that reaches the development broker publishes real events "
                + "and commits real consumer offsets; see this class's comment for the "
                + "run where that was observed")
            .isEmpty();
    }

    /** Sibling modules whose production config declares `spring.kafka`. */
    private static List<Path> kafkaServices() throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(SERVICES)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                Path main = dir.resolve("src/main/resources/application.yml");
                if (Files.exists(main) && section(parse(main), "spring").containsKey("kafka")) {
                    found.add(dir);
                }
            }
        }
        // A guard that silently matched nothing would be the vacuous test this
        // task exists to replace.
        assertThat(found)
            .as("services declaring spring.kafka — zero means the scan is broken, "
                + "not that the repository is clean")
            .isNotEmpty();
        return found;
    }

    /** Every bootstrap-servers value this service's tests pin, from any source. */
    private static List<String> pinsFor(Path service) throws IOException {
        List<String> pins = new ArrayList<>();

        Path testYml = service.resolve("src/test/resources/application.yml");
        if (Files.exists(testYml)) {
            Object pinned = section(section(parse(testYml), "spring"), "kafka")
                .get("bootstrap-servers");
            if (pinned != null) {
                pins.add(String.valueOf(pinned));
            }
        }

        Path testJava = service.resolve("src/test/java");
        if (Files.isDirectory(testJava)) {
            try (Stream<Path> sources = Files.walk(testJava)) {
                for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher m = JAVA_PIN.matcher(Files.readString(source));
                    while (m.find()) {
                        // Whichever alternative matched; the other group is null.
                        pins.add(m.group(1) != null ? m.group(1) : m.group(2));
                    }
                }
            }
        }

        return pins;
    }

    private static Map<String, Object> parse(Path yml) throws IOException {
        try (var in = Files.newInputStream(yml)) {
            Map<String, Object> loaded = new Yaml().load(in);
            return loaded == null ? new LinkedHashMap<>() : loaded;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<>();
    }
}
