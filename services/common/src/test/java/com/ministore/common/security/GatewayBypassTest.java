package com.ministore.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ministore.common.testsupport.RepoSources;

/**
 * Nothing downstream trusts a header the gateway strips — TASK-161's
 * gateway-bypass clause.
 *
 * ---------------------------------------------------------------------------
 * THE QUESTION, AND WHY MOST OF IT IS NOT A TEST.
 * ---------------------------------------------------------------------------
 * TASK-161 asks what happens to "direct service calls bypassing the gateway".
 * Three things could be meant, and only one of them is assertable here:
 *
 *  1. AUTHENTICATION — unaffected, by design. Every service is a resource
 *     server in its own right and validates the token itself, so a request
 *     arriving straight at port 8094 is refused for exactly the same reasons a
 *     routed one is. `BearerChallengeCoverageTest` and
 *     `TokenFailureCoverageTest` guard that across all nine chains. **The
 *     gateway is not an authentication boundary and must not become one** —
 *     see the decision recorded in `docs/architecture.md`.
 *
 *  2. NETWORK REACHABILITY — that a service port is dialable at all is a
 *     deployment property, answered by Phase 17's NetworkPolicy and not by any
 *     test in this repository. Writing a test that asserts "port 8094 refuses
 *     connections" would assert the developer machine's firewall.
 *
 *  3. A FORGEABLE IDENTITY HEADER — the one real trap, and the one this guards.
 *
 * ---------------------------------------------------------------------------
 * THE TRAP: THE STRIP IS IN THE GATEWAY, ONE HOP FROM WHAT IT PROTECTS.
 * ---------------------------------------------------------------------------
 * `IdentityHeaderStrippingFilter` makes any inbound `X-User-*` header invisible
 * downstream, and its own comment says why it exists: "the moment a service
 * trusts X-User-Id or X-User-Perms instead of the token, a client could send it
 * and become anyone."
 *
 * **But that filter is a `@Component` in api-gateway only.** A request that
 * never passes the gateway is never stripped. So the protection is not the
 * strip — it is that NO SERVICE READS SUCH A HEADER, which is a property of
 * eleven other modules and is exactly what the strip's presence makes easy to
 * stop checking.
 *
 * Measured: `x-user` appears nowhere outside api-gateway today, so this guard
 * changes no behaviour. It fails the day someone adds a convenience header,
 * sees the strip in the gateway, and concludes it is safe.
 *
 * ---------------------------------------------------------------------------
 * WHY A STRING LITERAL AND NOT A MENTION.
 * ---------------------------------------------------------------------------
 * Comments are stripped first and the match is on a QUOTED literal, for the
 * reason `BearerChallengeCoverageTest` and `ConsumerGroups` both record: these
 * header names are discussed in prose — `docs/authentication.md` has promised
 * the strip since TASK-007 — and a guard that fails a correct service for
 * explaining itself gets switched off. Match the syntax that MEANS the thing.
 */
@DisplayName("no service outside the gateway trusts a strippable identity header")
class GatewayBypassTest {

    private static final Path SERVICES = Path.of("..");

    /** The module that owns the strip, and the only one allowed to name these. */
    private static final String GATEWAY = "api-gateway";

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    /**
     * A double-quoted literal naming an X-User-* header, case-insensitively.
     *
     * The prefix is what `IdentityHeaderStrippingFilter` strips, so the set this
     * matches and the set the gateway removes are the same set by construction —
     * which is the whole point: a header outside the prefix is NOT stripped and
     * must not be, `X-Cart-Token` and `Idempotency-Key` being the two services
     * legitimately read.
     */
    private static final Pattern IDENTITY_HEADER_LITERAL =
        Pattern.compile("\"[xX]-[uU][sS][eE][rR]-[^\"]*\"");

    private static String withoutComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" "))
            .replaceAll(" ");
    }

    private static List<Path> mainSources() throws IOException {
        try (Stream<Path> tree = RepoSources.under("main").stream()) {
            return tree
                .filter(Files::isRegularFile)
                .filter(p -> {
                    String s = p.toString().replace('\\', '/');
                    return s.endsWith(".java") && s.contains("/src/main/")
                        && !s.contains("/target/");
                })
                .toList();
        }
    }

    private static String module(Path source) {
        return SERVICES.relativize(source).getName(0).toString();
    }

    /**
     * NO SERVICE READS AN IDENTITY HEADER THE GATEWAY WOULD HAVE STRIPPED.
     *
     * Failing here means a service believes something a direct caller can
     * simply write. The gateway's strip does not save it: the strip runs in the
     * gateway, and the request that matters is the one that did not go through
     * the gateway.
     */
    @Test
    void noServiceOutsideTheGatewayNamesAnIdentityHeader() throws IOException {
        List<String> offenders = new ArrayList<>();

        for (Path source : mainSources()) {
            if (GATEWAY.equals(module(source))) {
                continue;
            }
            Matcher found = IDENTITY_HEADER_LITERAL.matcher(
                withoutComments(Files.readString(source)));
            while (found.find()) {
                offenders.add("%s/%s names %s"
                    .formatted(module(source), source.getFileName(), found.group()));
            }
        }

        assertThat(offenders)
            .as("""
                A service names an X-User-* header. Only api-gateway may: \
                IdentityHeaderStrippingFilter removes those headers, it is a \
                @Component in the GATEWAY, and a direct call to a service port \
                never passes it - so whatever this reads, a client can send. \
                Identity comes from the JWT signature. If a service genuinely \
                needs to know a request came through the gateway, the strip has \
                to move into common so it runs everywhere, which is the reversal \
                trigger recorded in docs/architecture.md.""")
            .isEmpty();
    }

    /**
     * And the strip still exists, still in the gateway, still on that prefix.
     *
     * Without this the test above passes forever the moment the filter is
     * deleted — it would then be asserting an absence nothing created. The two
     * halves are the same claim from both ends, as
     * `BearerChallengeCoverageTest` asserts both the chains and the helper they
     * depend on.
     */
    @Test
    void theGatewayStillStripsThatPrefix() throws IOException {
        Path filter = SERVICES.resolve(GATEWAY)
            .resolve("src/main/java/com/ministore/gateway/web/IdentityHeaderStrippingFilter.java");

        assertThat(filter)
            .as("the filter that removes inbound X-User-* headers is gone; "
                + "authentication.md has promised that strip since TASK-007")
            .exists();

        String code = withoutComments(Files.readString(filter));

        assertThat(code)
            .as("""
                the filter no longer strips the x-user- prefix. It is matched \
                lower-cased against a lower-cased header name, so the literal \
                must stay lower case - and HttpServletRequest header lookups are \
                case-insensitive, which is what makes an upper-case literal here \
                a silent no-op.""")
            .contains("\"x-user-\"")
            .contains("getHeaderNames");
    }

    /** The scan found its input, so the assertion above was not over nothing. */
    @Test
    void theScanFoundItsInput() throws IOException {
        List<Path> sources = mainSources();

        assertThat(sources)
            .as("no service sources found at all - this guard has stopped looking")
            .hasSizeGreaterThan(100);

        assertThat(sources.stream().map(GatewayBypassTest::module).distinct().toList())
            .as("every service module should be in the scan; eleven services plus contracts")
            .contains(GATEWAY, "order-service", "catalog-service", "notification-service");
    }

    /**
     * The pattern matches what it claims to, and not what it must not.
     *
     * A self-check rather than ceremony: this guard's value rests entirely on
     * the regex, every real input makes it pass, and v11.41 records an
     * assertion that passed for every possible input because nobody checked the
     * instrument. `X-Cart-Token` is in here deliberately — cart-service reads it
     * on purpose, it is a capability the client holds rather than an identity
     * the server grants, and a pattern that caught it would be wrong.
     */
    @Test
    void thePatternMatchesIdentityHeadersOnly() {
        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"X-User-Id\"").find()).isTrue();
        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"x-user-perms\"").find()).isTrue();
        assertThat(IDENTITY_HEADER_LITERAL.matcher("header(\"X-USER-EMAIL\")").find()).isTrue();

        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"X-Cart-Token\"").find()).isFalse();
        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"Idempotency-Key\"").find()).isFalse();
        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"User-Agent\"").find()).isFalse();
        assertThat(IDENTITY_HEADER_LITERAL.matcher("\"Authorization\"").find()).isFalse();
    }
}
