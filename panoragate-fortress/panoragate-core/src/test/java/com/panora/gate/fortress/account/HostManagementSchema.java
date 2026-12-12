package com.panora.gate.fortress.account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

final class HostManagementSchema {
    private HostManagementSchema() { }

    static void apply(Connection connection) throws IOException {
        for (String file : List.of("V017__fortress_host_management.sql", "V018__fortress_shared_ip_grants.sql", "V020__fortress_manual_login_grants.sql")) {
            String sql = Files.readString(Path.of("..", "..", "sql", file));
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
