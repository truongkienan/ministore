package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the two Angular applications' container images - TASK-165.
 *
 * <p>Why this lives in {@code common} rather than beside either app: it compares the two
 * against each other and against properties neither owns, and - the harder reason - <b>an
 * Angular spec cannot see an nginx config or a Dockerfile at all</b>. Both suites run under
 * Vitest with jsdom (TASK-163 put them in CI); neither can read a sibling app's deployment
 * files, and a {@code .css} import already yields an empty string there (v11.41), so a spec
 * asserting on config text would pass for every possible input.
 *
 * <p><b>Every property below is a defect that was actually hit while building TASK-165, and
 * every one of them left the image building successfully.</b> That is the whole case for a
 * guard: the build is not the instrument.
 *
 * <ul>
 *   <li><b>The SPA fallback.</b> Without {@code try_files ... /index.html}, a deep link that is
 *       typed in, bookmarked, refreshed or shared returns 404 - and <i>only</i> those.
 *       Navigating to the same route from inside the app works, because no request is made. So
 *       it is the defect that passes every click-through test and fails for every real user who
 *       presses reload.
 *   <li><b>The copy path.</b> The Angular application builder writes to
 *       {@code dist/<project>/browser}, not {@code dist/<project>}. Copying the parent serves a
 *       directory holding a {@code browser/} subdirectory and no {@code index.html} at its root,
 *       so every request 404s while the build and the COPY both succeed. It also pins each app
 *       to its OWN name: two near-identical files make "serves the other app" a live error, and
 *       the dashboard shipped as the storefront would authenticate against the wrong issuer.
 *   <li><b>{@code ^~} on the proxied prefixes.</b> Measured, and the sharpest of the four:
 *       nginx gives a regex location priority over a prefix one, so the asset-caching regex
 *       swallowed {@code /media/img/x.png} and answered its own 404 <i>with the gateway up and
 *       reachable</i>. Every product image would have broken while the app loaded perfectly and
 *       every HTML response was correct.
 *   <li><b>{@code $request_uri} in {@code proxy_pass}.</b> A {@code proxy_pass} built from a
 *       variable does not pass the original URI the way a literal one does. Omit it and the
 *       path, or the query string, silently disappears - {@code ?q=spinach} is how the shop
 *       searches, and dropping it returns an unfiltered first page that looks plausible.
 *   <li><b>{@code NGINX_ENTRYPOINT_LOCAL_RESOLVERS}.</b> The base image's resolver script opens
 *       with {@code [ "${NGINX_ENTRYPOINT_LOCAL_RESOLVERS:-}" ] || return 0}, so the mechanism
 *       is opt-in and silent: unset, envsubst leaves the literal {@code ${NGINX_LOCAL_RESOLVERS}}
 *       in the config and nginx dies with "host not found in resolver".
 *   <li><b>The variable upstream.</b> nginx resolves a literal hostname in {@code proxy_pass}
 *       AT STARTUP and refuses to start when it does not resolve ("host not found in upstream
 *       api-gateway", container exits). That couples the web tier's ability to START to the
 *       gateway already existing - wrong twice over, since the static app and its deep links
 *       need no backend, and a merely slow gateway would kill the frontends in Compose.
 * </ul>
 *
 * <p>Source text, not a {@code docker build}: this must fail in the ordinary Maven build on a
 * machine with no Docker daemon, in milliseconds. It is the same trade {@link ServicePortTest}
 * and {@code DockerfileConsistencyTest} already make.
 */
@DisplayName("The two frontend images stay one shape")
class FrontendImageConsistencyTest {

  /** Surefire runs with {@code services/common} as its working directory. */
  private static final Path ROOT = Path.of("..", "..").normalize();

  private static final List<String> APPS = List.of("client", "dashboard");

  /** Required in both Dockerfiles, with why its absence is invisible. */
  private static final Map<String, String> DOCKERFILE_REQUIRED = new LinkedHashMap<>(
      Map.of(
          "FROM nginxinc/nginx-unprivileged:1.29-alpine",
              "a non-root web tier, matching the eleven backend images",
          "NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1",
              "the resolver opt-in, without which nginx dies on a literal ${NGINX_LOCAL_RESOLVERS}",
          "EXPOSE 8080",
              "the unprivileged port - uid 101 cannot bind anything below 1024",
          "npm ci",
              "an install from the lockfile, which fails if package.json has drifted from it",
          "npm run build",
              "the production configuration, which is the one carrying the bundle budgets"));

  /** Required in both nginx templates. */
  private static final Map<String, String> NGINX_REQUIRED = new LinkedHashMap<>(
      Map.of(
          "try_files $uri $uri/ /index.html;",
              "the SPA fallback - the half of TASK-165 that makes deep links resolve",
          "location ^~ /api/",
              "^~ so the asset regex cannot shadow the proxied prefix",
          "location ^~ /media/",
              "^~ so a proxied .png is not answered by nginx's own 404",
          "$request_uri",
              "the URI a variable-built proxy_pass does not pass on its own",
          "resolver ${NGINX_LOCAL_RESOLVERS}",
              "runtime resolution, so the container starts without the gateway",
          "listen       8080;",
              "the port the unprivileged base image can actually bind"));

  @Test
  @DisplayName("each app has a Dockerfile, an nginx template and a .dockerignore")
  void eachAppHasItsThreeFiles() {
    for (String app : APPS) {
      assertThat(ROOT.resolve("frontend/" + app + "/Dockerfile"))
          .as("%s needs a Dockerfile - TASK-165 asks for an image per app", app)
          .exists();
      assertThat(ROOT.resolve("frontend/" + app + "/nginx.conf.template"))
          .as(
              "%s needs an nginx template. A plain .conf would skip envsubst, so the upstream "
                  + "could not be set per environment and one image could not serve both "
                  + "Compose and a cluster",
              app)
          .exists();
      assertThat(ROOT.resolve("frontend/" + app + "/.dockerignore"))
          .as(
              "%s needs its own .dockerignore: its build context is frontend/%s itself, so the "
                  + "repository-root file does not apply and node_modules would be sent to the "
                  + "daemon",
              app, app)
          .exists();
    }
  }

  @Test
  @DisplayName("each image serves its own app's build output")
  void eachImageServesItsOwnOutput() throws IOException {
    for (String app : APPS) {
      String dockerfile = read("frontend/" + app + "/Dockerfile");
      assertThat(dockerfile)
          .as(
              "%s must copy from dist/%s/browser. The Angular application builder writes to "
                  + "dist/<project>/browser, so copying the parent serves a directory with no "
                  + "index.html at its root and EVERY request 404s - while the build and the "
                  + "COPY both succeed. Naming the app also stops the two near-identical files "
                  + "from serving each other's bundle",
              app, app)
          .contains("/app/dist/" + app + "/browser/");

      String other = app.equals("client") ? "dashboard" : "client";
      assertThat(dockerfile)
          .as("%s must not copy %s's output", app, other)
          .doesNotContain("/app/dist/" + other + "/browser/");
    }
  }

  @Test
  @DisplayName("neither Dockerfile has drifted from the shape")
  void neitherDockerfileHasDrifted() throws IOException {
    List<String> missing = new ArrayList<>();
    for (String app : APPS) {
      String text = stripComments(read("frontend/" + app + "/Dockerfile"));
      DOCKERFILE_REQUIRED.forEach(
          (line, why) -> {
            if (!text.contains(line)) {
              missing.add("frontend/" + app + "/Dockerfile is missing `" + line + "` - " + why);
            }
          });
    }
    assertThat(missing).as("every line here is silently absent rather than broken").isEmpty();
  }

  @Test
  @DisplayName("neither nginx config has lost a property that was measured")
  void neitherNginxConfigHasDrifted() throws IOException {
    List<String> missing = new ArrayList<>();
    for (String app : APPS) {
      String text = stripComments(read("frontend/" + app + "/nginx.conf.template"));
      NGINX_REQUIRED.forEach(
          (line, why) -> {
            if (!text.contains(line)) {
              missing.add(
                  "frontend/" + app + "/nginx.conf.template is missing `" + line + "` - " + why);
            }
          });
    }
    assertThat(missing)
        .as("each of these was a real defect during TASK-165, and each one still built")
        .isEmpty();
  }

  @Test
  @DisplayName("index.html is never cached, while hashed assets are")
  void theCachingPolicyIsTheRightWayRound() throws IOException {
    for (String app : APPS) {
      String text = stripComments(read("frontend/" + app + "/nginx.conf.template"));
      assertThat(text)
          .as(
              "%s must send no-store for index.html. It is the one file Angular does NOT "
                  + "fingerprint, and it names the ones it does - so a cached index points a "
                  + "returning browser at assets the next deploy deleted, which is a white "
                  + "screen rather than a stale page",
              app)
          .contains("location = /index.html")
          .contains("no-store");
      assertThat(text)
          .as("%s should mark fingerprinted assets immutable - they cannot change", app)
          .contains("immutable");
    }
  }

  /**
   * The Angular application builder fingerprints every asset a stylesheet references with {@code
   * url(...)} - the icon fonts - into an output sub-folder named {@code media} by default, and
   * rewrites the CSS to point at {@code media/<file>-<hash>.woff}. Both nginx templates also carry
   * {@code location ^~ /media/}, which proxies product images to catalog-service. A {@code ^~}
   * prefix match beats the {@code ~*} static-asset regex, so a request for {@code
   * /media/icomoon-<hash>.woff} is proxied to catalog, which answers 404 - and EVERY icon in the
   * app renders a blank box, with nothing logged. It is invisible to every other check here: the
   * Angular specs never load a real font, and the collision only exists once the built CSS meets
   * the proxy, which is the production image behind nginx.
   *
   * <p>The fix is {@code outputPath.media} set to a folder that no proxied prefix swallows. This
   * asserts that property directly: the served media path must be disjoint from every {@code ^~}
   * location in the same app's nginx template. A regression - deleting the override, so the default
   * {@code media} returns - fails here rather than in a human's eyes.
   */
  @Test
  @DisplayName("the build's CSS assets are not emitted under a proxied path")
  void cssAssetsAreNotEmittedUnderAProxiedPath() throws IOException {
    Pattern mediaKey =
        Pattern.compile("\"outputPath\"\\s*:\\s*\\{[^}]*?\"media\"\\s*:\\s*\"([^\"]+)\"");
    Pattern proxiedPrefix = Pattern.compile("location\\s+\\^~\\s+(/\\S+?)/");
    List<String> problems = new ArrayList<>();

    for (String app : APPS) {
      String angular = read("frontend/" + app + "/angular.json");
      Matcher m = mediaKey.matcher(angular);
      if (!m.find()) {
        problems.add(
            "frontend/"
                + app
                + "/angular.json must set outputPath.media. Left at its default of `media`, the "
                + "builder emits the icon fonts under /media/, which "
                + app
                + "'s nginx proxies to catalog-service - so every icon is a blank box in "
                + "production while the build and the dev server both look perfect");
        continue;
      }
      String served = "/" + m.group(1) + "/";

      Matcher p = proxiedPrefix.matcher(stripComments(read("frontend/" + app + "/nginx.conf.template")));
      while (p.find()) {
        String proxied = p.group(1) + "/";
        if (served.startsWith(proxied) || proxied.startsWith(served)) {
          problems.add(
              "frontend/"
                  + app
                  + ": the build emits CSS assets under `"
                  + served
                  + "`, which its nginx proxies away with `location ^~ "
                  + p.group(1)
                  + "/` - the icon fonts 404 and every icon renders blank");
        }
      }
    }

    assertThat(problems)
        .as("a CSS-referenced asset under a proxied prefix is the blank-icon defect of v14.51")
        .isEmpty();
  }

  @Test
  @DisplayName("the scans found their input")
  void theScansFoundTheirInput() throws IOException {
    assertThat(APPS).hasSize(2);
    assertThat(DOCKERFILE_REQUIRED).hasSize(5);
    assertThat(NGINX_REQUIRED).hasSize(6);
    for (String app : APPS) {
      assertThat(read("frontend/" + app + "/Dockerfile"))
          .as("%s's Dockerfile should not be empty", app)
          .contains("FROM");
      assertThat(read("frontend/" + app + "/nginx.conf.template"))
          .as("%s's nginx template should not be empty", app)
          .contains("server {");
    }
  }

  private static String read(String relative) throws IOException {
    return Files.readString(ROOT.resolve(relative));
  }

  /**
   * Strips {@code #} comments. v12.3's lesson: a naive count accused all nine correct services
   * because each explained the requirement in a comment above satisfying it. Here the comments
   * quote the very lines being searched for, so without this every assertion would pass on the
   * explanation alone.
   */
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
