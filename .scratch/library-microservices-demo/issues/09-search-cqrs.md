# 09: Search CQRS read model: Search service → Meilisearch

**What to build:** A separate Search bounded context that builds a queryable read model from catalog events, with search working in the SPA, lag visible, and a rebuild path.

**Blocked by:** 08 Event backbone: Redpanda, schema registry & Catalog outbox

**Status:** ready-for-agent

- [ ] Search service consumes `catalog.events` through a consumer inbox and indexes Books into Meilisearch by title, author, and subject
- [ ] Search API returns relevant matches; a newly created Book becomes searchable after event lag
- [ ] Rebuild endpoint recreates the index from Catalog data and catches up, with progress observable
- [ ] Index lag (events consumed vs produced) is exposed as a metric
- [ ] Duplicate delivery of the same event does not duplicate or corrupt a search document
- [ ] SPA search box queries the Search API and shows results; Playwright "search catalog" journey passes
- [ ] Integration tests use Testcontainers for Redpanda and Meilisearch
