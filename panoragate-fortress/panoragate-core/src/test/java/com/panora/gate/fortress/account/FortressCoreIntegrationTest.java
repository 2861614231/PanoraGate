package com.panora.gate.fortress.account;

import com.panora.gate.fortress.config.FortressCoreConfiguration;
import com.panora.gate.fortress.domain.BusFortressAccount;
import com.panora.gate.fortress.domain.BusFortressAsset;
import com.panora.gate.fortress.domain.BusFortressAssetIp;
import com.panora.gate.fortress.domain.BusFortressEndpoint;
import com.panora.gate.fortress.dto.FortressAccountView;
import com.panora.gate.fortress.mapper.FortressAccessMapper;
import com.panora.gate.fortress.mapper.FortressAccountMapper;
import com.panora.gate.fortress.mapper.FortressRuleMapper;
import com.panora.gate.fortress.model.FortressRequests;
import com.panora.gate.fortress.model.ResourceGrant;
import com.panora.gate.fortress.rules.FortressRuleService;
import com.panora.gate.fortress.rules.RuleModels.Binding;
import com.panora.gate.fortress.rules.RuleModels.GroupWrite;
import com.panora.gate.fortress.rules.RuleModels.Rule;
import com.panora.gate.fortress.rules.RuleModels.RuleWrite;
import com.panora.gate.fortress.service.FortressAccessService;
import com.panora.gate.fortress.service.FortressAssetService;
import com.panora.gate.fortress.service.FortressException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.json.JsonMapper;

@SpringJUnitConfig(FortressCoreIntegrationTest.Config.class)
class FortressCoreIntegrationTest {
   static final String TEST_KEY;
   @Autowired
   DataSource dataSource;
   @Autowired
   FortressAssetService assets;
   @Autowired
   FortressAccountService accounts;
   @Autowired
   FortressAccessService access;
   @Autowired
   FortressAccountMapper accountMapper;
   @Autowired
   FortressAccessMapper accessMapper;
   @Autowired
   FortressRuleMapper ruleMapper;
   @Autowired
   FortressRuleService ruleService;
   @Autowired
   AccountCrypto crypto;
   @Autowired
   AccountParamJsonCodec codec;
   @Autowired
   AccountParamSchemaRegistry schemas;
   JdbcTemplate jdbc;
   Connection schemaConnection;

   @BeforeEach
   void schema() throws Exception {
      this.jdbc = new JdbcTemplate(this.dataSource);
      this.jdbc.execute("DROP ALL OBJECTS");
      this.jdbc.execute("CREATE TABLE sys_user(user_id BIGINT PRIMARY KEY,user_name VARCHAR(64),nick_name VARCHAR(64),status CHAR(1),del_flag CHAR(1))");
      this.jdbc.execute("INSERT INTO sys_user VALUES(1,'admin','\u7ba1\u7406\u5458','0','0'),(2,'operator','\u8fd0\u7ef4\u5458','0','0'),(3,'other','\u5176\u4ed6\u7528\u6237','0','0')");
      this.schemaConnection = this.dataSource.getConnection();
      ScriptUtils.executeSqlScript(this.schemaConnection, new FileSystemResource(Path.of("..", "..", "sql", "V002__fortress_resources.sql")));
      HostManagementSchema.apply(this.schemaConnection);
      ScriptUtils.executeSqlScript(this.schemaConnection, new FileSystemResource(Path.of("..", "..", "sql", "V004__ssh_sessions.sql")));
      String phase7 = Files.readString(Path.of("..", "..", "sql", "V009__ssh_approval_target_version.sql"));
      ScriptUtils.executeSqlScript(this.schemaConnection, new ByteArrayResource(phase7.getBytes(StandardCharsets.UTF_8)));
   }

   @AfterEach
   void releaseSchemaConnection() throws Exception {
      if (this.schemaConnection != null) {
         this.schemaConnection.close();
      }

   }

   @Test
   void registeredDatabaseProtocolCanCreateAssetAndUseItsAccountSchema() throws Exception {
      String migration=Files.readString(Path.of("..","..","sql","V024__protocol_plugin_registration.sql"));
      ScriptUtils.executeSqlScript(schemaConnection,new ByteArrayResource(migration.replace("DROP CHECK","DROP CONSTRAINT").getBytes(StandardCharsets.UTF_8)));
      var asset=assets.create(new FortressRequests.AssetCreate("plugin asset","Database","192.0.2.55","test-jdbc",1234,null),"test");
      Assertions.assertEquals("test-jdbc",asset.getEndpoints().getFirst().getProtocol());
      Assertions.assertNotNull(schemas.schemaFor("test-jdbc").field("database"));
      Assertions.assertThrows(FortressException.class,()->assets.create(
            new FortressRequests.AssetCreate("missing plugin","Database","192.0.2.56","missing-jdbc",1234,null),"test"));
   }

   @Test
   void mixedRuleGroupsKeepLegacyBindingsAndStoreEachRuleType() throws Exception {
      String legacySchema = Files.readString(Path.of("..", "..", "sql", "V013__fortress_rules_and_command_approvals.sql"));
      ScriptUtils.executeSqlScript(schemaConnection, new ByteArrayResource(
              legacySchema.substring(0, legacySchema.indexOf("CREATE TABLE IF NOT EXISTS pg_command_approval")).getBytes(StandardCharsets.UTF_8)));
      Long roleId = access.createRole(new FortressRequests.RoleWrite("rule-operators", true, null)).getRoleId();
      access.addMember(roleId, 2L);
      String blacklist = "{\"matchMode\":\"prefix\",\"patterns\":[\"legacy-example\"]}";
      jdbc.update("INSERT INTO pg_fortress_rule_group(id, group_name, rule_type) VALUES ('legacy', 'Legacy group', 'COMMAND_BLACKLIST')");
      jdbc.update("INSERT INTO pg_fortress_rule(id, group_id, rule_name, rule_type, rule_content) VALUES ('legacy-rule', 'legacy', 'Legacy rule', 'COMMAND_BLACKLIST', ?)", blacklist);
      jdbc.update("INSERT INTO pg_fortress_role_rule_group(role_id, group_id) VALUES (?, 'legacy')", roleId);

      String migration = Files.readString(Path.of("..", "..", "sql", "V022__untyped_rule_groups.sql"));
      String h2Migration = migration.replaceAll(",\\s*DROP ", ";\nALTER TABLE pg_fortress_rule_group DROP ");
      ScriptUtils.executeSqlScript(schemaConnection, new ByteArrayResource(h2Migration.getBytes(StandardCharsets.UTF_8)));
      Assertions.assertEquals("legacy", ruleService.bindings(roleId).getFirst().getGroupId());
      Assertions.assertEquals("COMMAND_BLACKLIST", ruleService.rules("legacy").getFirst().getRuleType());

      String mixedId = ruleService.createGroup(new GroupWrite("Mixed rules", true, 0, null), "test").getId();
      Assertions.assertTrue(ruleService.rules(mixedId).isEmpty());
      Assertions.assertThrows(FortressException.class, () -> ruleService.addBindings(roleId, List.of(mixedId)));
      ruleService.createRule(mixedId, new RuleWrite("Password strength", "PASS", "{\"minLength\":8}", true, 0));
      ruleService.createRule(mixedId, new RuleWrite("Mixed blacklist", "COMMAND_BLACKLIST", "{\"matchMode\":\"prefix\",\"patterns\":[\"mixed-example\"]}", true, 1));
      ruleService.createRule(mixedId, new RuleWrite("Inactive schedule", "CYCLE", "{\"weekDays\":[1]}", false, 2));
      Assertions.assertEquals(List.of("PASS", "COMMAND_BLACKLIST", "CYCLE"),
              ruleService.rules(mixedId).stream().map(Rule::getRuleType).toList());
      var mixedGroup = ruleService.groups().stream().filter(group -> mixedId.equals(group.getId())).findFirst().orElseThrow();
      Assertions.assertEquals(3, mixedGroup.getRuleCount());
      Assertions.assertEquals(2, mixedGroup.getEnabledRuleCount());

      ruleService.addBindings(roleId, List.of("legacy", mixedId, mixedId));
      Assertions.assertEquals(List.of("legacy", mixedId), ruleService.bindings(roleId).stream().map(Binding::getGroupId).toList());
      Assertions.assertNotNull(ruleService.passwordViolation(2L, "short"));
      Assertions.assertEquals("Legacy rule", ruleService.checkCommand(2L, "ssh", "legacy-example").getRuleName());
      Assertions.assertEquals("Mixed blacklist", ruleService.checkCommand(2L, "ssh", "mixed-example").getRuleName());
   }

   BusFortressAsset asset(String name, String address, String protocol, int port) {
      return this.assets.create(new FortressRequests.AssetCreate(name, "Linux", address, protocol, port, (String)null), "test");
   }

   String endpoint(BusFortressAsset asset) {
      return ((BusFortressEndpoint)asset.getEndpoints().getFirst()).getId();
   }

   String ip(BusFortressAsset asset) {
      return ((BusFortressAssetIp)asset.getIps().getFirst()).getId();
   }

   String account(BusFortressAsset asset, String name) {
      return this.accounts.create(new FortressRequests.AccountWrite(this.endpoint(asset), name, "synthetic-password", (String)null)).getId();
   }

   Long role(Long userId, BusFortressAsset asset, String ipId, String accountId) {
      Long id = this.access.createRole(new FortressRequests.RoleWrite(UUID.randomUUID().toString(), true, (String)null)).getRoleId();
      this.access.addMember(id, userId);
      this.access.addGrants(id, new FortressRequests.GrantWrite(this.endpoint(asset), ipId, List.of(accountId)));
      return id;
   }

   @Test
   void accountAssetLocatorPagesByNameIpAndDescendantGroupWithoutHidingDisabledAssets() {
      var parent=assets.createHostGroup(new FortressRequests.GroupCreate("Production",null));
      var child=assets.createHostGroup(new FortressRequests.GroupCreate("Database",parent.id()));
      var alpha=asset("Alpha", "192.0.2.10", "ssh",22);
      var beta=asset("Beta", "192.0.2.20", "ssh",22);
      var outside=asset("Other", "192.0.2.30", "ssh",22);
      jdbc.update("UPDATE bus_fortress_asset SET asset_group_id=?,system_type=? WHERE id=?",parent.id(),"linux",alpha.getId());
      jdbc.update("UPDATE bus_fortress_asset SET enabled=0,asset_group_id=? WHERE id=?",child.id(),beta.getId());
      jdbc.update("UPDATE bus_fortress_asset_ip SET enabled=0 WHERE id=?",ip(beta));
      var first=assets.accountAssets("",parent.id(),null,1,1);
      var second=assets.accountAssets("",parent.id(),null,2,1);
      Assertions.assertEquals(2,first.total());
      Assertions.assertEquals(alpha.getId(),first.items().getFirst().id());
      Assertions.assertEquals("linux",first.items().getFirst().systemType());
      Assertions.assertEquals(beta.getId(),second.items().getFirst().id());
      Assertions.assertFalse(second.items().getFirst().enabled());
      Assertions.assertEquals("Database",second.items().getFirst().assetGroupName());
      Assertions.assertEquals(List.of("192.0.2.20"),second.items().getFirst().addresses());
      Assertions.assertEquals(1,first.enabledCount());
      Assertions.assertEquals(1,first.disabledCount());
      var enabled=assets.accountAssets("",parent.id(),true,1,30);
      Assertions.assertEquals(1,enabled.total());
      Assertions.assertEquals(List.of(alpha.getId()),enabled.items().stream().map(FortressAssetService.AccountAsset::id).toList());
      var disabled=assets.accountAssets("192.0.2.20",parent.id(),false,1,30);
      Assertions.assertEquals(0,disabled.enabledCount());
      Assertions.assertEquals(1,disabled.disabledCount());
      Assertions.assertEquals(beta.getId(),disabled.items().getFirst().id());
      Assertions.assertTrue(assets.accountAssets("192.0.2.20",parent.id(),true,1,30).items().isEmpty());
      Assertions.assertEquals(beta.getId(),assets.accountAssets("192.0.2.20", "",null,1,30).items().getFirst().id());
      Assertions.assertEquals(alpha.getId(),assets.accountAssets("  ALPHA  ", "",null,1,30).items().getFirst().id());
      Assertions.assertEquals(outside.getId(),assets.accountAssets("","ungrouped",null,1,30).items().getFirst().id());
      Assertions.assertTrue(assets.accountAssets("%","",null,1,30).items().isEmpty());
      Assertions.assertEquals(List.of(alpha.getId()),assets.grantCandidates("","",parent.id(),1,30).items().stream().map(FortressAssetService.GrantCandidate::id).toList());
   }

   @Test
   void accountDirectoryListsOnlyTheSelectedAssetsAccountsAcrossEndpoints() {
      var host=asset("Selected host","192.0.2.10","ssh",22);
      var other=asset("Other host","192.0.2.20","ssh",22);
      var endpoint=assets.addEndpoint(host.getId(),new FortressRequests.EndpointWrite("Secondary SSH","ssh",2222,ip(host),true));
      var stored=account(host,"operator");
      var manual=accounts.create(new FortressRequests.AccountWrite(endpoint.getId(),"operator",null,null)).getId();
      var unrelated=account(other,"unrelated");
      var items=accounts.listForAsset(host.getId());
      Assertions.assertEquals(2,items.size());
      Assertions.assertTrue(items.stream().anyMatch(row->row.getId().equals(stored) && row.isPasswordConfigured()));
      Assertions.assertTrue(items.stream().anyMatch(row->row.getId().equals(manual) && row.getFortressEndpointId().equals(endpoint.getId()) && !row.isPasswordConfigured()));
      Assertions.assertFalse(items.stream().anyMatch(row->row.getId().equals(unrelated)));
   }

   @Test
   void authorizedTerminalTargetsIncludeTheirHostGroup() {
      var host=asset("grouped server","192.0.2.44","ssh",22);
      var group=assets.createHostGroup(new FortressRequests.GroupCreate("Terminal test group",null));
      jdbc.update("UPDATE bus_fortress_asset SET asset_group_id=? WHERE id=?",group.id(),host.getId());
      role(2L,host,ip(host),account(host,"operator"));

      var target=access.listAuthorizedEndpoints(2L).getFirst();
      Assertions.assertEquals(group.id(),target.getAssetGroupId());
      Assertions.assertEquals(group.groupName(),target.getAssetGroupName());
      Assertions.assertTrue(access.listAuthorizedEndpoints(3L).isEmpty());
   }

   @Test
   void updatingProtocolsKeepsExistingEndpointAccountsAndGrants() {
      var host = asset("server", "192.0.2.10", "ssh", 22);
      String endpointId = endpoint(host);
      String ipId = ip(host);
      String accountId = account(host, "operator");
      role(2L, host, ipId, accountId);
      var secondSsh = assets.addEndpoint(host.getId(), new FortressRequests.EndpointWrite("secondary", "ssh", 2223, ipId, true));

      assets.update(host.getId(), new FortressRequests.AssetUpdate("server", "Linux", true, "", null, null,
            List.of(new FortressRequests.InitialEndpoint("ssh", 2222), new FortressRequests.InitialEndpoint("redis", 6379))), "test");

      Assertions.assertEquals(2222, assets.requireEndpoint(endpointId).getSourcePort());
      Assertions.assertEquals(2223, assets.requireEndpoint(secondSsh.getId()).getSourcePort());
      Assertions.assertEquals(3, assets.detail(host.getId()).getEndpoints().size());
      Assertions.assertEquals(accountId, accounts.list(endpointId).getFirst().getId());
      Assertions.assertEquals(2222, access.resolve(2L, endpointId, ipId).getPort());
   }

   @Test
   void replacingPrimaryIpDoesNotCarryOverAccessGrants() {
      var host = asset("server", "192.0.2.10", "ssh", 22);
      var accountId = account(host, "operator");
      role(2L, host, ip(host), accountId);

      assets.update(host.getId(), new FortressRequests.AssetUpdate("server", "Linux", true, "", null,
            "192.0.2.11", null), "test");

      var endpoint = assets.requireEndpoint(endpoint(host));
      Assertions.assertEquals("192.0.2.11", endpoint.getDefaultIp());
      Assertions.assertNotEquals(ip(host), endpoint.getDefaultIpId());
      Assertions.assertFalse(assets.requireIp(host.getId(), ip(host)).getEnabled());
      Assertions.assertTrue(access.listAuthorizedEndpoints(2L).isEmpty());
      Assertions.assertEquals(accountId, accounts.list(endpoint.getId()).getFirst().getId());
   }

   @Test
   void removingAnAccountBackedProtocolRollsBackTheWholeEdit() {
      var host = asset("server", "192.0.2.10", "ssh", 22);
      String accountId = account(host, "operator");

      var failure = Assertions.assertThrows(FortressException.class, () -> assets.update(host.getId(),
            new FortressRequests.AssetUpdate("renamed", "Linux", true, "", null, "192.0.2.11",
                  List.of(new FortressRequests.InitialEndpoint("redis", 6379))), "test"));

      Assertions.assertEquals(409, failure.status());
      var saved = assets.detail(host.getId());
      Assertions.assertEquals("server", saved.getAssetName());
      Assertions.assertEquals(1, saved.getIps().size());
      Assertions.assertTrue(saved.getIps().getFirst().getEnabled());
      Assertions.assertEquals(accountId, accounts.list(endpoint(host)).getFirst().getId());
   }

   @Test
   void standaloneAssetCreatesIpAndEndpointAtomically() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      Assertions.assertEquals("192.0.2.10", ((BusFortressAssetIp)asset.getIps().getFirst()).getIpAddress());
      Assertions.assertEquals(this.ip(asset), ((BusFortressEndpoint)asset.getEndpoints().getFirst()).getDefaultIpId());
      Assertions.assertEquals(1, this.assets.list("192.0.2.").size());
      Assertions.assertTrue(this.assets.list("unknown").isEmpty());
      Assertions.assertThrows(FortressException.class, () -> this.asset("invalid", "host.example", "ssh", 22));
      Assertions.assertThrows(FortressException.class, () -> this.asset("invalid", "192.0.2.11", "telnet", 23));
      Assertions.assertEquals(1, this.assets.list((String)null).size(), "failed nested writes must roll back asset creation");
      Assertions.assertThrows(FortressException.class, () -> this.asset("invalid", "999.0.0.1", "ssh", 22));
      Assertions.assertThrows(FortressException.class, () -> this.asset("invalid", "fe80::1%eth0", "ssh", 22));
      Assertions.assertEquals(1, this.asset("v6", "2001:db8::1", "ssh", 22).getIps().size());
   }

   @Test
   void accountIsEncryptedAndApiModelContainsNoSecrets() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String id = this.account(asset, "root");
      BusFortressAccount stored = this.accountMapper.stored(id);
      Assertions.assertTrue(stored.getPassword().startsWith("pg1:"));
      Assertions.assertFalse(stored.getPassword().contains("synthetic-password"));
      Assertions.assertTrue(stored.getSecretKey().startsWith("pg1:"));
      String serialized = JsonMapper.builder().build().writeValueAsString(this.accounts.list(this.endpoint(asset)));
      Assertions.assertFalse(serialized.contains("synthetic-password"));
      Assertions.assertFalse(serialized.contains("pg1:"));
      Assertions.assertFalse(serialized.contains("secretKey"));
      Assertions.assertFalse(serialized.contains("paramJson"));
      Assertions.assertTrue(((FortressAccountView)this.accounts.list(this.endpoint(asset)).getFirst()).isPasswordConfigured());
      String entityJson = JsonMapper.builder().build().writeValueAsString(stored);
      Assertions.assertFalse(entityJson.contains("pg1:"));
      Assertions.assertEquals("BusFortressAccount[redacted]", stored.toString());
   }

   @Test
   void blankPasswordPreservesExistingAndAccountCannotMove() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String id = this.account(asset, "root");
      String before = this.accountMapper.stored(id).getPassword();
      this.accounts.update(id, new FortressRequests.AccountWrite(this.endpoint(asset), "operator", "", (String)null));
      Assertions.assertEquals(before, this.accountMapper.stored(id).getPassword());
      BusFortressAsset other = this.asset("other", "192.0.2.11", "ssh", 22);
      Assertions.assertThrows(FortressException.class, () -> this.accounts.update(id, new FortressRequests.AccountWrite(this.endpoint(other), "operator", "new", (String)null)));
      Assertions.assertEquals(this.endpoint(asset), this.accountMapper.stored(id).getFortressEndpointId());
   }

   @Test
   void parameterValidationRejectsMalformedUnknownAndMissingRequiredFields() {
      BusFortressAsset mysql = this.asset("mysql", "192.0.2.20", "mysql", 3306);

      for(String params : List.of("{", "[]", "null", "{\"database\":\"db\",\"secretUnknown\":\"value\"}", "{}", "{\"database\":{}}", "{\"database\":true}", "{\"database\":\"x\"}{}", "{\"database\":\"x\",\"database\":\"y\"}")) {
         Assertions.assertThrows(FortressException.class, () -> this.accounts.create(new FortressRequests.AccountWrite(this.endpoint(mysql), "dbuser", "secret", params)));
      }

      FortressAccountView result = this.accounts.create(new FortressRequests.AccountWrite(this.endpoint(mysql), "dbuser", "secret", "{\"database\":\"app_db\"}"));
      BusFortressAccount stored = this.accountMapper.stored(result.getId());
      byte[] key = this.crypto.unwrap(result.getId(), stored.getSecretKey());

      try {
         String plain = this.crypto.open(result.getId(), "params", stored.getParamJson(), key);
         Assertions.assertTrue(plain.contains("utf8mb4"));
         Assertions.assertTrue(plain.contains("app_db"));
      } finally {
         Arrays.fill(key, (byte)0);
      }

      Assertions.assertTrue(result.isParamConfigured());
      Assertions.assertEquals(1, this.accounts.list(this.endpoint(mysql)).size());
   }

   @Test
   void replacingConnectionParamsWithoutTlsPreservesTheStoredMode() {
      var mysql = this.asset("mysql", "192.0.2.20", "mysql", 3306);
      String endpoint = this.endpoint(mysql);
      for (String mode : List.of("disable", "verify-full")) {
         var account = this.accounts.create(new FortressRequests.AccountWrite(endpoint, "db-" + mode, null,
               "{\"database\":\"original\",\"tlsMode\":\"" + mode + "\"}"));
         this.accounts.update(account.getId(), new FortressRequests.AccountWrite(endpoint, account.getAccount(), null,
               "{\"database\":\"updated\"}"));
         assertStoredDatabaseParams(account.getId(), "updated", mode);
      }
   }

   @Test
   void missingTlsRetainsSecureServerDefaultAndExplicitUpdatesStillWork() {
      var mysql = this.asset("mysql", "192.0.2.20", "mysql", 3306);
      String endpoint = this.endpoint(mysql);
      var account = this.accounts.create(new FortressRequests.AccountWrite(endpoint, "db-user", null, "{\"database\":\"original\"}"));
      assertStoredDatabaseParams(account.getId(), "original", "verify-full");
      this.accounts.update(account.getId(), new FortressRequests.AccountWrite(endpoint, account.getAccount(), null,
            "{\"database\":\"updated\",\"tlsMode\":\"disable\"}"));
      assertStoredDatabaseParams(account.getId(), "updated", "disable");
   }

   private void assertStoredDatabaseParams(String id, String database, String tlsMode) {
      var stored = this.accountMapper.stored(id);
      byte[] key = this.crypto.unwrap(id, stored.getSecretKey());
      try {
         var params = this.codec.decodeStored(this.crypto.open(id, "params", stored.getParamJson(), key), this.schemas.schemaFor(stored.getProtocol()));
         Assertions.assertEquals(database, params.getString("database", null));
         Assertions.assertEquals(tlsMode, params.getString("tlsMode", null));
      } finally { Arrays.fill(key, (byte)0); }
   }

   @Test
   void targetsAndAccountsRequireExactCompleteGrant() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String first = this.account(asset, "root");
      String second = this.account(asset, "operator");
      String otherIp = this.assets.addIp(asset.getId(), new FortressRequests.IpCreate("192.0.2.11")).getId();
      this.role(2L, asset, this.ip(asset), first);
      this.role(3L, asset, otherIp, second);
      Assertions.assertEquals(1, this.access.listAuthorizedEndpoints(2L).size());
      Assertions.assertEquals(List.of(first), this.access.authorizedAccounts(2L, this.endpoint(asset), this.ip(asset)).stream().map((v) -> v.getId()).toList());
      Assertions.assertThrows(FortressException.class, () -> this.access.resolve(2L, this.endpoint(asset), otherIp));
      Assertions.assertThrows(FortressException.class, () -> this.service(Clock.systemUTC()).issue(2L, this.endpoint(asset), this.ip(asset), second, "ssh"));
      Assertions.assertTrue(this.access.listAuthorizedEndpoints(1L).isEmpty(), "platform admin has no implicit resource grant");
      Assertions.assertThrows(FortressException.class, () -> this.access.resolve(2L, this.endpoint(asset), "missing"));
   }

   @Test
   void sharedGrantCoversCurrentAndFutureHostIpsAndRevokeRemovesAccess() {
      var host = asset("server", "192.0.2.10", "ssh", 22);
      var otherHost = asset("other", "192.0.2.20", "ssh", 22);
      String endpointId = endpoint(host);
      String accountId = account(host, "operator");
      String childIp = assets.addIp(host.getId(), new FortressRequests.IpCreate("192.0.2.11")).getId();
      Long roleId = role(2L, host, ip(host), accountId);
      Assertions.assertThrows(FortressException.class, () -> access.resolve(2L, endpointId, childIp));

      var share = new FortressRequests.GrantWrite(endpointId, null, List.of(accountId));
      access.addGrants(roleId, share);
      access.addGrants(roleId, share);
      var grant = access.grants(roleId).getFirst();
      Assertions.assertEquals(1, access.grants(roleId).size());
      Assertions.assertTrue(grant.getSharedIps());
      Assertions.assertEquals(2, access.listAuthorizedIps(2L, endpointId).size());
      Assertions.assertNotNull(accessMapper.credential(2L, endpointId, childIp, accountId, "ssh"));
      Assertions.assertEquals(1, ruleMapper.authorizedTarget(2L, endpointId, childIp, accountId));
      Assertions.assertEquals(0, ruleMapper.authorizedTarget(2L, endpointId, ip(otherHost), accountId));

      assets.deleteIp(host.getId(), childIp);
      String newIp = assets.addIp(host.getId(), new FortressRequests.IpCreate("192.0.2.12")).getId();
      Assertions.assertEquals(newIp, access.resolve(2L, endpointId, newIp).getFortressAssetIpId());
      assets.setIpEnabled(host.getId(), newIp, false);
      Assertions.assertEquals(0, ruleMapper.authorizedTarget(2L, endpointId, newIp, accountId));
      assets.setIpEnabled(host.getId(), newIp, true);
      access.removeGrant(roleId, grant.getId());
      Assertions.assertTrue(access.listAuthorizedIps(2L, endpointId).isEmpty());
   }

   @Test
   void manualGrantAndManagedAccountsCanBeGrantedAndRevokedIndependently() {
      var host = asset("manual-host", "192.0.2.10", "ssh", 22);
      String endpointId = endpoint(host), primaryIp = ip(host);
      Long roleId = access.createRole(new FortressRequests.RoleWrite("manual-operators", true, null)).getRoleId();
      access.addMember(roleId, 2L);
      var manualOnly = new FortressRequests.GrantUpdate(true, List.of(), List.of());
      access.updateGrants(roleId, endpointId, manualOnly);
      Assertions.assertEquals(1, access.updateGrants(roleId, endpointId, manualOnly).size());
      String childIp = assets.addIp(host.getId(), new FortressRequests.IpCreate("192.0.2.11")).getId();
      Assertions.assertTrue(access.resolve(2L, endpointId, childIp).isManualLogin());
      Assertions.assertTrue(access.authorizedAccounts(2L, endpointId, primaryIp).isEmpty());
      Assertions.assertNull(accessMapper.manualGrant(3L, endpointId, childIp));
      Assertions.assertEquals(1, ruleMapper.authorizedTarget(2L, endpointId, childIp, ManualLogin.ACCOUNT_ID));

      String accountId = account(host, "managed-operator");
      access.addGrants(roleId, new FortressRequests.GrantWrite(endpointId, primaryIp, List.of(accountId)));
      Assertions.assertEquals(1, access.authorizedAccounts(2L, endpointId, primaryIp).size());
      Assertions.assertTrue(access.authorizedAccounts(2L, endpointId, childIp).isEmpty());
      access.updateGrants(roleId, endpointId, new FortressRequests.GrantUpdate(null, List.of(), List.of(accountId)));
      Assertions.assertTrue(access.authorizedAccounts(2L, endpointId, primaryIp).isEmpty());
      Assertions.assertTrue(access.resolve(2L, endpointId, primaryIp).isManualLogin());
      access.updateGrants(roleId, endpointId, new FortressRequests.GrantUpdate(false, List.of(), List.of()));
      Assertions.assertTrue(access.listAuthorizedEndpoints(2L).isEmpty());
   }

   @Test
   void unrelatedRolesCannotCombineIpAndAccountGrants() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String a = this.account(asset, "a");
      String b = this.account(asset, "b");
      String ip2 = this.assets.addIp(asset.getId(), new FortressRequests.IpCreate("192.0.2.11")).getId();
      this.role(2L, asset, this.ip(asset), a);
      this.role(2L, asset, ip2, b);
      Assertions.assertEquals(2, this.access.listAuthorizedEndpoints(2L).size());
      Assertions.assertNull(this.accessMapper.credential(2L, this.endpoint(asset), this.ip(asset), b, "ssh"));
      Assertions.assertNull(this.accessMapper.credential(2L, this.endpoint(asset), ip2, a, "ssh"));
   }

   @Test
   void everyLiveStatusAndMembershipIsEnforced() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String account = this.account(asset, "root");
      Long role = this.role(2L, asset, this.ip(asset), account);

      for(String table : List.of("bus_fortress_asset", "bus_fortress_asset_ip", "bus_fortress_endpoint")) {
         this.jdbc.update("UPDATE " + table + " SET enabled=FALSE");
         Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
         this.jdbc.update("UPDATE " + table + " SET enabled=TRUE,source_status='REMOVED'");
         Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
         this.jdbc.update("UPDATE " + table + " SET source_status='ACTIVE'");
      }

      this.access.updateRole(role, new FortressRequests.RoleWrite("disabled", false, (String)null));
      Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
      this.access.updateRole(role, new FortressRequests.RoleWrite("enabled", true, (String)null));
      this.jdbc.update("UPDATE sys_user SET status='1' WHERE user_id=2");
      Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
      this.jdbc.update("UPDATE sys_user SET status='0',del_flag='2' WHERE user_id=2");
      Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
      this.jdbc.update("UPDATE sys_user SET del_flag='0' WHERE user_id=2");
      Assertions.assertEquals(1, this.access.listAuthorizedEndpoints(2L).size());
      this.access.removeMember(role, 2L);
      Assertions.assertTrue(this.access.listAuthorizedEndpoints(2L).isEmpty());
   }

   @Test
   void oneUseContextRechecksRevocationBeforeDecrypting() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String account = this.account(asset, "root");
      Long role = this.role(2L, asset, this.ip(asset), account);
      ManagedCredentialService service = this.service(Clock.systemUTC());
      CredentialExecutionContext context = service.issue(2L, this.endpoint(asset), this.ip(asset), account, "ssh");
      this.access.removeGrant(role, ((ResourceGrant)this.access.grants(role).getFirst()).getId());
      Assertions.assertThrows(FortressException.class, () -> service.resolve(context));
      this.access.addGrants(role, new FortressRequests.GrantWrite(this.endpoint(asset), this.ip(asset), List.of(account)));
      Assertions.assertThrows(FortressException.class, () -> service.resolve(context), "denied ticket remains consumed");
   }

   @Test
   void passwordInputUsesOnlyTheGrantedAccountWithoutChangingItsStoredPassword() {
      BusFortressAsset asset = this.asset("database", "192.0.2.10", "mysql", 3306);
      String endpoint = this.endpoint(asset), ip = this.ip(asset);
      var named = this.accounts.create(new FortressRequests.AccountWrite(endpoint, "reader", null, "{\"database\":\"app_db\"}"));
      var stored = this.accounts.create(new FortressRequests.AccountWrite(endpoint, "writer", "stored-secret", "{\"database\":\"app_db\"}"));
      this.role(2L, asset, ip, named.getId());
      this.role(2L, asset, ip, stored.getId());
      var credentials = this.service(Clock.systemUTC());

      Assertions.assertFalse(this.access.authorizedAccounts(2L, endpoint, ip).stream().filter(account -> account.getId().equals(named.getId())).findFirst().orElseThrow().isPasswordConfigured());
      var context = credentials.issue(2L, endpoint, ip, named.getId(), "mysql");
      var resolved = credentials.resolve(context, "connection-only-secret");
      Assertions.assertEquals("reader", resolved.username());
      Assertions.assertEquals("app_db", resolved.params().getString("database", ""));
      Assertions.assertEquals("connection-only-secret", resolved.password());
      Assertions.assertThrows(FortressException.class, () -> credentials.resolve(context, "connection-only-secret"));
      Assertions.assertNull(credentials.resolve(credentials.issue(2L, endpoint, ip, named.getId(), "mysql")).password());
      var storedContext = credentials.issue(2L, endpoint, ip, stored.getId(), "mysql");
      Assertions.assertThrows(FortressException.class, () -> credentials.resolve(storedContext, "cannot-override"));
      Assertions.assertEquals("stored-secret", credentials.resolve(credentials.issue(2L, endpoint, ip, stored.getId(), "mysql")).password());
      Assertions.assertThrows(FortressException.class, () -> credentials.issue(3L, endpoint, ip, named.getId(), "mysql"));
   }

   @Test
   void vncRootAuthorizationAndVncPasswordAreSeparate() throws Exception {
      String migration=Files.readString(Path.of("..","..","sql","V024__protocol_plugin_registration.sql"));
      ScriptUtils.executeSqlScript(schemaConnection,new ByteArrayResource(migration.replace("DROP CHECK","DROP CONSTRAINT").getBytes(StandardCharsets.UTF_8)));
      var asset=this.asset("vnc", "192.0.2.10", "vnc", 5900);
      String endpoint=this.endpoint(asset), ip=this.ip(asset);
      var named=this.accounts.create(new FortressRequests.AccountWrite(endpoint,"root",null,null));
      this.role(2L,asset,ip,named.getId());
      var service=this.service(Clock.systemUTC());
      var missing=Assertions.assertThrows(FortressException.class, () -> service.resolve(service.issue(2L,endpoint,ip,named.getId(),"vnc")));
      Assertions.assertTrue(missing.getMessage().contains("未保存 VNC 密码"));
      var once=service.resolve(service.issue(2L,endpoint,ip,named.getId(),"vnc"),"fixture-once");
      Assertions.assertEquals("root",once.username());
      Assertions.assertEquals("fixture-once",once.password());
      Assertions.assertFalse(this.access.authorizedAccounts(2L,endpoint,ip).getFirst().isPasswordConfigured());
      var stored=this.accounts.create(new FortressRequests.AccountWrite(endpoint,"managed-root","fixture-stored",null));
      this.role(2L,asset,ip,stored.getId());
      Assertions.assertEquals("fixture-stored",service.resolve(service.issue(2L,endpoint,ip,stored.getId(),"vnc")).password());
   }

   @Test
   void contextCannotReplayOrOutliveThirtySeconds() {
      BusFortressAsset asset = this.asset("server", "192.0.2.10", "ssh", 22);
      String account = this.account(asset, "root");
      this.role(2L, asset, this.ip(asset), account);
      MutableClock clock = new MutableClock();
      ManagedCredentialService service = this.service(clock);
      CredentialExecutionContext context = service.issue(2L, this.endpoint(asset), this.ip(asset), account, "ssh");
      ResolvedCredential credential = service.resolve(context);
      Assertions.assertEquals("synthetic-password", credential.password());
      Assertions.assertEquals("root", credential.username());
      Assertions.assertThrows(FortressException.class, () -> service.resolve(context));
      CredentialExecutionContext expired = service.issue(2L, this.endpoint(asset), this.ip(asset), account, "ssh");
      clock.now = clock.now.plusSeconds(30L);
      Assertions.assertThrows(FortressException.class, () -> service.resolve(expired));
      Assertions.assertThrows(FortressException.class, () -> service.issue(2L, this.endpoint(asset), this.ip(asset), account, "mysql"));
      JsonMapper json = JsonMapper.builder().build();
      Assertions.assertThrows(RuntimeException.class, () -> json.writeValueAsString(credential));
      Assertions.assertThrows(RuntimeException.class, () -> json.writeValueAsString(context));
      Assertions.assertFalse(credential.toString().contains("synthetic-password"));
   }

   @Test
   void sm4AuthenticationRejectsWrongKeyTamperingAndEnvelopeSwaps() {
      byte[] key = this.crypto.newDataKey();

      try {
         String ciphertext = this.crypto.seal("row1", "password", "test-only", key);
         Assertions.assertNotEquals(ciphertext, this.crypto.seal("row1", "password", "test-only", key));
         Assertions.assertEquals("test-only", this.crypto.open("row1", "password", ciphertext, key));
         Assertions.assertThrows(FortressException.class, () -> this.crypto.open("row2", "password", ciphertext, key));
         Assertions.assertThrows(FortressException.class, () -> this.crypto.open("row1", "params", ciphertext, key));
         byte[] payload = Base64.getDecoder().decode(ciphertext.substring(4));
         payload[payload.length - 1] = (byte)(payload[payload.length - 1] ^ 1);
         Assertions.assertThrows(FortressException.class, () -> this.crypto.open("row1", "password", "pg1:" + Base64.getEncoder().encodeToString(payload), key));
         Assertions.assertThrows(FortressException.class, () -> this.crypto.open("row1", "password", "legacy-ciphertext", key));
         AccountCrypto wrong = new AccountCrypto(Base64.getEncoder().encodeToString(new byte[16]));
         Assertions.assertThrows(FortressException.class, () -> wrong.unwrap("row1", this.crypto.wrap("row1", key)));
         Assertions.assertThrows(IllegalStateException.class, () -> new AccountCrypto(""));
      } finally {
         Arrays.fill(key, (byte)0);
      }

   }

   @Test
   void grantBatchRollsBackAndRelationshipsAreConstrainedInDatabase() {
      BusFortressAsset a = this.asset("one", "192.0.2.10", "ssh", 22);
      BusFortressAsset b = this.asset("two", "192.0.2.20", "ssh", 22);
      String first = this.account(a, "root");
      String foreign = this.account(b, "root");
      Long role = this.access.createRole(new FortressRequests.RoleWrite("operators", true, (String)null)).getRoleId();
      Assertions.assertThrows(FortressException.class, () -> this.access.addGrants(role, new FortressRequests.GrantWrite(this.endpoint(a), this.ip(a), List.of(first, foreign))));
      Assertions.assertTrue(this.access.grants(role).isEmpty());
      Assertions.assertThrows(FortressException.class, () -> this.access.addGrants(role, new FortressRequests.GrantWrite(this.endpoint(a), this.ip(b), List.of(first))));
      Assertions.assertThrows(DataIntegrityViolationException.class, () -> this.jdbc.update("INSERT INTO bus_fortress_grant(role_id,endpoint_id,asset_ip_id,account_id,fortress_asset_id) VALUES(?,?,?,?,?)", new Object[]{role, this.endpoint(a), this.ip(b), first, a.getId()}));
      Assertions.assertThrows(FortressException.class, () -> this.assets.updateEndpoint(a.getId(), this.endpoint(a), new FortressRequests.EndpointWrite("SSH", "mysql", 3306, this.ip(a), true)));
      Assertions.assertThrows(FortressException.class, () -> this.assets.deleteIp(a.getId(), this.ip(a)));
      Assertions.assertThrows(FortressException.class, () -> this.assets.deleteEndpoint(a.getId(), this.endpoint(a)));
   }

   @Test
   void deletingResourcesCleansAuthorizationAndCredentials() {
      BusFortressAsset a = this.asset("server", "192.0.2.10", "ssh", 22);
      String account = this.account(a, "root");
      Long role = this.role(2L, a, this.ip(a), account);
      this.accounts.delete(this.endpoint(a), account);
      Assertions.assertTrue(this.access.grants(role).isEmpty());
      account = this.account(a, "root");
      this.access.addGrants(role, new FortressRequests.GrantWrite(this.endpoint(a), this.ip(a), List.of(account)));
      this.assets.delete(a.getId());

      for(String table : List.of("bus_fortress_asset", "bus_fortress_asset_ip", "bus_fortress_endpoint", "bus_fortress_account", "bus_fortress_grant")) {
         Assertions.assertEquals(0, (Integer)this.jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
      }

      this.access.deleteRole(role);
      Assertions.assertEquals(0, (Integer)this.jdbc.queryForObject("SELECT COUNT(*) FROM bus_fortress_role_user", Integer.class));
   }

   @Test
   void auditorDirectoryPagesEnabledUsersAndUsesLiteralNameSearch() {
      for (long userId=10;userId<65;userId++) {
         jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name,status,del_flag) VALUES (?,?,?,?,?)",userId,
                 "reviewer-"+userId,"Review Team",userId==10?"1":"0",userId==11?"2":"0");
      }
      var first=access.auditorCandidates("  REVIEW TEAM  ",1,20);
      var last=access.auditorCandidates("reviewer-",3,20);
      Assertions.assertEquals(53,first.total());
      Assertions.assertEquals(20,first.items().size());
      Assertions.assertEquals(12L,first.items().getFirst().getUserId());
      Assertions.assertEquals(13,last.items().size());
      Assertions.assertEquals(64L,last.items().getLast().getUserId());
      Assertions.assertTrue(access.auditorCandidates("%",1,20).items().isEmpty());
      Assertions.assertEquals(List.of(12L,64L),access.auditorsById(List.of(10L,11L,12L,12L,64L,999L)).stream().map(member->member.getUserId()).toList());
      Assertions.assertThrows(FortressException.class,()->access.auditorsById(List.of(0L)));
      Assertions.assertThrows(FortressException.class,()->access.auditorCandidates("",1,101));
   }

   @Test
   void duplicateMembersAndGrantsAreIdempotent() {
      BusFortressAsset a = this.asset("server", "192.0.2.10", "ssh", 22);
      String account = this.account(a, "root");
      Long role = this.role(2L, a, this.ip(a), account);
      this.access.addMember(role, 2L);
      this.access.addGrants(role, new FortressRequests.GrantWrite(this.endpoint(a), this.ip(a), List.of(account, account)));
      Assertions.assertEquals(1, this.access.members(role).size());
      Assertions.assertEquals(1, this.access.grants(role).size());
      Assertions.assertEquals(1, this.access.candidates("operator").size());
   }

   private ManagedCredentialService service(Clock clock) {
      return new ManagedCredentialService(this.access, this.accessMapper, this.crypto, this.codec, this.schemas, clock);
   }

   static {
      TEST_KEY = Base64.getEncoder().encodeToString("test-master-key!".getBytes(StandardCharsets.UTF_8));
   }

   private static class MutableClock extends Clock {
      Instant now = Instant.parse("2026-11-12T00:00:00Z");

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

   @Configuration(
      proxyBeanMethods = false
   )
   @EnableTransactionManagement(
      proxyTargetClass = true
   )
   @Import({FortressCoreConfiguration.class, FortressAssetService.class, FortressAccountService.class, FortressAccessService.class, FortressRuleService.class, AccountParamJsonCodec.class, AccountParamSchemaRegistry.class, com.panora.gate.fortress.service.TestProtocols.class})
   static class Config {
      @Bean
      com.panora.gate.fortress.spi.FortressProtocol testJdbcProtocol() {
         return new com.panora.gate.fortress.spi.FortressProtocol() {
            @Override public String protocol() {return "test-jdbc";}
            @Override public Family family() {return Family.DATABASE;}
            @Override public com.panora.gate.fortress.spi.AccountParamSchema schema() {
               return com.panora.gate.fortress.spi.AccountParamSchema.of(protocol(),List.of(
                     com.panora.gate.fortress.spi.AccountParamField.requiredText("database","默认库","test")));
            }
         };
      }

      @Bean
      AccountCrypto crypto() {
         return new AccountCrypto(FortressCoreIntegrationTest.TEST_KEY);
      }

      @Bean
      DataSource dataSource() {
         JdbcDataSource ds = new JdbcDataSource();
         ds.setURL("jdbc:h2:mem:panoragate_phase2;MODE=MySQL;DB_CLOSE_DELAY=-1");
         return ds;
      }

      @Bean
      DataSourceTransactionManager transactions(DataSource ds) {
         return new DataSourceTransactionManager(ds);
      }

      @Bean
      SqlSessionFactory sqlSessionFactory(DataSource ds) throws Exception {
         SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
         factory.setDataSource(ds);
         factory.setMapperLocations((new PathMatchingResourcePatternResolver()).getResources("classpath*:mapper/fortress/*Mapper.xml"));
         org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
         configuration.setMapUnderscoreToCamelCase(true);
         factory.setConfiguration(configuration);
         return factory.getObject();
      }
   }
}

