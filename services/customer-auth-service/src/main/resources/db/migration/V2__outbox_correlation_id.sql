-- Closes the gap v5.8 recorded for this service. database-design.md's shared
-- outbox definition has no correlation_id, but kafka-events.md's envelope
-- requires correlationId and explains why: one id across every event caused by
-- one user action, so a whole registration or checkout is traceable in logs.
--
-- It has to be stored rather than read at publish time: the relay runs on a
-- scheduler thread where the request-scoped value is long gone.
--
-- Nullable, and the two CustomerRegistered rows already in this table will stay
-- NULL — they were written before the column existed, and inventing a
-- correlation id for them would be worse than admitting there isn't one.
ALTER TABLE outbox_events
    ADD COLUMN correlation_id VARCHAR(64);
