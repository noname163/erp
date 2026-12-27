-- Apply to ERP HR after store-driver-identity-v1.sql.
BEGIN;
ALTER TABLE public.account ADD COLUMN store_username varchar(100);
ALTER TABLE public.account ALTER COLUMN email DROP NOT NULL;
ALTER TABLE public.account ADD CONSTRAINT ck_account_email_or_store_driver
    CHECK (email IS NOT NULL OR (store_driver_only AND store_username IS NOT NULL));
ALTER TABLE public.account ADD CONSTRAINT ck_account_store_username
    CHECK (store_username IS NULL OR store_username ~ '^[a-z0-9][a-z0-9._+-]{2,99}$');
CREATE UNIQUE INDEX uq_account_store_username ON public.account (store_username);
COMMIT;
