package com.veronicadavichi.mcprestbridge.config;

import com.veronicadavichi.mcprestbridge.common.Sensitive;
import com.veronicadavichi.mcprestbridge.common.SensitiveSerializer;
import java.util.List;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;
import tools.jackson.databind.ser.std.ToStringSerializer;

/**
 * Project-wide serializer rules:
 * <ul>
 *   <li>fields annotated with {@link Sensitive} always serialize as {@code "***"};</li>
 *   <li>scalar Long properties named {@code id} or {@code *Id} serialize as strings,
 *       while totals, versions and other numeric values stay numeric.</li>
 * </ul>
 */
public class McpSerializerModifier extends ValueSerializerModifier {

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public List<BeanPropertyWriter> changeProperties(
            SerializationConfig config,
            BeanDescription.Supplier beanDesc,
            List<BeanPropertyWriter> beanProperties) {
        for (BeanPropertyWriter writer : beanProperties) {
            if (writer.getAnnotation(Sensitive.class) != null) {
                writer.assignSerializer(new SensitiveSerializer());
                continue;
            }
            String name = writer.getName();
            Class<?> rawClass = writer.getType().getRawClass();
            if (("id".equals(name) || name.endsWith("Id"))
                    && (rawClass == Long.class || rawClass == long.class)) {
                writer.assignSerializer((ValueSerializer) ToStringSerializer.instance);
            }
        }
        return beanProperties;
    }
}
