package com.dat.erp.storedriver;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.Set;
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
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

@Configuration(proxyBeanMethods = false)
public class StoreDriverSecurity {
    public static final String BASE = "/internal/v1/store-drivers";
    private static final int MAX_BODY_BYTES = 4096;
    private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9_-]{32,256}");
    private static final Set<String> PATHS = Set.of(BASE + "/list", BASE + "/search", BASE + "/create", BASE + "/authenticate", BASE + "/validate", BASE + "/resolve", BASE + "/profile", BASE + "/credentials");
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1", "0:0:0:0:0:ffff:127.0.0.1");

    @Bean
    @Order(2)
    SecurityFilterChain storeDriverChain(HttpSecurity http,
            @Value("${app.store-driver.enabled:false}") boolean enabled,
            @Value("${ERP_HR_STORE_DRIVER_TOKEN:}") String token,
            @Value("${ERP_HR_STORE_SHARED_TOKEN:}") String customerToken) throws Exception {
        if (enabled && (!SECRET.matcher(token).matches() || token.equals(customerToken))) {
            throw new IllegalStateException("Store driver requires a distinct securely provisioned service credential");
        }
        return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(BASE + "/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .addFilterBefore(new CredentialFilter(enabled, token, PATHS), AuthorizationFilter.class)
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain storeManagerChain(HttpSecurity http,
            @Value("${app.store-manager.enabled:false}") boolean enabled,
            @Value("${ERP_HR_STORE_MANAGER_TOKEN:}") String token,
            @Value("${ERP_HR_STORE_SHARED_TOKEN:}") String customerToken,
            @Value("${ERP_HR_STORE_DRIVER_TOKEN:}") String driverToken,
            @Value("${app.store-manager.lookup-token:}") String lookupToken) throws Exception {
        if (enabled && (!SECRET.matcher(token).matches() || token.equals(customerToken) || token.equals(driverToken) || token.equals(lookupToken) || lookupToken.equals(customerToken) || lookupToken.equals(driverToken) || !SECRET.matcher(lookupToken).matches())) {
            throw new IllegalStateException("Store manager requires a distinct securely provisioned service credential");
        }
        return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher("/internal/v1/store-managers/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .addFilterBefore(new CredentialFilter(enabled, token, Set.of("/internal/v1/store-managers/authenticate", "/internal/v1/store-managers/validate", "/internal/v1/store-managers/trips", "/internal/v1/store-managers/profile", "/internal/v1/store-managers/credentials")), AuthorizationFilter.class)
                .build();
    }

    private static final class CredentialFilter extends OncePerRequestFilter {
        private final boolean enabled;
        private final byte[] secret;

        private final Set<String> paths;

        private CredentialFilter(boolean enabled, String token, Set<String> paths) {
            this.paths = paths;
            this.enabled = enabled;
            this.secret = token.getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            response.setHeader("Cache-Control", "no-store");
            // No forwarding headers are accepted as a substitute for the direct peer.
            // The reverse proxy must independently exclude all /internal/ routes.
            if (!enabled || !"POST".equals(request.getMethod()) || !paths.contains(path)
                    || request.getQueryString() != null || !LOOPBACK.contains(request.getRemoteAddr())) {
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            Enumeration<String> headers = request.getHeaders("Authorization");
            String header = headers.hasMoreElements() ? headers.nextElement() : "";
            if (headers.hasMoreElements() || !header.startsWith("Bearer ") || header.length() > 263
                    || !MessageDigest.isEqual(secret, header.substring(7).getBytes(StandardCharsets.UTF_8))) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            if (request.getContentLengthLong() > MAX_BODY_BYTES) {
                response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                return;
            }
            // Read at most one extra byte even for unsigned-length or chunked
            // bodies, after peer and credential validation. No body is logged.
            byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                return;
            }
            chain.doFilter(new BoundedBody(request, body), response);
        }
    }

    /** Synchronous, small JSON requests only; no unbounded buffering. */
    public static final class BoundedBody extends HttpServletRequestWrapper {
        private final byte[] body;

        public BoundedBody(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override public int getContentLength() { return body.length; }
        @Override public long getContentLengthLong() { return body.length; }

        @Override
        public ServletInputStream getInputStream() {
            var in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("Asynchronous body reading is not supported");
                }
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] bytes, int off, int len) {
                    return in.read(bytes, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
