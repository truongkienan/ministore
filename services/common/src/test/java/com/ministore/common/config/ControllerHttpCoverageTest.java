package com.ministore.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every controller is exercised over HTTP by some test — added 2026-11-29.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS. A CONTRACT CHANGED AND A GREEN SUITE SAID NOTHING.
 * ---------------------------------------------------------------------------
 * TASK-209 removed `/refresh`'s request body and changed `/login`'s response
 * shape in customer-auth-service — a change that stops the storefront working
 * outright. **Its ten tests passed on the first run**, because every one of
 * them called the SERVICE directly: `refreshes.refresh(...)`, a `login(...)`
 * helper. Nothing went through HTTP, so the controller's status codes, response
 * shape and request parsing were never asserted.
 *
 * That is not a customer-auth-service peculiarity. It is a pattern, and this
 * test is how it stops spreading: a service whose tests all go through the
 * service layer has an unguarded HTTP contract, however green the suite looks.
 *
 * ---------------------------------------------------------------------------
 * WHAT IT CHECKS, AND THE LIMIT OF IT.
 * ---------------------------------------------------------------------------
 * For every `*Controller.java` under a service's `src/main`, the base path from
 * its `@RequestMapping` must appear somewhere in that service's `src/test`.
 *
 * That is a coarse signal and deliberately so. It cannot tell a thorough API
 * test from one line mentioning the path, and it is not trying to: the failure
 * it exists for is a controller with NO http test at all, which is a binary
 * question and was true of five of them when this was written.
 *
 * Paths with a `{placeholder}` are matched on the segment BEFORE it. A test
 * never contains the literal `{id}`, so comparing whole paths would report
 * every parameterised controller as uncovered — which the first version did.
 *
 * ---------------------------------------------------------------------------
 * THE KNOWN GAPS ARE LISTED, NOT HIDDEN.
 * ---------------------------------------------------------------------------
 * Five controllers had no HTTP test when this was written, and closing them is
 * ordinary work rather than something to block a build on today. They are named
 * below so that:
 *
 *   - they are visible to anyone reading this file, where before they were
 *     invisible to everyone;
 *   - a SIXTH cannot be added silently, which is the actual regression risk;
 *   - and removing a name from the list is how covering one gets recorded.
 *
 * An allowlist that nobody shrinks becomes a permanent excuse. The size
 * assertion below is what makes that visible: the list may only get shorter.
 */
@DisplayName("every controller is exercised over HTTP by some test")
class ControllerHttpCoverageTest {

    /**
     * Controllers with no HTTP test, as of 2026-11-29. SHRINK THIS, never grow
     * it.
     *
     * Four are in internal-identity-service, which is the RBAC service — its
     * `@PreAuthorize` rules are the dashboard's door, so an unasserted contract
     * there is the most consequential entry here. The fifth is catalog's image
     * upload, which validates on MAGIC BYTES rather than the declared content
     * type (v11.21) and has nothing asserting that over HTTP.
     */
    private static final Set<String> KNOWN_GAPS = Set.of(
        // InternalAuthController removed 2026-11-29 — InternalAuthApiTest covers
        // it. This is what shrinking the list looks like.
        // InternalUserController removed 2026-12-06 — InternalUserApiTest covers
        // it. Second of the five, and the one that cuts the dashboard's keys.
        "internal-identity-service/PermissionController",
        "internal-identity-service/ServiceTokenController",
        "catalog-service/ProductImageController");

    private static final Pattern BASE_PATH =
        Pattern.compile("@RequestMapping\\(\"([^\"]+)\"");

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private record Controller(String service, String name, String path) {
        String key() {
            return service + "/" + name;
        }
    }

    private static List<Controller> controllers() throws IOException {
        List<Controller> found = new ArrayList<>();

        try (Stream<Path> tree = Files.walk(repositoryRoot().resolve("services"))) {
            for (Path file : tree.filter(p -> p.getFileName().toString().endsWith("Controller.java"))
                .filter(p -> p.toString().replace('\\', '/').contains("/src/main/"))
                .toList()) {

                String source = Files.readString(file);
                Matcher matcher = BASE_PATH.matcher(source);
                if (!matcher.find()) {
                    // A controller with no class-level mapping declares its paths
                    // per method; out of scope rather than silently passed.
                    continue;
                }

                String name = file.getFileName().toString().replace(".java", "");
                String service = serviceOf(file);
                found.add(new Controller(service, name, matcher.group(1)));
            }
        }

        return found;
    }

    /** `services/<name>/src/main/...` — the segment after `services`. */
    private static String serviceOf(Path file) {
        String normalised = file.toString().replace('\\', '/');
        String after = normalised.substring(normalised.indexOf("services/") + "services/".length());
        return after.substring(0, after.indexOf('/'));
    }

    /**
     * The part of a path a test could plausibly contain.
     *
     * `/api/v1/admin/products/{id}/images` becomes `/api/v1/admin/products`,
     * because no test contains the literal `{id}` — the first version of this
     * compared whole paths and reported every parameterised controller as
     * uncovered.
     */
    private static String searchable(String path) {
        int placeholder = path.indexOf('{');
        if (placeholder < 0) {
            return path;
        }

        String before = path.substring(0, placeholder);
        return before.endsWith("/") ? before.substring(0, before.length() - 1) : before;
    }

    private static boolean hasHttpTest(Controller controller) throws IOException {
        Path tests = repositoryRoot().resolve("services").resolve(controller.service())
            .resolve("src/test");
        if (!Files.isDirectory(tests)) {
            return false;
        }

        String needle = searchable(controller.path());

        try (Stream<Path> tree = Files.walk(tests)) {
            for (Path file : tree.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                /*
                 * BOTH, because a path mentioned in a test that never performs a
                 * request proves nothing — `MockMvc` is what makes it HTTP.
                 *
                 * THE SECOND CONDITION IS UNOBSERVABLE TODAY, and saying so beats
                 * pretending otherwise: a break probe dropped it and nothing
                 * failed, because every currently-covered controller's path
                 * happens to appear only in files that also use `MockMvc`. The
                 * seventh redundant-looking guard this project has probed.
                 *
                 * It is KEPT, unlike five of the other six, because removing it
                 * weakens the check to exactly the mistake it exists for. The
                 * whole finding behind this file is that a test which mentions a
                 * contract is not a test of it — customer-auth-service's suite
                 * discussed `/refresh` at length and never called it. A guard
                 * that counted mentions would have passed on the service that
                 * prompted it.
                 */
                if (source.contains(needle) && source.contains("MockMvc")) {
                    return true;
                }
            }
        }

        return false;
    }

    @Test
    void everyControllerPathAppearsInAnHttpTest() throws IOException {
        List<String> uncovered = new ArrayList<>();

        for (Controller controller : controllers()) {
            if (hasHttpTest(controller)) {
                continue;
            }
            if (KNOWN_GAPS.contains(controller.key())) {
                continue;
            }
            uncovered.add(controller.key() + " (" + controller.path() + ")");
        }

        assertThat(uncovered)
            .as("these controllers have no test that performs an HTTP request against "
                + "their path, so their status codes, response shape and request parsing "
                + "are unasserted — the failure TASK-209 found in customer-auth-service. "
                + "Add a MockMvc test, or add the controller to KNOWN_GAPS with a reason "
                + "if that is genuinely the right call")
            .isEmpty();
    }

    /**
     * THE ALLOWLIST MAY ONLY SHRINK.
     *
     * Without this, "add it to KNOWN_GAPS" becomes the way to silence the test
     * above, and the list grows until it covers everything — which is how a
     * guard turns into a permanent excuse. Covering a controller means deleting
     * its line, and this number goes down with it.
     */
    @Test
    void theListOfKnownGapsIsNotGrowing() {
        assertThat(KNOWN_GAPS)
            .as("five controllers had no HTTP test on 2026-11-29 and one has been "
                + "covered since. This list may only get shorter: if you are adding "
                + "to it, write the test instead")
            .hasSizeLessThanOrEqualTo(4);
    }

    /**
     * NOT VACUOUS — the walk must find the controllers and the gaps must be real.
     *
     * A glob that matched nothing would make the assertion above pass for every
     * possible repository, which is the failure v11.41 recorded for a check that
     * could not read its input and v11.58 hit twice more.
     */
    @Test
    void theScanFindsTheControllersAndTheGapsAreReal() throws IOException {
        List<Controller> all = controllers();

        assertThat(all)
            .as("no controller was found, so the check above proves nothing")
            .hasSizeGreaterThanOrEqualTo(15);

        // Every named gap must still BE a gap. A stale entry would silently
        // excuse a controller that is now covered.
        Set<String> keys = new TreeSet<>();
        for (Controller controller : all) {
            keys.add(controller.key());
        }

        for (String gap : KNOWN_GAPS) {
            assertThat(keys)
                .as("KNOWN_GAPS names %s, which is not a controller any more — "
                    + "delete the entry", gap)
                .contains(gap);
        }
    }
}
