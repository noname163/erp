package com.dat.erp.storedriver;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dat.erp.storecredentials.StoreCredentials;
import com.fasterxml.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.Hidden;

@RestController
@Hidden
@ConditionalOnProperty(name = "app.store-driver.enabled", havingValue = "true")
@RequestMapping(path = StoreDriverSecurity.BASE, consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
public class StoreDriverController {
    private static final Logger log = LoggerFactory.getLogger(StoreDriverController.class);
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9!#$%&'*+/=?^_{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_{|}~-]+)*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9\\- ]{7,20}$");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._+\\-]{2,99}");
    private static final Set<String> CREATE_FIELDS = Set.of("username", "company", "email", "firstName", "lastName", "phone", "password", "gender");
    private static final Set<String> AUTH_FIELDS = Set.of("username", "company", "email", "password");
    private static final Set<String> VALIDATE_FIELDS = Set.of("company", "employee", "subject");

    private final StoreDriverService service;

    private final StoreCredentials credentials;

    public StoreDriverController(StoreDriverService service, StoreCredentials credentials) {
        this.service = service;
        this.credentials = credentials;
    }

    @PostMapping("/create")
    ResponseEntity<?> create(@RequestBody JsonNode body) {
        if (!allowedFields(body, CREATE_FIELDS)) return invalid();
        String email = canonicalEmail(body);
        String username = username(body);
        if ((body.has("username") && username == null) || (body.has("email") && email == null)
                || (username == null && (email == null || body.has("company")))
                || (username != null && !service.permitsCompany(body.path("company").textValue()))) return invalid();
        String firstName = stripped(body, "firstName", 100);
        String lastName = stripped(body, "lastName", 100);
        String phone = stripped(body, "phone", 21);
        String password = password(body, true);
        // Gender was accepted by the legacy HR create DTO but was not persisted.
        // It is optional here; no welcome email/greeting is generated.
        if (firstName == null || lastName == null || phone == null || password == null
                || !PHONE.matcher(phone).matches() || phone.chars().filter(Character::isDigit).count() < 7
                || (body.has("gender") && !Set.of("MALE", "FEMALE", "OTHER").contains(body.path("gender").asText("")))) {
            return invalid();
        }
        return StoreDriverAuditScope.call(() -> {
            try {
                var identity = username == null ? service.create(email, firstName, lastName, phone, password)
                        : service.createAccount(username, email, firstName, lastName, phone, password);
                log.info("STORE_DRIVER action=create outcome=SUCCESS");
                return ResponseEntity.ok(identity);
            } catch (StoreDriverService.Conflict | DataIntegrityViolationException ex) {
                log.info("STORE_DRIVER action=create outcome=CONFLICT");
                return error(HttpStatus.CONFLICT, "DRIVER_ACCOUNT_CONFLICT");
            } catch (RuntimeException ex) {
                log.warn("STORE_DRIVER action=create outcome=UNAVAILABLE");
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/authenticate")
    ResponseEntity<?> authenticate(@RequestBody JsonNode body) {
        if (!allowedFields(body, AUTH_FIELDS)) return invalid();
        String email = canonicalEmail(body);
        String username = username(body);
        String password = password(body, false);
        if ((email == null) == (username == null) || password == null
                || (username == null && body.size() != 2)
                || (username != null && (body.size() != 3 || !service.permitsCompany(body.path("company").textValue())))) {
            return invalid();
        }
        return StoreDriverAuditScope.call(() -> {
            try {
                if (credentials.enabled()) {
                    var authenticated = service.authenticateSession(username, email, password);
                    return authenticated == null ? identityResponse(null)
                            : credentials.authenticated(authenticated.identity(), authenticated.owner());
                }
                var identity = username == null ? service.authenticate(email, password)
                        : service.authenticateUsername(username, password);
                log.info("STORE_DRIVER action=authenticate outcome={}", identity == null ? "DENIED" : "SUCCESS");
                return identityResponse(identity);
            } catch (RuntimeException ex) {
                log.warn("STORE_DRIVER action=authenticate outcome=UNAVAILABLE");
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/credentials")
    ResponseEntity<?> credentials(@RequestBody StoreCredentials.Request request) {
        if (!credentials.enabled()) return ResponseEntity.notFound().build();
        return StoreDriverAuditScope.call(() -> {
            try {
                return ResponseEntity.ok(service.credentials(credentials, request));
            } catch (RuntimeException ex) {
                log.warn("STORE_DRIVER action=credentials outcome=UNAVAILABLE");
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/search")
    ResponseEntity<?> search(@RequestBody JsonNode body) {
        if(!allowedFields(body,Set.of("term","after"))) return invalid();
        String term=text(body,"term");
        if(term==null || term.length()>64 || !StandardCharsets.UTF_8.newEncoder().canEncode(term)
                || term.codePoints().anyMatch(Character::isISOControl) || !body.path("after").isIntegralNumber() ||
                !body.path("after").canConvertToLong() || body.get("after").asLong()<0) return invalid();
        return StoreDriverAuditScope.call(()->ResponseEntity.ok(service.search(term.strip(),body.get("after").asLong())));
    }

    @PostMapping("/list")
    ResponseEntity<?> list(@RequestBody JsonNode body) {
        if (!allowedFields(body, Set.of("company", "term", "after")) || !service.permitsCompany(body.path("company").textValue())
                || !body.path("term").isTextual()
                || !body.path("after").isIntegralNumber() || !body.path("after").canConvertToLong()
                || body.path("after").asLong() < 0) return invalid();
        String term = body.path("term").asText();
        if (term.length() > 64 || term.codePoints().anyMatch(Character::isISOControl)) return invalid();
        return StoreDriverAuditScope.call(() -> {
            try {
                return ResponseEntity.ok(service.list(term.strip(), body.path("after").asLong()));
            } catch (RuntimeException ex) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/resolve")
    ResponseEntity<?> resolve(@RequestBody JsonNode body) {
        if (!allowedFields(body, Set.of("profileId", "email")) || body.size() != 1) return invalid();
        Long number = positiveId(text(body, "profileId"));
        String email = body.has("email") ? canonicalEmail(body) : null;
        if (number == null && email == null) return invalid();
        return StoreDriverAuditScope.call(() -> {
            try {
                var identity = number != null ? service.resolveAssignment(number) : service.resolveAssignmentByEmail(email);
                return identity == null ? error(HttpStatus.NOT_FOUND, "DRIVER_NOT_AVAILABLE") : ResponseEntity.ok(identity);
            } catch (RuntimeException unavailable) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/validate")
    ResponseEntity<?> validate(@RequestBody JsonNode body) {
        if (!allowedFields(body, VALIDATE_FIELDS)) return invalid();
        String company = text(body, "company");
        Long employee = positiveId(text(body, "employee"));
        Long subject = positiveId(text(body, "subject"));
        if (company == null || !CODE.matcher(company).matches() || employee == null || subject == null) return invalid();
        return StoreDriverAuditScope.call(() -> {
            try {
                var identity = service.validate(company, employee, subject);
                if (identity == null) log.info("STORE_DRIVER action=validate outcome=DENIED");
                else log.debug("STORE_DRIVER action=validate outcome=SUCCESS");
                return identityResponse(identity);
            } catch (RuntimeException ex) {
                log.warn("STORE_DRIVER action=validate outcome=UNAVAILABLE");
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @PostMapping("/profile")
    ResponseEntity<?> profile(@RequestBody JsonNode body) {
        if (!allowedFields(body, VALIDATE_FIELDS)) return invalid();
        String company = text(body, "company");
        Long employee = positiveId(text(body, "employee"));
        Long subject = positiveId(text(body, "subject"));
        if (company == null || !CODE.matcher(company).matches() || employee == null || subject == null) return invalid();
        return StoreDriverAuditScope.call(() -> {
            try {
                var details = service.profile(company, employee, subject);
                return details == null ? error(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS") : ResponseEntity.ok(details);
            } catch (RuntimeException ex) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE");
            }
        });
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return invalid();
    }

    private static boolean allowedFields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject() || body.size() > allowed.size()) return false;
        var fields = body.fieldNames();
        while (fields.hasNext()) if (!allowed.contains(fields.next())) return false;
        return true;
    }

    private static String text(JsonNode body, String key) {
        JsonNode node = body.get(key);
        return node != null && node.isTextual() ? node.textValue() : null;
    }

    private static String stripped(JsonNode body, String key, int maxLength) {
        String value = text(body, key);
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.codePoints().anyMatch(Character::isISOControl)) return null;
        value = value.strip();
        return value.isBlank() || value.length() > maxLength ? null : value;
    }

    private static String username(JsonNode body) {
        String value = stripped(body, "username", 100);
        return value != null && USERNAME.matcher(value).matches() ? value : null;
    }

    private static String canonicalEmail(JsonNode body) {
        String email = stripped(body, "email", 254);
        if (email == null || !EMAIL.matcher(email).matches() || email.indexOf('@') > 64) return null;
        return email.toLowerCase(Locale.ROOT);
    }

    private static String password(JsonNode body, boolean create) {
        String value = text(body, "password");
        if (value == null || value.isBlank() || value.length() > 72
                || value.codePoints().anyMatch(Character::isISOControl)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.getBytes(StandardCharsets.UTF_8).length > 72
                || (create && value.codePointCount(0, value.length()) < 12)) return null;
        return value;
    }

    private static Long positiveId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return null;
        try { return Long.parseLong(value); }
        catch (NumberFormatException ex) { return null; }
    }

    private static ResponseEntity<?> identityResponse(StoreDriverService.Identity identity) {
        return identity == null ? error(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS") : ResponseEntity.ok(identity);
    }

    private static ResponseEntity<?> invalid() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    private static ResponseEntity<?> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).body(new ErrorBody(code));
    }

    private record ErrorBody(String code) {}
}
