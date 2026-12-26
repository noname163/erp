package com.dat.erp.storecredentials;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import jakarta.persistence.EntityManager;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.dat.erp.storedriver.StoreDriverPassword;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.LoggerFactory;

@Service
public class StoreCredentials {
    public static final String STAMP_HEADER = "X-Store-Credential-Stamp";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+");
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    public enum Role {
        CUSTOMER("c", "store_customer_identity", "binding_id", "password_hash"),
        DRIVER("d", "account", "id", "store_driver_password_hash"),
        MANAGER("m", "account", "id", "store_manager_password_hash");

        final String prefix;
        final String table;
        final String idColumn;
        final String passwordColumn;

        Role(String prefix, String table, String idColumn, String passwordColumn) {
            this.prefix = prefix;
            this.table = table;
            this.idColumn = idColumn;
            this.passwordColumn = passwordColumn;
        }
    }

    public record Owner(Role role, String scope, String subject, String profile, String currentHash,
                        boolean storeOnlyDriver) {
        String key() { return role.prefix + ":" + scope + ":" + subject + ":" + profile; }
        public static String[] references(Role role, String scope, String key) {
            String prefix = role.prefix + ":" + scope + ":";
            return key != null && key.startsWith(prefix) ? key.substring(prefix.length()).split(":", -1) : new String[0];
        }
        Object id() { return role == Role.CUSTOMER ? UUID.fromString(subject) : Long.valueOf(subject); }
        @Override public String toString() { return "StoreCredentialOwner[redacted]"; }
    }

    public record Request(String action, String company, String installation, String subject, String profile,
                          String username, String stamp, String currentPassword, String newPassword,
                          String email, String token) {
        @Override public String toString() { return "StoreCredentialRequest[redacted]"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(String code, String verifiedEmail) {
        @Override public String toString() { return "StoreCredentialResult[redacted]"; }
    }

    private record Token(String key, String email, String stamp) {
        @Override public String toString() { return "StoreCredentialToken[redacted]"; }
    }
    private record Mail(String address, String purpose, String token, String previous) {
        @Override public String toString() { return "StoreCredentialMail[redacted]"; }
    }
    private record Outcome(Result result, Mail mail) {}

    private final JdbcTemplate db;
    private final EntityManager entities;
    private final TransactionTemplate tx;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);
    private final SecureRandom random = new SecureRandom();
    private final JavaMailSender mail;
    private final String origin;
    private final String from;
    private final byte[] stampKey;

    public StoreCredentials(JdbcTemplate db, EntityManager entities, TransactionTemplate tx, ObjectProvider<JavaMailSender> mailProvider,
            @Value("${app.store-credentials.enabled:false}") boolean enabled,
            @Value("${app.store-credentials.origin:}") String origin,
            @Value("${app.store-credentials.from:}") String from,
            @Value("${ERP_HR_STORE_CREDENTIAL_STAMP_KEY:}") String stampKey) {
        this.db = db;
        this.entities = entities;
        this.tx = tx;
        this.origin = origin;
        this.from = normalizeEmail(from);
        this.stampKey = stampKey.getBytes(UTF_8);
        if (enabled) {
            URI uri = URI.create(origin);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || !uri.getPath().isEmpty() || uri.getQuery() != null || uri.getFragment() != null
                    || this.from == null || !stampKey.matches("[A-Za-z0-9_-]{43,128}")) {
                throw new IllegalArgumentException("Invalid Store credential configuration");
            }
            mail = mailProvider.getObject();
        } else {
            mail = null;
        }
    }

    public boolean enabled() { return mail != null; }

    public <T> org.springframework.http.ResponseEntity<T> authenticated(T value, Owner owner) {
        var reply = org.springframework.http.ResponseEntity.ok();
        if (enabled()) reply.header(STAMP_HEADER, stamp(owner));
        return reply.body(value);
    }

    public String stamp(Owner owner) {
        if (!enabled()) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stampKey, "HmacSHA256"));
            return BASE64.encodeToString(mac.doFinal((owner.key() + "\0" + owner.currentHash()).getBytes(UTF_8)));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("Store credential stamp unavailable", ex);
        }
    }

    /**
     * Resolve authority inside the HR transaction. For reset, the resolver receives only
     * the owner key recovered from the already scoped, existing token.
     */
    public Result execute(Role role, String scope, Request request, Function<String, Owner> resolve) {
        if (!enabled()) return new Result("DISABLED", null);
        if (request == null || request.action() == null) return result("INVALID_REQUEST").result();
        Outcome outcome = tx.execute(status -> process(role, scope, request, resolve));
        if (outcome.mail() != null) send(outcome.mail());
        return outcome.result();
    }

    private Outcome process(Role role, String scope, Request request, Function<String, Owner> resolve) {
        String action = request.action();
        boolean lookup = "resolve".equals(action);
        boolean reset = "reset".equals(action);
        boolean forget = "forgot".equals(action);
        boolean verify = "verify".equals(action);
        if ((reset || verify) && !validToken(role, request.token())) return result("INVALID_LINK");
        byte[] digest = (reset || verify) ? digest(request.token()) : null;
        Token initial = reset ? findToken(digest, "RESET").orElse(null) : null;
        if (reset && (initial == null || !initial.key().startsWith(role.prefix + ":" + scope + ":"))) {
            return result("INVALID_LINK");
        }
        String ownerKey = initial == null ? null : initial.key();
        Owner candidate = resolve.apply(ownerKey);
        if (!sameScope(candidate, role, scope, ownerKey)) return denied(reset, forget);
        if (lookup) return result("ELIGIBLE");
        if ("status".equals(action)) {
            if (!matchesStamp(candidate, request.stamp())) return result("UNAUTHENTICATED");
            return new Outcome(new Result("OK", verifiedEmail(candidate)), null);
        }

        // Mutations serialize on the actual HR credential row, also used by HR provisioning.
        // Resolve authority again after waiting for the row lock.
        String lock = "SELECT " + role.idColumn + " FROM public." + role.table + " WHERE " + role.idColumn + "=? FOR UPDATE";
        if (db.queryForList(lock, Object.class, candidate.id()).isEmpty()) return denied(reset, forget);
        entities.clear();
        Owner owner = resolve.apply(ownerKey);
        if (!sameScope(owner, role, scope, candidate.key())) return denied(reset, forget);
        if (!reset && !forget && !matchesStamp(owner, request.stamp())) return result("UNAUTHENTICATED");
        String email = verifiedEmail(owner);

        if (reset || verify) {
            if (reset && !validNewPassword(request.newPassword())) return result("INVALID_PASSWORD");
            Token pending = findToken(digest, reset ? "RESET" : "VERIFY").orElse(null);
            if (pending == null || !owner.key().equals(pending.key()) || !matchesStamp(owner, pending.stamp())
                    || (reset && (email == null || !email.equals(pending.email())))) return result("INVALID_LINK");
            if (db.update("DELETE FROM store_credential_token WHERE digest=? AND expires_at > clock_timestamp()", digest) != 1) {
                return result("INVALID_LINK");
            }
            if (reset) changePassword(owner, request.newPassword());
            else {
                db.update("UPDATE store_credential_state SET verified_email=? WHERE owner_key=?", pending.email(), owner.key());
                revoke(owner);
            }
            return result("OK");
        }

        if (forget) {
            if (email == null || !admit(owner, true)) return result("ACCEPTED");
            return issue(owner, "RESET", email, null);
        }
        if (!"password".equals(action) && !"email".equals(action)) return result("INVALID_REQUEST");
        String newEmail = "email".equals(action) ? normalizeEmail(request.email()) : null;
        if ("email".equals(action) && newEmail == null) return result("INVALID_EMAIL");
        if ("password".equals(action) && !validNewPassword(request.newPassword())) return result("INVALID_PASSWORD");
        if (!validPassword(request.currentPassword())) return result("INVALID_CURRENT_PASSWORD");
        if (!admit(owner, false)) return result("TRY_LATER");
        if (!matchesPassword(owner, request.currentPassword())) return result("INVALID_CURRENT_PASSWORD");
        if ("email".equals(action)) return issue(owner, "VERIFY", newEmail, email);
        if (request.currentPassword().equals(request.newPassword())) return result("INVALID_PASSWORD");
        changePassword(owner, request.newPassword());
        return result("OK");
    }

    private boolean matchesPassword(Owner owner, String password) {
        String hash = owner.storeOnlyDriver() ? StoreDriverPassword.unwrap(owner.currentHash()) : owner.currentHash();
        return hash != null && bcrypt.matches(password, hash);
    }

    private static boolean sameScope(Owner owner, Role role, String scope, String key) {
        return owner != null && owner.role() == role && scope.equals(owner.scope())
                && (key == null || key.equals(owner.key()));
    }

    private boolean matchesStamp(Owner owner, String supplied) {
        return supplied != null && TOKEN.matcher(supplied).matches()
                && MessageDigest.isEqual(stamp(owner).getBytes(UTF_8), supplied.getBytes(UTF_8));
    }

    private String verifiedEmail(Owner owner) {
        return db.query("SELECT verified_email FROM store_credential_state WHERE owner_key=?",
                (row, index) -> row.getString(1), owner.key()).stream().filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
    }

    private boolean admit(Owner owner, boolean forgot) {
        String quota = forgot ? "FORGOT" : "REAUTH";
        db.update("INSERT INTO store_credential_state (owner_key) VALUES (?) ON CONFLICT DO NOTHING", owner.key());
        return !db.queryForList("""
                INSERT INTO store_credential_limit AS state (owner_key, purpose, attempts) VALUES (?, ?, 1)
                ON CONFLICT (owner_key, purpose) DO UPDATE SET
                    window_start=CASE WHEN state.window_start <= statement_timestamp() - interval '15 minutes'
                                      THEN statement_timestamp() ELSE state.window_start END,
                    attempts=CASE WHEN state.window_start <= statement_timestamp() - interval '15 minutes'
                                  THEN 1 ELSE state.attempts + 1 END
                WHERE state.attempts < 5 OR state.window_start <= statement_timestamp() - interval '15 minutes'
                RETURNING attempts
                """, Integer.class, owner.key(), quota).isEmpty();
    }

    private Outcome issue(Owner owner, String purpose, String email, String previous) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = owner.role().prefix + "." + (owner.role() == Role.CUSTOMER ? owner.subject() + "." : "")
                + BASE64.encodeToString(bytes);
        db.update("""
                INSERT INTO store_credential_token (digest, owner_key, purpose, email, credential_stamp, expires_at)
                VALUES (?, ?, ?, ?, ?, statement_timestamp() + interval '20 minutes')
                ON CONFLICT (owner_key, purpose) DO UPDATE SET digest=excluded.digest, email=excluded.email,
                    credential_stamp=excluded.credential_stamp, expires_at=excluded.expires_at
                """, digest(token), owner.key(), purpose, email, stamp(owner));
        return new Outcome(new Result("ACCEPTED", null), new Mail(email, purpose, token, previous));
    }

    private Optional<Token> findToken(byte[] digest, String purpose) {
        return db.query("""
                SELECT owner_key, email, credential_stamp FROM store_credential_token
                WHERE digest=? AND purpose=? AND expires_at > clock_timestamp()
                """, (row, index) -> new Token(row.getString(1), row.getString(2), row.getString(3)),
                digest, purpose).stream().findFirst();
    }

    private void changePassword(Owner owner, String password) {
        Role role = owner.role();
        String hash = owner.storeOnlyDriver() ? StoreDriverPassword.hash(password) : bcrypt.encode(password);
        db.update("UPDATE public." + role.table + " SET " + role.passwordColumn + "=? WHERE " + role.idColumn + "=?",
                hash, owner.id());
        revoke(owner);
    }

    private void revoke(Owner owner) {
        db.update("DELETE FROM store_credential_token WHERE owner_key=?", owner.key());
    }

    private static Outcome denied(boolean reset, boolean forget) {
        return result(reset ? "INVALID_LINK" : forget ? "ACCEPTED" : "UNAUTHENTICATED");
    }

    private static Outcome result(String code) { return new Outcome(new Result(code, null), null); }

    private static boolean validToken(Role role, String token) {
        if (token == null || !token.startsWith(role.prefix + ".")) return false;
        if (role == Role.CUSTOMER) {
            return token.length() == 82 && token.charAt(38) == '.'
                    && token.substring(2, 38).matches("[0-9a-f-]{36}") && TOKEN.matcher(token.substring(39)).matches();
        }
        return TOKEN.matcher(token.substring(2)).matches();
    }

    private static boolean validPassword(String value) {
        return value != null && !value.isBlank() && value.length() <= 72 && value.indexOf(0) < 0
                && UTF_8.newEncoder().canEncode(value) && value.getBytes(UTF_8).length <= 72;
    }

    private static boolean validNewPassword(String value) {
        return validPassword(value) && value.codePointCount(0, value.length()) >= 16
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static String normalizeEmail(String value) {
        if (value == null || value.length() > 254) return null;
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        return normalized.indexOf('@') <= 64 && EMAIL.matcher(normalized).matches() ? normalized : null;
    }

    private static byte[] digest(String token) {
        try { return MessageDigest.getInstance("SHA-256").digest(token.getBytes(UTF_8)); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("Store credential digest unavailable", ex); }
    }

    private void send(Mail delivery) {
        boolean verify = "VERIFY".equals(delivery.purpose());
        try {
            mail(delivery.address(), verify ? "Xác minh email ERP Store" : "Đặt lại mật khẩu ERP Store",
                    origin + "/login?" + (verify ? "verify" : "reset") + "#" + delivery.token()
                    + "\nLiên kết có hiệu lực trong 20 phút.");
        } catch (MailException ex) {
            LoggerFactory.getLogger(StoreCredentials.class).warn("Store credential email delivery failed");
        }
        if (verify && delivery.previous() != null && !delivery.previous().equals(delivery.address())) {
            try {
                mail(delivery.previous(), "Yêu cầu thay đổi email ERP Store",
                        "Có yêu cầu thay đổi email khôi phục cho tài khoản ERP Store của bạn.");
            } catch (MailException ex) {
                LoggerFactory.getLogger(StoreCredentials.class).warn("Store credential email notification failed");
            }
        }
    }

    private void mail(String recipient, String subject, String text) {
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject(subject);
        message.setText(text);
        mail.send(message);
    }
}
