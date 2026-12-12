package com.panora.gate.fortress.rules;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FortressRulesMigrationTest {
    @Test
    void v013DdlBuildsAgainstH2MysqlModeFixture() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:panoragate_v013;MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("CREATE TABLE sys_user(user_id BIGINT PRIMARY KEY,user_name VARCHAR(64),nick_name VARCHAR(64),status CHAR(1),del_flag CHAR(1))");
        jdbc.execute("INSERT INTO sys_user VALUES(1,'admin','管理员','0','0'),(2,'operator','运维员','0','0')");
        try (Connection connection = dataSource.getConnection()) {
            Path sqlDir = Path.of("..", "..", "sql");
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(sqlDir.resolve("V002__fortress_resources.sql")));
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(sqlDir.resolve("V004__ssh_sessions.sql")));
            String v008 = Files.readString(sqlDir.resolve("V008__database_web.sql"), StandardCharsets.UTF_8)
                    .split("INSERT INTO sys_menu", 2)[0];
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(v008.getBytes(StandardCharsets.UTF_8)));
            String v010 = Files.readString(sqlDir.resolve("V010__desktop_sessions.sql"), StandardCharsets.UTF_8)
                    .split("INSERT INTO sys_menu", 2)[0]
                    .replace("ALTER TABLE bus_fortress_endpoint DROP CHECK ck_fortress_protocol", "ALTER TABLE bus_fortress_endpoint DROP CONSTRAINT ck_fortress_protocol");
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(v010.getBytes(StandardCharsets.UTF_8)));
            String v009 = Files.readString(sqlDir.resolve("V009__ssh_approval_target_version.sql"), StandardCharsets.UTF_8);
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(v009.getBytes(StandardCharsets.UTF_8)));
            String v013 = Files.readString(sqlDir.resolve("V013__fortress_rules_and_command_approvals.sql"), StandardCharsets.UTF_8)
                    .split("INSERT INTO sys_menu", 2)[0]
                    .replace("utf8mb4_0900_ai_ci", "utf8mb4_general_ci");
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(v013.getBytes(StandardCharsets.UTF_8)));
            String v028 = Files.readString(sqlDir.resolve("V028__fortress_approval_windows.sql"), StandardCharsets.UTF_8)
                    .split("INSERT INTO sys_role_menu",2)[0];
            ScriptUtils.executeSqlScript(connection, new ByteArrayResource(v028.getBytes(StandardCharsets.UTF_8)));
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_name='PG_COMMAND_APPROVAL'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_name='PG_SSH_APPROVAL' AND column_name='REVIEWER_IDS'", Integer.class));
    }
}
