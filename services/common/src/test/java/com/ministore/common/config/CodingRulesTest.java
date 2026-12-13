package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ministore.common.testsupport.RepoSources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TASK-194 — the coding rules CLAUDE.md states, as assertions rather than as a review.
 *
 * <p>A review finds today's violations; a test finds tomorrow's. Each rule here was audited
 * across all eleven services first and each came back clean — so this is not a list of fixes, it
 * is the audit made repeatable. That matters because every one of these is **invisible at
 * runtime**: an entity returned from a controller serialises perfectly, an unvalidated body is
 * accepted, a second exception handler works, and a hard-coded credential is only wrong once
 * somebody reads the repository.
 *
 * <p>Judgement rules — meaningful naming, SOLID, clean code — are deliberately NOT asserted here.
 * A test that claimed to measure them would measure a proxy and then be trusted as if it had
 * measured the thing. They are reviewed in the task's own record instead.
 *
 * <p>Text, no Docker.
 */
@DisplayName("the stated coding rules hold across every service")
class CodingRulesTest {

    private static final Pattern ENTITY = Pattern.compile("(?m)^@(Entity|Document)\\b");
    private static final Pattern CONTROLLER = Pattern.compile("(?m)^@(RestController|Controller)\\b");
    /**
     * A public method's return type, name and arguments.
     *
     * <p>THE CLASS INCLUDES A DOT, and a probe is what showed why: without it a FULLY QUALIFIED
     * return type - `public com.ministore.catalog.domain.Product get()` - does not match at all,
     * so the whole method is invisible and the guard passes. The imported form was caught and
     * the qualified form was not, which is the worst shape a guard can have: correct on the
     * common case and silent on the one somebody reaches for to avoid an import clash.
     */
    private static final Pattern PUBLIC_METHOD = Pattern.compile(
        "public\\s+([A-Za-z0-9_.<>,\\[\\]? ]+)\\s+(\\w+)\\s*\\(([^)]*)\\)");

    /**
     * The one {@code @RequestBody} that must NOT carry {@code @Valid}, with its reason.
     *
     * <p>PayPal signs the exact JSON text, so the handler takes a raw String: re-serialising a
     * parsed body gives a document equal in meaning and different in bytes, and then nothing
     * verifies with nothing to say why (v11.80). {@code @Valid} on a String asserts nothing
     * anyway. A SECOND entry here needs the same quality of reason.
     */
    private static final Set<String> RAW_BODY_BY_DESIGN = Set.of("PayPalWebhookController");

    /**
     * Third-party groups this project depends on. A new one is a decision, not an import — rule 5
     * is "no unnecessary frameworks", and the way that erodes is one convenience library at a
     * time, each individually reasonable.
     *
     * <p>Worth stating what is NOT here: no Lombok, no MapStruct, no Guava, no Apache Commons.
     * Lombok in particular is a real choice in a Java project this size.
     */
    private static final Set<String> ALLOWED_GROUPS = Set.of(
        "org.springframework.boot", "org.springframework.cloud", "org.springframework.kafka",
        "org.springframework.security", "org.springframework", "org.springdoc",
        "io.grpc", "com.google.protobuf", "io.github.ascopes",
        "org.postgresql", "org.flywaydb",
        "org.testcontainers", "com.redis", "org.junit.jupiter", "org.assertj");

    /**
     * Java source with block and line comments removed.
     *
     * <p>v12.3's trap, hit again by this very test: `PayPalWebhookVerifier`'s javadoc EXPLAINS
     * why the controller takes a raw `@RequestBody String`, so a naive scan found the
     * annotation in prose and accused a class that has no request body at all. Every
     * requirement in this project is explained in a comment above the line satisfying it, which
     * makes comment-stripping mandatory rather than tidy.
     */
    private static String code(Path p) throws IOException {
        String text = read(p);
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? text.length() : end + 1;
            } else if (text.startsWith("//", i)) {
                int end = text.indexOf((char) 10, i);
                i = end < 0 ? text.length() : end - 1;
            } else {
                out.append(text.charAt(i));
            }
        }
        return out.toString();
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("no controller signature mentions an entity — DTOs at API boundaries")
    void entitiesNeverReachAnApiBoundary() throws IOException {
        List<Path> sources = RepoSources.mainJava();
        Set<String> entities = new LinkedHashSet<>();
        List<Path> controllers = new ArrayList<>();
        for (Path source : sources) {
            String text = code(source);
            if (ENTITY.matcher(text).find()) {
                entities.add(source.getFileName().toString().replace(".java", ""));
            }
            if (CONTROLLER.matcher(text).find()) {
                controllers.add(source);
            }
        }

        assertThat(entities).as("the scan found entities").hasSizeGreaterThanOrEqualTo(25);
        assertThat(controllers).as("the scan found controllers").hasSizeGreaterThanOrEqualTo(20);

        for (Path controller : controllers) {
            Matcher methods = PUBLIC_METHOD.matcher(code(controller));
            while (methods.find()) {
                String signature = methods.group(1) + " " + methods.group(3);
                for (String entity : entities) {
                    assertThat(Pattern.compile("\\b" + entity + "\\b").matcher(signature).find())
                        .as("%s.%s has `%s` in its signature. An entity at an API boundary "
                            + "serialises perfectly and leaks the schema, plus every lazy "
                            + "association it carries", controller.getFileName(),
                            methods.group(2), entity)
                        .isFalse();
                }
            }
        }
    }

    @Test
    @DisplayName("every request body is validated, except the one that must not be")
    void everyRequestBodyIsValidated() throws IOException {
        int bodies = 0;
        for (Path source : RepoSources.mainJava()) {
            String text = code(source);
            if (!text.contains("@RequestBody")) {
                continue;
            }
            String name = source.getFileName().toString().replace(".java", "");
            int from = 0;
            while ((from = text.indexOf("@RequestBody", from)) >= 0) {
                bodies++;
                int windowStart = Math.max(0, from - 120);
                String window = text.substring(windowStart, Math.min(text.length(), from + 120));
                if (!window.contains("@Valid") && !RAW_BODY_BY_DESIGN.contains(name)) {
                    assertThat(window)
                        .as("%s takes a @RequestBody with no @Valid. Bean validation is the only "
                            + "thing that turns a malformed body into a 400 with fieldErrors "
                            + "rather than a 500 deeper in", name)
                        .contains("@Valid");
                }
                from += "@RequestBody".length();
            }
        }
        assertThat(bodies)
            .as("the scan found request bodies - a pattern matching none would pass for any input")
            .isGreaterThanOrEqualTo(30);
    }

    @Test
    @DisplayName("exactly one exception handler, in common")
    void exceptionHandlingIsCentralised() throws IOException {
        List<String> advices = new ArrayList<>();
        for (Path source : RepoSources.mainJava()) {
            String text = code(source);
            if (text.contains("@RestControllerAdvice") || text.contains("@ControllerAdvice")) {
                advices.add(source.getFileName().toString().replace(".java", ""));
            }
        }
        assertThat(advices)
            .as("a second advice does not fail - it WORKS, and then two places decide what a 409 "
                + "looks like. The envelope is one shape because one class makes it")
            .containsExactly("GlobalExceptionHandler");
    }

    @Test
    @DisplayName("no credential is written into a source or a yaml")
    void noHardCodedSecrets() throws IOException {
        Pattern assignment = Pattern.compile(
            "(?i)(password|secret|apikey|api_key|credential)[\"]?\\s*[=:]\\s*[\"]([^\"]{6,})[\"]");
        List<String> hits = new ArrayList<>();
        for (Path file : RepoSources.under("main")) {
            String name = file.getFileName().toString();
            if (!(name.endsWith(".java") || name.endsWith(".yml") || name.endsWith(".properties"))) {
                continue;
            }
            for (String line : read(file).split("\n")) {
                String trimmed = line.strip();
                if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("#")) {
                    continue;
                }
                Matcher m = assignment.matcher(line);
                // A placeholder is configuration, not a credential; a header NAME is neither.
                if (m.find() && !m.group(2).contains("${") && !m.group(2).startsWith("X-")) {
                    hits.add(name + ": " + m.group().strip());
                }
            }
        }
        assertThat(hits)
            .as("rule 6 is the one full authority does not touch: a credential in a commit is in "
                + "every clone and fork for ever. Found: %s", hits)
            .isEmpty();
    }

    @Test
    @DisplayName("no third-party group arrives without being a decision")
    void theDependencySurfaceStaysDeliberate() throws IOException {
        Pattern coordinate = Pattern.compile(
            "<groupId>([^<]+)</groupId>\\s*<artifactId>([^<]+)</artifactId>");
        Set<String> groups = new LinkedHashSet<>();
        List<Path> poms = new ArrayList<>();
        poms.add(RepoSources.root().resolve("pom.xml"));
        try (var modules = Files.list(RepoSources.services())) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path pom = module.resolve("pom.xml");
                if (Files.isRegularFile(pom)) {
                    poms.add(pom);
                }
            }
        }
        assertThat(poms).as("the scan found the poms").hasSizeGreaterThanOrEqualTo(12);

        for (Path pom : poms) {
            Matcher m = coordinate.matcher(read(pom));
            while (m.find()) {
                String group = m.group(1).strip();
                if (!group.startsWith("com.ministore")) {
                    groups.add(group);
                }
            }
        }

        assertThat(groups)
            .as("rule 5 is \"no unnecessary frameworks\", and that erodes one convenience library "
                + "at a time, each individually reasonable. A new group belongs in ALLOWED_GROUPS "
                + "with a reason, not in a pom alone")
            .isSubsetOf(ALLOWED_GROUPS);
        assertThat(groups).as("the scan found dependencies").hasSizeGreaterThanOrEqualTo(10);
    }
}
