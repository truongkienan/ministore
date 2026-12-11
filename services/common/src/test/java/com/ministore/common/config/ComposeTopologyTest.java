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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the full-system Compose topology - TASK-166.
 *
 * <p>Everything here is a <b>hostname or a port that is correct on a developer machine and wrong
 * inside the network, or the reverse</b>. That is the whole defect class of this task, and it is
 * uniformly quiet: a service with a localhost datastore URL starts perfectly, reports healthy
 * until something touches the datastore, and then fails with a connection error that names the
 * datastore rather than the configuration.
 *
 * <p>Three of them were found by building this task, and each is worth stating because none is
 * guessable from the Compose file alone:
 *
 * <ul>
 *   <li><b>{@code KAFKA_BOOTSTRAP_SERVERS} must be the INTERNAL listener, {@code kafka:29092}.</b>
 *       The broker advertises {@code EXTERNAL://localhost:9092} and {@code INTERNAL://kafka:29092}.
 *       A client that connects to {@code kafka:9092} <b>succeeds at the TCP handshake</b>, is
 *       handed metadata saying the broker is at {@code localhost:9092}, and then cannot reach it
 *       from inside its own container. So the connection works and every produce and consume
 *       fails - the worst possible shape, because the bootstrap step is the one an operator
 *       tests.
 *   <li><b>A redis-state client must use port 6379, not 6380.</b> The infrastructure file maps
 *       {@code "${REDIS_STATE_PORT:-6380}:6379"}, so 6380 is the HOST port and the container
 *       listens on 6379. {@code .env.example} documents {@code CART_REDIS_PORT=6380}, which is
 *       right for a service on the host and wrong for one in the network - the same value, two
 *       correct answers, which is exactly why it gets copied.
 *   <li><b>The frontend build contexts are {@code ../frontend/<app>}, not {@code ..}.</b> The
 *       repository-root {@code .dockerignore} excludes {@code frontend/}, so a root-context
 *       frontend build fails with {@code "/frontend/client/package.json": not found} after
 *       transferring 2 B of context (probed in TASK-165).
 * </ul>
 *
 * <p>It also asserts rule 6 directly: <b>no secret literal in the committed file.</b> Every
 * credential reaches a container through {@code env_file: .env}, which is git-ignored, and the
 * signing keys are bind-mounted read-only rather than copied into an image - so no key is ever
 * in a layer, a registry, or {@code docker history}.
 *
 * <p>Text, not {@code docker compose config}: resolving the file interpolates {@code .env} and
 * would put real credentials in the output of a test. This reads the committed files, which
 * contain only {@code ${VAR}} references.
 */
@DisplayName("The full-system Compose topology is container-shaped")
class ComposeTopologyTest {

  private static final Path ROOT = Path.of("..", "..").normalize();
  private static final Path INFRA = ROOT.resolve("infra/docker-compose.yml");
  private static final Path APP = ROOT.resolve("infra/docker-compose.app.yml");

  private static final List<String> FRONTENDS = List.of("client-web", "dashboard-web");

  /** Datastore and broker hostnames, as Compose service names. */
  private static final Set<String> INFRA_HOSTS =
      new LinkedHashSet<>(
          List.of("postgres", "mongo", "redis-cache", "redis-state", "kafka", "mailhog"));

  private static final Pattern SERVICE = Pattern.compile("(?m)^  ([a-z][a-z0-9-]*):$");
  private static final Pattern ENV_LINE = Pattern.compile("(?m)^      ([A-Z][A-Z0-9_]*): (.+)$");
  private static final Pattern LAUNCHER =
      Pattern.compile("\"([a-z-]+):(\\d+):(services/[a-z-]+)\"");

  @Test
  @DisplayName("every service the launcher knows has a Compose service, plus both frontends")
  void everyServiceIsInTheStack() throws IOException {
    Set<String> declared = services(read(APP));
    Set<String> expected = new LinkedHashSet<>(launcherServices());
    expected.addAll(FRONTENDS);

    assertThat(declared)
        .as(
            "the app file must declare every service start-all.sh runs, plus both frontends - "
                + "TASK-166's expected result is that `docker compose up` brings the ENTIRE "
                + "system up, and a service merely left out comes up as a stack that looks "
                + "complete and is missing a participant")
        .containsAll(expected);
  }

  @Test
  @DisplayName("each service builds its own Dockerfile")
  void eachServiceBuildsItsOwnDockerfile() throws IOException {
    String text = read(APP);
    List<String> wrong = new ArrayList<>();
    for (String service : launcherServices()) {
      String expected = "dockerfile: services/" + service + "/Dockerfile";
      String block = blockOf(text, service);
      if (block != null && !block.contains(expected)) {
        wrong.add(service + " should build " + expected);
      }
    }
    assertThat(wrong)
        .as(
            "pointing a service at another's Dockerfile produces an image that starts "
                + "perfectly as the WRONG SERVICE, on the wrong port, answering the wrong "
                + "routes - the same error DockerfileConsistencyTest guards inside the files")
        .isEmpty();
  }

  @Test
  @DisplayName("no datastore or peer is addressed as localhost")
  void nothingPointsAtLocalhost() throws IOException {
    String text = read(APP);
    List<String> offenders = new ArrayList<>();
    Matcher m = ENV_LINE.matcher(stripComments(text));
    while (m.find()) {
      String key = m.group(1);
      String value = m.group(2);
      // STOREFRONT_BASE_URL is the exception, and it is not a lapse: it is the URL a BROWSER
      // is redirected to on the way back from PayPal, so it must be reachable from the user's
      // machine, where the storefront is published on a host port. A container name would be
      // unreachable from there.
      if (key.equals("STOREFRONT_BASE_URL")) {
        continue;
      }
      if (value.contains("localhost") || value.contains("127.0.0.1")) {
        offenders.add(key + ": " + value);
      }
    }
    assertThat(offenders)
        .as(
            "a localhost address inside the network points at the service's OWN container. It "
                + "starts fine and fails only when something touches the datastore, with an "
                + "error naming the datastore rather than the configuration")
        .isEmpty();
  }

  @Test
  @DisplayName("Kafka clients use the internal listener, not the external one")
  void kafkaClientsUseTheInternalListener() throws IOException {
    String text = stripComments(read(APP));
    assertThat(text)
        .as(
            "KAFKA_BOOTSTRAP_SERVERS must be kafka:29092. The broker advertises "
                + "EXTERNAL://localhost:9092, so a client bootstrapping on kafka:9092 CONNECTS, "
                + "is handed metadata pointing at localhost:9092, and then cannot reach the "
                + "broker from inside its container - the connection works and every produce "
                + "and consume fails")
        .contains("KAFKA_BOOTSTRAP_SERVERS: kafka:29092")
        .doesNotContain("KAFKA_BOOTSTRAP_SERVERS: kafka:9092");
  }

  @Test
  @DisplayName("a redis-state client uses the container port, not the host port")
  void redisStateClientsUseTheContainerPort() throws IOException {
    String app = stripComments(read(APP));
    String infra = read(INFRA);

    assertThat(infra)
        .as("the mapping this test depends on - if it changes, the expected value below changes")
        .contains("${REDIS_STATE_PORT:-6380}:6379");

    Matcher m = ENV_LINE.matcher(app);
    List<String> offenders = new ArrayList<>();
    while (m.find()) {
      if (m.group(1).endsWith("_REDIS_PORT") && m.group(2).trim().equals("6380")) {
        offenders.add(m.group(1) + ": 6380");
      }
    }
    assertThat(offenders)
        .as(
            "6380 is the HOST port; redis-state listens on 6379 in the network. "
                + ".env.example documents 6380 because that is correct for a service running "
                + "on the host - the same value is right in one place and wrong in the other, "
                + "which is exactly why it gets copied across")
        .isEmpty();
  }

  @Test
  @DisplayName("the frontends build from their own directories")
  void theFrontendsBuildFromTheirOwnDirectories() throws IOException {
    String text = read(APP);
    for (String app : FRONTENDS) {
      String dir = app.replace("-web", "");
      String block = blockOf(text, app);
      assertThat(block)
          .as("%s must have a build block", app)
          .isNotNull();
      assertThat(block)
          .as(
              "%s must build from ../frontend/%s. The repository-root .dockerignore excludes "
                  + "frontend/, so a root-context build fails with "
                  + "\"/frontend/%s/package.json\": not found after transferring 2 B - probed "
                  + "in TASK-165",
              app, dir, dir)
          .contains("context: ../frontend/" + dir);
    }
  }

  @Test
  @DisplayName("the gateway has a container-shaped URI for every service it routes to")
  void theGatewayAddressesEveryServiceByName() throws IOException {
    String gateway = blockOf(read(APP), "api-gateway");
    assertThat(gateway).as("the gateway must be in the stack").isNotNull();

    List<String> missing = new ArrayList<>();
    for (String service : launcherServices()) {
      if (service.equals("api-gateway")) {
        continue;
      }
      // address-service -> ADDRESS_URI, internal-identity-service -> INTERNAL_IDENTITY_URI.
      String key =
          service.replace("-service", "").replace('-', '_').toUpperCase(java.util.Locale.ROOT)
              + "_URI";
      if (!gateway.contains(key + ": http://" + service + ":")) {
        missing.add(key + " should be http://" + service + ":<port>");
      }
    }
    assertThat(missing)
        .as(
            "every downstream URI the gateway reads defaults to http://localhost:80xx in its "
                + "own yaml, which is right on the host and is the gateway's OWN container in "
                + "the network. A missed one does not fail to start - it routes to nothing, "
                + "and the storefront sees a 502 from a gateway that reports healthy. "
                + "RouteCoverageTest asserts the reverse inside the gateway (every configured "
                + "URI has a route); nothing compared either against the deployment")
        .isEmpty();
  }

  @Test
  @DisplayName("every container is on one named network")
  void everyContainerIsOnOneNetwork() throws IOException {
    assertThat(read(APP))
        .as("the app services share a network through the base anchor")
        .contains("networks: [ ministore ]")
        .contains("networks:")
        .contains("name: ministore");

    String infra = read(INFRA);
    long joined = infra.lines().filter(l -> l.contains("networks: [ ministore ]")).count();
    assertThat(joined)
        .as(
            "every infrastructure service must join the same named network, or a service name "
                + "does not resolve and every datastore URL above is wrong. Compose's default "
                + "network would work for one file; two files with their own defaults would "
                + "not")
        .isEqualTo(services(infra).size());
  }

  @Test
  @DisplayName("no secret is in the committed file, and keys are mounted read-only")
  void noSecretIsCommitted() throws IOException {
    String text = read(APP);

    assertThat(text)
        .as("credentials must arrive through env_file, which is git-ignored (rule 6)")
        .contains("env_file:")
        .contains("- .env");

    List<String> baked = new ArrayList<>();
    Matcher m = ENV_LINE.matcher(stripComments(text));
    while (m.find()) {
      String key = m.group(1);
      String value = m.group(2).trim();
      boolean secretish =
          key.contains("PASSWORD") || key.contains("SECRET") || key.endsWith("_KEY");
      // A ${VAR} reference is not a secret; a literal is.
      if (secretish && !value.contains("${")) {
        baked.add(key);
      }
    }
    assertThat(baked)
        .as("rule 6: no real credential in a commit, a document or a pull request")
        .isEmpty();

    for (String line : text.split("\n")) {
      if (line.contains("/run/keys/")) {
        assertThat(line.trim())
            .as(
                "a key mount must be read-only. Nothing in a service has any business writing "
                    + "its own signing key, and a bind mount keeps the key out of every image "
                    + "layer, registry and `docker history`")
            .satisfiesAnyOf(
                l -> assertThat(l).endsWith(":ro"),
                l -> assertThat(l).startsWith("#"),
                l -> assertThat(l).contains("KEY_PATH:"));
      }
    }
  }

  @Test
  @DisplayName("every container has a health check, on its own port")
  void everyContainerHasAHealthCheckOnItsOwnPort() throws IOException {
    String text = read(APP);
    Map<String, Integer> ports = launcherPorts();
    List<String> wrong = new ArrayList<>();

    for (String service : ports.keySet()) {
      String block = blockOf(text, service);
      if (block == null || !block.contains("healthcheck:")) {
        wrong.add(service + " has no healthcheck - nothing can wait on it, so a dependent "
            + "service can only wait for it to have STARTED");
        continue;
      }
      // The whole `test:` line, not just the URL. A break probe renamed `test:` to
      // something else and left the URL in place, and an assertion on the URL alone
      // PASSED - a healthcheck block with no `test` key does nothing at all, so the
      // key is the part that matters.
      String expected = "test: [ \"CMD-SHELL\", \"wget -q -O /dev/null http://localhost:"
          + ports.get(service) + "/actuator/health";
      if (!block.contains(expected)) {
        wrong.add(service + "'s healthcheck `test` should probe localhost:"
            + ports.get(service) + "/actuator/health with wget");
      }
    }
    for (String frontend : FRONTENDS) {
      String block = blockOf(text, frontend);
      if (block == null
          || !block.contains("test: [ \"CMD-SHELL\", \"wget -q -O /dev/null http://localhost:8080/")) {
        wrong.add(frontend + " should probe nginx on 8080 - it has no /actuator at all, and "
            + "8080 because nginx-unprivileged cannot bind a privileged port");
      }
    }
    assertThat(wrong)
        .as(
            "a healthcheck on the WRONG port is the quiet failure here: the container is "
                + "marked unhealthy while the service inside is perfectly well, and every "
                + "`depends_on: service_healthy` waiting on it then blocks forever. Same class "
                + "as the EXPOSE mistake DockerfileConsistencyTest guards")
        .isEmpty();
  }

  @Test
  @DisplayName("no health check reaches for curl, which the runtime image does not have")
  void noHealthCheckUsesCurl() throws IOException {
    String text = stripComments(read(APP));
    assertThat(text)
        .as(
            "curl is ABSENT from eclipse-temurin:17-jre-alpine while wget is present - "
                + "measured in a running container - so a curl-based check on any of the "
                + "eleven services fails permanently with \"not found\", which Docker reports "
                + "as simply unhealthy: the container never becomes ready and the reason is one "
                + "level down in `docker inspect`. The nginx image has BOTH (also measured), so "
                + "for the two frontends this is a uniformity rule rather than a necessity - "
                + "one tool across thirteen checks means the next person adding a service "
                + "copies something that works in every image here")
        .doesNotContain("curl ")
        .contains("wget -q -O /dev/null");
  }

  @Test
  @DisplayName("every health check allows a JVM enough time to start")
  void everyHealthCheckHasAStartPeriod() throws IOException {
    String text = read(APP);
    List<String> missing = new ArrayList<>();
    for (String service : launcherPorts().keySet()) {
      String block = blockOf(text, service);
      if (block != null && !block.contains("start_period:")) {
        missing.add(service);
      }
    }
    assertThat(missing)
        .as(
            "without a start_period, failures during startup count against `retries` and a "
                + "healthy JVM is declared unhealthy before it has finished booting. Measured "
                + "in containers: 13.5s to 43.2s with seven running, and the gateway's web "
                + "context ALONE took 74s with thirteen booting together")
        .isEmpty();
  }

  @Test
  @DisplayName("service dependencies form no cycle")
  void serviceDependenciesFormNoCycle() throws IOException {
    String text = read(APP);
    Set<String> all = new LinkedHashSet<>(launcherPorts().keySet());
    all.addAll(FRONTENDS);

    Map<String, List<String>> edges = new LinkedHashMap<>();
    for (String service : all) {
      String block = blockOf(text, service);
      List<String> deps = new ArrayList<>();
      if (block != null) {
        for (String peer : all) {
          if (!peer.equals(service) && block.contains("      " + peer + ":")) {
            deps.add(peer);
          }
        }
      }
      edges.put(service, deps);
    }

    // Depth-first, with the path carried so a failure can name the cycle.
    List<String> cycle = new ArrayList<>();
    Set<String> done = new LinkedHashSet<>();
    for (String start : all) {
      if (findCycle(start, edges, new LinkedHashSet<>(), done, cycle)) {
        break;
      }
    }
    assertThat(cycle)
        .as(
            "Compose refuses to start a cycle of depends_on outright, so this is a loud "
                + "failure rather than a quiet one - but it is loud at `up` time on somebody "
                + "else's machine, and the guard costs nothing")
        .isEmpty();
  }

  @Test
  @DisplayName("every container has a memory limit, so MaxRAMPercentage means something")
  void everyContainerHasAMemoryLimit() throws IOException {
    String text = read(APP);
    Set<String> all = new LinkedHashSet<>(launcherPorts().keySet());
    all.addAll(FRONTENDS);

    List<String> missing = new ArrayList<>();
    for (String service : all) {
      String block = blockOf(text, service);
      if (block == null || !block.contains("mem_limit:")) {
        missing.add(service);
      }
    }
    assertThat(missing)
        .as(
            "the Dockerfiles set -XX:MaxRAMPercentage=75.0 and UseContainerSupport makes the "
                + "JVM read its CGROUP limit. With no limit set that cgroup is the whole Docker "
                + "VM, so each of eleven JVMs sizes its heap to 75%% of ALL memory and they "
                + "overcommit by an order of magnitude - the flag that exists to make a "
                + "container well-behaved does the opposite when there is no limit for it to be "
                + "a percentage OF. Nothing fails loudly: the host thrashes, and on this "
                + "machine the Docker engine itself stopped answering")
        .isEmpty();
  }

  @Test
  @DisplayName("the scans found their input")
  void theScansFoundTheirInput() throws IOException {
    assertThat(APP).exists();
    assertThat(INFRA).exists();
    assertThat(launcherServices())
        .as("start-all.sh should list eleven services")
        .hasSize(11);
    assertThat(services(read(APP)))
        .as("the app file should declare thirteen: eleven services and two frontends")
        .hasSize(13);
    assertThat(INFRA_HOSTS).hasSize(6);
    assertThat(services(read(INFRA)))
        .as("the infrastructure file's services")
        .containsAll(INFRA_HOSTS);
  }

  // ---------------------------------------------------------------------------------------

  /**
   * Reads a file with line endings normalised to {@code 
}.
   *
   * <p><b>This is load-bearing, and leaving it out cost a debugging round.</b> The anchored
   * patterns here end in {@code :$}, and a {@code 
} sitting before the line end defeats
   * them silently - the scan simply finds fewer services and every assertion built on it is
   * then asking a different question. The file on this machine is CRLF (Python's
   * {@code write_text} uses {@code os.linesep}), while a CI checkout is LF, so <b>a guard that
   * anchors on line ends is environment-dependent unless it normalises first</b>: it would
   * have passed in one place and failed in the other, which is v11.60's shape.
   *
   * <p>The sibling guards use {@code contains(...)}, which is CR-tolerant by accident rather
   * than by design. This one cannot be, because it needs to know where a service block begins.
   */
  private static String read(Path p) throws IOException {
    return Files.readString(p).replace("\r\n", "\n").replace("\r", "\n");
  }

  /** Service names declared between {@code services:} and the next top-level key. */
  private static Set<String> services(String text) {
    Set<String> found = new LinkedHashSet<>();
    boolean inServices = false;
    for (String line : text.split("\n")) {
      if (line.startsWith("services:")) {
        inServices = true;
        continue;
      }
      if (!line.isBlank() && !line.startsWith(" ") && !line.startsWith("#")) {
        inServices = false;
      }
      if (inServices) {
        Matcher m = SERVICE.matcher(line);
        if (m.matches()) {
          found.add(m.group(1));
        }
      }
    }
    return found;
  }

  /** The block of lines belonging to one service, or null. */
  private static String blockOf(String text, String service) {
    String[] lines = text.split("\n");
    StringBuilder block = new StringBuilder();
    boolean in = false;
    for (String line : lines) {
      if (line.equals("  " + service + ":")) {
        in = true;
        continue;
      }
      if (in) {
        if (SERVICE.matcher(line).matches() || (!line.isBlank() && !line.startsWith("  "))) {
          break;
        }
        block.append(line).append('\n');
      }
    }
    return in ? block.toString() : null;
  }

  /** Service name to HTTP port, from {@code start-all.sh}'s SERVICES array. */
  private static Map<String, Integer> launcherPorts() throws IOException {
    Matcher m = LAUNCHER.matcher(read(ROOT.resolve("start-all.sh")));
    Map<String, Integer> found = new LinkedHashMap<>();
    while (m.find()) {
      found.put(m.group(3).substring("services/".length()), Integer.parseInt(m.group(2)));
    }
    return found;
  }

  private static boolean findCycle(String node, Map<String, List<String>> edges,
                                   Set<String> path, Set<String> done, List<String> cycle) {
    if (path.contains(node)) {
      cycle.addAll(path);
      cycle.add(node);
      return true;
    }
    if (!done.add(node)) {
      return false;
    }
    path.add(node);
    for (String next : edges.getOrDefault(node, List.of())) {
      if (findCycle(next, edges, path, done, cycle)) {
        return true;
      }
    }
    path.remove(node);
    return false;
  }

  /** Reuses {@code start-all.sh}'s SERVICES array, as ServicePortTest does. */
  private static Set<String> launcherServices() throws IOException {
    Matcher m = LAUNCHER.matcher(read(ROOT.resolve("start-all.sh")));
    Set<String> found = new LinkedHashSet<>();
    while (m.find()) {
      found.add(m.group(3).substring("services/".length()));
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
}
