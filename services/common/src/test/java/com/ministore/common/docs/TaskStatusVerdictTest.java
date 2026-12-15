package com.ministore.common.docs;

import com.ministore.common.testsupport.RepoSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every task's Status must say, in a word, where it stands.
 *
 * <p><b>WHY THIS EXISTS, AND IT IS A MISTAKE I MADE RATHER THAN ONE I FORESAW.</b> Asked what
 * remained, I listed the blockers from memory - twice - and said four. A scan of every task's
 * last verdict word found five in one pass: TASK-168 had never published its images, which is
 * rule 5's SECOND blocker rather than the first, and it was missing from the list entirely.
 *
 * <p>Writing that scan turned up the reason the record could not answer the question either.
 * TASK-197's Status reads "All three stages built and tested (2026-10-26) - registry, issuance,
 * dual-audience acceptance...". That is unambiguous to a reader and <b>invisible to any audit</b>:
 * it contains no word a scan can classify, so it is neither done nor open as far as any
 * mechanical check is concerned. One such entry is a curiosity; the habit is how a finished task
 * gets re-done or an open one gets forgotten.
 *
 * <p>So this asserts the weakest useful property: a Status must contain at least one verdict
 * word. It deliberately does NOT assert which - a task's status is a history, written newest
 * last, and "Not started -&gt; BLOCKED -&gt; DONE" is the normal and informative shape. Pinning
 * the verdict itself would mean editing this test on every task completion, which is churn that
 * gets silenced rather than a guard that holds.
 *
 * <p>This is the {@code RouteCoverageTest} family's shape applied to prose: no single task's
 * entry can see that the LIST as a whole has become unauditable.
 */
@DisplayName("every task's status says where it stands")
class TaskStatusVerdictTest {

    /** Enough to classify a status. Deliberately generous - the point is auditability. */
    private static final List<String> VERDICTS = List.of(
        "DONE", "COMPLETE", "BLOCKED", "IN PROGRESS", "NOT STARTED",
        "RESOLVED", "CLOSED", "SUPERSEDED", "VERIFIED", "DEFERRED");

    @Test
    @DisplayName("no task's status is unclassifiable")
    void noTaskStatusIsUnclassifiable() throws IOException {
        List<String> unclassifiable = new ArrayList<>();

        for (Task task : tasks()) {
            String upper = task.status.toUpperCase(Locale.ROOT);
            if (VERDICTS.stream().noneMatch(upper::contains)) {
                unclassifiable.add(task.id + ": " + trimmed(task.status));
            }
        }

        assertThat(unclassifiable)
            .as("""
                A Status with no verdict word is unambiguous to a reader and invisible to any \
                scan, so the task is neither done nor open as far as a mechanical check goes. \
                That is how a finished task gets re-done, or an open one forgotten - which \
                happened: a blocker list written from memory missed TASK-168 twice. Add any of \
                %s; the history shape "Not started -> BLOCKED -> DONE" is encouraged, since \
                this test asserts only that SOME verdict is present, never which.""",
                VERDICTS)
            .isEmpty();
    }

    @Test
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        List<Task> tasks = tasks();

        // Without this the assertion above passes for every possible input - the vacuous pass
        // v11.41, v11.59 and v12.6 each shipped once.
        assertThat(tasks)
            .as("task_list.md defines TASK-001 upwards plus a backlog")
            .hasSizeGreaterThan(200);
        assertThat(tasks.stream().map(t -> t.id).toList())
            .as("a spot check that real entries are being read, not an empty list")
            .contains("TASK-001", "TASK-168", "TASK-197");
        assertThat(tasks.stream().filter(t -> t.status.isBlank()).toList())
            .as("every task carries a Status line at all")
            .isEmpty();
    }

    // -------------------------------------------------------------------------------------

    private record Task(String id, String status) {
    }

    /**
     * Read each task's id and the text of its {@code - Status:} line.
     *
     * <p>Plain line scanning rather than a regex, on purpose: a Java regex written through a
     * shell heredoc loses its escapes (v14.13, and again while writing this file's sibling), and
     * nothing here needs more than prefix matching.
     */
    private static List<Task> tasks() throws IOException {
        List<Task> tasks = new ArrayList<>();
        String id = null;
        StringBuilder status = null;

        for (String line : Files.readAllLines(RepoSources.root().resolve("task_list.md"))) {
            String stripped = line.strip();

            if (line.startsWith("- **TASK-")) {
                if (id != null) {
                    tasks.add(new Task(id, status.toString()));
                }
                int end = line.indexOf(' ', 5);
                id = line.substring(4, end < 0 ? line.length() : end).strip();
                status = new StringBuilder();
            } else if (id != null && stripped.startsWith("- Status:")) {
                status.append(stripped.substring("- Status:".length()));
            } else if (id != null && !status.isEmpty()
                && !stripped.startsWith("- ") && !stripped.isEmpty()) {
                // A Status that wraps onto following lines.
                status.append(' ').append(stripped);
            }
        }
        if (id != null) {
            tasks.add(new Task(id, status.toString()));
        }
        return tasks;
    }

    private static String trimmed(String text) {
        String flat = String.join(" ", text.strip().split("\s+"));
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "...";
    }
}
