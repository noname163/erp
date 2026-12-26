package com.dat.erp.storedriver;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.dat.erp.entities.Account;

/**
 * Domain separates Store-only credentials from legacy raw BCrypt HR login.
 * An older binary cannot accidentally accept a Store-only password merely
 * because it does not understand the new driver-only marker.
 */
public final class StoreDriverPassword {
    private static final String PREFIX = "{store-driver-v1}";
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(12);
    private StoreDriverPassword() {}

    public static String hash(String password) {
        return PREFIX + ENCODER.encode(password);
    }

    public static boolean isDriverHash(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    public static String unwrap(String stored) {
        if (!isDriverHash(stored)) return null;
        String unwrapped = stored.substring(PREFIX.length());
        return unwrapped.length() == 60 && unwrapped.startsWith("$2a$12$") ? unwrapped : null;
    }

    static String effectiveHash(Account account) {
        return account.getStoreDriverPasswordHash() == null ? account.getPasswordHash() : account.getStoreDriverPasswordHash();
    }

    static String forDriverAuthentication(Account account) {
        if (account == null || account.getPasswordHash() == null) return null;
        String stored = effectiveHash(account);
        if (account.isStoreDriverOnly()) {
            return unwrap(stored);
        }
        return isDriverHash(stored) ? null : stored;
    }
}
