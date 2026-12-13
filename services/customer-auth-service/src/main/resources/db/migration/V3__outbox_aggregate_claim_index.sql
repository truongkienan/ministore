-- TASK-216. The relay's claim now looks for each aggregate's OLDEST unpublished row, so a
-- replica owns a whole AGGREGATE for the duration rather than an arbitrary batch of rows.
-- That lookup filters on aggregate_id, which idx_outbox_events_unpublished cannot serve --
-- it is keyed on created_at alone. Without this index the NOT EXISTS probe rescans the
-- unpublished rows for every candidate row, which is quadratic exactly when the outbox has
-- a backlog and the relay most needs to be fast.
--
-- THE EXISTING INDEX IS KEPT, NOT REPLACED. It still serves the claim's own
-- ORDER BY created_at, id and the LIMIT that bounds it; this one serves the probe inside it.
--
-- (aggregate_id, created_at, id) IN THAT ORDER: the probe is an equality on aggregate_id
-- followed by a range on (created_at, id), and that is the only column order an index can
-- answer both halves from.
--
-- WHY id IS IN THE KEY AT ALL: the probe compares the row value (created_at, id), not
-- created_at alone, because two events of one aggregate CAN share a timestamp -- they are
-- written in one transaction and Instant.now() is not guaranteed to differ. Under a
-- created_at-only comparison both would qualify as "the oldest", both would be returned,
-- and SKIP LOCKED would hand one to each of two replicas -- which is the very thing this
-- claim exists to prevent. (created_at, id) is a total order because id is a UUIDv7.
CREATE INDEX idx_outbox_events_unpublished_aggregate
    ON outbox_events (aggregate_id, created_at, id)
    WHERE published_at IS NULL;
