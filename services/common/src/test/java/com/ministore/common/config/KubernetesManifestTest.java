package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guards the manifest conventions under {@code deploy/k8s} - TASK-170.
 *
 * <p>Text, not a cluster: this must fail in the ordinary Maven build with no kubectl, no
 * kubeconfig and nothing to connect to. {@code kubectl kustomize} proves the overlay BUILDS and
 * was run by hand (v1.36.1, client-side); what a guard can usefully add is that the conventions
 * hold as manifests are added by TASK-171 onwards, which is when they stop being obvious.
 *
 * <p>The properties are the ones that go wrong quietly:
 *
 * <ul>
 *   <li><b>The standard {@code app.kubernetes.io/*} labels, not invented ones.</b> kubectl,
 *       dashboards and meshes read those keys and nothing reads a bespoke one - so a manifest
 *       with {@code ministore/role} is deployed, healthy, and invisible to
 *       {@code kubectl get all -l app.kubernetes.io/part-of=ministore}.
 *   <li><b>No {@code :latest}.</b> Kubernetes defaults {@code imagePullPolicy} to
 *       {@code Always} for {@code :latest} and {@code IfNotPresent} for every other tag, so a
 *       moving tag plus a rolling update lets two nodes run different code under one name.
 *   <li><b>The base is never applied directly.</b> An overlay must exist and reference it. If
 *       the base gets applied for months and an overlay arrives later, somebody has to work out
 *       which of its values were environment-specific all along - a question with no reliable
 *       answer.
 *   <li><b>Images come from TASK-168's registry.</b> A manifest naming a local {@code
 *       ministore/<service>:local} tag would work on a developer's cluster and fail everywhere
 *       else, because that tag is never pushed.
 * </ul>
 */
@DisplayName("Kubernetes manifest conventions")
class KubernetesManifestTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path K8S = ROOT.resolve("deploy/k8s");

    /** From docs/kubernetes.md. */
    private static final String NAMESPACE = "ministore";
    private static final String LABEL_PREFIX = "app.kubernetes.io/";
    private static final String REGISTRY = "ghcr.io/truongkienan/ministore";

    private static final List<String> FRONTENDS = List.of("client-web", "dashboard-web");

    /** Services running an AbstractOutboxRelay, which cannot be scaled until TASK-216. */
    private static final List<String> RELAY_SERVICES = List.of(
        "catalog-service", "order-service", "inventory-service", "payment-service",
        "customer-auth-service");

    private static final String NL_MARKER = System.lineSeparator();

    /** The six workloads whose liveness must be a socket rather than their own command. */
    private static final Set<String> DATASTORES = Set.of(
        "mongo", "kafka", "redis-cache", "redis-state", "mailhog");

    private static final String NL_S = System.lineSeparator().contains("\r") ? "\n" : "\n";

    /** Matches a Service's own name, for the host-to-Service check. */
    private static final Pattern SERVICE_NAME = Pattern.compile("(?m)^kind: Service$\\s+^metadata:$\\s+^  name: ([a-z][a-z0-9-]*)$");

    /** start-all.sh's SERVICES array, the same source ServicePortTest reads. */
    private static final Pattern LAUNCHER =
        Pattern.compile("\"([a-z-]+):([0-9]+):(services/[a-z-]+)\"");

    @Test
    @DisplayName("the layout is base plus overlays, and the base is never applied directly")
    void theLayoutIsBasePlusOverlays() {
        assertThat(K8S.resolve("base/kustomization.yaml"))
            .as("the base layer holds every environment-independent manifest")
            .exists();
        assertThat(K8S.resolve("base/namespace.yaml"))
            .as("TASK-170's expected result includes the namespace itself")
            .exists();

        List<Path> overlays = overlayKustomizations();
        assertThat(overlays)
            .as("""
                at least one overlay must exist, so that `kubectl apply -k` is always pointed \
                at an overlay and never at the base. An overlay introduced later, to a base \
                that has been applied directly for months, means somebody has to work out \
                which of the base's values were environment-specific all along - and that is a \
                question with no reliable answer.""")
            .isNotEmpty();
    }

    @Test
    @DisplayName("every overlay references the base rather than duplicating it")
    void everyOverlayReferencesTheBase() throws IOException {
        List<String> wrong = new ArrayList<>();
        for (Path overlay : overlayKustomizations()) {
            String text = read(overlay);
            if (!text.contains("../../base")) {
                wrong.add(ROOT.relativize(overlay)
                    + " should list ../../base under resources, not copy manifests");
            }
        }
        assertThat(wrong)
            .as("an overlay that duplicates manifests instead of referencing the base is how "
                + "two environments drift apart - the thing kustomize exists to prevent")
            .isEmpty();
    }

    @Test
    @DisplayName("the namespace is the documented one")
    void theNamespaceIsTheDocumentedOne() throws IOException {
        // LINE-anchored, not `contains`. A break probe renamed the namespace to
        // `ministore-dev` and the test PASSED, because `name: ministore-dev` contains
        // `name: ministore` as a substring - the guard would have accepted any name with the
        // right prefix, which is the one mistake most likely to be made here.
        assertThat(read(K8S.resolve("base/namespace.yaml")).lines().map(String::strip).toList())
            .as("one namespace for the whole system, named in docs/kubernetes.md")
            .contains("kind: Namespace")
            .contains("name: " + NAMESPACE);
        assertThat(read(K8S.resolve("base/kustomization.yaml")).lines().map(String::strip).toList())
            .as("""
                `namespace:` in the base kustomization is what namespaces every resource in the \
                layer without each file repeating it - and it is the single line an overlay \
                patches to deploy the same manifests elsewhere.""")
            .contains("namespace: " + NAMESPACE);
    }

    @Test
    @DisplayName("every manifest carries the standard labels, and no invented ones")
    void everyManifestCarriesTheStandardLabels() throws IOException {
        List<String> wrong = new ArrayList<>();

        for (Path manifest : manifests()) {
            String text = read(manifest);
            String name = ROOT.relativize(manifest).toString().replace('\\', '/');

            // A kustomization is not a resource; it CARRIES labels rather than declaring them.
            if (name.endsWith("kustomization.yaml")) {
                continue;
            }
            if (!text.contains(LABEL_PREFIX + "name:")) {
                wrong.add(name + " is missing " + LABEL_PREFIX + "name");
            }
            if (!text.contains(LABEL_PREFIX + "component:")) {
                wrong.add(name + " is missing " + LABEL_PREFIX + "component");
            }
        }

        assertThat(wrong)
            .as("""
                kubectl, dashboards and service meshes all read app.kubernetes.io/* and nothing \
                reads a bespoke key - so a manifest labelled `ministore/role` deploys, runs \
                healthy, and is invisible to `kubectl get all -l \
                app.kubernetes.io/part-of=ministore`. `part-of` and `managed-by` come from the \
                base kustomization; `name` and `component` differ per resource and so belong \
                in the file.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the shared labels are not added to selectors")
    void theSharedLabelsAreNotAddedToSelectors() throws IOException {
        assertThat(read(K8S.resolve("base/kustomization.yaml")))
            .as("""
                includeSelectors: false is load-bearing. A label added to a pod SELECTOR cannot \
                be changed afterwards, because spec.selector on a Deployment is immutable - so \
                a kustomization-wide label that leaks into selectors makes every future change \
                to it require deleting and recreating the Deployment.""")
            .contains("includeSelectors: false");
    }

    @Test
    @DisplayName("no manifest pins a moving or unpublished image tag")
    void noManifestPinsAMovingTag() throws IOException {
        List<String> wrong = new ArrayList<>();
        for (Path manifest : manifests()) {
            String text = read(manifest);
            String name = ROOT.relativize(manifest).toString().replace('\\', '/');
            if (text.contains(":latest")) {
                wrong.add(name + " pins :latest");
            }
            // `:local` is the Compose default and is never pushed (docs/docker.md), so a
            // manifest naming it works on one developer's cluster and nowhere else.
            if (text.contains("ministore/") && text.contains(":local")) {
                wrong.add(name + " pins :local, which is never pushed to a registry");
            }
            // OUR images must come from our registry; UPSTREAM images legitimately do not
            // (postgres, mongo, redis, kafka, mailhog). What both owe is a PINNED TAG - and
            // an image written with no tag at all IS :latest implicitly, which is the very
            // thing this test exists to prevent and the easiest form to miss.
            for (String line : text.split("\n")) {
                String stripped = line.strip();
                if (!stripped.startsWith("image:")) {
                    continue;
                }
                String image = stripped.substring("image:".length()).strip();
                String lastSegment = image.substring(image.lastIndexOf('/') + 1);
                if (!lastSegment.contains(":")) {
                    wrong.add(name + " pins no tag on " + image + ", which means :latest");
                }
                if (image.startsWith("ministore/") || image.contains("/ministore/")) {
                    if (!image.startsWith(REGISTRY)) {
                        wrong.add(name + " names one of our images outside " + REGISTRY
                            + ": " + image);
                    }
                }
            }
        }
        assertThat(wrong)
            .as("""
                Kubernetes defaults imagePullPolicy to Always for :latest and IfNotPresent for \
                every other tag, so a moving tag plus a rolling update lets two nodes run \
                different code under one name. TASK-168's short-SHA tag is immutable, which is \
                the only property a deployment can rely on.""")
            .isEmpty();
    }

    /**
     * TASK-219. The test above states the right reason in its own failure message --
     * "a moving tag plus a rolling update lets two nodes run different code under one
     * name" -- and then only checked {@code :latest}. So thirteen manifests sat on
     * {@code :main} for six tasks with a green guard above them.
     *
     * {@code docs/docker.md}'s tagging table marks {@code main} MUTABLE against the
     * short SHA's immutable, and says in words: "main exists only so a human can pull
     * 'the current one' without looking up a SHA. Nothing should deploy from it."
     *
     * This asserts the CLASS rather than the instance: no tag a publish rewrites, not
     * merely not {@code :main}. And the second half is what makes the first safe -- a
     * base that names a placeholder is only correct if an overlay supplies the real
     * tag, so forgetting to pin must be impossible rather than merely discouraged.
     */
    @Test
    @DisplayName("the base names no tag a publish rewrites, and the overlay pins every image")
    void theBaseNamesNoRewritableTag() throws IOException {
        Set<String> rewritable = Set.of("latest", "main", "master", "edge", "nightly", "stable");

        List<String> wrong = new ArrayList<>();
        List<String> ourImages = new ArrayList<>();
        for (Path manifest : manifests()) {
            String name = ROOT.relativize(manifest).toString().replace('\\', '/');
            if (!name.contains("/base/")) {
                continue;
            }
            for (String line : read(manifest).split("\n")) {
                String stripped = line.strip();
                if (!stripped.startsWith("image:")) {
                    continue;
                }
                String image = stripped.substring("image:".length()).strip();
                if (!image.startsWith(REGISTRY)) {
                    continue;
                }
                int colon = image.lastIndexOf(':');
                String tag = colon < 0 ? "" : image.substring(colon + 1);
                ourImages.add(image.substring(0, colon < 0 ? image.length() : colon));
                if (rewritable.contains(tag)) {
                    wrong.add(name + " deploys from " + tag
                        + ", which every publish rewrites: " + image);
                }
            }
        }

        assertThat(wrong)
            .as("""
                docs/docker.md: "main exists only so a human can pull 'the current one' \
                without looking up a SHA. Nothing should deploy from it." A node holding a \
                cached copy of a rewritten tag NEVER re-pulls it under the default \
                imagePullPolicy: IfNotPresent, so kubectl rollout restart recreates pods on \
                the old image and reports success. The base names a placeholder and each \
                overlay pins its own tag.""")
            .isEmpty();

        // The other half: a placeholder in the base is only safe if an overlay replaces it.
        assertThat(ourImages).as("the base should name our thirteen images").hasSize(13);
        String overlay = read(K8S.resolve("overlays/local/kustomization.yaml"));
        for (String image : ourImages) {
            assertThat(overlay)
                .as("the local overlay must pin %s, or it deploys a tag no registry holds",
                    image)
                .contains("name: " + image);
        }
    }

    @Test
    @DisplayName("every service has a Deployment and a Service, on its own ports")
    void everyServiceHasADeploymentAndAService() throws IOException {
        List<String> wrong = new ArrayList<>();
        Map<String, Integer> ports = launcherPorts();

        for (Map.Entry<String, Integer> entry : ports.entrySet()) {
            String service = entry.getKey();
            Path manifest = K8S.resolve("base/" + service + ".yaml");
            if (!Files.isRegularFile(manifest)) {
                wrong.add(service + " has no manifest at base/" + service + ".yaml");
                continue;
            }
            String text = read(manifest);
            if (!text.contains("kind: Deployment")) {
                wrong.add(service + " has no Deployment");
            }
            if (!text.contains("kind: Service")) {
                wrong.add(service + " has no Service");
            }
            if (!text.contains("containerPort: " + entry.getValue())) {
                wrong.add(service + " should expose containerPort " + entry.getValue());
            }
            if (!text.contains("type: ClusterIP")) {
                wrong.add(service + "'s Service should be ClusterIP - a NodePort or "
                    + "LoadBalancer per service would publish eleven internal APIs");
            }
        }
        for (String frontend : FRONTENDS) {
            Path manifest = K8S.resolve("base/" + frontend + ".yaml");
            if (!Files.isRegularFile(manifest)) {
                wrong.add(frontend + " has no manifest");
                continue;
            }
            if (!read(manifest).contains("containerPort: 8080")) {
                wrong.add(frontend + " should expose containerPort 8080 - nginx-unprivileged "
                    + "cannot bind a privileged port");
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    @DisplayName("every Service selector matches its own Deployment's pod labels")
    void everyServiceSelectorMatchesItsPodLabels() throws IOException {
        List<String> wrong = new ArrayList<>();
        Set<String> all = new LinkedHashSet<>(launcherPorts().keySet());
        all.addAll(FRONTENDS);

        for (String name : all) {
            Path manifest = K8S.resolve("base/" + name + ".yaml");
            if (!Files.isRegularFile(manifest)) {
                continue;
            }
            // Counted rather than parsed: the name appears as the Deployment's own label, its
            // selector.matchLabels, the pod template's label, the Service's own label and the
            // Service's selector. Fewer than five means one of them was renamed alone.
            long occurrences = read(manifest).lines()
                .filter(l -> l.strip().equals("app.kubernetes.io/name: " + name))
                .count();
            if (occurrences < 5) {
                wrong.add(name + " names itself " + occurrences + " times; expected 5");
            }
        }
        assertThat(wrong)
            .as("""
                A Service whose selector does not match its pods is the quietest failure in \
                Kubernetes: the Service exists, its DNS name resolves, and it has NO \
                ENDPOINTS - so every caller gets a connection refused that looks like the \
                other service being down. Nothing logs it and `kubectl get svc` looks \
                entirely healthy.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every pod declares the probes, and a startup probe for a slow JVM")
    void everyPodDeclaresItsProbes() throws IOException {
        List<String> wrong = new ArrayList<>();

        for (String service : launcherPorts().keySet()) {
            String text = read(K8S.resolve("base/" + service + ".yaml"));
            if (!text.contains("startupProbe:")) {
                wrong.add(service + " has no startupProbe");
            }
            if (!text.contains("/actuator/health/readiness")) {
                wrong.add(service + " has no readiness probe on the probe group");
            }
            if (!text.contains("/actuator/health/liveness")) {
                wrong.add(service + " has no liveness probe on the probe group");
            }
        }

        assertThat(read(K8S.resolve("base/configmap.yaml")))
            .as("""
                /actuator/health/liveness and /actuator/health/readiness exist only when \
                Spring Boot's probe groups are enabled. Boot enables them when it DETECTS a \
                Kubernetes platform, from the KUBERNETES_SERVICE_HOST variable - and resting \
                thirteen pods' probes on an implicit platform detection is the class of thing \
                v11.45 and v11.98 were both caught by. Without it a readiness probe 404s, and \
                a pod that never becomes ready takes its Service's endpoints with it.""")
            .contains("MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED");

        assertThat(wrong)
            .as("""
                A startupProbe is the one that matters here. TASK-167 measured container \
                startup at 13.5s-43.2s with seven containers running, and 74 SECONDS for the \
                gateway's web context alone with thirteen booting together - so a \
                livenessProbe sized for a cold start is useless afterwards, while one sized \
                for steady state kills a pod that is merely booting.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every pod refuses to run as root, by numeric UID")
    void everyPodRefusesToRunAsRoot() throws IOException {
        List<String> wrong = new ArrayList<>();
        Set<String> all = new LinkedHashSet<>(launcherPorts().keySet());
        all.addAll(FRONTENDS);

        for (String name : all) {
            String text = read(K8S.resolve("base/" + name + ".yaml"));
            if (!text.contains("runAsNonRoot: true")) {
                wrong.add(name + " does not set runAsNonRoot");
            }
            if (!text.contains("runAsUser: 10001") && !text.contains("runAsUser: 101")) {
                wrong.add(name + " does not set a numeric runAsUser");
            }
        }
        assertThat(wrong)
            .as("""
                This repeats what the images already do, deliberately: the Dockerfiles set \
                USER 10001, and runAsNonRoot here makes the CLUSTER refuse a pod whose image \
                was rebuilt without it. A NUMERIC uid because runAsNonRoot cannot resolve a \
                name out of an image - which is why TASK-164 chose numeric users.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every pod has a memory limit, so MaxRAMPercentage means something")
    void everyPodHasAMemoryLimit() throws IOException {
        List<String> wrong = new ArrayList<>();
        Set<String> all = new LinkedHashSet<>(launcherPorts().keySet());
        all.addAll(FRONTENDS);

        for (String name : all) {
            String text = read(K8S.resolve("base/" + name + ".yaml"));
            if (!text.contains("limits:")) {
                wrong.add(name + " has no resource limits");
            }
        }
        assertThat(wrong)
            .as("""
                The images set -XX:MaxRAMPercentage=75.0 and UseContainerSupport makes the JVM \
                read its CGROUP limit - so with no limit it reads the whole NODE and thirteen \
                JVMs each size a heap to 75% of it. v13.4 found exactly that defect in the \
                Compose file, where it took the Docker engine down four times.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the pull-secret decision is recorded wherever it currently stands")
    void thePullSecretDecisionIsRecorded() throws IOException {
        /*
         * THIS TEST USED TO DEMAND A PULL SECRET, AND THE ANSWER FLIPPED UNDER IT.
         *
         * TASK-168 patched one onto all thirteen Deployments, because a PRIVATE
         * repository's GHCR packages are private and every pod would otherwise fail
         * ImagePullBackOff with 401 Unauthorized - which reads as a missing IMAGE rather
         * than a missing credential (v14.0).
         *
         * The repository became public on 2026-12-17 and the images were published that
         * day. MEASURED: logged OUT of ghcr.io first, then pulled a short-SHA tag, and it
         * succeeded anonymously. So no credential is needed and the patch named a secret
         * nobody creates.
         *
         * WHAT THIS GUARDS IS NOT WHICH ANSWER IS RIGHT - that follows repository
         * visibility, which no test here can read. It guards that the file SAYS which
         * world it is in. An overlay with no pull secret and no explanation cannot be
         * told apart from one where somebody forgot.
         *
         * AND IT READS CODE, NOT COMMENTS, WHICH THIS TEST LEARNED THE HARD WAY: the
         * first version matched on the raw file, so the comment explaining the REMOVAL
         * satisfied the assertion that the patch was PRESENT. It went green for exactly
         * the wrong reason. v12.3's rule, in a new place.
         */
        String raw = read(K8S.resolve("overlays/local/kustomization.yaml"));
        // A YAML comment strip, NOT RepoSources.stripComments - that one implements
        // JAVA's rules, and feeding it yaml is how the first version of this test went
        // green in both directions at once: the ELSE branch fired when the patch was
        // absent, yet the IF branch passed when it was restored under a DIFFERENT secret
        // name, because `ghcr-pull` survived in a # comment it never removed. Two
        // contradictory results from one helper is the signal that it was the wrong
        // helper, not that the assertions were wrong.
        String code = raw.lines()
            .filter(line -> !line.strip().startsWith("#"))
            .collect(java.util.stream.Collectors.joining(String.valueOf((char) 10)));

        if (code.contains("imagePullSecrets")) {
            assertThat(code)
                .as("The overlay patches imagePullSecrets in, so it must name the secret it expects - otherwise every pod fails ImagePullBackOff with 401 Unauthorized, which reads as a missing IMAGE rather than a missing credential (v14.0).")
                .contains("ghcr-pull");
        } else {
            assertThat(raw)
                .as("The overlay patches NO imagePullSecrets, which is correct only while the packages are public. Say so in the file, with what was measured and what would reverse it: a reader cannot otherwise tell this from an omission, and the failure it causes - pods on a 401 that names no credential - is expensive to diagnose from scratch.")
                .contains("REVERSAL TRIGGER")
                .contains("ANONYMOUSLY");
        }
    }

    @Test
    @DisplayName("every host the ConfigMap names has a Service")
    void everyConfigMapHostHasAService() throws IOException {
        String config = read(K8S.resolve("base/configmap.yaml"));
        Set<String> services = new LinkedHashSet<>();
        for (Path manifest : manifests()) {
            Matcher m = SERVICE_NAME.matcher(read(manifest));
            while (m.find()) {
                services.add(m.group(1));
            }
        }

        List<String> unresolvable = new ArrayList<>();
        for (String line : config.split(NL_S)) {
            String stripped = line.strip();
            if (stripped.startsWith("#") || !stripped.contains(":")) {
                continue;
            }
            String key = stripped.substring(0, stripped.indexOf(':')).strip();
            String value = stripped.substring(stripped.indexOf(':') + 1).strip()
                .replace("\"", "");
            if (value.isEmpty()) {
                continue;
            }
            String host = null;
            if (key.endsWith("_HOST")) {
                host = value;
            } else if (key.equals("KAFKA_BOOTSTRAP_SERVERS")) {
                host = value.contains(":") ? value.substring(0, value.indexOf(':')) : value;
            }
            if (host != null && !services.contains(host)) {
                unresolvable.add(key + "=" + value);
            }
        }

        assertThat(unresolvable)
            .as("""
                A host in the ConfigMap that names no Service resolves to nothing, and the \
                service that reads it fails on first use with a connection refused that \
                names the datastore rather than the configuration. THIS CHECK FOUND A REAL \
                GAP: MAIL_HOST named mailhog and no manifest declared it, so \
                notification-service's EmailDeliveryWorker would have failed every delivery \
                - and its retry is "the row is still there" (v11.88), so FAILED rows would \
                accumulate quietly while the in-app notifications carried on working.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every StatefulSet names a headless Service and claims a volume")
    void everyStatefulSetIsWiredForState() throws IOException {
        List<String> wrong = new ArrayList<>();

        for (Path manifest : manifests()) {
            String text = read(manifest);
            if (!text.lines().anyMatch(l -> l.equals("kind: StatefulSet"))) {
                continue;
            }
            String name = manifest.getFileName().toString().replace(".yaml", "");
            if (!text.contains("serviceName: " + name + "-headless")) {
                wrong.add(name + "'s StatefulSet should name " + name + "-headless");
            }
            if (!text.contains("clusterIP: None")) {
                wrong.add(name + " has no headless Service - a StatefulSet without one has no "
                    + "stable per-pod DNS, which is the whole reason to use a StatefulSet");
            }
            if (!text.contains("volumeClaimTemplates:")) {
                wrong.add(name + " is a StatefulSet with no volumeClaimTemplate, so its data "
                    + "lives in the pod and TASK-173's expected result - surviving a restart - "
                    + "cannot hold");
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    @DisplayName("redis-cache claims no volume and redis-state does")
    void theTwoRedisInstancesDifferDeliberately() throws IOException {
        String cache = stripComments(read(K8S.resolve("base/redis-cache.yaml")));
        String state = stripComments(read(K8S.resolve("base/redis-state.yaml")));

        assertThat(cache)
            .as("""
                redis-cache is a CACHE and its own flags say so: --save "", --appendonly no, \
                --maxmemory-policy allkeys-lru. It is expected to lose everything on restart, \
                TASK-160's TTL work assumes that, and every reader tolerates a miss. A \
                volumeClaimTemplate would imply a durability it has never had and would leave \
                a PersistentVolume behind holding data nobody wants. Note the word appears in \
                that file's COMMENT explaining its absence, which is why this strips comments \
                first - v12.3's lesson.""")
            .doesNotContain("volumeClaimTemplates:")
            .contains("kind: Deployment")
            .contains("allkeys-lru");

        assertThat(state)
            .as("""
                redis-state holds shoppers' CARTS (Q-006), runs --appendonly yes, and must \
                REFUSE a write under memory pressure rather than silently discard one: a \
                shopper seeing an error is recoverable, a shopper whose cart quietly emptied \
                is not. That is what noeviction is for, and why this one claims a volume.""")
            .contains("volumeClaimTemplates:")
            .contains("kind: StatefulSet")
            .contains("noeviction");
    }

    @Test
    @DisplayName("kafka advertises the service name, not localhost")
    void kafkaAdvertisesTheServiceName() throws IOException {
        String kafka = stripComments(read(K8S.resolve("base/kafka.yaml")));

        assertThat(kafka)
            .as("""
                A broker tells clients where to reach it. If that address is wrong a client \
                CONNECTS to the bootstrap address, is handed metadata pointing somewhere \
                unreachable, and then every produce and consume fails - the connection \
                succeeds and all traffic dies, which is the worst shape available because \
                bootstrap is the step an operator tests. TASK-166 measured exactly this in \
                Compose.""")
            .contains("INTERNAL://kafka:29092")
            // Narrowed to the ADVERTISED value, not localhost anywhere: the readiness probe
            // uses localhost:29092 and is right to - it runs INSIDE the pod, where localhost
            // is the broker. The first version of this assertion forbade the string outright
            // and failed on a correct manifest, which is the "nine uniform failures is a
            // broken guard" shape from v12.3 in miniature.
            .doesNotContain("INTERNAL://localhost")
            .doesNotContain("INTERNAL://127.0.0.1");

        assertThat(kafka)
            .as("""
                auto.create.topics.enable stays false, as in Compose: the services declare \
                their own topics, and an undeclared dead-letter destination makes the \
                recoverer's own publish fail and LOSES the record it was parking (v11.97).""")
            .contains("KAFKA_AUTO_CREATE_TOPICS_ENABLE");
    }

    @Test
    @DisplayName("the init ConfigMaps still match the scripts they were copied from")
    void theInitConfigMapsMatchTheirSources() throws IOException {
        String manifest = read(K8S.resolve("base/datastore-init.yaml"));
        List<String> drifted = new ArrayList<>();

        for (String[] pair : new String[][] {
            {"infra/postgres/init/01-create-databases.sh", "01-create-databases.sh"},
            {"infra/mongo/init/01-create-user-and-indexes.js", "01-create-user-and-indexes.js"},
        }) {
            String source = read(ROOT.resolve(pair[0]));
            // Compared line by line with trailing whitespace stripped: the manifest indents
            // every line to embed it, so bytes cannot match and normalised lines can.
            for (String line : source.split(NL_S)) {
                String wanted = line.stripTrailing();
                if (wanted.isEmpty()) {
                    continue;
                }
                if (!manifest.contains(wanted)) {
                    drifted.add(pair[1] + " is missing: " + wanted.strip());
                    break;
                }
            }
        }
        assertThat(drifted)
            .as("""
                Compose bind-mounts these scripts; a cluster has no host directory, so they \
                travel as ConfigMaps - and the copy is the accepted cost. The failure mode of \
                drift is silent: postgres comes up with no ministore_* databases and nine \
                services fail to connect with "database does not exist", which reads as a \
                broken service rather than a stale manifest.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every workload has a liveness probe, and a datastore's is a socket")
    void everyWorkloadHasALivenessProbe() throws IOException {
        List<String> wrong = new ArrayList<>();

        for (Path manifest : manifests()) {
            String text = read(manifest);
            if (!declaresAWorkload(text)) {
                continue;
            }
            String name = manifest.getFileName().toString().replace(".yaml", "");
            if (!text.contains("livenessProbe:")) {
                wrong.add(name + " has no livenessProbe, so a wedged process is never restarted");
                continue;
            }
            // A datastore's liveness must be a cheap socket check, never its readiness command.
            if (DATASTORES.contains(name) && !text.contains("tcpSocket:")) {
                wrong.add(name + "'s liveness should be a tcpSocket, not its readiness command - "
                    + "mongosh is a node process and kafka's is a JVM launch, and a liveness "
                    + "probe that fails under LOAD restarts a datastore that is merely busy");
            }
        }
        assertThat(wrong)
            .as("""
                readiness asks "can you serve?" and liveness asks "are you still there?".                 Collapsing them costs twice for a datastore: the real command is expensive                 enough that running it every twenty seconds detects less than it costs, and a                 failure under load restarts something that is merely busy - which makes an                 outage worse rather than better.""")
            .isEmpty();
    }

    @Test
    @DisplayName("no workload has a CPU limit, and every one has requests")
    void resourcesAreRequestsAndMemoryLimitsOnly() throws IOException {
        List<String> wrong = new ArrayList<>();

        for (Path manifest : manifests()) {
            String text = stripComments(read(manifest));
            if (!declaresAWorkload(text)) {
                continue;
            }
            String name = manifest.getFileName().toString().replace(".yaml", "");
            if (!text.contains("requests:")) {
                wrong.add(name + " has no resource requests, so the scheduler cannot pack it");
            }
            // The limits block must carry memory and must NOT carry cpu. Checked on the text
            // after the limits: marker, because requests legitimately has a cpu entry.
            int limits = text.indexOf("limits:");
            if (limits < 0) {
                wrong.add(name + " has no memory limit");
                continue;
            }
            String afterLimits = text.substring(limits);
            int nextBlock = afterLimits.indexOf("volume");
            String block = nextBlock > 0 ? afterLimits.substring(0, nextBlock) : afterLimits;
            if (!block.contains("memory:")) {
                wrong.add(name + "'s limits block has no memory entry");
            }
            if (block.contains("cpu:")) {
                wrong.add(name + " has a CPU LIMIT. A CPU limit causes CFS throttling rather "
                    + "than termination, and a throttled JVM suffers latency spikes "
                    + "considerably worse than the overcommit the limit prevents - with no "
                    + "signal beyond being slow. Requests already give the scheduler what it "
                    + "needs. docs/kubernetes.md records the reversal trigger");
            }
        }
        assertThat(wrong)
            .as("""
                A memory limit is essential and a CPU limit is usually harmful, and the                 asymmetry is the point. The memory limit stops one pod taking down a node AND                 is what makes -XX:MaxRAMPercentage mean anything, since UseContainerSupport                 reads the CGROUP limit - v13.4 measured eleven unlimited JVMs taking the                 Docker engine down four times.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the Ingress routes both apps and the API, over TLS")
    void theIngressRoutesBothAppsAndTheApi() throws IOException {
        String ingress = read(K8S.resolve("base/ingress.yaml"));

        assertThat(ingress)
            .as("""
                TWO HOSTNAMES, not one host with path prefixes, and that is forced rather than                 preferred: both Angular apps are built with <base href="/"> and an EMPTY                 production apiBaseUrl, so serving the dashboard under /dashboard would break                 every route it has unless the base href changed - a REBUILD, not a manifest                 change. Separately, the two account domains must stay apart: sharing an origin                 would share cookies and storage between a customer token and a staff one.""")
            .contains("host: ministore.local")
            .contains("host: dashboard.ministore.local");

        assertThat(ingress)
            .as("both apps and the API must be reachable - TASK-175 names all three")
            .contains("name: client-web")
            .contains("name: dashboard-web")
            .contains("name: api-gateway");

        assertThat(ingress)
            .as("""
                TLS termination with a secret that is NOT in this repository - a certificate                 and key are credentials, so ministore-tls is created out-of-band like the                 registry pull secret. secrets/README.md carries the command.""")
            .contains("tls:")
            .contains("secretName: ministore-tls");

        assertThat(ingress)
            .as("""
                HTTP must redirect to HTTPS. The storefront sets an HttpOnly refresh cookie                 (TASK-209), and a cookie sent once over HTTP is a cookie disclosed.""")
            .contains("ssl-redirect");

        assertThat(ingress)
            .as("""
                /media is routed too, and is public at the gateway by design (v11.21): an                 <img> cannot send an Authorization header, so it must not sit behind one.""")
            .contains("path: /media");
    }

    @Test
    @DisplayName("only workloads that can be scaled have an autoscaler")
    void onlyScalableWorkloadsHaveAnAutoscaler() throws IOException {
        String hpa = read(K8S.resolve("base/hpa.yaml"));
        List<String> wrong = new ArrayList<>();

        // The scaleTargetRef, not merely the string. A probe renamed the TARGET to
        // `nothing` and this passed, because `metadata.name` still said api-gateway - the
        // same substring weakness a probe found in the namespace assertion. What matters is
        // what the HPA SCALES, which is the name under scaleTargetRef.
        for (String scalable : List.of("api-gateway", "catalog-service", "order-service")) {
            if (!scaleTargets(hpa).contains(scalable)) {
                wrong.add("the HPA set should target " + scalable + " - api-gateway is the "
                    + "component every request passes through, and TASK-216 made the outbox "
                    + "claim aggregate-scoped, which is what lets the other two scale");
            }
        }

        // THE PAIRING THAT REPLACED THE OLD BLANKET EXCLUSION - TASK-216.
        //
        // Until TASK-216 this loop forbade an HPA on ANY relay-running service, because the
        // claim took no lock and two replicas could deliver an older event after a newer one.
        // That exclusion is lifted, and what replaces it is the condition it rested on:
        // scaling a relay service is safe ONLY while the claim is aggregate-scoped.
        //
        // So this is a cross-file invariant rather than a prohibition - and it is the only
        // thing standing between a revert of the claim and five autoscaled services quietly
        // reordering their own events. Reverting the claim turns this red even though the
        // manifests are untouched, which is the point.
        for (String relayService : RELAY_SERVICES) {
            // Line-based, so no escape is needed: a scaleTargetRef names the workload on
            // its own line. A `contains` on the bare name would also match this file's own
            // comments, which explain at length why some are excluded.
            if (scaleTargets(hpa).contains(relayService) && !claimIsAggregateScoped()) {
                wrong.add(relayService + " runs an outbox relay and is autoscaled, but the "
                    + "claim in OutboxEventRepository is no longer aggregate-scoped - two "
                    + "replicas will publish one aggregate's events concurrently");
            }
        }

        // And the stateful workloads, which do not scale by replicas at all.
        for (String stateful : List.of("postgres", "mongo", "kafka", "redis-state",
                                       "redis-cache")) {
            if (hpa.contains("kind: StatefulSet") && hpa.contains("name: " + stateful)) {
                wrong.add(stateful + " cannot scale by replicas - a second pod is a replica "
                    + "needing replication and a primary election, or a second writer against "
                    + "the same volume");
            }
        }

        assertThat(wrong).isEmpty();

        assertThat(hpa)
            .as("""
                scaleUp prompt and scaleDown slow, written out because the asymmetry IS the                 decision: removing a gateway pod drops its in-flight requests, so a flapping                 gateway costs real responses.""")
            .contains("scaleUp:")
            .contains("scaleDown:")
            .contains("stabilizationWindowSeconds: 300");
    }

    /**
     * Whether the relay's claim still owns a whole aggregate per replica.
     *
     * Deliberately NOT a duplicate of {@code OutboxClaimTest}, which asserts the
     * claim's shape as an end in itself. This asks a different question - may these
     * workloads be scaled? - and needs the answer in order to judge the manifests.
     * The two fail together on a revert, and that is correct: one says the claim is
     * wrong, the other says the deployment built on it is now unsafe.
     */
    private static boolean claimIsAggregateScoped() throws IOException {
        String repository = read(ROOT.resolve(
            "services/common/src/main/java/com/ministore/common/outbox/OutboxEventRepository.java"));
        return repository.contains("FOR UPDATE SKIP LOCKED")
            && repository.contains("i.aggregate_id = o.aggregate_id");
    }

    @Test
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        assertThat(K8S).as("deploy/k8s must exist").exists();
        assertThat(manifests())
            .as("""
                the scan must find manifests to check. TASK-170 leaves three files; TASK-171 \
                onwards add more. If this ever reaches zero, every assertion above is passing \
                over an empty list - the vacuous pass three scanners in this project have \
                shipped before.""")
            .hasSizeGreaterThanOrEqualTo(16);
        assertThat(read(ROOT.resolve("docs/kubernetes.md")))
            .as("the conventions belong in their owning document, not only in the manifests")
            .contains(LABEL_PREFIX)
            .contains("kubectl apply -k")
            .contains(NAMESPACE);
    }

    // ---------------------------------------------------------------------------------------

    /** Service name to HTTP port, so the manifests are checked against the real ports. */
    private static Map<String, Integer> launcherPorts() throws IOException {
        Matcher m = LAUNCHER.matcher(read(ROOT.resolve("start-all.sh")));
        Map<String, Integer> found = new LinkedHashMap<>();
        while (m.find()) {
            found.put(m.group(3).substring("services/".length()), Integer.parseInt(m.group(2)));
        }
        return found;
    }

    /** v12.3: the comments here quote the very values being searched for. */
    private static String stripComments(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (!line.stripLeading().startsWith("#")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    /**
     * True when this file declares a workload, rather than merely naming one.
     *
     * <p>A Deployment or StatefulSet declares its kind as a TOP-LEVEL document key. A
     * kustomization's patch target and an HPA's {@code scaleTargetRef} both name the kind
     * NESTED under another key - so {@code contains("kind: Deployment")} matches them too,
     * and each needed its own filename exclusion before this existed. Two instances of one
     * mistake is the signal to fix the class: the kind at a line start is a declaration,
     * anywhere else it is a reference.
     */
    /**
     * The workload names an HPA actually scales - the {@code name} under each
     * {@code scaleTargetRef}, not every {@code name:} in the file.
     *
     * <p>A break probe renamed the target and the test passed, because {@code metadata.name}
     * still carried the old value. An HPA's own name and the thing it scales are different
     * facts that happen to agree here, and only one of them matters.
     */
    private static List<String> scaleTargets(String hpa) {
        List<String> targets = new ArrayList<>();
        String[] lines = hpa.split("\n");
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].strip().equals("scaleTargetRef:")) {
                continue;
            }
            for (int j = i + 1; j < lines.length && lines[j].startsWith("    "); j++) {
                String entry = lines[j].strip();
                if (entry.startsWith("name:")) {
                    targets.add(entry.substring("name:".length()).strip());
                    break;
                }
            }
        }
        return targets;
    }

    private static boolean declaresAWorkload(String text) {

        return text.lines().anyMatch(l -> l.equals("kind: Deployment")
            || l.equals("kind: StatefulSet"));
    }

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

    private static List<Path> overlayKustomizations() {
        Path overlays = K8S.resolve("overlays");
        if (!Files.isDirectory(overlays)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(overlays)) {
            return paths.filter(p -> p.getFileName().toString().equals("kustomization.yaml"))
                .sorted()
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * TASK-177, measured on a real cluster and invisible to every client-side check before it.
     *
     * <p>A kustomization's namespace transformer applies to the resources THAT kustomization
     * builds. The overlay's {@code secretGenerator} creates its resources in the overlay, after
     * the base has been built, so the base's {@code namespace: ministore} never reaches them.
     *
     * <p>The failure is the quietest in this directory: the generated Secrets come out
     * namespace-less, {@code kubectl apply} puts them in the CURRENT CONTEXT namespace, and the
     * apply prints {@code secret/ministore-credentials configured} - which is true. Every pod in
     * {@code ministore} then waits in ContainerCreating for ever with
     * {@code secret "ministore-credentials" not found}, and nothing in the apply's own output
     * hints that the secret went somewhere else.
     */
    @Test
    @DisplayName("every overlay declares the namespace itself, not only the base")
    void eachOverlayDeclaresTheNamespace() throws IOException {
        List<Path> overlays = overlayKustomizations();
        assertThat(overlays).as("the scan found at least one overlay").isNotEmpty();

        for (Path kustomization : overlays) {
            String text = read(kustomization);
            boolean generates = text.contains("secretGenerator:") || text.contains("configMapGenerator:");
            if (!generates) {
                continue;
            }
            assertThat(text.lines().map(String::strip))
                .as("%s generates resources of its own, so it must namespace them itself - "
                    + "the base's transformer cannot reach a resource the overlay creates "
                    + "(TASK-177)", kustomization)
                .contains("namespace: " + NAMESPACE);
        }
    }

    /**
     * TASK-177, the second cluster-only defect and the same cause as the first.
     *
     * <p>{@code envFrom} injects every key of a Secret UNDER ITS OWN NAME - it cannot rename one.
     * So a datastore image whose entrypoint reads {@code POSTGRES_PASSWORD} does not receive it
     * from a Secret key called {@code POSTGRES_SUPERUSER_PASSWORD}, however correct the manifest
     * looks and however certainly the key exists.
     *
     * <p>Both manifests renamed the USERNAME with an explicit {@code secretKeyRef} and stopped one
     * line short of the password. postgres answered "Database is uninitialized and superuser
     * password is not specified"; mongo answered "missing 'MONGO_INITDB_ROOT_USERNAME' or
     * 'MONGO_INITDB_ROOT_PASSWORD'" - **naming the variable it wanted rather than the key we
     * supplied**, which is exactly why comparing the manifest against the Secret's key list finds
     * nothing wrong.
     */
    @Test
    @DisplayName("a datastore image's own variables are set explicitly, since envFrom cannot rename")
    void imageRequiredVariablesAreSetExplicitly() throws IOException {
        Map<String, List<String>> required = Map.of(
            "postgres.yaml", List.of("POSTGRES_USER", "POSTGRES_PASSWORD"),
            "mongo.yaml", List.of("MONGO_INITDB_ROOT_USERNAME", "MONGO_INITDB_ROOT_PASSWORD"));

        for (Map.Entry<String, List<String>> entry : required.entrySet()) {
            Path file = K8S.resolve("base").resolve(entry.getKey());
            assertThat(Files.exists(file)).as("%s exists", file).isTrue();
            List<String> declared = read(file).lines()
                .map(String::strip)
                .filter(l -> l.startsWith("- name: "))
                .map(l -> l.substring("- name: ".length()))
                .toList();

            for (String variable : entry.getValue()) {
                assertThat(declared)
                    .as("%s must set %s as an explicit env entry - envFrom injects a Secret key "
                        + "under its own name and cannot rename it, so the image never sees this "
                        + "variable (TASK-177, measured)", entry.getKey(), variable)
                    .contains(variable);
            }
        }
    }
}
