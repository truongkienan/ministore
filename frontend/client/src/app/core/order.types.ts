/**
 * order-service's customer-facing order shapes — TASK-130, from live responses.
 *
 * `OrderResponse` is NOT redeclared here: the detail endpoint returns the same
 * record checkout already placed, so `checkout.types.ts` owns it and this file
 * adds only what TASK-094 and TASK-095 introduced.
 */

/**
 * The eight states an order can hold.
 *
 * SENDING ANYTHING ELSE IS A 400 — probed: `?status=NONSENSE` comes back
 * `BAD_REQUEST` with the generic "The request could not be processed as sent.",
 * which names neither the parameter nor the allowed values. It is an enum
 * bound by Spring, so the refusal happens before any handler runs. A typed URL
 * therefore produces an unhelpful error, which is why the page validates
 * against this list rather than passing a query parameter through.
 *
 * The order here is the lifecycle order, not the enum's, so a filter strip
 * reads the way an order progresses. CANCELLED and REFUNDED are terminal and
 * sit at the end.
 */
export const ORDER_STATUSES = [
  'PENDING',
  'CONFIRMED',
  'PAID',
  'PROCESSING',
  'SHIPPED',
  'DELIVERED',
  'CANCELLED',
  'REFUNDED',
] as const;

export type OrderStatus = (typeof ORDER_STATUSES)[number];

/**
 * One row of the history list.
 *
 * NO LINES AND NO ITEM COUNT, and the server explains both. Lines are omitted
 * because "Hibernate cannot paginate that in the database — it loads every
 * matching row and paginates in memory"; the count because "an honest count
 * needs a second grouped query over the page's ids — an N+1 if taken from
 * order.getItems().size()". So a list row cannot show "3 items", and the page
 * must not imply it can.
 *
 * `totalAmount` is a decimal string, as everywhere else in this system.
 */
export interface OrderSummary {
  readonly id: string;
  readonly orderNumber: string;
  readonly status: OrderStatus;
  readonly paymentMethod: 'COD' | 'PAYPAL';
  readonly currency: string;
  readonly totalAmount: string;
  readonly placedAt: string;
}

/**
 * Who moved an order, as a customer may see it.
 *
 * THE STORED VALUE IS DELIBERATELY COARSENED. `order_status_history.changed_by`
 * holds an internal user id, and the server's comment is explicit: "A raw
 * internal user id must never reach the storefront: it would tell a customer
 * which employee touched their order." Anything that is not literally SYSTEM or
 * CUSTOMER becomes STAFF, null included.
 *
 * The distinction that survives is the one a customer needs — "seeing
 * CANCELLED, they want to know whether THEY cancelled it or we did".
 */
export type TrackingActor = 'SYSTEM' | 'CUSTOMER' | 'STAFF';

/**
 * One step of the timeline.
 *
 * `fromStatus` IS NULL ON THE FIRST ENTRY — verified live: the first event is
 * `{fromStatus: null, toStatus: "PENDING", reason: "Order placed", changedBy:
 * "CUSTOMER"}`. The server's comment says the client "needs that to render the
 * first step differently from the rest rather than inventing a predecessor".
 *
 * `reason` IS THE STORED VALUE, and the server records the consequence: "It is
 * the only explanation a customer gets for a cancellation, so suppressing it
 * would leave a staff cancellation unexplained… The consequence is that
 * whatever an internal user types into TASK-096's dashboard reaches the
 * customer." So it is shown as given, never reworded.
 */
export interface TrackingEvent {
  readonly fromStatus: OrderStatus | null;
  readonly toStatus: OrderStatus;
  readonly reason: string | null;
  readonly changedBy: TrackingActor;
  readonly occurredAt: string;
}

/**
 * The tracking payload.
 *
 * IT CARRIES `currentStatus` AS WELL AS THE TIMELINE even though the last
 * entry's `toStatus` is the same value, and the server says why: "A client
 * should not have to read the last element of a list to answer 'where is my
 * order' — and if the timeline were ever empty, deriving the status from it
 * would give nothing."
 *
 * NO AMOUNTS, NO LINES, NO ADDRESS: "This is 'where is my order', not a second
 * rendering of the detail endpoint." So the detail page needs both calls.
 */
export interface OrderTracking {
  readonly orderId: string;
  readonly orderNumber: string;
  readonly currentStatus: OrderStatus;
  readonly placedAt: string;
  /** Oldest first, as the index returns it — not a sort applied client-side. */
  readonly timeline: readonly TrackingEvent[];
}
