package com.ministore.common.client;

import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One retry for a call that failed in a way that may not fail again - TASK-167.
 *
 * <p><b>Why this exists at all, measured rather than assumed.</b> TASK-166 brought the system up
 * in containers and the first cart write failed with gRPC <b>{@code DEADLINE_EXCEEDED}</b>, not
 * {@code UNAVAILABLE}: the channel to catalog-service connected perfectly and the deliberately
 * short 3-second deadline expired against a <b>cold JVM</b>. The second attempt, seconds later,
 * returned a normal business answer.
 *
 * <p><b>No amount of startup ordering fixes that.</b> {@code depends_on: service_healthy} gets
 * catalog <i>started</i> and the call still fails, because the cost is a JIT-cold server rather
 * than a missing one. That is precisely what TASK-167 means by "the cases ordering alone cannot
 * solve", and it is the whole justification for this class.
 *
 * <p><b>Why not gRPC's own {@code retryPolicy}, which exists and is declarative?</b> Because
 * <b>a gRPC deadline covers the entire RPC including every retry attempt.</b> A 3-second
 * deadline consumed by attempt one leaves nothing for attempt two, so channel-level retry
 * cannot help with the one failure mode actually observed. Retrying here, around the call,
 * means each attempt gets a <b>fresh deadline</b> - which is the only arrangement that helps.
 *
 * <p><b>Why no gRPC types in this class.</b> {@code common} has no gRPC dependency and should
 * not gain one for four call sites in two services; {@code contracts} has gRPC but its
 * {@code src/main} holds only {@code .proto}, and hand-written client behaviour would change
 * what that module is. So the caller supplies the predicate and this stays a plain retry,
 * testable with no broker, no channel and no container.
 *
 * <p><b>The accepted cost is latency, and it is bounded and real.</b> One extra attempt doubles
 * the worst case - two 3-second deadlines is 6 seconds on a request a shopper is waiting on.
 * That is worse than a fast 503 for a <i>persistent</i> outage and better for a transient one,
 * and the predicate is what keeps it to transient cases: a wrong token or an unknown variant
 * must never be retried, because the second answer is guaranteed to match the first and the
 * shopper simply waits twice as long for it.
 *
 * <p>Reversal trigger: if a transient failure ever becomes common enough that the doubled
 * latency is felt in normal operation, the answer is not more retries - it is a readiness gate
 * that keeps a cold instance out of rotation until it has served one warm-up call.
 */
public final class TransientRetry {

    private static final Logger log = LoggerFactory.getLogger(TransientRetry.class);

    private TransientRetry() {
    }

    /**
     * Runs {@code call}, and runs it once more if it throws something {@code transient} accepts.
     *
     * <p>The call is a {@link Supplier} rather than a prepared object on purpose: a gRPC stub's
     * deadline is applied when the call is built, so re-invoking the supplier is what gives the
     * second attempt a <b>fresh deadline</b> instead of the remains of the first one.
     *
     * @param label what is being called, for the log line when a retry happens
     * @param transient_ true if the exception may not recur - never true for an authorization
     *     failure or a business answer
     */
    public static <T> T once(String label, Predicate<RuntimeException> transient_,
                             Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException first) {
            if (!transient_.test(first)) {
                throw first;
            }
            // At INFO, not WARN: a single retried call is the mechanism working, and a warning
            // for every cold start trains people to ignore the log. A SECOND failure is the
            // caller's to report, and every caller here turns it into a 503.
            log.info("{} failed transiently ({}); retrying once with a fresh deadline",
                label, first.getMessage());
            return call.get();
        }
    }
}
