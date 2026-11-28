package com.ministore.order.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The order lifecycle, exhaustively and in milliseconds — TASK-156.
 *
 * WHY THIS EXISTS WHEN THE MACHINE IS ALREADY TESTED. `OrderStatusMachineTest`
 * covers these edges, but it `extends AbstractIntegrationTest` — a PostgreSQL
 * container, a Spring context and a Flyway migration to assert a lookup in an
 * `EnumMap`. `OrderTransition` references no repository, no service and no
 * Spring annotation; it is a pure table. TASK-156's expected result is "business
 * rules are covered by fast tests with no infrastructure dependency", and this
 * is the clearest case of a rule that had none.
 *
 * SO THIS CHECKS ALL 64 PAIRS, not the handful a scenario test walks through.
 * That difference is not academic — it is what surfaced the defect recorded at
 * the bottom of this file, which four integration tests over three phases did
 * not, because each walked a path that was expected to work.
 *
 * NO MOCKITO, THOUGH TASK-156 ASKS FOR IT. The task says "JUnit 5 and Mockito";
 * there is nothing here to mock, and `docs/testing.md` records the project's
 * rule that mocks stand in for service boundaries rather than for logic. A mock
 * would add a collaborator this class does not have.
 */
@DisplayName("the order state machine")
class OrderTransitionTest {

    /** The thirteen edges the static block declares, as the source documents them. */
    private static final List<String[]> DECLARED_EDGES = List.of(
        new String[] {"PENDING", "PAID"},
        new String[] {"PENDING", "CONFIRMED"},
        new String[] {"PENDING", "CANCELLED"},
        new String[] {"PAID", "CONFIRMED"},
        new String[] {"PAID", "CANCELLED"},
        new String[] {"CONFIRMED", "PROCESSING"},
        new String[] {"CONFIRMED", "CANCELLED"},
        new String[] {"PROCESSING", "SHIPPED"},
        new String[] {"PROCESSING", "CANCELLED"},
        new String[] {"SHIPPED", "DELIVERED"},
        new String[] {"DELIVERED", "PAID"},
        new String[] {"CANCELLED", "REFUNDED"}
    );

    private static Set<String> declaredAsStrings() {
        Set<String> edges = new HashSet<>();
        for (String[] e : DECLARED_EDGES) {
            edges.add(e[0] + "->" + e[1]);
        }
        return edges;
    }

    @Nested
    @DisplayName("the whole table")
    class WholeTable {

        /**
         * THE ASSERTION THAT MATTERS MOST, and the one a scenario test cannot
         * make: everything NOT declared is refused. A scenario test walks the
         * paths someone expected; this walks the ones nobody did.
         */
        @Test
        @DisplayName("allows exactly the declared edges and refuses the other 52")
        void allowsExactlyTheDeclaredEdges() {
            Set<String> declared = declaredAsStrings();
            List<String> wronglyAllowed = new ArrayList<>();
            List<String> wronglyRefused = new ArrayList<>();

            for (OrderStatus from : OrderStatus.values()) {
                for (OrderStatus to : OrderStatus.values()) {
                    String edge = from + "->" + to;
                    boolean allowed = OrderTransition.isAllowed(from, to);
                    if (allowed && !declared.contains(edge)) {
                        wronglyAllowed.add(edge);
                    }
                    if (!allowed && declared.contains(edge)) {
                        wronglyRefused.add(edge);
                    }
                }
            }

            assertThat(wronglyAllowed).as("edges the table allows that nothing declares").isEmpty();
            assertThat(wronglyRefused).as("declared edges the table refuses").isEmpty();
            /* 8 x 8 = 64 pairs, 12 legal. The count guards the list above from
             * being quietly emptied. */
            assertThat(OrderStatus.values()).hasSize(8);
            assertThat(declared).hasSize(12);
        }

        @Test
        @DisplayName("never allows a status to follow itself, even where that is a no-op")
        void selfTransitionsAreNeverAllowed() {
            for (OrderStatus s : OrderStatus.values()) {
                assertThat(OrderTransition.isAllowed(s, s))
                    .as("%s -> %s", s, s).isFalse();
                assertThat(OrderTransition.isNoOp(s, s)).as("%s is a no-op on itself", s).isTrue();
            }
        }

        /**
         * `isNoOp` and `isAllowed` answer different questions, and the source
         * says why: a redelivered `PaymentSucceeded` must be ignored silently,
         * while `PaymentSucceeded` on a SHIPPED order is a real inconsistency.
         * Collapsing them would make a duplicate event write a second history
         * row saying PAID followed PAID.
         */
        @Test
        @DisplayName("isNoOp is self-identity only, and is not isAllowed")
        void isNoOpIsNotIsAllowed() {
            assertThat(OrderTransition.isNoOp(OrderStatus.PAID, OrderStatus.PAID)).isTrue();
            assertThat(OrderTransition.isAllowed(OrderStatus.PAID, OrderStatus.PAID)).isFalse();

            assertThat(OrderTransition.isNoOp(OrderStatus.PAID, OrderStatus.CONFIRMED)).isFalse();
            assertThat(OrderTransition.isAllowed(OrderStatus.PAID, OrderStatus.CONFIRMED)).isTrue();
        }
    }

    @Nested
    @DisplayName("the edges whose absence is a decision")
    class DeliberateRefusals {

        /**
         * `distributed-transactions.md`: "Cancellation refused. Returns are a
         * separate business process, out of scope." A parcel in transit cannot
         * be un-sent.
         */
        @Test
        @DisplayName("SHIPPED goes only to DELIVERED — no cancellation in transit")
        void shippedCannotBeCancelled() {
            assertThat(OrderTransition.allowedFrom(OrderStatus.SHIPPED))
                .containsExactly(OrderStatus.DELIVERED);
            assertThat(OrderTransition.isAllowed(OrderStatus.SHIPPED, OrderStatus.CANCELLED))
                .isFalse();
            assertThat(OrderTransition.isAllowed(OrderStatus.SHIPPED, OrderStatus.REFUNDED))
                .isFalse();
        }

        /**
         * "An order must be cancelled before it can be refunded, so the history
         * always records why the money went back." Asserted as an IN-edge
         * property, which is the form the rule actually takes.
         */
        @Test
        @DisplayName("REFUNDED is reachable only from CANCELLED")
        void refundedOnlyFollowsCancelled() {
            List<OrderStatus> predecessors = new ArrayList<>();
            for (OrderStatus from : OrderStatus.values()) {
                if (OrderTransition.isAllowed(from, OrderStatus.REFUNDED)) {
                    predecessors.add(from);
                }
            }
            assertThat(predecessors).containsExactly(OrderStatus.CANCELLED);
        }

        /**
         * The counterintuitive one, and the reason a client must not reason
         * from the status names: Cash on Delivery settles AFTER arrival, so
         * DELIVERED is not an end state (v11.23).
         */
        @Test
        @DisplayName("DELIVERED is NOT terminal — Cash on Delivery settles after arrival")
        void deliveredIsNotTerminal() {
            assertThat(OrderTransition.isTerminal(OrderStatus.DELIVERED)).isFalse();
            assertThat(OrderTransition.allowedFrom(OrderStatus.DELIVERED))
                .containsExactly(OrderStatus.PAID);
        }

        @Test
        @DisplayName("REFUNDED is the only terminal status")
        void onlyRefundedIsTerminal() {
            List<OrderStatus> terminal = new ArrayList<>();
            for (OrderStatus s : OrderStatus.values()) {
                if (OrderTransition.isTerminal(s)) {
                    terminal.add(s);
                }
            }
            assertThat(terminal).containsExactly(OrderStatus.REFUNDED);
        }

        /** PENDING → CONFIRMED with no PAID in between is the COD path. */
        @Test
        @DisplayName("PENDING reaches CONFIRMED directly, which is the COD path")
        void codSkipsPaidOnTheWayOut() {
            assertThat(OrderTransition.isAllowed(OrderStatus.PENDING, OrderStatus.CONFIRMED))
                .isTrue();
        }
    }

    @Nested
    @DisplayName("allowedFrom")
    class AllowedFrom {

        /**
         * The source promises a copy "so a caller cannot mutate the table", and
         * the dashboard renders one button per entry. A leaked reference would
         * let one page's edit change the machine for every later caller in the
         * JVM — which no integration test would notice, because each starts
         * fresh.
         */
        @Test
        @DisplayName("returns a copy, so a caller cannot mutate the table")
        void returnsACopy() {
            Set<OrderStatus> first = OrderTransition.allowedFrom(OrderStatus.PENDING);
            first.clear();
            first.add(OrderStatus.REFUNDED);

            assertThat(OrderTransition.allowedFrom(OrderStatus.PENDING))
                .containsExactlyInAnyOrder(
                    OrderStatus.PAID, OrderStatus.CONFIRMED, OrderStatus.CANCELLED);
        }

        @Test
        @DisplayName("is empty rather than null for a terminal status")
        void emptyForTerminal() {
            assertThat(OrderTransition.allowedFrom(OrderStatus.REFUNDED)).isEmpty();
        }

        @Test
        @DisplayName("agrees with isAllowed for every pair")
        void agreesWithIsAllowed() {
            for (OrderStatus from : OrderStatus.values()) {
                Set<OrderStatus> allowed = OrderTransition.allowedFrom(from);
                for (OrderStatus to : OrderStatus.values()) {
                    assertThat(allowed.contains(to))
                        .as("allowedFrom(%s).contains(%s) vs isAllowed", from, to)
                        .isEqualTo(OrderTransition.isAllowed(from, to));
                }
            }
        }
    }

    // =========================================================================
    @Nested
    @DisplayName("the defect TASK-207 closed")
    // =========================================================================
    class DeliveredIsFinal {

        /**
         * =====================================================================
         * WHAT WAS WRONG, kept because the shape recurs.
         * =====================================================================
         * `OrderTransition`'s comment on the DELIVERED edge asserted "PAID is
         * terminal in turn, so the chain cannot continue past it". PAID was not
         * terminal — it has allowed CONFIRMED and CANCELLED since TASK-093 — so
         * TASK-103's `DELIVERED -> PAID`, added for Cash on Delivery, silently
         * reopened both for a delivered order and closed a cycle back round to
         * DELIVERED. The rule recorded two entries above it, that a parcel in
         * transit cannot be un-sent, was enforced at SHIPPED and bypassed one
         * step later.
         *
         * Four integration tests over three phases missed it, because each
         * walked a path expected to work. Checking all 64 pairs found it.
         *
         * THE FIX IS NOT IN THE TABLE, and could not be: a graph keyed on
         * status alone cannot tell PAID-after-PENDING from PAID-after-DELIVERED.
         * `orders.delivered_at` supplies the missing fact and the
         * three-argument overloads consume it.
         */
        @Test
        @DisplayName("a delivered order can reach NOTHING — not CANCELLED, not REFUNDED")
        void deliveredIsFinalOnceSettled() {
            assertThat(OrderTransition.allowedFrom(OrderStatus.PAID, true)).isEmpty();
            assertThat(OrderTransition.isTerminal(OrderStatus.PAID, true)).isTrue();

            for (OrderStatus to : OrderStatus.values()) {
                assertThat(OrderTransition.isAllowed(OrderStatus.PAID, to, true))
                    .as("PAID(delivered) -> %s", to)
                    .isFalse();
            }
        }

        /**
         * THE HALF THAT MUST STILL WORK. Narrowing PAID unconditionally would
         * have broken the ordinary path, where payment settles on an order
         * still in flight and CONFIRMED and CANCELLED remain legitimate.
         */
        @Test
        @DisplayName("a PAID order that was never delivered still continues normally")
        void undeliveredPaidIsUnchanged() {
            assertThat(OrderTransition.allowedFrom(OrderStatus.PAID, false))
                .containsExactlyInAnyOrder(OrderStatus.CONFIRMED, OrderStatus.CANCELLED);
            assertThat(OrderTransition.isAllowed(OrderStatus.PAID, OrderStatus.CANCELLED, false))
                .isTrue();
            assertThat(OrderTransition.isTerminal(OrderStatus.PAID, false)).isFalse();
        }

        @Test
        @DisplayName("the cycle is gone: nothing returns to DELIVERED")
        void theCycleIsGone() {
            Set<OrderStatus> reachable = reachableFrom(OrderStatus.DELIVERED, true);

            assertThat(reachable)
                .as("DELIVERED -> PAID is the last edge; PAID ends there")
                .containsExactly(OrderStatus.PAID);
            assertThat(reachable).doesNotContain(
                OrderStatus.CANCELLED, OrderStatus.REFUNDED, OrderStatus.DELIVERED);
        }

        /**
         * COD still settles. The edge TASK-103 needed survives the fix — this
         * is the one transition a delivered order may make.
         */
        @Test
        @DisplayName("Cash on Delivery can still settle after arrival")
        void codStillSettles() {
            assertThat(OrderTransition.isAllowed(
                OrderStatus.DELIVERED, OrderStatus.PAID, false)).isTrue();
            assertThat(OrderTransition.allowedFrom(OrderStatus.DELIVERED, false))
                .containsExactly(OrderStatus.PAID);
        }

        /**
         * Only PAID's answer depends on history. If a future edit made another
         * status history-sensitive without saying so, this fails.
         */
        @Test
        @DisplayName("no status other than PAID is affected by the delivery flag")
        void onlyPaidIsHistorySensitive() {
            for (OrderStatus from : OrderStatus.values()) {
                if (from == OrderStatus.PAID) {
                    continue;
                }
                assertThat(OrderTransition.allowedFrom(from, true))
                    .as("%s must answer the same either way", from)
                    .isEqualTo(OrderTransition.allowedFrom(from, false));
            }
        }

        private Set<OrderStatus> reachableFrom(OrderStatus start, boolean delivered) {
            Set<OrderStatus> seen = EnumSet.noneOf(OrderStatus.class);
            Deque<OrderStatus> stack =
                new ArrayDeque<>(OrderTransition.allowedFrom(start, delivered));
            while (!stack.isEmpty()) {
                OrderStatus next = stack.pop();
                if (seen.add(next)) {
                    /* Once PAID is reached from a delivery, it stays delivered. */
                    stack.addAll(OrderTransition.allowedFrom(next, true));
                }
            }
            return seen;
        }
    }
}
