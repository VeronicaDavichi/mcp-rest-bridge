package com.veronicadavichi.mcprestbridge.common;

import java.text.Normalizer;
import java.util.Locale;

/** Name normalization shared by uniqueness checks and keyword matching. */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /** trim -> Unicode NFKC -> lowercase (Locale.ROOT). */
    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return Normalizer.normalize(trimmed, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** Escapes LIKE wildcards with a backslash. */
    public static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
