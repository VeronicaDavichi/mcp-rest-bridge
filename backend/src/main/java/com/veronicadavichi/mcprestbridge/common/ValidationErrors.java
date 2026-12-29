package com.veronicadavichi.mcprestbridge.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class ValidationErrors {

    private ValidationErrors() {
    }

    public static List<ValidationError> sorted(Collection<ValidationError> errors) {
        List<ValidationError> copy = new ArrayList<>(errors);
        copy.sort(Comparator.comparing(ValidationError::field, Comparator.nullsLast(String::compareTo))
                .thenComparing(ValidationError::message, Comparator.nullsLast(String::compareTo)));
        return List.copyOf(copy);
    }

    public static Map<String, Object> data(Collection<ValidationError> errors) {
        return Map.of("errors", sorted(errors));
    }
}
