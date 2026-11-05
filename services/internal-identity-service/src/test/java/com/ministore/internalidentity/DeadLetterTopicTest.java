package com.ministore.internalidentity;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That audit-events.dlt will actually be created — TASK-203.
 *
 * THIS TEST EXISTS BECAUSE THE BEAN ALONE WAS NOT ENOUGH, and nothing caught
 * it. TASK-203 added an auditEventsDlt() NewTopic bean to this service, and the
 * topic was never created, because application.yml carried
 * `spring.kafka.admin.auto-create: false`. KafkaAdmin then ignores every
 * NewTopic bean in the context.
 *
 * The setting was CORRECT when it was added — its comment read "no NewTopic
 * bean anywhere in this service", and a consumer that declares its producer's
 * topic can silently create it with the wrong partition count. TASK-203 made
 * the comment false without noticing the setting.
 *
 * Nothing failed and nothing logged. It was found by a live probe listing the
 * broker's topics, where five of six .dlt topics existed and this one did not,
 * and the only consequence would have been the recoverer failing to publish —
 * losing the record for a second reason after the one that sent it there.
 *
 * So this asserts BOTH halves of the requirement, because either alone is
 * satisfied by a broken configuration.
 */
class DeadLetterTopicTest extends AbstractIntegrationTest {

    @Autowired private Map<String, NewTopic> declaredTopics;

    /** Half one: the bean exists. */
    @Test
    void theAuditEventsDeadLetterTopicIsDeclared() {
        assertThat(declaredTopics.values())
            .extracting(NewTopic::name)
            .contains("audit-events.dlt");
    }

    /**
     * Half two, and the half that was missing: KafkaAdmin is allowed to create
     * it. A NewTopic bean with auto-create disabled is inert, which is exactly
     * the state this service shipped in until a live probe caught it.
     *
     * READS THE PRODUCTION application.yml AS A FILE, not the Spring
     * Environment, and that is not laziness. AbstractIntegrationTest sets
     * `spring.kafka.admin.auto-create=false` through @DynamicPropertySource —
     * deliberately, so tests do not hang trying to create topics against the
     * dead broker at localhost:1 — so the injected KafkaProperties can NEVER
     * show the production value. An assertion against the Environment here is
     * structurally unsatisfiable, which is how the first draft of this test
     * failed.
     *
     * Surefire runs with the module directory as its working directory, so this
     * path resolves without a classpath lookup that the test resources could
     * shadow.
     */
    @Test
    void theProductionConfigDoesNotDisableTopicCreation() throws Exception {
        String yml = java.nio.file.Files.readString(
            java.nio.file.Path.of("src/main/resources/application.yml"));

        assertThat(yml)
            .as("spring.kafka.admin.auto-create must not be false while this "
                + "service declares any NewTopic bean — a disabled KafkaAdmin "
                + "makes every one of them inert, silently")
            .doesNotContain("auto-create: false");
    }

    /**
     * And this service still declares ONLY its dead-letter topic, never
     * audit-events itself — which is what makes enabling auto-create safe. The
     * original reason for disabling it was that a consumer must not create its
     * producer's topic with the wrong shape; that risk returns the moment this
     * assertion fails.
     */
    @Test
    void itDeclaresOnlyItsOwnDeadLetterTopicAndNotTheSourceTopic() {
        assertThat(declaredTopics.values())
            .extracting(NewTopic::name)
            .doesNotContain("audit-events");
    }
}
