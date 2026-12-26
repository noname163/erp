package com.dat.erp.storeidentity;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dat.erp.storecredentials.StoreCredentials;
import com.dat.erp.storecredentials.StoreCredentials.Owner;
import com.dat.erp.storecredentials.StoreCredentials.Role;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Hidden;

@RestController
@Hidden
@ConditionalOnProperty(name = "app.store-customer-identity.enabled", havingValue = "true")
@RequestMapping(path = StoreCustomerIdentitySecurity.BASE, consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
public class StoreCustomerIdentityController {
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9!#$%&'*+/=?^`{|}~_-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^`{|}~_-]+)*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+");
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._+\\-]{2,99}");
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final String LOOKUP = """
            SELECT canonical_username, canonical_email, password_hash, active FROM store_customer_identity WHERE binding_id = ?
            """;
    private static final String INSERT = """
            INSERT INTO store_customer_identity (binding_id, canonical_username, canonical_email, password_hash, active)
            VALUES (?, ?, ?, ?, true) ON CONFLICT DO NOTHING
            """;

    private final JdbcTemplate jdbc;
    private final StoreCredentials credentials;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final String dummyHash = encoder.encode(UUID.randomUUID().toString());

    StoreCustomerIdentityController(JdbcTemplate jdbc, StoreCredentials credentials) {
        this.jdbc = jdbc;
        this.credentials = credentials;
    }

    @PostMapping("/register")
    ResponseEntity<?> register(@RequestBody CredentialRequest request) {
        Validated credential = validate(request, true);
        if (credential == null) return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        try {
            Account existing = find(credential.bindingId());
            if (existing != null) return registrationRetry(credential, existing);
            int inserted = jdbc.update(INSERT, credential.bindingId(), credential.username(), credential.email(),
                    encoder.encode(credential.password()));
            if (inserted == 1) return success(credential);
            // At the default READ COMMITTED isolation level, the losing insert waits on either unique
            // key and the next statement sees a winning row. No retry may reset an existing password.
            return registrationRetry(credential, find(credential.bindingId()));
        } catch (DataAccessException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
        }
    }

    @PostMapping("/authenticate")
    ResponseEntity<?> authenticate(@RequestBody CredentialRequest request) {
        Validated credential = validate(request, false);
        if (credential == null) return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        try {
            Account existing = find(credential.bindingId());
            boolean passwordMatches = encoder.matches(credential.password(),
                    existing == null ? dummyHash : existing.hash());
            if (passwordMatches && existing != null && existing.active() && existing.username().equals(credential.username())) {
                return credentials.authenticated(new Binding(credential.bindingId()),
                        customerOwner(credential.bindingId(), existing));
            }
            return error(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        } catch (DataAccessException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
        }
    }

    @PostMapping("/validate")
    ResponseEntity<?> validateBinding(@RequestBody BindingRequest request) {
        if (request == null || request.bindingId() == null || request.username() == null
                || !UUID_SHAPE.matcher(request.bindingId()).matches()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        try {
            UUID id = UUID.fromString(request.bindingId());
            Account account = find(id);
            return account != null && account.active() && account.username().equals(request.username())
                    ? ResponseEntity.ok(new Binding(id)) : error(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        } catch (DataAccessException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
        }
    }

    @PostMapping("/credentials")
    ResponseEntity<?> credentials(@RequestBody StoreCredentials.Request request) {
        if (!credentials.enabled()) return ResponseEntity.notFound().build();
        try {
            return ResponseEntity.ok(credentials.execute(Role.CUSTOMER, "binding", request,
                    key -> resolveCredentialOwner(request, key)));
        } catch (DataAccessException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
        }
    }

    private Owner resolveCredentialOwner(StoreCredentials.Request request, String key) {
        String subject = request.subject();
        if (key != null) {
            var refs = Owner.references(Role.CUSTOMER, "binding", key);
            if (refs.length != 2) return null;
            subject = refs[0];
        }
        if (subject == null || !UUID_SHAPE.matcher(subject).matches()) return null;
        UUID id = UUID.fromString(subject);
        Account account = find(id);
        if (account == null || !account.active() || (key == null && !account.username().equals(request.username()))) {
            return null;
        }
        return customerOwner(id, account);
    }

    private static Owner customerOwner(UUID id, Account account) {
        return new Owner(Role.CUSTOMER, "binding", id.toString(), "-", account.hash(), false);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    private Account find(UUID bindingId) {
        List<Account> rows = jdbc.query(LOOKUP, (row, i) -> new Account(row.getString("canonical_username"),
                row.getString("canonical_email"), row.getString("password_hash"), row.getBoolean("active")), bindingId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ResponseEntity<?> registrationRetry(Validated credential, Account existing) {
        if (existing != null && existing.active() && existing.username().equals(credential.username())
                && Objects.equals(existing.email(), credential.email()) && encoder.matches(credential.password(), existing.hash())) {
            return success(credential);
        }
        return error(HttpStatus.CONFLICT, "REGISTRATION_CONFLICT");
    }

    private static Validated validate(CredentialRequest request, boolean newPassword) {
        if (request == null || request.bindingId() == null || request.password() == null
                || !UUID_SHAPE.matcher(request.bindingId()).matches()) return null;
        String email = request.email();
        if (email != null) {
            if (email.length() > 254) return null;
            email = email.strip().toLowerCase(Locale.ROOT);
            if (!EMAIL.matcher(email).matches() || email.indexOf('@') > 64) return null;
        }
        String username = request.username();
        boolean legacy = username == null;
        if (legacy) username = email;
        if (username == null || (!legacy && !USERNAME.matcher(username).matches())) return null;
        String password = request.password();
        if (password.isBlank() || password.length() > 72 || password.indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(password)
                || password.getBytes(StandardCharsets.UTF_8).length > 72
                || (newPassword && password.codePointCount(0, password.length()) < (legacy ? 12 : 8))) return null;
        return new Validated(UUID.fromString(request.bindingId()), username, email, password);
    }

    private static ResponseEntity<?> success(Validated identity) {
        return ResponseEntity.ok(new Binding(identity.bindingId()));
    }

    private static ResponseEntity<?> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).body(new ErrorBody(code));
    }

    public record CredentialRequest(String bindingId, String username, String email,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password) {
        @Override public String toString() { return "CredentialRequest[redacted]"; }
    }
    private record Validated(UUID bindingId, String username, String email, String password) {
        @Override public String toString() { return "Validated[redacted]"; }
    }
    private record Account(String username, String email, String hash, boolean active) {
        @Override public String toString() { return "Account[redacted]"; }
    }
    public record BindingRequest(String bindingId, String username) {}
    public record Binding(UUID bindingId) {}
    public record ErrorBody(String code) {}
}
