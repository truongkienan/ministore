package com.ministore.common.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TASK-167. Counts attempts, because that is the only thing distinguishing a retry from a call
 * that happened to succeed.
 *
 * <p>v11.74's rule in a different setting: a cache could only be measured by counting requests,
 * because comparing the two results passed even with the cache deleted. The same holds here -
 * asserting the returned value proves nothing about how many attempts produced it.
 */
@DisplayName("One retry, only for failures that may not recur")
class TransientRetryTest {

    private static final Predicate<RuntimeException> ALWAYS_TRANSIENT = ex -> true;
    private static final Predicate<RuntimeException> NEVER_TRANSIENT = ex -> false;

    @Test
    @DisplayName("a call that succeeds is made exactly once")
    void aSuccessfulCallIsMadeOnce() {
        AtomicInteger calls = new AtomicInteger();

        String result = TransientRetry.once("probe", ALWAYS_TRANSIENT, () -> {
            calls.incrementAndGet();
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(calls)
            .as("a helper that called twice on success would double every gRPC round trip in "
                + "normal operation, which is the opposite of the point")
            .hasValue(1);
    }

    @Test
    @DisplayName("a transient failure is retried once and the second answer is returned")
    void aTransientFailureIsRetriedOnce() {
        AtomicInteger calls = new AtomicInteger();

        String result = TransientRetry.once("probe", ALWAYS_TRANSIENT, () -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("cold");
            }
            return "warm";
        });

        assertThat(result)
            .as("the whole purpose: the second attempt's answer reaches the caller")
            .isEqualTo("warm");
        assertThat(calls).hasValue(2);
    }

    @Test
    @DisplayName("the supplier is re-invoked, which is what gives the retry a fresh deadline")
    void theSupplierIsReInvokedRatherThanAPreparedCallReused() {
        List<String> prepared = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        TransientRetry.once("probe", ALWAYS_TRANSIENT, () -> {
            // Stands in for stub.withDeadlineAfter(...): building the call is part of the
            // supplier, so each attempt builds its own.
            prepared.add("deadline-" + prepared.size());
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("deadline exceeded");
            }
            return "ok";
        });

        assertThat(prepared)
            .as("a gRPC deadline covers the ENTIRE RPC including retries, so attempt two must "
                + "build its own stub. Had the helper taken a prepared call instead of a "
                + "Supplier, the retry would inherit the remains of the first deadline - which "
                + "is exactly why channel-level retryPolicy cannot fix a cold start")
            .containsExactly("deadline-0", "deadline-1");
    }

    @Test
    @DisplayName("a failure the predicate rejects is not retried and propagates unchanged")
    void aNonTransientFailureIsNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException refusal = new IllegalStateException("PERMISSION_DENIED");

        assertThatThrownBy(() -> TransientRetry.once("probe", NEVER_TRANSIENT, () -> {
            calls.incrementAndGet();
            throw refusal;
        }))
            .as("the ORIGINAL exception must reach the caller, not a wrapper: all four clients "
                + "inspect the gRPC status code to decide what to log and what to raise")
            .isSameAs(refusal);

        assertThat(calls)
            .as("retrying an authorization failure or a business answer makes the shopper wait "
                + "twice as long for a result guaranteed to be identical")
            .hasValue(1);
    }

    @Test
    @DisplayName("a second failure propagates rather than being retried again")
    void aSecondFailureIsNotRetriedAgain() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> TransientRetry.once("probe", ALWAYS_TRANSIENT, () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("still cold");
        }))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("still cold");

        assertThat(calls)
            .as("ONE retry, not a loop: a request thread with a shopper waiting on it means the "
                + "latency budget is bounded at two attempts by design")
            .hasValue(2);
    }

    @Test
    @DisplayName("the predicate sees the exception, so a caller can inspect a status code")
    void thePredicateSeesTheException() {
        List<String> seen = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        Supplier<String> call = () -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("UNAVAILABLE");
            }
            return "ok";
        };

        TransientRetry.once("probe", ex -> {
            seen.add(ex.getMessage());
            return true;
        }, call);

        assertThat(seen)
            .as("the four gRPC clients decide transience from StatusRuntimeException's code, so "
                + "the exception itself has to reach the predicate")
            .containsExactly("UNAVAILABLE");
    }
}
