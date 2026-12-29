package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.common.ValidationError;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/** Password hashing (BCrypt cost 12), policy and CSPRNG temporary passwords. */
@Service
public class PasswordService {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 64;
    private static final int BCRYPT_COST = 12;
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
    private static final String DIGITS = "23456789";
    private static final String ALNUM = LETTERS + DIGITS;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(BCRYPT_COST);
    private final SecureRandom random = new SecureRandom();

    public String hash(String raw) {
        return encoder.encode(raw);
    }

    public boolean matches(String raw, String hash) {
        if (raw == null || hash == null || hash.isBlank()) {
            return false;
        }
        try {
            return encoder.matches(raw, hash);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Checks 8..64 characters, at least one letter and one digit, and no
     * whitespace. Returns user-facing field errors.
     */
    public List<ValidationError> validatePolicy(String password, String field) {
        List<ValidationError> errors = new ArrayList<>();
        if (password == null) {
            errors.add(new ValidationError(field, "密码不能为空"));
            return errors;
        }
        int length = password.codePointCount(0, password.length());
        boolean hasLetter = false;
        boolean hasDigit = false;
        boolean hasWhitespace = false;
        for (int i = 0; i < password.length(); ) {
            int cp = password.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                hasLetter = true;
            } else if (Character.isDigit(cp)) {
                hasDigit = true;
            }
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                hasWhitespace = true;
            }
        }
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            errors.add(new ValidationError(field, "密码长度必须为 8..64"));
        } else if (!hasLetter || !hasDigit || hasWhitespace) {
            errors.add(new ValidationError(field, "密码须同时包含字母与数字且不能含空白"));
        }
        return errors;
    }

    public boolean satisfiesPolicy(String password) {
        return validatePolicy(password, "_global").isEmpty();
    }

    /** 12-character temporary password guaranteed to contain letters and digits. */
    public String temporaryPassword() {
        char[] chars = new char[12];
        chars[0] = LETTERS.charAt(random.nextInt(LETTERS.length()));
        chars[1] = DIGITS.charAt(random.nextInt(DIGITS.length()));
        for (int i = 2; i < chars.length; i++) {
            chars[i] = ALNUM.charAt(random.nextInt(ALNUM.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char swap = chars[i];
            chars[i] = chars[j];
            chars[j] = swap;
        }
        return new String(chars);
    }
}
