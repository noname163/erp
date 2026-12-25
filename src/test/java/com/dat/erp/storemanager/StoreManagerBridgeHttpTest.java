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
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("app.store-manager.enabled",()->true);
        config.add("app.store-manager.lookup-token",()->UUID.nameUUIDFromBytes(new byte[]{3}).toString());
        config.add("app.store-manager.lookup-port",()->1);
        config.add("app.store-manager.company",()->"test-company");
        config.add("app.store-manager.installation",()->"test-store");
        config.add("app.store-manager.admin-origin",()->"https://hr.test");
        config.add("cors.allowed-origins",()->"https://hr.test");
        config.add("ERP_HR_STORE_MANAGER_TOKEN",()->TOKEN);
        config.add("spring.datasource.url",()->"jdbc:h2:mem:manager-http;DB_CLOSE_DELAY=-1");
    }
    @Autowired CompanyRepository companies;
    @Autowired RoleRepository roles;
    @Autowired AccountRepository accounts;
    @Autowired UserProfileRepository profiles;
    @Autowired JdbcTemplate db;
    @Autowired com.dat.erp.utils.JwtUtils jwt;

    @Test void loginAndTripValidationReadCurrentGrantAfterRevocation() throws Exception {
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
        db.execute("create table store_manager_current_grant(installation varchar, company_code varchar, trip_id bigint, account_id bigint, profile_id bigint, active boolean, version bigint default 1)");
        db.update("insert into store_manager_current_grant values(?,?,?,?,?,true,1)",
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
        // The account is an ordinary employee until HR changes its DB role.
        HttpHeaders admin=new HttpHeaders();
        admin.setBearerAuth(jwt.generateToken(account.getEmail(),account.getCode()));
        String adminPath="/api/store-manager/trips";
        assertEquals(403,http.exchange(adminPath,HttpMethod.GET,new HttpEntity<>(admin),String.class).getStatusCode().value());
        role.setType(com.dat.erp.constants.RoleType.ROLE_ADMIN);
        roles.saveAndFlush(role);
        var page=http.exchange(adminPath,HttpMethod.GET,new HttpEntity<>(admin),String.class);
        assertEquals(200,page.getStatusCode().value());
        var csrf=new com.fasterxml.jackson.databind.ObjectMapper().readTree(page.getBody()).get("csrfToken").asText();
        admin.set(HttpHeaders.COOKIE,page.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";")[0]);
        admin.setOrigin("https://hr.test");
        var mutation=Map.of("version",1,"accountId",account.getId(),"profileId",profile.getId(),
                "active",true,"reason","fixture");
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+adminPath+"/17"))
                .header("Authorization",admin.getFirst(HttpHeaders.AUTHORIZATION))
                .header("Cookie",admin.getFirst(HttpHeaders.COOKIE))
                .header("Content-Type","application/json")
                .header("Origin","https://hr.test")
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(mutation)));
        var client=java.net.http.HttpClient.newHttpClient();
        assertEquals(403,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        request.header("X-Store-Manager-CSRF",csrf);
        assertEquals(503,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());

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
