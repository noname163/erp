-- Apply only to ERP HR after the customer, driver and manager Store identity migrations.
BEGIN;

ALTER TABLE public.account ADD COLUMN IF NOT EXISTS store_driver_password_hash varchar(80);
ALTER TABLE public.account ADD COLUMN IF NOT EXISTS store_manager_password_hash varchar(60);

CREATE TABLE public.store_credential_state (
    owner_key varchar(360) PRIMARY KEY,
    verified_email varchar(254)
);

CREATE TABLE public.store_credential_limit (
    owner_key varchar(360) NOT NULL REFERENCES public.store_credential_state (owner_key) ON DELETE CASCADE,
    purpose varchar(6) NOT NULL CHECK (purpose IN ('FORGOT', 'REAUTH')),
    attempts smallint NOT NULL DEFAULT 0,
    window_start timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (owner_key, purpose)
);

CREATE TABLE public.store_credential_token (
    digest bytea PRIMARY KEY CHECK (octet_length(digest) = 32),
    owner_key varchar(360) NOT NULL REFERENCES public.store_credential_state (owner_key) ON DELETE CASCADE,
    purpose varchar(6) NOT NULL CHECK (purpose IN ('VERIFY', 'RESET')),
    email varchar(254) NOT NULL,
    credential_stamp varchar(43) NOT NULL,
    expires_at timestamptz NOT NULL,
    UNIQUE (owner_key, purpose)
);

COMMIT;
