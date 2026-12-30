# 19: Event reliability: idempotency, dedup inbox, retry topics & DLQ

**What to build:** Guarantees around asynchronous delivery: duplicate events and repeated commands are not double-applied, and poison messages retry before landing in a DLQ that can be inspected.

**Blocked by:** 08 Event backbone: Redpanda, schema registry & Catalog outbox, 16 Notifications: inbox, Mailpit, choreography

**Status:** resolved

- [x] Commands carry idempotency keys; repeating a command returns the original outcome without repeating side effects
- [x] Consumer inbox deduplication is proven: delivering the same event twice produces one side effect (test)
- [x] A consumer failure retries the configured number of times via retry topics and then routes the message to a DLQ
- [x] A DLQ inspection script lists message payload and headers; replay from the DLQ is supported or its manual procedure documented
- [x] Scenario/test demonstrates a poison message landing in the DLQ without blocking healthy messages on the topic


## Comments

- 2026-12-30: Added command idempotency (`idempotency_key` tables via Circulation `V5__create_idempotency_keys.sql` and Fines `V3__create_idempotency_keys.sql`, `IdempotencyService` in both services) to `POST /api/circulation/loans`, `POST /api/circulation/holds` and `POST /api/fines/{id}/pay` using an optional `Idempotency-Key` header (1-128 chars; blank/overlong -> 400; in-flight reuse -> 409). The first request claims the key, executes and stores the serialized response; repeats replay the original outcome with no extra reserve/loan/hold/payment/outbox side effect; failed commands release the key. Tests: circulation integration `commandsWithSameIdempotencyKeyReplayWithoutRepeatingSideEffects` (borrow + hold place, replay same id/position, reserve count unchanged, one loan/outbox row, invalid keys, different key creates new command); fines integration `payWithIdempotencyKeyReplaysOriginalOutcomeWithoutDoublePayment` (replay same fine response, one payment/outbox row, failed command releases key, in-flight 409).
- Inbox dedup is covered by existing tests proven across services: Fines `duplicateCirculationEventsAreProcessedOnce`, Notifications duplicate delivery test, Search duplicate event test, circulation audit `fine.paid` source_event_id dedup test.
- Fines `circulation.events` consumer now forwards handler failures to `circulation.events.retry` (headers `retry-attempt`, `max-retries`, `error`, `original-topic/partition/offset`) via a retry consumer, retrying up to `FINES_MAX_RETRIES` (default 2); exhausted retries and undecodable poison bytes are routed to `circulation.events.dlq` with `attempts`, `max-retries`, `poison`, `error` and original-location headers. Main offsets commit after forwarding so poison messages never block healthy traffic. Config under `fines.events.retry-topic/dlq-topic/max-retries`.
- Added `DlqInspector` CLI (`com.microdemo.fines.tools.DlqInspector`) + `scripts/inspect-dlq.sh` and Makefile targets `inspect-dlq` / `replay-dlq`: lists DLQ messages as JSON with topic/partition/offset/key, headers and decoded circulation payload (base64 + decodeError when undecodable); `--replay` republishes to `original-topic` or `--target-topic` with `replayed-from-dlq=true`. Manual procedure documented in README.
- Tests: `make test-circulation` 37/37 pass; `make test-fines` 18/18 pass (coverage >= 80% both), including `poisonCirculationEventRetriesViaRetryTopicThenDlqWithoutBlockingHealthyEvents` proving a missing-`dueAt` poison event retries attempts 1/2, lands in DLQ with headers, undecodable bytes go straight to DLQ poison=true, a following healthy loan is still tracked/returned/accrued, and `DlqInspector.run` inspects and replays DLQ records. Live verification: build/deploy rolled out on local Podman, `make smoke` PASS, and through Kong two `POST /api/circulation/loans` calls with the same `Idempotency-Key` returned 201 with the same loan id.
