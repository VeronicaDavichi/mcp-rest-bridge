package com.veronicadavichi.mcprestbridge.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import tools.jackson.databind.annotation.JsonSerialize;

/**
 * Marks a value that must never be returned in clear text. Serialization emits
 * {@code "***"} for non-null values and preserves null.
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@JsonSerialize(using = SensitiveSerializer.class)
public @interface Sensitive {
}
