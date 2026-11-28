package com.ministore.order.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Which status may follow which, TASK-093. The single source of truth for the
 * order lifecycle.
 *
 * ONE PLACE, deliberately. A state machine spread between an enum, a service and
 * a controller is one nobody can read in full — so OrderStatus stays a plain
 * enum of the eight values the CHECK constraint allows, and every edge lives
 * here.
 *
 * WHY THIS GRAPH, because the documents disagreed and TASK-093's description
 * names the eight states without naming a single edge.
 *
 * `docs/distributed-transactions.md` describes the saga using a RESERVED status
 * and a CANCELLING status, neither of which is among the eight or permitted by
 * ck_orders_status — so writing either would have failed at the database.
 * The eight were taken as authoritative (they are already in a shipped
 * migration), RESERVED is gone, and CANCELLING is gone because it only existed
 * to cover a window the outbox closes: the status and its event commit in one
 * transaction, so there is no moment when one has happened and the other has
 * not.
 *
 * The documents also disagreed on order: that document has "PAID then
 * CONFIRMED" while TASK-097's expected result has "PENDING to CONFIRMED to
 * PAID". PAID → CONFIRMED was chosen, because payment settling is what CAUSES
 * confirmation rather than following it.
 *
 * THE CONSEQUENCE, stated because it is easy to discover later and hard to
 * explain then: with RESERVED gone and CONFIRMED after PAID, nothing marks
 * "stock is held". An order stays PENDING from creation until payment settles,
 * so InventoryReserved advances no status — TASK-099 acts on payment events
 * only — and the storefront cannot distinguish "stock confirmed" from "stock
 * pending" by status alone.
 *
 * PROCESSING gets a documented meaning here for the first time. It is among the
 * eight and appears in no flow in any document; it means the warehouse is
 * picking, which is why it sits after CONFIRMED rather than before PAID.
 */
public final class OrderTransition {

    /**
     * Every legal edge. A status absent from the keys, or present with an empty
     * set, is terminal.
     *
     * EnumMap and EnumSet rather than HashMap and HashSet: ordinal-indexed, so
     * a lookup is an array access, and iteration follows declaration order
     * which makes a debugger session readable.
     */
    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED =
        new EnumMap<>(OrderStatus.class);

    static {
        // Created. Stock reservation is in flight and does not change status.
        // CONFIRMED directly is the COD path: payment_methods.requires_online_capture
        // is false, so there is nothing to capture and nothing to wait for.
        ALLOWED.put(OrderStatus.PENDING,
            EnumSet.of(OrderStatus.PAID, OrderStatus.CONFIRMED, OrderStatus.CANCELLED));

        // Payment settled. CANCELLED from here needs a refund — see
        // distributed-transactions.md's cancellation matrix.
        ALLOWED.put(OrderStatus.PAID,
            EnumSet.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED));

        ALLOWED.put(OrderStatus.CONFIRMED,
            EnumSet.of(OrderStatus.PROCESSING, OrderStatus.CANCELLED));

        // Still cancellable: nothing has left the warehouse.
        ALLOWED.put(OrderStatus.PROCESSING,
            EnumSet.of(OrderStatus.SHIPPED, OrderStatus.CANCELLED));

        // No CANCELLED. distributed-transactions.md: "Cancellation refused.
        // Returns are a separate business process, out of scope." A parcel in
        // transit cannot be un-sent, and modelling a return as a cancellation
        // would make the two indistinguishable in order_status_history.
        ALLOWED.put(OrderStatus.SHIPPED, EnumSet.of(OrderStatus.DELIVERED));

        // DELIVERED → PAID, which makes this NO LONGER TERMINAL — TASK-103, and
        // it inverts the reasoning recorded at the top of this file.
        //
        // That reasoning was "payment settling is what CAUSES confirmation", so
        // PAID precedes CONFIRMED. Cash on Delivery reverses the premise: the
        // goods arrive before the money, and payment_methods.requires_online_capture
        // is false precisely because a human collects it at the door. A COD order
        // therefore runs PENDING → CONFIRMED → PROCESSING → SHIPPED → DELIVERED
        // and only then settles, which is TASK-103's expected result verbatim:
        // "reaches CONFIRMED without an online payment and reaches PAID on
        // delivery confirmation."
        //
        // Still no CANCELLED and still no REFUNDED from here. Returns remain the
        // out-of-scope business process distributed-transactions.md describes;
        // the single addition is the money arriving for goods already handed
        // over.
        //
        // "PAID is terminal in turn, so the chain cannot continue past it" is
        // what this comment said, and it was FALSE — PAID has allowed CONFIRMED
        // and CANCELLED since TASK-093, so this edge silently reopened both for
        // a delivered order and closed a cycle back to here. TASK-207 makes the
        // claim true, but NOT in this table: a graph keyed on status alone
        // cannot tell PAID-after-PENDING from PAID-after-DELIVERED. See the
        // three-argument isAllowed below.
        ALLOWED.put(OrderStatus.DELIVERED, EnumSet.of(OrderStatus.PAID));

        // Money that was captured and has been returned. The only route to
        // REFUNDED: an order must be cancelled before it can be refunded, so the
        // history always records why the money went back.
        ALLOWED.put(OrderStatus.CANCELLED, EnumSet.of(OrderStatus.REFUNDED));

        ALLOWED.put(OrderStatus.REFUNDED, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderTransition() {
    }

    /**
     * Whether `to` may follow `from`.
     *
     * A status equal to itself is NOT permitted here, and that is deliberate
     * even though kafka-events.md says "PAID → PAID is a no-op" for the
     * PaymentSucceeded consumer. A no-op and a legal transition are different
     * things: the consumer should recognise it has already applied the event and
     * do nothing, not call this and write a second history row saying PAID
     * followed PAID. isNoOp below is what that consumer asks.
     */
    public static boolean isAllowed(OrderStatus from, OrderStatus to) {
        return ALLOWED.getOrDefault(from, EnumSet.noneOf(OrderStatus.class)).contains(to);
    }

    /**
     * The same question, for an order that may already have been delivered —
     * TASK-207, and the reason this overload exists is a defect the two-argument
     * form could not avoid.
     *
     * TASK-103 added DELIVERED → PAID so Cash on Delivery could settle after
     * arrival, and wrote above that "PAID is terminal in turn, so the chain
     * cannot continue past it". **PAID is not terminal** — it has allowed
     * CONFIRMED and CANCELLED since TASK-093 — so the table silently permitted
     * `DELIVERED → PAID → CANCELLED → REFUNDED` and a cycle back round to
     * DELIVERED. That contradicted the rule recorded two entries above it, that
     * a parcel in transit cannot be un-sent, and `distributed-transactions.md`'s
     * "returns are a separate business process, out of scope".
     *
     * A GRAPH KEYED ON STATUS ALONE CANNOT FIX THIS, which is the whole
     * difficulty: PAID means two different things depending on how it was
     * reached. Pre-delivery it is money settled on an order still in flight, and
     * CONFIRMED and CANCELLED must stay reachable. Post-delivery it is a
     * completed Cash on Delivery sale, and nothing may follow. So the caller
     * supplies the one fact the table lacks.
     *
     * `delivered` IS "HAS EVER BEEN", NOT "IS NOW". An order sitting at PAID
     * after a COD delivery is not DELIVERED any more, and that is exactly the
     * case this closes.
     */
    public static boolean isAllowed(OrderStatus from, OrderStatus to, boolean delivered) {
        if (delivered && from == OrderStatus.PAID) {
            return false;
        }
        return isAllowed(from, to);
    }

    /**
     * Whether the order is already in the requested status.
     *
     * Separated from isAllowed so a redelivered event can be distinguished from
     * an illegal transition. TASK-099 needs that distinction: a duplicate
     * PaymentSucceeded must be ignored silently, while PaymentSucceeded on a
     * SHIPPED order is a real inconsistency worth a 409 and a log line.
     */
    public static boolean isNoOp(OrderStatus from, OrderStatus to) {
        return from == to;
    }

    /**
     * The statuses reachable from here, empty when terminal.
     *
     * A copy, so a caller cannot mutate the table — the error-message builder
     * below iterates it, and TASK-096's dashboard will want it to offer only the
     * buttons that would succeed.
     */
    public static Set<OrderStatus> allowedFrom(OrderStatus from) {
        Set<OrderStatus> allowed = ALLOWED.get(from);
        return allowed == null || allowed.isEmpty()
            ? EnumSet.noneOf(OrderStatus.class)
            : EnumSet.copyOf(allowed);
    }

    /**
     * What a DELIVERED order may still do — TASK-207.
     *
     * The dashboard renders one button per entry, so this is what stops it
     * offering Cancel on an order that has already arrived. Before this, a
     * delivered order showed Cancel, the click succeeded, and the refusal
     * recorded in `distributed-transactions.md` existed only in prose.
     */
    public static Set<OrderStatus> allowedFrom(OrderStatus from, boolean delivered) {
        if (delivered && from == OrderStatus.PAID) {
            return EnumSet.noneOf(OrderStatus.class);
        }
        return allowedFrom(from);
    }

    public static boolean isTerminal(OrderStatus status) {
        return ALLOWED.getOrDefault(status, EnumSet.noneOf(OrderStatus.class)).isEmpty();
    }

    /**
     * Terminal for THIS order rather than for the status in general — TASK-207.
     *
     * PAID is the only status whose terminality depends on history: reached
     * from PENDING it continues, reached from DELIVERED it ends. Every other
     * status answers the same either way.
     */
    public static boolean isTerminal(OrderStatus status, boolean delivered) {
        return allowedFrom(status, delivered).isEmpty();
    }
}
