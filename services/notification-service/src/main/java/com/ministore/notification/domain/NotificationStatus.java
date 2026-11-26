package com.ministore.notification.domain;

/**
 * DELIVERY state, not read state — TASK-112, and the distinction is the whole
 * point of this class having a comment.
 *
 * TASK-112's own description asks for a "read flag", and the recorded schema
 * has none: it has this field, whose values are PENDING, SENT and FAILED. Those
 * answer "did we manage to deliver it", which for an email is a retry question
 * — `{status: 1, createdAt: 1}` exists so TASK-114's worker can scan the
 * oldest PENDING and FAILED first.
 *
 * WHETHER THE CUSTOMER HAS READ IT IS `readAt`, a separate field added by
 * TASK-112 precisely because conflating the two would break both: a FAILED
 * email would look unread forever, and marking an in-app notification read
 * would tell the retry worker a delivery succeeded.
 */
public enum NotificationStatus {

    /** Created, not yet delivered. The retry worker's queue. */
    PENDING,

    /** Delivered. For IN_APP this is true on creation; for EMAIL, once sent. */
    SENT,

    /** Delivery failed and `lastError` says why. Still the worker's to retry. */
    FAILED
}
