# ERP Store driver identity — phase 1 (HR)

Scope: HR keeps the real account, profile, password hash and explicit driver eligibility.
Store ADMIN/OPERATOR may create only a driver using a private S2S call, using the
same account/profile persistence path as HR employee creation. No duplicate account
or password database; no HR JWT or HR admin credential. Driver-only accounts are
deliberately blocked from public HR login and JWT authentication even if driver
eligibility is later revoked or the private bridge is disabled. Other existing
HR employee accounts are unaffected. Store creation does not send welcome mail
or return the supplied initial password; use a safe initial password handoff.
Reset/change password screen for driver-only users is not included in phase 1.

## Deployment (owner-approved only)

1. Backup the HR database and verify the backup; apply reviewed additive
   `ops/db/store-driver-identity-v1.sql` in **erp_hr**. The script adds two boolean
   columns default false, not a new table. It also verifies existing password_hash
   capacity (at least 77 characters; no widening). Confirm both columns have the intended
   default and nullability, and never remove existing driver-only markers while
   the new code is active. Preserve a patched rollback artifact with the driver-only
   HR deny gate; do **not** roll back to any legacy HR binary once driver-only
   accounts exist. A legacy binary does not enforce the marker (even a simple
   inactive flag is insufficient in the legacy login implementation). New
   Store-only hashes have the distinct {store-driver-v1} prefix followed by a
   standard 60-character BCrypt hash, which the old raw BCrypt login cannot
   verify, adding defense in depth rather than authorizing legacy rollback.
   In an outage, switch off the private bridge using the patched binary instead.
2. Review actual HR tenant code, active department code in that tenant, and the
   exact nondeleted role code of type EMPLOYEE belonging to that tenant or
   explicitly public. Never configure a privileged role. Populate the HR service
   environment (root-controlled, not source/repo):
   - `ERP_HR_STORE_DRIVER_ENABLED=true` (default false)
   - `ERP_HR_STORE_DRIVER_TOKEN` a fresh random ≥32-character base64url secret;
     distinct from the customer bridge token and shared only with Store BE.
   - `ERP_HR_STORE_DRIVER_COMPANY`, `ERP_HR_STORE_DRIVER_DEPARTMENT`,
     `ERP_HR_STORE_DRIVER_ROLE` from the reviewed HR rows.
   Missing/malformed enabled config fails startup; deleted/mismatched HR scope
   fails closed. Use HR DB schema validation for production (no automatic schema
   mutation).
3. Keep HR /internal/ **unreachable through Nginx/public listener**. Store calls
   HR directly over same-VM loopback (127.0.0.1:8082); HR rejects nonloopback
   peers and any method/path not specifically allowed. Do not trust forwarded
   client headers; independently block /internal/ at every public ingress.
   Do not enable HTTP body/header dumps, SQL bind logging or database detailed
   statement/error logging of these calls.
4. Roll out HR first, verify disabled external route and scoped private smoke
   contract, then Store. Stage 1 grants no trip assignment, delivery confirmation,
   accounting, or manager privileges. Store validates driver identity on every
   protected request. Use synthetic disposable DB for write tests.
5. Monitor only bounded request route/status/latency and outcome codes, not emails,
   names, phone, password/hash, request content or token. Both entities are audited
   as STORE_DRIVER_SERVICE. Store BE owns the individual ADMIN/OPERATOR audit.

## HTTP contract (HR private only)

POST JSON to `/internal/v1/store-drivers/create`, `/authenticate`, `/validate`
with Authorization: Bearer configured driver service token. No cache/cookies/JWT.
The HR private filter rejects query parameters and caps actual JSON at 4096
bytes even on chunked requests (413). It validates peer and credential before
reading the body.
- create: {email,firstName,lastName,phone,password}; optional gender
  MALE/FEMALE/OTHER accepted for compatibility only (not persisted; legacy DTO
  gender was unused). Normalizes email lowercase, phone stored on HR profile.
  Password 12+ code points, UTF-8 ≤72 bytes; BCrypt cost 12 with
  Store-only version prefix. No change to existing HR employee hashes. Unknown fields
  (including role/company/department) are rejected, not ignored. Existing email
  in any tenant or concurrent retry is 409; existing password/role/capability
  never changed. A lost response must not automatically recreate or reset:
  operator checks the HR account and can retry login.
- authenticate: {email,password}; existing HR eligible employee can use original
  email/password (only create enforces minimum length). An account must have
  explicitly enabled driver capability, active nondeleted scoped account and
  profile, and configured nonprivileged HR employee role.
- validate: {company,employee,subject}; all strings; exact HR tenant, profile ID
  and account ID returned at login. Always fetch current DB; no cache.
- success (200): {source:"ERP_HR",company,employee,subject,role:"DRIVER"}; IDs
  decimal strings and company the configured stable HR company code.
- 400 INVALID_REQUEST, 401 INVALID_CREDENTIALS (including revocation, disabled,
  wrong tenant/employee/account or wrong password), 409 DRIVER_ACCOUNT_CONFLICT,
  503 IDENTITY_UNAVAILABLE. Wrong/absent service credential has empty 401;
  disabled/wrong method/other routes 404. No retries that mutate an existing
  account, no broad HR authority.

## Existing employee enrollment and revocation (reviewed HR operator/DBA only)

Both columns default false. Store creation never upgrades an existing account.
Before enabling an ordinary HR employee for Store, identify the exact numeric
account.id and user_profile.id from the configured tenant; verify active/not
deleted and exact EMPLOYEE role and confirm identity with HR. In a transaction,
lock both rows and change **only store_driver_enabled** after verifying their
company/code/account link and role. Existing ordinary HR login stays available;
new Store-only accounts never gain ordinary HR login. To revoke, atomically set
store_driver_enabled=false on the exact account ID/tenant; never unset
store_driver_only. Account/profile deactivation or deletion independently
invalidates Store sessions. No enrollment/revocation API is exposed to Store.

Suggested prepared reviewed enrollment (psql named variables populated by DBA
after lookup, not user-supplied HTTP input):

    BEGIN;
    UPDATE public.account a
       SET store_driver_enabled=true
      FROM public.user_profile p, public.role r, public.company c
     WHERE a.id = :'account_id'::bigint
       AND p.id = :'profile_id'::bigint AND p.account_code=a.code
       AND a.company_code=:'company_code' AND p.company_code=a.company_code
       AND c.code=a.company_code AND c.is_deleted=false
       AND r.code=a.role_code AND r.code=:'employee_role_code'
       AND r.type='EMPLOYEE' AND r.is_deleted=false
       AND (r.is_public=true OR r.company_code=a.company_code)
       AND a.is_active=true AND p.is_active=true
       AND a.is_deleted=false AND p.is_deleted=false
       AND a.store_driver_only=false
       AND a.store_driver_enabled=false;
    -- Exactly one row; otherwise ROLLBACK and investigate.
    -- Confirm HR identity and explicit owner approval before COMMIT.

To revoke exact identity:

    BEGIN;
    UPDATE public.account
       SET store_driver_enabled=false
     WHERE id=:'account_id'::bigint AND company_code=:'company_code'
       AND store_driver_enabled=true;
    -- Exactly one row; otherwise review/ROLLBACK.
    -- COMMIT only after reviewed result.

Never expose these SQL commands through a Store endpoint.
