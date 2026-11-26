package com.ministore.notification.domain;

/**
 * How the notification reaches the customer — TASK-112.
 *
 * ONE DOCUMENT PER EVENT, SO ONE CHANNEL PER EVENT, and that is a real
 * constraint rather than an oversight. `sourceEventId` carries a UNIQUE index,
 * and TASK-113's expected result is "exactly one notification" per event — so
 * an OrderShipped cannot produce both an email and an in-app entry. Making it
 * two would mean a composite `{sourceEventId, channel}` unique index, a change
 * to `infra/mongo/init/01-create-user-and-indexes.js` and to
 * `kafka-events.md`'s idempotency table. Recorded here so that whoever wants
 * both knows the three places it touches.
 *
 * IN_APP IS NOT A DELIVERY ATTEMPT. An EMAIL document is a job: `status` moves
 * PENDING -> SENT or FAILED, `attempts` climbs, `lastError` explains, `sentAt`
 * is when it left. An IN_APP document is simply read from the collection by
 * TASK-115's API, so it is SENT the moment it exists. TASK-114 owns the retry
 * worker that scans PENDING and FAILED by `{status, createdAt}`.
 */
public enum NotificationChannel {

    EMAIL,
    IN_APP
}
