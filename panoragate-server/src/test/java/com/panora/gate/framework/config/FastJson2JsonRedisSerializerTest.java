package com.panora.gate.framework.config;

import com.panora.gate.common.core.domain.entity.SysDictData;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class FastJson2JsonRedisSerializerTest {
    private final FastJson2JsonRedisSerializer<Object> serializer = new FastJson2JsonRedisSerializer<>(Object.class);

    @Test
    void restoresTypedLoginUserFromRedis() {
        SysUser user = new SysUser(42L);
        user.setUserName("operator");
        LoginUser login = new LoginUser(42L, null, user, Set.of("system:user:list"));
        login.setToken("test-session");

        LoginUser restored = assertInstanceOf(LoginUser.class, serializer.deserialize(serializer.serialize(login)));
        assertEquals("test-session", restored.getToken());
        assertEquals("operator", restored.getUser().getUserName());
        assertEquals(Set.of("system:user:list"), restored.getPermissions());
    }

    @Test
    void restoresTypedDictionaryEntriesFromRedis() {
        SysDictData entry = new SysDictData();
        entry.setDictValue("enabled");
        List<SysDictData> entries = new ArrayList<>(List.of(entry));

        List<?> restored = assertInstanceOf(List.class, serializer.deserialize(serializer.serialize(entries)));
        assertEquals(1, restored.size());
        assertEquals("enabled", assertInstanceOf(SysDictData.class, restored.getFirst()).getDictValue());
    }
}
