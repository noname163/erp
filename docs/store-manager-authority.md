# Store trip Manager authority

Apply `ops/db/store-manager-grants-v1.sql` explicitly to HR. A trip is identified by its Store installation, HR company and numeric Store delivery ID. Both scope strings come from server configuration. Existing accounts receive no grant.

## HR administration

The HR browser uses its ordinary authenticated session. GET `/api/store-manager/trips?after=0` returns up to 100 rows ordered by trip ID plus a session-bound `csrfToken`. Use the last trip ID as the next cursor. Each row contains tripId, version, active, accountId and profileId.

PUT `/api/store-manager/trips/{tripId}` with JSON fields version, active, accountId, profileId and reason. Use version zero for a first grant. Send the HR session cookie, the HR authentication credential, the browser Origin and the returned token in X-Store-Manager-CSRF. A successful response contains the updated row. A stale version or incompatible transition returns 409. To replace an active assignee, explicitly revoke then grant against the next version. Revoke accepts the recorded identity even if the person has since left HR.

## Private Store calls

Both routes use POST JSON, an independent bearer credential and direct loopback. Exclude all internal routes from public proxies. Authentication at `/internal/v1/store-managers/authenticate` takes company, installation, email and password. Validation at `/internal/v1/store-managers/validate` takes company, installation, accountId, profileId and tripId. Both return installation, company, accountId and profileId on success. Consumers must validate the current trip before access, writes and retries. Login alone conveys no trip permission.

For grants, HR sends GET to the configured direct loopback Store port at `/internal/v1/manager-trips/{installation}/{company}/{tripId}` with the independent lookup bearer. Store must return 204 only for the exact existing trip. A 404 means missing and every other result blocks the grant. Revocation remains available during a Store outage.

## Configuration

Enable only after both private interfaces and HR database migration are ready. HR properties under `app.store-manager` are enabled, company, installation, admin-origin (exact HTTPS origin), lookup-port and lookup-token. The inbound credential is ERP_HR_STORE_MANAGER_TOKEN. Provision independent manager, lookup, customer and driver credentials server-side. The browser needs neither bridge credential.

## Discovery and availability

Store requests up to 50 current trip IDs per page via private POST `/internal/v1/store-managers/trips` with installation, company, accountId, profileId and an exclusive after cursor. Store resolves the labels locally. HR ADMIN uses GET `/api/store-manager/trips/lookup?code=...` to verify an exact delivery code before granting. The private lookup uses the installation and tenant configured on both servers.

A new shared login checks both eligible HR identity paths before opening a session. A driver login returns 503 if the Manager service cannot rule out a collision. The existing HR endpoints return separate decisions. Taking the first successful response would discard this check. A future single HR classifier would need to apply both eligibility rules in one transaction, reject ambiguous credentials, and preserve the distinct driver-only password domain.
