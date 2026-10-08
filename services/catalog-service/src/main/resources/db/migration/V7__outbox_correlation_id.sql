-- kafka-events.md's envelope carries correlationId so every event caused by one
-- user action shares an id and a whole checkout is traceable. The relay publishes
-- from a scheduler thread, where the request-scoped value no longer exists, so it
-- must be captured when the row is written.
--
-- database-design.md's shared outbox definition omits this column;
-- customer-auth-service has the same gap and will need the same addition.
--
-- Nullable: events written by a background job have no originating request.

ALTER TABLE outbox_events ADD COLUMN correlation_id VARCHAR(64);
