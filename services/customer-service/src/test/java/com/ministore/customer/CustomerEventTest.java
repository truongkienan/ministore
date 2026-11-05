package com.ministore.customer;

import com.ministore.customer.client.AddressHierarchyClient;
import com.ministore.customer.event.CustomerEventListener;
import com.ministore.customer.event.CustomerRegisteredPayload;
import com.ministore.customer.service.CustomerSetupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The customer-events consumer, TASK-088.
 *
 * Called directly rather than through a broker. The listener takes a raw JSON
 * String, so an embedded Kafka would add thirty seconds to prove the same
 * assertions — and the test yml keeps listeners from starting precisely so this
 * is the only path in.
 *
 * What it must get right is narrow and entirely about not falling over: an
 * outbox delivers at-least-once, and every guard in this class exists because a
 * thrown exception escapes the listener, gets retried ten times, and is then
 * dropped by the error handler. v6.8 records that happening for real.
 */
class CustomerEventTest extends AbstractIntegrationTest {

    @Autowired private CustomerEventListener listener;
    @Autowired private CustomerSetupService setup;

    @MockitoBean private AddressHierarchyClient addresses;

    private final UUID customerId = UUID.randomUUID();

    @Test
    void aCustomerRegisteredEventCreatesTheProfile() {
        listener.onCustomerEvent(registered(customerId, "alice@example.com", "Alice"));

        assertThat(profileCount()).isEqualTo(1);
        assertThat(emailOf(customerId)).isEqualTo("alice@example.com");
        assertThat(fullNameOf(customerId)).isEqualTo("Alice");
    }

    /**
     * The requirement kafka-events.md puts on every consumer, because outbox
     * delivery is at-least-once by design. Idempotency here is a database
     * constraint — ON CONFLICT DO NOTHING — not application logic, so a
     * redelivery cannot race its way past a read-then-write check.
     */
    @Test
    void aRedeliveredEventChangesNothing() {
        String event = registered(customerId, "alice@example.com", "Alice");

        listener.onCustomerEvent(event);
        listener.onCustomerEvent(event);
        listener.onCustomerEvent(event);

        assertThat(profileCount()).isEqualTo(1);
    }

    /** The boolean is what makes "already existed" observable rather than inferred. */
    @Test
    void createIfAbsentReportsWhetherItActuallyInserted() {
        CustomerRegisteredPayload payload = new CustomerRegisteredPayload(
            customerId, "alice@example.com", "Alice", Instant.now());

        assertThat(setup.createIfAbsent(payload)).isTrue();
        assertThat(setup.createIfAbsent(payload)).isFalse();
    }

    /**
     * A later event must not overwrite the profile. customer-auth-service owns
     * email, but it owns it by EVENT — and CustomerRegistered is the creation
     * event, not an update. Treating a redelivery as an update would let a
     * replayed old message undo a newer change.
     */
    @Test
    void aRedeliveryWithDifferentFieldsDoesNotOverwriteTheExistingProfile() {
        listener.onCustomerEvent(registered(customerId, "alice@example.com", "Alice"));
        listener.onCustomerEvent(registered(customerId, "changed@example.com", "Changed"));

        assertThat(profileCount()).isEqualTo(1);
        assertThat(emailOf(customerId)).isEqualTo("alice@example.com");
        assertThat(fullNameOf(customerId)).isEqualTo("Alice");
    }

    // --- the guards ---
    //
    // These used to exist "to stop a throw escaping the listener", because an
    // escaping throw meant ten retries and then a silently dropped message.
    // TASK-203 changed what a throw costs: common's DefaultErrorHandler parks
    // the record in customer-events.dlt. So the guards now split in two — a
    // parse failure SHOULD escape, and a well-formed record this consumer has
    // no rule for should not.

    /**
     * UNPARSEABLE INPUT THROWS, inverting what this test used to assert.
     *
     * The throw is how the record reaches customer-events.dlt: JacksonException
     * is classified non-retryable, so it is parked immediately with no retries
     * rather than dropped after ten.
     */
    @Test
    void unparseableJsonThrowsSoTheErrorHandlerCanParkIt() {
        assertThatThrownBy(() -> listener.onCustomerEvent("{not json at all"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        assertThat(profileCount()).isZero();
    }

    /**
     * The v6.8 defect, guarded from the start here. ProductEventListener switched
     * on a null eventType, which threw OUTSIDE its try, escaped the listener, and
     * was retried ten times before the error handler dropped the message.
     */
    @Test
    void anEventWithNoEventTypeIsSkippedRatherThanThrown() {
        String noType = """
            {"eventId":"%s","schemaVersion":1,"occurredAt":"2026-10-27T00:00:00Z",
             "aggregateType":"Customer","aggregateId":"%s","correlationId":"c-1",
             "payload":{"customerId":"%s","email":"a@b.c","fullName":"A",
                        "registeredAt":"2026-10-27T00:00:00Z"}}
            """.formatted(UUID.randomUUID(), customerId, customerId);

        assertThatCode(() -> listener.onCustomerEvent(noType)).doesNotThrowAnyException();
        assertThat(profileCount()).isZero();
    }

    @Test
    void anEventWithNoPayloadIsSkippedRatherThanThrown() {
        String noPayload = """
            {"eventId":"%s","eventType":"CustomerRegistered","schemaVersion":1,
             "occurredAt":"2026-10-27T00:00:00Z","aggregateType":"Customer",
             "aggregateId":"%s","correlationId":"c-1"}
            """.formatted(UUID.randomUUID(), customerId);

        assertThatCode(() -> listener.onCustomerEvent(noPayload)).doesNotThrowAnyException();
        assertThat(profileCount()).isZero();
    }

    /**
     * Without this guard the insert would fail on a NOT NULL primary key and the
     * exception would escape — a malformed producer message becoming ten retries
     * and a dropped record.
     */
    @Test
    void aPayloadWithNoCustomerIdIsSkippedRatherThanThrown() {
        String noId = """
            {"eventId":"%s","eventType":"CustomerRegistered","schemaVersion":1,
             "occurredAt":"2026-10-27T00:00:00Z","aggregateType":"Customer",
             "aggregateId":"%s","correlationId":"c-1",
             "payload":{"email":"a@b.c","fullName":"A",
                        "registeredAt":"2026-10-27T00:00:00Z"}}
            """.formatted(UUID.randomUUID(), customerId);

        assertThatCode(() -> listener.onCustomerEvent(noId)).doesNotThrowAnyException();
        assertThat(profileCount()).isZero();
    }

    /**
     * Only CustomerRegistered creates a profile. An unrecognised type is ignored
     * rather than rejected, so customer-auth-service can add events to the topic
     * without this consumer needing to know about them first.
     */
    @Test
    void anUnknownEventTypeIsIgnoredAndCreatesNothing() {
        String unknown = """
            {"eventId":"%s","eventType":"CustomerEmailChanged","schemaVersion":1,
             "occurredAt":"2026-10-27T00:00:00Z","aggregateType":"Customer",
             "aggregateId":"%s","correlationId":"c-1",
             "payload":{"customerId":"%s","email":"new@example.com","fullName":"A",
                        "registeredAt":"2026-10-27T00:00:00Z"}}
            """.formatted(UUID.randomUUID(), customerId, customerId);

        assertThatCode(() -> listener.onCustomerEvent(unknown)).doesNotThrowAnyException();
        assertThat(profileCount()).isZero();
    }

    // --- helpers ---

    private static String registered(UUID customerId, String email, String fullName) {
        return """
            {"eventId":"%s","eventType":"CustomerRegistered","schemaVersion":1,
             "occurredAt":"2026-10-27T00:00:00Z","aggregateType":"Customer",
             "aggregateId":"%s","correlationId":"c-1",
             "payload":{"customerId":"%s","email":"%s","fullName":"%s",
                        "registeredAt":"2026-10-27T00:00:00Z"}}
            """.formatted(UUID.randomUUID(), customerId, customerId, email, fullName);
    }

    private int profileCount() {
        return jdbc.queryForObject("SELECT count(*) FROM customers", Integer.class);
    }

    private String emailOf(UUID id) {
        return jdbc.queryForObject(
            "SELECT email FROM customers WHERE id = ?", String.class, id);
    }

    private String fullNameOf(UUID id) {
        return jdbc.queryForObject(
            "SELECT full_name FROM customers WHERE id = ?", String.class, id);
    }
}
