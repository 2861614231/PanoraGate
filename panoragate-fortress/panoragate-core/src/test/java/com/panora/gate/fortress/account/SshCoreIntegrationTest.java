package com.panora.gate.fortress.account;

import com.panora.gate.fortress.domain.BusFortressAsset;
import com.panora.gate.fortress.domain.BusFortressAssetIp;
import com.panora.gate.fortress.domain.BusFortressEndpoint;
import com.panora.gate.fortress.mapper.DatabaseMapper;
import com.panora.gate.fortress.mapper.DesktopMapper;
import com.panora.gate.fortress.mapper.FortressAccessMapper;
import com.panora.gate.fortress.mapper.HostTerminalMapper;
import com.panora.gate.fortress.mapper.SshMapper;
import com.panora.gate.fortress.mapper.SftpAuditMapper;
import com.panora.gate.fortress.ssh.SftpPolicy;
import com.panora.gate.fortress.ssh.SftpPolicy.Action;
import com.panora.gate.fortress.model.FortressRequests;
import com.panora.gate.fortress.model.HostTerminalModels.SnippetWrite;
import com.panora.gate.fortress.model.HostTerminalModels.Target;
import com.panora.gate.fortress.service.FortressAccessService;
import com.panora.gate.fortress.service.FortressAssetService;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.service.HostTerminalService;
import com.panora.gate.fortress.spi.AuditEventOutcome;
import com.panora.gate.fortress.spi.AuditCommandSource;
import com.panora.gate.fortress.spi.AuditContentType;
import com.panora.gate.fortress.spi.AuditMetadata;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import com.panora.gate.fortress.spi.AuditReceipt;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.panora.gate.fortress.ssh.LocalSessionRecorder;
import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.ssh.SshAuditService;
import com.panora.gate.fortress.ssh.SshModels;
import com.panora.gate.fortress.mapper.FortressAuditMapper;
import com.panora.gate.fortress.service.FortressAuditService;
import com.panora.gate.fortress.ssh.SshStorageMaintenance;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import jakarta.validation.Validation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.databind.json.JsonMapper;

@SpringJUnitConfig({FortressCoreIntegrationTest.Config.class})
class SshCoreIntegrationTest {
   @Autowired
   DataSource dataSource;
   @Autowired
   FortressAssetService assets;
   @Autowired
   FortressAccountService accounts;
   @Autowired
   FortressAccessService roles;
   @Autowired
   FortressAccessMapper resources;
   @Autowired
   SshMapper mapper;
   @Autowired SftpAuditMapper files;
   @Autowired
   HostTerminalMapper terminalMapper;
   @Autowired
   DatabaseMapper databaseMapper;
   @Autowired
   DesktopMapper desktopMapper;
   @Autowired
   FortressAuditMapper auditMapper;
   @Autowired
   com.panora.gate.fortress.rules.FortressRuleService rules;
   Path disk;
   JdbcTemplate jdbc;
   Connection schema;
   SshAccessService ssh;
   BusFortressAsset asset;
   String endpoint;
   String ip;
   String account;
   Long role;
   MutableClock clock;

   @BeforeEach
   void setup() throws Exception {
      Files.createDirectories(Path.of("target", "test-work"));
      this.disk = Files.createTempDirectory(Path.of("target", "test-work"), "core-ssh-");
      this.jdbc = new JdbcTemplate(this.dataSource);
      this.jdbc.execute("DROP ALL OBJECTS");
      this.jdbc.execute("CREATE TABLE sys_user(user_id BIGINT PRIMARY KEY,user_name VARCHAR(64),nick_name VARCHAR(64),status CHAR(1),del_flag CHAR(1))");
      this.jdbc.execute("INSERT INTO sys_user VALUES(1,'reviewer','\u5ba1\u6838\u5458','0','0'),(2,'operator','\u8fd0\u7ef4\u5458','0','0'),(3,'other','\u5176\u4ed6\u7528\u6237','0','0')");
      this.schema = this.dataSource.getConnection();
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V002__fortress_resources.sql")));
      HostManagementSchema.apply(this.schema);
      String sshDdl = Files.readString(Path.of("..", "..", "sql", "V004__ssh_sessions.sql")).replace(" CHECK(status IN ('PENDING','APPROVED','REJECTED','USED')),", "");
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(sshDdl.getBytes(StandardCharsets.UTF_8)));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V006__ssh_native_entry.sql")));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V023__unified_session_audit.sql")));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V025__host_terminal_workspace.sql")));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V033__web_sftp.sql")));
      String phase7 = Files.readString(Path.of("..", "..", "sql", "V009__ssh_approval_target_version.sql"));
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(phase7.getBytes(StandardCharsets.UTF_8)));
      this.jdbc.execute("ALTER TABLE pg_ssh_approval ADD reviewer_ids VARCHAR(512)");
      String approvalDdl=Files.readString(Path.of("..","..","sql","V028__fortress_approval_windows.sql")).lines()
            .filter(line -> line.startsWith("ALTER TABLE pg_ssh_approval ")).collect(java.util.stream.Collectors.joining("\n"));
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(approvalDdl.getBytes(StandardCharsets.UTF_8)));
      this.clock = new MutableClock();
      this.ssh = new SshAccessService(this.roles, this.resources, this.assets, this.mapper, this.clock);
      this.asset = this.assets.create(new FortressRequests.AssetCreate("synthetic server", "Linux", "192.0.2.10", "ssh", 22, (String)null), "test");
      this.endpoint = ((BusFortressEndpoint)this.asset.getEndpoints().getFirst()).getId();
      this.ip = ((BusFortressAssetIp)this.asset.getIps().getFirst()).getId();
      this.account = this.accounts.create(new FortressRequests.AccountWrite(this.endpoint, "synthetic-user", "synthetic-password", (String)null)).getId();
      this.role = this.roles.createRole(new FortressRequests.RoleWrite("operators", true, (String)null)).getRoleId();
      this.roles.addMember(this.role, 2L);
      this.roles.addGrants(this.role, new FortressRequests.GrantWrite(this.endpoint, this.ip, List.of(this.account)));
   }

   @Test
   void terminalWorkspacePersistsUserDataAndEnforcesOwnership() {
      try (var validation = Validation.buildDefaultValidatorFactory()) {
         var service = new HostTerminalService(terminalMapper, roles, validation.getValidator());
         var json = JsonMapper.builder().build();
         service.savePreference(2L, "theme", json.readTree("{\"theme\":\"dark\"}"));
         service.savePreference(2L, "theme", json.readTree("{\"theme\":\"nord\"}"));
         Assertions.assertEquals("nord", service.preferences(2L).get("theme").path("theme").asString());
         Assertions.assertTrue(service.preferences(3L).isEmpty());
         Assertions.assertEquals(400, Assertions.assertThrows(FortressException.class,
               () -> service.savePreference(2L, "theme", json.readTree("{\"theme\":\"not-a-theme\"}"))).status());
         service.savePreference(2L, "display", json.readTree("""
               {"fontFamily":"monospace","fontSize":14,"lineHeight":1.2,"letterSpacing":0,"fontWeight":"normal",
                "fontWeightBold":"700","cursorStyle":"block","cursorBlink":false,"showStatus":true,"toolbarActions":["search"]}
               """));
         Assertions.assertEquals(1.2, service.preferences(2L).get("display").path("lineHeight").asDouble());

         var form = new SnippetWrite(" 检查 ", " 日常 ", "echo test\n");
         var snippet = service.createSnippet(2L, form);
         Assertions.assertEquals(List.of(snippet), service.snippets(2L));
         Assertions.assertEquals("echo test\n", snippet.command());
         Assertions.assertTrue(service.snippets(3L).isEmpty());
         Assertions.assertEquals(404, Assertions.assertThrows(FortressException.class,
               () -> service.updateSnippet(3L, snippet.id(), form)).status());
         Assertions.assertEquals(404, Assertions.assertThrows(FortressException.class,
               () -> service.deleteSnippet(3L, snippet.id())).status());
         var changed = service.updateSnippet(2L, snippet.id(), new SnippetWrite("查看", "日常", "pwd"));
         Assertions.assertEquals(List.of(changed), service.snippets(2L));
         service.deleteSnippet(2L, snippet.id());
         Assertions.assertTrue(service.snippets(2L).isEmpty());

         Assertions.assertThrows(FortressException.class, () -> service.addFavorite(3L, endpoint, ip));
         service.addFavorite(2L, endpoint, ip);
         service.addFavorite(2L, endpoint, ip);
         service.deleteFavorite(3L, endpoint, ip);
         Assertions.assertEquals(List.of(new Target(endpoint, ip)), service.favorites(2L));
         Assertions.assertTrue(service.favorites(3L).isEmpty());
         roles.removeMember(role, 2L);
         Assertions.assertTrue(service.favorites(2L).isEmpty());
      }
   }

   @Test
   void terminalTracksOnlyAuthorizedFavoritesAndSuccessfulConnectionsAcrossProtocols() throws Exception {
      Path sql = Path.of("..", "..", "sql");
      for (String file : List.of("V008__database_web.sql", "V010__desktop_sessions.sql")) {
         String ddl = Files.readString(sql.resolve(file)).split("INSERT INTO sys_menu", 2)[0].replace("DROP CHECK", "DROP CONSTRAINT");
         ScriptUtils.executeSqlScript(schema, new ByteArrayResource(ddl.getBytes(StandardCharsets.UTF_8)));
      }
      ScriptUtils.executeSqlScript(schema, new FileSystemResource(sql.resolve("V029__terminal_protocol_recents.sql")));
      var db = terminalTarget("mysql", 3306, "{\"database\":\"example\"}");
      var desktop = terminalTarget("vnc", 5900, null);
      try (var validation = Validation.buildDefaultValidatorFactory()) {
         var service = new HostTerminalService(terminalMapper, roles, validation.getValidator());
         Assertions.assertThrows(FortressException.class, () -> service.addFavorite(3L, desktop.endpointId(), desktop.ipId()));
         for (var target : List.of(db, desktop)) service.addFavorite(2L, target.endpointId(), target.ipId());
         Assertions.assertEquals(Set.of(db, desktop), Set.copyOf(service.favorites(2L)));
      }

      trust();
      var sshAudit = new SshAuditService(mapper, new LocalSessionRecorder(disk.toString(), 1048576L),
            new FortressAuditService(auditMapper));
      var grant = ssh.authorize(2L, endpoint, ip, account);
      String failed = UUID.randomUUID().toString(), opened = UUID.randomUUID().toString(), later = UUID.randomUUID().toString();
      String dbSession = terminalAttempt("pg_database_session", db, "mysql", 3306);
      String desktopSession = terminalAttempt("pg_desktop_session", desktop, "vnc", 5900);
      databaseMapper.closeSession(terminalAttempt("pg_database_session", db, "mysql", 3306), "FAILED", "AUTH_FAILED");
      sshAudit.create(failed, grant, "127.0.0.1", "WEB");
      sshAudit.finish(failed, true, "AUTH_FAILED", false);
      Assertions.assertTrue(terminalMapper.recent(2L).isEmpty());
      sshAudit.create(opened, grant, "127.0.0.1", "WEB");
      sshAudit.activate(opened);
      sshAudit.finish(opened, true, "TRANSPORT_ERROR", false);
      sshAudit.create(later, grant, "127.0.0.1", "WEB");
      sshAudit.activate(later);
      Assertions.assertEquals(1, databaseMapper.activateSession(dbSession));
      Assertions.assertEquals(1, desktopMapper.activateSession(desktopSession));
      desktopMapper.closeSession(desktopSession, "FAILED", "TRANSPORT_ERROR");
      var recent = terminalMapper.recent(2L);
      Assertions.assertEquals(3, recent.size());
      Assertions.assertEquals(Set.of(new Target(endpoint, ip), db, desktop), Set.copyOf(recent.stream()
            .map(row -> new Target(row.endpointId(), row.ipId())).toList()));
      Assertions.assertTrue(recent.get(0).connectedAt().compareTo(recent.get(1).connectedAt()) >= 0);
      Assertions.assertTrue(recent.get(1).connectedAt().compareTo(recent.get(2).connectedAt()) >= 0);
      roles.addMember(role, 3L);
      Assertions.assertTrue(terminalMapper.recent(3L).isEmpty());
      Assertions.assertTrue(terminalMapper.favorites(3L).isEmpty());
      roles.removeMember(role, 2L);
      Assertions.assertTrue(terminalMapper.recent(2L).isEmpty());
      Assertions.assertTrue(terminalMapper.favorites(2L).isEmpty());
   }

   private Target terminalTarget(String protocol, int port, String params) {
      var asset = assets.create(new FortressRequests.AssetCreate(protocol, "Linux", "192.0.2.11", protocol, port, null), "test");
      String endpointId = asset.getEndpoints().getFirst().getId(), ipId = asset.getIps().getFirst().getId();
      var account = accounts.create(new FortressRequests.AccountWrite(endpointId, "operator", "fixture-password", params));
      roles.addGrants(role, new FortressRequests.GrantWrite(endpointId, ipId, List.of(account.getId())));
      return new Target(endpointId, ipId);
   }

   private String terminalAttempt(String table, Target target, String protocol, int port) {
      String id = UUID.randomUUID().toString();
      jdbc.update("INSERT INTO " + table + """
            (id,user_id,endpoint_id,asset_ip_id,account_id,asset_name,host_address,port,account_name,protocol,client_ip,state)
            VALUES (?,2,?,?,'fixture-account','fixture','192.0.2.11',?,'operator',?,'127.0.0.1','CONNECTING')
            """, id, target.endpointId(), target.ipId(), port, protocol);
      return id;
   }

   @Test
   void passwordReplacementInvalidatesSshGrantAndApprovedLogin() {
      this.trust();
      this.ssh.savePolicy(this.endpoint, this.policy("DENYLIST", List.of(), true), "reviewer");
      SshModels.Grant previous = this.ssh.authorize(2L, this.endpoint, this.ip, this.account);
      SshModels.Approval a = this.ssh.requestApproval(2L, new SshModels.ApprovalRequest(this.endpoint, this.ip, this.account, "credential snapshot"));
      this.ssh.decideApproval(a.getId(), 1L, true);
      this.accounts.update(this.account, new FortressRequests.AccountWrite(this.endpoint, "synthetic-user", "Synthetic-Changed8!", (String)null));
      Assertions.assertThrows(FortressException.class, () -> this.ssh.revalidate(previous));
      Assertions.assertThrows(FortressException.class, () -> this.ssh.checkApproval(this.ssh.authorize(2L, this.endpoint, this.ip, this.account), a.getId(), true));
   }

   @AfterEach
   void cleanup() throws Exception {
      if (this.schema != null) {
         this.schema.close();
      }

   }

   private void installLoginApprovalRules() throws Exception {
      String ruleDdl=Files.readString(Path.of("..","..","sql","V013__fortress_rules_and_command_approvals.sql"));
      ScriptUtils.executeSqlScript(schema,new ByteArrayResource(ruleDdl.substring(0,ruleDdl.indexOf("CREATE TABLE IF NOT EXISTS pg_command_approval")).getBytes(StandardCharsets.UTF_8)));
      org.springframework.test.util.ReflectionTestUtils.setField(ssh,"fortressRules",rules);
   }

   @Test
   void applicantCanManuallyApproveOnlyWhenAssignedToTheOrderAndCurrentRule() throws Exception {
      installLoginApprovalRules();
      jdbc.update("INSERT INTO pg_fortress_rule_group(id,group_name,rule_type) VALUES ('self-review','Login review','SESSION_APPROVAL')");
      jdbc.update("INSERT INTO pg_fortress_rule(id,group_id,rule_name,rule_type,rule_content) VALUES ('review','self-review','Review','SESSION_APPROVAL',?)",
              "{\"auditorIds\":[1],\"timeoutMinutes\":10}");
      jdbc.update("INSERT INTO pg_fortress_role_rule_group(role_id,group_id) VALUES (?,'self-review')",role);
      var start=clock.instant();
      var request=new SshModels.ApprovalRequest(endpoint,ip,account,"self-review test",null,"once",start,start.plusSeconds(1200));
      var oldOrder=ssh.requestApproval(2L,request);
      Assertions.assertThrows(FortressException.class,()->ssh.decideApproval(oldOrder.getId(),2L,true));

      jdbc.update("UPDATE pg_fortress_rule SET rule_content=? WHERE id='review'","{\"auditorIds\":[2],\"timeoutMinutes\":10}");
      Assertions.assertThrows(FortressException.class,()->ssh.decideApproval(oldOrder.getId(),2L,false,"not assigned"));
      var ownOrder=ssh.requestApproval(2L,request);
      Assertions.assertEquals("2",ownOrder.getReviewerIds());
      Assertions.assertEquals("PENDING",ownOrder.getStatus());
      Assertions.assertTrue(ssh.approvalsForReviewer(2L,false).stream().anyMatch(order->order.getId().equals(ownOrder.getId())));
      Assertions.assertThrows(FortressException.class,()->ssh.authorizeForConnection(2L,endpoint,ip,account,null,ownOrder.getId()));
      ssh.decideApproval(ownOrder.getId(),2L,true);
      Assertions.assertEquals(2L,mapper.approval(ownOrder.getId()).getReviewerId());
      var grant=ssh.authorizeForConnection(2L,endpoint,ip,account,null,ownOrder.getId());
      ssh.checkApproval(grant,ownOrder.getId(),true);
      Assertions.assertEquals("USED",mapper.approval(ownOrder.getId()).getStatus());
   }

   @Test
   void loginApprovalsUseOnlyRolesThatGrantTheRequestedTarget() throws Exception {
      installLoginApprovalRules();
      Long roleB=roles.createRole(new FortressRequests.RoleWrite("operators-b",true,null)).getRoleId();
      roles.addMember(roleB,2L);
      for(var group:List.of("a","b")) {
         jdbc.update("INSERT INTO pg_fortress_rule_group(id,group_name,rule_type) VALUES (?,?,'SESSION_APPROVAL')",group,group);
         jdbc.update("INSERT INTO pg_fortress_rule(id,group_id,rule_name,rule_type,rule_content) VALUES (?,?,?,'SESSION_APPROVAL',?)",
                 "rule-"+group,group,group,group.equals("a")?"{\"auditorIds\":[1],\"timeoutMinutes\":25}":"{\"auditorIds\":[1,3],\"timeoutMinutes\":5}");
      }
      jdbc.update("INSERT INTO pg_fortress_role_rule_group(role_id,group_id) VALUES (?,'a'),(?,'b')",role,roleB);
      var otherAsset=assets.create(new FortressRequests.AssetCreate("another host", "Linux", "192.0.2.20", "ssh", 22, null), "test");
      var otherEndpoint=otherAsset.getEndpoints().getFirst().getId();
      roles.addGrants(roleB,new FortressRequests.GrantWrite(otherEndpoint,otherAsset.getIps().getFirst().getId(),
              List.of(accounts.create(new FortressRequests.AccountWrite(otherEndpoint,"other-user","synthetic-password",null)).getId())));
      var start=clock.instant().plusSeconds(600);
      var request=new SshModels.ApprovalRequest(endpoint,ip,null,"scheduled maintenance",null,"window",start,start.plusSeconds(7200));

      var first=ssh.requestApproval(2L,request);
      Assertions.assertEquals("1",first.getReviewerIds());
      Assertions.assertEquals(clock.instant().plusSeconds(1500),first.getExpiresAt());
      Assertions.assertFalse(ssh.visibleToReviewer(first,3L,false));
      Assertions.assertThrows(FortressException.class,()->ssh.decideApproval(first.getId(),3L,true));
      ssh.cancelApproval(first.getId(),2L);
      Assertions.assertThrows(FortressException.class,()->ssh.decideApproval(first.getId(),1L,true));

      roles.addGrants(roleB,new FortressRequests.GrantWrite(endpoint,null,List.of(account)));
      var second=ssh.requestApproval(2L,request);
      Assertions.assertEquals("1,3",second.getReviewerIds());
      Assertions.assertEquals(clock.instant().plusSeconds(300),second.getExpiresAt());
      Assertions.assertEquals(second.getId(), ssh.requestApproval(2L,request).getId());
      Assertions.assertTrue(ssh.visibleToReviewer(second,1L,false));
      Assertions.assertTrue(ssh.visibleToReviewer(second,3L,false));
      ssh.decideApproval(second.getId(),3L,true);
      Assertions.assertThrows(FortressException.class,()->ssh.decideApproval(second.getId(),1L,true));
      Assertions.assertThrows(FortressException.class,()->ssh.authorizeForConnection(2L,endpoint,ip,account,null,second.getId()));
      clock.now=start;
      var grant=ssh.authorizeForConnection(2L,endpoint,ip,account,null,second.getId());
      ssh.checkApproval(grant,second.getId(),true);
      ssh.checkApproval(grant,second.getId(),true);
      Assertions.assertEquals(2,mapper.approval(second.getId()).getUsedCount());
      clock.now=start.plusSeconds(7200);
      Assertions.assertThrows(FortressException.class,()->ssh.checkApproval(grant,second.getId(),true));
   }

   @Test void fileGrantIsOptInScopedAndAudited() {
      var id=resources.grants(role).getFirst().getId();
      Assertions.assertTrue(ssh.fileGrants(grant()).isEmpty());
      var write=new SftpPolicy.Write("/data",Set.of(Action.LIST,Action.DOWNLOAD,Action.RENAME),List.of("/data/team/private"));
      Assertions.assertEquals(1,resources.saveSftp(SftpPolicy.update(role,id,write)));
      Assertions.assertThrows(FortressException.class,()->ssh.requireSftp(grant()));
      trust();
      var g=grant();
      var p=SftpPolicy.from(ssh.fileGrants(g).getFirst());
      p.check(Action.DOWNLOAD,"/data/a");
      for(String path:List.of("/data2/a","/data/team/private/a","/data/../a","/data//a","/data/.panoragate-temp"))
         Assertions.assertThrows(FortressException.class,()->p.check(Action.DOWNLOAD,path));
      Assertions.assertThrows(FortressException.class,()->p.check(Action.RENAME,"/data/team"));
      Assertions.assertThrows(FortressException.class,()->p.check(Action.UPLOAD,"/data/a"));
      var session=UUID.randomUUID().toString();
      var service=new SshAuditService(mapper,new LocalSessionRecorder(disk.toString(),1048576L),new FortressAuditService(auditMapper));
      service.create(session,g,"127.0.0.1","WEB_SFTP"); service.activate(session);
      var event=new SftpAuditMapper.Event(); event.setSessionId(session);event.setGrantId(id);
      event.setOperation("DOWNLOAD");event.setSourcePath("/data/a");
      Assertions.assertEquals(1,files.start(event));
      event.setTransferredBytes(17L);event.setStatus("SUCCESS");
      Assertions.assertEquals(1,files.finish(event));
      Assertions.assertEquals(17L,files.events(session,Long.MAX_VALUE).getFirst().getTransferredBytes());
      service.finish(session,false,"USER_CLOSED",false);
      Assertions.assertEquals("NONE",mapper.session(session).getRecordingState());
      resources.saveSftp(SftpPolicy.update(role,id,new SftpPolicy.Write(null,null,null)));
      Assertions.assertTrue(ssh.fileGrants(g).isEmpty());
   }

   void trust() {
      this.ssh.saveHostKey(this.endpoint, new SshModels.HostKeyWrite(this.ip, "SHA256:" + "B".repeat(43)), "reviewer");
   }

   SshModels.PolicyWrite policy(String mode, List<String> rules, boolean approval) {
      return new SshModels.PolicyWrite(mode, rules, "Asia/Shanghai", "1,2,3,4,5,6,7", "00:00", "23:59", (String)null, (String)null, approval);
   }

   SshModels.Grant grant() {
      return this.ssh.authorize(2L, this.endpoint, this.ip, this.account);
   }

   @Test
   void hostTrustRecordsDoNotGateConnections() {
      Assertions.assertEquals("synthetic-user", this.grant().accountName());
      Assertions.assertThrows(FortressException.class, () -> this.ssh.authorize(1L, this.endpoint, this.ip, this.account));
      this.jdbc.update("UPDATE bus_fortress_endpoint SET override_port=2222 WHERE id=?", new Object[]{this.endpoint});
      Assertions.assertEquals(2222, this.grant().target().getPort());
      Assertions.assertThrows(FortressException.class, () -> this.ssh.saveHostKey(this.endpoint, new SshModels.HostKeyWrite(this.ip, "accept-all"), "test"));
      this.ssh.deleteHostKey(this.endpoint, this.ip);
      Assertions.assertEquals(2222, this.grant().target().getPort());
   }

   @Test
   void manualLoginRequiresItsOwnGrantAndApprovalForTheSuppliedUsername() {
      trust();
      Assertions.assertThrows(FortressException.class, () -> ssh.authorizeLogin(2L, endpoint, ip, null, "operator"));
      roles.updateGrants(role, endpoint, new FortressRequests.GrantUpdate(true, List.of(), List.of(account)));
      ssh.savePolicy(endpoint, policy("DENYLIST", List.of(), true), "reviewer");
      var original = ssh.authorizeLogin(2L, endpoint, ip, null, "operator");
      Assertions.assertThrows(FortressException.class, () -> ssh.authorize(2L, endpoint, ip, account));
      Assertions.assertThrows(FortressException.class, () -> ssh.checkApproval(original, null, false));
      var approval = ssh.requestApproval(2L, new SshModels.ApprovalRequest(endpoint, ip, null, "manual login", "operator"));
      ssh.decideApproval(approval.getId(), 1L, true);
      var otherAccount = ssh.authorizeLogin(2L, endpoint, ip, null, "other-operator");
      Assertions.assertThrows(FortressException.class, () -> ssh.checkApproval(otherAccount, approval.getId(), false));
      ssh.checkApproval(original, approval.getId(), false);
      roles.updateGrants(role, endpoint, new FortressRequests.GrantUpdate(false, List.of(), List.of()));
      roles.updateGrants(role, endpoint, new FortressRequests.GrantUpdate(true, List.of(), List.of()));
      Assertions.assertThrows(FortressException.class, () -> ssh.revalidate(original));
      var reauthorized = ssh.authorizeLogin(2L, endpoint, ip, null, "operator");
      Assertions.assertThrows(FortressException.class, () -> ssh.checkApproval(reauthorized, approval.getId(), false));
   }

   @Test
   void policyChangesInvalidateSnapshotsAndEnforceLiteralRules() {
      this.trust();
      SshModels.Grant first = this.grant();
      this.ssh.savePolicy(this.endpoint, this.policy("DENYLIST", List.of("rm -rf", "shutdown"), false), "reviewer");
      Assertions.assertThrows(FortressException.class, () -> this.ssh.revalidate(first));
      SshModels.Grant current = this.grant();
      Assertions.assertFalse(this.ssh.checkCommand(current, "sudo rm -rf /tmp/synthetic").isAllowed());
      Assertions.assertTrue(this.ssh.checkCommand(current, "echo safe").isAllowed());
      this.ssh.savePolicy(this.endpoint, this.policy("ALLOWLIST", List.of("whoami"), false), "reviewer");
      current = this.grant();
      Assertions.assertTrue(this.ssh.checkCommand(current, " whoami ").isAllowed());
      Assertions.assertFalse(this.ssh.checkCommand(current, "whoami; id").isAllowed());
      Assertions.assertThrows(FortressException.class, () -> this.ssh.savePolicy(this.endpoint, this.policy("ALLOWLIST", List.of("x\ny"), false), "reviewer"));
      this.roles.removeMember(this.role, 2L);
      var revoked = current;
      Assertions.assertThrows(FortressException.class, () -> this.ssh.checkCommand(revoked, "whoami"));
   }

   @Test
   void timezoneDateWeekdayAndMinuteWindowAreEnforced() {
      this.trust();
      this.ssh.savePolicy(this.endpoint, new SshModels.PolicyWrite("DENYLIST", List.of(), "Asia/Shanghai", "4", "16:00", "16:00", "2026-11-12", "2026-11-12", false), "test");
      this.grant();
      this.clock.now = this.clock.now.plusSeconds(60L);
      Assertions.assertThrows(FortressException.class, this::grant);
      Assertions.assertThrows(FortressException.class, () -> this.ssh.savePolicy(this.endpoint, new SshModels.PolicyWrite("DENYLIST", List.of(), "bad-zone", "4", "00:00", "23:59", (String)null, (String)null, false), "test"));
      Assertions.assertThrows(FortressException.class, () -> this.ssh.savePolicy(this.endpoint, new SshModels.PolicyWrite("DENYLIST", List.of(), "UTC", "4", "20:00", "08:00", (String)null, (String)null, false), "test"));
   }

   @Test
   void loginApprovalReasonIsOptionalButLimitedTo500Characters() {
      ssh.savePolicy(endpoint,policy("DENYLIST",List.of(),true),"reviewer");
      try (var factory=Validation.buildDefaultValidatorFactory()) {
         var validator=factory.getValidator();
         for (String reason : java.util.Arrays.asList(null,"","  "," maintenance ")) {
            var request=new SshModels.ApprovalRequest(endpoint,ip,account,reason);
            Assertions.assertTrue(validator.validate(request).isEmpty());
            Assertions.assertEquals(reason==null?"":reason.trim(),ssh.requestApproval(2L,request).getReason());
         }
         var tooLong=new SshModels.ApprovalRequest(endpoint,ip,account,"x".repeat(501));
         Assertions.assertTrue(validator.validate(tooLong).stream().anyMatch(error->error.getPropertyPath().toString().equals("reason")));
      }
   }

   @Test
   void cancellationDistinguishesTimeoutFromOwnershipAndPriorDecisions() {
      ssh.savePolicy(endpoint,policy("DENYLIST",List.of(),true),"reviewer");
      var request=new SshModels.ApprovalRequest(endpoint,ip,account,"cancellation test");
      var waiting=ssh.requestApproval(2L,request);
      Assertions.assertEquals(404,Assertions.assertThrows(FortressException.class,()->ssh.cancelApproval(waiting.getId(),3L)).status());
      ssh.cancelApproval(waiting.getId(),2L);
      Assertions.assertNotNull(mapper.approval(waiting.getId()).getCancelledAt());
      Assertions.assertTrue(Assertions.assertThrows(FortressException.class,()->ssh.cancelApproval(waiting.getId(),2L)).getMessage().contains("已撤销"));

      var processed=ssh.requestApproval(2L,request);
      ssh.decideApproval(processed.getId(),1L,true);
      Assertions.assertTrue(Assertions.assertThrows(FortressException.class,()->ssh.cancelApproval(processed.getId(),2L)).getMessage().contains("已处理"));

      var timedOut=ssh.requestApproval(2L,request);
      clock.now=timedOut.getExpiresAt();
      var failure=Assertions.assertThrows(FortressException.class,()->ssh.cancelApproval(timedOut.getId(),2L));
      Assertions.assertEquals(409,failure.status());
      Assertions.assertTrue(failure.getMessage().contains("已超时"));
      Assertions.assertNull(mapper.approval(timedOut.getId()).getCancelledAt());
   }

   @Test
   void approvalBindsTupleRevisionExpiryAndRejectsUnassignedSelfReview() {
      this.trust();
      this.ssh.savePolicy(this.endpoint, this.policy("DENYLIST", List.of(), true), "test");
      SshModels.Grant g = this.grant();
      Assertions.assertThrows(FortressException.class, () -> this.ssh.checkApproval(g, (String)null, false));
      SshModels.Approval a = this.ssh.requestApproval(2L, new SshModels.ApprovalRequest(this.endpoint, this.ip, this.account, "synthetic maintenance"));
      Assertions.assertThrows(FortressException.class, () -> this.ssh.decideApproval(a.getId(), 2L, true));
      this.ssh.decideApproval(a.getId(), 1L, true);
      this.ssh.checkApproval(g, a.getId(), false);
      this.ssh.checkApproval(g, a.getId(), true);
      Assertions.assertThrows(FortressException.class, () -> this.ssh.checkApproval(g, a.getId(), true));
      SshModels.Approval expired = this.ssh.requestApproval(2L, new SshModels.ApprovalRequest(this.endpoint, this.ip, this.account, "expires"));
      this.clock.now = this.clock.now.plusSeconds(600L);
      Assertions.assertThrows(FortressException.class, () -> this.ssh.decideApproval(expired.getId(), 1L, true));
      SshModels.Approval stale = this.ssh.requestApproval(2L, new SshModels.ApprovalRequest(this.endpoint, this.ip, this.account, "stale"));
      this.ssh.savePolicy(this.endpoint, this.policy("DENYLIST", List.of("denied"), true), "test");
      Assertions.assertThrows(FortressException.class, () -> this.ssh.decideApproval(stale.getId(), 1L, true));
   }

   @Test
   void twoConcurrentConnectionsCannotConsumeOneApproval() throws Exception {
      this.trust();
      this.ssh.savePolicy(this.endpoint, this.policy("DENYLIST", List.of(), true), "test");
      SshModels.Grant g = this.grant();
      SshModels.Approval a = this.ssh.requestApproval(2L, new SshModels.ApprovalRequest(this.endpoint, this.ip, this.account, "concurrent"));
      this.ssh.decideApproval(a.getId(), 1L, true);
      CountDownLatch start = new CountDownLatch(1);
      ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

      try {
         ArrayList<Future<Boolean>> calls = new ArrayList();

         for(int i = 0; i < 2; ++i) {
            calls.add(executor.submit(() -> {
               start.await();

               try {
                  this.ssh.checkApproval(g, a.getId(), true);
                  return true;
               } catch (FortressException var5) {
                  return false;
               }
            }));
         }

         start.countDown();
         int successes = 0;

         for(Future<Boolean> call : calls) {
            if ((Boolean)call.get()) {
               ++successes;
            }
         }

         Assertions.assertEquals(1, successes);
      } catch (Throwable var10) {
         if (executor != null) {
            try {
               executor.close();
            } catch (Throwable var9) {
               var10.addSuppressed(var9);
            }
         }

         throw var10;
      }

      if (executor != null) {
         executor.close();
      }

   }

   @Test
   void unifiedAuditScopesEventsAndUsesOneSequenceAcrossProtocols() {
      Assertions.assertEquals(0,this.jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE LOWER(table_name) IN ('pg_ssh_event','pg_database_event','pg_desktop_event')",Integer.class));
      this.trust();
      var audit=new FortressAuditService(this.auditMapper);
      var sshAudit=new SshAuditService(this.mapper,new LocalSessionRecorder(this.disk.toString(),1048576L),audit);
      String sessionId=UUID.randomUUID().toString();
      sshAudit.create(sessionId,this.grant(),"127.0.0.1");
      this.jdbc.execute("CREATE TABLE pg_database_session(id VARCHAR(36) PRIMARY KEY,user_id BIGINT)");
      this.jdbc.execute("CREATE TABLE pg_desktop_session(id VARCHAR(36) PRIMARY KEY,user_id BIGINT)");
      this.jdbc.update("INSERT INTO pg_database_session VALUES (?,3)",sessionId);
      this.jdbc.update("INSERT INTO pg_desktop_session VALUES (?,1)",sessionId);

      var attempt=sshAudit.sink(sessionId,2L).auditAttemptWithOffset(2L,sessionId,"ssh","pwd",150L);
      var database=audit.persist(FortressAuditService.Source.DATABASE,3L,sessionId,"mysql","select 1","",0L,null,
            FortressAuditService.Phase.ATTEMPT,null,"WEB_DATABASE","TEXT",false);
      var desktop=audit.persist(FortressAuditService.Source.DESKTOP,1L,sessionId,"rdp","CONNECTED","",0L,null,
            FortressAuditService.Phase.LIFECYCLE,null,"WEB_DESKTOP","TEXT",false);
      var result=sshAudit.sink(sessionId,2L).auditResultWithOffset(attempt.eventId(),2L,sessionId,"ssh","pwd",AuditEventOutcome.SUCCEEDED,"/",200L);
      Assertions.assertTrue(attempt.eventId()<database.eventId() && database.eventId()<desktop.eventId());
      Assertions.assertEquals(attempt.eventId(),result.eventId());
      Assertions.assertEquals("RESULT",sshAudit.events(sessionId,2L,false,attempt.eventId()).getFirst().getPhase());
      Assertions.assertEquals(2,sshAudit.events(sessionId,2L,false,0).size());
      Assertions.assertEquals(1,audit.events(FortressAuditService.Source.DATABASE,sessionId,0).size());
      Assertions.assertEquals(1,audit.events(FortressAuditService.Source.DESKTOP,sessionId,0).size());
      Assertions.assertEquals(List.of(2L,3L,1L,2L),this.jdbc.queryForList("SELECT user_id FROM pg_fortress_audit_event ORDER BY id",Long.class));
      Assertions.assertThrows(AuditPersistenceException.class,()->audit.persist(FortressAuditService.Source.DATABASE,2L,
            sessionId,"mysql","select 1","",0L,null,FortressAuditService.Phase.ATTEMPT,null,null,null,false));
   }

   @Test
   void commandAuditMergesOutputAndResultWithoutSplittingAtThePageBoundary() throws Exception {
      this.trust();
      var store=new FortressAuditService(this.auditMapper);
      var recorder=new LocalSessionRecorder(this.disk.toString(),1048576L);
      try {
         var audit=new SshAuditService(this.mapper,recorder,store);
         String sessionId=UUID.randomUUID().toString();
         audit.create(sessionId,this.grant(),"127.0.0.1");
         var sink=audit.sink(sessionId,2L);
         var attempt=sink.auditAttemptWithOffset(2L,sessionId,"SSH-CLI","cd loq",4200L,
               new AuditMetadata(AuditCommandSource.INPUT_BUFFER,AuditContentType.NONE));
         sink.auditCommandWithOffset(2L,sessionId,"SSH-OUT","cd loq","cd loq\bg\n",4230L,attempt.eventId(),
               new AuditMetadata(AuditCommandSource.INPUT_BUFFER,AuditContentType.INPUT_ECHO));
         sink.auditCommandWithOffset(2L,sessionId,"SSH-OUT","cd log","first chunk\n",4250L,attempt.eventId(),
               new AuditMetadata(AuditCommandSource.SHELL_REPORT,AuditContentType.COMMAND_OUTPUT));
         sink.auditCommandWithOffset(2L,sessionId,"SSH-OUT","","unrelated legacy output\n",4260L,attempt.eventId(),
               new AuditMetadata(AuditCommandSource.UNKNOWN,AuditContentType.UNCLASSIFIED));
         sink.auditResultWithOffset(attempt.eventId(),2L,sessionId,"SSH-OUT","cd log",AuditEventOutcome.SUCCEEDED,"last chunk\n",4300L,
               new AuditMetadata(AuditCommandSource.SHELL_REPORT,AuditContentType.COMMAND_OUTPUT));
         for(int submission=0;submission<20;submission++) {
            var repeated=sink.auditAttemptWithOffset(2L,sessionId,"SSH-CLI","ll",4400L+submission);
            if(submission==19) {
               sink.auditCommandWithOffset(2L,sessionId,"SSH-OUT","ll","root@test-host:/$ ll\r\n\r",4450L,repeated.eventId(),
                     new AuditMetadata(AuditCommandSource.INPUT_BUFFER,AuditContentType.INPUT_ECHO));
               sink.auditResultWithOffset(repeated.eventId(),2L,sessionId,"SSH-OUT","ll",AuditEventOutcome.SUCCEEDED,"total 92\r\ndrwxr-xr-x  24 root root  4096 Sep  4 14:02 ./\r\n",4500L+submission);
            } else {
               sink.auditResultWithOffset(repeated.eventId(),2L,sessionId,"SSH-OUT","ll",AuditEventOutcome.SUCCEEDED,"same output\n",4500L+submission);
            }
         }
         sink.auditCommand(2L,sessionId,"SSH-CLI-BLOCKED","BLOCKED","rule did not allow the command");

         var page=audit.commands(sessionId,2L,false,0L);
         var merged=page.items().getFirst();
         Assertions.assertTrue(page.hasMore());
         Assertions.assertEquals(20,page.items().size());
         Assertions.assertEquals(Long.toString(attempt.eventId()),merged.id());
         Assertions.assertEquals("cd log",merged.commandText());
         Assertions.assertEquals("cd loq\bg\nfirst chunk\nlast chunk\n",merged.replyText());
         Assertions.assertEquals("SUCCEEDED",merged.outcome());
         Assertions.assertEquals("RESULT",merged.phase());
         Assertions.assertEquals(4200L,merged.timeOffset());
         Assertions.assertTrue(audit.events(sessionId,2L,false,0L).stream().anyMatch(event->event.getReplyText().contains("cd loq\b")));
         Assertions.assertEquals("same output\n",page.items().getLast().replyText());

         var next=audit.commands(sessionId,2L,false,Long.parseLong(page.items().getLast().id()));
         Assertions.assertEquals(List.of("ll","BLOCKED"),next.items().stream().map(FortressAuditService.CommandRow::commandText).toList());
         Assertions.assertEquals("root@test-host:/$ ll\r\n\rtotal 92\r\ndrwxr-xr-x  24 root root  4096 Sep  4 14:02 ./\r\n",next.items().getFirst().replyText());
         Assertions.assertFalse(next.hasMore());
         Assertions.assertThrows(FortressException.class,()->audit.commands(sessionId,3L,false,0L));
      } finally {
         recorder.close();
      }
   }

   @Test
   void durableAuditOwnershipAndHistorySurviveResourceDeletion() throws Exception {
      this.trust();
      LocalSessionRecorder recordings = new LocalSessionRecorder(this.disk.toString(), 1048576L);
      SshAuditService audit = new SshAuditService(this.mapper, recordings, new FortressAuditService(this.auditMapper));
      String id = UUID.randomUUID().toString();
      audit.create(id, this.grant(), "127.0.0.1");
      recordings.startRecording(id, "ssh", 2L, 80, 24);
      audit.activate(id);
      ProtocolAuditSink sink = audit.sink(id, 2L);
      AuditReceipt attempt = sink.auditAttemptWithOffset(2L, id, "SSH-CLI", "whoami", 1500L);
      sink.auditResultWithOffset(attempt.eventId(), 2L, id, "SSH-OUT", "whoami", AuditEventOutcome.UNKNOWN, "synthetic-user", 1900L);
      Assertions.assertThrows(FortressException.class, () -> audit.events(id, 3L, false, 0L));
      Assertions.assertEquals(2, audit.events(id, 1L, true, 0L).size());
      Assertions.assertThrows(AuditPersistenceException.class, () -> sink.auditAttempt(3L, id, "ssh", "forged"));
      recordings.recordOutput(id, "synthetic output\r\n");
      recordings.recordResize(id, 100, 40);
      recordings.stopRecording(id);
      audit.finish(id, false, "USER_CLOSED", true);
      String cast = Files.readString(audit.recording(id, 2L, false));
      Assertions.assertTrue(cast.contains("synthetic output"));
      Assertions.assertTrue(cast.contains("100x40"));
      Assertions.assertFalse(cast.contains("synthetic-password"));
      Assertions.assertThrows(FortressException.class, () -> audit.recording(id, 3L, false));
      this.assets.delete(this.asset.getId());
      Assertions.assertEquals(2, audit.events(id, 2L, false, 0L).size());
      Assertions.assertEquals("UNKNOWN", audit.events(id, 2L, false, attempt.eventId()).getFirst().getOutcome());
   }

   @Test
   void recorderFailsOnTraversalDiskLimitAndNeverStoresRawKeystrokes() throws Exception {
      LocalSessionRecorder recorder = new LocalSessionRecorder(this.disk.toString(), 1048576L);
      String id = UUID.randomUUID().toString();
      Assertions.assertThrows(AuditPersistenceException.class, () -> recorder.startRecording("../bad", "ssh", 2L));
      recorder.startRecording(id, "ssh", 2L);
      Assertions.assertThrows(UnsupportedOperationException.class, () -> recorder.recordInput(id, "hidden-password"));
      Assertions.assertThrows(AuditPersistenceException.class, () -> {
         for(int i = 0; i < 100; ++i) {
            recorder.recordOutput(id, "x".repeat(30000));
         }

      });
      recorder.stopRecording(id);
      Assertions.assertFalse(Files.readString(this.disk.resolve(id + ".cast")).contains("hidden-password"));
      Assertions.assertThrows(AuditPersistenceException.class, () -> recorder.recordOutput(id, "late output"));
      Assertions.assertThrows(IllegalArgumentException.class, () -> new LocalSessionRecorder(this.disk.resolve("protected").toString(), 1048576L, this.disk.toString()));
   }

   @Test
   void failedAuditWritesThrowAndRestartMarksIncompleteSessions() {
      this.trust();
      LocalSessionRecorder recorder = new LocalSessionRecorder(this.disk.toString(), 1048576L);
      SshAuditService audit = new SshAuditService(this.mapper, recorder, new FortressAuditService(this.auditMapper));
      String id = UUID.randomUUID().toString();
      audit.create(id, this.grant(), "127.0.0.1");
      ProtocolAuditSink sink = audit.sink(id, 2L);
      this.jdbc.execute("ALTER TABLE pg_fortress_audit_event ADD CONSTRAINT reject_synthetic CHECK (command_text <> 'fail-write')");
      Assertions.assertThrows(AuditPersistenceException.class, () -> sink.auditAttempt(2L, id, "ssh", "fail-write"));
      audit.recover();
      Assertions.assertEquals("INTERRUPTED", audit.requireSession(id, 2L, false).getRecordingState());
      Assertions.assertEquals("SERVER_RESTART", audit.requireSession(id, 2L, false).getCloseReason());
   }

   @Test
   void retentionDeletesOnlyExpiredClosedRecordingsAndPreservesSqlAudit() throws Exception {
      this.trust();

      try (RecordingFixture recorder = new RecordingFixture(this.disk)) {
         SshAuditService audit = new SshAuditService(this.mapper, recorder.value, new FortressAuditService(this.auditMapper));
         String expired = UUID.randomUUID().toString();
         String active = UUID.randomUUID().toString();
         String recent = UUID.randomUUID().toString();

         for(String id : List.of(expired, active, recent)) {
            audit.create(id, this.grant(), "127.0.0.1");
            recorder.value.startRecording(id, "ssh", 2L);
            audit.activate(id);
            audit.sink(id, 2L).auditAttempt(2L, id, "SSH-CLI", "synthetic-command");
            if (!id.equals(active)) {
               recorder.value.stopRecording(id);
               audit.finish(id, false, "USER_CLOSED", true);
            }
         }

         this.jdbc.update("UPDATE pg_ssh_session SET ended_at=TIMESTAMPADD(DAY,-31,CURRENT_TIMESTAMP) WHERE id IN (?,?)", new Object[]{expired, active});
         SshStorageMaintenance disabled = new SshStorageMaintenance(this.mapper, recorder.value, 30, false, 100);
         disabled.cleanup();
         Assertions.assertEquals(List.of(expired), disabled.status().candidateSessionIds());
         Assertions.assertTrue(Files.exists(this.disk.resolve(expired + ".cast"), new LinkOption[0]));
         (new SshStorageMaintenance(this.mapper, recorder.value, 30, true, 100)).cleanup();
         Assertions.assertEquals("EXPIRED", this.mapper.session(expired).getRecordingState());
         Assertions.assertFalse(Files.exists(this.disk.resolve(expired + ".cast"), new LinkOption[0]));
         Assertions.assertEquals(1, audit.events(expired, 2L, false, 0L).size());
         Assertions.assertTrue(Files.exists(this.disk.resolve(active + ".cast"), new LinkOption[0]));
         Assertions.assertTrue(Files.exists(this.disk.resolve(recent + ".cast"), new LinkOption[0]));
         Assertions.assertThrows(FortressException.class, () -> audit.recording(expired, 2L, false));
      }

   }

   @Test
   void retentionWaitsForDownloadAndRetriesAfterSqlFinalizationFailure() throws Exception {
      this.trust();

      try (RecordingFixture recorder = new RecordingFixture(this.disk)) {
         SshAuditService audit = new SshAuditService(this.mapper, recorder.value, new FortressAuditService(this.auditMapper));
         String id = UUID.randomUUID().toString();
         audit.create(id, this.grant(), "127.0.0.1");
         recorder.value.startRecording(id, "ssh", 2L);
         recorder.value.stopRecording(id);
         audit.finish(id, false, "USER_CLOSED", true);
         this.jdbc.update("UPDATE pg_ssh_session SET ended_at=TIMESTAMPADD(DAY,-31,CURRENT_TIMESTAMP) WHERE id=?", new Object[]{id});
         SshStorageMaintenance maintenance = new SshStorageMaintenance(this.mapper, recorder.value, 30, true, 100);
         InputStream download = audit.openRecording(id, 2L, false);

         try {
            maintenance.cleanup();
            Assertions.assertEquals("EXPIRE_PENDING", this.mapper.session(id).getRecordingState());
            Assertions.assertTrue(Files.exists(this.disk.resolve(id + ".cast"), new LinkOption[0]));
            Assertions.assertTrue(download.readAllBytes().length > 0);
         } catch (Throwable var10) {
            if (download != null) {
               try {
                  download.close();
               } catch (Throwable var9) {
                  var10.addSuppressed(var9);
               }
            }

            throw var10;
         }

         if (download != null) {
            download.close();
         }

         this.jdbc.execute("ALTER TABLE pg_ssh_session ADD CONSTRAINT reject_expired CHECK(recording_state <> 'EXPIRED')");
         maintenance.cleanup();
         Assertions.assertFalse(Files.exists(this.disk.resolve(id + ".cast"), new LinkOption[0]));
         Assertions.assertEquals("EXPIRE_PENDING", this.mapper.session(id).getRecordingState());
         this.jdbc.execute("ALTER TABLE pg_ssh_session DROP CONSTRAINT reject_expired");
         maintenance.cleanup();
         Assertions.assertEquals("EXPIRED", this.mapper.session(id).getRecordingState());
         Assertions.assertTrue(maintenance.status().candidateSessionIds().isEmpty());
      }

   }

   @Test
   void invalidRetentionCannotEnableAccidentalCleanup() {
      LocalSessionRecorder recorder = new LocalSessionRecorder(this.disk.toString(), 1048576L);
      Assertions.assertThrows(IllegalArgumentException.class, () -> new SshStorageMaintenance(this.mapper, recorder, 0, true, 100));
      Assertions.assertThrows(IllegalArgumentException.class, () -> new SshStorageMaintenance(this.mapper, recorder, -1, false, 100));
      Assertions.assertThrows(IllegalArgumentException.class, () -> new SshStorageMaintenance(this.mapper, recorder, 30, true, 1001));
   }

   private static class RecordingFixture implements AutoCloseable {
      final LocalSessionRecorder value;

      RecordingFixture(Path path) {
         this.value = new LocalSessionRecorder(path.toString(), 1048576L);
      }

      public void close() {
         this.value.close();
      }
   }

   static class MutableClock extends Clock {
      Instant now = Instant.parse("2026-11-12T08:00:00Z");

      public ZoneId getZone() {
         return ZoneOffset.UTC;
      }

      public Clock withZone(ZoneId zone) {
         return this;
      }

      public Instant instant() {
         return this.now;
      }
   }
}
