package com.ministore.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ministore.common.testsupport.RepoSources;

/**
 * Every resource-server chain sanitises its 401 challenge — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * THE LEAK THIS PREVENTS WAS REAL, AND v11.63 SAID IT WOULD RECUR.
 * ---------------------------------------------------------------------------
 * Spring Security 7's RFC 9728 support appends
 * `resource_metadata="http://<this service>/.well-known/oauth-protected-resource"`
 * to every `WWW-Authenticate` header. The gateway rewrites `Host` to the
 * downstream service, so the browser learned the internal topology from an
 * ordinary 401 — fixed by passing `BearerChallenge.withoutResourceMetadata()`
 * to each chain's `.authenticationEntryPoint(...)`.
 *
 * v11.63 recorded the hazard in the same breath as the fix:
 * **"`oauth2ResourceServer` takes no entry point from the context, so a new
 * chain that forgets it leaks again."** It is one line per chain, there are
 * nine of them, and nothing checked it. A 401 with a zero-byte body looks
 * identical whether or not the header discloses an internal URL.
 *
 * It also records what does NOT work, which is why the fix is a bean rather
 * than a setting: `setResourceMetadataParameterResolver(request -> null)`
 * stringifies the null into `resource_metadata="null"`, which is worse than
 * leaking nothing.
 *
 * ---------------------------------------------------------------------------
 * COMMENTS ARE STRIPPED BEFORE COUNTING, AND THE FIRST DRAFT DID NOT.
 * ---------------------------------------------------------------------------
 * A naive count of `oauth2ResourceServer` reports nine mismatches, because
 * every one of those `SecurityConfig` classes *explains* the requirement in a
 * comment directly above satisfying it — cart-service's reads "because
 * oauth2ResourceServer takes no entry point from the context". So the prose
 * doubles the count and the guard accuses nine correct services.
 *
 * That is the same mistake TASK-151 made reading a consumer group out of a
 * sentence, and `ConsumerGroups` records the rule it produced: match the
 * syntax that MEANS the thing, not text that mentions it. **A guard that cries
 * wolf about a correct service gets switched off**, so comments go first.
 */
@DisplayName("every resource-server chain sanitises its 401 challenge")
class BearerChallengeCoverageTest {

    private static final Path SERVICES = Path.of("..");

    /** `/* … *\/` and `// …`, removed before anything is counted. */
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    private record Chain(String service, String file, int declared, int sanitised) {
    }

    private static String withoutComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" "))
            .replaceAll(" ");
    }

    private static int count(String haystack, String needle) {
        int seen = 0;
        int at = haystack.indexOf(needle);
        while (at >= 0) {
            seen++;
            at = haystack.indexOf(needle, at + needle.length());
        }
        return seen;
    }

    /** Every source that configures at least one resource server. */
    private static List<Chain> chains() throws IOException {
        List<Chain> found = new ArrayList<>();

        try (Stream<Path> tree = RepoSources.under("main").stream()) {
            for (Path source : tree
                .filter(Files::isRegularFile)
                .filter(p -> {
                    String s = p.toString().replace('\\', '/');
                    return s.endsWith(".java") && s.contains("/src/main/")
                        && !s.contains("/target/");
                })
                .toList()) {

                String code = withoutComments(Files.readString(source));
                int declared = count(code, ".oauth2ResourceServer(");
                if (declared == 0) {
                    continue;
                }
                found.add(new Chain(
                    SERVICES.relativize(source).getName(0).toString(),
                    source.getFileName().toString(),
                    declared,
                    count(code, "BearerChallenge.withoutResourceMetadata()")));
            }
        }
        return found;
    }

    /**
     * EVERY CHAIN PASSES THE SANITISED ENTRY POINT.
     *
     * Counted per file rather than per project, because a service with two
     * chains — customer-service and order-service both serve two token
     * domains — must sanitise both. A project-wide total would let one chain
     * cover for another.
     */
    @Test
    void everyResourceServerChainPassesTheSanitisedEntryPoint() throws IOException {
        List<String> unsanitised = chains().stream()
            .filter(c -> c.sanitised() < c.declared())
            .map(c -> "%s/%s declares %d resource server(s) and sanitises %d"
                .formatted(c.service(), c.file(), c.declared(), c.sanitised()))
            .toList();

        assertThat(unsanitised)
            .as("""
                A resource-server chain without \
                BearerChallenge.withoutResourceMetadata() leaks this service's \
                internal URL in the WWW-Authenticate header of every 401 - and a \
                401 with a zero-byte body looks identical either way, so nothing \
                else will notice. oauth2ResourceServer takes no entry point from \
                the application context, so it has to be passed per chain.""")
            .isEmpty();
    }

    /**
     * The scan found the nine chains it is guarding.
     *
     * A floor, not an exact count: a tenth resource server should fail the
     * check above with a useful message rather than this one with a confusing
     * one. Zero means the scan broke and the check above passed over nothing,
     * which is the failure mode every guard in this family carries a test for.
     */
    @Test
    void theScanFoundTheChains() throws IOException {
        List<Chain> chains = chains();

        assertThat(chains)
            .as("no resource-server chains found at all; nine services configure "
                + "one, so this scan is broken rather than the project empty")
            .hasSizeGreaterThanOrEqualTo(9);

        assertThat(chains.stream().mapToInt(Chain::declared).sum())
            .as("fewer declared chains than services configuring them")
            .isGreaterThanOrEqualTo(9);
    }

    /**
     * And `common` still offers the helper they all depend on.
     *
     * If `BearerChallenge` were renamed or removed, the check above would pass
     * trivially for every service that no longer referenced it — the string it
     * searches for would simply be absent from both sides.
     */
    @Test
    void theSharedHelperStillExists() throws IOException {
        Path helper = SERVICES.resolve(
            "common/src/main/java/com/ministore/common/security/BearerChallenge.java");

        assertThat(Files.exists(helper))
            .as("BearerChallenge is gone from common, so the coverage check above "
                + "is comparing two absences")
            .isTrue();

        assertThat(Files.readString(helper))
            .as("""
                The helper must still strip resource_metadata rather than resolve \
                it to null: v11.63 records that \
                setResourceMetadataParameterResolver(request -> null) stringifies \
                the null into resource_metadata="null", which discloses the \
                mechanism and is worse than leaking nothing.""")
            .contains("withoutResourceMetadata");
    }

    /** Services known to configure a resource server, as a sanity anchor. */
    @Test
    void theExpectedServicesAreAmongThem() throws IOException {
        Set<String> services = new java.util.TreeSet<>();
        for (Chain c : chains()) {
            services.add(c.service());
        }

        assertThat(services)
            .as("these services authenticate bearer tokens and must appear in the scan")
            .contains("cart-service", "catalog-service", "customer-service",
                "internal-identity-service", "inventory-service",
                "notification-service", "order-service", "payment-service");
    }
}
