package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ministore.common.testsupport.RepoSources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards TASK-195's retrospective against the thing a retrospective is uniquely prone to:
 * **becoming a historical document that is still read as current.**
 *
 * <p>Its "what to do next" list is the part people act on, so each entry must still be undone.
 * The moment one is finished, the list sends somebody to redo it — which is the same failure as
 * the four documents Phase 20 found describing finished work as pending, pointed the other way.
 *
 * <p>Text, no Docker.
 */
@DisplayName("the retrospective still describes undone work")
class RetrospectiveTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path RETRO = ROOT.resolve("docs/retrospective.md");
    private static final Path TASK_LIST = ROOT.resolve("task_list.md");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("every next step it names is still open in the task list")
    void itsNextStepsAreStillOpen() throws IOException {
        String retro = read(RETRO);
        String tasks = read(TASK_LIST);

        List<String> namedTasks = List.of("TASK-216", "TASK-214", "TASK-215", "TASK-177");
        for (String task : namedTasks) {
            assertThat(retro).as("%s is in the next-steps list", task).contains(task);

            /*
             * THE DEFINITION, NOT THE FIRST MENTION - and a probe showed the difference.
             * indexOf("- **TASK-216") matched a line inside TASK-176's status text, which
             * MENTIONS it ("TASK-216 IS RAISED for ...") four hundred lines before the entry
             * itself. The window then started at the mention and was truncated before reaching
             * the real entry, so marking the task DONE changed nothing and the probe came back
             * UNCAUGHT. A definition starts at column 0; every mention is indented.
             */
            String entry = entryFor(tasks, task);
            assertThat(entry).as("%s has an entry in task_list.md", task).isNotEmpty();
            assertThat(entry)
                .as("%s is listed as a next step in docs/retrospective.md but its task_list.md "
                    + "entry now says DONE. A retrospective read as current sends somebody to "
                    + "redo finished work - the same failure as a document describing finished "
                    + "work as pending, pointed the other way (TASK-195)", task)
                .doesNotContain("**DONE");
        }
    }

    @Test
    @DisplayName("product_reviews is still unbuilt, as it claims")
    void productReviewsIsStillUnbuilt() throws IOException {
        List<Path> migrations = RepoSources.under("main").stream()
            .filter(p -> p.toString().replace((char) 92, '/').contains("/db/migration/"))
            .toList();
        assertThat(migrations).as("the scan found migrations").isNotEmpty();

        for (Path migration : migrations) {
            assertThat(read(migration).toLowerCase())
                .as("%s creates product_reviews, so the retrospective's \"specified, never "
                    + "built\" entry - and TASK-190's unbuilt-scope note - are both now wrong",
                    migration.getFileName())
                .doesNotContain("create table product_reviews");
        }
    }

    @Test
    @DisplayName("it states that Phase 19's scenarios have not been run")
    void itDoesNotImplyTheRunsHappened() throws IOException {
        /*
         * The catalogue asserts the same thing about itself (E2EScenarioCatalogueTest). Repeated
         * here deliberately: this is the document somebody reads to find out where the project
         * got to, so an unqualified "Phase 19" line here would be read as "Phase 19 is done".
         */
        assertThat(read(RETRO))
            .as("v11.78's standard applied to a retrospective")
            .contains("written and not executed");
    }

    /** A task's own entry: from its column-0 definition line to the next one. */
    private static String entryFor(String tasks, String task) {
        StringBuilder entry = new StringBuilder();
        boolean inside = false;
        for (String line : tasks.split(String.valueOf((char) 10))) {
            if (line.startsWith("- **" + task)) {
                inside = true;
            } else if (inside && line.startsWith("- **TASK-")) {
                break;
            }
            if (inside) {
                entry.append(line).append((char) 10);
            }
        }
        return entry.toString();
    }
}
