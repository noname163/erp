-- Apply to ERP HR after store-customer-identity-v1.sql.
BEGIN;
ALTER TABLE store_customer_identity ADD COLUMN canonical_username varchar(254);
UPDATE store_customer_identity SET canonical_username=canonical_email;
ALTER TABLE store_customer_identity
    ALTER COLUMN canonical_username SET NOT NULL,
    ALTER COLUMN canonical_email DROP NOT NULL,
    ADD CONSTRAINT uq_store_customer_identity_username UNIQUE (canonical_username);
-- Allow a previous HR build to finish legacy email enrollments during rollout.
CREATE FUNCTION store_customer_legacy_username() RETURNS trigger LANGUAGE plpgsql AS $legacy_username$
BEGIN
    NEW.canonical_username := COALESCE(NEW.canonical_username, NEW.canonical_email);
    RETURN NEW;
END;
$legacy_username$;
CREATE TRIGGER store_customer_legacy_username
BEFORE INSERT ON store_customer_identity
FOR EACH ROW EXECUTE FUNCTION store_customer_legacy_username();
COMMIT;
