package com.dat.erp.storemanager;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.dat.erp.constants.RoleType;
import com.dat.erp.entities.Account;
import com.dat.erp.entities.Role;
import com.dat.erp.entities.UserProfile;

class StoreManagerEligibilityTest {
    private static final String TENANT = "CMP-FIXTURE";

    private static Account account(String roleType) {
        var role=new Role();role.setType(roleType);role.setCompanyCode(TENANT);role.setIsDeleted(false);
        var a=new Account();a.setId(1L);a.setCompanyCode(TENANT);a.setIsActive(true);a.setIsDeleted(false);a.setRole(role);
        var p=new UserProfile();p.setId(2L);p.setCompanyCode(TENANT);p.setAccount(a);p.setIsActive(true);p.setIsDeleted(false);
        a.setUserProfile(p);return a;
    }

    @Test void inactiveOrUnlinkedProfileCannotAdministerGrants() {
        var admin = account(RoleType.ROLE_ADMIN);
        var profile = admin.getUserProfile();
        profile.setIsActive(false);
        assertFalse(StoreManagerEligibility.grantAdministrator(admin, TENANT));
        profile.setIsActive(true);
        profile.setCompanyCode("CMP-OTHER");
        assertFalse(StoreManagerEligibility.grantAdministrator(admin, TENANT));
        profile.setCompanyCode(TENANT);
        profile.setAccount(null);
        assertFalse(StoreManagerEligibility.grantAdministrator(admin, TENANT));
    }

    @Test void exactActiveTenantAdminOnly() {
        var a=account(RoleType.ROLE_ADMIN);
        assertTrue(StoreManagerEligibility.grantAdministrator(a,TENANT));
        assertFalse(StoreManagerEligibility.grantAdministrator(a,"CMP-OTHER"));
        a.getRole().setType(RoleType.ROLE_SYSTEM_ADMIN);
        assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        a.getRole().setType(RoleType.ROLE_HUMAN_RESOURCES);
        assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        a.getRole().setType(RoleType.ROLE_ADMIN);
        a.setIsActive(false);assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        a.setIsActive(true);a.setIsDeleted(true);assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        a.setIsDeleted(false);a.getRole().setIsDeleted(true);assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        a.getRole().setIsDeleted(false);a.getRole().setCompanyCode("CMP-OTHER");
        assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
    }

    @Test void activeScopedProfileRequiredForManagerButNotByItselfAGrant() {
        var a=account(RoleType.ROLE_EMPLOYEE);
        assertFalse(StoreManagerEligibility.grantAdministrator(a,TENANT));
        assertTrue(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.getUserProfile().setCompanyCode("CMP-OTHER");assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.getUserProfile().setCompanyCode(TENANT);a.getUserProfile().setIsActive(false);
        assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.getUserProfile().setIsActive(true);a.getUserProfile().setIsDeleted(true);
        assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.getUserProfile().setIsDeleted(false);a.getUserProfile().setAccount(null);
        assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.getUserProfile().setAccount(a);a.setStoreDriverOnly(true);
        assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
        a.setStoreDriverOnly(false);a.setPasswordHash("{store-driver-v1}legacy");
        assertFalse(StoreManagerEligibility.managerIdentity(a,TENANT));
    }
}
