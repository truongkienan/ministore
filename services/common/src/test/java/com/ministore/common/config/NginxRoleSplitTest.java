package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.ministore.common.testsupport.RepoSources;

/**
 * Guards TASK-178's role split between NGINX and Spring Cloud Gateway.
 *
 * <p>The decision itself is recorded in {@code docs/architecture.md}: NGINX owns transport - TLS,
 * static files, compression, rate limiting - and the gateway owns everything that has to
 * understand the request: routing, token validation, CORS, per-route policy.
 *
 * <p>What needs a test is not the split but its NON-DUPLICATION. A concern implemented on both
 * sides does not fail; it works twice, and then gets fixed in whichever copy the next person
 * finds. Each assertion here names the duplicate it prevents, so a deliberate change reads as
 * "update the decision in architecture.md", not "the test is wrong".
 *
 * <p>No Docker, no cluster: this reads the manifests and the sources as text.
 */
class NginxRoleSplitTest {

  private static final Path ROOT = Path.of("..", "..").normalize();
  private static final Path INGRESS = ROOT.resolve("deploy/k8s/base/ingress.yaml");
  private static final Path GATEWAY_SRC = ROOT.resolve("services/api-gateway/src/main");
  private static final Path ARCHITECTURE = ROOT.resolve("docs/architecture.md");

  /**
   * Both yaml and the nginx template use {@code #} for comments, and every requirement in this
   * project is explained in a comment above the line that satisfies it. v12.3 records a guard that
   * accused all nine correct services because it counted the explanations - so comments come off
   * before anything is counted. The ingress manifest mentions {@code X-User-*} in prose for exactly
   * this reason.
   */
  private static String codeOf(Path file) throws IOException {
    String text = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    List<String> kept = new ArrayList<>();
    for (String line : text.split("\n")) {
      kept.add(line.substring(0, commentStartsAt(line)));
    }
    return String.join("\n", kept);
  }

  /**
   * Where a comment begins, by yaml's own rule - which nginx shares: a {@code #} opens a comment
   * when it is at the start of the line or follows whitespace, and is a literal character
   * otherwise. One mechanism rather than two.
   *
   * <p>A first draft dropped whole-line comments in one branch and truncated trailing ones in
   * another. A probe disabling the first came back UNCAUGHT, because the second was already
   * truncating an INDENTED whole-line comment to its leading spaces - the two overlapped
   * everywhere except a comment at column 0, and the input has no X-User-* there. v11.33's
   * redundant-guard shape, found the same way: by a probe that caught nothing.
   */
  private static int commentStartsAt(String line) {
    for (int i = 0; i < line.length(); i++) {
      if (line.charAt(i) == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
        return i;
      }
    }
    return line.length();
  }

  private static String sourcesOf(Path dir) throws IOException {
    try (Stream<Path> files = Files.walk(dir)) {
      List<Path> java = files.filter(Files::isRegularFile).toList();
      StringBuilder all = new StringBuilder();
      for (Path f : java) {
        all.append(Files.readString(f, StandardCharsets.UTF_8)).append('\n');
      }
      return all.toString();
    }
  }

  @Test
  @DisplayName("CORS is answered by the gateway and never by the edge")
  void corsBelongsToTheGatewayAlone() throws IOException {
    assertThat(sourcesOf(GATEWAY_SRC))
        .as("the gateway owns CORS - two implementations would mean development exercises "
            + "one and production the other")
        .contains("CorsConfigurationSource");

    assertThat(codeOf(INGRESS))
        .as("the Ingress must not answer CORS as well; in production both apps are same-origin "
            + "and no preflight is ever issued (TASK-178)")
        .doesNotContain("cors-allow-origin")
        .doesNotContain("enable-cors");
  }

  @Test
  @DisplayName("the edge does not invent an identity header, and the gateway strips inbound ones")
  void identityHeadersBelongToTheGatewayAlone() throws IOException {
    assertThat(Files.exists(
            GATEWAY_SRC.resolve("java/com/ministore/gateway/web/IdentityHeaderStrippingFilter.java")))
        .as("the gateway is where an inbound X-User-* is removed (v12.4)")
        .isTrue();

    List<Path> edgeFiles = List.of(
        INGRESS,
        ROOT.resolve("frontend/client/nginx.conf.template"),
        ROOT.resolve("frontend/dashboard/nginx.conf.template"));
    for (Path file : edgeFiles) {
      assertThat(codeOf(file).toLowerCase())
          .as("%s must not SET an identity header - stripping one is the gateway's job, and "
              + "inventing one at the edge is what makes the strip necessary", file)
          .doesNotContain("x-user");
    }
  }

  @Test
  @DisplayName("TLS terminates at the edge, not in a service")
  void tlsBelongsToTheEdgeAlone() throws IOException {
    String ingress = codeOf(INGRESS);
    assertThat(ingress)
        .as("the Ingress terminates TLS and redirects plain HTTP - the storefront's refresh "
            + "cookie is HttpOnly (TASK-209) and a cookie sent once over HTTP is disclosed")
        .contains("tls:")
        .contains("ssl-redirect");

    try (Stream<Path> ymls = RepoSources.under("main").stream()) {
      List<Path> mains = ymls.filter(Files::isRegularFile)
          .filter(p -> p.getFileName().toString().startsWith("application")
              && p.getFileName().toString().endsWith(".yml")
              && p.toString().replace('\\', '/').contains("/src/main/"))
          .toList();
      assertThat(mains).as("the scan found the service ymls").isNotEmpty();
      for (Path yml : mains) {
        assertThat(codeOf(yml))
            .as("%s must not terminate TLS itself; one place holds the certificate (TASK-178)", yml)
            .doesNotContain("ssl:");
      }
    }
  }

  @Test
  @DisplayName("rate limiting is NGINX's, so the gateway declares none")
  void rateLimitingBelongsToTheEdgeAlone() throws IOException {
    String gateway = sourcesOf(GATEWAY_SRC);
    assertThat(gateway)
        .as("TASK-178 puts rate limiting at NGINX because it must refuse before the request "
            + "costs a thread - a limiter inside the thing being protected still pays for the "
            + "attack. If this is being reversed, change the decision in architecture.md first")
        .doesNotContain("RequestRateLimiter")
        .doesNotContain("redis-rate-limiter");
  }

  @Test
  @DisplayName("the role split is recorded where the next session will read it")
  void theDecisionIsWrittenDown() throws IOException {
    String architecture = Files.readString(ARCHITECTURE, StandardCharsets.UTF_8);
    assertThat(architecture)
        .as("rule 1's resumability clause - a decision that exists only in a commit message "
            + "is one the next session re-derives")
        .contains("TASK-178")
        .contains("Kubernetes ingress controller")
        .contains("Edge reverse proxy in front of the API gateway");
  }

  @Test
  @DisplayName("the scans found their input")
  void theScansFoundTheirInput() throws IOException {
    assertThat(Files.exists(INGRESS)).isTrue();
    assertThat(codeOf(INGRESS)).contains("kind: Ingress");
    assertThat(sourcesOf(GATEWAY_SRC)).contains("SecurityFilterChain");
    // codeOf must strip comments, or the x-user assertion above passes for the wrong reason.
    assertThat(Files.readString(INGRESS, StandardCharsets.UTF_8))
        .as("the ingress explains the X-User-* position in prose, which is the input that "
            + "makes comment-stripping load-bearing rather than tidy")
        .contains("X-User-*");
    assertThat(codeOf(INGRESS)).doesNotContain("X-User-*");
  }

  @Test
  @DisplayName("media caching is set by the service that names the files, not by a proxy")
  void mediaCachingBelongsToCatalogService() throws IOException {
    Path webMvc = ROOT.resolve(
        "services/catalog-service/src/main/java/com/ministore/catalog/config/WebMvcConfig.java");
    String source = Files.readString(webMvc, StandardCharsets.UTF_8);

    assertThat(source)
        .as("a /media URL is immutable BY CONSTRUCTION - ImageStorageService names every upload "
            + "UUID.randomUUID() + extension, so a replacement gets a new UUID and never a new "
            + "body at the old one. Without a Cache-Control every product image revalidates on "
            + "every page view (TASK-178 found it, TASK-179 fixed it)")
        .contains("setCacheControl")
        .contains("immutable()");

    // TASK-178's rule: deciding a /media URL is immutable needs to know filenames are generated
    // UUIDs, which is application knowledge - so the header is the service's, and a proxy adding
    // its own would put TWO Cache-Control headers on one response.
    for (String app : List.of("client", "dashboard")) {
      String template = codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template"));
      int mediaAt = template.indexOf("location ^~ /media/");
      assertThat(mediaAt).as("%s declares the /media proxy", app).isGreaterThan(-1);
      int blockEnd = template.indexOf("    }", mediaAt);
      String block = template.substring(mediaAt, blockEnd < 0 ? template.length() : blockEnd);
      assertThat(block)
          .as("%s must not add its own media caching - catalog-service sends it, and two "
              + "Cache-Control headers on one response is the duplication TASK-178 forbids", app)
          .doesNotContain("Cache-Control")
          .doesNotContain("expires");
    }
  }

  @Test
  @DisplayName("the frontends still serve the SPA and its hashed assets, which is TASK-179")
  void theFrontendsStillSatisfyTaskOneSevenNine() throws IOException {
    for (String app : List.of("client", "dashboard")) {
      String template = codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template"));
      assertThat(template)
          .as("%s: TASK-179's three clauses were built by TASK-165 and an audit is not a "
              + "substitute for an assertion - SPA history fallback, immutable hashed assets, "
              + "and the API proxy", app)
          .contains("try_files $uri $uri/ /index.html;")
          .contains("immutable")
          .contains("location ^~ /api/");
      assertThat(template)
          .as("%s: index.html is NOT fingerprinted and names the hashed assets - cache it and a "
              + "returning browser loads an old index pointing at files the new deploy deleted, "
              + "which is a white screen rather than a stale page", app)
          .contains("no-store");
    }
  }

  /** The three security headers TASK-180 sets. */
  private static final List<String> SECURITY_HEADERS = List.of(
      "X-Content-Type-Options", "X-Frame-Options", "Referrer-Policy");

  @Test
  @DisplayName("security headers survive every block that sets an add_header of its own")
  void securityHeadersAreNotLostToAddHeaderInheritance() throws IOException {
    for (String app : List.of("client", "dashboard")) {
      String template = codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template"));

      for (String header : SECURITY_HEADERS) {
        assertThat(template).as("%s sets %s at all", app, header).contains(header);
      }

      // THE TRAP: nginx inherits add_header from an outer level ONLY IF the current level
      // defines none of its own. So any block with its own add_header silently DROPS every
      // header set at server level - including index.html, the one response where a missing
      // X-Frame-Options actually matters.
      String[] blocks = template.split("(?=\n    location )");
      int checked = 0;
      for (String block : blocks) {
        if (!block.contains("add_header")) {
          continue;
        }
        checked++;
        for (String header : SECURITY_HEADERS) {
          assertThat(block)
              .as("%s: a block that sets its own add_header must repeat %s, because nginx "
                  + "inherits add_header only when the current level sets none. Block: %s",
                  app, header, block.lines().findFirst().orElse("(server level)"))
              .contains(header);
        }
      }
      assertThat(checked)
          .as("%s: the scan found blocks with add_header - a parser that matched none would "
              + "pass this test for any possible input", app)
          .isGreaterThanOrEqualTo(2);
    }
  }

  @Test
  @DisplayName("the request size limit agrees in all three places that declare one")
  void theBodySizeLimitAgreesEverywhere() throws IOException {
    String catalogYml = Files.readString(
        ROOT.resolve("services/catalog-service/src/main/resources/application.yml"),
        StandardCharsets.UTF_8);
    assertThat(catalogYml)
        .as("catalog-service is the only service that accepts an upload")
        .contains("max-request-size: 10MB");

    assertThat(codeOf(INGRESS))
        .as("the Ingress must allow what the service accepts, or an upload the application "
            + "would take is refused at the edge with no error envelope")
        .contains("proxy-body-size: \"10m\"");

    for (String app : List.of("client", "dashboard")) {
      assertThat(codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template")))
          .as("%s: nginx defaults client_max_body_size to 1m, so WITHOUT this line a product "
              + "image between 1MB and 5MB was accepted by catalog-service, allowed by the "
              + "Ingress, and refused by this proxy with nginx's own 413 (TASK-180)", app)
          .contains("client_max_body_size 10m;");
    }
  }

  @Test
  @DisplayName("the authentication endpoints are rate limited on both paths to them")
  void authenticationIsRateLimitedInBothEnvironments() throws IOException {
    for (String app : List.of("client", "dashboard")) {
      String template = codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template"));
      assertThat(template)
          .as("%s: Compose reaches the gateway through this block, so the limit lives here", app)
          .contains("limit_req_zone")
          .contains("zone=auth_limit")
          .contains("location ^~ /api/v1/auth/")
          .contains("limit_req      zone=auth_limit");
      assertThat(template)
          .as("%s: a rate limit is the client's to back off from; nginx's default 503 tells it "
              + "the server is broken and to retry harder", app)
          .contains("limit_req_status 429");
    }

    assertThat(codeOf(INGRESS))
        .as("the Ingress routes /api itself, so the frontend's limit_req is NEVER REACHED in "
            + "the cluster - without its own limit, Kubernetes has no throttle at all "
            + "(TASK-178's dead-in-cluster split, TASK-180's consequence)")
        .contains("limit-rpm")
        .contains("path: /api/v1/auth");
  }

  @Test
  @DisplayName("compression is on and TLS terminates at the edge")
  void compressionAndTlsAreWhereTaskOneEightyPutsThem() throws IOException {
    for (String app : List.of("client", "dashboard")) {
      assertThat(codeOf(ROOT.resolve("frontend/" + app + "/nginx.conf.template")))
          .as("%s: compression depends on bytes and Accept-Encoding and nothing else, which "
              + "is what makes it nginx's by TASK-178's rule", app)
          .contains("gzip             on;")
          .contains("gzip_types");
    }
    assertThat(codeOf(INGRESS)).contains("secretName: ministore-tls");
  }
}
