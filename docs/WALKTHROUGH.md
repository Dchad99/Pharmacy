# Walkthrough

A guided tour for presenting and reviewing the solution, step by step: first the big picture, then one
prescription followed through the code, then every failure scenario with the code that handles it and the
test that proves it. Paths are relative to `src/main/kotlin/com/pharmacy/` unless stated otherwise.

**Suggested order (~25 min):** demo (5) → architecture (3) → happy path through the code (7) →
failure scenarios (7) → tests (3).

---

## 0. Demo script

```bash
docker compose up --build
```

1. Phone or narrow browser window: http://localhost:8080 → check in with *Ibuprofen ×2 + Amoxicillin ×1*.
   You land on the tracking page: big ticket `A-001`, step 1 → step 2 within a second (stock reserved,
   routed to the pharmacist through RabbitMQ).
2. Second window: http://localhost:8080/board.html, the waiting-room board.
3. Third window: http://localhost:8080/staff.html → **Approve** → **Packed**. The patient's screen turns
   green ("Ready for pickup!"), the tab title changes, and the phone vibrates. The board moves the ticket to the right.
4. **Handed over** → patient sees "All done".
5. Out of stock: check in with *Atorvastatin ×5* (only 3 in stock) → "Some medication is out of stock -
   come to the counter".
6. Failures: see [section 3](#3-failure-scenarios) (stop RabbitMQ, chaos mode).

---

## 1. Architecture in one minute

- **Modular monolith**, one Spring Boot app: `order`, `inventory`, `pharmacist`, `packaging`, `messaging`.
- **PostgreSQL is the source of truth**: every screen reads state from the DB.
- **RabbitMQ moves work between steps**: every status change emits `OrderEvent(orderId, status)` on topic
  exchange `pharmacy` with routing key `order.<status>`. Each automatic step is a durable queue bound to
  the status that triggers it (`messaging/RabbitTopology.kt`):

  | Queue | Bound to | Consumer |
  |---|---|---|
  | `inventory.reserve` | `order.received` | `InventoryListener.onOrderReceived` |
  | `pharmacist.review` | `order.stock_reserved` | `PharmacistQueueListener.onStockReserved` |
  | `packaging` | `order.approved` | `PackagingQueueListener.onApproved` |
  | `inventory.release` | `order.rejected` | `InventoryListener.onOrderRejected` |
  | anonymous, per instance | `order.#` | `StatusUpdatesListener` → SSE to browsers |
  | `pharmacy.dead-letters` | DLX of all work queues | `order/handler/DeadLetterListener` |
  | `<queue>.retry-5000ms` | `pharmacy.retry` (direct) | nobody: TTL, then back to `<queue>` (`DelayedRetryRecoverer`) |
  | `pharmacy.parked` | — | nobody: dead letters that failed too, for a human |

- **Choreography**: no orchestrator. Inventory only knows "stock reserved", and the pharmacist module
  decides that a reserved order needs review.
- **Human steps end in work lists**: a pharmacist doesn't hold an unacked message while thinking.
  The consumer moves the order to `AWAITING_PHARMACIST`, the staff page lists it, and the button calls the API.

**Talking points:** why a monolith (2–5 h budget, "no over-engineering", one transaction across stock and
order), and why the boundaries are still real (modules never call each other to trigger a step, so any
module can be moved into its own service with its listeners).

---

## 2. One prescription through the code

### Step 1 — Check-in: `POST /api/v1/orders`

`order/controller/OrderController.submit` → `order/service/OrderService.submit`

- Validation: bean validation on `SubmitOrderRequest` (name, 1–10 items, quantity 1–10) plus business rules
  in `submit` (known medication, no duplicates).
- In **one transaction**: `OrderRepository.nextTicket` (Postgres sequence → `A-042`), `insert` order +
  items with status `RECEIVED`, `Outbox.enqueue("order.received", event)`.
- Returns `{id, ticket}`; the page redirects to `/track.html?id=…`.

**Why the outbox?** Writing the DB and publishing to RabbitMQ are two systems. If the app crashed between
them, we would lose the event or publish an event for a rolled-back order. The event row commits atomically
with the order instead.

### Step 2 — Outbox relay → RabbitMQ

`messaging/Outbox.kt` (write) → `messaging/OutboxRelay.publishPending` (every 500 ms)

- `select … where published_at is null order by id limit 100 for update skip locked`.
- Publishes the batch, then checks the broker's answer **per message** (correlated publisher confirms +
  `mandatory`), and sets `published_at` only on the messages that were acked and routed:
  - **nack** (broker refused it) or **returned** (no queue bound for the key) → `attempts`, `last_error`,
    retry with backoff (2 s, 4 s … 5 min); after `max-attempts` (10) the row is parked (`failed_at`) for a human;
  - **no answer** (timeout, broker down) → row untouched, retried next tick, no attempt counted.
  One bad event no longer blocks the ones behind it, and acked events are not re-sent because a neighbour failed.
- Result: **at-least-once** delivery. Duplicates are possible by design, and every consumer handles them.

### Step 3 — Reserve stock: `inventory.reserve`

`inventory/handler/InventoryListener.onOrderReceived` (`@Transactional`)

1. `OrderService.lockForProcessing`: row lock; if the order is no longer `RECEIVED`, it's a duplicate → return (ack).
2. `inventory/service/InventoryService.reserve`: `InventoryRepository.lockStock` (`select … for update` on the
   medication rows **ordered by id**, so concurrent orders can't deadlock), checks all items, and only then
   `take` + `addReservation` per item, **all or nothing**. Returns `ReservationResult` naming any shortages.
3. `OrderService.transition(RECEIVED → STOCK_RESERVED)` or `→ OUT_OF_STOCK` with a note naming the missing medication.

The message is acked only after the transaction commits (`acknowledge-mode: auto` acks when the listener
method returns).

### Step 4 — Route to the pharmacist: `pharmacist.review`

`pharmacist/handler/PharmacistQueueListener.kt` + `pharmacist/controller/PharmacistController.kt` → `PharmacistQueueListener.onStockReserved` → `OrderService.advance(STOCK_RESERVED → AWAITING_PHARMACIST)`

`advance` is the idempotent variant: if the conditional update matches 0 rows (duplicate or stale), it logs and returns.

### Step 5 — Pharmacist approves: `POST /api/v1/pharmacist/orders/{id}/approve`

`PharmacistController.approve` → `OrderService.staffAction`

- Locks the order, checks `OrderStatus.canTransitionTo` → otherwise **409** (e.g. packing before approval).
- `transition(AWAITING_PHARMACIST → APPROVED)` + outbox `order.approved`.
- Reject: `→ REJECTED` with the reason (staff only). `order.rejected` → `inventory.release` returns the stock.

### Step 6 — Packaging: `packaging` queue, then `POST /api/v1/packaging/orders/{id}/packed`

`packaging/handler/PackagingQueueListener.kt` + `packaging/controller/PackagingController.kt`: the consumer moves `APPROVED → AWAITING_PACKAGING`, and the packer's click moves it
`→ READY_FOR_PICKUP`.

### Step 7 — Called out and handed over: `POST /api/v1/pharmacist/orders/{id}/handover`

`READY_FOR_PICKUP → COLLECTED`. Cycle complete.

### Running in parallel to all steps: the patient's live screen

- `order/handler/StatusUpdatesListener`: per-instance anonymous queue bound to `order.#`. On every event it refreshes
  **all** connected patients, because any event can change "N people ahead of you".
- `order/service/StatusBroadcaster`: `SseEmitter`s per order and for the board, 15 s heartbeat, cleanup on
  completion, timeout and error. On (re)connect it **sends the current state first**.
- `order/service/PatientViews.kt` (`PatientViewMapper` → `dto/PatientViewResponse`): folds 10 internal statuses into 4 steps + plain-language copy. Shows the first
  name only and never internals.
- `static/track.html`: `EventSource` (auto-reconnect) + GET every 15 s as a fallback; vibration and tab title when ready.

### The state machine

`order/model/OrderStatus.kt`: `canTransitionTo` holds all allowed moves. `OrderRepository.updateStatus` is the
only place the status changes:

```sql
update orders set status = :next, previous_status = status, note = :note, updated_at = now()
where id = :id and status = :expected      -- 0 rows = duplicate/stale → no event
```

---

## 3. Failure scenarios

| # | What goes wrong | How it's handled (code) | Patient / staff see | Proven by |
|---|---|---|---|---|
| F1 | Crash between DB write and publish | Transactional outbox (`Outbox`, `OutboxRelay`) | nothing; event goes out after restart | `ConsumersIT` *relay publishes pending events…*; `OutboxTransactionIT` (rollback leaves no event, commit stores both, `enqueue` outside a transaction fails); outbox rows asserted in `expected/*.yml` |
| F1b | Broker refuses one event (nack) or no queue is bound for it | Per-message confirms + `mandatory`; refused row retried with backoff, parked after 10 attempts; the rest of the batch goes out | nothing; staff/ops see the parked row (`failed_at`, `last_error`) | `OutboxRelayIT` |
| F2 | RabbitMQ down | Relay retries every 500 ms, rows stay pending; screens read DB | "Reconnecting…", status still correct | demo: `docker compose stop rabbitmq` / `start` |
| F3 | Duplicate delivery | Row lock + conditional update; duplicate is acked | nothing | `ConsumersIT` *duplicate delivery reserves only once*, *stale event does not move…*; `OrderServiceTest` *stale or duplicate…* |
| F4 | Consumer throws | Ack after commit; `DelayedRetryRecoverer` moves the message to `<queue>.retry-5000ms` (TTL), it comes back by itself; 3 deliveries, then rejected → DLX. No thread sleeps | nothing yet | `DelayedRetryRecovererTest`, `RetryQueueIT` |
| F5 | Retries exhausted | `DeadLetterListener` → `NEEDS_ATTENTION` + reason | Patient: "Taking a little longer… you don't need to do anything" (stays on its step). Staff: red card, Retry / Reject | `ConsumersIT` *message that failed all retries…*; `OrderControllerIT` *technical failure is shown as a calm delay…*; `PatientViewTest` |
| F5b | DLQ listener fails too | Same delayed retries, then parked in `pharmacy.parked` (not dropped); the failing step is read from the `rejected` x-death entry, not from the retry waits | ops alert on parked depth | `DelayedRetryRecovererTest` *dead letter that keeps failing is parked*; `ConsumersIT` *dead letter that waited in retry queues…* |
| F6 | Staff retries | `OrderService.retry` restores previous status → same routing key → same step runs again | order continues | `StaffControllerIT` *retry restores the previous status…*; `OrderServiceTest` *retry restores…* |
| F7 | Two orders want the last box | `FOR UPDATE` on stock rows in id order, all-or-nothing | one proceeds, one "out of stock" | `PrescriptionFlowE2ETest` *two patients, one box left…* |
| F8 | Out of stock | Nothing reserved, note names the medication | "come to the counter, alternative" | `ConsumersIT` *out of stock reserves nothing…*; E2E *out of stock reaches the patient…* |
| F9 | Rejection after reservation | `inventory.release` deletes reservations and returns stock (idempotent) | stock back on the shelf | `ConsumersIT` *rejection puts reserved stock back - and only once*; E2E *rejected prescription returns its stock…* |
| F10 | Wrong click / out-of-order action | `canTransitionTo` → 409, nothing written | error on staff page | `StaffControllerIT` *cannot pack an order the pharmacist hasn't approved…*, *a failed order can't be pushed forward…* |
| F11 | Invalid input | Bean validation + `require` → 400, nothing written | form error message | `OrderControllerIT` validation tests; `OrderServiceTest` *invalid prescriptions…* |
| F12 | Event for a deleted/unknown order, unreadable message | Logged and acked, not retried forever | nothing | `ConsumersIT` *event for an unknown order…*, *unreadable dead letter…* |
| F13 | Phone loses connection | SSE auto-reconnect, current state sent first, polling fallback | "Reconnecting… (your place in line is safe)" | manual: airplane mode on the tracking page |

**Live demo of F4–F6:** `CHAOS_PACKAGING_FAILURE_RATE=1 docker compose up --build`, approve an order and
watch the logs (3 attempts) → red card on the staff page and a calm message on the patient page. Restart
without the variable → **Retry**.

---

## 4. Scenario → test map

| Scenario | Unit | Integration (`@IT`) | E2E (`@E2E`) |
|---|---|---|---|
| Check-in creates order + items + event atomically | `OrderServiceTest` *check-in stores…* | `OrderControllerIT` *patient checks in and gets a ticket…* (`@ExpectedDataSet`, SQL count) | *prescription goes all the way…* |
| Input validation | `OrderServiceTest` *invalid prescriptions…* | `OrderControllerIT` ×5 (quantity, empty, blank name, unknown, duplicate) | |
| Stock reservation (all-or-nothing) | `InventoryServiceTest` ×5 | `ConsumersIT` *reserves every item…* | full cycle |
| Routing to pharmacist / packaging | | `ConsumersIT` *reserved order lands…*, *approved order lands…* | full cycle |
| Pharmacist approve / reject / hand over | `OrderStatusTest` | `StaffControllerIT` ×4 | full cycle, rejection |
| Packaging | | `StaffControllerIT` *packed makes the order ready…* | full cycle |
| Patient view and plain-language copy | `PatientViewTest` ×4 | `OrderControllerIT` *patient sees…*, *ready order…*, *technical failure…* | `state` asserted |
| Board | | `OrderControllerIT` *board shows only ticket numbers…* | |
| Staff work lists, no N+1 | | `StaffControllerIT` *staff see open orders…* (2 SELECTs) | |
| Inventory restock | | `StaffControllerIT` ×3 | |
| State machine rules | `OrderStatusTest` ×5, `OrderServiceTest` *illegal transition…* | `StaffControllerIT` 409 tests | |
| Failures F1–F12 | see section 3 | see section 3 | see section 3 |

---

## 5. How the tests are built

`src/test/kotlin/com/pharmacy/config/`

- **`@IT` + `IntegrationTestBase`**: Spring Boot test, rolled back per test, shared PostgreSQL/RabbitMQ
  containers (`SharedContainers`, reusable). Relay and listeners are **off**, so consumers are called directly
  and tests are deterministic.
- **DBRider**: `datasets/*.yml` seed, `expected/*.yml` assert. `CleanDatabaseExtension` truncates and
  restarts the ticket sequence first.
- **JSON responses**: `response/success|errors/*.json`, lenient comparison.
- **SQL counting** (`TestConfigToCountSqlQueries`): datasource-proxy around the real DataSource;
  `assertSqlCount(select = 3, update = 3, insert = 3)` pins the cost of each operation. It found the N+1 on the
  staff list.
- **`@E2E` + `E2ETestBase`**: production wiring, Awaitility.

---

## 6. Likely questions

- **Why not Kafka?** The requirement says RabbitMQ, and work queues with acks, DLX and per-step routing fit
  task distribution better than a log.
- **Why not one queue per human?** Humans pick from a list; holding unacked messages while someone thinks
  causes redeliveries and blocks prefetch.
- **Exactly-once?** No: at-least-once plus idempotent consumers (conditional updates, row locks, reservation rows).
- **What if the relay runs on several instances?** `SKIP LOCKED` prevents double sends, but ordering per
  order is no longer guaranteed. Consumers tolerate that because they check the current status.
- **Why plain SQL and not Hibernate?** The correctness lives in a few exact statements (conditional status
  update, ordered `FOR UPDATE`, `SKIP LOCKED`, `DELETE … RETURNING`); with JPA they would be `@Modifying`/native
  queries anyway, and lazy loading / flush timing would hide what runs. `assertSqlCount` makes the cost explicit.
- **Where is the business logic?** In services (`OrderService`, `InventoryService`); repositories are SQL only,
  listeners and controllers are thin adapters.
- **Why SSE and not WebSockets?** One-way updates, plain HTTP, built-in reconnect, no client library.
- **Scaling?** Run more instances: competing consumers on durable queues; per-instance status queue
  fans updates out to each instance's browsers.
- **What would you do next?** See README "What I'd do next" (auth, status history,
  metrics on outbox lag / DLQ and parked depth, api/worker split).
