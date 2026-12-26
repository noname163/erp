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
    static final boolean POSTGRES=Boolean.getBoolean("manager.disposable-postgres");
    static final String LOOKUP=UUID.randomUUID().toString();
    static com.sun.net.httpserver.HttpServer fixture;
    static volatile boolean tripAvailable;
    @org.junit.jupiter.api.AfterAll static void stopLookup() {
        if (fixture!=null) fixture.stop(0);
    }
    @Autowired TestRestTemplate http;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) throws Exception {
        fixture=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        fixture.createContext("/internal/v1/manager-trips/test-store/test-company/17", exchange -> {
            boolean valid=exchange.getRequestURI().getPath().endsWith("/17") && "GET".equals(exchange.getRequestMethod())
                    && ("Bearer "+LOOKUP).equals(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(valid && tripAvailable ? 204 : 503,-1);
            exchange.close();
        });
        fixture.start();
        config.add("app.store-manager.enabled",()->true);
        config.add("app.store-manager.lookup-token",()->LOOKUP);
        config.add("app.store-manager.lookup-port",()->fixture.getAddress().getPort());
        config.add("app.store-manager.company",()->"test-company");
        config.add("app.store-manager.installation",()->"test-store");
        config.add("app.store-manager.admin-origin",()->"https://hr.test");
        config.add("cors.allowed-origins",()->"https://hr.test");
        config.add("ERP_HR_STORE_MANAGER_TOKEN",()->TOKEN);
        if (POSTGRES) {
            config.add("spring.datasource.username",()->"manager_fixture");
            config.add("spring.datasource.password",()->"disposable-only");
        }
        config.add("spring.datasource.url",()->POSTGRES ? "jdbc:postgresql://127.0.0.1:55479/manager_http_fixture" : "jdbc:h2:mem:manager-http;DB_CLOSE_DELAY=-1");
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

        if (POSTGRES) {
            db.execute(java.nio.file.Files.readString(java.nio.file.Path.of("ops/db/store-manager-grants-v1.sql")));
            db.update("insert into store_manager_grant_event values(?,?,?,?,?,?,?,?,?,default)",
                    "test-company","test-store",17,1,true,account.getId(),profile.getId(),account.getId(),"setup");
        } else {
        // Model the PostgreSQL current-grant view for isolated H2 HTTP coverage.
        db.execute("create table store_manager_current_grant(installation varchar, company_code varchar, trip_id bigint, account_id bigint, profile_id bigint, active boolean, version bigint default 1)");
        db.update("insert into store_manager_current_grant values(?,?,?,?,?,true,1)",
                "test-store","test-company",17,account.getId(),profile.getId());
        }
        var headers=new HttpHeaders();
        headers.setBearerAuth(TOKEN);
        var login=new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "email",account.getEmail(),"password","fixture password"),headers);
        var check=new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "tripId",17,"accountId",account.getId(),"profileId",profile.getId()),headers);
        String base="/internal/v1/store-managers/";
        assertEquals(200,http.postForEntity(base+"authenticate",login,String.class).getStatusCode().value());
        var boundLogin = new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "accountId",account.getId(),"profileId",profile.getId(),"password","fixture password"),headers);
        assertEquals(200,http.postForEntity(base+"authenticate",boundLogin,String.class).getStatusCode().value());
        var wrongEmployee = new HttpEntity<>(Map.of("company","test-company","installation","test-store",
                "accountId",account.getId(),"profileId",profile.getId()+1,"password","fixture password"),headers);
        assertEquals(403,http.postForEntity(base+"authenticate",wrongEmployee,String.class).getStatusCode().value());
        assertEquals(200,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
        var profileRequest = new HttpEntity<>(Map.of("company", "test-company", "installation", "test-store",
                "accountId", account.getId(), "profileId", profile.getId()), headers);
        var ownProfile = http.postForEntity(base+"profile", profileRequest, com.fasterxml.jackson.databind.JsonNode.class);
        assertEquals(200, ownProfile.getStatusCode().value());
        assertEquals(account.getEmail(), ownProfile.getBody().path("email").asText());
        var wrongProfile = new HttpEntity<>(Map.of("company", "test-company", "installation", "test-store",
                "accountId", account.getId(), "profileId", profile.getId()+1), headers);
        assertEquals(403, http.postForEntity(base+"profile", wrongProfile, String.class).getStatusCode().value());
        if (POSTGRES) {
            db.update("insert into store_manager_grant_event values(?,?,?,?,?,?,?,?,?,default)",
                    "test-company","test-store",17,2,false,account.getId(),profile.getId(),account.getId(),"setup revoke");
        } else db.update("update store_manager_current_grant set active=false where trip_id=17");
        assertEquals(403,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
        assertEquals(403,http.postForEntity(base+"authenticate",login,String.class).getStatusCode().value());
        assertEquals(403,http.postForEntity(base+"authenticate",boundLogin,String.class).getStatusCode().value());
        assertEquals(403, http.postForEntity(base+"profile", profileRequest, String.class).getStatusCode().value());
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
        var mutation=Map.of("version",POSTGRES ? 2 : 1,"accountId",account.getId(),"profileId",profile.getId(),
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
        if (POSTGRES) {
            tripAvailable=true;
            assertEquals(200,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(409,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(200,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
            var revoke=Map.of("version",3,"active",false,"accountId",account.getId(),"profileId",profile.getId(),"reason","retired");
            request.PUT(java.net.http.HttpRequest.BodyPublishers.ofString(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(revoke)));
            assertEquals(200,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403,http.postForEntity(base+"validate",check,String.class).getStatusCode().value());
            assertEquals(4,db.queryForObject("select count(*) from store_manager_grant_event",Integer.class));
        }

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
