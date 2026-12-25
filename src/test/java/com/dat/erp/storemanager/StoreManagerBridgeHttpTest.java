package com.dat.erp.storemanager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.UUID;
import java.util.Map;
import com.dat.erp.entities.*;
import com.dat.erp.repositories.customrepositories.*;
import com.dat.erp.utils.CryptoUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class StoreManagerBridgeHttpTest {
    static final String TOKEN=UUID.randomUUID().toString();
    @Autowired TestRestTemplate http;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("app.store-manager.enabled",()->true);
        config.add("app.store-manager.lookup-token",()->UUID.nameUUIDFromBytes(new byte[]{3}).toString());
        config.add("app.store-manager.lookup-port",()->1);
        config.add("app.store-manager.company",()->"test-company");
        config.add("app.store-manager.installation",()->"test-store");
        config.add("app.store-manager.admin-origin",()->"https://hr.test");
        config.add("ERP_HR_STORE_MANAGER_TOKEN",()->TOKEN);
        config.add("spring.datasource.url",()->"jdbc:h2:mem:manager-http;DB_CLOSE_DELAY=-1");
    }
    @Autowired CompanyRepository companies;
    @Autowired RoleRepository roles;
    @Autowired AccountRepository accounts;
    @Autowired UserProfileRepository profiles;
    @Autowired JdbcTemplate db;

    @Test void loginAndTripValidationReadCurrentGrantAfterRevocation() {
        var company=new Company();
        company.setCode("test-company");
        company.setName("Fixture");
        companies.saveAndFlush(company);
        var role=new Role();
        role.setCode("test-employee");
        role.setName("Employee");
        role.setType("EMPLOYEE");
        role.setIsPublic(true);
        roles.saveAndFlush(role);
        var account=new Account();
        account.setCode("test-account");
        account.setCompanyCode(company.getCode());
        account.setEmail("manager@example.test");
        account.setPasswordHash(CryptoUtils.hash("fixture password"));
        account.setRole(role);
        account.setIsActive(true);
        accounts.saveAndFlush(account);
        var profile=new UserProfile();
        profile.setCode("test-profile");
        profile.setCompanyCode(company.getCode());
        profile.setAccount(account);
        profile.setIsActive(true);
        profiles.saveAndFlush(profile);

        // Model the PostgreSQL current-grant view for isolated H2 HTTP coverage.
        db.execute("create table store_manager_current_grant(installation varchar, company_code varchar, trip_id bigint, account_id bigint, profile_id bigint, active boolean)");
        db.update("insert into store_manager_current_grant values(?,?,?,?,?,true)",
                "test-store","test-company",17,account.getId(),profile.getId());
        var headers=new HttpHeaders();
        headers.setBearerAuth(TOKEN);
        var login=new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "email",account.getEmail(),"password","fixture password"),headers);
        var check=new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "tripId",17,"accountId",account.getId(),"profileId",profile.getId()),headers);
        String base="/internal/v1/store-managers/";
        assertEquals(200,http.postForEntity(base+"authenticate",login,String.class).getStatusCode().value());
        assertEquals(200,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
        db.update("update store_manager_current_grant set active=false where trip_id=17");
        assertEquals(403,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
        assertEquals(403,http.postForEntity(base+"authenticate",login,String.class).getStatusCode().value());
    }

    @Test void privateValidationRequiresOwnCredentialAndExactTenant() {
        var headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String json="""
            {"company":"other","installation":"test-store","accountId":1,"profileId":2,"tripId":3}
            """;
        var route="/internal/v1/store-managers/validate";
        assertEquals(401,http.postForEntity(route,new HttpEntity<>(json,headers),String.class).getStatusCode().value());
        headers.setBearerAuth(TOKEN);
        assertEquals(403,http.postForEntity(route,new HttpEntity<>(json,headers),String.class).getStatusCode().value());
    }
}
