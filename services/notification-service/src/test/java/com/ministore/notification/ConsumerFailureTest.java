package com.ministore.notification;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That THIS service's consumer failures are parked rather than dropped —
 * TASK-151.
 *
 * ---------------------------------------------------------------------------
 * THE ELEVENTH SERVICE WAS NEVER ASKED THIS QUESTION.
 * ---------------------------------------------------------------------------
 * TASK-203 built one `DefaultErrorHandler` in `common` and order-service's
 * `KafkaErrorHandlingTest` asserts it is wired THERE. That test's own comment
 * explains why such a test is needed at all: nothing else injects the handler,
 * so every other test stays green if the bean is never created, and
 * `@ConditionalOnBean(KafkaTemplate.class)` plus auto-configuration ordering
 * makes absence a real possibility rather than a theoretical one.
 *
 * notification-service arrived in TASK-110, five tasks after that. Nobody
 * re-ran the question, and **a test inside order-service cannot answer it** —
 * which is the whole reason `DeadLetterTopicCoverageTest` exists in `common`
 * for the declaration half.
 *
 * ---------------------------------------------------------------------------
 * AND THIS SERVICE IS THE ONE CASE THE CONDITION HAS NEVER COVERED: IT
 * PRODUCES NOTHING.
 * ---------------------------------------------------------------------------
 * Every other consuming service also publishes — each has an outbox table and
 * a relay, which `OutboxPairingTest` lists: catalog, customer-auth, inventory,
 * order and payment. This service consumes only. So it is the only service
 * where "does a `KafkaTemplate` exist?" is not answered by the service plainly
 * needing one, and the error handler is `@ConditionalOnBean` on exactly that.
 *
 * Boot's `KafkaAutoConfiguration` registers a template regardless of whether
 * anything sends — but that is an inference about another project's code, and
 * v11.95 is the record of what inference is worth here: three registry entries
 * written from it were wrong and every test passed anyway. So it is measured.
 */
@SpringBootTest
@DisplayName("a failing consume is parked, in the one service that only consumes")
class ConsumerFailureTest {

    /**
     * TASK-115 wired a resource server, so `customerJwtDecoder` must build
     * before this context starts — even for a class that makes no HTTP
     * request. Without the key every test in the module fails at bean
     * creation, naming neither the yaml nor the property (v11.77).
     */
    @DynamicPropertySource
    static void customerToken(DynamicPropertyRegistry registry) {
        CustomerTokenFixture.register(registry);
    }

    @Autowired private DefaultErrorHandler errorHandler;
    @Autowired private KafkaListenerEndpointRegistry registry;
    @Autowired private Map<String, NewTopic> declaredTopics;

    /**
     * THE BEAN EXISTS HERE, which is the measurement this class was written
     * for.
     *
     * A consumer-only service still gets Boot's `KafkaTemplate`, so
     * `@ConditionalOnBean` is satisfied and the handler is created. Had it not
     * been, this service's four retries and its DLT parking would have been
     * absent since TASK-113 — every failed notification logged once at ERROR
     * by Spring Kafka's default and gone.
     */
    @Test
    @DisplayName("the shared handler from common reaches a service that publishes nothing")
    void theSharedErrorHandlerBeanIsCreated() {
        assertThat(errorHandler).isNotNull();
        assertThat(errorHandler.getClass())
            .as("the shared one, not a service-local override")
            .isEqualTo(DefaultErrorHandler.class);
    }

    /**
     * And both listener containers actually use it.
     *
     * Two independent failures, as order-service's equivalent records: a bean
     * never created, and a bean created but not wired. Boot wires a single
     * `CommonErrorHandler` into the default container factory implicitly, which
     * is worth pinning precisely because it is implicit.
     */
    @Test
    @DisplayName("both listener containers use it")
    void everyListenerContainerUsesTheSharedHandler() {
        assertThat(registry.getAllListenerContainers())
            .as("no listener containers at all would make this test vacuous")
            .hasSizeGreaterThanOrEqualTo(2);

        for (MessageListenerContainer container : registry.getAllListenerContainers()) {
            assertThat(((AbstractMessageListenerContainer<?, ?>) container)
                .getCommonErrorHandler())
                .as("container %s", container.getListenerId())
                .isSameAs(errorHandler);
        }
    }

    /**
     * BOTH DEAD-LETTER TOPICS ARE DECLARED BY THIS SERVICE — the gap TASK-151
     * closed.
     *
     * They were declared by nobody here until now, and parking worked anyway:
     * `order-events.dlt` exists because cart, inventory and payment each
     * declare it, and `payment-events.dlt` because order-service does. **The
     * rule was satisfied by coincidence**, and a coincidence is not a
     * guarantee — under Kubernetes (Phase 17) there is no startup ordering at
     * all, and a consumer that fails before its parking space exists has the
     * recoverer's own publish fail, which turns the one mechanism against
     * silent loss into another source of it.
     *
     * Asserted against the `NewTopic` beans rather than by concatenating
     * strings, for the reason order-service's equivalent records: an earlier
     * draft there checked that `"order-events" + ".dlt"` equals
     * `"order-events.dlt"`, which passes with no topics declared at all.
     */
    @Test
    @DisplayName("both dead-letter topics are declared here, not left to other services")
    void bothDeadLetterTopicsAreDeclaredAsBeans() {
        assertThat(declaredTopics.values())
            .extracting(NewTopic::name)
            .contains("order-events.dlt", "payment-events.dlt");
    }

    /**
     * One partition each, against `order-events`' and `payment-events`' six.
     *
     * This is why the recoverer resolves to partition -1 rather than keeping
     * the source partition: a record from partition 4 has nowhere to go in a
     * one-partition topic, and Spring's default resolver would try exactly
     * that. The two decisions only make sense together, so a change to either
     * should break this.
     */
    @Test
    @DisplayName("sized for inspection, not throughput — which is why partition -1 matters")
    void theDeadLetterTopicsHaveASinglePartition() {
        for (NewTopic topic : declaredTopics.values()) {
            if (topic.name().endsWith(".dlt")) {
                assertThat(topic.numPartitions())
                    .as("partitions of %s", topic.name())
                    .isEqualTo(1);
            }
        }
    }

    /**
     * AND NO NewTopic FOR THE TOPICS THEMSELVES, which is the other half of
     * the rule and the easier one to get wrong while fixing this.
     *
     * A consumer that declares its producer's topic can create it with the
     * wrong partition count and silently break the ordering that keying
     * depends on — the defect TASK-202 recorded, where `order-events` was
     * declared at 3 against the specified 6 and was harmless only because
     * another service won the race.
     */
    @Test
    @DisplayName("and declares neither topic it consumes — those belong to their producers")
    void itDeclaresNeitherSourceTopic() {
        assertThat(declaredTopics.values())
            .extracting(NewTopic::name)
            .doesNotContain("order-events", "payment-events");
    }
}
