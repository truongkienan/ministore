package com.ministore.common.testsupport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shared comment stripper — TASK-217.
 *
 * ---------------------------------------------------------------------------
 * SIX GUARDS CARRIED TWO IMPLEMENTATIONS AND BOTH HAD THE SAME DEFECT.
 * ---------------------------------------------------------------------------
 * Four used a regex pair named {@code withoutComments} whose line pattern is
 * literally {@code //[^\n]*}; two used a character scanner named {@code code}.
 * Neither knew what a string literal is, so **a URL in code lost the rest of its
 * line**.
 *
 * Measured before the fix: three such lines in two files — the sharpest being
 * api-gateway's {@code SecurityConfig}, where {@code "http://localhost:4200",}
 * was reduced to {@code "http:} and the remainder discarded. It never produced a
 * wrong verdict because no assertion happened to target those lines, which is
 * exactly the signature of a defect waiting for the least convenient moment.
 *
 * Stripping comments is not optional for this family — v12.3 established that a
 * guard reading raw source accuses the services whose comments explain the
 * requirement above satisfying it — so the answer is one implementation that
 * knows about literals, not six that do not.
 *
 * ---------------------------------------------------------------------------
 * EVERY CASE HERE IS ONE OF THE TWO OLD VERSIONS GETTING IT WRONG.
 * ---------------------------------------------------------------------------
 * A test for a test helper looks like ceremony until the helper is shared by
 * six guards, at which point a silent mistake in it is a silent mistake in all
 * six at once.
 */
@DisplayName("the shared comment stripper knows what a string literal is")
class RepoSourcesTest {

    @Test
    @DisplayName("a // inside a string literal is not a comment")
    void slashesInsideAStringLiteralSurvive() {
        String source = "List.of(\"http://localhost:4200\", \"http://localhost:4201\");";

        assertThat(RepoSources.stripComments(source))
            .as("this is the defect both old implementations had: the regex version's "
                + "line pattern matches from // to the end of line wherever it appears, so "
                + "a URL in code silently lost everything after the scheme")
            .isEqualTo(source);
    }

    @Test
    @DisplayName("a /* inside a string literal does not open a comment")
    void blockMarkersInsideAStringLiteralSurvive() {
        String source = "String pattern = \"/*\" + suffix;";

        assertThat(RepoSources.stripComments(source)).isEqualTo(source);
    }

    @Test
    @DisplayName("real comments are removed, and replaced by a space rather than nothing")
    void realCommentsAreRemoved() {
        assertThat(RepoSources.stripComments("int a = 1; // the count")).doesNotContain("count");
        assertThat(RepoSources.stripComments("int /* why */ a = 1;"))
            .as("a comment becomes a SPACE, so removing one cannot glue two tokens "
                + "into a third")
            .contains("int")
            .contains("a = 1;")
            .doesNotContain("why");
    }

    @Test
    @DisplayName("a text block keeps its contents, comment markers included")
    void textBlocksSurvive() {
        String source = "String sql = \"\"\"\n"
            + "    SELECT 1 -- not a java comment\n"
            + "    // nor is this\n"
            + "    \"\"\";";

        assertThat(RepoSources.stripComments(source))
            .as("this project is full of text blocks - every native query and most "
                + "multi-line assertion messages - and inside one, // is an ordinary "
                + "character")
            .isEqualTo(source);
    }

    @Test
    @DisplayName("an escaped quote does not end the literal")
    void escapedQuotesDoNotEndTheLiteral() {
        String source = "String q = \"a \\\" // still inside\";";

        assertThat(RepoSources.stripComments(source))
            .as("a backslash escapes the next character whatever it is, which is what "
                + "makes a naive find-the-next-quote wrong")
            .isEqualTo(source);
    }

    @Test
    @DisplayName("an unterminated comment runs to the end rather than looping")
    void unterminatedConstructsTerminate() {
        assertThat(RepoSources.stripComments("int a = 1; /* never closed")).contains("int a = 1;");
        assertThat(RepoSources.stripComments("String s = \"never closed")).isNotNull();
    }
}
