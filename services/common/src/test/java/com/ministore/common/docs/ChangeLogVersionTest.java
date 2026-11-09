package com.ministore.common.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That CLAUDE.md's Change Log version matches task_list.md's newest entry.
 *
 * THIS GUARDS A SMALL LIE WITH A LARGE COST. CLAUDE.md is the first thing read
 * at the start of a session, and its status section drifted TWICE IN ONE DAY —
 * corrected during TASK-053, stale again three merges later. The version is the
 * worst of the stale facts: a session told the Change Log is at v11.2 has no
 * reason to read v11.3 or v11.4, which is precisely where the newest defects
 * and the Boot 4 surprises are recorded. Reading an old version is worse than
 * reading no version, because it looks current.
 *
 * DELIBERATELY NARROW. The status section also carries a test count and prose
 * about which tasks are open, and both drifted today as well — but neither is
 * checkable without either the reactor total or a prose parser. A first draft
 * tried extracting "still open: TASK-NNN" claims and would have flagged
 * TASK-203, whose status legitimately reads "Done for stages 1 and 4" with two
 * stages deferred, and TASK-196–201 on a line that also says "are done". A
 * guard that cries wolf gets deleted or ignored, which is the same failure as a
 * guard that never fires — today's lesson about vacuous tests, inverted. So
 * this asserts the one fact with no ambiguity in it.
 *
 * Surefire runs with the module directory as the working directory, so the repo
 * root is two levels up: services/common -> services -> .
 */
class ChangeLogVersionTest {

    private static final Path REPO_ROOT = Path.of("..", "..");

    /** `| v11.4 |` — the version column of a Change Log row. */
    private static final Pattern ROW_VERSION =
        Pattern.compile("\\|\\s*v(\\d+)\\.(\\d+)\\s*\\|");

    /** `Change Log is at v11.4.` in CLAUDE.md's status section. */
    private static final Pattern CLAIMED_VERSION =
        Pattern.compile("Change Log is at v(\\d+)\\.(\\d+)");

    @Test
    void claudeMdNamesTheNewestChangeLogVersion() throws IOException {
        String tasks = Files.readString(REPO_ROOT.resolve("task_list.md"));
        String claude = Files.readString(REPO_ROOT.resolve("CLAUDE.md"));

        List<int[]> versions = ROW_VERSION.matcher(tasks).results()
            .map(r -> new int[]{Integer.parseInt(r.group(1)), Integer.parseInt(r.group(2))})
            .sorted(Comparator.<int[]>comparingInt(v -> v[0]).thenComparingInt(v -> v[1]))
            .toList();

        assertThat(versions)
            .as("Change Log rows found in task_list.md — zero means this scan is "
                + "broken, not that the file is empty")
            .isNotEmpty();

        int[] newest = versions.get(versions.size() - 1);
        String expected = "v" + newest[0] + "." + newest[1];

        Matcher claimed = CLAIMED_VERSION.matcher(claude);
        assertThat(claimed.find())
            .as("CLAUDE.md must state the Change Log version as \"Change Log is at vX.Y\"")
            .isTrue();

        String actual = "v" + claimed.group(1) + "." + claimed.group(2);

        assertThat(actual)
            .as("CLAUDE.md says the Change Log is at %s but task_list.md's newest entry "
                + "is %s. A session reading the stale number has no reason to read the "
                + "entries in between, which is where the newest defects are recorded.",
                actual, expected)
            .isEqualTo(expected);
    }
}
