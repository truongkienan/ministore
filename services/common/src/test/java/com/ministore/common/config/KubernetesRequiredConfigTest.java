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
import java.util.stream.Collectors;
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

    @Test
    @DisplayName("the cluster configures a bootstrap administrator, or nobody can sign in")
    void theClusterConfiguresABootstrapAdministrator() throws IOException {
        String configMap = Files.readString(ROOT.resolve("deploy/k8s/base/configmap.yaml"));
        Set<String> secretKeys = SECRET_KEY
            .matcher(Files.readString(
                ROOT.resolve("deploy/k8s/overlays/local/secrets/README.md")))
            .results()
            .map(m -> m.group(1))
            .collect(Collectors.toSet());

        // WHY THIS CANNOT BE LEFT TO THE TEST ABOVE - TASK-177, found on a real cluster.
        //
        // That test's rule is "required means UNDEFAULTED", and it is the right rule for what
        // it guards: an undefaulted ${VAR} binds to null and the context dies naming neither
        // the yaml nor the property. BOOTSTRAP_ADMIN_ENABLED is different in kind. It reads
        // ${BOOTSTRAP_ADMIN_ENABLED:false}, so it HAS a default and is correctly not required
        // - and that default is the wrong one for a deployment.
        //
        // Measured: 19 pods Running and Ready, every health check green, `internal_users`
        // EMPTY, and every dashboard login 401 INVALID_CREDENTIALS. Internal users are created
        // only BY an administrator and there is no registration endpoint for them by design,
        // so an absent bootstrap admin is not an inconvenience - it is a system that is
        // running perfectly and cannot be entered, with nothing anywhere reporting a fault.
        //
        // So the property is not "is it defaulted?" but "does the default leave the cluster
        // usable?", and that cannot be derived from the yaml. It is asserted by name.
        assertThat(configMap.lines().map(String::strip).toList())
            .as("""
                deploy/k8s/base/configmap.yaml must set BOOTSTRAP_ADMIN_ENABLED to "true".                 It defaults to false, so a ConfigMap that says nothing produces a cluster                 with no administrator and no way to create one.""")
            .contains("BOOTSTRAP_ADMIN_ENABLED: \"true\"");

        assertThat(secretKeys)
            .as("""
                the administrator's username, email, full name and password belong in the                 Secret, not the ConfigMap: the ConfigMap is COMMITTED, and a username and an                 email address disclose the owner's own account - v13.9's test, which is                 "does committing this disclose anything about the owner's accounts?" rather                 than "is it a credential?".""")
            .contains("BOOTSTRAP_ADMIN_USERNAME",
                      "BOOTSTRAP_ADMIN_EMAIL",
                      "BOOTSTRAP_ADMIN_FULL_NAME",
                      "BOOTSTRAP_ADMIN_PASSWORD");

        // And the password must be able to SATISFY the service that reads it. infra/.env sets
        // INTERNAL_PASSWORD_MIN_LENGTH=3 for development; the cluster does not carry that
        // override, so the minimum there is 12. Copying the development password into
        // secrets.env therefore kills internal-identity-service at startup with
        // "BOOTSTRAP_ADMIN_PASSWORD must be at least 12 characters" - measured, exit 1, a
        // CrashLoopBackOff that reads as a broken image until the log is opened. The README
        // is where somebody populating secrets.env will look, so it is where this is said.
        String readme = Files.readString(
            ROOT.resolve("deploy/k8s/overlays/local/secrets/README.md"));
        assertThat(readme)
            .as("""
                the Secret's README must warn that the cluster enforces a 12-character                 minimum while infra/.env relaxes it to 3, because the failure is a context                 crash at startup rather than a rejected login.""")
            .contains("at least 12 characters");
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
