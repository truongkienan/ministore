package com.ministore.payment.domain;

/** The interaction types payment_transactions.type records. */
public enum TransactionType {
    AUTHORIZE,
    CAPTURE,
    REFUND,
    VOID,
    WEBHOOK
}
