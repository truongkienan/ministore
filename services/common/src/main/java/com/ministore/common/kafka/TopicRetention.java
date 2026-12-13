package com.ministore.common.kafka;

import java.time.Duration;
import java.util.Map;

/**
 * How long each topic keeps its records — TASK-214.
 *
 * ---------------------------------------------------------------------------
 * THE DOCUMENT SAID ONE THING AND THE BROKER DID ANOTHER, FOR TWELVE TOPICS.
 * ---------------------------------------------------------------------------
 * `docs/kafka-events.md` has specified a retention per topic since TASK-008.
 * None of it was configured: measured on a live broker by TASK-153, **no
 * `NewTopic` in this project called `.config(...)` at all**, so the broker
 * default `log.retention.hours=168` applied to every topic — seven days each.
 * Three of the six matched the document by coincidence.
 *
 * Two divergences mattered. `audit-events` is the audit trail and kept a
 * fifty-second of its stated year. And **every dead-letter topic kept 7 days
 * where the document says 30** — so a parked business event, which TASK-152
 * made alertable precisely because it never took effect, was deleted a week
 * later whether or not anyone had looked at it.
 *
 * ---------------------------------------------------------------------------
 * WHY THE VALUES LIVE HERE RATHER THAN IN EACH KafkaConfig.
 * ---------------------------------------------------------------------------
 * Thirteen `NewTopic` declarations are spread across eight services and
 * **four topics are declared by more than one of them** — `order-events.dlt`
 * has four declarers. Kafka applies a topic config only at CREATION, so
 * whichever declaration wins the race wins permanently; two declarers
 * disagreeing about retention is therefore a silent coin toss, exactly the
 * property `TopicDeclarationTest` already guards for partition counts.
 *
 * Declaring the value once removes the disagreement by construction instead of
 * asserting it afterwards. A service asks for its topic's retention; it does
 * not choose one.
 *
 * ---------------------------------------------------------------------------
 * A CONFIG HERE ONLY AFFECTS A TOPIC THAT DOES NOT EXIST YET.
 * ---------------------------------------------------------------------------
 * This fixes a fresh environment and leaves every already-created topic exactly
 * as it was. Existing topics need an explicit `kafka-configs --alter`, which is
 * a change to the running system rather than to this file — see
 * `infra/kafka/apply-retention.sh` and the verified run in
 * `docs/kafka-events.md`.
 */
public final class TopicRetention {

    /** `{topic}.dlt`, which the document gives a single retention for. */
    public static final String DLT_SUFFIX = ".dlt";

    private static final String SEVEN_DAYS = millis(Duration.ofDays(7));
    private static final String THIRTY_DAYS = millis(Duration.ofDays(30));
    private static final String ONE_YEAR = millis(Duration.ofDays(365));

    /**
     * Straight from `docs/kafka-events.md`'s topic table, and asserted against
     * it by {@code TopicDeclarationTest} so the two cannot drift apart.
     */
    private static final Map<String, String> BY_TOPIC = Map.of(
        "customer-events", SEVEN_DAYS,
        "product-events", SEVEN_DAYS,
        "inventory-events", SEVEN_DAYS,
        "order-events", THIRTY_DAYS,
        "payment-events", THIRTY_DAYS,
        "audit-events", ONE_YEAR);

    private TopicRetention() {
    }

    /**
     * The `retention.ms` value for a topic.
     *
     * THROWS on an unknown name rather than defaulting, which is the same trade
     * {@code AbstractOutboxRelay.topicFor} makes and for the same reason: a
     * default would silently give a new topic the wrong window, and a wrong
     * retention is invisible until the day someone needs to replay. A startup
     * failure naming the topic is loud and cheap.
     */
    public static String forTopic(String topic) {
        if (topic.endsWith(DLT_SUFFIX)) {
            return THIRTY_DAYS;
        }
        String retention = BY_TOPIC.get(topic);
        if (retention == null) {
            throw new IllegalArgumentException(
                "No retention is specified for topic '" + topic + "'. Add it to "
                    + "docs/kafka-events.md's table and to TopicRetention, rather than "
                    + "letting the broker default decide.");
        }
        return retention;
    }

    /** Every topic name with a retention of its own, for the guards. */
    public static Map<String, String> declared() {
        return BY_TOPIC;
    }

    /** Milliseconds as Kafka wants them: a decimal string. */
    private static String millis(Duration duration) {
        return Long.toString(duration.toMillis());
    }
}
