package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.ministore.common.testsupport.RepoSources;

/**
 * Guards TASK-191's OpenAPI exposure.
 *
 * <p><b>springdoc's own default for {@code api-docs.enabled} is TRUE.</b> That makes an omission
 * fail-OPEN: a twelfth service that simply does not mention springdoc publishes its whole API
 * shape — admin and internal endpoints, every schema — to anything that can reach its port. The
 * same shape as v11.98's fail-closed/fail-safe finding, where a {@code :false} default silently
 * disabled a consumer; this is the mirror image, and the more expensive direction.
 *
 * <p>So the assertion is not "the services are configured" but "no service is silent".
 *
 * <p>Text, no Docker.
 */
@DisplayName("OpenAPI is off unless a service says otherwise")
class OpenApiExposureTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path GATEWAY_YML =
        ROOT.resolve("services/api-gateway/src/main/resources/application.yml");

    /** Each picker entry's url, in the order the gateway lists them. */
    private static final Pattern PICKER_URL =
        Pattern.compile("(?m)^\s+url: (/api/v1/docs/[a-z-]+/v3/api-docs)$");

    /** Each docs route's predicate path. */
    private static final Pattern DOCS_PREDICATE =
        Pattern.compile("(?m)^\s+- Path=(/api/v1/docs/[a-z-]+/v3/api-docs)$");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static List<Path> mainYmls() throws IOException {
        try (Stream<Path> paths = RepoSources.under("main").stream()) {
            return paths.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().equals("application.yml"))
                .filter(p -> p.toString().replace((char) 92, '/').contains("/src/main/"))
                .sorted()
                .toList();
        }
    }

    @Test
    @DisplayName("no service is silent about it, because silence means enabled")
    void everyServiceDisablesItExplicitly() throws IOException {
        List<Path> ymls = mainYmls();
        assertThat(ymls)
            .as("the scan found the services' main ymls")
            .hasSizeGreaterThanOrEqualTo(11);

        for (Path yml : ymls) {
            String text = read(yml);
            assertThat(text)
                .as("%s does not mention springdoc, and springdoc's OWN DEFAULT IS ENABLED - so "
                    + "this service publishes its whole API shape, admin endpoints included, to "
                    + "anything that reaches its port (TASK-191)", yml)
                .contains("springdoc:");
            assertThat(text)
                .as("%s must take its switch from OPENAPI_ENABLED with a false default, so the "
                    + "docs are off until somebody turns them on deliberately", yml)
                .contains("enabled: ${OPENAPI_ENABLED:false}");
        }
    }

    @Test
    @DisplayName("every spec the picker offers is actually routed")
    void thePickerAndTheRoutesAgree() throws IOException {
        String gateway = read(GATEWAY_YML);

        List<String> offered = new ArrayList<>();
        Matcher urls = PICKER_URL.matcher(gateway);
        while (urls.find()) {
            offered.add(urls.group(1));
        }

        List<String> routed = new ArrayList<>();
        Matcher predicates = DOCS_PREDICATE.matcher(gateway);
        while (predicates.find()) {
            routed.add(predicates.group(1));
        }

        assertThat(offered)
            .as("the picker offers the ten downstream specs - a regex matching none would pass "
                + "this test for any possible configuration")
            .hasSizeGreaterThanOrEqualTo(10);

        assertThat(routed)
            .as("every url the Swagger UI picker offers must have a route behind it. A typo here "
                + "is a 404 inside the picker, which reads as the SERVICE being down rather than "
                + "the link being wrong")
            .containsExactlyInAnyOrderElementsOf(offered);
    }

    @Test
    @DisplayName("no other route's predicate would swallow a docs path")
    void noOtherRouteMatchesADocsPath() throws IOException {
        String gateway = read(GATEWAY_YML);

        List<String> docsPaths = new ArrayList<>();
        Matcher predicates = DOCS_PREDICATE.matcher(gateway);
        while (predicates.find()) {
            docsPaths.add(predicates.group(1));
        }
        assertThat(docsPaths).as("the docs routes exist").hasSizeGreaterThanOrEqualTo(10);

        /*
         * THIS TEST REPLACED A WEAKER ONE THAT ASSERTED THE WRONG THING, and a probe is what
         * exposed it. The first version compared the FIRST docs route's position against the
         * first ordinary route's, which only requires that SOME docs route comes first - moving
         * one of them later changed nothing and the probe came back UNCAUGHT.
         *
         * Tightening it would have been the obvious fix and would also have been wrong: nothing
         * in this file declares a prefix that matches /api/v1/docs/..., so declaration order is
         * not load-bearing for these routes at all. TASK-144 and TASK-205 were about genuinely
         * OVERLAPPING prefixes; citing them here was borrowed authority for a requirement that
         * does not exist. v12.4's lesson - an assertion that could never fire is protection that
         * is not there.
         *
         * So the real invariant is asserted instead: no OTHER route may match a docs path. That
         * stays true as routes are added, which is what the ordering claim was reaching for.
         */
        List<String> otherPrefixes = new ArrayList<>();
        /*
         * [^
        /*
         * THE CHARACTER CLASS EXCLUDES CR AND LF EXPLICITLY, built from char codes 13 and 10.
         *
         * In a Java string literal the sequence backslash-s is the JAVA 15 SPACE ESCAPE, not a
         * regex class - so a pattern written that way compiles to "not a space", which happily
         * matches a NEWLINE, and a greedy + then swallows the line ending. A probe adding a
         * broad Path predicate that swallows every docs path came back UNCAUGHT TWICE, because
         * every captured prefix carried a trailing newline and therefore matched nothing.
         *
         * The sibling patterns above escape this only because their classes are explicit. It is
         * v13.0's line-ending finding in a new disguise: the guard was blind, not the
         * configuration. Written from char codes so no escaping layer can collapse it again.
         */
        String noLineEnding = "[^" + (char) 13 + (char) 10 + " ]+";
        Matcher any = Pattern.compile("(?m)^[ ]+- Path=(/" + noLineEnding + ")$")
            .matcher(gateway);
        while (any.find()) {
            String path = any.group(1);
            if (!path.startsWith("/api/v1/docs/")) {
                otherPrefixes.add(path);
            }
        }
        assertThat(otherPrefixes)
            .as("the ordinary routes were found - a regex matching none would pass for any input")
            .isNotEmpty();

        for (String prefix : otherPrefixes) {
            String base = prefix.endsWith("/**") ? prefix.substring(0, prefix.length() - 2) : prefix;
            for (String docs : docsPaths) {
                assertThat(docs.startsWith(base))
                    .as("route `Path=%s` would also match the docs path %s. Spring Cloud Gateway "
                        + "matches in declaration order, so whichever is declared first wins and "
                        + "the other becomes unreachable - the shape TASK-144 and TASK-205 both "
                        + "hit", prefix, docs)
                    .isFalse();
            }
        }
    }
}
