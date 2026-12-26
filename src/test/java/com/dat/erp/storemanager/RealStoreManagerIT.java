package com.dat.erp.storemanager;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT)
class RealStoreManagerIT {
    static final String TOKEN="fixture-manager-exclusive-private-token";
    static final boolean POSTGRES=Boolean.getBoolean("manager.disposable-postgres");
    static final String LOOKUP="fixture-lookup-exclusive-private-token";
    @Autowired TestRestTemplate http;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.mail.javamail.JavaMailSenderImpl mail;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) throws Exception {
        if(!POSTGRES) throw new IllegalStateException("Disposable PostgreSQL required");
        config.add("server.address",()->"127.0.0.1");
        config.add("server.port",()->18190);
        config.add("app.store-driver.enabled",()->true);
        config.add("ERP_HR_STORE_DRIVER_COMPANY",()->"test-company");
        config.add("ERP_HR_STORE_DRIVER_DEPARTMENT",()->"dispatch");
        config.add("ERP_HR_STORE_DRIVER_ROLE",()->"driver-employee");
        config.add("ERP_HR_STORE_DRIVER_TOKEN",()->"fixture-driver-exclusive-private-token");
        config.add("app.store-customer-identity.enabled",()->true);
        config.add("ERP_HR_STORE_SHARED_TOKEN",()->"fixture-customer-exclusive-private-token");
        config.add("spring.mail.host",()->"127.0.0.1");
        config.add("management.health.mail.enabled",()->false);
        config.add("app.store-credentials.enabled",()->true);
        config.add("app.store-credentials.origin",()->"https://store.test");
        config.add("app.store-credentials.from",()->"sender@example.test");
        config.add("ERP_HR_STORE_CREDENTIAL_STAMP_KEY",()->"disposable-fixture-key-for-credentials-only-0000");
        config.add("app.store-manager.enabled",()->true);
        config.add("app.store-manager.lookup-token",()->LOOKUP);
        config.add("app.store-manager.lookup-port",()->18189);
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
    @Autowired DepartmentRepository departments;
    @Autowired RoleRepository roles;
    @Autowired AccountRepository accounts;
    @Autowired UserProfileRepository profiles;
    @Autowired JdbcTemplate db;
    @Autowired com.dat.erp.utils.JwtUtils jwt;

    @Test void loginAndTripValidationReadCurrentGrantAfterRevocation() throws Exception {
        var spool = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "store-mail-");
        org.mockito.Mockito.doAnswer(invocation -> {
            org.springframework.mail.SimpleMailMessage message = invocation.getArgument(0);
            String address = message.getTo()[0];
            if (!address.matches("[a-z-]+@example[.]test")) throw new IllegalStateException("Fixture recipient required");
            var file = spool.resolve(address);
            var tmp = java.nio.file.Files.createTempFile(spool, "delivery-", ".tmp");
            java.nio.file.Files.writeString(tmp, message.getText());
            java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            return null;
        }).when(mail).send(org.mockito.ArgumentMatchers.any(org.springframework.mail.SimpleMailMessage.class));
        try {
            verifyStore(spool);
        } finally {
            try (var paths = java.nio.file.Files.list(spool)) {
                for (var path : paths.toList()) java.nio.file.Files.deleteIfExists(path);
            }
            java.nio.file.Files.deleteIfExists(spool);
        }
    }

    private void verifyStore(java.nio.file.Path spool) throws Exception {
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

        for (String migration : java.util.List.of("store-manager-grants-v1.sql",
                "store-customer-identity-v1.sql", "store-customer-identity-v2.sql", "store-credentials-v1.sql")) {
            db.execute(java.nio.file.Files.readString(java.nio.file.Path.of("ops/db", migration)));
        }
        var driverRole=new Role();
        driverRole.setCode("driver-employee"); driverRole.setName("Driver employee");
        driverRole.setType("EMPLOYEE"); driverRole.setIsPublic(true); roles.saveAndFlush(driverRole);
        var driver=new Account();
        driver.setCode("driver-account"); driver.setEmail("driver@example.test");
        driver.setCompanyCode(company.getCode()); driver.setRole(driverRole); driver.setIsActive(true);
        driver.setStoreDriverOnly(true); driver.setStoreDriverEnabled(true);
        driver.setPasswordHash(com.dat.erp.storedriver.StoreDriverPassword.hash("fixture password"));
        accounts.saveAndFlush(driver);
        var driverProfile=new UserProfile();
        driverProfile.setCode("driver-profile"); driverProfile.setCompanyCode(company.getCode());
        var dept=new Department(); dept.setCode("dispatch");dept.setCompanyCode(company.getCode());dept.setName("Dispatch");
        dept.setStatus(com.dat.erp.constants.CommonStatus.ACTIVATE);departments.saveAndFlush(dept);
        driverProfile.setEmployeeNumber("FIX-DR1");driverProfile.setDepartment(dept);driverProfile.setFirstName("Fixture");driverProfile.setLastName("Driver");
        driverProfile.setAccount(driver); driverProfile.setIsActive(true); profiles.saveAndFlush(driverProfile);
        var store=new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:postgresql://127.0.0.1:55478/store_fixture","postgres","disposable-only"));
        store.update("insert into customer_portal_account(username,password_hash,role,enabled) values(?,?,'OPERATOR',true)",
                "fixture-planner",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("fixture password"));
        java.util.UUID legacy = java.util.UUID.randomUUID();
        db.update("INSERT INTO store_customer_identity(binding_id,canonical_email,password_hash) VALUES (?,?,?)",
                legacy, "legacy-buyer@example.test", new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12)
                        .encode("fixture password"));
        store.update("""
                INSERT INTO customer_portal_registration(id,normalized_email,full_name,phone,status)
                VALUES (?,?,?,?,'PENDING')
                """, legacy, "legacy-buyer@example.test", "Legacy buyer", "0901234567");
        store.update("""
                INSERT INTO portal_manager_username(username,installation,company,account_id,profile_id)
                VALUES (?,?,?,?,?)
                """, "fixture-manager", "test-store", "test-company", account.getId(), profile.getId());
        store.update("update bread_delivery set employee_ref=? where id=1",driverProfile.getId().toString());
        store.update("""
                insert into bread_driver_assignment(stop_id,trip_id,identity_source,company_ref,employee_ref,account_ref,order_id)
                select 1,1,'ERP_HR','test-company',?,?,canonical_order_id from customer_portal_request where idempotency_key='fixture-request'
                """,driverProfile.getId().toString(),driver.getId().toString());
        HttpHeaders admin=new HttpHeaders();
        admin.setBearerAuth(jwt.generateToken(account.getEmail(),account.getCode()));
        String adminPath="/api/store-manager/trips";
        assertEquals(403,http.exchange(adminPath,HttpMethod.GET,new HttpEntity<>(admin),String.class).getStatusCode().value());
        role.setType(com.dat.erp.constants.RoleType.ROLE_ADMIN);
        roles.saveAndFlush(role);
        var page=http.exchange(adminPath,HttpMethod.GET,new HttpEntity<>(admin),String.class);
        assertEquals(200,page.getStatusCode().value());
        assertEquals("DEL-2026-0001",http.exchange(adminPath+"/lookup?code=DEL-2026-0001",HttpMethod.GET,
                new HttpEntity<>(admin),com.fasterxml.jackson.databind.JsonNode.class).getBody().path("code").asText());
        var csrf=new com.fasterxml.jackson.databind.ObjectMapper().readTree(page.getBody()).get("csrfToken").asText();
        admin.set(HttpHeaders.COOKIE,page.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";")[0]);
        admin.setOrigin("https://hr.test");
        var mutation=Map.of("version",0,"accountId",account.getId(),"profileId",profile.getId(),
                "active",true,"reason","fixture");
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+adminPath+"/1"))
                .header("Authorization",admin.getFirst(HttpHeaders.AUTHORIZATION))
                .header("Cookie",admin.getFirst(HttpHeaders.COOKIE))
                .header("Content-Type","application/json")
                .header("Origin","https://hr.test")
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(mutation)));
        var client=java.net.http.HttpClient.newHttpClient();
        assertEquals(403,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        request.header("X-Store-Manager-CSRF",csrf);
        assertEquals(200,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(409,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        db.update("""
                INSERT INTO store_manager_grant_event(company_code,installation,trip_id,version,active,
                    account_id,profile_id,admin_account_id,reason) VALUES (?,?,900001,1,true,?,?,?,'second fixture grant')
                """, "test-company", "test-store", account.getId(), profile.getId(), account.getId());
        probe("granted");
        var buyer = store.queryForObject("SELECT id FROM customer_portal_registration WHERE username='fixture-new-buyer'",
                java.util.UUID.class);
        store.update("UPDATE customer_portal_registration SET status='APPROVED' WHERE id=?", buyer);
        store.update("""
                INSERT INTO customer_portal_account(id, username, role, customer_id, enabled, hr_binding_id)
                VALUES (?, 'fixture-new-buyer', 'CUSTOMER', 1, true, ?)
                """, buyer, buyer);
        db.update("UPDATE account SET store_username='fixture-driver' WHERE id=?", driver.getId());
        store.update("INSERT INTO portal_username_claim(username,owner_id,kind) VALUES (?,?,'DRIVER')",
                "fixture-driver", java.util.UUID.randomUUID());
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "credentials",
                spool.toAbsolutePath().toString()).inheritIO().start().waitFor());
        assertEquals(3L, db.queryForObject("SELECT count(*) FROM store_credential_state WHERE verified_email IS NOT NULL", Long.class));
        denyCrossScopeCredentials(port, account.getId(), profile.getId());
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "negative-issue",
                spool.toAbsolutePath().toString(), "expired").inheritIO().start().waitFor());
        db.update("UPDATE store_credential_token SET expires_at=now() - interval '1 second' WHERE purpose='RESET'");
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "negative-consume",
                spool.toAbsolutePath().toString(), "expired").inheritIO().start().waitFor());
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "negative-issue",
                spool.toAbsolutePath().toString(), "disabled").inheritIO().start().waitFor());
        db.update("UPDATE store_customer_identity SET active=false WHERE canonical_username='fixture-new-buyer'");
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "negative-consume",
                spool.toAbsolutePath().toString(), "disabled").inheritIO().start().waitFor());
        assertEquals(0L, db.queryForObject("SELECT count(*) FROM store_credential_token WHERE octet_length(digest) <> 32", Long.class));
        org.junit.jupiter.api.Assertions.assertTrue(CryptoUtils.verifyHash("fixture password",
                db.queryForObject("SELECT password_hash FROM account WHERE id=?", String.class, account.getId())));
        // The first probe's manager cookie is intentionally stale after password changes.
        // Refresh it for the later exact-trip revocation and outage checks.
        assertEquals(0, new ProcessBuilder("python3", "src/test/fixtures/real_manager.py", "refresh-session")
                .inheritIO().start().waitFor());
        var revoke=Map.of("version",1,"active",false,"accountId",account.getId(),"profileId",profile.getId(),"reason","retired");
        request.PUT(java.net.http.HttpRequest.BodyPublishers.ofString(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(revoke)));
        assertEquals(200,client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(8,store.queryForObject("select delivered_quantity from customer_order_item where id=(select order_item_id from portal_order_delivery_link where bread_delivery_id=1)",Integer.class));
        assertEquals(22,store.queryForObject("select remaining_quantity from customer_order_item where id=(select order_item_id from portal_order_delivery_link where bread_delivery_id=1)",Integer.class));
        assertEquals(1,store.queryForObject("select count(*) from delivery_confirmation_request where bread_delivery_id=1",Integer.class));
        assertEquals(0,store.queryForObject("select count(*) from customer_debt",Integer.class));
        probe("revoked");
        probe("manager-offline-driver");
        assertEquals(3,db.queryForObject("select count(*) from store_manager_grant_event",Integer.class));
    }

    private static void denyCrossScopeCredentials(int port, long account, long profile) throws Exception {
        var http = java.net.http.HttpClient.newHttpClient();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var scoped = new java.util.HashMap<>(Map.of("action", "status", "company", "test-company",
                "installation", "test-store", "subject", Long.toString(account), "profile", Long.toString(profile)));
        var uri = java.net.URI.create("http://127.0.0.1:" + port + "/internal/v1/store-managers/credentials");
        var wrongBearer = java.net.http.HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .header("Authorization", "Bearer fixture-driver-exclusive-private-token")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(scoped))).build();
        assertEquals(401, http.send(wrongBearer, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        scoped.put("company", "different-company");
        var wrongCompany = java.net.http.HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + TOKEN)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(scoped))).build();
        assertEquals(403, http.send(wrongCompany, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    private void probe(String state) throws Exception {
        assertEquals(0,new ProcessBuilder("python3","src/test/fixtures/real_manager.py",state).inheritIO().start().waitFor());
    }
}
