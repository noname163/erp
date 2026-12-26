package com.dat.erp.storeidentity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Configuration(proxyBeanMethods = false)
public class StoreCustomerIdentitySecurity {
    public static final String BASE = "/internal/v1/store-customer-accounts";
    private static final Pattern SERVICE_SECRET = Pattern.compile("[A-Za-z0-9_-]{32,256}");
    private static final String BEARER = "Bearer ";

    @Bean
    @Order(1)
    SecurityFilterChain storeCustomerIdentityChain(
            HttpSecurity http,
            @Value("${app.store-customer-identity.enabled:false}") boolean enabled,
            @Value("${ERP_HR_STORE_SHARED_TOKEN:}") String token) throws Exception {
        if (enabled && !SERVICE_SECRET.matcher(token).matches()) {
            throw new IllegalStateException("Store customer identity requires a securely provisioned service credential");
        }

        // This dedicated chain does not run the HR JWT filter or load/save an HR session.
        return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(BASE + "/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .addFilterBefore(new ServiceCredentialFilter(enabled, token), AuthorizationFilter.class)
                .build();
    }

    private static final class ServiceCredentialFilter extends OncePerRequestFilter {
        private final boolean enabled;
        private final byte[] secret;

        private ServiceCredentialFilter(boolean enabled, String secret) {
            this.enabled = enabled;
            this.secret = secret.getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws IOException, ServletException {
            String path = request.getServletPath();
            if (path.isEmpty()) {
                path = request.getRequestURI().substring(request.getContextPath().length());
            }
            response.setHeader("Cache-Control", "no-store");
            if (!enabled || !"POST".equals(request.getMethod())
                    || !(path.equals(BASE + "/register") || path.equals(BASE + "/authenticate")
                    || path.equals(BASE + "/validate") || path.equals(BASE + "/credentials"))) {
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            Enumeration<String> headers = request.getHeaders("Authorization");
            String header = headers.hasMoreElements() ? headers.nextElement() : "";
            if (headers.hasMoreElements() || !header.startsWith(BEARER) || header.length() > BEARER.length() + 256
                    || !MessageDigest.isEqual(secret, header.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8))) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            if (path.equals(BASE + "/credentials")) {
                if (request.getQueryString() != null || request.getContentLengthLong() > 4096) {
                    response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                    return;
                }
                byte[] body = request.getInputStream().readNBytes(4097);
                if (body.length > 4096) {
                    response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                    return;
                }
                chain.doFilter(new com.dat.erp.storedriver.StoreDriverSecurity.BoundedBody(request, body), response);
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
