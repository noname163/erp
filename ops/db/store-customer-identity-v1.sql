-- DBA-reviewed migration. Use the dedicated ERP HR PostgreSQL database ONLY.
-- Not in db/migration: ERP HR does not run migration SQL automatically.
BEGIN;
CREATE TABLE store_customer_identity (
    binding_id UUID PRIMARY KEY,
    canonical_email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(60) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
COMMIT;
