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
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        assertThat(K8S).as("deploy/k8s must exist").exists();
        assertThat(manifests())
            .as("""
                the scan must find manifests to check. TASK-170 leaves three files; TASK-171 \
                onwards add more. If this ever reaches zero, every assertion above is passing \
                over an empty list - the vacuous pass three scanners in this project have \
                shipped before.""")
            .hasSizeGreaterThanOrEqualTo(3);
        assertThat(read(ROOT.resolve("docs/kubernetes.md")))
            .as("the conventions belong in their owning document, not only in the manifests")
            .contains(LABEL_PREFIX)
            .contains("kubectl apply -k")
            .contains(NAMESPACE);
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
