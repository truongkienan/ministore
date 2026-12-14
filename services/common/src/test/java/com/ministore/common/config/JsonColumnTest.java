package com.ministore.common.config;

import com.ministore.common.testsupport.RepoSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A String field mapped to JSONB must have a writer that produces JSON.
 *
 * <p>TASK-184 found the shape the hard way. {@code PaymentTransaction.provider_response} is a
 * String mapped with {@code @JdbcTypeCode(SqlTypes.JSON)}, and it was handed
 * {@code String.valueOf(map)} - Java's {@code {id=5O1..., status=CREATED}} rendering, which is
 * not JSON. Every PayPal order creation died at the INSERT with
 * {@code invalid input syntax for type json}, surfacing as a 409 that named nothing useful,
 * and the whole PayPal payment path was unreachable because of it.
 *
 * <p><b>THE TYPE IS THE WHOLE RISK, AND THAT IS WHY THIS TEST IS WORTH HAVING.</b> Measured
 * across every entity here: of the JSONB-mapped fields, most are
 * {@code Map<String, Object>} - {@code AuditLog.beforeState} and {@code afterState},
 * {@code OrderSagaStep.detail}, {@code ProductVariant.attributes} - and those are safe BY
 * CONSTRUCTION, because Hibernate serialises the Map itself and cannot produce a non-JSON
 * document. Only a <b>String</b> field hands the responsibility to whatever assigned it, where
 * a single {@code toString()} anywhere upstream is a runtime failure at the INSERT.
 *
 * <p>So this does not try to prove a writer correct, which is not decidable here. It pins the
 * two places where the question even arises, so a third cannot be added without someone
 * deciding it deliberately - the {@code RouteCoverageTest} family's shape, where the fix closes
 * an instance and the test closes the class.
 */
@DisplayName("a String column mapped to JSONB is a deliberate choice, not an accident")
class JsonColumnTest {

    /**
     * The two String fields mapped to JSONB, and why each is safe.
     *
     * <ul>
     *   <li>{@code OutboxEvent.payload} - written only by {@code AbstractOutboxRelay} through
     *       Jackson, and {@code EnvelopeCoverageTest} already guards that it is the single
     *       writer.
     *   <li>{@code PaymentTransaction.providerResponse} - the raw bytes PayPal sent, kept as
     *       they arrived rather than re-serialised (v11.80's rule, and TASK-184's fix).
     *       {@code PayPalOrdersClientTest} asserts the value parses as JSON.
     *   <li>{@code PayPalWebhookEvent.payload} - <b>this test found it on its first run</b>,
     *       which is the argument for having it. It is safe, and for exactly the reason the
     *       other two are: {@code PayPalWebhookController} takes {@code @RequestBody String},
     *       never a parsed object, so the stored value is the byte-for-byte document PayPal
     *       signed. That is load-bearing there for a second reason - re-serialising would
     *       produce a document equal in meaning and different in bytes, and the signature
     *       would stop verifying (v11.80).
     * </ul>
     */
    private static final Set<String> ALLOWED = Set.of(
        "OutboxEvent.payload",
        "PaymentTransaction.providerResponse",
        "PayPalWebhookEvent.payload");

    /** {@code @JdbcTypeCode(SqlTypes.JSON)} followed by the field it annotates. */
    private static final Pattern JSON_FIELD = Pattern.compile(
        "@JdbcTypeCode\\s*\\(\\s*SqlTypes\\.JSON\\s*\\)(?<between>[^;]*?)"
            + "private\\s+(?<type>[\\w.<>,\\s]+?)\\s+(?<name>\\w+)\\s*(?<init>=[^;]*)?;",
        Pattern.DOTALL);

    @Test
    @DisplayName("only the known String fields are mapped to JSONB")
    void onlyTheKnownStringFieldsAreMappedToJsonb() throws IOException {
        List<String> found = stringJsonFields();

        assertThat(found)
            .as("""
                A String field mapped to JSONB is only as correct as whatever assigns it, and \
                an assignment that is not JSON fails at the INSERT rather than at compile \
                time - which is how TASK-184's PayPal defect reached a 409 that named \
                nothing. Prefer Map<String, Object>, which Hibernate serialises itself and \
                which cannot carry a non-JSON document. If a String really is right - the \
                raw bytes of a provider's response, say - add it here with the reason, and \
                assert in that writer's own test that what it produces parses as JSON.""")
            .containsExactlyInAnyOrderElementsOf(ALLOWED);
    }

    @Test
    @DisplayName("the scan found its input")
    void theScanFoundItsInput() throws IOException {
        List<String> allJsonFields = new ArrayList<>();
        for (Path file : RepoSources.mainJava()) {
            Matcher m = JSON_FIELD.matcher(RepoSources.code(file));
            while (m.find()) {
                allJsonFields.add(m.group("name"));
            }
        }

        // Without this the comparison above passes for every possible input - the vacuous pass
        // v11.41, v11.59 and v12.6 each shipped once.
        assertThat(allJsonFields)
            .as("the entities between them map several fields to JSONB")
            .hasSizeGreaterThanOrEqualTo(5);
        assertThat(allJsonFields)
            .as("a spot check that the scan reads real entity source, not an empty list")
            .contains("attributes", "beforeState", "payload");
    }

    private static List<String> stringJsonFields() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : RepoSources.mainJava()) {
            String code = RepoSources.code(file);
            Matcher m = JSON_FIELD.matcher(code);
            while (m.find()) {
                if ("String".equals(m.group("type").strip())) {
                    String owner = file.getFileName().toString().replace(".java", "");
                    found.add(owner + "." + m.group("name"));
                }
            }
        }
        return found;
    }
}
