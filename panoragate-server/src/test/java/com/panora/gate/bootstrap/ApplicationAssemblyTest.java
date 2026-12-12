package com.panora.gate.bootstrap;

import com.panora.gate.PanoraGateApplication;
import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.model.FortressRequests.*;
import com.panora.gate.fortress.service.*;
import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.SshModels.*;
import com.panora.gate.web.fortress.ssh.NativeSshGateway;
import com.panora.gate.web.fortress.ssh.SshSessions;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.common.constant.Constants;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.framework.web.service.TokenService;
import com.panora.gate.common.core.redis.RedisCache;
import com.panora.gate.system.domain.SysLogininfor;
import com.panora.gate.system.service.ISysLogininforService;
import com.panora.gate.system.service.ISysUserService;
import java.sql.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.apache.sshd.server.*;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.springframework.beans.factory.annotation.Value;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Full production component/mapper assembly; local test database and a Redis test double only. */
@SpringBootTest(classes=PanoraGateApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"PANORAGATE_TOKEN_SECRET=assembly-test-only-token-secret-over-32-bytes",
    "PANORAGATE_CREDENTIAL_MASTER_KEY=dGVzdC1tYXN0ZXIta2V5IQ==",
    "PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD=assembly-test-only-bootstrap-password",
    "spring.datasource.driverClassName=org.h2.Driver","server.address=127.0.0.1"})
@ActiveProfiles({"druid","assembly-test"})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
public class ApplicationAssemblyTest {
    // Model a device CLI with a recognized prompt, not a POSIX shell that requires a startup probe.
    private static final String SSH_PROMPT = "operator> ";
    static Connection schemaConnection;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        String url="jdbc:h2:mem:panoragate_assembly;MODE=MySQL;DB_CLOSE_DELAY=-1";
        schemaConnection=DriverManager.getConnection(url,"sa","");
        // Adapt MySQL-specific timestamp syntax and an index comment in the platform fixture only.
        var platform=Files.readString(Path.of("..","sql","V001__platform.sql"),StandardCharsets.UTF_8)
            .replace("sysdate()","CURRENT_TIMESTAMP")
            .replaceAll("(?i)(unique key uk_user_notice \\(user_id, notice_id\\))\\s+comment\\s+'[^']*'","$1");
        ScriptUtils.executeSqlScript(schemaConnection,new EncodedResource(new ByteArrayResource(platform.getBytes(StandardCharsets.UTF_8)),"UTF-8"));
        for (String file:List.of("V002__fortress_resources.sql","V003__fortress_menus.sql","V004__ssh_sessions.sql","V005__ssh_menus.sql","V006__ssh_native_entry.sql","V007__ssh_storage.sql","V008__database_web.sql","V009__ssh_approval_target_version.sql","V010__desktop_sessions.sql","V011__fortress_menu_groups.sql","V012__fortress_top_level_menus.sql","V013__fortress_rules_and_command_approvals.sql","V014__unified_approval_audit_menus.sql","V017__fortress_host_management.sql","V018__fortress_shared_ip_grants.sql","V020__fortress_manual_login_grants.sql","V023__unified_session_audit.sql","V024__protocol_plugin_registration.sql","V025__host_terminal_workspace.sql","V028__fortress_approval_windows.sql"))
            ScriptUtils.executeSqlScript(schemaConnection,new EncodedResource(new ByteArrayResource(Files.readString(Path.of("..","sql",file)).replace("DROP CHECK", "DROP CONSTRAINT").getBytes(StandardCharsets.UTF_8)),"UTF-8"));
        ScriptUtils.executeSqlScript(schemaConnection,new FileSystemResource(Path.of("..","sql","V026__workbench_terminal_menu.sql")));
        ScriptUtils.executeSqlScript(schemaConnection,new FileSystemResource(Path.of("..","sql","V029__terminal_protocol_recents.sql")));
        ScriptUtils.executeSqlScript(schemaConnection,new FileSystemResource(Path.of("..","sql","V030__credential_key_state.sql")));
        ScriptUtils.executeSqlScript(schemaConnection,new FileSystemResource(Path.of("..","sql","V033__web_sftp.sql")));
        ScriptUtils.executeSqlScript(schemaConnection,new FileSystemResource(Path.of("..","sql","V034__desktop_exchange.sql")));
        var ruleGroups=Files.readString(Path.of("..","sql","V022__untyped_rule_groups.sql"))
                .replaceAll(",\\s*DROP ", ";\nALTER TABLE pg_fortress_rule_group DROP ");
        ScriptUtils.executeSqlScript(schemaConnection,new ByteArrayResource(ruleGroups.getBytes(StandardCharsets.UTF_8)));
        try(var statement=schemaConnection.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_menu(menu_id,menu_name,parent_id,component,perms) VALUES (3009,'Legacy target passwords',3042,'fortress/password-changes/index','fortress:target:list'),(3018,'Legacy change permission',3009,NULL,'fortress:password:change'),(1006,'Legacy platform reset',100,NULL,'system:user:resetPwd')");
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (1,3009),(1,3018),(1,1006)");
            statement.executeUpdate("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (1,2),(1,109),(1,112),(1,113),(1,114),(1,500),(1,501)");
        }
        var retirement=Files.readString(Path.of("..","sql","V019__retire_password_management_menus.sql"),StandardCharsets.UTF_8)
            .replace("START TRANSACTION;","BEGIN;");
        ScriptUtils.executeSqlScript(schemaConnection,new EncodedResource(new ByteArrayResource(retirement.getBytes(StandardCharsets.UTF_8)),"UTF-8"));
        var monitorRetirement=Files.readString(Path.of("..","sql","V032__retire_monitor_menus.sql"),StandardCharsets.UTF_8)
            .replace("START TRANSACTION;","BEGIN;");
        ScriptUtils.executeSqlScript(schemaConnection,new EncodedResource(new ByteArrayResource(monitorRetirement.getBytes(StandardCharsets.UTF_8)),"UTF-8"));
        registry.add("spring.datasource.druid.master.url",() -> url);
        registry.add("spring.datasource.druid.master.username",() -> "sa");
        registry.add("spring.datasource.druid.master.password",() -> "");
        Files.createDirectories(Path.of("target","test-recordings"));
        Path recordings=Files.createTempDirectory(Path.of("target","test-recordings"),"assembly-");
        registry.add("panoragate.ssh.recording-directory",recordings::toString);
        Path desktopRecordings=Files.createTempDirectory(Path.of("target","test-recordings"),"assembly-desktop-");
        registry.add("panoragate.desktop.recording-directory",desktopRecordings::toString);
        Path platformFiles=Files.createTempDirectory(Path.of("target"),"assembly-platform-");
        registry.add("ruoyi.profile",platformFiles::toString);
        Path nativeKey=recordings.resolve("native-test-host-key");
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));
        try(var stream=Files.newOutputStream(nativeKey,java.nio.file.StandardOpenOption.CREATE_NEW)) {
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(generator.generateKeyPair(),"assembly-test",null,stream);
        }
        var posix=Files.getFileAttributeView(nativeKey,PosixFileAttributeView.class);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
        else {
            var acl=Files.getFileAttributeView(nativeKey,AclFileAttributeView.class);
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner()).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
        registry.add("panoragate.ssh.native.enabled",()->true);
        registry.add("panoragate.ssh.native.bind-host",()->"127.0.0.1");
        registry.add("panoragate.ssh.native.port",()->0);
        registry.add("panoragate.ssh.native.advertised-host",()->"127.0.0.1");
        registry.add("panoragate.ssh.native.host-key",()->nativeKey.toAbsolutePath().toString());
    }
    @MockitoBean RedisCache redis;
    @MockitoBean com.panora.gate.fortress.database.protocol.DatabaseConnector databaseConnector;
    @Autowired com.panora.gate.fortress.database.DatabaseAuditService databaseAudit;
    @Autowired com.panora.gate.fortress.database.DatabaseAccessService databaseAccess;
    @Autowired com.panora.gate.web.fortress.database.DatabaseSessions databaseSessions;
    @Autowired FortressAssetService assets;
    @Autowired FortressAccountService accounts;
    @Autowired FortressAccessService access;
    @Autowired ManagedCredentialService credentials;
    @Autowired ISysUserService users;
    @Autowired SshAccessService ssh;
    @Autowired SshAuditService audit;
    @Autowired TokenService tokens;
    @Autowired NativeSshGateway nativeGateway;
    @Autowired SshSessions sessionCoordinator;
    @Autowired LocalSessionRecorder localRecorder;
    @Autowired com.panora.gate.system.service.ISysMenuService menus;
    @Autowired org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping requestMappingHandlerMapping;
    @Autowired com.panora.gate.fortress.rules.FortressRuleService desktopMigrationRules;

    @Test void productionMenuServiceBuildsFiveTopLevelGroupsAndPreservesPageRoutes() {
        var routes=menus.buildMenus(menus.selectMenuTreeByUserId(1L));
        assertTrue(routes.stream().noneMatch(menu -> "/fortress".equals(menu.getPath())));
        var groups=routes.stream().filter(menu -> menu.getPath().startsWith("/fortress/")).toList();
        assertEquals(List.of("运维工作台","资源管理","账号管理","审批中心","运维审计"),
            groups.stream().map(group -> group.getMeta().getTitle()).toList());
        assertEquals(List.of("/fortress/workbench","/fortress/resources","/fortress/credentials","/fortress/approvals","/fortress/audit"),
            groups.stream().map(group -> group.getPath()).toList());
        assertEquals(15,groups.stream().mapToInt(group -> group.getChildren().size()).sum());
        assertTrue(groups.getFirst().getChildren().stream().anyMatch(child -> "FortressWorkbenchTerminal".equals(child.getName())));
        for(var group:groups) {
            assertEquals("Layout",group.getComponent());
            assertTrue(group.getAlwaysShow());
            assertEquals("noRedirect",group.getRedirect());
        }
        assertTrue(groups.get(4).getChildren().stream().anyMatch(child -> "DesktopSessions".equals(child.getName())));
    }

    @Test void openSourceDoesNotRegisterPasswordManagementEndpoints() {
        var paths=requestMappingHandlerMapping.getHandlerMethods().keySet().stream()
            .flatMap(mapping -> mapping.getPatternValues().stream()).toList();
        assertTrue(paths.stream().noneMatch(path -> path.contains("/password-changes")
            || path.equals("/system/user/resetPwd") || path.equals("/system/user/profile/updatePwd")));
    }

    @Test void upgradeRemovesLegacyPasswordMenusAndTheirGrants() throws SQLException {
        try(var statement=schemaConnection.createStatement();
            var result=statement.executeQuery("SELECT (SELECT COUNT(*) FROM sys_menu WHERE menu_id IN (1006,3009,3018)) + (SELECT COUNT(*) FROM sys_role_menu WHERE menu_id IN (1006,3009,3018))")) {
            assertTrue(result.next());
            assertEquals(0,result.getInt(1));
        }
    }

    @Test void retiredMonitorEndpointsAreNotRegistered() {
        var paths=requestMappingHandlerMapping.getHandlerMethods().keySet().stream()
            .flatMap(mapping -> mapping.getPatternValues().stream()).toList();
        assertTrue(paths.stream().noneMatch(path -> path.equals("/monitor/server") || path.startsWith("/monitor/server/")
            || path.equals("/monitor/cache") || path.startsWith("/monitor/cache/")));
        assertTrue(paths.containsAll(List.of("/monitor/online/list","/monitor/operlog/list","/monitor/logininfor/list")));
    }

    @Test void upgradeRemovesRetiredMonitorMenusAndKeepsOtherMonitorGrants() throws SQLException {
        try(var statement=schemaConnection.createStatement();
            var result=statement.executeQuery("""
                SELECT (SELECT COUNT(*) FROM sys_menu WHERE menu_id IN (112,113,114)) AS retired_menus,
                       (SELECT COUNT(*) FROM sys_role_menu WHERE menu_id IN (112,113,114)) AS retired_grants,
                       (SELECT COUNT(*) FROM sys_menu WHERE menu_id IN (2,109,500,501)) AS retained_menus,
                       (SELECT COUNT(*) FROM sys_role_menu WHERE role_id = 1 AND menu_id IN (2,109,500,501)) AS retained_grants
                """)) {
            assertTrue(result.next());
            assertEquals(0,result.getInt("retired_menus"));
            assertEquals(0,result.getInt("retired_grants"));
            assertEquals(4,result.getInt("retained_menus"));
            assertEquals(4,result.getInt("retained_grants"));
        }
    }

    @Test void profileUpdatesDoNotOverwritePlatformCredentials() {
        var admin=users.selectUserByUserName("admin");
        var patch=new com.panora.gate.common.core.domain.entity.SysUser();
        patch.setUserId(admin.getUserId());
        patch.setDeptId(admin.getDeptId());
        patch.setNickName(admin.getNickName());
        patch.setPassword("not-a-valid-password-hash");
        assertEquals(1,users.updateUserProfile(patch));
        assertEquals(admin.getPassword(),users.selectUserByUserName("admin").getPassword());
        assertEquals(0,users.initializeAdminPassword(admin.getUserId(),"not-a-valid-password-hash"));
    }

    @Autowired com.panora.gate.framework.web.service.SysLoginService loginService;
    @Autowired ISysLogininforService loginAudit;

    @Test void defaultLoginPolicyRejectsFiveCharacterPasswordAndAuditsFailure() throws Exception {
        String username = "short-pwd-audit";
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            assertThrows(com.panora.gate.common.exception.user.UserPasswordNotMatchException.class,
                () -> loginService.loginPreCheck(username, "admin"));
        } finally { RequestContextHolder.resetRequestAttributes(); }

        // Rejection is synchronous, but its login-audit record must also be persisted by the background task.
        var query = new SysLogininfor();
        query.setUserName(username);
        query.setStatus(Constants.FAIL);
        await(() -> loginAudit.selectLogininforList(query).stream()
                .anyMatch(entry -> username.equals(entry.getUserName()) && entry.getLoginTime() != null));
    }
    @Value("${local.server.port}") int port;
    @Test void hostManagementPersistsGroupSpecsAndMultipleProtocols() throws Exception {
        var root = assets.createHostGroup(new GroupCreate("test-root", null));
        var child = assets.createHostGroup(new GroupCreate("test-child", root.id()));
        String hostId = null;
        try {
            var login = new LoginUser(1L, 1L, users.selectUserByUserName("admin"), Set.of("fortress:asset:edit"));
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            String jwt;
            try { jwt = tokens.createToken(login); } finally { RequestContextHolder.resetRequestAttributes(); }
            when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY + login.getToken())).thenReturn(login);
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/fortress/assets"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + jwt)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("""
                        {"assetName":"test-multiprotocol-host","systemType":"linux","address":"192.0.2.71",
                         "assetGroupId":"%s","enabled":true,"remark":"",
                         "endpoints":[{"protocol":"ssh","port":2222},{"protocol":"rdp","port":3389}]}
                        """.formatted(child.id()))).build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response::body);
            hostId = JsonMapper.builder().build().readTree(response.body()).path("data").path("id").asText();
            assertFalse(hostId.isBlank());
            var host = assets.detail(hostId);
            assertEquals(child.id(), host.getAssetGroupId());
            assertEquals("test-child", host.getAssetGroupName());
            var endpointPorts = host.getEndpoints().stream().collect(java.util.stream.Collectors.toMap(e -> e.getProtocol(), e -> e.getSourcePort()));
            assertEquals(java.util.Map.of("ssh", 2222, "rdp", 3389), endpointPorts);
            assertThrows(com.panora.gate.fortress.service.FortressException.class, () -> assets.deleteHostGroup(child.id()));
            assertNull(assets.hostSpec(host.getId()));
            var spec = new HostSpec("SN-TEST", "Test", null, "Linux", null, 4, 8, null, "8G", null,
                    null, null, null, null, null, java.time.LocalDate.of(2025, 1, 2), null);
            assets.saveHostSpec(host.getId(), spec);
            assertEquals(spec, assets.hostSpec(host.getId()));
            var edit = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/fortress/assets/" + host.getId()))
                    .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + jwt)
                    .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString("""
                        {"assetName":"test-multiprotocol-host","systemType":"linux","address":"192.0.2.72",
                         "assetGroupId":"","enabled":true,"remark":"",
                         "endpoints":[{"protocol":"ssh","port":2223},{"protocol":"rdp","port":3389}]}
                        """)).build();
            var editResponse = HttpClient.newHttpClient().send(edit, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, editResponse.statusCode(), editResponse::body);
            var updated = assets.detail(host.getId());
            assertNull(updated.getAssetGroupId());
            var updatedSsh = updated.getEndpoints().stream().filter(entry -> "ssh".equals(entry.getProtocol())).findFirst().orElseThrow();
            assertEquals("192.0.2.72", updatedSsh.getDefaultIp());
            assertEquals(2223, updatedSsh.getSourcePort());
            assertEquals(spec, assets.hostSpec(host.getId()));
        } finally {
            if (hostId != null && !hostId.isBlank()) assets.delete(hostId);
            assets.deleteHostGroup(child.id());
            assets.deleteHostGroup(root.id());
        }
    }
    @Test void realHttpExposesStorageStatusOnlyThroughProtectedEndpoint() throws Exception {
        var login=new LoginUser(1L,1L,users.selectUserByUserName("admin"),Set.of("fortress:ssh:storage"));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        String jwt;try {jwt=tokens.createToken(login);}finally {RequestContextHolder.resetRequestAttributes();}
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        var client=HttpClient.newHttpClient();URI uri=URI.create("http://127.0.0.1:"+port+"/fortress/ssh/storage");
        assertEquals(401,client.send(HttpRequest.newBuilder(uri).GET().build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        var response=client.send(HttpRequest.newBuilder(uri).header("Authorization","Bearer "+jwt).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());assertEquals("no-store",response.headers().firstValue("Cache-Control").orElseThrow());
        var body=JsonMapper.builder().build().readTree(response.body()).path("data");
        assertFalse(body.path("cleanupEnabled").asBoolean());assertEquals(0,body.path("retentionDays").asInt());
        assertTrue(body.path("storage").path("totalLimitBytes").asLong()>0);assertFalse(response.body().contains("test-recordings"));
        try(var statement=schemaConnection.createStatement();var row=statement.executeQuery("SELECT COUNT(*) FROM sys_menu WHERE menu_id=3015 AND perms='fortress:ssh:storage'")) {row.next();assertEquals(1,row.getInt(1));}
    }
    @Test void productionAssemblySupportsTransactionalCredentialAuthorization() {
        assertNotEquals(BootstrapAdminInitializer.DISABLED_PASSWORD,users.selectUserByUserName("admin").getPassword());
        Long role = access.createRole(new RoleWrite("assembly-operators", true, null)).getRoleId();
        try {
            var asset = assets.create(new AssetCreate("assembly-server", "Linux", "192.0.2.99", "ssh", 22, null), "admin");
            String endpoint = asset.getEndpoints().getFirst().getId();
            String ip = asset.getIps().getFirst().getId();
            try {
                var account = accounts.create(new AccountWrite(endpoint, "root", "assembly-test-only-password", null));
                access.addMember(role, 1L);
                access.addGrants(role, new GrantWrite(endpoint, ip, List.of(account.getId())));
                assertEquals(List.of(ip), access.listAuthorizedEndpoints(1L).stream()
                        .filter(target -> endpoint.equals(target.getFortressEndpointId()))
                        .map(target -> target.getFortressAssetIpId()).toList());
                assertEquals("assembly-test-only-password", credentials.resolve(
                        credentials.issue(1L, endpoint, ip, account.getId(), "ssh")).password());
            } finally {
                assets.delete(asset.getId());
            }
            // Verify deletion removes access even while the user still belongs to the role.
            assertTrue(access.listAuthorizedEndpoints(1L).stream()
                    .noneMatch(target -> endpoint.equals(target.getFortressEndpointId())));
        } finally {
            access.deleteRole(role);
        }
    }
    private void checkEmbeddedSftp(HttpClient client,String jwt,long role,String session,Path root) throws Exception {
        long grant=access.grants(role).getFirst().getId();
        var json=JsonMapper.builder().build();
        String base="http://127.0.0.1:"+port+"/fortress/ssh";
        String url=base+"/sessions/"+session+"/sftp";
        var grantRequest=HttpRequest.newBuilder(URI.create(base+"/roles/"+role+"/grants/"+grant+"/sftp"))
                .header("Authorization","Bearer "+jwt).header("Content-Type","application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("""
                    {"root":"/","actions":["LIST","UPLOAD","DOWNLOAD"],"exclusions":[]}
                """)).build();
        var saved=client.send(grantRequest,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,saved.statusCode(),saved.body());
        var cap=client.send(HttpRequest.newBuilder(URI.create(url+"/capabilities")).header("Authorization","Bearer "+jwt).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(1,json.readTree(cap.body()).path("data").path("policies").size(),cap.body());
        byte[] bytes={-1,0,1,2,3};
        for(String op:List.of("UPLOAD","DOWNLOAD")) {
            String body=json.writeValueAsString(Map.of("grantId",grant,"operation",op,"path","/sample.bin","size",bytes.length));
            var prepare=client.send(HttpRequest.newBuilder(URI.create(url+"/transfers")).header("Authorization","Bearer "+jwt)
                    .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,prepare.statusCode(),prepare.body());
            String id=json.readTree(prepare.body()).path("data").path("id").asString();
            var stream=HttpRequest.newBuilder(URI.create(url+"/transfers/"+id+"/"+op.toLowerCase(java.util.Locale.ROOT))).header("Authorization","Bearer "+jwt);
            if(op.equals("UPLOAD")) {
                var result=client.send(stream.header("Content-Type","application/octet-stream").PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),HttpResponse.BodyHandlers.ofString());
                assertEquals(200,result.statusCode(),result.body());
                assertArrayEquals(bytes,Files.readAllBytes(root.resolve("sample.bin")));
            } else assertArrayEquals(bytes,client.send(stream.build(),HttpResponse.BodyHandlers.ofByteArray()).body());
        }
        var events=client.send(HttpRequest.newBuilder(URI.create(url+"/events")).header("Authorization","Bearer "+jwt).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(2,json.readTree(events.body()).path("data").size(),events.body());
    }

    @Test void realHttpAndWebSocketConnectAuthorizeAuditReplayAndRevokeSsh() throws Exception {
        var remote=SshServer.setUpDefaultServer(); remote.setHost("127.0.0.1");remote.setPort(0);
        Path keyFile=Files.createTempDirectory(Path.of("target","test-recordings"),"keys-").resolve("host-key");
        var keys=new SimpleGeneratorHostKeyProvider(keyFile);keys.setAlgorithm("RSA");keys.setKeySize(2048);remote.setKeyPairProvider(keys);
        var executed=new CopyOnWriteArrayList<String>();
        remote.setPasswordAuthenticator((u,p,s)->"synthetic".equals(u) && "assembly-ssh-test-password".equals(p));
        var fileRoot=Files.createDirectory(keyFile.getParent().resolve("files"));
        remote.setFileSystemFactory(new org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory(fileRoot.toAbsolutePath()));
        remote.setSubsystemFactories(List.of(new org.apache.sshd.sftp.server.SftpSubsystemFactory.Builder().build()));
        remote.setShellFactory(channel->new SyntheticShell(executed));remote.start();
        WebSocket socket=null;
        String assetId = null;
        Long role = null;
        String sessionId;
        try {
            var asset=assets.create(new AssetCreate("assembly-loopback","Linux","127.0.0.1","ssh",remote.getPort(),null),"admin");
            assetId = asset.getId();
            String endpoint=asset.getEndpoints().getFirst().getId(),ip=asset.getIps().getFirst().getId();
            var account=accounts.create(new AccountWrite(endpoint,"synthetic","assembly-ssh-test-password",null));
            role=access.createRole(new RoleWrite("assembly-websocket-operators",true,null)).getRoleId();access.addMember(role,1L);access.addGrants(role,new GrantWrite(endpoint,ip,List.of(account.getId())));
            ssh.saveHostKey(endpoint,new HostKeyWrite(ip,KeyUtils.getFingerPrint(keys.loadKeys(null).iterator().next().getPublic())),"admin");
            ssh.savePolicy(endpoint,new PolicyWrite("DENYLIST",List.of("BLOCK_TOKEN"),"Asia/Shanghai","1,2,3,4,5,6,7","00:00","23:59",null,null,false),"admin");
            var login=new LoginUser(1L,1L,users.selectUserByUserName("admin"),Set.of("fortress:target:list","fortress:role:edit"));
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            String jwt;try {jwt=tokens.createToken(login);}finally {RequestContextHolder.resetRequestAttributes();}
            when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
            var json=JsonMapper.builder().build();var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            String body=json.writeValueAsString(Map.of("endpointId",endpoint,"ipId",ip,"accountId",account.getId(),"columns",80,"rows",24));
            String origin="http://127.0.0.1:5173";
            var ticketRequest=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/fortress/ssh/tickets"))
                .header("Authorization","Bearer "+jwt).header("Origin",origin).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response=client.send(ticketRequest,HttpResponse.BodyHandlers.ofString());assertEquals(200,response.statusCode(),response.body());
            assertFalse(response.body().contains("assembly-ssh-test-password"));String ticket=json.readTree(response.body()).path("data").path("ticket").asString();
            var listener=new TerminalListener();
            socket=client.newWebSocketBuilder().header("Origin",origin).subprotocols("panoragate","ticket."+ticket)
                .buildAsync(URI.create("ws://127.0.0.1:"+port+"/fortress/ssh/ws"),listener).get(10,TimeUnit.SECONDS);
            assertTrue(listener.ready.await(10,TimeUnit.SECONDS),listener.output.toString());
            await(()->listener.output.toString().contains(SSH_PROMPT));
            checkEmbeddedSftp(client,jwt,role,listener.sessionId,fileRoot);
            assertEquals(1,remote.getActiveSessions().size());
            assertThrows(ExecutionException.class,()->client.newWebSocketBuilder().header("Origin",origin).subprotocols("panoragate","ticket."+ticket)
                .buildAsync(URI.create("ws://127.0.0.1:"+port+"/fortress/ssh/ws"),new TerminalListener()).get(5,TimeUnit.SECONDS));
            socket.sendText(json.writeValueAsString(Map.of("type","input","data","echo loopback\r")),true).get(5,TimeUnit.SECONDS);
            await(()->executed.contains("echo loopback"));await(()->listener.output.toString().contains("ok:echo loopback"));
            socket.sendText(json.writeValueAsString(Map.of("type","input","data","BLOCK_TOKEN\r")),true).get(5,TimeUnit.SECONDS);
            await(()->listener.output.toString().contains("命令已拦截"));assertEquals(List.of("echo loopback"),executed);
            sessionId=listener.sessionId;
            await(()->audit.events(sessionId,1L,false,0).stream().anyMatch(e->"BLOCKED".equals(e.getPhase())));
            access.removeMember(role,1L);assertTrue(listener.closed.await(10,TimeUnit.SECONDS));
            await(()->"FAILED".equals(audit.requireSession(sessionId,1L,false).getState()));
            assertEquals("AUTHORIZATION_ENDED",audit.requireSession(sessionId,1L,false).getCloseReason());
            var download=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/fortress/ssh/sessions/"+sessionId+"/recording"))
                .header("Authorization","Bearer "+jwt).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,download.statusCode());assertTrue(download.body().contains("ok:echo loopback"));assertFalse(download.body().contains("assembly-ssh-test-password"));
            assertEquals("no-store",download.headers().firstValue("Cache-Control").orElse(""));
            assertEquals(403,client.send(ticketRequest,HttpResponse.BodyHandlers.ofString()).statusCode());
            access.addMember(role,1L);
            var secondTicket=client.send(ticketRequest,HttpResponse.BodyHandlers.ofString());assertEquals(200,secondTicket.statusCode());
            var second=new TerminalListener();String value=json.readTree(secondTicket.body()).path("data").path("ticket").asString();
            socket=client.newWebSocketBuilder().header("Origin",origin).subprotocols("panoragate","ticket."+value)
                .buildAsync(URI.create("ws://127.0.0.1:"+port+"/fortress/ssh/ws"),second).get(10,TimeUnit.SECONDS);
            assertTrue(second.ready.await(10,TimeUnit.SECONDS));
            when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(null);
            assertTrue(second.closed.await(10,TimeUnit.SECONDS));
        } finally {
            if (socket != null) socket.abort();
            try { remote.stop(true); }
            finally {
                if (role != null) access.deleteRole(role);
                if (assetId != null) assets.delete(assetId);
            }
        }
        assertFalse(audit.events(sessionId,1L,false,0).isEmpty());
    }
    @Test void nativeClientUsesHttpIdentityApprovalPolicyAuditAndSharedHttpTermination() throws Exception {
        try(var f=new NativeFixture("native-approval",true)) {
            assertEquals(403,f.issue(null).statusCode());
            var approval=ssh.requestApproval(1L,new ApprovalRequest(f.endpoint,f.ip,f.account,"synthetic native test"));
            ssh.decideApproval(approval.getId(),8L,true);
            var response=f.issue(approval.getId());assertEquals(200,response.statusCode(),response.body());assertEquals("no-store",response.headers().firstValue("Cache-Control").orElse(""));
            assertFalse(response.body().contains("assembly-ssh-test-password"));
            var data=f.json.readTree(response.body()).path("data");String credential=data.path("credential").asString();
            try(var nativeClient=f.connect(credential,data.path("fingerprint").asString())) {
                await(()->nativeClient.output.toString().contains(SSH_PROMPT));
                var session=f.activeSession();assertEquals("NATIVE",session.getEntryType());assertEquals("127.0.0.1",session.getClientIp());
                assertThrows(Exception.class,()->f.connect(credential,data.path("fingerprint").asString()));
                assertEquals(403,f.issue(approval.getId()).statusCode());
                byte[] text="echo 中文\r".getBytes(StandardCharsets.UTF_8);
                for(byte b:text) {nativeClient.shell.getInvertedIn().write(b);nativeClient.shell.getInvertedIn().flush();}
                await(()->f.executed.contains("echo 中文"));await(()->nativeClient.output.toString().contains("ok:echo 中文"));
                nativeClient.send("BLOCK_TOKEN\r");await(()->nativeClient.output.toString().contains("命令已拦截"));assertEquals(List.of("echo 中文"),f.executed);
                nativeClient.shell.sendWindowChange(100,40);
                await(()->{try {return Files.readString(localRecorder.recordingFile(session.getId())).contains("100x40");}catch(IOException ex) {throw new UncheckedIOException(ex);}});
                await(()->audit.events(session.getId(),1L,false,0).stream().anyMatch(e->"BLOCKED".equals(e.getPhase())));
                var close=f.client.send(HttpRequest.newBuilder(URI.create(f.base()+"/sessions/"+session.getId()+"/close"))
                    .header("Authorization","Bearer "+f.jwt).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
                assertEquals(200,close.statusCode());await(()->!nativeClient.session.isOpen());
                await(()->"OPERATOR_CLOSED".equals(audit.requireSession(session.getId(),1L,false).getCloseReason()));
                await(()->{
                    try(var statement=schemaConnection.prepareStatement("SELECT oper_param,json_result,status FROM sys_oper_log WHERE oper_url=?")) {
                        statement.setString(1,"/fortress/ssh/sessions/"+session.getId()+"/close");
                        try(var result=statement.executeQuery()) {
                            if(!result.next())return false;
                            assertEquals(0,result.getInt("status"));
                            assertTrue(result.getString("oper_param")==null || result.getString("oper_param").isBlank());
                            assertTrue(result.getString("json_result")==null || result.getString("json_result").isBlank());return true;
                        }
                    }catch(SQLException ex) {throw new IllegalStateException(ex);}
                });
                String recording=Files.readString(audit.recording(session.getId(),1L,false));
                StringBuilder rendered=new StringBuilder();
                for(String line:recording.lines().skip(1).toList()) {var frame=f.json.readTree(line);if("o".equals(frame.path(1).asString()))rendered.append(frame.path(2).asString());}
                assertTrue(rendered.toString().contains("ok:echo 中文"));assertTrue(recording.contains("100x40"));
                assertFalse(recording.contains(credential));assertFalse(recording.contains("assembly-ssh-test-password"));
            }
        }
    }
    @Test void nativeSessionsObserveOnlineRevocationAndPlatformLogout() throws Exception {
        try(var f=new NativeFixture("native-revoke",false)) {
            var data=f.json.readTree(f.issue(null).body()).path("data");
            try(var connected=f.connect(data.path("credential").asString(),data.path("fingerprint").asString())) {
                await(()->connected.output.toString().contains(SSH_PROMPT));String id=f.activeSession().getId();
                access.removeMember(f.role,1L);await(()->!connected.session.isOpen());
                assertEquals("AUTHORIZATION_ENDED",audit.requireSession(id,1L,false).getCloseReason());assertTrue(f.executed.isEmpty());
            }
            access.addMember(f.role,1L);data=f.json.readTree(f.issue(null).body()).path("data");
            try(var connected=f.connect(data.path("credential").asString(),data.path("fingerprint").asString())) {
                await(()->connected.output.toString().contains(SSH_PROMPT));
                when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+f.login.getToken())).thenReturn(null);
                await(()->!connected.session.isOpen());assertTrue(f.executed.isEmpty());
            }
        }
    }
    @Test void nativeAndWebSessionsShareTheFiveSessionLimit() throws Exception {
        try(var f=new NativeFixture("native-limit",false)) {
            var established=new ArrayList<NativeConnection>();WebSocket web=null;
            try {
                for(int i=0;i<5;i++) {
                    var data=f.json.readTree(f.issue(null).body()).path("data");var connection=f.connect(data.path("credential").asString(),data.path("fingerprint").asString());
                    established.add(connection);await(()->connection.output.toString().contains(SSH_PROMPT));
                }
                var response=f.client.send(f.request("/tickets",null),HttpResponse.BodyHandlers.ofString());assertEquals(200,response.statusCode());
                var listener=new TerminalListener();String ticket=f.json.readTree(response.body()).path("data").path("ticket").asString();
                web=f.client.newWebSocketBuilder().header("Origin",f.origin).subprotocols("panoragate","ticket."+ticket)
                    .buildAsync(URI.create("ws://127.0.0.1:"+port+"/fortress/ssh/ws"),listener).get(5,TimeUnit.SECONDS);
                assertTrue(listener.closed.await(5,TimeUnit.SECONDS));assertEquals(1,listener.ready.getCount());
                var data=f.json.readTree(f.issue(null).body()).path("data");
                try(var rejected=f.connect(data.path("credential").asString(),data.path("fingerprint").asString())) {
                    await(()->!rejected.session.isOpen());assertFalse(rejected.output.toString().contains(SSH_PROMPT));
                }
                assertEquals(5,audit.sessions(1L).stream().filter(s->s.getEndpointId().equals(f.endpoint) && "ACTIVE".equals(s.getState())).count());
                var first=f.activeSession();sessionCoordinator.terminate(first.getId(),1L,false);
            }finally {if(web!=null)web.abort();for(var connection:established)connection.close();}
        }
    }
    @Test void nativeCommandIsNotExecutedWhenSqlAuditCannotPersist() throws Exception {
        try(var f=new NativeFixture("native-audit-failure",false)) {
            try(var statement=schemaConnection.createStatement()) {statement.execute("ALTER TABLE pg_fortress_audit_event ADD CONSTRAINT native_audit_test_failure CHECK (command_text <> 'FAIL_AUDIT_TOKEN')");}
            try {
                var data=f.json.readTree(f.issue(null).body()).path("data");
                try(var connected=f.connect(data.path("credential").asString(),data.path("fingerprint").asString())) {
                    await(()->connected.output.toString().contains(SSH_PROMPT));String id=f.activeSession().getId();
                    connected.send("FAIL_AUDIT_TOKEN\r");await(()->!connected.session.isOpen());
                    assertTrue(f.executed.isEmpty());assertEquals("AUDIT_FAILED",audit.requireSession(id,1L,false).getCloseReason());
                }
            }finally {try(var statement=schemaConnection.createStatement()) {statement.execute("ALTER TABLE pg_fortress_audit_event DROP CONSTRAINT native_audit_test_failure");}}
        }
    }
    @Test void nativeInputIsStoppedWhenItsRecordingBecomesUnavailable() throws Exception {
        try(var f=new NativeFixture("native-recording-failure",false)) {
            var data=f.json.readTree(f.issue(null).body()).path("data");
            try(var connected=f.connect(data.path("credential").asString(),data.path("fingerprint").asString())) {
                await(()->connected.output.toString().contains(SSH_PROMPT));String id=f.activeSession().getId();
                localRecorder.stopRecording(id);connected.send("echo forbidden\r");await(()->!connected.session.isOpen());
                assertTrue(f.executed.isEmpty());assertEquals("AUDIT_FAILED",audit.requireSession(id,1L,false).getCloseReason());
            }
        }
    }
    final class NativeFixture implements AutoCloseable {
        final SshServer remote=SshServer.setUpDefaultServer();
        final List<String> executed=new CopyOnWriteArrayList<>();
        final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        final JsonMapper json=JsonMapper.builder().build();
        final String origin="http://127.0.0.1:5173",endpoint,ip,account,assetId,jwt;
        final Long role;
        final LoginUser login;
        String approvalGroup;
        NativeFixture(String name,boolean approval) throws Exception {
            remote.setHost("127.0.0.1");remote.setPort(0);
            var keys=new SimpleGeneratorHostKeyProvider(Files.createTempDirectory(Path.of("target","test-recordings"),"native-remote-").resolve("host-key"));keys.setAlgorithm("RSA");keys.setKeySize(2048);remote.setKeyPairProvider(keys);
            remote.setPasswordAuthenticator((u,p,s)->"synthetic".equals(u) && "assembly-ssh-test-password".equals(p));
            remote.setShellFactory(c->new SyntheticShell(executed));remote.start();
            var asset=assets.create(new AssetCreate(name,"Linux","127.0.0.1","ssh",remote.getPort(),null),"admin");assetId=asset.getId();endpoint=asset.getEndpoints().getFirst().getId();ip=asset.getIps().getFirst().getId();
            account=accounts.create(new AccountWrite(endpoint,"synthetic","assembly-ssh-test-password",null)).getId();
            role=access.createRole(new RoleWrite(name+"-operators",true,null)).getRoleId();access.addMember(role,1L);access.addGrants(role,new GrantWrite(endpoint,ip,List.of(account)));
            if(approval){
                try(var reviewer=schemaConnection.createStatement()){reviewer.executeUpdate("INSERT INTO sys_user(user_id,user_name,nick_name,password,status,del_flag) VALUES(8,'desktop-migration-reviewer','Test reviewer','disabled-test-user','0','0')");}
                var group=desktopMigrationRules.createGroup(new com.panora.gate.fortress.rules.RuleModels.GroupWrite(name+"-reviewers",true,0,null),"test");approvalGroup=group.getId();
                desktopMigrationRules.createRule(approvalGroup,new com.panora.gate.fortress.rules.RuleModels.RuleWrite(name+"-approval","SESSION_APPROVAL","{\"protocols\":[\"ssh\"],\"auditorIds\":[8],\"timeoutMinutes\":10}",true,0));
                desktopMigrationRules.replaceBindings(role,List.of(approvalGroup));
            }
            ssh.saveHostKey(endpoint,new HostKeyWrite(ip,KeyUtils.getFingerPrint(keys.loadKeys(null).iterator().next().getPublic())),"admin");
            ssh.savePolicy(endpoint,new PolicyWrite("DENYLIST",List.of("BLOCK_TOKEN"),"Asia/Shanghai","1,2,3,4,5,6,7","00:00","23:59",null,null,approval),"admin");
            login=new LoginUser(1L,1L,users.selectUserByUserName("admin"),Set.of("fortress:target:list"));RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            try {jwt=tokens.createToken(login);}finally {RequestContextHolder.resetRequestAttributes();}
            when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        }
        String base() {return "http://127.0.0.1:"+port+"/fortress/ssh";}
        HttpRequest request(String path,String approvalId) {
            var body=new HashMap<String,Object>();body.put("endpointId",endpoint);body.put("ipId",ip);body.put("accountId",account);body.put("columns",80);body.put("rows",24);if(approvalId!=null)body.put("approvalId",approvalId);
            return HttpRequest.newBuilder(URI.create(base()+path)).header("Authorization","Bearer "+jwt).header("Origin",origin).header("user_id","999").header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        }
        HttpResponse<String> issue(String approvalId) throws Exception {return client.send(request("/native/credentials",approvalId),HttpResponse.BodyHandlers.ofString());}
        NativeConnection connect(String credential,String fingerprint) throws Exception {return new NativeConnection(credential,fingerprint);}
        Session activeSession() {return audit.sessions(1L).stream().filter(s->endpoint.equals(s.getEndpointId()) && "ACTIVE".equals(s.getState())).findFirst().orElseThrow();}
        @Override public void close() throws Exception {remote.stop(true);assets.delete(assetId);if(approvalGroup!=null)desktopMigrationRules.deleteGroup(approvalGroup);}
    }
    final class NativeConnection implements AutoCloseable {
        final SshClient client=SshClient.setUpDefaultClient();
        final ClientSession session;
        final ChannelShell shell;
        final StringBuffer output=new StringBuffer();
        NativeConnection(String credential,String fingerprint) throws Exception {
            org.apache.sshd.core.CoreModuleProperties.NIO_WORKERS.set(client,2);
            client.setServerKeyVerifier((s,a,k)->fingerprint.equals(KeyUtils.getFingerPrint(k)));client.start();
            ClientSession pending=null;
            try {
                pending=client.connect("panoragate","127.0.0.1",nativeGateway.boundPort()).verify(Duration.ofSeconds(5)).getSession();
                pending.addPasswordIdentity(credential);pending.auth().verify(Duration.ofSeconds(5));pending.removePasswordIdentity(credential);session=pending;
                shell=session.createShellChannel();shell.setPtyColumns(80);shell.setPtyLines(24);shell.open().verify(Duration.ofSeconds(5));
                Thread.ofVirtual().start(()->{try(var reader=new InputStreamReader(shell.getInvertedOut(),StandardCharsets.UTF_8)) {char[] chars=new char[1024];int n;while((n=reader.read(chars))!=-1)output.append(chars,0,n);}catch(IOException ignored) { }});
            }catch(Exception ex) {if(pending!=null)pending.close(true);client.stop();throw ex;}
        }
        void send(String value) throws Exception {shell.getInvertedIn().write(value.getBytes(StandardCharsets.UTF_8));shell.getInvertedIn().flush();}
        @Override public void close() {shell.close(true);session.close(true);client.stop();}
    }
    static void await(BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+10_000_000_000L;while(!condition.getAsBoolean() && System.nanoTime()<deadline)Thread.sleep(20);assertTrue(condition.getAsBoolean());
    }
    static class TerminalListener implements WebSocket.Listener {
        final CountDownLatch ready=new CountDownLatch(1),closed=new CountDownLatch(1);
        final StringBuffer output=new StringBuffer();final StringBuilder frame=new StringBuilder();volatile String sessionId;
        @Override public void onOpen(WebSocket socket) {socket.request(1);}
        @Override public CompletionStage<?> onText(WebSocket socket,CharSequence text,boolean last) {
            frame.append(text);if(last) {var message=JsonMapper.builder().build().readTree(frame.toString());frame.setLength(0);
                if("ready".equals(message.path("type").asString())) {sessionId=message.path("sessionId").asString();ready.countDown();}
                if("output".equals(message.path("type").asString()))output.append(message.path("data").asString());}
            socket.request(1);return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket socket,int status,String reason) {closed.countDown();return null;}
        @Override public void onError(WebSocket socket,Throwable error) {output.append(error.getClass().getSimpleName());closed.countDown();}
    }
    static class SyntheticShell implements Command {
        final List<String> executed;InputStream input;OutputStream output;ExitCallback exit;Thread worker;
        SyntheticShell(List<String> executed) {this.executed=executed;}
        @Override public void setInputStream(InputStream in) {input=in;}
        @Override public void setOutputStream(OutputStream out) {output=out;}
        @Override public void setErrorStream(OutputStream err) { }
        @Override public void setExitCallback(ExitCallback callback) {exit=callback;}
        @Override public void start(ChannelSession channel,Environment environment) {
            worker = Thread.ofVirtual().start(() -> {
                var line = new ByteArrayOutputStream();
                try {
                    output.write(SSH_PROMPT.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    for (int b; (b = input.read()) != -1; ) {
                        if (b == 3 || b == 21) {
                            line.reset();
                            output.write(("^C\r\n" + SSH_PROMPT).getBytes(StandardCharsets.UTF_8));
                        } else if (b == '\r' || b == '\n') {
                            String command = line.toString(StandardCharsets.UTF_8);
                            if (!command.isEmpty()) executed.add(command);
                            line.reset();
                            output.write(("\r\nok:" + command + "\r\n" + SSH_PROMPT).getBytes(StandardCharsets.UTF_8));
                        } else {
                            line.write(b);
                            output.write(b);
                        }
                        output.flush();
                    }
                } catch (IOException ignored) {
                } finally {
                    exit.onExit(0);
                }
            });
        }
        @Override public void destroy(ChannelSession channel) {if(worker!=null)worker.interrupt();}
    }

    @Test void realDatabaseHttpUsesCommittedAuditAndNeverReturnsManagedSecrets() throws Exception {
        for(String protocol:List.of("mysql","postgresql","redis"))try(var f=new DatabaseFixture(protocol)) {
            assertEquals(401,f.send("GET","/fortress/database/sessions",null,null).statusCode());
            var opened=f.send("POST","/fortress/database/sessions",f.connectBody(),f.jwt);assertEquals(200,opened.statusCode(),opened.body());
            assertEquals("no-store",opened.headers().firstValue("Cache-Control").orElseThrow());
            f.id=f.json.readTree(opened.body()).path("data").path("id").asString();
            assertEquals(403,f.send("GET","/fortress/database/approvals",null,f.jwt).statusCode());
            assertEquals(403,f.send("GET","/fortress/database/endpoints/"+f.endpoint+"/policy",null,f.jwt).statusCode());
            assertEquals(403,f.send("POST","/fortress/database/approvals/forged/decision",Map.of("approved",true),f.jwt).statusCode());
            assertEquals(403,f.send("POST","/fortress/database/sessions",Map.of("endpointId",f.endpoint,"ipId",f.ip,"accountId",UUID.randomUUID().toString()),f.jwt).statusCode());
            var command="redis".equals(protocol)?"GET sample":"select 1";
            var response=f.command(command);assertEquals(200,response.statusCode(),response.body());
            assertFalse(response.body().contains("assembly-database-secret"));
            var events=databaseAudit.events(f.id,1L,false,0);assertEquals(2,events.size());
            assertEquals("ATTEMPT",events.getFirst().getPhase());assertEquals(events.getFirst().getId(),events.getLast().getAttemptId());assertEquals("SUCCEEDED",events.getLast().getOutcome());
            assertEquals(1,f.executed.size());
            String replayPath="/fortress/database/sessions/"+f.id+"/replay";
            assertEquals(409,f.send("GET",replayPath,null,f.jwt).statusCode());
            access.removeMember(f.role,1L);assertEquals(403,f.command(command).statusCode());assertEquals(1,f.executed.size());
            assertEquals("FAILED",databaseAudit.requireSession(f.id,1L,false).getState());
            assertEquals(401,f.send("GET",replayPath,null,null).statusCode());
            var replay=f.send("GET",replayPath,null,f.jwt);
            assertEquals(200,replay.statusCode(),replay.body());
            assertEquals("no-store",replay.headers().firstValue("Cache-Control").orElseThrow());
            var recovered=f.json.readTree(replay.body()).path("data");
            assertEquals(protocol,recovered.path("protocol").asString());
            assertEquals(command,recovered.path("events").get(0).path("commandText").asString());
            assertEquals("SUCCEEDED",recovered.path("events").get(1).path("outcome").asString());
            assertFalse(replay.body().contains("assembly-database-secret"));
            assertEquals(1,f.executed.size());
        }
    }
    @Test void realDatabaseAuditFailurePreventsTargetExecution() throws Exception {
        try(var f=new DatabaseFixture("mysql")) {
            f.id=f.json.readTree(f.send("POST","/fortress/database/sessions",f.connectBody(),f.jwt).body()).path("data").path("id").asString();
            try(var statement=schemaConnection.createStatement()){statement.execute("ALTER TABLE pg_fortress_audit_event ADD CONSTRAINT database_attempt_failure CHECK(command_text <> 'select 731')");}
            try {
                var failed=f.command("select 731");assertEquals(503,failed.statusCode(),failed.body());assertTrue(f.executed.isEmpty());
                assertEquals("AUDIT_FAILED",databaseAudit.requireSession(f.id,1L,false).getCloseReason());
            }finally{try(var statement=schemaConnection.createStatement()){statement.execute("ALTER TABLE pg_fortress_audit_event DROP CONSTRAINT database_attempt_failure");}}
        }
    }
    @Test void realDatabaseResultFailureWithholdsResponseAndLeavesAttempt() throws Exception {
        try(var f=new DatabaseFixture("postgresql")) {
            f.id=f.json.readTree(f.send("POST","/fortress/database/sessions",f.connectBody(),f.jwt).body()).path("data").path("id").asString();
            try(var statement=schemaConnection.createStatement()){statement.execute("ALTER TABLE pg_fortress_audit_event ADD CONSTRAINT database_result_failure CHECK(phase <> 'RESULT')");}
            try {
                var failed=f.command("select 1");assertEquals(503,failed.statusCode(),failed.body());assertEquals(1,f.executed.size());
                assertEquals(1,databaseAudit.events(f.id,1L,false,0).size());assertEquals("ATTEMPT",databaseAudit.events(f.id,1L,false,0).getFirst().getPhase());
            }finally{try(var statement=schemaConnection.createStatement()){statement.execute("ALTER TABLE pg_fortress_audit_event DROP CONSTRAINT database_result_failure");}}
        }
    }
    final class DatabaseFixture implements AutoCloseable {
        final String protocol,endpoint,ip,account,assetId,jwt;
        final Long role;
        final LoginUser login;
        final List<String> executed=new CopyOnWriteArrayList<>();
        final JsonMapper json=JsonMapper.builder().build();
        final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        final Connection target=DriverManager.getConnection("jdbc:h2:mem:db_target_"+UUID.randomUUID());
        String id;
        DatabaseFixture(String protocol) throws Exception {
            this.protocol=protocol;
            var asset=assets.create(new AssetCreate("web-database-"+protocol,"Database","127.0.0.1",protocol,protocol.equals("mysql")?3306:protocol.equals("redis")?6379:5432,null),"test");assetId=asset.getId();
            endpoint=asset.getEndpoints().getFirst().getId();ip=asset.getIps().getFirst().getId();
            account=accounts.create(new AccountWrite(endpoint,"synthetic","assembly-database-secret",protocol.equals("redis")?"{\"tlsMode\":\"disable\"}":"{\"database\":\"example\",\"tlsMode\":\"disable\"}")).getId();
            role=access.createRole(new RoleWrite("database-"+UUID.randomUUID(),true,null)).getRoleId();access.addMember(role,1L);access.addGrants(role,new GrantWrite(endpoint,ip,List.of(account)));
            login=new LoginUser(1L,1L,users.selectUserByUserName("admin"),Set.of("fortress:target:list"));
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            try{jwt=tokens.createToken(login);}finally{RequestContextHolder.resetRequestAttributes();}
            when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
            var delegate=new com.panora.gate.fortress.database.protocol.JdbcDatabaseConnection(target,false);
            var adapter=mock(com.panora.gate.fortress.database.protocol.DatabaseConnection.class);
            when(adapter.execute(anyString())).thenAnswer(call->{
                // A separate platform connection must already see the committed receipt before the target executes.
                var events=databaseAudit.events(id,1L,false,0);assertEquals("ATTEMPT",events.getLast().getPhase());
                String command=call.getArgument(0);executed.add(command);
                return protocol.equals("redis")?new com.panora.gate.fortress.database.protocol.DatabaseConnection.Reply(List.of("结果"),List.of(List.of("synthetic value")),-1,false,"Redis fixture"):delegate.execute(command);
            });
            doAnswer(call->{delegate.close();return null;}).when(adapter).close();
            when(databaseConnector.open(eq(protocol),eq("127.0.0.1"),anyInt(),eq("synthetic"),eq("assembly-database-secret"),any())).thenReturn(adapter);
        }
        Object connectBody(){return Map.of("endpointId",endpoint,"ipId",ip,"accountId",account);}
        HttpResponse<String> command(String command) throws Exception{return send("POST","/fortress/database/sessions/"+id+"/commands",Map.of("command",command),jwt);}
        HttpResponse<String> send(String method,String path,Object body,String jwt) throws Exception {
            var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(25));if(jwt!=null)builder.header("Authorization","Bearer "+jwt);
            builder.header("Content-Type","application/json");builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        }
        @Override public void close() throws Exception{if(id!=null)databaseSessions.terminate(id,1L,false);target.close();assets.delete(assetId);access.deleteRole(role);}
    }

    @AfterAll static void closeDatabase() throws Exception { if (schemaConnection!=null) schemaConnection.close(); }
}
