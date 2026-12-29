# 19: Event reliability: idempotency, dedup inbox, retry topics & DLQ

**What to build:** Guarantees around asynchronous delivery: duplicate events and repeated commands are not double-applied, and poison messages retry before landing in a DLQ that can be inspected.

**Blocked by:** 08 Event backbone: Redpanda, schema registry & Catalog outbox, 16 Notifications: inbox, Mailpit, choreography

**Status:** ready-for-agent

- [ ] Commands carry idempotency keys; repeating a command returns the original outcome without repeating side effects
- [ ] Consumer inbox deduplication is proven: delivering the same event twice produces one side effect (test)
- [ ] A consumer failure retries the configured number of times via retry topics and then routes the message to a DLQ
- [ ] A DLQ inspection script lists message payload and headers; replay from the DLQ is supported or its manual procedure documented
- [ ] Scenario/test demonstrates a poison message landing in the DLQ without blocking healthy messages on the topic
