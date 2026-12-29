package com.veronicadavichi.mcprestbridge.common;

/**
 * Helpers for the mask/write-back contract. A masked incoming value means
 * "keep the existing stored value"; null is not a mask.
 */
public final class SensitiveValues {

    public static final String MASK = "***";

    private SensitiveValues() {
    }

    public static String mask(String value) {
        return value == null ? null : MASK;
    }

    public static boolean isMasked(String value) {
        return MASK.equals(value);
    }

    public static String writeBack(String incoming, String existing) {
        return isMasked(incoming) ? existing : incoming;
    }
}
