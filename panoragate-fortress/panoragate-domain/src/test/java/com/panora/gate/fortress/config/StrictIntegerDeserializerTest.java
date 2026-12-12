package com.panora.gate.fortress.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.annotation.JsonDeserialize;
import static org.junit.jupiter.api.Assertions.*;

class StrictIntegerDeserializerTest {
    record Port(@JsonDeserialize(using=StrictIntegerDeserializer.class) Integer value) {}
    private final JsonMapper json = JsonMapper.builder().build();
    @Test void acceptsIntegerTokensAfterJackson3Migration() {
        assertEquals(8080, json.readValue("{\"value\":8080}", Port.class).value());
    }
    @Test void rejectsImplicitStringAndFractionCoercion() {
        assertThrows(RuntimeException.class, () -> json.readValue("{\"value\":\"8080\"}", Port.class));
        assertThrows(RuntimeException.class, () -> json.readValue("{\"value\":8080.5}", Port.class));
    }
    @Test void rejectsIntegerOverflow() {
        assertThrows(RuntimeException.class, () -> json.readValue("{\"value\":2147483648}", Port.class));
    }
}
