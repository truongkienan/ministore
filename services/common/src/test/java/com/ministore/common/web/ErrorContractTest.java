package com.ministore.common.web;

import com.ministore.common.exception.BadRequestException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The error body every service returns — TASK-157.
 *
 * A SLICE, WHICH IS WHAT THIS TASK ASKS FOR AND WHAT THE PROJECT HAD NONE OF.
 * `MockMvcBuilders.standaloneSetup` wires one throwaway controller to the REAL
 * `GlobalExceptionHandler`: no Spring Boot context, no container, no database,
 * and the whole class runs in well under a second. Until now every validation
 * assertion in this project rode inside a `@SpringBootTest` with a PostgreSQL
 * container behind it.
 *
 * AND IT BELONGS IN `common` RATHER THAN IN A SERVICE. `ErrorResponse` and
 * `GlobalExceptionHandler` live here and every service inherits them through
 * `CommonAutoConfiguration`, so the contract is one thing tested once —
 * "clients parse one format, never a different one per service". Proving it
 * eleven times over eleven containers would be slower and would still not say
 * that the eleven agree.
 *
 * THE CASE THIS EXISTS FOR IS `fieldErrors` BEING ABSENT. `ErrorResponse` is
 * `@JsonInclude(NON_NULL)`, so on an ordinary error the key is **not in the
 * JSON at all** — not `null`, not `[]`. v11.31 recorded a client reading
 * `body.fieldErrors.length` and throwing on every non-validation error because
 * of it. Nothing asserted it before this file.
 */
@DisplayName("the standard error body")
class ErrorContractTest {

    private MockMvc mvc;

    /** A throwaway endpoint family, standing in for every real one. */
    @RestController
    static class ProbeController {

        record Request(
            @NotBlank(message = "Name is required")
            @Size(max = 10, message = "Name must be at most 10 characters")
            String name,

            @Email(message = "Email must be a valid address")
            String email,

            @Min(value = 1, message = "Quantity must be at least 1")
            int quantity
        ) {
        }

        @PostMapping("/probe")
        String create(@Valid @RequestBody Request request) {
            return "ok";
        }

        @PostMapping("/probe/business")
        String business() {
            throw new BadRequestException("PROBE_REFUSED", "The probe refused this.");
        }

        @PostMapping("/probe/param")
        String param(@RequestParam int size) {
            return "ok";
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    private String body(String name, String email, int quantity) {
        return """
            {"name":%s,"email":%s,"quantity":%d}
            """.formatted(
                name == null ? "null" : "\"" + name + "\"",
                email == null ? "null" : "\"" + email + "\"",
                quantity);
    }

    @Nested
    @DisplayName("a validation failure")
    class ValidationFailure {

        @Test
        @DisplayName("is 400 VALIDATION_FAILED with the field named")
        void isBadRequestWithTheFieldNamed() throws Exception {
            mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON)
                    .content(body("", "a@b.com", 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("One or more fields are invalid."))
                .andExpect(jsonPath("$.path").value("/probe"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Name is required"));
        }

        /**
         * THE EXPECTED RESULT OF THIS TASK, in its strongest form: a client
         * fixing a form needs every bad field at once, not the first. A handler
         * that returned one would make the user resubmit three times.
         */
        @Test
        @DisplayName("reports EVERY invalid field, not just the first")
        void reportsEveryInvalidField() throws Exception {
            mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON)
                    .content(body("", "not-an-email", 0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.length()").value(3))
                .andExpect(jsonPath("$.fieldErrors[*].field")
                    .value(org.hamcrest.Matchers.containsInAnyOrder("name", "email", "quantity")));
        }

        @Test
        @DisplayName("carries the message the annotation declares, not a framework default")
        void carriesTheDeclaredMessage() throws Exception {
            mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON)
                    .content(body("much too long a name", "a@b.com", 1)))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].message")
                    .value("Name must be at most 10 characters"));
        }
    }

    @Nested
    @DisplayName("every other failure")
    class OtherFailures {

        /**
         * =====================================================================
         * `fieldErrors` IS ABSENT, NOT NULL AND NOT EMPTY.
         * =====================================================================
         * `ErrorResponse` is `@JsonInclude(NON_NULL)`. v11.31 recorded the
         * consequence from the client side: `body.fieldErrors.length` throws on
         * every ordinary error, because the key is not there to read. A client
         * must test for presence first.
         *
         * Asserted as ABSENT rather than as `null`, because `jsonPath` treats
         * those the same and the distinction is the whole point — `doesNotExist`
         * is the only matcher that can tell them apart.
         */
        @Test
        @DisplayName("omits fieldErrors entirely rather than sending null or []")
        void omitsFieldErrorsEntirely() throws Exception {
            String response = mvc.perform(post("/probe/business"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PROBE_REFUSED"))
                .andExpect(jsonPath("$.fieldErrors").doesNotExist())
                .andReturn().getResponse().getContentAsString();

            assertThat(response)
                .as("the key must not appear in the JSON at all")
                .doesNotContain("fieldErrors");
        }

        @Test
        @DisplayName("keeps the business code and message rather than flattening them")
        void keepsTheBusinessCode() throws Exception {
            mvc.perform(post("/probe/business"))
                .andExpect(jsonPath("$.code").value("PROBE_REFUSED"))
                .andExpect(jsonPath("$.message").value("The probe refused this."))
                .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        /**
         * A missing or unparseable request parameter is handled by the parent
         * `ResponseEntityExceptionHandler`, and `handleExceptionInternal` is
         * overridden so it comes back in this shape rather than as Spring's
         * `ProblemDetail`. Without that override a client would meet two
         * different error formats from one service.
         */
        @Test
        @DisplayName("returns the same shape for failures the framework raises")
        void frameworkFailuresUseTheSameShape() throws Exception {
            String response = mvc.perform(post("/probe/param"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

            assertThat(response)
                .as("a ProblemDetail would carry `title` and `detail` instead")
                .doesNotContain("\"title\"")
                .contains("\"code\"")
                .contains("\"status\"")
                .contains("\"path\"");
        }

        @Test
        @DisplayName("returns the same shape for an unparseable body")
        void unparseableBodyUsesTheSameShape() throws Exception {
            String response = mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON)
                    .content("{ this is not json"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

            assertThat(response).contains("\"code\"").doesNotContain("\"title\"");
        }
    }

    @Nested
    @DisplayName("the envelope")
    class Envelope {

        /**
         * Six fields are non-negotiable, because a client that cannot find the
         * code has to branch on the status — and this system returns several
         * same-status failures that need opposite handling.
         */
        @Test
        @DisplayName("always carries timestamp, status, code, message and path")
        void alwaysCarriesTheEnvelope() throws Exception {
            for (String path : List.of("/probe/business", "/probe/param")) {
                mvc.perform(post(path))
                    .andExpect(jsonPath("$.timestamp").exists())
                    .andExpect(jsonPath("$.status").exists())
                    .andExpect(jsonPath("$.code").exists())
                    .andExpect(jsonPath("$.message").exists())
                    .andExpect(jsonPath("$.path").value(path));
            }
        }

        /**
         * A NUMERIC timestamp is what Jackson produces without java.time
         * support, and the difference is silent: both parse, but a client
         * doing `Date.parse(body.timestamp)` gets NaN from the numeric form.
         */
        @Test
        @DisplayName("serialises the timestamp as an ISO instant, not epoch millis")
        void timestampIsIso() throws Exception {
            String response = mvc.perform(post("/probe/business"))
                .andReturn().getResponse().getContentAsString();

            assertThat(response).contains("\"timestamp\":\"");
            assertThat(response).doesNotMatch(".*\"timestamp\":[0-9].*");
        }

        /**
         * The field names a client parses. Renaming any of them is a breaking
         * change for every consumer of every service, which is the kind of
         * thing worth failing a build over.
         */
        @Test
        @DisplayName("uses exactly the documented field names")
        void usesTheDocumentedFieldNames() throws Exception {
            String response = mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON)
                    .content(body("", "a@b.com", 1)))
                .andReturn().getResponse().getContentAsString();

            for (String key : List.of("timestamp", "status", "code", "message", "path",
                                      "fieldErrors")) {
                assertThat(response).as("key '%s'", key).contains("\"" + key + "\"");
            }
            assertThat(response).contains("\"field\"").contains("\"message\"");
        }

    }
}
