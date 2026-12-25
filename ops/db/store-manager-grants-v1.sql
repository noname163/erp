-- Apply explicitly to the HR database. No Store database connection is required.
BEGIN;
CREATE TABLE store_manager_grant_event (
    company_code varchar(100) NOT NULL CHECK (btrim(company_code) <> ''),
    installation varchar(100) NOT NULL CHECK (btrim(installation) <> ''),
    trip_id bigint NOT NULL CHECK (trip_id > 0),
    version bigint NOT NULL CHECK (version > 0),
    active boolean NOT NULL,
    account_id bigint NOT NULL CHECK (account_id > 0),
    profile_id bigint NOT NULL CHECK (profile_id > 0),
    admin_account_id bigint NOT NULL CHECK (admin_account_id > 0),
    reason varchar(500) NOT NULL CHECK (btrim(reason) <> ''),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (company_code, installation, trip_id, version)
);
-- Each event is the complete state at its version and its own audit record.
-- A revocation retains the exact identity revoked. Readers must select the
-- newest version before filtering for either active status or identity.
CREATE VIEW store_manager_current_grant AS
SELECT DISTINCT ON (company_code, installation, trip_id) *
FROM store_manager_grant_event
ORDER BY company_code, installation, trip_id, version DESC;
COMMIT;
