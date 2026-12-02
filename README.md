# Pharmacy Ordering System

A prescription-to-patient system: a patient checks in with a prescription, the backend reserves stock,
routes the order to a pharmacist for approval, then to packaging, and finally the patient's ticket is called out.

Built with **Kotlin + Spring Boot, RabbitMQ and PostgreSQL**. The patient follows the order live on their phone
or on the waiting-room board.

- **Code tour and scenario → test map:** [docs/WALKTHROUGH.md](docs/WALKTHROUGH.md)
- **Conventions for contributors / Claude Code:** [CLAUDE.md](CLAUDE.md)

## Run it

Requirements: Docker (with Compose).

```bash
docker compose up --build
```

Then open:

| Who | URL |
|---|---|
| Patient check-in | http://localhost:8080 |
| Patient tracking | opens automatically after check-in (`/track.html?id=…`) |
| Waiting-room board | http://localhost:8080/board.html |
| Pharmacist and packager work lists | http://localhost:8080/staff.html |
| Swagger UI (REST API) | http://localhost:8080/swagger-ui.html |
| RabbitMQ management | http://localhost:15672 (guest / guest) |

A quick demo: check in on your phone (or in a second browser window), then open the staff page and click
**Approve → Packed → Handed over**. The patient screen and the board update instantly.

### Run the tests

```bash
./gradlew test
```

Docker must be running (Testcontainers). The run also writes a JaCoCo coverage report to
`build/reports/jacoco/test/html/index.html` (XML next to it). Optional, but faster on repeated runs: put
`testcontainers.reuse.enable=true` in `~/.testcontainers.properties` to keep the PostgreSQL and RabbitMQ
containers between runs.

| Layer | Where | What it covers |
|---|---|---|
| Unit | `unit/` | State machine rules, patient-facing copy, `OrderService` with mocked repositories (MockK) |
| Integration `@IT` | `integration/controller`, `integration/messaging` | Every endpoint and every consumer against real PostgreSQL, one rolled-back transaction per test |
| End-to-end `@E2E` | `integration/flow` | Full cycle through HTTP → outbox → RabbitMQ → consumers, as in production |

How the integration tests are built (`config/`):

- **`@IT` / `IntegrationTestBase`**: `@SpringBootTest` + `@Transactional`, shared containers, MockMvc.
  The outbox relay and RabbitMQ listeners are switched off, so tests are deterministic: consumers are called
  directly with the `OrderEvent` they would receive, and the relay test triggers one cycle explicitly.
- **DBRider datasets**: `datasets/*.yml` seed the state (`medications.yml` + a scenario such as
  `waiting-room.yml`), and `expected/*.yml` + `@ExpectedDataSet` assert the resulting tables, including the
  outbox event written in the same transaction.
- **JSON responses**: `response/success/*.json` and `response/errors/*.json` are compared leniently, so
  generated fields like timestamps can be left out.
- **SQL statement counting**: datasource-proxy wraps the DataSource. `assertSqlCount(select = 3, insert = 4)`
  pins down how many queries an endpoint or consumer runs, which catches N+1s and accidental extra writes.
- **Clean start**: `CleanDatabaseExtension` truncates all tables and restarts the ticket sequence before
  each test, so ticket numbers (`A-001`) are predictable even on a reused container.
- **`@E2E` / `E2ETestBase`**: same containers, everything switched on, no transaction. Waits with Awaitility.

### Run locally without the app container

```bash
docker compose up -d postgres rabbitmq
./gradlew bootRun
```

## The patient experience

The patients are the main users, so most of the UX effort went into their screen:

- **One ticket number** (`A-042`): big on the phone and on the board. No account and no app to install.
- **Four plain-language steps:** *Received → Pharmacist check → Preparing → Ready*. Internal statuses like
  `STOCK_RESERVED` never reach the patient.
- **Live, with nothing to refresh**: Server-Sent Events push every change. The page also shows
  *"2 prescriptions ahead of you"*.
- **Ready means obvious**: the screen turns green, the browser tab title changes, and the phone vibrates.
- **Problems are explained, not hidden**: out of stock → *"come to the counter, the pharmacist will suggest
  an alternative"*. A technical failure → *"taking a little longer, staff has been notified, you don't
  need to do anything"*.
- **Connection drops are visible but harmless**: *"Reconnecting… (your place in line is safe)"*.

The staff screens are deliberately plain: one page with a column per station, buttons, and a 3 s poll.

## Architecture

A **modular monolith**: one deployable Kotlin service whose modules talk to each other only through RabbitMQ.

```mermaid
flowchart TB
    P[Patient phone / kiosk] -->|REST + SSE| API
    B[Waiting-room board] -->|SSE| API
    S[Staff page] -->|REST| API
    subgraph app [Kotlin · Spring Boot]
        API[Order API]
        C[Consumers: inventory, pharmacist, packaging, status, DLQ]
    end
    API --> DB[(PostgreSQL)]
    C --> DB
    API -. outbox relay .-> MQ{{RabbitMQ}}
    MQ --> C
```

| Module | Responsibility |
|---|---|
| `order` | Order state machine, patient API and SSE, staff work-list API, dead-letter handling (`NEEDS_ATTENTION`) |
| `inventory` | `InventoryService`: all-or-nothing stock reservation, release on rejection, restock |
| `pharmacist` | Routes reserved orders to the pharmacist, approve / reject / hand over |
| `packaging` | Routes approved orders to packaging, "packed" |
| `messaging` | Plumbing only, no business logic: RabbitMQ topology, transactional outbox and its relay |

### Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> RECEIVED: patient checks in
    RECEIVED --> STOCK_RESERVED: inventory.reserve
    RECEIVED --> OUT_OF_STOCK: inventory.reserve
    STOCK_RESERVED --> AWAITING_PHARMACIST: pharmacist.review
    AWAITING_PHARMACIST --> APPROVED: pharmacist clicks Approve
    AWAITING_PHARMACIST --> REJECTED: pharmacist clicks Reject
    APPROVED --> AWAITING_PACKAGING: packaging
    AWAITING_PACKAGING --> READY_FOR_PICKUP: packager clicks Packed
    READY_FOR_PICKUP --> COLLECTED: ticket called, handed over
    REJECTED --> [*]: inventory.release returns stock
    OUT_OF_STOCK --> [*]
    COLLECTED --> [*]
```

Any open order can additionally go to `NEEDS_ATTENTION` (see failure handling below).

### Messaging

Every status change publishes one event, `OrderEvent(orderId, status)`, to the topic exchange `pharmacy`
with routing key `order.<status>`. Each backend step is a durable queue bound to the status that triggers it:

| Queue | Bound to | Does |
|---|---|---|
| `inventory.reserve` | `order.received` | reserve stock → `STOCK_RESERVED` / `OUT_OF_STOCK` |
| `pharmacist.review` | `order.stock_reserved` | put into pharmacist work list → `AWAITING_PHARMACIST` |
| `packaging` | `order.approved` | put into packaging work list → `AWAITING_PACKAGING` |
| `inventory.release` | `order.rejected` | return reserved stock |
| anonymous, one per instance | `order.#` | push fresh state to this instance's SSE clients |
| `pharmacy.dead-letters` | DLX of all work queues | flag order `NEEDS_ATTENTION` |
| `<queue>.retry-5000ms` | exchange `pharmacy.retry` | no consumer: holds a failed message for 5 s (TTL), then dead-letters it back to `<queue>` |
| `pharmacy.parked` | — | no consumer: dead letters that could not be handled either, for a human |

**Human steps.** The pharmacist and packager queues end in a *work list* (orders in that status, oldest
first), not in a person holding an unacked message. A person clicks a button, the API changes the status,
and that publishes the next event. A pharmacist who takes five minutes to think therefore doesn't block
the broker or risk redelivery.

**Choreography, not orchestration.** No module knows the whole flow. Inventory only knows "stock reserved",
and the pharmacist module decides that a reserved order needs review. Adding a step (for example insurance
check) means adding a queue bound to an existing event.

## Failure handling

The guiding rule: **PostgreSQL is the source of truth, RabbitMQ is the transport.** Every screen reads state
from the database, so a broker problem delays progress but never shows wrong or empty data.

| What fails | What happens | Where it surfaces |
|---|---|---|
| App crashes between DB write and publish | **Transactional outbox**: the event is stored in the same transaction as the status change. A relay publishes it with publisher confirms and marks it sent only after the broker acks. | Nothing is lost; the event goes out after the restart. |
| The broker refuses one event, or no queue is bound for it | The relay checks the broker's answer **per message** (correlated confirms + `mandatory`). Only that row is retried with backoff (2 s … 5 min) and parked (`failed_at`, `last_error`) after 10 attempts; the rest of the batch is published. | Nothing for the patient; logs: `Outbox event … refused` / `… parked`. |
| RabbitMQ is down | Outbox rows pile up and the relay retries every 500 ms. Patient pages still load from the DB (the GET poll every 15 s). Staff can still click; the next automatic step runs when the broker is back. | Patient: "Reconnecting…"; logs: `Outbox publish failed, will retry`. |
| Message delivered twice (at-least-once) | Every transition is a conditional `UPDATE … WHERE status = :expected`, and consumers lock the order row. A duplicate matches 0 rows and is acked. | Log line `ignoring duplicate/stale message`. |
| A consumer throws (bug, DB hiccup) | Acked only after the listener's DB transaction commits. The failed message is moved to a **retry queue** (TTL 5 s) and comes back by itself, so no consumer thread sleeps. 3 deliveries in total, then dead-lettered. | Logs: `failed (attempt 1 of 3), retry in 5000 ms`. |
| Retries exhausted | DLQ listener moves the order to `NEEDS_ATTENTION` with the failing queue as the reason. | Staff: red card with **Retry** / **Reject**. Patient: "Taking a little longer… staff has been notified". |
| The DLQ listener itself fails (e.g. DB down) | Same delayed retries; after the last one the message is **parked** in `pharmacy.parked` instead of being dropped. | Ops: depth of `pharmacy.parked` (alert on > 0); logs: `Dead letter … parked`. |
| Outbox keeps growing | A daily job deletes events published more than 7 days ago, in chunks; pending and parked rows are kept. | — |
| Staff clicks **Retry** | Order goes back to its previous status, which re-emits the same routing key, so exactly the failed step runs again. | — |
| Two orders want the last box | Stock rows are locked `FOR UPDATE` in id order: all-or-nothing reservation, no deadlocks. | Second order: `OUT_OF_STOCK` with the item named. |
| Rejection after reservation | `inventory.release` deletes the reservation rows and adds the stock back (idempotent). | Inventory table on the staff page. |
| Patient's phone loses connection | `EventSource` reconnects by itself, and the server always sends the current state first. | "Reconnecting… (your place in line is safe)". |

**Try it:** start with `CHAOS_PACKAGING_FAILURE_RATE=1 docker compose up --build` and approve an order. Watch it
retry, land in the DLQ and turn red on the staff page. Then restart without the variable and click **Retry**.
Or run `docker compose stop rabbitmq`, click around, and `docker compose start rabbitmq`.

## API versioning

The major version is part of the URI: every endpoint lives under `/api/v1/` (`common/ApiPaths.kt`).
Additive changes (new endpoint, new optional field) stay in v1. A breaking change would get `/api/v2/`
next to v1 until all clients have moved. URI versioning was chosen over headers or
media types because it is visible in logs, easy to route and cache, and trivial for the static pages to use.

Each business module is split into `controller`, `dto`, `events`, `handler` (RabbitMQ consumers), `model`,
`repository` and `service` packages. Request and response classes live in the `dto` package (`order/dto`, `inventory/dto`,
`pharmacist/dto`). Controllers never return domain classes directly.


## Technology decisions

- **Spring Boot**: first-class Kotlin support, and Spring AMQP gives listener containers, retries,
  dead-lettering and publisher confirms out of the box, so there is less custom messaging code to own.
- **JdbcClient + Flyway, no JPA/Hibernate**: correctness rests on a few precise SQL statements:
  the conditional status update (`… WHERE status = :expected`, 0 rows = duplicate), row locks on stock
  in a fixed order, `SKIP LOCKED` for the outbox, `DELETE … RETURNING` for releasing stock exactly once.
  With JPA most of these would be `@Modifying`/native queries anyway, while lazy loading and flush timing
  would hide what actually runs. With five tables and no object graph, Hibernate's strengths (change
  tracking, relations, caching) aren't needed. `assertSqlCount` in the tests pins the cost of every
  operation. The price is hand-written row mappers. jOOQ or Spring Data JDBC would be the next step up.
- **Layers**: controller → service → repository. Each module exposes a service (`OrderService`,
  `InventoryService`); other modules and controllers never use another module's repository.
  Read-only screens inside a module (staff list, board) read their own repository directly.
- **Server-Sent Events, not WebSockets**: updates only flow server → patient. SSE works over plain HTTP,
  reconnects automatically and needs no client library.
- **Static HTML + vanilla JS**: four small pages, so no build step and no framework.
- **Modular monolith**: right-sized for a single pharmacy and a few hours of work. The module boundaries are
  message-based, so a module can be split into its own service by moving its package and listeners.

## Assumptions

- The prescription is entered at check-in (kiosk, phone or front desk): name, medications, quantities.
  Doctor verification and insurance are out of scope.
- No authentication: roles are separated by page. The order id in the tracking URL is a random UUID, so
  tickets can't be enumerated.
- The board shows only ticket numbers, and the patient page only the first name (privacy in a waiting room).
- "Out of stock" is decided at check-in and ends the automatic flow: the pharmacist talks to the patient.

## What I'd do next

- Authentication and roles for staff endpoints; audit log of who approved what.
- Order history table (status timeline per order) and an estimated waiting time based on recent throughput.
- Metrics and alerts on outbox lag, DLQ depth and orders stuck in `NEEDS_ATTENTION`.
- Split `api` and `worker` into separate deployments (same code, two Spring profiles) so a consumer
  crash can't take the patient pages down.
- Ordering guarantees per order if the relay ever runs on several instances.
