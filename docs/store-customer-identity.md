# ERP Store customer identities in ERP HR

ERP HR stores separate customer credentials in the HR PostgreSQL database. These credentials
do not correspond to HR employees, HR portal accounts, JWTs, or HR roles. ERP Store owns the
registration approval, local customer/tenant relationship, and authenticated Store session. Store must keep newly registered accounts pending until staff approval and must not issue a usable customer session or orders beforehand. A verified,
server-owned UUID identifies one Store customer binding and is never treated as a client authorization.

## Deployment sequence (owner-approved)

1. Apply `ops/db/store-customer-identity-v1.sql` to the ERP HR database, in a separate reviewed
   schema change. Confirm table owner and grant only `SELECT` and `INSERT` on the new table to
   the ERP HR application role if migration owner differs. Do not enable Hibernate schema updates.
2. Keep the internal API on the private ERP HR listener. On this VM use the direct loopback origin
   from ERP Store and do not expose `/internal/` through a public reverse proxy. If hosts are split,
   use HTTPS and a private/allow-listed path to the upstream. Do not enable HTTP body, JDBC bind
   or authorization header logging.
3. Provision a fresh dedicated, random service secret (base64url or hex, 32–256 characters) as
   `ERP_HR_STORE_SHARED_TOKEN` in the server-only environment. It is not an HR JWT signing secret.
   Enable `app.store-customer-identity.enabled=true` in the HR runtime only after migration.
   Missing/invalid secret fails startup when enabled; the internal route is otherwise closed.
   Coordinate rotation on both services and test with isolated customer fixtures first.

## Internal HTTP contract

`POST /internal/v1/store-customer-accounts/register` and `POST /internal/v1/store-customer-accounts/authenticate`
require `Authorization: Bearer <dedicated service token>` and JSON
`{ "bindingId": "<uuid>", "email": "<email>", "password": "<password>" }`.
When valid, both return HTTP 200 with `{ "bindingId": "<same UUID>" }`; never return an HR token.
A registration password has at least 12 Unicode code points and at most 72 UTF-8 bytes.
The HR service canonicalizes ASCII email to lowercase; the UUID and canonical email are each unique.
Exact retry of an active identity and the same password returns HTTP 200; conflicting bindings,
e-mails, inactive identities, or mismatched password retry return HTTP 409 without changing data.
Wrong ID, email, password, or inactive identity all return the same invalid credentials response (401).
Malformed input is 400; unavailable DB is 503. Account deactivation is administrative, not a public API.
