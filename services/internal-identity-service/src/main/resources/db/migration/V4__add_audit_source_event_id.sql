-- TASK-096 Stage B: audit_logs gains the idempotency key its consumer needs.
--
-- Until now every row in this table was written by internal-identity itself,
-- inside the transaction of the operation it records — a login, a role change.
-- There was nothing to deduplicate, because the write happened once or not at
-- all.
--
-- From TASK-096, order-service publishes an administrative action to
-- `audit-events` and this service consumes it. The outbox is at-least-once by
-- design, so a redelivered event would write a second identical row and break
-- TASK-049's expected result: "every sensitive action produces exactly one audit
-- record that is queryable."
--
-- kafka-events.md already prescribes exactly this remedy for exactly this
-- situation — "notification-service ← any | Unique index on sourceEventId,
-- which stores the envelope's eventId". This is that pattern, applied to the
-- second consumer that needs it.

ALTER TABLE audit_logs
    ADD COLUMN source_event_id UUID;

-- UNIQUE but NULLABLE, and the nullability is the point.
--
-- Rows this service writes for its own operations have no source event and
-- never will; requiring one would mean inventing an id for a local call. In
-- PostgreSQL a unique index permits many NULLs, so locally-written rows are
-- unconstrained while consumed rows can appear exactly once.
--
-- A partial index WHERE source_event_id IS NOT NULL would behave identically
-- here. A plain unique index is used because it says the rule without a
-- predicate to read, and the NULL rows cost nothing in it.
CREATE UNIQUE INDEX uq_audit_logs_source_event
    ON audit_logs (source_event_id);

COMMENT ON COLUMN audit_logs.source_event_id IS
    'The envelope eventId of the Kafka record that produced this row. NULL for '
    'rows written locally by this service. Unique, so at-least-once delivery '
    'cannot produce a duplicate audit record.';

-- The insert is the deduplication, not a lookup before it.
--
-- A consumer that SELECTs for the event id and inserts if absent is a
-- read-then-write: two deliveries processed concurrently both find nothing,
-- both insert, and one fails on the index anyway — having already done the
-- work. ON CONFLICT DO NOTHING lets the database arbitrate, which is the same
-- reasoning orders.idempotency_key follows in order-service's V2 and that
-- order_number_sequence follows in its V1.
