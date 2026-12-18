# MiniStore — Testing Strategy

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-11-28 |
| Covers | TASK-155 — the shape of the suite, what each layer owns, naming and placement conventions, and the traps this project has actually hit |

## This project does not have a test pyramid

It has the opposite, and that is deliberate rather than neglected. Counted from
`services/*/src/test`:

| Kind | Files | What it means here |
|---|---|---|
| Integration, against a real engine | **86** | `@SpringBootTest` with a Testcontainers PostgreSQL, Redis, Kafka or MongoDB |
| Plain unit, no Spring context | **35** | Arithmetic, validators, and the project-wide invariant guards |
| Shared base classes | 9 | One `AbstractIntegrationTest` per service |
| Context-only, no container | 1 | A service skeleton whose expected result is "starts and reports healthy" |

Recounted at TASK-163 (131 files, from 78 at TASK-155), and **158 on 2026-12-18**. The four
rows above are TASK-163's categorisation and have NOT been re-derived since; only the total has.
The ratio has not moved much: the
invariant guards are what grew, and they are the cheap half — `RestContractTest` and
`GrpcRegistrationTest` need no container at all.

Plus **36** client spec files and **27** dashboard spec files under vitest.

Totals: **1,203 backend tests, 529 client, 352 dashboard — 2,084.** **All three re-measured on
2026-12-18**, which is the first time the frontend figures were taken rather than carried
forward: `npm test` in each app, 529 and 352 passed, both unchanged. The backend figure is summed
from the thirteen per-module totals of a full `./mvnw test`, **zero failures and zero skips** —
the three payment-service skips of the 2026-12-13 count are live-credential tests that run when
`infra/.env` is present, so a local total is three higher than CI's by construction.

**THIS LINE HAD DRIFTED BY 124 TESTS AND 20 FILES, which is worth more than the numbers.** It
read 1,053 and "131 backend test files"; the real counts are 1,177 and **151**. Both were
published at TASK-162/163 and never revised, so eighteen test files and six tasks' worth of tests
arrived without the figure moving — the same drift Phase 20 found in four documents, in the one
document that is about checking things. **A count in prose is unguarded by construction**: there
is no assertion behind either number, and re-measuring is the only way to know. Re-measure before
quoting them.

The classic advice is many unit tests, fewer integration tests, fewest end-to-end. This
suite inverts it because **almost every defect this project has actually shipped lived in
the gap between two components, where a unit test cannot see.** A sample, all of them real
and all recorded in the Change Log:

- Three services were routed nowhere at the gateway. Each worked perfectly on its own port
  and 404'd through the gateway, and every service's own suite passed throughout (v11.23,
  v11.34).
- `management.kafka.*` in catalog-service bound to nothing for three phases. The producer
  silently used client defaults instead of the configured durability (v11.1).
- `spring.data.mongodb.*` under Boot 4 is deprecated at error level and silently ignored,
  and `spring.mongodb.uri` defaults to `mongodb://localhost/test` — so the wrong spelling
  connects to the wrong database and works in development (v11.45).
- Five real Kafka events were published into the development broker by a test suite nobody
  had pinned to a test broker (v11.2).
- `@Indexed` on a MongoDB document creates no index, because `auto-index-creation` defaults
  to false. It compiles, documents an intention, and does nothing (v11.45).

The common shape: **a mechanism that runs, throws nothing, and does nothing.** Mocks
reproduce the intention, so a unit test of a mocked collaborator asserts the thing that was
already believed. Only a real engine, a real broker or a real route table disagrees.

**So the rule is: if a behaviour depends on something outside the class, test it against the
real thing.** Containers are cheap; a wrong belief that survives for three phases is not.

## The four layers, and what each owns

### 1. Plain unit — no Spring, no container

For logic that depends on nothing: `StockArithmeticTest`, `AnyAudienceValidatorTest`,
`AdministrativeCodeTest`. If a test needs a mock of a collaborator to exist, that is a
signal it belongs one layer down, not that a mock is needed.

**Mocks are for service boundaries, and nothing else.** Mockito appears in 9 of 78 backend
files, 21 `@MockitoBean` declarations, and every single one stands in for another
service's client: `AddressHierarchyClient`, `CartClient`, `CustomerClient`,
`ProductLookupClient`, `StockCheckClient`. Not one mocks a repository, a `JdbcTemplate`, a
`MongoTemplate` or a Kafka template.

That line is the whole policy, and it follows from the rule above. You cannot run eleven
services inside one service's suite, so the boundary gets a mock. You *can* run your own
database, so it never does — mocking a `JdbcTemplate` tests the author's belief about SQL,
while a container tests the SQL.

### 2. Integration — the default, against the real engine

`AbstractIntegrationTest` per service, `@SpringBootTest` with `@ServiceConnection`.

**The container starts in a static initializer and is never stopped.** Not `@Container`,
and this is the single most important convention in this file:

```java
@ServiceConnection
static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

static { POSTGRES.start(); }
```

`@Container` stops the container after each test class, while **Spring caches the
application context across classes** — so the next class inherits a connection pool
pointing at a dead container. This project has already hit that. One container per JVM,
shared by every class that shares the context.

Pin the image to the same major version the stack runs (`postgres:17-alpine`, `mongo:8`,
`apache/kafka:4.0.0`). A test that passes against a different engine version than
development runs is a result about the wrong thing.

### 3. Web layer — MockMvc inside the service

Ten of the eleven services use MockMvc to assert status codes, bodies and the security
chain. The exception is `customer-auth-service`, which drives its service layer directly —
worth knowing rather than assuming, because it means **the only coverage of that service's
HTTP surface is whatever crosses the gateway, and nothing does yet.** **Boot 4 note:** `AutoConfigureMockMvc` moved to
`org.springframework.boot.webmvc.test.autoconfigure` and ships in
`spring-boot-webmvc-test`, which `spring-boot-starter-test` does NOT bring — the failure is
a plain "cannot find symbol" that reads like a bad import.

**What this layer structurally cannot see: anything above the service.** Every MockMvc test
runs inside one service and never crosses the gateway, which is exactly why three services
shipped unrouted. That gap is covered by layer 4, not here.

### 4. Project-wide invariant guards

The layer this project leans on hardest, and the one a standard pyramid has no name for.
Each guards a property **no single component owns**, usually one duplicated across files by
hand, where divergence is silent:

| Guard | Property | Born from |
|---|---|---|
| `RouteCoverageTest` | Every configured service URI is reachable by some route | Three services shipped unrouted |
| `ServicePortTest` | Each port is unique and agrees across `application.yml`, `start-all.sh` and the parent pom | The eleventh hand-assignment |
| `KafkaTestIsolationTest` | No service's tests can reach the development broker | Five real events published |
| `TopicDeclarationTest` | Topic declarations match the catalogue | — |
| `ChangeLogVersionTest` | `CLAUDE.md`'s version marker matches `task_list.md` | The section went stale twice in one day |
| `ContractShapeTest` | The shared contract shapes | — |
| `app.routes.spec.ts` / `api.config.spec.ts` | Every route is `loadComponent`, never `component` | `component:` compiles and silently un-lazies the page |
| `icon-css.spec.ts` | Every icon class used is declared | 2,316 declarations trimmed |
| `BearerChallengeCoverageTest` | Every resource-server chain passes the sanitised 401 entry point | A 401 leaked this service's internal URL |
| `TokenFailureCoverageTest` | Every bearer-token chain has a test proving its decoder refuses a bad token | Nine chains, and three had one |
| `GatewayBypassTest` | No service outside api-gateway reads an `X-User-*` header | The strip is in the gateway, one hop from what it protects |
| `RestContractTest` | Every field the Angular apps declare exists on the Java DTO they read it from | Three chained-call wire types nothing had paired |
| `GrpcRegistrationTest` | Every rpc is implemented, and every implementation carries `@GrpcService` | A plain `@Service` keeps the bean and serves nothing |
| `DockerfileConsistencyTest` | Eleven Dockerfiles stay one shape, and `EXPOSE` agrees with the launcher | `EXPOSE` is a fourth hand-written copy of every port |
| `FrontendImageConsistencyTest` | The two frontend images keep their SPA fallback, proxy shape and output path | An Angular spec cannot read an nginx config at all |
| `ComposeTopologyTest` | Every service is in the stack, and nothing addresses a datastore as localhost | A localhost host inside the network starts fine and fails on first use |

The table is the shape of the layer rather than a full inventory — the `RouteCoverageTest`
family has grown with most phases since, and `services/common/src/test` is the list.

**Write one whenever configuration is duplicated across files by hand.** The test is cheap;
discovering the divergence from a browser three months later is not.

**And whenever a property belongs to no module.** `GatewayBypassTest` is the clearest case:
the thing that protects eleven services from a forged identity header is a filter in the
twelfth, so no test inside any of them can see the pairing. A guard like that is the only
place the claim can live.

### Pinning a contract across a language boundary — the TASK-162 convention

Two guards, because the two boundaries fail differently.

**REST, `RestContractTest`.** Rename a response DTO field and nothing breaks loudly. Java never
knew the browser existed; TypeScript types the body from a declaration it was handed, not from
the wire, so `order.placedAt` keeps its declared type and becomes `undefined` at runtime. The
page renders a blank cell and the service's own MockMvc tests stay green — they assert the JSON
the service produces, which is exactly what changed.

Four things make that assertion sound, and three of them are themselves asserted:

- **The direction is one-way: every field the TypeScript declares must exist on the Java DTO.**
  The converse is deliberately not checked. A Java field no client reads is ordinary; demanding
  an exact match would make adding one a two-repository change for nothing. A TypeScript field
  with no Java counterpart is the bug, because it can only ever read `undefined`.
- **A record component name IS the JSON key here**, so names can be compared as text. No
  `@JsonProperty`, `@JsonAlias`, `@JsonNaming`, `@JsonGetter`, `@JsonSetter`, `@JsonUnwrapped`
  or `@JsonAnyGetter` appears in any service's `src/main`, and no naming strategy is configured.
  `noAnnotationRenamesAJsonKey` fails if one arrives, rather than letting every other assertion
  quietly compare the wrong strings. The three Jackson annotations that ARE present do not
  rename: `@JsonIgnoreProperties`, `@JsonRawValue` (it changes the TYPE, which is why this
  compares names only) and `@JsonInclude`.
- **The covered set is computed, not listed.** The 37 types that appear as an HTTP call's type
  argument, transitively closed over the types their fields refer to — 51 in all. A rename
  inside `OrderResponse.lines[]` breaks exactly as silently as one at the top level. A new
  endpoint with a new type therefore fails the coverage test until it is paired.
- **The pairing is a list, because two names collide and inference would be wrong.**
  `CustomerAddress` exists in two services — customer-service's `AddressResponse` is the
  producer and order-service's `client/dto/CustomerAddress` is a consumer COPY of it, so a rule
  keyed on the simple name compares a copy against a copy and can agree while both are wrong.
  inventory-service has both `MovementResponse` and `MovementRecordResponse`, and the dashboard
  reads the second. Hence service-qualified keys.

It also covers the same boundary one layer in: order-service reads cart-service's and
customer-service's REST responses through four hand-written records under `client/dto`. All four
carry `@JsonIgnoreProperties(ignoreUnknown = true)`, so an ADDED producer field is correctly
ignored and a RENAMED one arrives as null with nothing raised.

**It is a Java test and not an Angular spec**, for a reason that does not expire: an Angular
spec cannot see the Java side of the contract at all — the DTOs are not on its module graph and
jsdom has no access to `services/`. A second reason held at the time and no longer does, which
is worth keeping because the note predicted it: neither Angular suite was run by Maven or by CI
when this was written, so a spec under `frontend/` would have failed nothing. **TASK-163 put
both suites in CI**, and this test did not move — the first reason was never affected.

**gRPC, `GrpcRegistrationTest`.** `ContractShapeTest` already pins the field numbers, types,
repeated-ness, exact field counts, both service names and both full method paths — the wire
shape is a deliberate decision. What nothing covered is whether anything SERVES it, and
generated code makes absence compile: `ProductLookupImplBase` supplies a concrete default for
every rpc and that default answers UNIMPLEMENTED.

So an rpc added to a proto with no override ships, and the first caller pays. Worse, **an
implementation can be a bean without being a gRPC service.** `ProductLookupTest` and
`StockCheckTest` both `@Autowired` the class and call its methods directly, so deleting
`@GrpcService` fails them loudly — no bean, no context. Replacing it with a plain `@Service`
keeps the bean: measured, catalog-service's `ProductLookupTest` runs **9 tests, 0 failures,
BUILD SUCCESS** with the rpc registered to no server at all. That is v11.98's `ListenerGateTest`
shape — the registration is an annotation, the tests are logic, and nothing compared them.

### A token-failure test, per service — the TASK-161 convention

Every service that decodes a bearer token has one, and `TokenFailureCoverageTest` fails if a
tenth chain arrives without one. The shape, in order of what it buys:

- **Mint with the service's OWN trusted key.** A pair generated in the test fails at the
  signature, so the expiry or audience under test is never examined — such a test passes with
  no validator configured at all.
- **Present it over HTTP, not through `decode(...)`.** TASK-161 asks for a status, and a
  request also proves the decoder is wired to the chain it belongs to: a chain built with the
  wrong decoder bean satisfies a decoder-level test on both sides.
- **Pair every refusal with a control on the same endpoint.** A 401 otherwise proves only
  that something failed. Where no 200 exists, a 404 is stronger — `PaymentTokenTest` captures
  an order that is nobody's, which proves the token decoded AND the ownership check ran.
- **Assert the exact status.** "Not 200" is not an assertion: an expired token on an internal
  chain decodes to no authorities and comes back **403**, so a dropped expiry validator reads
  as a pass there while failing on a customer chain.
- **Assert the challenge leaks nothing** — no `resource_metadata`, no `.well-known`, no host.
  Not the port: under MockMvc the leaked URL carries none, so such a clause can never fire.

`GatewayTokenTest` is the cheapest model, `OrderTokenTest` the fullest (two chains),
`PaymentTokenTest` the one with no 200 to use.

**`SecurityMockMvcRequestPostProcessors.jwt()` is why these were needed at all.** It installs
an already-authenticated token and never calls the decoder, so a module built on it cannot
tell a working signature check from an absent one however green it is. Measured twice:
deleting the audience validator from order-service left 257 of its tests green, and from
payment-service 103 of its own.

## A value that is right in one place and wrong in another — TASK-166

The full-system Compose file has one defect class, and it is uniformly quiet: **a hostname or
port that is correct on a developer machine and wrong inside the network.** A service with a
`localhost` datastore URL starts perfectly, reports healthy until something touches the
datastore, and then fails with an error naming the datastore rather than the configuration.

Three instances are worth knowing, because none is guessable from the Compose file:

| value | on the host | in the network | how the wrong one fails |
|---|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | **`kafka:29092`** | connects, then every produce and consume fails |
| a redis-state port | `6380` | **`6379`** | connection refused on first cache read |
| a frontend build context | — | **`../frontend/<app>`** | `"package.json": not found`, 2 B of context |

The Kafka one is the sharpest. The broker advertises `EXTERNAL://localhost:9092` and
`INTERNAL://kafka:29092`. A client bootstrapping on `kafka:9092` **succeeds at the handshake**,
is handed metadata saying the broker is at `localhost:9092`, and then cannot reach it from
inside its own container. **So the connection works and all traffic fails** — the worst
available shape, because the bootstrap is the step an operator tests.

The redis one is the clearest statement of the class: `.env.example` documents
`CART_REDIS_PORT=6380` and that is **correct** — for a service running on the host, where
`6380:6379` publishes it. The same value inside the network reaches nothing. Neither entry is
wrong; copying one to the other is.

`ComposeTopologyTest` (9 tests, 0.46s, no Docker) reads the two committed files as **text, not
`docker compose config`** — resolving them interpolates `.env` and would put real credentials in
a test's output. It asserts rule 6 directly too: no secret literal in a committed file, and
every `/run/keys/` mount read-only.

### An anchored-regex guard is line-ending dependent

Worth recording because it cost a debugging round and would have been worse in CI. This guard
needs to know where a service block *begins*, so its patterns anchor on `:$` — and a `
` before
the line end defeats that silently: the scan finds fewer services, and every assertion built on
the result then asks a different question. It reported 2 services where the file has 13.

The file on this machine is CRLF (Python's `write_text` uses `os.linesep`) while **a CI checkout
is LF**, so a guard anchoring on line ends is **environment-dependent unless it normalises
first** — it would have passed in one place and failed in the other, which is v11.60's shape.
`read()` now normalises. The sibling guards use `contains(...)`, which is CR-tolerant by
accident rather than by design; this one could not be.

### What no Compose file could have fixed

cart-service's and order-service's gRPC targets read `static://localhost:${..._GRPC_PORT}` —
**the host was hard-coded and only the port was configurable**, so a containerised cart-service
dialled its own container. The port guards could not see it: `ServicePortTest` and
`DockerfileConsistencyTest` check that the right port is declared everywhere, **never that the
host is reachable.** It takes a `${CATALOG_GRPC_HOST:localhost}` to fix, with the default
preserving the local behaviour exactly.

## A refusal test proves nothing on its own — TASK-165

v11.80 recorded this once already, about a PayPal verifier pointed at an unreachable host: two
guards were deleted and both probes went **UNCAUGHT**, because without the guard the code fell
through to a network call that failed, and a failed call also returns false. TASK-165 hit the
same shape from the other direction, and it is worth recording because the first run looked
completely convincing.

The frontend container was tested with **no gateway present**. `/api/v1/shop/products` returned
**502**, the app served, every deep link resolved — all correct, all green. What that run never
exercised was a request that *should* succeed.

Standing up a stub gateway that **echoes the path it received** found the defect immediately:
`/media/img/x.png` came back as nginx's **own 404**, with the gateway up and reachable. nginx
gives a regex location priority over a prefix one, so the asset-caching regex
`\.(png|svg|js|…)$` matched first and `try_files $uri =404` found no local file. **Every product
image would have broken while the app loaded perfectly and every HTML response was correct.**

The echo is what made it diagnosable rather than merely visible: it proves the URI arrives
intact, including **`?q=spinach`** — the query string the shop searches by (v11.33), whose
silent loss returns an unfiltered first page that looks entirely plausible.

**So: for anything that forwards, assert what gets through, not only what gets refused.** A
refusal can be produced by the mechanism working, by the mechanism missing, or by the network;
a correct forward can only be produced by the mechanism working.

### What the frontend guard covers, and why it is a Java test

`FrontendImageConsistencyTest` (6 tests, 0.34s, no Docker) sits in `common` for the reason
`RestContractTest` does: **an Angular spec cannot see an nginx config or a Dockerfile at all.**
Both suites are Vitest with jsdom, and a `.css` import already yields an empty string there
(v11.41) — so a spec asserting on config text would pass for every possible input.

Every property it checks is a defect that was actually hit, and **every one of them left the
image building successfully**:

| property | what its absence costs |
|---|---|
| `try_files $uri $uri/ /index.html` | deep links 404 — but only when typed, bookmarked or refreshed |
| `/app/dist/<app>/browser/` | serves a directory with no `index.html`; every request 404s |
| `location ^~ /api/`, `^~ /media/` | the asset regex answers 404 for proxied images |
| `$request_uri` | the path or query string silently disappears |
| `NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1` | nginx dies on a literal `${NGINX_LOCAL_RESOLVERS}` |
| `resolver` + a variable upstream | the container will not START without the gateway |
| `no-store` on `index.html` | a returning browser loads an index naming deleted assets |

It strips `#` comments before matching, per v12.3: the comments quote the very lines being
searched for, so without that every assertion would pass on the explanation alone.

## A port is written by hand in four places — TASK-164

`ServicePortTest` guards three: the service's `application.yml` default, `start-all.sh`'s
SERVICES array, and the parent pom's module list. Its own javadoc records why that matters —
**two services on one port is loud**, because the second fails to bind, while **the files
merely disagreeing is quiet.**

A Dockerfile's `EXPOSE` is the fourth, and the quietest of the four: `EXPOSE` is documentation
that Compose and Kubernetes read, so a wrong number publishes or probes a port nothing listens
on while the service inside is perfectly healthy. v11.42 records that `ServicePortTest`'s own
first version covered two of its three files and a break probe found the third — so adding
eleven files to that invariant without extending the guard would have walked straight back into
it. `DockerfileConsistencyTest` closes it, and also covers the gRPC ports, which **no other
guard sees at all**: `start-all.sh` waits on HTTP health only, so catalog's 9094 and inventory's
9095 are invisible to it.

It asserts shape as well as ports, because every requirement in that file is **silently absent
rather than broken** — the image builds, the service starts, and it runs as root, or heaps a
quarter of its container, or is SIGKILLed on every deploy:

| Line | What its absence costs |
|---|---|
| `FROM eclipse-temurin:17-jre-alpine` | a compiler shipped to production |
| `USER 10001:10001` | runs as root; Phase 17's `runAsNonRoot` then refuses the pod |
| `-XX:MaxRAMPercentage=75.0` | the default 25% heaps 256 MB in a 1 GB container |
| `-XX:+ExitOnOutOfMemoryError` | one dead thread behind a healthy-looking service |
| `exec java $JAVA_OPTS` | the shell is PID 1 and swallows SIGTERM |
| `-am -DskipTests package` | all fourteen modules built, eleven times over |

**Source text, not a Docker build**, deliberately: it must fail in the ordinary Maven build on
a machine with no Docker daemon, in milliseconds. It runs in 0.5s.

### What a passing build does not prove, and how TASK-164 checked instead

`docker build` succeeding says nothing about *which* service is inside. Each image was verified
by reading `Start-Class` out of `/app/app.jar`'s manifest — `unzip` is present in the alpine
JRE — and all eleven hold their own application class. That matters because copy-paste between
eleven near-identical files makes "builds the wrong module" the likeliest error of the lot, and
such an image would build and run perfectly as the wrong service.

The runtime claims were measured on api-gateway rather than reasoned about: `uid=10001` from
`id` inside the container, `java -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError` read
from `/proc/1/cmdline` (so `exec` demonstrably made java PID 1), `Started
ApiGatewayApplication in 8.652 seconds`, `/actuator/health` **UP** over the published port, and
`docker stop` returning in **1s** with "Graceful shutdown complete" — where a swallowed SIGTERM
would have waited the full grace period. Its key was mounted read-only at runtime and its path
passed by environment variable, never baked into the image.

## What CI runs — TASK-163

`.github/workflows/build.yml`, on **every push** and every pull request.

Three jobs, in parallel:

| Job | What it runs | Roughly |
|---|---|---|
| `backend (Maven)` | `./mvnw -B verify` over all fourteen modules | 12–13 min |
| `frontend (client)` | `npm ci`, `npm test`, `npm run build` | 40s |
| `frontend (dashboard)` | the same | 40s – 1.5 min |

Measured on the run that validated the workflow, TASK-163's own (`48345247214` and
`48345265767`): backend 12m14s and 12m55s, client 39s both times, dashboard 42s and 1m28s —
the dashboard spread is the npm cache, cold on the first of the two runs. **Six checks appear
per commit**, three jobs across the two suites, which is what the duplicate-run decision below
looks like in `gh pr checks`.

**The two Angular suites were outside CI until this task**, which is why four tasks' worth of
frontend defects were found by reading rather than by a red build (v11.58 is the sharpest:
fourteen elements across nine pages rendered invisible in production, and no spec could see it
because jsdom has no concept of opacity). 881 specs now gate a merge.

**There is no browser to install**, which is the usual reason an Angular suite stays out of CI.
`ng test` here is `@angular/build:unit-test` on Vitest with jsdom — no Karma, no headless Chrome
flag to get wrong. `"analytics": false` is in both `angular.json` files (v11.27, v11.62), so the
CLI does not prompt and hang.

**`npm run build` is the PRODUCTION build** — both apps set `defaultConfiguration: production`,
which is the configuration carrying the bundle budgets, and a budget ERROR fails the step. That
is the only reason building in CI asserts anything.

### A check that fails in SECONDS has not run your tests — 2026-12-15

The durations above are not trivia; they are the instrument for reading a red check.

Every check on PR #236 came back `fail`, and **all six in 2 seconds**. Against a backend job that
takes 12–13 minutes and frontend jobs that take 40 seconds, two seconds means **the job never
started**. The annotation said so:

> The job was not started because recent account payments have failed or your spending limit
> needs to be increased.

**`gh pr checks` cannot tell you this.** It prints `fail` for a billing refusal and `fail` for a
genuine regression, identically — the only distinguishing fields on that screen are the
*durations*, and the reflex on seeing six reds is to go looking for what broke rather than to
notice that nothing ran. Ask `gh run view <id>` for the **annotation** before concluding anything
about the code.

So, concretely, when checks are red:

- **Read the duration first.** Seconds for a job that takes minutes is infrastructure — billing,
  a quota, a runner outage, a malformed workflow — and nothing to do with the diff.
- **Then read the annotation, not just the conclusion.** A job that was refused has no logs to
  read, so `--log-failed` returns a single line or nothing, which itself reads like a tooling
  failure.
- **A check that cannot run is not a green check.** Rule 11's gate does not soften because the
  cause is external: there is nothing to merge on. A local suite is evidence for later and never
  a substitute — merging on a local green is exactly the substitution the gate exists to forbid.

### Two defects this task found, both of them silence

**`push` was filtered to `main`, so a push to a feature branch ran nothing.** The
`pull_request` trigger covered the normal workflow and hid it: work pushed for safe-keeping, or
a branch whose pull request was not open yet, was unbuilt. Measured on TASK-162's own branch —
both commits produced `pull_request` runs and **zero** `push` runs.

**The dashboard's `initial` budget was 500 kB warning against a 1 MB ERROR**, which is exactly
the defect v11.41 found and fixed *in the client only*. Its own words: "the build passed never
proved the bundle was under 600 kB — only the absence of a budget warning does." So a green
dashboard build would have proved nothing, and CI was about to start trusting it. It is 600 kB
now, matching the client; the bundle is 492.67 kB, so there is ~107 kB of headroom. Probed by
lowering it to 400 kB: `bundle initial exceeded maximum budget`, exit 1.

**Both triggers are kept and the duplicate run is deliberate.** A push builds the branch TIP; a
pull request builds the MERGE RESULT. Those differ exactly when `main` has moved since the
branch was cut — the case where a green branch can still break `main` — and a human read of
`gh pr checks` is the only gate here, because branch protection needs GitHub Pro and rulesets
need a Team organization, both 403 on this repository **while it was private — it became PUBLIC on 2026-12-17, which made both free, and `main` now carries required status checks with `enforce_admins` on, so a red pull request cannot be merged rather than merely must not be (see CLAUDE.md rule 11)**. On a private repo with one maintainer the
extra minutes are free; losing the merge-result build is not. A `concurrency` group with
`cancel-in-progress` stops a superseded commit's run, which previously kept burning minutes —
observed on TASK-162, where two runs for the same pull request ran to completion side by side.

## Naming and placement

- **`*Test.java`, always.** All **151** backend test files use it — no `*Tests`, no `*IT`,
  measured on 2026-12-13 and zero exceptions. One suffix means one Surefire pattern and no file
  that silently never runs.
- Mirror the production package. `com.ministore.order.web.OrderControllerTest` sits beside
  `OrderController`.
- `*.spec.ts` on the frontend, beside the file under test.
- **`@DisplayName` where the name is a sentence worth reading** — the project-wide guards,
  all project-wide guards, where the display name states the invariant
  ("every configured service is actually routed"). Not required elsewhere.
- Name the behaviour, not the method: `refusesADuplicateSourceEvent`, not `testSave`.

## Test configuration

**`src/test/resources/application.yml` REPLACES the main one; it does not merge.** Boot
resolves `classpath:/application.yml` to the first match and `target/test-classes` precedes
`target/classes`. TASK-201 found three services where that shadowing had silently removed a
whole Kafka block. **Anything the application needs must be repeated there.**

Two things every test config must do:

- **Point datastores and brokers at somewhere unreachable** — `bootstrap-servers:
  localhost:1`, `uri: mongodb://localhost:1/...`. A container overrides it through
  `@ServiceConnection`; a test that forgot one then fails fast instead of reaching the
  development stack.
- **`server.port: 0`.** A fixed port in a test config collides with a running instance.

## Writing a test that can actually fail

A passing test proves nothing until it has failed for the right reason. Several of this
project's tests passed for every possible input before anyone checked.

**Break probes.** For a behaviour worth asserting, change the production code so the
behaviour is wrong, and confirm the suite goes red. This has caught, among others: a
redundant guard hiding behind template branch order (three times), four uncovered
behaviours in one task, and an "every class is declared" assertion that would have passed
whatever the stylesheet said.

**A break probe can itself be broken, and it has been twice.** Once the replacement changed
the file without changing behaviour; once the script invoked `./mvnw.cmd`, which cmd cannot
resolve, so every verifier returned non-zero and **all eight breaks reported "caught" with
zero tests run.** A probe must therefore:

1. **sanity-check that the suite PASSES on a clean tree** before any verdict is trusted;
2. fail loudly if the test command did not actually run;
3. verify the break breaks *the thing it names* — a replacement that changes nothing, or
   fails to compile, proves nothing about coverage;
4. **check WHICH assertion fired, not merely that one did.** TASK-216's row-level break was
   caught — by an incidental size check, while the disjointness assertion that states the
   actual property passed. The fixture let a broken claim return one aggregate *twice*, which
   satisfied `hasSize(2)` and left the two sets genuinely disjoint. A probe reported CAUGHT
   and the headline property was still untested. Fixing the fixture, not the assertion, is
   what closed it.

A false "caught" is worse than a false "uncaught": the second prompts investigation, the
first ends it.

**Surefire's summary line names the `@DisplayName`, not the class** — `Tests run: 5, ... -- in
the outbox claim is aggregate-scoped and locks`. So a probe harness that anchors on the class
name finds nothing and cannot report a verdict at all. TASK-216's harness did exactly that and
printed RAISE for five guard runs that had in fact all failed correctly. **That is the right
failure** — v12.6 added the RAISE clause precisely so a harness that reads nothing says so
instead of guessing — but the cheaper fix is to anchor on `Tests run:` and the module, or to
read `target/surefire-reports/*.txt`, which carry the class name in the filename.

**An uncaught break is not always a coverage gap.** Sometimes it means the thing is not
load-bearing — `[selected]` on a `formControlName` select, or `auto-index-creation` with no
annotations to act on. Record which, and correct the comment that claimed otherwise.

## A test that needs two of something — TASK-216

Some defects are invisible to any number of single-instance tests, however thorough. The
outbox relay's claim took **no lock at all** from TASK-202 until TASK-216, and all five
`OutboxRelayTest`s plus `EventFlowIntegrationTest` passed throughout — because every one of
them drives **one** relay. So does a row-level `FOR UPDATE SKIP LOCKED`, which is the fix the
task originally proposed and which does not preserve per-aggregate order.

**`OutboxConcurrentRelayTest` is the only test here that runs two of anything.** It belongs in
order-service because that is where the real-broker harness lives, and it works by:

- **two transactions, not two objects.** A relay holds no per-instance state, so what makes a
  second replica is a second transaction — the lock is held by the transaction. Two instances
  are constructed anyway, because the thing being modelled is two pods.
- **switching the scheduled relay off** (`ministore.outbox.relay.enabled=false`) and driving
  both by hand. With the bean enabled a third actor polls on its own timer, so a failure
  cannot be attributed and a pass means little.
- **a latch rather than a sleep.** Replica A claims and is held inside its transaction while
  replica B claims, so the overlap is certain. A test that relies on two threads colliding by
  chance passes most of the time for the wrong reason.
- **wrapping each poll in a `TransactionTemplate`.** A hand-built relay has no proxy, so
  `@Transactional` is inert and without the template every statement commits on its own —
  releasing the claim's locks before the first send and quietly testing nothing.

**It also carries a negative control**, which is unusual and deliberate:
`aRowLevelClaimWouldHaveHandedOneAggregateToBothReplicas` asserts a fact about PostgreSQL
rather than about our code. Without it, "a row-level claim would not have been enough" is an
argument in a changelog that the next person is free to disbelieve while simplifying the claim
back into a derived method.

**The cheap half of the same guarantee is `OutboxClaimTest` in `common`** — text assertions,
no Docker, milliseconds — which pins the lock mode, the aggregate scoping and the row-value
tiebreak, and fails if a sixth service adds an outbox table without the index the claim needs.
The expensive test proves the property; the cheap one stops it being removed.

## Frontend specifics

- **Angular's TestBed resolves `HttpClient` against a real `FetchBackend` when nothing
  provides one.** A spec that forgets `provideHttpClientTesting()` does not fail — it calls
  `localhost:8090` for real.
- **`httpResource` has three traps.** It schedules its fetch through an effect, so nothing
  is requested at construction and `expectOne` reports none — `ApplicationRef.tick()`
  flushes it. `whenStable()` **deadlocks** before a flush, because an unanswered request is
  itself a pending task. With a navigation in flight neither ordering works: interleave
  drain / tick / flush in a loop.
- **`HttpTestingController.match()` and `expectOne()` CONSUME** what they return. Capture
  once.
- **`value()` on an errored `httpResource` throws**; `?.` cannot save it. Use `hasValue()`.
- **A `.css` import yields an empty string** under Angular's test builder — probed with both
  `?raw` and `?inline` — while `.html` and `.ts` return full text. An assertion over
  stylesheet contents passes for every possible input.
- **Assert the RENDERED value, not the computed one**, for anything a template binds.

## Coverage expectation

**No percentage target, deliberately.** A line-coverage number is satisfied by tests that
execute code without asserting anything about it, and every defect listed at the top of this
file sat in fully-executed code.

The expectation is per behaviour instead:

- Every **business rule** has a test that fails when the rule is removed.
- Every **error path a client must distinguish** has one — codes, not just statuses. This
  system returns several same-status failures that need opposite handling.
- Every **cross-file or cross-service invariant** has a guard (layer 4).
- Every **defect found** gets a test asserting the property that was violated, not the
  instance of it.

What is explicitly *not* expected: tests for getters, for framework behaviour, or for
mapping code with no branches.

## The manual PayPal sandbox check (TASK-109)

One step in Phase 10 cannot be automated: **a human approving a payment at PayPal's own
checkout.** It needs a sandbox payer account signing in through a browser, and no test can do
it — so the automated suite covers everything around it and this covers the join.

`infra/paypal/sandbox-e2e.sh` runs it: create an order, print the approval URL, wait for you,
then capture.

```bash
bash infra/paypal/sandbox-e2e.sh
```

**What you need.** The buyer is the **Personal** sandbox account at
developer.paypal.com → Testing Tools → Sandbox accounts — *not* the Business one whose
credentials are in `infra/.env`; those are the merchant side. Reveal its system-generated
password there. That password goes only into PayPal's login form: nothing in MiniStore needs
it, and it must not reach `infra/.env` or any commit.

**The checklist.**

| # | Step | Expected |
|---|---|---|
| 1 | Run the script | `status: PAYER_ACTION_REQUIRED` and an approval URL |
| 2 | Open the URL in a **private window** | PayPal checkout, signed out of any real account |
| 3 | Sign in as the Personal sandbox account | The order total, with funding options |
| 4 | Choose the **card**, not the bank account | See the note below |
| 5 | Pay Now | Browser fails to reach `localhost:4200` — **expected** |
| 6 | Press Enter in the terminal | `COMPLETED` and a capture id |

**Step 5 is not a failure.** PayPal redirects to
`localhost:4200/checkout/paypal/return?token=…&PayerID=…` and that page is TASK-129's work.
**The `PayerID` parameter is the proof of approval**, and the script confirms the capture by
calling PayPal rather than by trusting the redirect — which is also why a shopper closing the
tab does not lose their payment.

**Step 4 changes the result, and both outcomes are correct.** A card settles immediately:
capture `COMPLETED`, no `status_details`. **A bank account is an eCheck**: capture `PENDING`
with `status_details.reason: ECHECK`, money not yet moved, possibly denied days later. The
first run should use the card so the happy path is unambiguous. **Running it again with the
bank account is worth doing**, because it is the case TASK-105 to TASK-108 are built around and
the only way to see it for real — the payment stays AUTHORIZED and waits for the webhook.

**Signed off 2026-11-30**: order `2M128002RX1225353`, capture `8KV69491X0711710X`, 125.50 USD,
`final_capture: true`, approved by `sb-osqhl52287113@personal.example.com`. The eCheck variant
has **not** been run against the live sandbox; its behaviour in this codebase comes from
PayPal's documented shape, which `PayPalCaptureShapeTest` pins and the code says plainly.

## The webhook half, and why it is not the same blocker as the approval — TASK-184

TASK-184's expected result names the webhook path, and for the life of the project that was
recorded as one blocker: "registering a listener needs a publicly reachable URL". **That is two
claims and only the second is true.**

**PayPal does not check that a webhook URL is reachable when a listener is registered.**
Measured 2026-12-18: a URL on RFC 2606's reserved `example.com` was accepted outright and
returned a real webhook id. So `PAYPAL_WEBHOOK_ID` was obtainable all along, without any
deployment — and with it the verification path runs instead of being short-circuited. The
blocker was a question nobody had asked, which is the third time that has been the real answer
here (TASK-053's dataset, TASK-168's registry, and now this).

**What the id unlocked is the code that had never executed.** `isWebhookConfigured` returning
false short-circuited *every* call, so `/v1/notifications/verify-webhook-signature` had never
been asked anything: `envelope()`, `fieldFor()` and the Authorization header were all unproven
against the real API, and each is one character away from a verifier that refuses everything
for the wrong reason — indistinguishable from working, for as long as nothing genuine arrives.
`PayPalWebhookVerifierLiveTest` closes that, and it found the thing worth knowing:

**PayPal answers HTTP 200 for a forged signature, not a 4xx.** `{"verification_status":
"FAILURE"}` arrives with a 200. So a verifier that trusted the HTTP status — the obvious way to
write it, and what `.retrieve()` encourages by throwing on an error status — would treat **every
forged webhook as genuine**. The production class reads the field, and that premise is now
pinned beside the behaviour rather than resting on a fact nobody rechecked.

**A boolean cannot tell a refusal from a misunderstanding, and the first draft of that test
claimed it could.** `isGenuine` returns false both when PayPal checked the signature and
rejected it, and when the request was malformed, threw on a 4xx and fell into the catch block.
A broken `fieldFor()` produces the second and the forged-signature test passes either way —
confirmed by probe, where breaking the hyphen mapping left two of the three tests green. The
two paths log different things, so the log is the discriminator. Asserting on a log line is
usually weak; here it is the only observable that separates the two.

**What remains needs a genuine delivery, and nothing substitutes for one.** PayPal signs the
exact bytes it transmits, and the signature is not retrievable: probed, a stored webhook event
exposes `self` and `resend` and **no transmission sub-resource**, so the five signed headers
exist nowhere but in the delivery itself. A local stack has no publicly reachable URL, so the
delivery cannot land here.

`infra/e2e/paypal-webhook.sh replay <dir>` is the way across once one has been captured, and
**a replay is not a weaker proof than a tunnel**: PayPal's verification endpoint is asked about
a transmission id, a timestamp, a signature and a body, and it neither knows nor cares which
socket carried them. The replay exposes nothing of this machine, where a tunnel exposes
payment-service to the internet, so it is the smaller of the two for an identical result. Use
`--data-binary`, never `-d`: `-d` strips newlines and a body differing by one whitespace
character verifies as FAILURE with nothing to say why.

**THE REGISTERED LISTENER POINTS AT A URL THAT DISCARDS, AND THAT HAS ONE COST WORTH KNOWING.**
`https://example.com/...` answers but does nothing, so every delivery is effectively lost. PayPal
deactivates a listener that keeps failing, and **the API exposes no way to check**: a webhook
object returns only `event_types`, `id`, `links` and `url` -- no `status`, no `active` -- and a
stored event returns only `self` and `resend`, with `status` absent. Probed twice, on both the
list and the single-event endpoint.

So if the verification call ever starts failing for no apparent reason, **re-register before
debugging the code**: `./infra/e2e/paypal-webhook.sh status` shows what exists and `register`
replaces or repoints it. This is a caveat rather than an observed failure -- nothing has
deactivated yet -- and it is recorded because an id that silently stops being valid would read
exactly like the verifier breaking.
**The refund shape is measured now, where v11.81 recorded it as the one thing in Phase 10 that
was not.** A USD 1.00 partial refund of capture `25F61164JC8280806` returned refund
`15662905Y8742670R`, and the event confirms what that entry inferred from the documentation:
for `PAYMENT.CAPTURE.REFUNDED` the `resource.id` is the **refund** id and the capture comes from
the `up` link. Reading `resource.id` as the capture finds no payment and silently never applies
the refund. **The event took ~25 seconds to appear** in `webhooks-events`, which is worth
knowing before concluding that none was generated.

## The end-to-end runs are scripted, not narrated — TASK-169

`infra/e2e/` holds five scripts, committed so that "it works" is repeatable rather than a claim
about one afternoon:

| Script | Scenario |
|---|---|
| `purchase-flow.sh` + `purchase-flow-staff.sh` | E2E-01, registration through delivery (TASK-183) |
| `dashboard-admin.sh` | E2E-05, administrative flows and permission enforcement (TASK-186) |
| `failure-scenarios.sh` | E2E-03, out-of-stock and cancellation (TASK-187) |
| `smoke-load.sh` | E2E-06, latency baseline and the cache (TASK-188) |
| `paypal-flow.sh` | E2E-02, the PayPal run (TASK-184) — **run 2026-12-17**, capture path signed off below |
| `paypal-webhook.sh` | TASK-184's webhook half: show, register or repoint the listener, and replay a genuine delivery |
| `register-service-clients.sh` | the one bootstrap step a fresh database needs |

**The refusal scripts are the ones worth reading.** `dashboard-admin.sh` grants a role **exactly
one** permission so that a 200 sits beside the 403s — a refusal is only evidence next to a
success — and it asserts that **validation runs before authorization**, so an invalid body from an
unauthorised caller is a 400 and only a valid one reaches the 403. `failure-scenarios.sh` asserts
the state *after* each refusal, because a refusal that leaves a reservation behind is worse than
one that fails loudly: the order is gone and the stock is still held.

**`smoke-load.sh` says in its own output what it is not** — sequential, single-client, no
concurrency, and not a throughput figure. Measuring the cache needed the cache **evicted**, and
the first attempt measured nothing because `REDIS_PASSWORD` is not the variable's name
(`REDIS_CACHE_PASSWORD` is), so the eviction failed silently and every sample was warm.

They are POSIX `sh` and run **inside** a container on the `ministore` network, because host port
forwarding on this machine degrades before the engine does (v13.1) — and because running inside
proves service discovery by container name, which the host path cannot.

**Three things these scripts got wrong are worth more than the scripts.** A readiness check that
read `200` from `GET /admin/stock/{id}` **passed vacuously at 0s**, because that endpoint returns
a list and a missing row is `200 []` — v11.40's shape exactly, and the fix is to require a row
rather than a status. A transition walk **guessed the forward chain** and stalled at CONFIRMED,
whose permitted set is `{PROCESSING, CANCELLED}`; v11.23 says the edges are not derivable from the
status names, which is why the API returns them, and a preference list must also exclude CANCELLED
explicitly or it cancels the order and reports progress. And a `die()` that dumped the response
body **printed a real access and refresh token** when a failure landed on a login response — so
both scripts redact token-shaped fields, and truncation alone would not have helped because a
token is the first field of that response.

## The end-to-end scenarios live next door — TASK-182

[e2e-scenarios.md](e2e-scenarios.md) is the specification for Phase 19: what each run does and
what must be true afterwards **in every service the flow touched**. It is a separate file
because it answers a different question. Everything in *this* document is a test inside the
service it covers; that one exists for the only thing no per-service test can see — **whether
the services agree with each other after a real flow.** Every defect Phase 16 and 17 turned up
was of that kind.

It was written **before** the runs, deliberately, so that a run cannot quietly redefine success
once its result is known.

## What tests do not cover, and is known not to

Stated so that a green suite is not mistaken for a verified system:

- **Anything by eye.** No visual or screenshot testing exists; "it looks right" is always a
  human check.
- **End-to-end across services.** Phase 19 owns that. Today every backend test runs inside
  one service, and layer 4 covers only what is statically checkable.
- **The Mongo init script.** A plain `mongo:8` container never runs
  `docker-entrypoint-initdb.d`, so `NotificationDocumentTest` recreates the three indexes
  and proves they *work*, not that the script creates them.
- **Write paths whose only writer is blocked.** TASK-112's expected result is proved through
  the repository because TASK-113's consumer does not exist yet — the same two-halves
  treatment TASK-197 recorded.

---

## Known divergence

`NotificationDocumentTest` is **the only `@Container` annotation in the entire backend.**
Every other occurrence of that word in `src/test` is the base classes' own comment warning
against it.

It is correct today — that container serves one class, so nothing inherits a dead pool —
but it is precisely the pattern this file warns about, and the warning exists because the
project already paid for it once. It should move to the static-initializer shape when
notification-service gains a second integration test, which TASK-113 will.

Recorded rather than quietly left, because a convention with one unexplained exception is
how the exception becomes the convention.
