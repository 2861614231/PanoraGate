package com.panora.gate.bootstrap;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import static org.junit.jupiter.api.Assertions.*;

/** Execute historical SQL against a fresh database and verify the menu-only upgrade. */
class FortressMenuMigrationTest {
    Connection database;
    @BeforeEach void initialize() throws Exception {
        database=DriverManager.getConnection("jdbc:h2:mem:menu_"+UUID.randomUUID()+";MODE=MySQL","sa","");
        try(var paths=Files.list(Path.of("..","sql"))) {
            for(Path path:paths.filter(p -> p.getFileName().toString().matches("V00[1-9]__.*|V010__.*")).sorted().toList())
                execute(path);
        }
    }
    @AfterEach void close() throws Exception { database.close(); }
    void execute(Path path) throws Exception {
        String script=Files.readString(path,StandardCharsets.UTF_8).replace("sysdate()","CURRENT_TIMESTAMP")
            .replace("DROP CHECK","DROP CONSTRAINT")
            .replaceAll("(?i)(unique key uk_user_notice \\(user_id, notice_id\\))\\s+comment\\s+'[^']*'","$1");
        ScriptUtils.executeSqlScript(database,new EncodedResource(new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8)),"UTF-8"));
    }
    List<List<Object>> rows(String sql) throws Exception {
        var rows=new ArrayList<List<Object>>();
        try(var statement=database.createStatement();var result=statement.executeQuery(sql)) {
            while(result.next()) {
                var row=new ArrayList<Object>();
                for(int i=1;i<=result.getMetaData().getColumnCount();i++)row.add(result.getObject(i));
                rows.add(row);
            }
        }
        return rows;
    }
    void migrate() throws Exception {
        database.setAutoCommit(false);
        try { execute(Path.of("..","sql","V011__fortress_menu_groups.sql"));database.commit(); }
        catch(Exception failure) {database.rollback();throw failure;}
        finally {database.setAutoCommit(true);}
    }
    @Test void terminalMenuInheritsOnlyMyAssetsRoleAssignments() throws Exception {
        try(var statement=database.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (9041,3001),(9042,3005),(9043,3000)");
        }
        migrate();
        execute(Path.of("..","sql","V012__fortress_top_level_menus.sql"));
        execute(Path.of("..","sql","V026__workbench_terminal_menu.sql"));
        assertEquals(List.of(List.of(3040L,"运维终端","terminal","FortressWorkbenchTerminal","fortress:target:list")),
            rows("SELECT parent_id,menu_name,path,route_name,perms FROM sys_menu WHERE menu_id=3052"));
        assertEquals(rows("SELECT role_id FROM sys_role_menu WHERE menu_id=3001 ORDER BY role_id"),
            rows("SELECT role_id FROM sys_role_menu WHERE menu_id=3052 ORDER BY role_id"));
        assertEquals(List.of(List.of(9041L,3052L)),
            rows("SELECT role_id,menu_id FROM sys_role_menu WHERE menu_id=3052 AND role_id BETWEEN 9041 AND 9043"));
    }
    @Test void preservesPagesButtonsPermissionsAndExistingRoleAssignments() throws Exception {
        String identity="SELECT menu_id,component,route_name,perms,visible,status,is_frame,is_cache FROM sys_menu ORDER BY menu_id";
        var original=rows(identity);
        var buttons=rows("SELECT * FROM sys_menu WHERE menu_type='F' ORDER BY menu_id");
        var grants=rows("SELECT * FROM sys_role_menu ORDER BY role_id,menu_id");
        migrate();
        assertEquals(original,rows(identity.replace("ORDER BY", "WHERE menu_id NOT BETWEEN 3040 AND 3044 ORDER BY")));
        assertEquals(buttons,rows("SELECT * FROM sys_menu WHERE menu_type='F' ORDER BY menu_id"));
        assertEquals(grants,rows("SELECT * FROM sys_role_menu WHERE menu_id NOT BETWEEN 3040 AND 3044 ORDER BY role_id,menu_id"));
        assertEquals(List.of(List.of("workbench", 3001L), List.of("resources", 3002L), List.of("resources", 3004L),
                List.of("credentials", 3003L), List.of("approvals", 3006L), List.of("approvals", 3008L),
                List.of("approvals", 3031L), List.of("audit", 3005L), List.of("audit", 3007L), List.of("audit", 3030L)),
            rows("SELECT g.path,p.menu_id FROM sys_menu g JOIN sys_menu p ON p.parent_id=g.menu_id "
                + "WHERE g.parent_id=3000 ORDER BY g.order_num,p.order_num,p.menu_id"));
    }
    @Test void restrictedRolesReceiveOnlyDirectoriesForPreviouslyOwnedPages() throws Exception {
        try(var statement=database.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (9011,3001),(9012,3006),(9012,3008),(9012,3031),(9013,3000),(9014,3011),(9015,3003),(9015,3005),(9015,3030)");
        }
        migrate();
        assertEquals(List.of(List.of(9011L,3040L),List.of(9012L,3043L),List.of(9015L,3042L),List.of(9015L,3044L)),
            rows("SELECT role_id,menu_id FROM sys_role_menu WHERE role_id BETWEEN 9011 AND 9015 AND menu_id BETWEEN 3040 AND 3044 ORDER BY role_id,menu_id"));
        assertEquals(List.of(List.of(9011L,3001L),List.of(9012L,3006L),List.of(9012L,3008L),List.of(9012L,3031L),List.of(9013L,3000L),List.of(9014L,3011L),List.of(9015L,3003L),List.of(9015L,3005L),List.of(9015L,3030L)),
            rows("SELECT role_id,menu_id FROM sys_role_menu WHERE role_id BETWEEN 9011 AND 9015 AND menu_id NOT BETWEEN 3040 AND 3044 ORDER BY role_id,menu_id"));
    }
    @Test void unifiedMenusPreserveProtocolGrantsAndOnlyMapPreviouslyAuthorizedRoles() throws Exception {
        migrate();
        execute(Path.of("..","sql","V012__fortress_top_level_menus.sql"));
        execute(Path.of("..","sql","V013__fortress_rules_and_command_approvals.sql"));
        try(var statement=database.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (9031,3006),(9032,3008),(9033,3031),(9034,3005),(9035,3007),(9036,3030),(9037,3046),(9038,3043)");
        }
        var grants=rows("SELECT * FROM sys_role_menu ORDER BY role_id,menu_id");
        var identities=rows("SELECT menu_id,component,path,route_name,perms,status FROM sys_menu ORDER BY menu_id");
        execute(Path.of("..","sql","V014__unified_approval_audit_menus.sql"));
        assertEquals(grants,rows("SELECT * FROM sys_role_menu WHERE menu_id NOT IN (3050,3051) ORDER BY role_id,menu_id"));
        assertEquals(identities,rows("SELECT menu_id,component,path,route_name,perms,status FROM sys_menu WHERE menu_id NOT IN (3050,3051) ORDER BY menu_id"));
        assertEquals(List.of(List.of(9031L,3050L),List.of(9032L,3050L),List.of(9033L,3050L),List.of(9034L,3051L),List.of(9035L,3051L),List.of(9036L,3051L)),rows("SELECT role_id,menu_id FROM sys_role_menu WHERE role_id BETWEEN 9031 AND 9038 AND menu_id IN (3050,3051) ORDER BY role_id,menu_id"));
        assertEquals(List.of(List.of(6L)),rows("SELECT COUNT(*) FROM sys_menu WHERE menu_id IN (3006,3008,3031,3005,3007,3030) AND visible='1' AND status='0'"));
        assertEquals(List.of(List.of("登录审批"),List.of("命令审批")),rows("SELECT menu_name FROM sys_menu WHERE parent_id=3043 AND visible='0' ORDER BY order_num"));
    }
    @Test void topLevelUpgradeKeepsPageUrlsButtonsAndAllRoleAssignments() throws Exception {
        try(var statement=database.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (9021,3001),(9022,3000),(9023,3011)");
        }
        migrate();
        var grants=rows("SELECT * FROM sys_role_menu ORDER BY role_id,menu_id");
        var pages=rows("SELECT * FROM sys_menu WHERE menu_type IN ('C','F') ORDER BY menu_id");
        database.setAutoCommit(false);
        try {execute(Path.of("..","sql","V012__fortress_top_level_menus.sql"));database.commit();}
        catch(Exception failure){database.rollback();throw failure;}
        finally{database.setAutoCommit(true);}
        assertEquals(grants,rows("SELECT * FROM sys_role_menu ORDER BY role_id,menu_id"));
        assertEquals(pages,rows("SELECT * FROM sys_menu WHERE menu_type IN ('C','F') ORDER BY menu_id"));
        assertEquals(List.of(List.of(3040L,"fortress/workbench"),List.of(3041L,"fortress/resources"),List.of(3042L,"fortress/credentials"),List.of(3043L,"fortress/approvals"),List.of(3044L,"fortress/audit")),
            rows("SELECT menu_id,path FROM sys_menu WHERE parent_id=0 AND menu_id BETWEEN 3040 AND 3044 AND component IS NULL AND menu_type='M' ORDER BY order_num"));
        assertEquals(List.of(List.of("1","1")),rows("SELECT visible,status FROM sys_menu WHERE menu_id=3000"));
        assertEquals(List.of(List.of(0L)),rows("SELECT COUNT(*) FROM sys_menu WHERE parent_id=3000"));
        assertEquals(List.of(List.of(9021L,3040L)),rows("SELECT role_id,menu_id FROM sys_role_menu WHERE role_id BETWEEN 9021 AND 9023 AND menu_id BETWEEN 3040 AND 3044 ORDER BY role_id,menu_id"));
    }
}
