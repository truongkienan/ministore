package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ministore.common.testsupport.RepoSources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards TASK-193: the four operational guides can actually get a clean machine to a running
 * system.
 *
 * <p>The defect this catches is the one TASK-193 found: {@code local-development.md}'s port table
 * listed the gateway and the datastores and **none of the eleven services** — so a developer
 * following it had no idea notification-service existed, let alone that it is on 8100 because
 * 8090–8099 were full. A guide that is merely incomplete reads as a guide that is finished.
 *
 * <p>Text, no Docker.
 */
@DisplayName("the operational guides describe the system that exists")
class OperationalDocsTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path LOCAL_DEV = ROOT.resolve("docs/local-development.md");
    private static final Path DEPLOYMENT = ROOT.resolve("docs/deployment.md");

    /** start-all.sh's SERVICES array - the same source ServicePortTest reads. */
    private static final Pattern LAUNCHER =
        Pattern.compile("\"([a-z-]+):([0-9]+):services/([a-z-]+)\"");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("every service the launcher starts is in the port table, on its real port")
    void everyServiceAndPortIsDocumented() throws IOException {
        String guide = read(LOCAL_DEV);
        Matcher m = LAUNCHER.matcher(read(ROOT.resolve("start-all.sh")));

        int checked = 0;
        while (m.find()) {
            String service = m.group(3);
            String port = m.group(2);
            checked++;
            assertThat(guide)
                .as("%s is started by start-all.sh and is not in local-development.md's port "
                    + "table. The table listed the gateway and the datastores and none of the "
                    + "eleven services, so a developer following it did not know this one "
                    + "existed (TASK-193)", service)
                .contains("`" + service + "`");
            assertThat(guide.replace("*", ""))
                .as("%s runs on %s and the guide must say so - a wrong port here sends somebody "
                    + "to a dead socket and reads as the service being broken", service, port)
                .contains("| " + port + " |");
        }
        assertThat(checked)
            .as("the scan found the SERVICES array - a pattern matching none would pass this "
                + "test for any possible guide")
            .isGreaterThanOrEqualTo(11);
    }

    @Test
    @DisplayName("the deployment guide states what rollback does NOT do")
    void rollbackHonestyIsRecorded() throws IOException {
        String deployment = read(DEPLOYMENT);

        /*
         * There are no undo scripts and Flyway Community has no `undo`, so redeploying a previous
         * image leaves the NEWER schema in place. Somebody who believes a rollback is a rollback
         * will discover otherwise during an incident, which is the worst time to learn it.
         */
        assertThat(deployment)
            .as("rollback not reversing the schema is the sharpest fact in this guide")
            .contains("Rollback does not roll back the schema");

        try (var paths = RepoSources.under("main").stream()) {
            List<Path> undo = paths
                .filter(p -> p.getFileName().toString().matches("U[0-9]+__.*[.]sql"))
                .toList();
            assertThat(undo)
                .as("an undo script appeared, so the guide's claim that there are none - and the "
                    + "reasoning built on it - is now wrong")
                .isEmpty();
        }
    }

    @Test
    @DisplayName("neither guide is still a placeholder")
    void neitherGuideIsAPlaceholder() throws IOException {
        for (Path guide : List.of(LOCAL_DEV, DEPLOYMENT)) {
            String text = read(guide);
            assertThat(text)
                .as("%s still says Placeholder. deployment.md promised to be \"filled in by "
                    + "Phase 17 and Phase 20\" and both have now happened", guide)
                .doesNotContain("> **Placeholder.**");
            assertThat(text.lines().count())
                .as("%s is too short to get anyone to a running system", guide)
                .isGreaterThan(50);
        }
    }
}
