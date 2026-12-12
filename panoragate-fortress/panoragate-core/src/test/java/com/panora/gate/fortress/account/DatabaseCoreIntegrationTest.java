package com.panora.gate.fortress.account;

import com.panora.gate.fortress.database.DatabaseAccessService;
import com.panora.gate.fortress.database.DatabaseAuditService;
import com.panora.gate.fortress.database.DatabaseModels;
import com.panora.gate.fortress.domain.BusFortressAsset;
import com.panora.gate.fortress.domain.BusFortressAssetIp;
import com.panora.gate.fortress.domain.BusFortressEndpoint;
import com.panora.gate.fortress.mapper.DatabaseMapper;
import com.panora.gate.fortress.mapper.FortressAccessMapper;
import com.panora.gate.fortress.model.FortressRequests;
import com.panora.gate.fortress.service.FortressAccessService;
import com.panora.gate.fortress.service.FortressAssetService;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.mapper.FortressAuditMapper;
import com.panora.gate.fortress.service.FortressAuditService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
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

@SpringJUnitConfig({FortressCoreIntegrationTest.Config.class})
class DatabaseCoreIntegrationTest {
   @Autowired
   DataSource source;
   @Autowired
   FortressAssetService assets;
   @Autowired
   FortressAccountService accounts;
   @Autowired
   FortressAccessService roles;
   @Autowired
   FortressAccessMapper resources;
   @Autowired
   DatabaseMapper mapper;
   @Autowired
   FortressAuditMapper auditMapper;
   JdbcTemplate jdbc;
   Connection schema;
   DatabaseAccessService access;
   BusFortressAsset asset;
   String endpoint;
   String ip;
   String account;
   Long role;
   Clock clock;

   DatabaseCoreIntegrationTest() {
      this.clock = Clock.fixed(Instant.parse("2026-11-13T08:00:00Z"), ZoneOffset.UTC);
   }

   @BeforeEach
   void setup() throws Exception {
      this.jdbc = new JdbcTemplate(this.source);
      this.jdbc.execute("DROP ALL OBJECTS");
      this.jdbc.execute("CREATE TABLE sys_user(user_id BIGINT PRIMARY KEY,user_name VARCHAR(64),nick_name VARCHAR(64),status CHAR(1),del_flag CHAR(1))");
      this.jdbc.execute("INSERT INTO sys_user VALUES(1,'reviewer','reviewer','0','0'),(2,'operator','operator','0','0'),(3,'other','other','0','0')");
      this.schema = this.source.getConnection();
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V002__fortress_resources.sql")));
      HostManagementSchema.apply(this.schema);
      String ddl = Files.readString(Path.of("..", "..", "sql", "V008__database_web.sql")).split("INSERT INTO sys_menu")[0].replace(" CHECK(status IN ('PENDING','APPROVED','REJECTED','USED')),", "");
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(ddl.getBytes(StandardCharsets.UTF_8)));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V004__ssh_sessions.sql")));
      ScriptUtils.executeSqlScript(this.schema, new FileSystemResource(Path.of("..", "..", "sql", "V023__unified_session_audit.sql")));
      ddl = Files.readString(Path.of("..", "..", "sql", "V009__ssh_approval_target_version.sql"));
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(ddl.getBytes(StandardCharsets.UTF_8)));
      this.jdbc.execute("ALTER TABLE pg_database_approval ADD reviewer_ids VARCHAR(512)");
      String approvalDdl=Files.readString(Path.of("..","..","sql","V028__fortress_approval_windows.sql")).lines()
            .filter(line -> line.startsWith("ALTER TABLE pg_database_approval ")).collect(java.util.stream.Collectors.joining("\n"));
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(approvalDdl.getBytes(StandardCharsets.UTF_8)));
      String recentDdl=Files.readString(Path.of("..","..","sql","V029__terminal_protocol_recents.sql")).lines()
            .filter(line -> line.contains("pg_database_session ")).collect(java.util.stream.Collectors.joining("\n"));
      ScriptUtils.executeSqlScript(this.schema, new ByteArrayResource(recentDdl.getBytes(StandardCharsets.UTF_8)));
      this.access = new DatabaseAccessService(this.roles, this.resources, this.assets, this.mapper, this.clock);
      this.asset = this.assets.create(new FortressRequests.AssetCreate("database", "Database", "192.0.2.10", "mysql", 3306, (String)null), "test");
      this.endpoint = ((BusFortressEndpoint)this.asset.getEndpoints().getFirst()).getId();
      this.ip = ((BusFortressAssetIp)this.asset.getIps().getFirst()).getId();
      this.account = this.accounts.create(new FortressRequests.AccountWrite(this.endpoint, "operator", "synthetic-database-secret", "{\"database\":\"example\"}")).getId();
      this.role = this.roles.createRole(new FortressRequests.RoleWrite("db-operators", true, (String)null)).getRoleId();
      this.roles.addMember(this.role, 2L);
      this.roles.addGrants(this.role, new FortressRequests.GrantWrite(this.endpoint, this.ip, List.of(this.account)));
   }

   @AfterEach
   void closeSchema() throws Exception {
      if (this.schema != null) {
         this.schema.close();
      }

   }

   DatabaseModels.Grant grant() {
      return this.access.authorize(2L, this.endpoint, this.ip, this.account);
   }

   DatabaseModels.PolicyWrite policy(boolean approval) {
      return new DatabaseModels.PolicyWrite("ALLOWLIST", List.of("select 1"), "Asia/Shanghai", "1,2,3,4,5,6,7", "00:00", "23:59", (String)null, (String)null, approval);
   }

   @Test
   void grantsAreExactAndRevokedByCredentialsRolesPortsAndPolicy() {
      DatabaseModels.Grant g = this.grant();
      Assertions.assertThrows(FortressException.class, () -> this.access.authorize(1L, this.endpoint, this.ip, this.account));
      this.accounts.update(this.account, new FortressRequests.AccountWrite(this.endpoint, "operator", "changed-database-secret", (String)null));
      Assertions.assertThrows(FortressException.class, () -> this.access.revalidate(g));
      DatabaseModels.Grant changed = this.grant();
      this.jdbc.update("UPDATE bus_fortress_endpoint SET override_port=3307 WHERE id=?", new Object[]{this.endpoint});
      Assertions.assertThrows(FortressException.class, () -> this.access.revalidate(changed));
      DatabaseModels.Grant moved = this.grant();
      this.access.savePolicy(this.endpoint, this.policy(false), "reviewer");
      Assertions.assertThrows(FortressException.class, () -> this.access.revalidate(moved));
      DatabaseModels.Grant ruled = this.grant();
      Assertions.assertTrue(this.access.checkCommand(ruled, " select 1 ").isAllowed());
      Assertions.assertFalse(this.access.checkCommand(ruled, "select 2").isAllowed());
      this.roles.removeMember(this.role, 2L);
      Assertions.assertThrows(FortressException.class, () -> this.access.revalidate(ruled));
   }

   @Test
   void approvalsRejectUnassignedSelfReviewReplayAndReuseAfterTargetChanges() {
      this.access.savePolicy(this.endpoint, this.policy(true), "test");
      DatabaseModels.Approval a = this.access.requestApproval(2L, new DatabaseModels.ApprovalRequest(this.endpoint, this.ip, this.account, null));
      Assertions.assertEquals("",a.getReason());
      Assertions.assertThrows(FortressException.class, () -> this.access.decideApproval(a.getId(), 2L, true));
      this.access.decideApproval(a.getId(), 1L, true);
      this.access.checkApproval(this.grant(), a.getId(), true);
      Assertions.assertThrows(FortressException.class, () -> this.access.checkApproval(this.grant(), a.getId(), true));
      DatabaseModels.Approval stale = this.access.requestApproval(2L, new DatabaseModels.ApprovalRequest(this.endpoint, this.ip, this.account, "stale"));
      this.access.decideApproval(stale.getId(), 1L, true);
      this.jdbc.update("UPDATE bus_fortress_endpoint SET override_port=3308 WHERE id=?", new Object[]{this.endpoint});
      Assertions.assertThrows(FortressException.class, () -> this.access.checkApproval(this.grant(), stale.getId(), true));
   }

   @Test
   void oneApprovalCannotBeConsumedByConcurrentConnections() throws Exception {
      this.access.savePolicy(this.endpoint, this.policy(true), "test");
      DatabaseModels.Approval a = this.access.requestApproval(2L, new DatabaseModels.ApprovalRequest(this.endpoint, this.ip, this.account, "concurrent"));
      this.access.decideApproval(a.getId(), 1L, true);
      DatabaseModels.Grant g = this.grant();
      CountDownLatch start = new CountDownLatch(1);
      ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

      try {
         ArrayList<Future<Boolean>> calls = new ArrayList();

         for(int i = 0; i < 2; ++i) {
            calls.add(pool.submit(() -> {
               start.await();

               try {
                  this.access.checkApproval(g, a.getId(), true);
                  return true;
               } catch (FortressException var5) {
                  return false;
               }
            }));
         }

         start.countDown();
         int successes = 0;

         for(Future<Boolean> f : calls) {
            if ((Boolean)f.get()) {
               ++successes;
            }
         }

         Assertions.assertEquals(1, successes);
      } catch (Throwable var10) {
         if (pool != null) {
            try {
               pool.close();
            } catch (Throwable var9) {
               var10.addSuppressed(var9);
            }
         }

         throw var10;
      }

      if (pool != null) {
         pool.close();
      }

   }

   @Test
   void loginWindowAndExpiryAreAppliedInConfiguredTimezone() {
      this.access.savePolicy(this.endpoint, new DatabaseModels.PolicyWrite("DENYLIST", List.of(), "Asia/Shanghai", "5", "16:00", "16:00", "2026-11-13", "2026-11-13", true), "test");
      DatabaseModels.Approval a = this.access.requestApproval(2L, new DatabaseModels.ApprovalRequest(this.endpoint, this.ip, this.account, "expires"));
      this.grant();
      DatabaseAccessService later = new DatabaseAccessService(this.roles, this.resources, this.assets, this.mapper, Clock.offset(this.clock, Duration.ofMinutes(10L)));
      Assertions.assertThrows(FortressException.class, () -> later.authorize(2L, this.endpoint, this.ip, this.account));
      Assertions.assertThrows(FortressException.class, () -> later.decideApproval(a.getId(), 1L, true));
   }

   @Test
   void replayUsesOnlyFinishedSessionsAndKeepsBoundedOrderedAuditSnapshots() {
      var audit=new DatabaseAuditService(this.mapper,new FortressAuditService(this.auditMapper));
      String id=UUID.randomUUID().toString();
      audit.create(id,this.grant(),"127.0.0.1");
      audit.activate(id);
      Assertions.assertEquals(409,Assertions.assertThrows(FortressException.class,() -> audit.replay(id,2L,false)).status());
      long attempt=audit.attempt(id,"mysql","select 1");
      audit.result(id,"mysql","select 1",attempt,"SUCCEEDED","1",false);
      jdbc.update("UPDATE pg_fortress_audit_event SET created_at=TIMESTAMP '2026-11-13 08:00:00' WHERE id=?",attempt);
      jdbc.update("UPDATE pg_fortress_audit_event SET created_at=TIMESTAMP '2026-11-13 08:00:02' WHERE attempt_id=?",attempt);
      for(int i=0;i<34;i++)audit.blocked(id,"mysql","deny-"+i,"x".repeat(32768));
      audit.finish(id,true,"CONNECT_FAILED");
      Assertions.assertEquals(403,Assertions.assertThrows(FortressException.class,() -> audit.replay(id,3L,false)).status());
      var replay=audit.replay(id,3L,true);
      Assertions.assertEquals("mysql",replay.protocol());
      Assertions.assertEquals("FAILED",replay.state());
      Assertions.assertTrue(replay.limited());
      Assertions.assertEquals(33,replay.events().size());
      var first=replay.events().getFirst();
      var result=replay.events().get(1);
      Assertions.assertEquals("select 1",first.commandText());
      Assertions.assertEquals(first.id(),result.attemptId());
      Assertions.assertNull(result.commandText());
      Assertions.assertEquals(2000,result.offsetMillis());
      Assertions.assertEquals("deny-30",replay.events().getLast().commandText());
      String emptyId=UUID.randomUUID().toString();
      audit.create(emptyId,this.grant(),"127.0.0.1");
      audit.finish(emptyId,true,"CONNECT_FAILED");
      Assertions.assertEquals(404,Assertions.assertThrows(FortressException.class,() -> audit.replay(emptyId,2L,false)).status());
   }

   @Test
   void databaseAuditRemainsReadableAfterResourceDeletionAndRecoversIncompleteSessions() {
      DatabaseAuditService audit = new DatabaseAuditService(this.mapper, new FortressAuditService(this.auditMapper));
      String id = UUID.randomUUID().toString();
      audit.create(id, this.grant(), "127.0.0.1");
      audit.activate(id);
      long attempt = audit.attempt(id, "mysql", "select 1");
      audit.result(id, "mysql", "select 1", attempt, "SUCCEEDED", "1", false);
      Assertions.assertThrows(FortressException.class, () -> audit.events(id, 3L, false, 0L));
      Assertions.assertEquals(attempt, audit.events(id, 2L, false, 0L).getLast().getAttemptId());
      audit.recover();
      Assertions.assertEquals("SERVER_RESTART", audit.requireSession(id, 2L, false).getCloseReason());
      this.assets.delete(this.asset.getId());
      Assertions.assertEquals(2, audit.events(id, 1L, true, 0L).size());
   }
}
