package com.dat.erp.storedriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.dat.erp.constants.CommonStatus;
import com.dat.erp.entities.Account;
import com.dat.erp.entities.Company;
import com.dat.erp.entities.Department;
import com.dat.erp.entities.Role;
import com.dat.erp.entities.UserProfile;
import com.dat.erp.repositories.customrepositories.AccountRepository;
import com.dat.erp.repositories.customrepositories.CompanyRepository;
import com.dat.erp.repositories.customrepositories.DepartmentRepository;
import com.dat.erp.repositories.customrepositories.RoleRepository;
import com.dat.erp.repositories.customrepositories.UserProfileRepository;
import com.dat.erp.services.EmailService;
import com.dat.erp.utils.CryptoUtils;
import com.dat.erp.utils.JwtUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoreDriverHttpTest {
    private static final String BASE = StoreDriverSecurity.BASE;
    private static final String DRIVER_TOKEN = UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
    private static final String CUSTOMER_TOKEN = UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
    private static final String PASSWORD = "fixture only password 123";
    private static final String COMPANY = "CMP-DRIVER-TEST";
    private static final String DEPARTMENT = "DPM-DRIVER-TEST";
    private static final String EMPLOYEE_ROLE = "ROLE-DRIVER-EMPLOYEE-TEST";
    private static final String OTHER_COMPANY = "CMP-OTHER-TEST";

    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    @Autowired CompanyRepository companies;
    @Autowired RoleRepository roles;
    @Autowired DepartmentRepository departments;
    @Autowired AccountRepository accounts;
    @Autowired UserProfileRepository profiles;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtUtils jwt;
    @MockitoBean EmailService email;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("app.store-driver.enabled", () -> "true");
        registry.add("ERP_HR_STORE_DRIVER_TOKEN", () -> DRIVER_TOKEN);
        registry.add("ERP_HR_STORE_DRIVER_COMPANY", () -> COMPANY);
        registry.add("ERP_HR_STORE_DRIVER_DEPARTMENT", () -> DEPARTMENT);
        registry.add("ERP_HR_STORE_DRIVER_ROLE", () -> EMPLOYEE_ROLE);
        registry.add("app.store-customer-identity.enabled", () -> "true");
        registry.add("ERP_HR_STORE_SHARED_TOKEN", () -> CUSTOMER_TOKEN);
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:store-driver-http;DB_CLOSE_DELAY=-1");
        registry.add("spring.jpa.show-sql", () -> "false");
    }

    @BeforeAll
    void fixtures() {
        seedCompany(COMPANY);
        seedCompany(OTHER_COMPANY);
        Role role = new Role();
        role.setCode(EMPLOYEE_ROLE);
        role.setName("EMPLOYEE");
        role.setType("EMPLOYEE");
        role.setIsPublic(true);
        roles.saveAndFlush(role);
        Department dept = new Department();
        dept.setCode(DEPARTMENT);
        dept.setName("Delivery");
        dept.setCompanyCode(COMPANY);
        dept.setStatus(CommonStatus.ACTIVATE);
        departments.saveAndFlush(dept);
    }

    @Test
    void provisionsAndListsUsernameWithoutEmailWithinDriverScope() throws Exception {
        String username = "fixture-driver-slug";
        var create = Map.of("username",username,"company",COMPANY,"firstName","Lan","lastName","Nguyen",
                "phone","0901234567","password",PASSWORD);
        var outsideTenant = new HashMap<>(create);
        outsideTenant.put("company",OTHER_COMPANY);
        assertEquals(HttpStatus.BAD_REQUEST,post("/create",outsideTenant,DRIVER_TOKEN).getStatusCode());
        assertTrue(accounts.findStoreAccountByUsername(username).isEmpty());
        var created = success(post("/create",create,DRIVER_TOKEN));
        long id = Long.parseLong(created.path("subject").asText());
        assertNull(accounts.findById(id).orElseThrow().getEmail());
        assertEquals(created, success(post("/authenticate", Map.of("username",username,"company",COMPANY,"password",PASSWORD), DRIVER_TOKEN)));
        var profile = post("/profile", validation(created), DRIVER_TOKEN);
        assertEquals(HttpStatus.OK, profile.getStatusCode());
        var profileBody = json.readTree(profile.getBody());
        assertEquals(created, profileBody.path("identity"));
        assertEquals(username, profileBody.path("username").asText());
        assertTrue(profileBody.path("email").isNull());
        var outsideProfile = new HashMap<>(validation(created));
        outsideProfile.put("company", OTHER_COMPANY);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/profile", outsideProfile, DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/profile", validation(created), CUSTOMER_TOKEN).getStatusCode());
        var query = Map.of("company",COMPANY,"term",username,"after",0);
        var listResponse = post("/list",query,DRIVER_TOKEN);
        assertEquals(HttpStatus.OK,listResponse.getStatusCode());
        var listed = json.readTree(listResponse.getBody());
        assertEquals(COMPANY,listed.path("company").asText());
        assertEquals(username,listed.path("drivers").get(0).path("username").asText());
        assertFalse(listed.toString().contains(PASSWORD));
        assertEquals(HttpStatus.UNAUTHORIZED,post("/list",query,CUSTOMER_TOKEN).getStatusCode());
        jdbc.update("UPDATE account SET store_driver_enabled=false WHERE id=?",id);
        assertEquals(HttpStatus.UNAUTHORIZED,post("/validate",validation(created),DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/profile", validation(created), DRIVER_TOKEN).getStatusCode());
        var disabledList = post("/list",query,DRIVER_TOKEN);
        assertEquals(HttpStatus.OK,disabledList.getStatusCode());
        assertFalse(json.readTree(disabledList.getBody()).path("drivers").get(0).path("enabled").asBoolean());
    }

    @Test
    void authorizesOnlyDedicatedCredentialAndExactPostRoutes() {
        long before = accounts.count();
        var data = creation("blocked@example.test");
        assertEquals(HttpStatus.UNAUTHORIZED, post("/create", data, null).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/create", data, CUSTOMER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/create", data, "wrong-test-token").getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, post("/approve", data, DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, http.getForEntity(BASE + "/create", String.class).getStatusCode());
        var customerBridge = http.postForEntity("/internal/v1/store-customer-accounts/register",
                new HttpEntity<>(Map.of(), headers(DRIVER_TOKEN)), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, customerBridge.getStatusCode());
        assertEquals(before, accounts.count());
    }

    @Test
    void limitsActualChunkedBodyAndRejectsQueryParameters() throws Exception {
        long before = accounts.count();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        String tooLarge = "{\"email\":\"" + "a".repeat(5000) + "\"}";
        HttpRequest large = chunked("/create", tooLarge);
        assertEquals(-1, large.bodyPublisher().orElseThrow().contentLength());
        assertEquals(413, client.send(large, HttpResponse.BodyHandlers.discarding()).statusCode());
        HttpRequest small = chunked("/authenticate", json.writeValueAsString(login("unknown@example.test", PASSWORD)));
        assertEquals(401, client.send(small, HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(HttpStatus.NOT_FOUND, post("/create?role=ADMIN", creation("query@example.test"), DRIVER_TOKEN).getStatusCode());
        assertEquals(before, accounts.count());
    }

    private HttpRequest chunked(String suffix, String value) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + BASE + suffix))
                .header("Authorization", "Bearer " + DRIVER_TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8))))
                .build();
    }

    @Test
    void createsExactlyOneHrAccountAndProfileAndIsolatesPublicHrAuth() throws Exception {
        String mail = "new-driver@example.test";
        var response = post("/create", creation("New-Driver@Example.Test"), DRIVER_TOKEN);
        var identity = success(response);
        assertEquals("ERP_HR", identity.get("source").asText());
        assertEquals(COMPANY, identity.get("company").asText());
        assertEquals("DRIVER", identity.get("role").asText());
        assertThat(response.getBody()).doesNotContain(mail, PASSWORD, "passwordHash", "token");

        long accountId = Long.parseLong(identity.get("subject").asText());
        long profileId = Long.parseLong(identity.get("employee").asText());
        var candidate = post("/resolve", Map.of("profileId", Long.toString(profileId)), DRIVER_TOKEN);
        assertEquals(HttpStatus.OK, candidate.getStatusCode());
        var resolved = json.readTree(candidate.getBody());
        assertEquals(identity, resolved.path("identity"));
        assertEquals("Tai Xe Nguyen", resolved.path("displayName").asText());
        assertEquals(2, resolved.size());
        var byEmail = post("/resolve", Map.of("email","NEW-DRIVER@EXAMPLE.TEST"), DRIVER_TOKEN);
        assertEquals(HttpStatus.OK, byEmail.getStatusCode());
        assertEquals(resolved, json.readTree(byEmail.getBody()));
        assertThat(byEmail.getBody()).doesNotContain(mail, PASSWORD, "passwordHash", "token");
        assertEquals(HttpStatus.BAD_REQUEST, post("/resolve",Map.of("email",mail,"profileId",Long.toString(profileId)),DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, post("/resolve",Map.of("email","unknown-driver@example.test"),DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, post("/resolve", Map.of("profileId","999999999"), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/resolve", Map.of("profileId",Long.toString(profileId)), CUSTOMER_TOKEN).getStatusCode());
        Account account = accounts.findById(accountId).orElseThrow();
        UserProfile profile = profiles.findById(profileId).orElseThrow();
        var search=Map.of("term","Tai Xe","after",0);
        var found=post("/search",search,DRIVER_TOKEN);
        assertEquals(HttpStatus.OK,found.getStatusCode());
        assertEquals(COMPANY,json.readTree(found.getBody()).path("company").asText());
        assertThat(found.getBody()).contains(Long.toString(profileId),"Tai Xe Nguyen").doesNotContain(mail,"subject","password");
        assertEquals(HttpStatus.UNAUTHORIZED,post("/search",search,CUSTOMER_TOKEN).getStatusCode());
        var initial=post("/search",Map.of("term","","after",0),DRIVER_TOKEN);
        assertEquals(HttpStatus.OK,initial.getStatusCode());
        assertThat(initial.getBody()).contains("Tai Xe Nguyen").doesNotContain(mail,"subject","password");
        assertEquals(HttpStatus.OK,post("/search",Map.of("term","T","after",0),DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,post("/search",Map.of("term","\t","after",0),DRIVER_TOKEN).getStatusCode());
        var afterProfile=post("/search",Map.of("term","","after",profileId),DRIVER_TOKEN);
        for(var row:json.readTree(afterProfile.getBody()).path("drivers"))
            assertThat(row.path("profileId").asLong()).isGreaterThan(profileId);
        profile.setIsActive(false); profiles.saveAndFlush(profile);
        var hidden=json.readTree(post("/search",search,DRIVER_TOKEN).getBody()).path("drivers");
        for(var row:hidden) assertThat(row.path("profileId").asText()).isNotEqualTo(Long.toString(profileId));
        profile.setIsActive(true); profiles.saveAndFlush(profile);
        assertEquals(mail, account.getEmail());
        assertEquals(COMPANY, account.getCompanyCode());
        assertEquals(COMPANY, profile.getCompanyCode());
        assertEquals("Nguyen", profile.getFirstName());
        assertEquals("Tai Xe", profile.getLastName());
        assertEquals("0901234567", profile.getPhoneNumber());
        assertEquals("STORE_DRIVER_SERVICE", account.getCreatedBy());
        assertEquals("STORE_DRIVER_SERVICE", profile.getCreatedBy());
        assertThat(account.isStoreDriverOnly()).isTrue();
        assertThat(account.isStoreDriverEnabled()).isTrue();
        String hash = account.getPasswordHash();
        assertThat(hash).startsWith("{store-driver-v1}$2a$12$").doesNotContain(PASSWORD);
        // Legacy raw BCrypt verifies neither the Store-only format nor a
        // credential after accidental rollback to code without the marker.
        assertThat(CryptoUtils.verifyHash(PASSWORD, hash)).isFalse();
        assertEquals(1, jdbc.queryForObject("select count(*) from user_profile where account_code=?",
                Integer.class, account.getCode()));

        assertEquals(identity, success(post("/authenticate", login("NEW-DRIVER@EXAMPLE.TEST", PASSWORD), DRIVER_TOKEN)));
        assertEquals(identity, success(post("/validate", validation(identity), DRIVER_TOKEN)));
        var wrong = post("/authenticate", login(mail, "wrong fixture password"), DRIVER_TOKEN);
        assertEquals(HttpStatus.UNAUTHORIZED, wrong.getStatusCode());
        assertEquals(wrong.getBody(),
                post("/authenticate", login("absent@example.test", PASSWORD), DRIVER_TOKEN).getBody());

        assertEquals(HttpStatus.CONFLICT, post("/create", creation(mail), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post("/create", creationWith(mail, "password", "replacement not allowed"), DRIVER_TOKEN).getStatusCode());
        assertEquals(hash, accounts.findById(accountId).orElseThrow().getPasswordHash());

        ResponseEntity<String> hrLogin = http.postForEntity("/api/auth/login", login(mail, PASSWORD), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, hrLogin.getStatusCode());
        assertThat(hrLogin.getHeaders().containsKey(HttpHeaders.SET_COOKIE)).isFalse();

        // Even a synthetic correctly signed HR token for this account cannot
        // authenticate the public HR endpoint; Store never issues such a token.
        var forgedFixture = new HttpHeaders();
        forgedFixture.setBearerAuth(jwt.generateToken(mail, account.getCode()));
        assertEquals(HttpStatus.UNAUTHORIZED, http.exchange("/api/v1/employees", HttpMethod.GET,
                new HttpEntity<>(forgedFixture), String.class).getStatusCode());

        jdbc.update("update account set store_driver_only=false where id=?", accountId);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login(mail, PASSWORD), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, http.postForEntity("/api/auth/login", login(mail, PASSWORD),
                String.class).getStatusCode());
        jdbc.update("update account set store_driver_only=true where id=?", accountId);

        jdbc.update("update account set store_driver_enabled=false where id=?", accountId);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", validation(identity), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login(mail, PASSWORD), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, http.postForEntity("/api/auth/login", login(mail, PASSWORD),
                String.class).getStatusCode());
        assertThat(accounts.findById(accountId).orElseThrow().isStoreDriverOnly()).isTrue();
        verifyNoInteractions(email);
    }

    @Test
    void existingHrEmployeeIsNotEnrolledByStoreAndRetainsOrdinaryLogin() throws Exception {
        Account employee = seedExisting("employee@example.test", COMPANY, false);
        var login = login(employee.getEmail(), PASSWORD);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login, DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post("/create", creation("EMPLOYEE@EXAMPLE.TEST"), DRIVER_TOKEN).getStatusCode());
        assertThat(accounts.findById(employee.getId()).orElseThrow().isStoreDriverEnabled()).isFalse();
        assertEquals(HttpStatus.OK, http.postForEntity("/api/auth/login", login, String.class).getStatusCode());

        // This simulates a reviewed HR-only enrollment, not a Store API.
        jdbc.update("update account set store_driver_enabled=true where id=?", employee.getId());
        var identity = success(post("/authenticate", login, DRIVER_TOKEN));
        assertEquals(employee.getId().toString(), identity.get("subject").asText());
        assertThat(accounts.findById(employee.getId()).orElseThrow().isStoreDriverOnly()).isFalse();
        assertEquals(HttpStatus.OK, http.postForEntity("/api/auth/login", login, String.class).getStatusCode());

        long employeeId = Long.parseLong(identity.get("employee").asText());
        var exact = validation(identity);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", Map.of("company", OTHER_COMPANY,
                "employee", exact.get("employee"), "subject", exact.get("subject")), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", Map.of("company", COMPANY,
                "employee", Long.toString(employeeId + 10000), "subject", exact.get("subject")), DRIVER_TOKEN).getStatusCode());

        jdbc.update("update user_profile set is_active=false where id=?", employeeId);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", exact, DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login, DRIVER_TOKEN).getStatusCode());
        jdbc.update("update user_profile set is_active=true,is_deleted=true where id=?", employeeId);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", exact, DRIVER_TOKEN).getStatusCode());
        jdbc.update("update user_profile set is_deleted=false,company_code=? where id=?", OTHER_COMPANY, employeeId);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", exact, DRIVER_TOKEN).getStatusCode());
        jdbc.update("update user_profile set company_code=? where id=?", COMPANY, employeeId);
        jdbc.update("update account set is_active=false where id=?", employee.getId());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", exact, DRIVER_TOKEN).getStatusCode());
        jdbc.update("update account set is_active=true,is_deleted=true where id=?", employee.getId());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login, DRIVER_TOKEN).getStatusCode());
        jdbc.update("update account set is_deleted=false,store_driver_enabled=false where id=?", employee.getId());
    }

    @Test
    void rejectsCrossTenantAndUntrustedRoleAndInvalidFields() throws Exception {
        Account other = seedExisting("other-tenant@example.test", OTHER_COMPANY, true);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", login(other.getEmail(), PASSWORD), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post("/create", creation(other.getEmail()), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, post("/create", creationWith("role@example.test", "role", "ADMIN"), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, post("/create", creationWith("tenant@example.test", "company", OTHER_COMPANY), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, post("/create", creationWith("dept@example.test", "department", "DPM-OTHER"), DRIVER_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, post("/create", creationWith("short@example.test", "password", "short"), DRIVER_TOKEN).getStatusCode());
        var invalid = post("/create", creationWith("bytes@example.test", "password", "é".repeat(37)), DRIVER_TOKEN);
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        assertThat(invalid.getBody()).doesNotContain("é", "bytes@example.test");
        assertEquals(HttpStatus.BAD_REQUEST, post("/create", creationWith("phone@example.test", "phone", "-------"), DRIVER_TOKEN).getStatusCode());

        Role role = roles.findByCode(EMPLOYEE_ROLE).orElseThrow();
        role.setType("ADMIN");
        roles.saveAndFlush(role);
        try {
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, post("/create", creation("bad-config@example.test"), DRIVER_TOKEN).getStatusCode());
            assertThat(accounts.findByEmail("bad-config@example.test")).isEmpty();
        } finally {
            role.setType("EMPLOYEE");
            roles.saveAndFlush(role);
        }
        Department dept = departments.findByCode(DEPARTMENT).orElseThrow();
        dept.setStatus(CommonStatus.DEACTIVATED);
        departments.saveAndFlush(dept);
        try {
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, post("/create", creation("bad-dept@example.test"), DRIVER_TOKEN).getStatusCode());
            assertThat(accounts.findByEmail("bad-dept@example.test")).isEmpty();
        } finally {
            dept.setStatus(CommonStatus.ACTIVATE);
            departments.saveAndFlush(dept);
        }
    }

    @Test
    void concurrentRetryDoesNotOverwriteOrDuplicateProfile() throws Exception {
        String mail = "driver-race@example.test";
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<HttpStatus> call = () -> HttpStatus.valueOf(post("/create", creation(mail), DRIVER_TOKEN).getStatusCode().value());
            var results = pool.invokeAll(List.of(call, call), 30, TimeUnit.SECONDS);
            assertThat(results.get(0).get()).isIn(HttpStatus.OK, HttpStatus.CONFLICT);
            assertThat(Set.of(results.get(0).get(), results.get(1).get())).isEqualTo(Set.of(HttpStatus.OK, HttpStatus.CONFLICT));
        } finally {
            pool.shutdownNow();
        }
        Account account = accounts.findByEmail(mail).orElseThrow();
        assertEquals(1, jdbc.queryForObject("select count(*) from account where email=?", Integer.class, mail));
        assertEquals(1, jdbc.queryForObject("select count(*) from user_profile where account_code=?",
                Integer.class, account.getCode()));
        verifyNoInteractions(email);
    }

    private void seedCompany(String code) {
        Company company = new Company();
        company.setCode(code);
        company.setName(code);
        companies.saveAndFlush(company);
    }

    private Account seedExisting(String email, String company, boolean enabled) {
        Account a = new Account();
        a.setCode("ACC-FIXTURE-" + UUID.randomUUID());
        a.setCompanyCode(company);
        a.setEmail(email);
        a.setPasswordHash(CryptoUtils.hash(PASSWORD));
        a.setIsActive(true);
        a.setStoreDriverEnabled(enabled);
        a.setRole(roles.findByCode(EMPLOYEE_ROLE).orElseThrow());
        a = accounts.saveAndFlush(a);
        UserProfile p = new UserProfile();
        p.setCode("USR-FIXTURE-" + UUID.randomUUID());
        p.setCompanyCode(company);
        p.setAccount(a);
        p.setIsActive(true);
        p.setFirstName("Ordinary");
        p.setLastName("Employee");
        profiles.saveAndFlush(p);
        return a;
    }

    private JsonNode success(ResponseEntity<String> response) throws Exception {
        assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
        assertThat(response.getHeaders().containsKey(HttpHeaders.SET_COOKIE)).isFalse();
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        JsonNode body = json.readTree(response.getBody());
        assertThat(body.size()).isEqualTo(5);
        return body;
    }

    private static Map<String, String> validation(JsonNode identity) {
        return Map.of("company", identity.get("company").asText(), "employee", identity.get("employee").asText(),
                "subject", identity.get("subject").asText());
    }

    private ResponseEntity<String> post(String suffix, Map<String, ?> body, String serviceToken) {
        return http.postForEntity(BASE + suffix, new HttpEntity<>(body, headers(serviceToken)), String.class);
    }

    private static HttpHeaders headers(String serviceToken) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (serviceToken != null) headers.setBearerAuth(serviceToken);
        return headers;
    }

    private static Map<String, String> creation(String email) {
        return Map.of("email", email, "firstName", "Nguyen", "lastName", "Tai Xe", "phone", "0901234567",
                "password", PASSWORD);
    }

    private static Map<String, String> creationWith(String email, String key, String value) {
        var request = new HashMap<>(creation(email));
        request.put(key, value);
        return request;
    }

    private static Map<String, String> login(String email, String password) {
        return Map.of("email", email, "password", password);
    }
}
