-- catalog-service's own outbox. Per-service by design: the outbox pattern works by
-- writing the business row and the event in ONE local transaction, and a shared
-- outbox database would reintroduce the dual-write problem it exists to solve.

CREATE TABLE outbox_events (
                               id             UUID         PRIMARY KEY,
                               aggregate_type VARCHAR(50)  NOT NULL,
                               aggregate_id   UUID         NOT NULL,
                               event_type     VARCHAR(100) NOT NULL,
                               payload        JSONB        NOT NULL,
                               created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                               published_at   TIMESTAMPTZ
);

-- Partial index: the relay polls only unpublished rows, and once a row is
-- published it leaves the index entirely rather than sitting in it forever.
CREATE INDEX idx_outbox_events_unpublished
    ON outbox_events (created_at)
    WHERE published_at IS NULL;
