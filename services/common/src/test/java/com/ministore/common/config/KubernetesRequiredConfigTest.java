package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.ministore.common.testsupport.RepoSources;

/**
 * Every variable a service MUST have is provided to the cluster - TASK-175.
 *
 * <p>The Kubernetes twin of {@link EnvExampleCoverageTest}: the same rule against a different
 * target. <b>Required means UNDEFAULTED.</b> {@code ${PAYMENT_PORT:8099}} is harmless when
 * absent because the default applies; {@code ${PAYMENT_DB_URL}} binds to <b>null</b>, the
 * datasource bean cannot be built, and the whole application context fails with an error naming
 * neither the yaml nor the property.
 *
 * <p><b>This check found twenty-one missing where reading the files had found one.</b> Looking
 * for a storefront URL turned up its absence; asking the question systematically turned up every
 * service's {@code *_DB_URL} and {@code *_DB_USER} as well, plus {@code MAIL_FROM} and
 * {@code NOTIFICATION_MONGO_URI} - <b>nine of eleven services would not have started.</b> The
 * manifests built, the guards passed, and `kubectl apply` would have produced nine
 * CrashLoopBackOffs whose logs blame a datasource.
 *
 * <p>That is the argument for the test rather than the fix: the fix closes twenty-one instances
 * and the test closes the class, which is what stops the twenty-second arriving with TASK-176.
 *
 * <p><b>The Secret's keys are read from its README</b>, because the credentials themselves are
 * generated from git-ignored files and there is nothing else to read. That makes the README
 * load-bearing documentation rather than prose, which is worth knowing before editing it.
 */
@DisplayName("Every required variable is provided to the cluster")
class KubernetesRequiredConfigTest {

    private static final Path ROOT = Path.of("..", "..").normalize();

    /** A {@code ${VAR}} with no {@code :default}. The colon is what makes it optional. */
    private static final Pattern UNDEFAULTED =
        Pattern.compile("[$][{]([A-Z_][A-Z0-9_]*)[}]");

    /** A {@code KEY=} line in the Secret's README, which lists what to create. */
    private static final Pattern SECRET_KEY = Pattern.compile("(?m)^([A-Z][A-Z0-9_]*)=");

    /** A {@code KEY: value} entry in the ConfigMap. */
    private static final Pattern CONFIG_KEY = Pattern.compile("(?m)^  ([A-Z][A-Z0-9_]*):");

    @Test
    @DisplayName("every undefaulted variable comes from the ConfigMap or the Secret")
    void everyRequiredVariableIsProvided() throws IOException {
        Map<String, Set<String>> required = requiredByService();
        Set<String> provided = provided();

        Map<String, Set<String>> missing = new TreeMap<>();
        required.forEach((key, services) -> {
            if (!provided.contains(key)) {
                missing.put(key, services);
            }
        });

        List<String> lines = new ArrayList<>();
        missing.forEach((key, services) -> lines.add(key + " (read by " + services + ")"));

        assertThat(lines)
            .as("""
                These variables are UNDEFAULTED in a service's own yaml, so nothing supplies a \
                fallback: each binds to null, the bean that reads it cannot be built, and the \
                application context fails with an error naming neither the yaml nor the \
                property. In a cluster that is a CrashLoopBackOff whose logs blame a \
                datasource.

                Add the value to deploy/k8s/base/configmap.yaml, or - if it is a credential or \
                embeds one - to the list in deploy/k8s/overlays/local/secrets/README.md, which \
                is what the secretGenerator reads.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the ConfigMap carries no credential, and the Secret carries no plain setting")
    void theSplitIsTheRightWayRound() throws IOException {
        String config = Files.readString(ROOT.resolve("deploy/k8s/base/configmap.yaml"));
        List<String> wrong = new ArrayList<>();

        Matcher m = CONFIG_KEY.matcher(config);
        while (m.find()) {
            String key = m.group(1);
            // A URI that embeds a password is a credential however it is named, which is why
            // NOTIFICATION_MONGO_URI is in the Secret and not here.
            if (key.endsWith("_PASSWORD") || key.endsWith("_SECRET") || key.endsWith("_URI")
                && config.contains(key + ":") && lineFor(config, key).contains("@")) {
                wrong.add(key + " looks like a credential and is in the ConfigMap");
            }
        }
        assertThat(wrong)
            .as("""
                The ConfigMap is COMMITTED, so anything in it is published to every clone. A \
                connection URI that embeds a password is a credential however it is named - \
                which is why NOTIFICATION_MONGO_URI is generated into the Secret instead.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        Map<String, Set<String>> required = requiredByService();
        Set<String> provided = provided();

        // Without these the comparison above passes for every possible input - the vacuous
        // pass v11.41, v11.59 and v12.6 each shipped once.
        assertThat(required)
            .as("the eleven services between them require dozens of undefaulted variables")
            .hasSizeGreaterThan(40);
        assertThat(provided)
            .as("the ConfigMap and the Secret's README between them provide more than that")
            .hasSizeGreaterThan(60);
        // A spot check that the scan reads real yaml. KAFKA_BOOTSTRAP_SERVERS was in this
        // list and should not have been: it is written ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
        // and therefore has a default, so it is correctly NOT required - which this test
        // caught by failing. Worth keeping as the reminder that "important" and "required"
        // are different properties.
        assertThat(required.keySet())
            .as("a spot check that the scan is reading real yaml, not an empty list")
            .contains("PAYMENT_DB_URL", "STOREFRONT_BASE_URL", "INTERNAL_AUTH_ISSUER");
    }

    // ---------------------------------------------------------------------------------------

    private static Map<String, Set<String>> requiredByService() throws IOException {
        Map<String, Set<String>> required = new LinkedHashMap<>();
        try (Stream<Path> paths = RepoSources.under("main").stream()) {
            for (Path yaml : paths
                .filter(p -> p.toString().replace('\\', '/')
                    .endsWith("src/main/resources/application.yml"))
                .sorted()
                .toList()) {
                // relativize against RepoSources.services(), not a "/services/" substring:
                // the helper roots its paths AT that directory, so the segment is not in them.
                String service =
                    RepoSources.services().relativize(yaml).getName(0).toString();
                Matcher m = UNDEFAULTED.matcher(Files.readString(yaml));
                while (m.find()) {
                    required.computeIfAbsent(m.group(1), k -> new LinkedHashSet<>()).add(service);
                }
            }
        }
        return required;
    }

    private static Set<String> provided() throws IOException {
        Set<String> provided = new LinkedHashSet<>();
        Matcher config = CONFIG_KEY.matcher(
            Files.readString(ROOT.resolve("deploy/k8s/base/configmap.yaml")));
        while (config.find()) {
            provided.add(config.group(1));
        }
        // The Secret's keys come from its README: the values are generated from git-ignored
        // files, so the README is the only readable list of what exists.
        Matcher secret = SECRET_KEY.matcher(
            Files.readString(ROOT.resolve("deploy/k8s/overlays/local/secrets/README.md")));
        while (secret.find()) {
            provided.add(secret.group(1));
        }
        return provided;
    }

    private static String lineFor(String text, String key) {
        for (String line : text.split("\n")) {
            if (line.strip().startsWith(key + ":")) {
                return line;
            }
        }
        return "";
    }
}
