package com.dat.erp.storemanager;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Transactional persistence only. Callers must authorize both actor and trip. */
@Repository
class StoreManagerGrantLedger {
    record Trip(String company, String installation, long id) {}
    record Identity(long account, long profile) {}

    private final JdbcTemplate jdbc;

    StoreManagerGrantLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean change(Trip trip, long expectedVersion, Identity target, boolean active,
                   long administrator, String reason) {
        return jdbc.update("""
            WITH prior AS (
                SELECT version, active, account_id, profile_id FROM store_manager_current_grant
                WHERE company_code = ? AND installation = ? AND trip_id = ?
            )
            INSERT INTO store_manager_grant_event
                (company_code, installation, trip_id, version, active, account_id, profile_id, admin_account_id, reason)
            SELECT ?, ?, ?, CAST(? AS bigint) + 1, ?, ?, ?, ?, ?
            WHERE COALESCE((SELECT version FROM prior), 0) = ?
              AND CASE WHEN ? THEN NOT EXISTS (SELECT 1 FROM prior WHERE active)
                       ELSE EXISTS (SELECT 1 FROM prior WHERE active AND account_id = ? AND profile_id = ?) END
            ON CONFLICT (company_code, installation, trip_id, version) DO NOTHING
            """, trip.company(), trip.installation(), trip.id(), trip.company(), trip.installation(),
            trip.id(), expectedVersion, active, target.account(), target.profile(), administrator, reason,
            expectedVersion, active, target.account(), target.profile()) == 1;
    }

    boolean assigned(Trip trip, Identity target) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM store_manager_current_grant
                WHERE company_code = ? AND installation = ? AND trip_id = ?
                AND active AND account_id = ? AND profile_id = ?)
            """, Boolean.class, trip.company(), trip.installation(), trip.id(), target.account(), target.profile()));
    }
}
