package com.ministore.common.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * What happens when a consumer throws — TASK-203.
 *
 * Until this existed, NOTHING in this project handled consumer failures. Every
 * listener got Spring Kafka's default: ten immediate attempts, then the record
 * logged at ERROR and the offset committed. The message was gone, with one log
 * line to show for it. docs/kafka-events.md has specified a retry ladder and
 * five dead-letter topics since TASK-008 and none of it was built.
 *
 * TASK-097 is what made that urgent rather than untidy: a persistently failing
 * InventoryReserved leaves an order at PENDING with its stock held, and nothing
 * surfaces anywhere.
 *
 * IN COMMON, because seven consumers across five services need identical
 * behaviour — well past the extract-at-two rule TASK-199 and TASK-200 set, and
 * the first thing in this project where the duplication would have been
 * sevenfold.
 *
 * WHAT THIS IMPLEMENTS is stages 1 and 4 of the documented four:
 *
 *   Stage 1, in-process  — 3 retries, 1s then 2s then 4s.  HERE.
 *   Stage 2, retry.5m    — deferred, see the Change Log.
 *   Stage 3, retry.30m   — deferred.
 *   Stage 4, {topic}.dlt — HERE.
 *
 * Stages 2 and 3 are non-blocking republish-with-delay, which Spring Kafka does
 * through @RetryableTopic — a PER-LISTENER annotation, so it cannot be shared
 * from here and would have to be applied at each of the seven anyway. They also
 * add ten topics to a single-broker setup and only help for outages lasting
 * minutes. The DLT is what converts "silently dropped" into "parked and
 * inspectable", which was the whole risk.
 *
 * THE afterName IS LOAD-BEARING AND WAS MISSING FROM THE FIRST VERSION, which
 * made this entire class a silent no-op. Proven by removing it: the context then
 * fails with "No qualifying bean of type DefaultErrorHandler".
 *
 * No service in this project declares its own KafkaTemplate — all six that use
 * Kafka rely on Boot's auto-configured one, order-service merely injecting it in
 * OutboxRelay. @ConditionalOnBean in an auto-configuration only sees beans
 * contributed by auto-configurations ordered EARLIER, so without the ordering
 * the condition evaluates before the template is registered and the handler is
 * never created. The symptom is "consumer failures are not handled" — precisely
 * the condition this class exists to fix, and undetectable without
 * KafkaErrorHandlingTest, which is why that test exists.
 *
 * afterName rather than after, to avoid a second optional dependency.
 * KafkaAutoConfiguration lives in spring-boot-kafka, a DIFFERENT artifact from
 * the spring-kafka this module declares, so naming the class would mean adding
 * a dependency purely to reference it in an annotation. The string form costs
 * nothing and tolerates the class being absent, which is the normal state in the
 * four services that have no Kafka.
 *
 * The package is org.springframework.boot.kafka.autoconfigure, NOT
 * org.springframework.boot.autoconfigure.kafka. Boot 4 split the
 * auto-configurations into per-technology modules, the same move that put
 * @AutoConfigureMockMvc in org.springframework.boot.webmvc.test.autoconfigure.
 * Verified against spring-boot-kafka-4.1.1.jar — the old Boot 3 path still
 * exists in jars sitting in the local repository, so a guess would have named
 * the wrong one and failed silently in exactly the same way.
 */
@AutoConfiguration(
    afterName = "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration")
@ConditionalOnClass(KafkaTemplate.class)
public class KafkaErrorHandlingAutoConfiguration {

    private static final Logger log =
        LoggerFactory.getLogger(KafkaErrorHandlingAutoConfiguration.class);

    /** The suffix kafka-events.md names: `{topic}.dlt`, not Spring's `.DLT`. */
    public static final String DLT_SUFFIX = ".dlt";

    private static final long FIRST_RETRY_DELAY_MS = 1_000L;
    private static final double BACKOFF_MULTIPLIER = 2.0;

    /** Three retries, so the delays are 1s, 2s, 4s and there are four deliveries. */
    private static final long MAX_RETRIES = 3L;

    /**
     * @param template the service's own KafkaTemplate, which every producing
     *                 service already has. @ConditionalOnBean rather than
     *                 constructing one: a template needs producer config this
     *                 module has no business choosing.
     */
    @Bean
    @ConditionalOnBean(KafkaTemplate.class)
    @ConditionalOnMissingBean(DefaultErrorHandler.class)
    public DefaultErrorHandler kafkaConsumerErrorHandler(KafkaTemplate<Object, Object> template) {
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer(template), backOff());

        // NON-RETRYABLE: straight to the DLT with no retries at all, which is
        // what kafka-events.md asks for — "Retrying these wastes time and
        // blocks the partition behind a message that will never succeed."
        //
        // Jackson's base type covers unparseable JSON and every mapping
        // failure. The two argument exceptions cover a payload that parses but
        // cannot be used: a malformed UUID, an unknown enum value.
        //
        // Deliberately NOT here: DataAccessException and its subclasses. A
        // constraint violation looks permanent and sometimes is, but the same
        // type covers a deadlock and a connection failure, which are exactly
        // what retrying fixes.
        handler.addNotRetryableExceptions(
            tools.jackson.core.JacksonException.class,
            IllegalArgumentException.class,
            NullPointerException.class);

        handler.setLogLevel(org.springframework.kafka.KafkaException.Level.ERROR);
        return handler;
    }

    /**
     * Publishes the failed record to `{topic}.dlt`.
     *
     * PARTITION -1, not the source partition, and this is the subtle part.
     * Spring's default resolver keeps the original partition number, which
     * fails outright when the DLT has fewer partitions than its source — and
     * ours do: `order-events` has 6 while a dead-letter topic sized for human
     * inspection does not need 6. Returning -1 lets the producer choose, and
     * since the original key is preserved, records for one key still land
     * together.
     *
     * The recoverer adds the diagnostic headers kafka-events.md asks for —
     * original topic, partition, offset, timestamp, exception class, message
     * and stack trace — without configuration. The ORIGINAL ENVELOPE is the
     * record value, untouched, which is what makes manual replay possible.
     */
    private static DeadLetterPublishingRecoverer recoverer(KafkaTemplate<Object, Object> template) {
        return new DeadLetterPublishingRecoverer(template,
            (ConsumerRecord<?, ?> record, Exception ex) -> {
                String dlt = record.topic() + DLT_SUFFIX;

                // ERROR, not warn. kafka-events.md: "A non-empty DLT is an
                // alert, not a log — every message in one is a business event
                // that never took effect." Until there is somewhere to alert,
                // this log line is the only signal, so it says everything a
                // human needs to find the record again.
                log.error("Parking a failed record in {}: topic={} partition={} offset={} "
                        + "key={} cause={}: {}",
                    dlt, record.topic(), record.partition(), record.offset(), record.key(),
                    ex.getClass().getName(), ex.getMessage());

                return new TopicPartition(dlt, -1);
            });
    }

    /**
     * 1s, 2s, 4s — the three delays kafka-events.md's stage 1 specifies.
     *
     * setMaxAttempts counts BACK-OFF INTERVALS, not deliveries, so 3 here means
     * four total attempts: the original plus three retries. Verified against
     * spring-core 7.0.9, where this method exists; it is recent enough that an
     * older Spring would need setMaxElapsedTime instead.
     *
     * Blocking, unlike stages 2 and 3. Seven seconds of delay on one partition
     * is acceptable; it is the multi-minute republish stages that would not be.
     */
    private static ExponentialBackOff backOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(FIRST_RETRY_DELAY_MS, BACKOFF_MULTIPLIER);
        backOff.setMaxAttempts(MAX_RETRIES);
        return backOff;
    }
}
