package com.dat.erp.storemanager;

import java.util.Objects;
import com.dat.erp.constants.RoleType;
import com.dat.erp.entities.Account;
import com.dat.erp.entities.UserProfile;
import com.dat.erp.storedriver.StoreDriverPassword;

/**
 * Current HR database identity checks for the narrowly scoped Manager bridge.
 * Callers must reload the account with profile and role in their own transaction.
 * This class does not grant access by HR title, department or JWT claims.
 */
final class StoreManagerEligibility {
    private StoreManagerEligibility() {}

    static boolean grantAdministrator(Account account, String company) {
        return activeOrdinaryAccount(account, company)
                && RoleType.ROLE_ADMIN.equals(account.getRole().getType());
    }

    static boolean managerIdentity(Account account, String company) {
        if (!activeOrdinaryAccount(account, company)) return false;
        var profile = account.getUserProfile();
        return profile != null && positive(profile.getId()) && company.equals(profile.getCompanyCode())
                && Boolean.TRUE.equals(profile.getIsActive()) && Boolean.FALSE.equals(profile.getIsDeleted())
                && profile.getAccount() != null && Objects.equals(account.getId(), profile.getAccount().getId());
    }

    private static boolean activeOrdinaryAccount(Account account, String company) {
        if (company == null || company.isBlank() || account == null || !positive(account.getId())
                || !company.equals(account.getCompanyCode()) || !Boolean.TRUE.equals(account.getIsActive())
                || !Boolean.FALSE.equals(account.getIsDeleted()) || account.isStoreDriverOnly()
                || StoreDriverPassword.isDriverHash(account.getPasswordHash())) return false;
        var role = account.getRole();
        return role != null && Boolean.FALSE.equals(role.getIsDeleted()) && role.getType() != null
                && (Boolean.TRUE.equals(role.getIsPublic()) || company.equals(role.getCompanyCode()));
    }

    private static boolean positive(Long id) { return id != null && id > 0; }
}
