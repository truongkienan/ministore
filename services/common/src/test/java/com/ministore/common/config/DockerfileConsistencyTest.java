package com.ministore.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Eleven Dockerfiles stay one Dockerfile — TASK-164.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS AT ALL: A PORT IS NOW HAND-WRITTEN IN FOUR PLACES.
 * ---------------------------------------------------------------------------
 * {@link ServicePortTest} guards three — the service's {@code application.yml}
 * default, {@code start-all.sh}'s SERVICES array, and the parent pom's module
 * list — and its own javadoc records why: two services on one port is LOUD,
 * because the second fails to bind, while **the files merely disagreeing is
 * quiet.** A Dockerfile's {@code EXPOSE} is the fourth place, and it is the
 * quietest of the four: {@code EXPOSE} is documentation that Compose and
 * Kubernetes read, so a wrong number publishes or probes the wrong port while
 * the service inside is perfectly healthy.
 *
 * v11.42 records that `ServicePortTest`'s own first version covered two of the
 * three files and a break probe found the third. Adding eleven files to that
 * invariant without extending the guard would walk straight back into it.
 *
 * ---------------------------------------------------------------------------
 * AND WHY SHAPE, NOT ONLY PORTS.
 * ---------------------------------------------------------------------------
 * The eleven files were generated from one template and differ only in the
 * module path and the ports. That is worth keeping mechanically true, because
 * the things they have in common are the task's actual requirements — a slim
 * JRE runtime, a non-root user, container-aware memory — and each is the kind
 * of property that is silently absent rather than broken:
 *
 * <ul>
 *   <li><b>A missing {@code USER}</b> runs the service as root. Nothing fails.
 *       Phase 17's {@code runAsNonRoot} would then refuse the pod, which reads
 *       as a Kubernetes problem rather than an image one.</li>
 *   <li><b>A JDK runtime instead of a JRE</b> ships a compiler into
 *       production. Nothing fails; the image is merely larger and wider.</li>
 *   <li><b>A missing {@code MaxRAMPercentage}</b> leaves the default 25%, so a
 *       container given 1 GB heaps 256 MB and spends its life in GC. Nothing
 *       fails — it is just slow, which is the hardest kind of defect to
 *       attribute.</li>
 *   <li><b>{@code ENTRYPOINT} without {@code exec}</b> leaves the shell as
 *       PID 1, which swallows SIGTERM; the container is then SIGKILLed after
 *       the grace period instead of shutting down. Measured on api-gateway:
 *       with {@code exec}, {@code docker stop} returns in 1s and the log says
 *       "Graceful shutdown complete".</li>
 * </ul>
 *
 * Source text rather than a Docker build, deliberately: this must fail in the
 * ordinary Maven build, on a machine with no Docker daemon, in milliseconds.
 * Whether the images actually build is CI's job and TASK-166's.
 */
@DisplayName("eleven Dockerfiles stay one Dockerfile")
class DockerfileConsistencyTest {

    private static final Path ROOT = Path.of("..", "..").normalize();

    /** Lines every service's Dockerfile must contain, and what each one buys. */
    private static final Map<String, String> REQUIRED = new LinkedHashMap<>(Map.of(
        "FROM eclipse-temurin:17-jre-alpine",
        "a slim JRE runtime, pinned - a JDK would ship a compiler to production",
        "USER 10001:10001",
        "a non-root numeric UID, which Phase 17's runAsNonRoot requires",
        "-XX:MaxRAMPercentage=75.0",
        "container-aware heap sizing - the default 25% wastes most of a small container",
        "-XX:+ExitOnOutOfMemoryError",
        "a restartable exit instead of one dead thread behind a healthy-looking service",
        "exec java $JAVA_OPTS",
        "java as PID 1, so SIGTERM arrives and shutdown is graceful",
        "sharing=locked",
        "a serialised Maven cache - Compose builds in parallel, eleven Maven processes would share",
        "-am -Dmaven.test.skip=true package",
        "building four modules rather than all fourteen, eleven times over - and skipping test "
            + "COMPILATION, not just execution: -DskipTests still compiles the test sources into "
            + "an image that will never run them (TASK-215, measured at 61 files and 5s per image)"
    ));

    private static final Pattern EXPOSE = Pattern.compile("(?m)^EXPOSE\\s+(.+)$");
    private static final Pattern BUILD_MODULE = Pattern.compile("-pl\\s+(services/[a-z-]+)\\s+-am");

    /**
     * The launcher is the authority on which services exist, for the reason
     * {@link ServicePortTest} gives: it is the file a developer actually runs.
     */
    private static Map<String, Integer> portsFromLauncher() throws IOException {
        String script = Files.readString(ROOT.resolve("start-all.sh"));
        String block = script.substring(script.indexOf("SERVICES=("));
        block = block.substring(0, block.indexOf(')'));

        Map<String, Integer> ports = new LinkedHashMap<>();
        Matcher m = Pattern.compile("\"([a-z-]+):(\\d+):(services/[a-z-]+)\"").matcher(block);
        while (m.find()) {
            ports.put(m.group(3), Integer.parseInt(m.group(2)));
        }
        return ports;
    }

    @Test
    @DisplayName("every service the launcher starts has a Dockerfile")
    void everyServiceHasOne() throws IOException {
        List<String> missing = new ArrayList<>();
        for (String module : portsFromLauncher().keySet()) {
            if (!Files.isRegularFile(ROOT.resolve(module).resolve("Dockerfile"))) {
                missing.add(module);
            }
        }
        assertThat(missing)
            .as("""
                a service start-all.sh launches with no Dockerfile. A twelfth service \
                is deployable only once it has one, and nothing else here would say so.""")
            .isEmpty();
    }

    @Test
    @DisplayName("each Dockerfile builds the module it lives in")
    void eachBuildsItsOwnModule() throws IOException {
        Map<String, String> wrong = new TreeMap<>();

        for (String module : portsFromLauncher().keySet()) {
            String text = Files.readString(ROOT.resolve(module).resolve("Dockerfile"));
            Matcher matcher = BUILD_MODULE.matcher(text);
            assertThat(matcher.find())
                .as("%s/Dockerfile has no `-pl <module> -am`", module)
                .isTrue();
            if (!matcher.group(1).equals(module)) {
                wrong.put(module, matcher.group(1));
            }
        }

        assertThat(wrong)
            .as("""
                a Dockerfile that builds a DIFFERENT service's module. Copy-paste \
                between eleven near-identical files makes this the likeliest error of \
                the lot, and the image would build and run perfectly - as the wrong \
                service, on the wrong port, answering the wrong routes.""")
            .isEmpty();
    }

    @Test
    @DisplayName("EXPOSE agrees with the port the launcher waits on")
    void exposeMatchesTheLauncher() throws IOException {
        Map<String, Integer> expected = portsFromLauncher();
        Map<String, String> wrong = new TreeMap<>();

        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            String text = Files.readString(ROOT.resolve(entry.getKey()).resolve("Dockerfile"));
            Matcher matcher = EXPOSE.matcher(text);
            assertThat(matcher.find())
                .as("%s/Dockerfile has no EXPOSE", entry.getKey())
                .isTrue();

            Set<String> exposed = new LinkedHashSet<>(List.of(matcher.group(1).trim().split("\\s+")));
            if (!exposed.contains(String.valueOf(entry.getValue()))) {
                wrong.put(entry.getKey(),
                    "EXPOSE " + matcher.group(1).trim() + " but the launcher waits on " + entry.getValue());
            }
        }

        assertThat(wrong)
            .as("""
                EXPOSE disagrees with start-all.sh. EXPOSE is documentation that \
                Compose and Kubernetes read, so the wrong number publishes or probes a \
                port nothing listens on while the service inside is perfectly healthy - \
                the quietest of the four places a port is now written by hand.""")
            .isEmpty();
    }

    @Test
    @DisplayName("a gRPC service exposes its gRPC port too")
    void grpcPortsAreExposed() throws IOException {
        Map<String, String> missing = new TreeMap<>();

        for (String module : portsFromLauncher().keySet()) {
            Path yaml = ROOT.resolve(module).resolve("src/main/resources/application.yml");
            if (!Files.isRegularFile(yaml)) {
                continue;
            }
            Matcher grpc = Pattern
                .compile("grpc:\\s*\\n\\s*server:\\s*\\n\\s*port:\\s*\\$\\{[A-Z_]+:(\\d+)\\}")
                .matcher(Files.readString(yaml));
            if (!grpc.find()) {
                continue;
            }
            String port = grpc.group(1);
            String dockerfile = Files.readString(ROOT.resolve(module).resolve("Dockerfile"));
            Matcher exposed = EXPOSE.matcher(dockerfile);
            if (!exposed.find() || !List.of(exposed.group(1).trim().split("\\s+")).contains(port)) {
                missing.put(module, "serves gRPC on " + port + " and does not EXPOSE it");
            }
        }

        assertThat(missing)
            .as("""
                a service with a gRPC server whose port is not exposed. catalog and \
                inventory each serve two protocols on two ports, and the gRPC one is \
                invisible to start-all.sh - it waits on HTTP health only - so this is \
                the one port no other guard covers at all. cart-service and \
                order-service call these; an unexposed port fails as UNAVAILABLE, \
                which reads as the service being down rather than unreachable.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every Dockerfile carries the whole shape")
    void noneHasDriftedFromTheTemplate() throws IOException {
        Map<String, Set<String>> missing = new TreeMap<>();

        for (String module : portsFromLauncher().keySet()) {
            String text = Files.readString(ROOT.resolve(module).resolve("Dockerfile"));
            Set<String> absent = new TreeSet<>();
            REQUIRED.forEach((line, why) -> {
                if (!text.contains(line)) {
                    absent.add(line + "  (" + why + ")");
                }
            });
            if (!absent.isEmpty()) {
                missing.put(module, absent);
            }
        }

        assertThat(missing)
            .as("""
                every one of these is silently absent rather than broken: the image \
                builds, the service starts, and it runs as root, or heaps a quarter of \
                its container, or is SIGKILLed on every deploy. Nothing in a passing \
                suite or a green CI run would say so.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scans found their input")
    void theScansFoundTheirInput() throws IOException {
        // Every assertion above iterates the launcher's services: an empty
        // parse means nothing is missing, nothing disagrees, nothing drifted.
        // v11.97 is the standing example of a guard reporting clean verdicts
        // having read nothing at all.
        assertThat(portsFromLauncher())
            .as("services parsed out of start-all.sh's SERVICES array")
            .hasSize(11);

        try (Stream<Path> walk = Files.walk(ROOT.resolve("services"), 2)) {
            long count = walk.filter(path -> path.getFileName().toString().equals("Dockerfile")).count();
            assertThat(count)
                .as("Dockerfiles found under services/")
                .isEqualTo(11);
        }

        assertThat(REQUIRED)
            .as("required lines, each one a property that fails silently")
            .hasSize(7);
    }
}
