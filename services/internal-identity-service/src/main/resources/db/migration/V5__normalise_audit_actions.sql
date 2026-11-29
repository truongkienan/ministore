-- TASK-210: one convention for audit_logs.action, enforced by the database.
--
-- THE DEFECT WAS INVISIBLE RATHER THAN LOUD. The dashboard's audit page filters
-- by action as an EXACT match. This service writes UPPER_SNAKE —
-- ACCOUNT_CREATED, ACCOUNT_UPDATED, ACCOUNT_STATUS_CHANGED,
-- ACCOUNT_ROLES_REPLACED and the rest — while order-service's AuditWriter wrote
-- the single lowercase dotted 'order.status.change'. A staff member who learned
-- the convention from any other row and searched ORDER_STATUS_CHANGE got
-- nothing, with no indication that the row existed under another spelling.
--
-- v11.24 found it while building TASK-145 and recorded it as a backlog
-- candidate; v11.65 scheduled it with this analysis.

-- ---------------------------------------------------------------------------
-- 1. THE ROWS ALREADY WRITTEN.
-- ---------------------------------------------------------------------------
-- Renaming only the producer SPLITS the history rather than fixing it: the
-- filter is exact, so old rows would stay unfindable under either spelling. The
-- migration is what makes the change retroactive.
--
-- IDEMPOTENT AND RE-RUNNABLE BY CONSTRUCTION, which the ordering demands.
-- This migration runs when internal-identity-service starts, and order-service
-- keeps emitting the old spelling until its own deployment lands — so rows can
-- arrive in the old form AFTER this has already run. A WHERE clause that only
-- matches the old value means re-running costs nothing and fixes any stragglers;
-- V4 set the precedent for writing them this way.
UPDATE audit_logs
SET action = 'ORDER_STATUS_CHANGE'
WHERE action = 'order.status.change';

-- ---------------------------------------------------------------------------
-- 2. AND A GUARD, OR THIS RECURS.
-- ---------------------------------------------------------------------------
-- The actions are string literals in two services with nothing asserting a
-- shape, which is exactly how one drifted. TASK-210 named a shared enum as the
-- durable answer; a CHECK constraint is stronger and cheaper.
--
-- WHY THE CONSTRAINT RATHER THAN THE ENUM. An enum on the audit event contract
-- would bind both services at COMPILE time, which is good — and it would be
-- enforced only for callers that use it. A new service, a direct INSERT, a
-- repair script: none of those go through Java. The database is the one place
-- every writer passes through, and `audit_logs` is append-only evidence, so a
-- malformed row is permanent.
--
-- IT ALSO MAKES THE UPDATE ABOVE SELF-VERIFYING. If any other non-conforming
-- action exists that this analysis did not find, the constraint fails and the
-- whole migration rolls back — loudly, at startup, naming the column. That is
-- the right failure: a silent partial normalisation is what the filter could not
-- see in the first place.
--
-- The pattern allows digits and underscores after a leading capital, which
-- covers every action this project writes today and anything in the same style.
-- It deliberately does NOT allow dots, which is the whole point.
ALTER TABLE audit_logs
    ADD CONSTRAINT ck_audit_logs_action_upper_snake
        CHECK (action ~ '^[A-Z][A-Z0-9_]*$');

COMMENT ON CONSTRAINT ck_audit_logs_action_upper_snake ON audit_logs IS
    'TASK-210 — the dashboard audit filter is an EXACT match, so a second '
    'naming convention makes rows unfindable rather than merely untidy. '
    'UPPER_SNAKE, no dots.';
