package com.panora.gate.fortress.config;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.deser.std.StdDeserializer;



/** 只接受JSON整数，禁止字符串或小数被Jackson隐式转换。 */
public class StrictIntegerDeserializer extends StdDeserializer<Integer> {
    public StrictIntegerDeserializer() {
        super(Integer.class);
    }

    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            throw DatabindException.from(parser, "代理端口必须是整数");
        }
        long value = parser.getLongValue();
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw DatabindException.from(parser, "代理端口超出整数范围");
        }
        return (int) value;
    }
}
