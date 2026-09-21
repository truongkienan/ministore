# MiniStore — Project Instructions

E-commerce system built with Java 17 + Spring Boot microservices and two Angular apps.

## Working agreement

1. **Teach, do not do.** Explain step by step: "Step 1: open IntelliJ. Step 2: create folder
   `catalog-service`. Step 3: ..." Assume beginner level for unfamiliar technology.
2. **Never auto-generate code.** Give me the code in a snippet; I type it into my own files.
3. **Never auto-fix.** When I hit an error, explain the root cause and why it happened, then give
   me the fix to apply myself. Only edit my files if I explicitly ask in that message.
4. **Plan files are append-only.** `implementation_plan.md` and `task_list.md` are the single
   source of truth. Never overwrite, never delete, never rewrite an existing task or phase.
   To change something, append a CLARIFICATION / UPDATE entry to the Change Log referencing the
   original ID, dated, with a version marker.
5. **Only these two tracking files exist.** Do not create additional plan or task files.
6. **Stop and ask** when information is missing, contradictory, or requires an architectural
   decision. Group related questions together. Do not guess requirements.
7. **Work incrementally.** One task at a time, in task-list order. Check dependencies before
   starting a task. After finishing, explain what changed and how I verify it works.

## Project files

| File | Role |
|---|---|
| `implementation_plan.md` | Requirements brief + Phases 0-20. Append-only. |
| `task_list.md` | TASK-001 - TASK-195, Open Questions Q-001 - Q-008, Change Log. Append-only. |
| `docs/architecture.md` | Service decomposition, recorded decisions, open items. TASK-002 + TASK-005. |
| `docs/database-design.md` | Ownership map, conventions, per-service schema and ERDs. TASK-005 + TASK-006 + TASK-007. |
| `docs/service-communication.md` | REST/gRPC/Kafka matrix with a justification per edge. TASK-004. |
| `docs/authentication.md` | Two account domains, JWT structure, validation, Q-003. TASK-007. |
| `docs/kafka-events.md` | Topics, payloads, consumer groups, ordering, retry, DLT, idempotency. TASK-008. |
| `template/client/vegefoods_template/` | Static HTML/SCSS storefront template -> Angular client app. |
| `template/dashboard/startbootstrap-sb-admin-gh-pages/` | SB Admin template -> Angular dashboard app. |

Do not replace or rewrite the templates.

## Tech stack

Backend: Java 17, Spring Boot, Spring Cloud, PostgreSQL, MongoDB, Redis, Kafka, gRPC, REST,
Docker, Kubernetes, NGINX, PayPal + COD payments.
Frontend: Angular (separate client app and dashboard app).

## Architecture constraints

- Microservices; each service owns its data. Never query another service's database directly.
- Two fully separate account domains: customer accounts (storefront) and internal accounts
  (dashboard, RBAC with roles + permissions). Customer accounts must never reach the dashboard.
- Kafka for async/event-driven flows; REST/gRPC for sync. Justify the choice each time.
- DTOs at API boundaries — never expose entities. Validate all input. Centralized exception
  handling. No hard-coded secrets, passwords, or credentials.

## Current status (update as it changes)

- Phase 0 in progress. No application code exists yet — the work so far is design documents.
- Done: TASK-001, TASK-002 (service decomposition), TASK-005 (database ownership map).
  TASK-006 (full data model) is in progress — 22 of 33 tables specified.
- **Eleven** baseline services, not ten: a dedicated `address-service` was added by TASK-005.
- Workflow: `main` plus `feature/*` branches, merged through pull requests. Do not commit
  directly to `main`.
- **Still blocked:** Q-001, Q-002, Q-003, Q-007, Q-008. Resolved: Q-004 (dedicated
  address-service), Q-005 (catalog on PostgreSQL + JSONB), Q-006 (Redis carts, PostgreSQL
  wishlists). Raise the relevant question before starting a task it blocks.