package com.veronicadavichi.mcprestbridge.common;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

public class SensitiveSerializer extends StdSerializer<Object> {

    public SensitiveSerializer() {
        super(Object.class);
    }

    @Override
    public void serialize(Object value, JsonGenerator generator, SerializationContext context)
            throws JacksonException {
        if (value == null) {
            generator.writeNull();
        } else {
            generator.writeString(SensitiveValues.MASK);
        }
    }
}
