package com.panora.gate.fortress.account;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

public final class SecretSerializationDenied extends StdSerializer<Object> {
    public SecretSerializationDenied() { super(Object.class); }
    @Override public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
        throw new IllegalStateException("Credential execution objects must not be serialized");
    }
}
