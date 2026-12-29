# 13: MinIO + cover/e-book uploads + librarian catalog UI

**What to build:** Object storage for catalog media plus the librarian-facing catalog management experience: upload covers and e-book files, manage titles and copies, and show covers to members.

**Blocked by:** 05 Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**Status:** ready-for-agent

- [ ] MinIO runs in-cluster and Catalog stores cover images and e-book files through the S3 API
- [ ] Librarian SPA screens allow adding and editing Books and Copies and uploading a cover image
- [ ] A member's Book detail page displays the cover image; uploaded e-book objects are retrievable through the catalog
- [ ] Tests cover upload through the service and the librarian UI journey; Testcontainers MinIO is used for integration tests
