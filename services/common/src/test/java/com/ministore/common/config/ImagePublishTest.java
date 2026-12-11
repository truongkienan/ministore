package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the image naming, tagging and publish workflow - TASK-168.
 *
 * <p>Text, not a registry: this must fail in the ordinary Maven build with no Docker daemon, no
 * network and no credentials. Nothing here talks to GHCR, and nothing here publishes anything.
 *
 * <p>The properties are the ones that fail quietly or expensively:
 *
 * <ul>
 *   <li><b>The workflow stays manual-trigger only.</b> Pushing an image publishes it outside
 *       this repository, which the working agreement reserves for the repository owner. An
 *       `on: push` added here would mean the next commit to main published thirteen images with
 *       nobody deciding to - and it would look like an ordinary CI improvement in review.
 *   <li><b>No {@code :latest}.</b> Beyond making "which image is running?" unanswerable,
 *       Kubernetes defaults {@code imagePullPolicy} to {@code Always} for {@code :latest} and
 *       {@code IfNotPresent} for everything else, so two nodes can run different code under one
 *       tag while a pinned tag stays cached and consistent.
 *   <li><b>Each frontend builds from its own directory.</b> The repository-root
 *       {@code .dockerignore} excludes {@code frontend/}, so a root-context frontend build fails
 *       with {@code "/frontend/client/package.json": not found} after transferring 2 B - probed
 *       in TASK-165. This is the single easiest line to get wrong in a matrix of thirteen whose
 *       other eleven entries all say {@code context: .}, and it fails only in CI.
 *   <li><b>Every image is covered.</b> A service added later with no matrix entry is simply
 *       never published, and the gap shows up as a Kubernetes {@code ImagePullBackOff} long
 *       afterwards.
 * </ul>
 */
@DisplayName("Image naming, tagging and publishing")
class ImagePublishTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path WORKFLOW = ROOT.resolve(".github/workflows/images.yml");
    private static final Path APP = ROOT.resolve("infra/docker-compose.app.yml");

    private static final List<String> FRONTENDS = List.of("client-web", "dashboard-web");

    /** The documented registry path, from docs/docker.md. */
    private static final String REGISTRY = "ghcr.io";

    private static final Pattern LAUNCHER =
        Pattern.compile("\"([a-z-]+):(\\d+):(services/[a-z-]+)\"");

    @Test
    @DisplayName("every compose image is prefix- and tag-driven, defaulting to a local build")
    void everyComposeImageIsParameterised() throws IOException {
        String text = read(APP);
        List<String> wrong = new ArrayList<>();
        Set<String> all = new LinkedHashSet<>(launcherServices());
        all.addAll(FRONTENDS);

        for (String service : all) {
            String expected =
                "image: ${IMAGE_PREFIX:-ministore}/" + service + ":${IMAGE_TAG:-local}";
            if (!text.contains(expected)) {
                wrong.add(service + " should declare `" + expected + "`");
            }
        }
        assertThat(wrong)
            .as("one file has to serve a local build and a registry pull, or the registry "
                + "images can only be run by editing the file - which is how a deployment ends "
                + "up running something nobody can identify. The DEFAULTS matter as much: with "
                + "no environment set this must still build `ministore/<service>:local`, so a "
                + "developer needs no setup at all")
            .isEmpty();
    }

    @Test
    @DisplayName("the publish workflow cannot be triggered by a push")
    void publishingIsManualOnly() throws IOException {
        String text = read(WORKFLOW);
        String triggers = between(text, "\non:", "\njobs:");

        assertThat(triggers)
            .as("pushing an image publishes it outside this repository, which the working "
                + "agreement reserves for the repository owner. `workflow_dispatch` is what "
                + "makes the act a person's decision rather than a side effect of committing")
            .contains("workflow_dispatch");
        assertThat(triggers)
            .as("an `on: push` or `on: pull_request` here would publish thirteen images on the "
                + "next commit, and would read as an ordinary CI improvement in review. If "
                + "automatic publishing is wanted later, docs/docker.md records the reversal "
                + "trigger - this assertion is what makes that a deliberate change")
            .doesNotContain("push:")
            .doesNotContain("pull_request:")
            .doesNotContain("schedule:");

        assertThat(text)
            .as("and the run itself is gated on a typed confirmation, so a mistaken dispatch "
                + "fails before it publishes rather than half-way through")
            .contains("inputs.confirm == 'publish'");
    }

    @Test
    @DisplayName("no tag is latest")
    void nothingIsTaggedLatest() throws IOException {
        for (Path p : List.of(WORKFLOW, APP)) {
            assertThat(read(p).replace("ubuntu-latest", ""))
                .as("%s: Kubernetes defaults imagePullPolicy to Always for :latest and "
                        + "IfNotPresent for every other tag, so a moving tag plus a rolling "
                        + "update means two nodes can run different code under one name. The "
                        + "short SHA is the primary tag precisely because nothing overwrites it",
                    p.getFileName())
                .doesNotContain(":latest");
        }
    }

    @Test
    @DisplayName("the workflow publishes every image, from the right context")
    void theWorkflowCoversEveryImageFromTheRightContext() throws IOException {
        String text = read(WORKFLOW);
        List<String> wrong = new ArrayList<>();

        for (String service : launcherServices()) {
            if (!text.contains("- name: " + service)) {
                wrong.add(service + " has no matrix entry, so it would never be published");
            }
            if (!text.contains("dockerfile: services/" + service + "/Dockerfile")) {
                wrong.add(service + " should build services/" + service + "/Dockerfile");
            }
        }
        for (String frontend : FRONTENDS) {
            String dir = frontend.replace("-web", "");
            if (!text.contains("- name: " + frontend)) {
                wrong.add(frontend + " has no matrix entry");
            }
            // The one line most likely to be wrong, because the other eleven say `context: .`.
            if (!text.contains("context: frontend/" + dir)) {
                wrong.add(frontend + " must build from frontend/" + dir
                    + ", not the repository root - the root .dockerignore excludes frontend/");
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    @DisplayName("the workflow and the documentation name the same registry")
    void theWorkflowAndDocumentationAgree() throws IOException {
        String workflow = read(WORKFLOW);
        String docs = read(ROOT.resolve("docs/docker.md"));

        assertThat(workflow)
            .as("the login step and the computed tags must both use the documented registry, or "
                + "the images land somewhere the documentation does not describe")
            .contains("registry: " + REGISTRY)
            .contains(REGISTRY + "/");
        assertThat(docs)
            .as("docs/docker.md declares itself the owner of image naming and tagging, so the "
                + "scheme belongs there rather than only in the workflow")
            .contains(REGISTRY + "/")
            .contains("IMAGE_PREFIX")
            .contains("IMAGE_TAG");
    }

    @Test
    @DisplayName("the image name is lower-cased before it reaches the registry")
    void theImageNameIsLowerCased() throws IOException {
        assertThat(read(WORKFLOW))
            .as("a registry path MUST be lower-case and a GitHub owner need not be, so a "
                + "capital in the repository name fails at PUSH time - after every build has "
                + "already run. `tr` costs nothing and removes a whole class of late failure")
            .contains("tr '[:upper:]' '[:lower:]'");
    }

    @Test
    @DisplayName("the scans found their input")
    void theScansFoundTheirInput() throws IOException {
        assertThat(WORKFLOW).exists();
        assertThat(APP).exists();
        assertThat(launcherServices()).hasSize(11);
        assertThat(FRONTENDS).hasSize(2);
        assertThat(read(WORKFLOW)).contains("jobs:").contains("matrix:");
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p).replace("\r\n", "\n").replace("\r", "\n");
    }

    private static String between(String text, String from, String to) {
        int a = text.indexOf(from);
        int b = text.indexOf(to, a < 0 ? 0 : a);
        if (a < 0 || b < 0) {
            return text;
        }
        return text.substring(a, b);
    }

    private static Set<String> launcherServices() throws IOException {
        Matcher m = LAUNCHER.matcher(read(ROOT.resolve("start-all.sh")));
        Set<String> found = new LinkedHashSet<>();
        while (m.find()) {
            found.add(m.group(3).substring("services/".length()));
        }
        return found;
    }
}
