package com.ministore.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every service that decodes a bearer token proves it refuses a bad one —
 * TASK-161.
 *
 * ---------------------------------------------------------------------------
 * THREE OF NINE CHAINS DO. THE OTHER SIX ARE LISTED, NOT IMPLIED.
 * ---------------------------------------------------------------------------
 * `CartTokenTest` and `CustomerTokenTest` are the model, and their own comments
 * say why they exist: every other test in those modules authenticated with
 * `SecurityMockMvcRequestPostProcessors.jwt()`, **which bypasses decoding
 * entirely**, so nothing verified that a wrong-audience, wrong-issuer or
 * wrong-key token is actually refused. A mocked JWT proves the authorization
 * rules; it cannot prove the decoder.
 *
 * That is the same shape as TASK-154's finding on the Kafka side — every
 * consumer test called the listener method directly, so nothing between the
 * broker and the handler was exercised — and the same shape as TASK-152's
 * switched-off consumer. **A green suite that never drives the real mechanism
 * is the recurring failure here, not a missing assertion.**
 *
 * ---------------------------------------------------------------------------
 * WHAT THIS DOES AND DOES NOT CLAIM.
 * ---------------------------------------------------------------------------
 * It is a COVERAGE guard, like `ControllerHttpCoverageTest` and
 * `BrokerCoverageTest`. It does not prove any service refuses anything — the
 * per-service tests do that. What it catches is a TENTH resource-server chain
 * arriving with nobody having written one, which no test inside a service can
 * see.
 *
 * `KNOWN_GAPS` is **empty** as of TASK-161 and must stay so, enforced below.
 * Without that, the response to a failing coverage test is to add a line, which
 * converts the guard into documentation of its own defeat.
 *
 * Covering a service meant deleting its line — and the per-service test should
 * assert the four modes those two existing classes do: expired, tampered
 * signature, wrong audience, wrong issuer or key.
 *
 * `OrderTokenTest` is the fullest model and goes one step further: it drives the
 * bad tokens through MockMvc rather than calling `decode(...)`, so it asserts
 * the STATUS TASK-161 asks for, proves the decoder is wired to the chain it
 * belongs to, and can assert that the 401 leaks nothing. A direct `decode(...)`
 * call cannot do the middle one — a chain built with the wrong decoder bean
 * satisfies a decoder-level test on both sides.
 */
@DisplayName("every bearer-token chain proves it refuses a bad token")
class TokenFailureCoverageTest {

    private static final Path SERVICES = Path.of("..");

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    /**
     * Services with a resource-server chain and no token-failure test.
     *
     * **EMPTY. SIX AT TASK-161, NONE NOW — all nine chains are covered.**
     * order-service, then catalog, inventory, notification and payment, and
     * api-gateway last.
     *
     * api-gateway was listed last because this comment used to say its case was
     * "a design question rather than a missing test" — whether a bad token
     * should be passed through for the service to refuse. **That was wrong, and
     * `SecurityConfig` had said so since TASK-007:** "the duplication is
     * deliberate... network position is not authentication." The gateway refuses
     * AND the service refuses. What actually made it look awkward was that
     * `spring-boot-webmvc-test` is declared per service and api-gateway did not
     * have it, so the test could not COMPILE before it could fail — v12.1's
     * finding about `spring-kafka-test`, repeating exactly.
     *
     * The set is kept, rather than deleted with the tests that made it empty,
     * because its job now is to be empty: `theGapListIsEmpty` below is what a
     * tenth chain has to answer to.
     */
    private static final Set<String> KNOWN_GAPS = Set.of();

    /**
     * The size of KNOWN_GAPS when TASK-161 wrote it down. Kept as the record of
     * what was owed; nothing asserts against it any more.
     *
     * An earlier version of this comment argued against lowering the ceiling as
     * the list shrank, on the grounds that a moving ceiling makes each covering
     * commit a two-line edit whose second line is the one that matters. That was
     * right while the list had entries in it and is moot now: the list is EMPTY,
     * so the assertion is `isEmpty()` rather than a ceiling, and there is no
     * second line left to forget.
     */
    private static final int GAPS_AT_TASK_161 = 6;

    /** A test method name that only a real decoder test would carry. */
    private static final List<String> MARKERS = List.of(
        "anExpiredTokenIsRejected",
        "aTamperedSignatureIsRejected");

    private static String withoutComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" "))
            .replaceAll(" ");
    }

    private static List<Path> services() throws IOException {
        try (Stream<Path> children = Files.list(SERVICES)) {
            return children
                .filter(Files::isDirectory)
                .filter(p -> !Set.of("common", "contracts").contains(p.getFileName().toString()))
                .sorted()
                .toList();
        }
    }

    /**
     * Services configuring at least one resource server.
     *
     * COMMENTS STRIPPED FIRST, for the reason `BearerChallengeCoverageTest`
     * records: every one of these `SecurityConfig` classes discusses
     * `oauth2ResourceServer` in prose above calling it, so a naive count
     * doubles and a naive guard accuses nine correct services.
     */
    private static Set<String> chains() throws IOException {
        Set<String> found = new TreeSet<>();
        for (Path service : services()) {
            Path main = service.resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> tree = Files.walk(main)) {
                boolean has = tree
                    .filter(p -> p.toString().endsWith(".java"))
                    .anyMatch(p -> {
                        try {
                            return withoutComments(Files.readString(p))
                                .contains(".oauth2ResourceServer(");
                        } catch (IOException e) {
                            throw new IllegalStateException(p.toString(), e);
                        }
                    });
                if (has) {
                    found.add(service.getFileName().toString());
                }
            }
        }
        return found;
    }

    /** Services with a test naming a real decoder-failure case. */
    private static Set<String> withTokenFailureTest() throws IOException {
        Set<String> found = new TreeSet<>();
        for (Path service : services()) {
            Path test = service.resolve("src/test");
            if (!Files.isDirectory(test)) {
                continue;
            }
            try (Stream<Path> tree = Files.walk(test)) {
                boolean has = tree
                    .filter(p -> p.toString().endsWith(".java"))
                    .anyMatch(p -> {
                        try {
                            String s = Files.readString(p);
                            return MARKERS.stream().anyMatch(s::contains);
                        } catch (IOException e) {
                            throw new IllegalStateException(p.toString(), e);
                        }
                    });
                if (has) {
                    found.add(service.getFileName().toString());
                }
            }
        }
        return found;
    }

    /**
     * EVERY CHAIN IS EITHER COVERED OR A LISTED GAP.
     *
     * Failing here means a resource-server chain arrived and nothing proves its
     * decoder refuses a bad token — while the module's other tests authenticate
     * with a mocked JWT and stay green, because a mock bypasses decoding
     * entirely.
     */
    @Test
    void everyChainIsCoveredOrAKnownGap() throws IOException {
        Set<String> covered = withTokenFailureTest();

        List<String> unaccounted = chains().stream()
            .filter(service -> !covered.contains(service))
            .filter(service -> !KNOWN_GAPS.contains(service))
            .toList();

        assertThat(unaccounted)
            .as("""
                These services decode bearer tokens and nothing proves they \
                refuse an expired or tampered one. Their other tests authenticate \
                with SecurityMockMvcRequestPostProcessors.jwt(), which BYPASSES \
                decoding - so the authorization rules are covered and the decoder \
                is not. Add a test like CartTokenTest, or add the service to \
                KNOWN_GAPS deliberately.""")
            .isEmpty();
    }

    /**
     * And no listed gap has quietly been covered.
     *
     * A stale entry says work remains where it has been done, so the next
     * person skips it — the same reason `ConsumerIdempotencyTest` checks for
     * vanished listeners.
     */
    @Test
    void noKnownGapHasAlreadyBeenCovered() throws IOException {
        Set<String> covered = withTokenFailureTest();

        List<String> stale = new ArrayList<>();
        for (String service : new TreeSet<>(KNOWN_GAPS)) {
            if (covered.contains(service)) {
                stale.add(service + " has a token-failure test and is still listed as a gap");
            }
        }

        assertThat(stale)
            .as("delete the line rather than leaving it; a stale gap entry sends "
                + "the next person past work that is already done")
            .isEmpty();
    }

    /**
     * THE GAP LIST IS EMPTY, AND THAT IS NOW THE ASSERTION.
     *
     * It held six entries at TASK-161 and holds none. So the rule is no longer
     * "may only shrink" but "must stay empty": a tenth bearer-token chain owes a
     * test that its decoder refuses a bad token, and adding a line here instead
     * converts this guard into documentation of its own defeat.
     *
     * The failure message says what to write, because the thing that makes a
     * coverage guard get switched off is being told only that it is unhappy.
     */
    @Test
    void theGapListIsEmpty() {
        assertThat(KNOWN_GAPS)
            .as("""
                KNOWN_GAPS is no longer empty. All nine chains were covered at \
                TASK-161, so a new entry means a chain arrived without a test \
                rather than that the list is out of date. Write one: mint a token \
                with the service's own trusted key, present it over HTTP, and \
                assert 401 for expired, tampered, wrong-audience, wrong-issuer, \
                foreign-key and malformed. GatewayTokenTest is the cheapest model \
                and PaymentTokenTest the one with no 200 to use as a control.""")
            .isEmpty();
    }

    /** The scans found both sides, so nothing above compared empty sets. */
    @Test
    void theScansFoundTheirInput() throws IOException {
        assertThat(chains())
            .as("no resource-server chains found; nine services configure one")
            .hasSizeGreaterThanOrEqualTo(9);
        assertThat(withTokenFailureTest())
            .as("""
                fewer than nine services have a token-failure test. Since \
                TASK-161 every chain has one, so this means either a test was \
                deleted or the marker method names changed and this guard has \
                quietly stopped checking - which is the failure mode it exists to \
                prevent in others.""")
            .hasSizeGreaterThanOrEqualTo(9);
    }
}
