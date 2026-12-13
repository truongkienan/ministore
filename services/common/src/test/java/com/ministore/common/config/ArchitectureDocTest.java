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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards TASK-189: {@code docs/architecture.md} describes the system that exists.
 *
 * <p>The failure this catches is not a missing document - it is a document that **contradicts a
 * decision recorded in itself**. TASK-189 found exactly that: the Services table credited
 * `api-gateway` with rate limiting, which TASK-178 and TASK-180 had already moved to NGINX, so
 * the file disagreed with its own newest entry. Nobody notices, because both halves read
 * plausibly on their own.
 *
 * <p>Text, no Docker, no cluster.
 */
@DisplayName("the architecture document matches the built system")
class ArchitectureDocTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path ARCHITECTURE = ROOT.resolve("docs/architecture.md");
    private static final Path LAUNCHER = ROOT.resolve("start-all.sh");

    /** start-all.sh's SERVICES array - the same source ServicePortTest reads. */
    private static final Pattern SERVICE_ENTRY =
        Pattern.compile("\"([a-z-]+):([0-9]+):(services/[a-z-]+)\"");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static List<String> launchedServices() throws IOException {
        List<String> names = new ArrayList<>();
        Matcher m = SERVICE_ENTRY.matcher(read(LAUNCHER));
        while (m.find()) {
            /*
             * group(3) - the MODULE DIRECTORY, not group(1). The launcher's first field is a
             * short label (`customer-auth`) and the directory is the real service name
             * (`customer-auth-service`), which is what every document and manifest calls it.
             * Reading the label made this test demand a row for a service that does not exist
             * under that name.
             */
            names.add(m.group(3).substring("services/".length()));
        }
        return names;
    }

    @Test
    @DisplayName("every service the launcher starts has a row in the Services table")
    void everyServiceIsDocumented() throws IOException {
        List<String> services = launchedServices();
        assertThat(services)
            .as("the scan found start-all.sh's SERVICES array - a pattern matching none would "
                + "pass this test for any possible document")
            .hasSizeGreaterThanOrEqualTo(11);

        String architecture = read(ARCHITECTURE);
        for (String service : services) {
            assertThat(architecture)
                .as("%s runs but has no row in docs/architecture.md's Services table. A twelfth "
                    + "service added without a row is invisible to anyone reading the "
                    + "decomposition, which is the document's whole job (TASK-189)", service)
                .contains("| `" + service + "` |");
        }
    }

    @Test
    @DisplayName("it does not credit the gateway with a concern TASK-178 moved to NGINX")
    void theGatewayIsNotCreditedWithTransportConcerns() throws IOException {
        String architecture = read(ARCHITECTURE);
        int row = architecture.indexOf("| `api-gateway` |");
        assertThat(row).as("the Services table has an api-gateway row").isGreaterThan(-1);
        String gatewayRow = architecture.substring(row, architecture.indexOf('\n', row));

        /*
         * TASK-178's split: transport concerns are NGINX's. This row said "applies CORS, rate
         * limiting, and correlation IDs" long after the rate limiting moved - a document
         * disagreeing with a decision recorded 350 lines further down the same file.
         */
        assertThat(gatewayRow)
            .as("the api-gateway row must not claim a transport concern as its own - TLS, "
                + "compression, static files, body limits and rate limiting are NGINX's "
                + "(TASK-178). Found: %s", gatewayRow)
            .doesNotContain("applies CORS, rate limiting");

        assertThat(architecture)
            .as("and the split itself must still be recorded, or the row above is merely silent "
                + "rather than correct")
            .contains("TASK-178");
    }

    @Test
    @DisplayName("it does not present a resolved question as open")
    void itDoesNotPresentResolvedQuestionsAsOpen() throws IOException {
        String architecture = read(ARCHITECTURE);

        assertThat(architecture)
            .as("Q-008 was resolved in v14.1 (in-cluster StatefulSets) and TASK-173 is done. A "
                + "heading promising open questions, followed by none, sends a reader looking "
                + "for work that was finished")
            .doesNotContain("## Open, not decided here");

        assertThat(architecture)
            .as("the two things that genuinely remain are not architectural questions, and "
                + "saying which they are is what stops the next reader re-deriving it")
            .contains("TASK-053")
            .contains("TASK-168");
    }
}
