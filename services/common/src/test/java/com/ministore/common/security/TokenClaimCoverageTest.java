package com.ministore.common.security;

import com.ministore.common.testsupport.RepoSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No service reads a JWT claim the issuer never writes — TASK-185.
 *
 * ---------------------------------------------------------------------------
 * ONE PLURAL LETTER TURNED OFF THE ENTIRE EMAIL CHANNEL.
 * ---------------------------------------------------------------------------
 * {@code TokenService} writes {@code .claim("scope", scopes)}. catalog-service,
 * inventory-service and order-service all read {@code "scope"}.
 * customer-service read **{@code "scopes"}** — the name of the DATABASE COLUMN
 * on {@code service_clients}, which is almost certainly where the slip came
 * from.
 *
 * {@code getClaimAsStringList} returned **null**, so a service token arrived
 * carrying no authorities at all and every {@code @PreAuthorize} on the
 * internal API refused it. And because the audience validator had already
 * passed, the refusal was a **403 rather than a 401** — which reads as "this
 * client lacks the scope" rather than "the scope was never read".
 *
 * The visible consequence: notification-service resolves a recipient's address
 * by calling customer-service at delivery time (v11.88), so it could never
 * resolve one. **Every EMAIL notification this system has ever produced sat at
 * FAILED** with "Could not resolve the recipient: Forbidden", retried five
 * times and gave up. The IN_APP channel worked throughout, which is exactly why
 * it looked healthy — and why E2E-01's "the customer received notifications at
 * each step" needed checking on both channels rather than one.
 *
 * ---------------------------------------------------------------------------
 * WHY NO TEST CAUGHT IT, AND WHY THIS ONE IS SHAPED LIKE THIS.
 * ---------------------------------------------------------------------------
 * Every service's own suite mints tokens with the claim names that service
 * expects, so each agreed with itself. The mismatch only exists BETWEEN a
 * writer and a reader in different modules — the gap this family of guards is
 * for, and the same shape as three services routed nowhere at the gateway.
 *
 * It deliberately asks the general question rather than pinning `scope`: **is
 * every claim any service reads one that some issuer writes?** A guard that
 * pinned the one known name would not catch the next typo.
 */
@DisplayName("no service reads a JWT claim the issuer never writes")
class TokenClaimCoverageTest {

    /** Claims the libraries set through builder methods, never through .claim(). */
    private static final List<String> STANDARD =
        List.of("sub", "aud", "iss", "exp", "iat", "nbf", "jti");

    private static final String WRITE = ".claim(";
    private static final List<String> READS = List.of(
        "getClaimAsStringList(", "getClaimAsString(", "getClaimAsBoolean(",
        "getClaimAsInstant(", "getClaim(", "setAuthoritiesClaimName(");

    @Test
    @DisplayName("every claim name read is one some issuer writes")
    void everyClaimReadIsWritten() throws IOException {
        List<Path> sources = new ArrayList<>();
        for (Path file : RepoSources.under("main")) {
            if (file.toString().endsWith(".java")) {
                sources.add(file);
            }
        }
        assertThat(sources).as("the scan must find sources").hasSizeGreaterThan(100);

        TreeSet<String> written = new TreeSet<>(STANDARD);
        Map<String, List<String>> readBy = new LinkedHashMap<>();

        for (Path source : sources) {
            // Comments stripped: several of these files discuss claim names in
            // prose, including the one this test was written for.
            String code = RepoSources.code(source);
            written.addAll(quotedAfter(code, WRITE));
            for (String marker : READS) {
                for (String claim : quotedAfter(code, marker)) {
                    readBy.computeIfAbsent(claim, k -> new ArrayList<>())
                        .add(source.getFileName().toString());
                }
            }
        }

        assertThat(written)
            .as("no .claim(...) was found, so nothing counts as written and every read "
                + "would look wrong - check the scan before trusting a failure")
            .hasSizeGreaterThan(STANDARD.size());
        assertThat(readBy.keySet())
            .as("no claim reads were found, so this test asserts nothing")
            .isNotEmpty();

        List<String> unwritten = new ArrayList<>();
        for (String claim : new TreeSet<>(readBy.keySet())) {
            if (!written.contains(claim)) {
                unwritten.add("\"" + claim + "\" read by " + readBy.get(claim)
                    + " but written by nothing; issuers write " + written);
            }
        }

        assertThat(unwritten)
            .as("""
                a service reads a claim no issuer writes, so the value is null and \
                whatever depends on it silently does nothing. When the claim carries \
                AUTHORITIES the token authenticates and then fails every authorization \
                check - a 403, which reads as a missing permission rather than a \
                misspelled claim. That is how customer-service's "scopes" turned off \
                the email channel for the life of the project.""")
            .isEmpty();
    }

    /** Every string literal appearing immediately after {@code marker}. */
    private static List<String> quotedAfter(String code, String marker) {
        List<String> found = new ArrayList<>();
        int at = code.indexOf(marker);
        while (at >= 0) {
            int open = code.indexOf('"', at + marker.length());
            int comma = code.indexOf(',', at + marker.length());
            int close = code.indexOf(')', at + marker.length());
            int limit = Math.min(comma < 0 ? code.length() : comma,
                close < 0 ? code.length() : close);
            if (open >= 0 && open < limit) {
                int end = code.indexOf('"', open + 1);
                if (end > open) {
                    found.add(code.substring(open + 1, end));
                }
            }
            at = code.indexOf(marker, at + marker.length());
        }
        return found;
    }
}
