package chat;

import at.favre.lib.crypto.bcrypt.BCrypt;

import java.nio.charset.StandardCharsets;

/**
 * Password hashing with bcrypt (the "auth" part of Student 3's work).
 *
 * Why bcrypt: it is deliberately slow and adds a random salt to every password, so even if
 * someone steals chat.db they cannot read the passwords, and two users with the same password get
 * different hashes. The hash string ("$2a$10$...") contains the salt and the cost, so verifying
 * needs nothing else.
 */
final class PasswordHasher {

    private PasswordHasher() {
    }

    /** Cost 10 means 2^10 rounds: roughly 50-100 ms per hash, fine for a chat login. */
    private static final int COST = 10;

    /** bcrypt only looks at the first 72 bytes of a password. */
    private static final int MAX_PASSWORD_BYTES = 72;

    /** @return the bcrypt hash string to store in the database. */
    static String hash(String password) {
        return BCrypt.withDefaults().hashToString(COST, limit(password).toCharArray());
    }

    /** @return true if the password matches a hash produced by {@link #hash}. */
    static boolean matches(String password, String storedHash) {
        return BCrypt.verifyer().verify(limit(password).toCharArray(), storedHash).verified;
    }

    /**
     * Cuts a password to at most 72 bytes (without splitting a character), so very long passwords
     * are accepted instead of making the library throw. The same cut is applied when hashing and
     * when verifying, so they always agree.
     */
    static String limit(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES) return password;
        StringBuilder result = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < password.length(); ) {
            int codePoint = password.codePointAt(i);
            int length = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + length > MAX_PASSWORD_BYTES) break;
            result.appendCodePoint(codePoint);
            bytes += length;
            i += Character.charCount(codePoint);
        }
        return result.toString();
    }
}
