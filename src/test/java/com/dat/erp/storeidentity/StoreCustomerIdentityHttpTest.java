package com.dat.erp.storeidentity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoreCustomerIdentityHttpTest {
    private static final String BASE = StoreCustomerIdentitySecurity.BASE;
    private static final String SERVICE_TOKEN = UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
    private static final String PASSWORD = "fixture only long passphrase";

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("app.store-customer-identity.enabled", () -> "true");
        registry.add("ERP_HR_STORE_SHARED_TOKEN", () -> SERVICE_TOKEN);
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:store-identity-http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    }

    @BeforeAll
    void applyTable() throws Exception {
        // Deliberately explicit; the Hibernate model does not contain Store identities.
        String sql = Files.readString(Path.of("ops/db/store-customer-identity-v1.sql"));
        String ddl = sql.substring(sql.indexOf("CREATE TABLE"), sql.indexOf("COMMIT;"))
                .replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE");
        jdbc.execute(ddl);
        jdbc.execute("ALTER TABLE store_customer_identity ADD COLUMN canonical_username varchar(254) NOT NULL UNIQUE");
        jdbc.execute("ALTER TABLE store_customer_identity ALTER COLUMN canonical_email DROP NOT NULL");
    }

    @Test
    void usernameAccountWorksWithoutEmailAndRevocationInvalidatesBinding() {
        UUID id = UUID.randomUUID();
        var credentials = Map.of("bindingId", id.toString(), "username", "fixture-account", "password", "short-ok");
        assertEquals(HttpStatus.OK, post("/register", credentials, SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.OK, post("/authenticate", credentials, SERVICE_TOKEN).getStatusCode());
        var binding = Map.of("bindingId", id.toString(), "username", "fixture-account");
        assertEquals(HttpStatus.OK, post("/validate", binding, SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post("/register", Map.of("bindingId", UUID.randomUUID().toString(),
                "username", "fixture-account", "password", "short-ok"), SERVICE_TOKEN).getStatusCode());
        jdbc.update("UPDATE store_customer_identity SET active = false WHERE binding_id = ?", id);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/validate", binding, SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", credentials, SERVICE_TOKEN).getStatusCode());
    }

    @Test
    void disabledStoreDriverBridgeCannotBeReachedWithCustomerCredential() {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(SERVICE_TOKEN);
        var response = http.postForEntity("/internal/v1/store-drivers/create",
                new HttpEntity<>(Map.of(), headers), String.class);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void requiresServiceAuthAndRejectsOtherMethods() {
        Map<String, String> body = credentials(UUID.randomUUID(), "public@example.test", PASSWORD);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/register", body, null).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, post("/register", body, "wrong-token").getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, http.getForEntity(BASE + "/register", String.class).getStatusCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM store_customer_identity WHERE canonical_email = ?",
                Integer.class, "public@example.test"));
    }

    @Test
    void handlesExactRetryWithoutResettingOrIssuingHrIdentity() {
        UUID id = UUID.randomUUID();
        String email = "customer@example.test";
        var request = credentials(id, "Customer@Example.Test", PASSWORD);
        ResponseEntity<String> enrolled = post("/register", request, SERVICE_TOKEN);
        assertEquals(HttpStatus.OK, enrolled.getStatusCode());
        assertThat(enrolled.getBody()).isEqualTo("{\"bindingId\":\"" + id + "\"}");
        assertThat(enrolled.getHeaders().containsKey(HttpHeaders.SET_COOKIE)).isFalse();

        String hash = jdbc.queryForObject("SELECT password_hash FROM store_customer_identity WHERE binding_id = ?",
                String.class, id);
        assertThat(hash).startsWith("$2a$12$").doesNotContain(PASSWORD);
        assertEquals(HttpStatus.OK, post("/register", credentials(id, email, PASSWORD), SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,
                post("/register", credentials(id, email, "another fixture passphrase"), SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,
                post("/register", credentials(UUID.randomUUID(), email, PASSWORD), SERVICE_TOKEN).getStatusCode());
        assertEquals(hash, jdbc.queryForObject("SELECT password_hash FROM store_customer_identity WHERE binding_id = ?",
                String.class, id));
        assertEquals(HttpStatus.OK, post("/authenticate", request, SERVICE_TOKEN).getStatusCode());
        var wrong = post("/authenticate", credentials(UUID.randomUUID(), email, PASSWORD), SERVICE_TOKEN);
        assertEquals(HttpStatus.UNAUTHORIZED, wrong.getStatusCode());
        assertThat(wrong.getBody()).isEqualTo("{\"code\":\"INVALID_CREDENTIALS\"}");
        assertEquals(wrong.getBody(),
                post("/authenticate", credentials(id, "other@example.test", PASSWORD), SERVICE_TOKEN).getBody());

        var hrLogin = http.postForEntity("/api/auth/login",
                Map.of("username", email, "password", PASSWORD), String.class);
        assertThat(hrLogin.getStatusCode().is4xxClientError()).isTrue();
        assertThat(hrLogin.getHeaders().containsKey(HttpHeaders.SET_COOKIE)).isFalse();

        jdbc.update("UPDATE store_customer_identity SET active = false WHERE binding_id = ?", id);
        assertEquals(HttpStatus.UNAUTHORIZED, post("/authenticate", request, SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post("/register", request, SERVICE_TOKEN).getStatusCode());
    }

    @Test
    void keepsOneRowForConcurrentExactRetry() throws Exception {
        var id = UUID.randomUUID();
        var data = credentials(id, "race@example.test", PASSWORD);
        try {
            var pool = Executors.newFixedThreadPool(2);
            try {
                Callable<HttpStatus> action = () -> HttpStatus.valueOf(post("/register", data, SERVICE_TOKEN).getStatusCode().value());
                var results = pool.invokeAll(List.of(action, action), 15, TimeUnit.SECONDS);
                for (var result : results) assertEquals(HttpStatus.OK, result.get());
            } finally {
                pool.shutdownNow();
            }
        } finally {
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM store_customer_identity WHERE binding_id = ?",
                    Integer.class, id));
        }
    }

    @Test
    void rejectsInvalidInputsWithoutReflectingPasswords() {
        var id = UUID.randomUUID();
        assertEquals(HttpStatus.BAD_REQUEST, post("/register", credentials(id, "bad", PASSWORD), SERVICE_TOKEN).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                post("/register", credentials(id, "long@example.test", "é".repeat(37)), SERVICE_TOKEN).getStatusCode());
        var invalidData = post("/register", Map.of("bindingId", "bad uuid", "email", "bad", "password", PASSWORD),
                SERVICE_TOKEN);
        assertEquals(HttpStatus.BAD_REQUEST, invalidData.getStatusCode());
        assertThat(invalidData.getBody()).isEqualTo("{\"code\":\"INVALID_REQUEST\"}").doesNotContain(PASSWORD);
    }

    private ResponseEntity<String> post(String suffix, Map<String, String> body, String serviceToken) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (serviceToken != null) headers.setBearerAuth(serviceToken);
        return http.postForEntity(BASE + suffix, new HttpEntity<>(body, headers), String.class);
    }

    private Map<String, String> credentials(UUID id, String email, String password) {
        return Map.of("bindingId", id.toString(), "email", email, "password", password);
    }
}
