-- Apply explicitly as the DBA to erp_hr before starting the new binary.
-- Additive only: all existing HR accounts retain current permissions, and none
-- acquires Store driver capability automatically.
BEGIN;
DO $hash_capacity$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
         WHERE table_schema = 'public' AND table_name = 'account'
           AND column_name = 'password_hash'
           AND (data_type = 'text' OR
                (data_type = 'character varying' AND
                 (character_maximum_length IS NULL OR character_maximum_length >= 77)))
    ) THEN
        RAISE EXCEPTION 'Store driver password hash capacity must be reviewed before migration';
    END IF;
END
$hash_capacity$;
ALTER TABLE public.account
    ADD COLUMN IF NOT EXISTS store_driver_only boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS store_driver_enabled boolean NOT NULL DEFAULT false;
DO $verify$
DECLARE
    columns_ok integer;
BEGIN
    SELECT count(*) INTO columns_ok
      FROM information_schema.columns
     WHERE table_schema = 'public' AND table_name = 'account'
       AND column_name IN ('store_driver_only', 'store_driver_enabled')
       AND data_type = 'boolean' AND is_nullable = 'NO'
       AND column_default IN ('false', 'false::boolean');
    IF columns_ok <> 2 THEN
        RAISE EXCEPTION 'Store driver identity columns do not match expected additive schema';
    END IF;
END
$verify$;
COMMIT;
