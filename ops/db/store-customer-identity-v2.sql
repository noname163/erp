-- Apply to ERP HR after store-customer-identity-v1.sql.
BEGIN;
ALTER TABLE store_customer_identity ADD COLUMN canonical_username varchar(254);
UPDATE store_customer_identity SET canonical_username=canonical_email;
ALTER TABLE store_customer_identity
    ALTER COLUMN canonical_username SET NOT NULL,
    ALTER COLUMN canonical_email DROP NOT NULL,
    ADD CONSTRAINT uq_store_customer_identity_username UNIQUE (canonical_username);
COMMIT;
