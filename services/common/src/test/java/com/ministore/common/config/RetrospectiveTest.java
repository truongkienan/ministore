package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ministore.common.testsupport.RepoSources;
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

    /** A task id as it appears in the table: TASK- followed by digits. */
    private static final Pattern TASK_ID = Pattern.compile("TASK-[0-9]+");

    /** {@code TASK-184-188}, with a hyphen, en dash or em dash. */
    private static final Pattern RANGE = Pattern.compile("TASK-[0-9]+[\u002d\u2013\u2014][0-9]+");

    @Test
    @DisplayName("every next step it names is still open in the task list")
    void itsNextStepsAreStillOpen() throws IOException {
        String retro = read(RETRO);
        String tasks = read(TASK_LIST);

        /*
         * THE LIST IS READ FROM THE DOCUMENT, NOT HARDCODED - changed by TASK-216, which is
         * what exposed the problem. It used to be
         * `List.of("TASK-216", "TASK-214", "TASK-215", "TASK-177")`, which had to be kept in
         * step with the table by hand: a next step added without touching this line was
         * unguarded, and a step FINISHED without touching it failed here for the right reason
         * but named the wrong cause. Deriving it means the guard tracks the table.
         *
         * Only the next-steps table's own rows are read. The rest of the retrospective names
         * plenty of tasks - TASK-195, TASK-152 and others in "what this project got right" -
         * and every one of those is DONE, which is the point of mentioning them.
         */
        List<String> namedTasks = tasksNamedInTheNextStepsTable(retro);
        /*
         * NOT A FLOOR OF FOUR, WHICH IS WHAT THIS FIRST SAID AND WHICH WAS WRONG.
         * The list legitimately SHRINKS as tasks finish - three came off it in one
         * day - so a count conflates "the parse missed the table" with "few tasks
         * remain", and the second is success. Emptiness is the only thing that
         * really means the scan failed, because a retrospective with no next steps
         * at all would not have a table to parse.
         */
        // AND NOT A FLOOR OF ONE EITHER, WHICH IS WHAT THIS SAID UNTIL 2026-12-17.
        // Emptiness used to mean only that the parse had broken. It now has a second
        // cause: TASK-053 and TASK-168 closed within hours of each other, and with them
        // NO NUMBERED TASK IS OPEN. What is left on that table is named by what it IS -
        // an ingress controller, a publicly reachable URL - because the tasks that would
        // have carried those ids are finished. So the thing that still means a broken
        // scan is a table with no ROWS; a table whose rows name no task is what the end
        // of a plan looks like.
        assertThat(nextStepRows(retro))
            .as("the next-steps table has no rows at all, so every assertion below is vacuous - the table's shape probably changed")
            .isNotEmpty();

        for (String task : namedTasks) {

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

    /**
     * The TASK ids named in the next-steps table, in order, without duplicates.
     *
     * The table is the block of {@code |} rows following the "Next steps" heading; the
     * scan stops at the next heading so that later sections cannot contribute.
     */
    /**
     * A RANGE HIDES EVERY TASK BUT ITS FIRST, WHICH THIS GUARD CANNOT SEE.
     *
     * The table said "TASK-184-188 - the remaining end-to-end runs" while 185,
     * 186, 187 and 188 had all closed. {@code tasksNamedInTheNextStepsTable}
     * extracts `TASK-184` and nothing else, because `TASK-188` never appears as
     * a literal - so the row passed `itsNextStepsAreStillOpen` while telling a
     * reader to redo four finished tasks. Exactly the failure that test exists
     * to prevent, slipping through the one notation it is blind to.
     *
     * Expanding ranges in the parser would be the other fix and is worse: it
     * would make the guard's correctness depend on inferring which ids a dash
     * means. Forbidding the notation keeps the parser honest and costs the
     * document one comma.
     */
    @Test
    @DisplayName("no next step hides its tasks inside a range")
    void noStepUsesARange() throws IOException {
        List<String> ranged = new ArrayList<>();
        boolean inTable = false;
        for (String line : read(RETRO).split(String.valueOf((char) 10))) {
            String trimmed = line.strip();
            if (trimmed.startsWith("##")) {
                if (inTable) {
                    break;
                }
                inTable = trimmed.contains("What to do next");
                continue;
            }
            if (!inTable || !trimmed.startsWith("|")) {
                continue;
            }
            Matcher m = RANGE.matcher(trimmed);
            while (m.find()) {
                ranged.add(m.group());
            }
        }

        assertThat(ranged)
            .as("""
                a next step names a RANGE of tasks. The parser reads only the first id, so                 every later one is invisible to the open-task check and the row can go on                 telling a reader to redo finished work. List them, or name the one that is                 actually still open.""")
            .isEmpty();
    }

    /** The next-steps table's own rows, whether or not they name a TASK-nnn. */
    private static List<String> nextStepRows(String retro) {
        return retro.lines()
            .map(String::strip)
            .filter(line -> line.startsWith("| ") && line.length() > 3 && Character.isDigit(line.charAt(2)))
            .toList();
    }

    private static List<String> tasksNamedInTheNextStepsTable(String retro) {
        List<String> found = new ArrayList<>();
        boolean inTable = false;
        for (String line : retro.split(String.valueOf((char) 10))) {
            String trimmed = line.strip();
            if (trimmed.startsWith("##")) {
                if (inTable) {
                    break;
                }
                // The heading is "3. What to do next, in order" - matched on its stable
                // middle rather than its number, which a reordering would change.
                inTable = trimmed.contains("What to do next");
                continue;
            }
            if (!inTable || !trimmed.startsWith("|")) {
                continue;
            }
            Matcher m = TASK_ID.matcher(trimmed);
            while (m.find()) {
                if (!found.contains(m.group())) {
                    found.add(m.group());
                }
            }
        }
        return found;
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
