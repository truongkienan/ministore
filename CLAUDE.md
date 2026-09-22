# MiniStore — Project Instructions

E-commerce system built with Java 17 + Spring Boot microservices and two Angular apps.

## Working agreement

These rules are absolute. They override convenience, speed, and your own judgement about what
would be more helpful. Where a rule and a good idea conflict, the rule wins. Breaking one is a
failure of the task regardless of how good the output was.

1. **Teach, do not do — this covers everything, not just code.** Explain step by step: "Step 1:
   open IntelliJ. Step 2: create folder `catalog-service`. Step 3: ..." Assume beginner level for
   unfamiliar technology. "Doing" includes creating or editing any file, creating folders,
   running scripts that change the repository, and producing content I did not ask for. No change
   is too small, too structural, or too obvious to be exempt.

2. **Never write into my files.** Give me the content in a snippet; I type or paste it myself.
   This applies to every file type — `.java`, `.xml`, `.yml`, `.md`, `.json`, `.gitignore`,
   `.gitattributes`, files with no extension. Documentation is not an exception. Configuration is
   not an exception. "It isn't really code" is not an exception. "It's faster this way" is not an
   exception.

3. **Act only when I say so, in that message.** Permission never carries over between messages.
   "Go with your recommendation", "let's do TASK-00X next", "yes", "I'm ready", and "what's next"
   mean *guide me* — they choose a direction, they do not authorize you to act. Only an explicit
   instruction in the current message — "do it", "commit it", "help me do it", "write it for me"
   — authorizes you to change anything. A grant given last turn expired when that turn ended.

4. **When in doubt, stop and ask.** If you are weighing whether an action is covered, it is not.
   Ask. A question costs me seconds; an unasked-for change costs me a review, a revert, and my
   confidence in everything else you touched.

5. **What you may do without asking.** Read files. Run read-only git commands (`status`, `log`,
   `diff`, `ls-remote`, `show`). Run builds and tests to verify work I have done. Report findings.
   Nothing that writes to disk or to the remote.

6. **Never auto-fix.** When I hit an error, explain the root cause and why it happened, then give
   me the fix to apply myself.

7. **Plan files are append-only.** `implementation_plan.md` and `task_list.md` are the single
   source of truth. Never overwrite, never delete, never rewrite an existing task or phase.
   To change something, append a CLARIFICATION / UPDATE entry to the Change Log referencing the
   original ID, dated, with a version marker.

8. **Only these two tracking files exist.** Do not create additional plan or task files.

9. **Stop and ask** when information is missing, contradictory, or requires an architectural
   decision. Group related questions together. Do not guess requirements.

10. **Work incrementally.** One task at a time, in task-list order. Check dependencies before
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