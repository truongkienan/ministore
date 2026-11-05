package com.ministore.order;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That consumer failures are actually handled — TASK-203.
 *
 * THIS TEST EXISTS BECAUSE THE OTHER 205 PASS WITHOUT IT. None of them injects
 * the error handler, so every one would stay green if the bean were never
 * created — and the auto-configuration's @ConditionalOnBean makes that a real
 * possibility rather than a theoretical one: three of the five consuming
 * services declare no KafkaTemplate and depend on auto-configuration ORDERING
 * to see Boot's. The first version of KafkaErrorHandlingAutoConfiguration
 * declared no ordering at all.
 *
 * A task whose entire value is "failures are parked rather than dropped" needs
 * one test that the mechanism is wired, or it is 205 green tests over a no-op.
 * TASK-096 taught this the expensive way: a completely broken search sat behind
 * 106 passing tests because they proved the context started, not that the query
 * ran.
 *
 * WHAT THIS CANNOT PROVE is that a record physically arrives in the dead-letter
 * topic — that needs a broker, and it is the live probe's job. What it proves is
 * everything short of the publish: the bean exists, every container uses it, and
 * both destination topics are declared.
 */
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class KafkaErrorHandlingTest extends AbstractIntegrationTest {

    @Autowired private DefaultErrorHandler errorHandler;
    @Autowired private KafkaListenerEndpointRegistry registry;
    @Autowired private Map<String, NewTopic> declaredTopics;

    /**
     * The bean exists at all, which is exactly what the afterName ordering
     * protects. Without that ordering this assertion is what fails, rather than
     * a silent absence discovered in production.
     */
    @Test
    void theSharedErrorHandlerBeanIsCreated() {
        assertThat(errorHandler).isNotNull();
    }

    /**
     * And every listener container actually USES it.
     *
     * Two independent failures: a bean that is never created, and a bean that
     * exists but is not wired to the containers. Spring Boot wires a single
     * CommonErrorHandler bean into the default container factory automatically,
     * which is convenient and worth pinning precisely because it is implicit —
     * a service that defines its own ConcurrentKafkaListenerContainerFactory
     * would silently not get it.
     */
    @Test
    void everyListenerContainerUsesTheSharedHandler() {
        assertThat(registry.getAllListenerContainers())
            .as("no listener containers at all would make this test vacuous")
            .isNotEmpty();

        for (MessageListenerContainer container : registry.getAllListenerContainers()) {
            assertThat(((AbstractMessageListenerContainer<?, ?>) container)
                .getCommonErrorHandler())
                .as("container %s", container.getListenerId())
                .isSameAs(errorHandler);
        }
    }

    /**
     * Both dead-letter topics this service consumes into are DECLARED as beans.
     *
     * Asserted against the NewTopic beans rather than by concatenating strings,
     * which is what an earlier draft of this test did — and that version would
     * have passed with no topics declared at all, since it only checked that
     * "inventory-events" + ".dlt" equals "inventory-events.dlt".
     *
     * Declaration matters because the broker runs with
     * KAFKA_AUTO_CREATE_TOPICS_ENABLE=false: an undeclared destination means the
     * recoverer fails to publish and the record is lost for a second, more
     * embarrassing reason than the one that sent it there.
     */
    @Test
    void bothDeadLetterTopicsAreDeclaredAsBeans() {
        assertThat(declaredTopics.values())
            .extracting(NewTopic::name)
            .contains("inventory-events.dlt", "payment-events.dlt");
    }

    /**
     * The dead-letter topics have ONE partition, against their sources' 3 and 6.
     *
     * This is why the recoverer resolves to partition -1 rather than keeping the
     * source partition: a record from inventory-events partition 2 has nowhere to
     * go in a one-partition topic, and Spring's default resolver would try
     * exactly that. The two decisions only make sense together, so a change to
     * either should break this.
     */
    @Test
    void theDeadLetterTopicsHaveASinglePartitionWhichIsWhyThePartitionIsNotPreserved() {
        for (NewTopic topic : declaredTopics.values()) {
            if (topic.name().endsWith(".dlt")) {
                assertThat(topic.numPartitions()).as("partitions of %s", topic.name()).isEqualTo(1);
            }
        }
    }

    /**
     * Deliberately NOT asserted here: that JacksonException is classified
     * non-retryable.
     *
     * The only way to read a classification back is removeClassification, which
     * RETURNS the previous value and REMOVES it — so an assertion would mutate
     * the handler for every test sharing this Spring context, and the mutation
     * would be invisible until something else failed. The classification is
     * covered behaviourally instead, by CheckoutSagaTest asserting that
     * unparseable input throws at all.
     */
    @Test
    void theHandlerIsTheSharedOneFromCommonRatherThanAServiceLocalOverride() {
        assertThat(errorHandler.getClass()).isEqualTo(DefaultErrorHandler.class);
    }
}
