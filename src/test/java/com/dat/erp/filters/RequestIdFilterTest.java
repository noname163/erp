package com.dat.erp.filters;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.*;

class RequestIdFilterTest {
    @Test
    void logsOnlyTemplateAndOutcomeWithoutPrivateRequestFields() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(RequestIdFilter.SAFE_LOGGER);
        ListAppender<ILoggingEvent> collector = new ListAppender<>();
        collector.start();
        logger.addAppender(collector);
        try {
            var request = new MockHttpServletRequest("GET", "/employees/person@example.test");
            request.setQueryString("salary=secretValue");
            request.addHeader("X-Request-Id", "private-data");
            request.addHeader("Authorization", "Bearer secretValue");
            request.setContent("employee@example.test".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var response = new MockHttpServletResponse();
            new RequestIdFilter().doFilter(request, response, (req, res) -> {
                req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/employees/{id}");
                response.setStatus(403);
            });
            assertEquals(1, collector.list.size());
            String line = collector.list.get(0).getFormattedMessage();
            JsonNode json = new ObjectMapper().readTree(line);
            assertEquals("/employees/{id}", json.get("route").asText());
            assertEquals(403, json.get("status").asInt());
            assertEquals(response.getHeader("X-Request-Id"), json.get("request_id").asText());
            assertFalse(line.contains("secretValue"));
            assertFalse(line.contains("example.test"));
            assertFalse(line.contains("private-data"));
        } finally {
            logger.detachAppender(collector);
        }
    }

    @Test
    void preservesNginxGeneratedHexIdForCrossTierCorrelation() throws Exception {
        String safe = "0123456789abcdef0123456789abcdef";
        var request = new MockHttpServletRequest("GET", "/ignored");
        request.addHeader("X-Request-Id", safe);
        var response = new MockHttpServletResponse();
        new RequestIdFilter().doFilter(request, response, (req, res) -> response.setStatus(401));
        assertEquals(safe, response.getHeader("X-Request-Id"));
    }
}
