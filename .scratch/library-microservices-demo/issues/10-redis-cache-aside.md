# 10: Redis cache-aside for Catalog

**What to build:** A Redis cache-aside layer on Catalog reads with write invalidation, observable cache metrics, and proof that caching and invalidation work.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** ready-for-agent

- [ ] Redis is deployed in-cluster with memory capped
- [ ] Catalog read endpoints populate Redis on miss and serve from cache on hit
- [ ] Creating, updating, or deleting a Book/Copy invalidates the affected cache entries
- [ ] Cache hit/miss counters are exposed as metrics
- [ ] Integration test with Testcontainers Redis proves a hit on second read and invalidation after an update
