package com.dat.erp.filters;

import java.io.IOException;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.pattern.PathPattern;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
    public static final String HEADER_NAME = "X-Request-Id";
    public static final String TRACE_HEADER_NAME = "X-Trace-Id";
    public static final String MDC_KEY = "requestId";
    public static final String TRACE_MDC_KEY = "traceId";

    static final String SAFE_LOGGER = "ERP_HR_OBSERVABILITY";
    private static final Logger EVENTS = LoggerFactory.getLogger(SAFE_LOGGER);
    private static final Pattern ID = Pattern.compile("(?:[0-9a-fA-F]{32}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})");
    private static final Pattern ROUTE = Pattern.compile("/[a-zA-Z0-9_/{}/.:-]{0,159}");
    private static final Set<String> METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String requestId = safeId(request.getHeader(HEADER_NAME), UUID.randomUUID().toString());
        String traceId = safeId(request.getHeader(TRACE_HEADER_NAME), requestId);
        long started = System.nanoTime();

        MDC.put(MDC_KEY, requestId);
        MDC.put(TRACE_MDC_KEY, traceId);
        response.setHeader(HEADER_NAME, requestId);
        response.setHeader(TRACE_HEADER_NAME, traceId);
        boolean failed = true;
        try {
            filterChain.doFilter(request, response);
            failed = false;
        } finally {
            try {
                if (!request.isAsyncStarted()) {
                    int status = response.getStatus();
                    if (failed && status < 500) {
                        status = 500;
                    }
                    String method = METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER";
                    long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    EVENTS.info("{\"event\":\"http_request_completed\",\"http_method\":\"{}\",\"route\":\"{}\",\"status\":{},\"duration_ms\":{},\"request_id\":\"{}\",\"trace_id\":\"{}\"}",
                            method, route(request), status, duration, requestId, traceId);
                }
            } finally {
                MDC.remove(TRACE_MDC_KEY);
                MDC.remove(MDC_KEY);
            }
        }
    }

    private static String safeId(String supplied, String fallback) {
        return supplied != null && ID.matcher(supplied).matches() ? supplied : fallback;
    }

    private static String route(HttpServletRequest request) {
        Object attribute = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String pattern = attribute instanceof PathPattern path ? path.getPatternString()
                : attribute instanceof String string ? string : null;
        return pattern != null && ROUTE.matcher(pattern).matches() ? pattern : "UNMATCHED";
    }
}
