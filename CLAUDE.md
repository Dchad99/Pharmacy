# CLAUDE.md

Guidance for Claude Code (and humans) working in this repository.

## What this is

Pharmacy prescription-to-patient system for a tech challenge. Kotlin + Spring Boot modular monolith,
PostgreSQL as source of truth, RabbitMQ for moving work between steps. The **patient's waiting-room
experience** is the product priority; staff screens are intentionally plain.

Read first: `README.md` (run, architecture, failure handling) and `docs/WALKTHROUGH.md` (code tour + scenario → test map).

## Commands

```bash
docker compose up --build                    # whole stack on http://localhost:8080
docker compose up -d postgres rabbitmq       # only infrastructure, then:
./gradlew bootRun                            # app from source
./gradlew test                               # all tests (needs Docker for Testcontainers)
./gradlew test --tests "*StaffControllerIT"  # one class
open build/reports/jacoco/test/html/index.html  # coverage report, written by every test run
```

Java 21 via Gradle toolchain. Kotlin 1.9.25 (kept below 2.0 so older IntelliJ versions can read the libraries).

## Architecture rules (don't break these)

- **Modules talk through RabbitMQ only**: `order`, `inventory`, `pharmacist`, `packaging`, `messaging`.
  A *step* is always triggered by an event. For synchronous calls, a module uses another module's
  **service** (`OrderService`, `InventoryService`), never its repository.
- **Package layout** (inside every business module: `order`, `inventory`, `pharmacist`, `packaging`):

  | Package | Contains |
  |---|---|
  | `controller` | REST controllers (thin: validate, call a service, map to DTO) |
  | `dto` | HTTP request/response classes |
  | `events` | Messages that go over RabbitMQ (`OrderEvent`) |
  | `handler` | `@RabbitListener` consumers (thin: call a service) |
  | `model` | Domain classes and rules (`Order`, `OrderStatus`, `Medication`) |
  | `repository` | Plain SQL via `JdbcClient` |
  | `service` | Business logic and transactions; the module's public API for other modules |

  `common` (errors, API paths) and `messaging` (RabbitMQ topology, outbox, relay) are shared infrastructure.
- **Layers**: controller → service → repository. Business rules live in services; repositories are plain SQL.
  Controllers may read their own module's repository directly for read-only screens; all writes go through a service.
- **Every status change goes through `OrderService.transition`**. It does a conditional
  `UPDATE … WHERE status = :expected` and writes the event to the outbox in the same transaction.
  Never update `orders.status` anywhere else, and never publish to RabbitMQ directly from business code.
- **Allowed transitions live in `OrderStatus.canTransitionTo`**. New status → update the enum, the
  `PatientViewMapper.describe` copy and `OrderStatusTest`.
- **Consumers must be idempotent**: check/lock the current state, quietly ack duplicates and stale events.
  Throw only for real failures (they are retried 3x via a delayed retry queue, then dead-lettered → `NEEDS_ATTENTION`).
- **Routing key = `order.<status lowercase>`**. A new step = a new durable queue in `RabbitTopology`
  bound to the status that triggers it, with the dead-letter exchange set, and listed in `Queues.RETRYABLE`.
- **Patients never see internals**: no status names, queue names or error text in `PatientViewResponse`.
  Board shows ticket numbers only; patient view shows the first name only.
- **API**: every controller path starts with `ApiPaths.V1` (`/api/v1`). Breaking change → `/api/v2` alongside, never edit v1 in place.
- **DTOs** live in `<module>/dto`, named `…Request` / `…Response`. Controllers map
  domain objects to DTOs; never return a domain class (`Order`, `Medication`) from a controller.
- **`messaging` is plumbing only** (topology, outbox, relay). Anything that reacts to an event and changes
  business state is a listener in its business module (e.g. `order/handler/DeadLetterListener`).
- Plain SQL via `JdbcClient` (no JPA). Lock rows in a fixed order (by id) when locking several.
- Keep it simple: no new infrastructure, frameworks or microservices without a reason written in the README.

## Tests

| Kind | Base / annotation | Rules |
|---|---|---|
| Unit | none | `unit/`, MockK, no Spring |
| Integration | `IntegrationTestBase` (`@IT`) | Real PostgreSQL, rolled back per test. Relay and listeners **off**: call listener methods directly with an `OrderEvent`; call `OutboxRelay.publishPending()` if needed |
| End-to-end | `E2ETestBase` (`@E2E`) | Everything on, not transactional, wait with Awaitility |

Conventions:
- Seed with DBRider: `@DataSet("datasets/medications.yml", "datasets/<scenario>.yml")`. The DB is truncated
  before each test (`CleanDatabaseExtension`) and tickets restart at `A-001`.
- Assert DB state with `@ExpectedDataSet("expected/<state>.yml")`; list only the columns that matter.
- Assert HTTP bodies with `response/success|errors/*.json` (lenient; omit timestamps).
- Assert query counts with `assertSqlCount(select = …, insert = …)` for every endpoint/consumer test.
  An unexpected count is a finding (N+1, extra write), not something to just bump.
- Single-order datasets use id `11111111-1111-1111-1111-111111111111` (`ORDER_ID`).
- Test names describe the behaviour in backticks: `` `rejection puts reserved stock back - and only once` ``.

## Definition of done

- Tests added for the happy path **and** the failure path.
- `./gradlew build` green locally.
- README / WALKTHROUGH updated if behaviour or a design decision changed.

## Gotchas

- kotlin-spring opens classes annotated (also via meta-annotation) with `@Transactional`, so test base classes
  are `open`: `@JvmField` only works in their `companion object`.
- Never put `@Bean` methods in a `companion object` of a configuration class: Spring registers them twice
  (`BeanDefinitionOverrideException`). Use a plain class and `@Import` it.
- `@RegisterExtension` order matters: `ResetSqlCountersExtension` must run after DBRider seeding.
- Don't add `@Nested` test classes: DBRider and the static extensions are not reliable there.
- `CHAOS_PACKAGING_FAILURE_RATE` (env) makes the packaging consumer fail on purpose, for demos only.
