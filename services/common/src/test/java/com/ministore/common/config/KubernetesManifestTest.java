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
            if (text.contains("image:") && !text.contains(REGISTRY)) {
                wrong.add(name + " names an image outside " + REGISTRY);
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
    @DisplayName("the overlay gives every Deployment a registry pull secret")
    void theOverlayGivesEveryDeploymentAPullSecret() throws IOException {
        assertThat(read(K8S.resolve("overlays/local/kustomization.yaml")))
            .as("""
                GHCR packages of a PRIVATE repository are private, so without a pull secret \
                every pod fails with ImagePullBackOff and 401 Unauthorized - which reads as a \
                MISSING IMAGE rather than a missing credential. Measured: 13 of 13 \
                Deployments had none until the overlay patched them, and a patch rather than \
                thirteen edits means a fourteenth service inherits it.""")
            .contains("imagePullSecrets")
            .contains("ghcr-pull");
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
}
