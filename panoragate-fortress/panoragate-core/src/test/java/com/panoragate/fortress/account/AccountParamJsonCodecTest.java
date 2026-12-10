package com.panoragate.fortress.account;

import com.panoragate.fortress.service.FortressException;
import com.panoragate.fortress.service.TestProtocols;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountParamJsonCodecTest {
    @Test void legacyRedisCredentialsKeepConnectionParamsWithoutAllowingNewPasswordManagementSettings() {
        var schema = new AccountParamSchemaRegistry(TestProtocols.registry()).schemaFor("redis");
        var codec = new AccountParamJsonCodec();
        String legacy = "{\"database\":2,\"tlsMode\":\"verify-full\",\"passwordChangeMode\":\"acl-save\"}";
        var params = codec.decodeStored(legacy, schema);
        assertEquals(2, params.getInt("database", 0));
        assertEquals("verify-full", params.getString("tlsMode", ""));
        assertFalse(params.asMap().containsKey("passwordChangeMode"));
        assertThrows(FortressException.class, () -> codec.decode(legacy, schema));
        assertThrows(FortressException.class, () -> codec.decodeStored("{\"unknown\":true}", schema));
    }
}
