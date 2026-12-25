package com.dat.erp.storemanager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.UUID;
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
