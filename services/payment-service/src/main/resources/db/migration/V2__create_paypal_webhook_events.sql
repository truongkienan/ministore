-- -----------------------------------------------------------------------------
--  paypal_webhook_events — TASK-106.
--
--  PayPal delivers webhooks AT LEAST ONCE, the same guarantee Kafka gives, and
--  for the same reason: it retries until it gets a 2xx, so a handler that is
--  slow, or that answers after doing its work, will see the same event again.
--  TASK-106's expected result says a valid webhook "updates payment status
--  exactly once", and this table is what makes that true.
--
--  THE PRIMARY KEY IS PAYPAL'S OWN EVENT ID, not a generated one. That is the
--  whole mechanism: inserting the row IS the deduplication, so a redelivery
--  fails the insert and the handler stops before touching the payment. A
--  separate "have I seen this?" SELECT would leave a window between the check
--  and the write, which under PayPal's own concurrent retries is not
--  theoretical.
--
--  This is the project's second idempotency idiom and it matches the first:
--  internal-identity-service's uq_audit_logs_source_event does the same thing
--  for Kafka. Unlike that one it needs no partial predicate, because a webhook
--  without an id is rejected before it reaches here — there is no legitimate
--  NULL to keep distinct, which is the distinction V1's comment on
--  uq_payment_transactions_provider_ref draws.
-- -----------------------------------------------------------------------------
CREATE TABLE paypal_webhook_events (
    -- PayPal's `id`, e.g. WH-8CX...-1KE. Opaque to us; never parsed.
    event_id        VARCHAR(100) PRIMARY KEY,

    -- PayPal's `event_type`, e.g. PAYMENT.CAPTURE.COMPLETED. Stored even when
    -- unhandled: knowing which types actually arrive is how the handled set
    -- gets extended without guessing.
    event_type      VARCHAR(100) NOT NULL,

    -- The capture this concerns, where there is one. NOT a foreign key to
    -- payment_transactions: a webhook can arrive for a capture this service
    -- never recorded — a refund issued from PayPal's own dashboard, say — and
    -- the evidence of that arriving is worth more than referential tidiness.
    resource_id     VARCHAR(100),

    -- Whether this service acted on it. FALSE for a type nothing handles, so a
    -- reader can tell "ignored" from "never arrived" — the two look identical
    -- without it, and only one of them is a bug.
    handled         BOOLEAN NOT NULL DEFAULT FALSE,

    -- The whole verified body. The evidence for a dispute, and the only record
    -- of fields nobody thought to map. jsonb rather than text so it can be
    -- queried when some future question needs a field this schema omits.
    payload         JSONB NOT NULL,

    received_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Finding every webhook about one capture, which is the question asked when a
-- payment's state and PayPal's disagree.
CREATE INDEX idx_paypal_webhook_events_resource
    ON paypal_webhook_events (resource_id)
    WHERE resource_id IS NOT NULL;

COMMENT ON TABLE paypal_webhook_events IS
    'Deduplication and evidence for PayPal webhooks. The primary key is PayPal''s '
    'own event id, so inserting the row is what makes delivery exactly-once.';
