package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * A service's test yaml SHADOWS its main one - TASK-213.
 *
 * <p>{@code src/test/resources/application.yml} does not merge with
 * {@code src/main/resources/application.yml}: both are {@code application.yml} on the classpath,
 * {@code target/test-classes} comes first, and Spring finds exactly one. So <b>every property
 * the application needs must appear in BOTH</b>, and until this test nothing checked it.
 *
 * <p><b>The trap had cost three CI round trips across two tasks</b>, and both failures looked
 * the same from the outside: every {@code @SpringBootTest} in the module died with an
 * {@code ApplicationContext} error naming neither the yaml nor the property, because Spring's
 * context cache remembers a failure and replays it for every subsequent test in the class.
 *
 * <ul>
 *   <li>v11.75 - a second top-level {@code ministore:} key appended to a test yml, which Spring
 *       Boot rejects outright. <b>{@link YamlLoadableTest} catches this shape</b>, and was
 *       written for it.
 *   <li>v11.77 - {@code ministore.customer-token} added to the MAIN yml and not the test one, so
 *       {@code publicKeyPath} bound as null and the decoder bean could not be built.
 *       <b>Nothing caught this shape</b>, which is what this test is for.
 * </ul>
 *
 * <p><b>Why a key absent from the test yml is missing entirely, placeholder default included.</b>
 * A main yaml line like {@code base-url: ${PAYPAL_BASE_URL:https://...}} carries its default
 * inside the line - so when the test yaml shadows the file, the line is gone and the default
 * goes with it. The property is then undefined rather than defaulted, which is why "it has a
 * default" is not a reason to omit it.
 *
 * <p><b>The one principled exception, and it is a rule rather than an exemption list.</b> A
 * sibling of {@code enabled: false} is not required: a disabled feature's configuration is never
 * read. internal-identity-service's test yaml sets {@code ministore.bootstrap-admin.enabled:
 * false} and omits the four keys beneath it, which is correct and would stay correct. An
 * exemption list would excuse those four keys <i>even after someone set enabled to true</i> -
 * this rule stops excusing them at exactly that moment, which is the point.
 *
 * <p>The dynamic half is matched crudely, by searching the module's test sources for the full
 * property name, since a {@code @DynamicPropertySource} registers it as a string. That is the
 * half which is rarely wrong; the common failure is a key simply absent.
 *
 * <p><b>The known false negative of that crudeness, found by a break probe rather than reasoned
 * about.</b> A substring search cannot tell a {@code @DynamicPropertySource} - which registers a
 * property for every {@code @SpringBootTest} in the module - from an
 * {@code ApplicationContextRunner}'s {@code withPropertyValues(...)}, which registers it for
 * that one slice and nothing else. payment-service's {@code PayPalConfigTest} is the real
 * example: it names {@code ministore.paypal.client-id} in a runner, so removing that key from
 * the test yaml is <b>excused here and would still break every {@code @SpringBootTest} in the
 * module</b>.
 *
 * <p>Left as it is on purpose. Narrowing the match to {@code @DynamicPropertySource} blocks
 * specifically would need to parse Java rather than search it, and v11.97 records what a guard
 * that cries wolf costs - it gets switched off. The absent-key case this does catch is the one
 * that has cost three CI round trips; the runner case has cost none. Reversal trigger: the first
 * time a key is wrongly excused this way, match within the annotated method's body instead.
 */
@DisplayName("A test yaml satisfies the main yaml it shadows")
class TestYamlShadowTest {

    /** Surefire's working directory is {@code services/common}. */
    private static final Path ROOT = Path.of("..", "..").normalize();

    private static final String PREFIX = "ministore.";

    @Test
    @DisplayName("every ministore.* key in a main yaml is satisfied where a test yaml shadows it")
    void everyMainKeyIsSatisfiedInTheTestConfiguration() throws IOException {
        List<String> unsatisfied = new ArrayList<>();

        for (Path service : services()) {
            Path main = service.resolve("src/main/resources/application.yml");
            Path test = service.resolve("src/test/resources/application.yml");

            // No test yaml means nothing shadows: the module's tests read the main one, so the
            // whole failure mode is absent. api-gateway and order-service are in this position.
            if (!Files.isRegularFile(main) || !Files.isRegularFile(test)) {
                continue;
            }

            Set<String> mainKeys = ministoreValues(main).keySet();
            Map<String, Object> testValues = ministoreValues(test);
            Set<String> testKeys = testValues.keySet();
            String testSources = testSources(service);

            for (String key : mainKeys) {
                if (testKeys.contains(key)) {
                    continue;
                }
                if (testSources.contains(key)) {
                    // Registered by a @DynamicPropertySource - the usual reason being a value
                    // that only exists at runtime, like a generated key file or a container's
                    // mapped port.
                    continue;
                }
                if (disabledSibling(key, testValues)) {
                    continue;
                }
                unsatisfied.add(service.getFileName() + ": " + key);
            }
        }

        assertThat(unsatisfied)
            .as("""
                These properties exist in a service's MAIN application.yml and are not \
                satisfied by its test configuration, which SHADOWS rather than merges with it. \
                Each one binds as null in every @SpringBootTest in that module, and if a bean \
                reads it the whole module fails at context load with an error naming neither \
                the yaml nor the property - Spring's context cache then replays that failure \
                for every test in the class.

                Note that a placeholder default does not help: the default lives in the main \
                yaml LINE, so shadowing removes it too.

                Fix by adding the key to src/test/resources/application.yml, or registering it \
                with @DynamicPropertySource when the value only exists at runtime.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan found keys, and found the services that have no test yaml")
    void theScanFoundItsInput() throws IOException {
        List<Path> services = services();
        assertThat(services)
            .as("eleven service modules, plus contracts and common which have no application.yml")
            .hasSizeGreaterThanOrEqualTo(11);

        int shadowed = 0;
        int keys = 0;
        List<String> withoutTestYaml = new ArrayList<>();
        for (Path service : services) {
            Path main = service.resolve("src/main/resources/application.yml");
            Path test = service.resolve("src/test/resources/application.yml");
            if (!Files.isRegularFile(main)) {
                continue;
            }
            if (Files.isRegularFile(test)) {
                shadowed++;
                keys += ministoreValues(main).size();
            } else {
                withoutTestYaml.add(service.getFileName().toString());
            }
        }

        // Without this the test above passes for every possible input - the vacuous pass that
        // v11.41, v11.59 and v12.6 each shipped once before a probe caught it.
        assertThat(shadowed)
            .as("nine services have a test yaml that shadows their main one")
            .isEqualTo(9);
        assertThat(keys)
            .as("""
                the scan must actually find ministore.* keys to compare. If this drops to zero \
                the comparison above is asserting nothing, which is how three scanners in this \
                project have passed vacuously before.""")
            .isGreaterThan(50);
        assertThat(withoutTestYaml)
            .as("""
                api-gateway and order-service have no test yaml, so nothing shadows and the \
                failure mode cannot occur there. If one of them GAINS a test yaml, it enters \
                the comparison above - and that is exactly the moment the trap becomes \
                possible for it, so this assertion is a notification rather than a rule.""")
            .containsExactlyInAnyOrder("api-gateway", "order-service");
    }

    // ---------------------------------------------------------------------------------------

    /**
     * True when the key's own block is switched off in the test yaml.
     *
     * <p>{@code ministore.bootstrap-admin.email} is excused by
     * {@code ministore.bootstrap-admin.enabled: false}, because nothing reads a disabled
     * feature's configuration. Deliberately a RULE and not an exemption list: it stops excusing
     * those keys the moment somebody sets enabled to true.
     */
    private static boolean disabledSibling(String key, Map<String, Object> testValues) {
        int lastDot = key.lastIndexOf('.');
        if (lastDot < 0) {
            return false;
        }
        String block = key.substring(0, lastDot);
        return "false".equalsIgnoreCase(String.valueOf(testValues.get(block + ".enabled")));
    }

    /**
     * Flattened {@code ministore.*} keys, loaded the way Spring Boot loads them rather than
     * through a plain YAML parser - the same reasoning as {@link YamlLoadableTest}.
     */
    private static Map<String, Object> ministoreValues(Path yaml) throws IOException {
        Map<String, Object> values = new LinkedHashMap<>();
        for (PropertySource<?> source
            : new YamlPropertySourceLoader().load(yaml.toString(), new FileSystemResource(yaml))) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String name : enumerable.getPropertyNames()) {
                    if (name.startsWith(PREFIX)) {
                        values.put(name, enumerable.getProperty(name));
                    }
                }
            }
        }
        return values;
    }

    private static String testSources(Path service) throws IOException {
        Path tests = service.resolve("src/test/java");
        if (!Files.isDirectory(tests)) {
            return "";
        }
        try (Stream<Path> paths = Files.walk(tests)) {
            StringBuilder all = new StringBuilder();
            for (Path p : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                all.append(Files.readString(p)).append('\n');
            }
            return all.toString();
        }
    }

    private static List<Path> services() throws IOException {
        try (Stream<Path> paths = Files.list(ROOT.resolve("services"))) {
            return paths.filter(Files::isDirectory).sorted().toList();
        }
    }
}
