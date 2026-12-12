package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * No credential is committed, and no secret is mistaken for configuration - TASK-171.
 *
 * <p><b>This asserts the IGNORE, not merely the absence of values.</b> A manifest directory with
 * no credentials in it today proves nothing about tomorrow: a {@code secrets.env} that is not
 * git-ignored is committed by the next {@code git add -A}, and that is rule 6 violated by an
 * omission nobody would notice in a diff of manifests. So the central test here reads
 * {@code .gitignore} and checks the pattern, which is the thing that keeps holding after this
 * task ends.
 *
 * <p><b>Why a generator rather than a committed Secret manifest.</b> A {@code Secret} holds
 * base64, and base64 is not encryption - committing one publishes the credential to everyone
 * with repository access and to every clone and fork for ever. kustomize's
 * {@code secretGenerator} reads git-ignored files at apply time instead, so the repository holds
 * the <i>shape</i> of the secret and never its contents. It is the same arrangement
 * {@code infra/.env} and {@code infra/keys/} already have for Compose, deliberately: one habit
 * rather than two.
 *
 * <p><b>The split between the two is a judgement, and four values look secret and are not.</b> A
 * regex over {@code PASSWORD|SECRET|KEY|TOKEN|ID} returns thirty names from
 * {@code .env.example} and is wrong about four of them, which is why this test names them rather
 * than pattern-matching:
 *
 * <ul>
 *   <li>{@code *_PASSWORD_MIN_LENGTH} is a policy <b>number</b> (12). Hiding it in a Secret
 *       conceals a published policy and tells nobody anything.
 *   <li>{@code *_KEY_PATH} is a <b>path</b>; the key <b>file</b> is the secret. In-cluster the
 *       path is just the Secret's mount point, and conflating them is how a "secret" ends up
 *       holding the string {@code /run/keys/x.pem}.
 *   <li>{@code *_SERVICE_CLIENT_ID} and {@code PAYPAL_CLIENT_ID} are identifiers; the matching
 *       {@code _CLIENT_SECRET} is the credential. Keeping the id greppable is what an operator
 *       actually wants when a service-token call is refused.
 *   <li>{@code PAYPAL_WEBHOOK_ID} is an identifier, and blank until TASK-178 gives the webhook a
 *       publicly reachable URL (TASK-106).
 * </ul>
 *
 * <p><b>And the question is not "is this a credential?", which an earlier draft of this test
 * got wrong.</b> {@code PAYPAL_CLIENT_ID} and {@code PAYPAL_WEBHOOK_ID} are identifiers and not
 * credentials, and they still do not belong in the ConfigMap - because <b>this ConfigMap is
 * COMMITTED, where {@code infra/.env} never was.</b> The right question is "does committing
 * this value disclose anything about the owner's accounts?", and a PayPal client id names a
 * specific PayPal account. Both are generated into the Secret alongside the client secret.
 *
 * <p>The three {@code *_SERVICE_CLIENT_ID} values stay in the ConfigMap, because their values
 * are literally the service names: {@code cart-service} discloses nothing.
 *
 * <p><b>Caught by this test failing on its own inconsistency</b> - the set named
 * {@code PAYPAL_WEBHOOK_ID} as belonging in the ConfigMap while the ConfigMap did not carry it,
 * which is a disagreement a registry of NAMES catches and a pattern cannot.
 */
@DisplayName("Credentials stay out of the repository")
class KubernetesSecretTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path K8S = ROOT.resolve("deploy/k8s");

    /** The ignore pattern that keeps secret material out, and its one exception. */
    private static final String IGNORE = "deploy/k8s/overlays/*/secrets/*";
    private static final String IGNORE_EXCEPTION = "!deploy/k8s/overlays/*/secrets/README.md";

    /**
     * Names that LOOK like credentials and belong in the ConfigMap. Named, not matched: a regex
     * gets all four of these wrong.
     */
    private static final Set<String> NOT_SECRETS = Set.of(
        "CUSTOMER_PASSWORD_MIN_LENGTH",
        "INTERNAL_PASSWORD_MIN_LENGTH",
        "CART_SERVICE_CLIENT_ID",
        "ORDER_SERVICE_CLIENT_ID",
        "NOTIFICATION_SERVICE_CLIENT_ID");

    @Test
    @DisplayName("secret material is git-ignored, and the README is not")
    void secretMaterialIsGitIgnored() throws IOException {
        List<String> ignore = Files.readAllLines(ROOT.resolve(".gitignore")).stream()
            .map(String::strip)
            .toList();

        assertThat(ignore)
            .as("""
                Without this pattern a secrets.env placed where the overlay's generator reads \
                it is committed by the next `git add -A`. That is rule 6 - "secrets never leave \
                the machine" - violated by an OMISSION, which no diff of manifests would show. \
                Asserting the absence of values instead would pass today and keep passing right \
                up to the commit that adds one.""")
            .contains(IGNORE);

        assertThat(ignore)
            .as("""
                and the README must stay tracked, or the directory does not exist in a clone \
                and the instructions for populating it vanish with it. Note `git check-ignore` \
                exits 0 for a NEGATION match too, so it is the wrong tool for proving this - \
                `git add --dry-run` is what actually answers it.""")
            .contains(IGNORE_EXCEPTION);
    }

    @Test
    @DisplayName("no committed manifest carries a credential value")
    void noCommittedManifestCarriesACredentialValue() throws IOException {
        List<String> offenders = new ArrayList<>();

        for (Path manifest : manifests()) {
            String name = ROOT.relativize(manifest).toString().replace('\\', '/');
            for (String line : read(manifest).split("\n")) {
                String stripped = line.strip();
                if (stripped.startsWith("#") || !stripped.contains(":")) {
                    continue;
                }
                String key = stripped.substring(0, stripped.indexOf(':')).strip();
                String value = stripped.substring(stripped.indexOf(':') + 1).strip();
                if (value.isEmpty() || NOT_SECRETS.contains(key)) {
                    continue;
                }
                if (key.endsWith("_PASSWORD") || key.endsWith("_SECRET")) {
                    offenders.add(name + ": " + key + " has a value");
                }
            }
            if (read(manifest).contains("kind: Secret")) {
                offenders.add(name + " declares a Secret manifest directly");
            }
        }

        assertThat(offenders)
            .as("""
                A Secret manifest holds base64, and base64 is NOT encryption: committing one \
                publishes the credential to everyone with repository access and to every clone \
                and fork for ever. The overlay's secretGenerator reads git-ignored files at \
                apply time, so the repository holds the SHAPE of the secret and never its \
                contents.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the overlay generates its secrets rather than committing them")
    void theOverlayGeneratesItsSecrets() throws IOException {
        String overlay = read(K8S.resolve("overlays/local/kustomization.yaml"));

        assertThat(overlay)
            .as("the credentials and the key files both come from git-ignored sources")
            .contains("secretGenerator:")
            .contains("secrets/secrets.env")
            .contains("secrets/keys/");

        assertThat(K8S.resolve("overlays/local/secrets/README.md"))
            .as("""
                the README is the only committed file in that directory, and it is what tells \
                somebody what to create. Without it a fresh clone gets `kubectl apply -k` \
                failing on a missing file with no indication of what belongs there.""")
            .exists();
    }

    @Test
    @DisplayName("a path is configuration and the key file is the secret")
    void aPathIsConfigurationAndTheFileIsTheSecret() throws IOException {
        String config = read(K8S.resolve("base/configmap.yaml"));

        assertThat(config)
            .as("""
                the mount POINTS belong in the ConfigMap - they are not sensitive, and a \
                "secret" holding the string /run/keys/x.pem is the mistake this separation \
                exists to prevent""")
            .contains("CUSTOMER_AUTH_PRIVATE_KEY_PATH: /run/keys/")
            .contains("INTERNAL_AUTH_PRIVATE_KEY_PATH: /run/keys/");

        String overlay = read(K8S.resolve("overlays/local/kustomization.yaml"));
        assertThat(overlay)
            .as("and the key FILES are generated into a Secret, by the names those paths mount")
            .contains("customer-auth-private.pem")
            .contains("internal-identity-private.pem");
    }

    @Test
    @DisplayName("values that look secret and are not stay in the ConfigMap")
    void valuesThatLookSecretAndAreNotStayInTheConfigMap() throws IOException {
        String config = read(K8S.resolve("base/configmap.yaml"));
        List<String> missing = new ArrayList<>();

        for (String key : NOT_SECRETS) {
            if (!config.contains(key + ":")) {
                missing.add(key);
            }
        }
        assertThat(missing)
            .as("""
                These LOOK like credentials to any regex and are not: a password minimum is a \
                policy number, and a client ID is an identifier whose matching _CLIENT_SECRET \
                is the credential. Moving one into the Secret would hide a published value and \
                make the Secret churn for no reason - and it would tell the next person that \
                something sensitive was there.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        assertThat(manifests())
            .as("the scan must find manifests, or every assertion above passes over an empty list")
            .hasSizeGreaterThanOrEqualTo(4);
        assertThat(read(K8S.resolve("base/configmap.yaml")).lines()
            .filter(l -> l.startsWith("  ") && l.contains(":") && !l.strip().startsWith("#"))
            .count())
            .as("the ConfigMap must actually carry configuration")
            .isGreaterThan(40);
        assertThat(NOT_SECRETS).hasSize(5);
    }

    // ---------------------------------------------------------------------------------------

    private static String read(Path p) throws IOException {
        return Files.readString(p).replace("\r\n", "\n").replace("\r", "\n");
    }

    private static List<Path> manifests() throws IOException {
        try (Stream<Path> paths = Files.walk(K8S)) {
            return paths.filter(Files::isRegularFile)
                .filter(p -> p.toString().endsWith(".yaml") || p.toString().endsWith(".yml"))
                .sorted()
                .toList();
        }
    }
}
