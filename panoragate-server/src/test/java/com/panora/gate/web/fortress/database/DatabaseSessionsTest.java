package com.panora.gate.web.fortress.database;

import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.database.*;
import com.panora.gate.fortress.database.DatabaseModels.*;
import com.panora.gate.fortress.database.protocol.*;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import com.panora.gate.web.fortress.ssh.SshLoginSessions;
import com.panora.gate.common.core.domain.model.LoginUser;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseSessionsTest {
    DatabaseAccessService access=mock(DatabaseAccessService.class);
    ManagedCredentialService credentials=mock(ManagedCredentialService.class);
    DatabaseConnector connector=spy(new DatabaseConnector(List.of(new MySqlPlugin())));
    DatabaseConnection connection=mock(DatabaseConnection.class);
    DatabaseAuditService audit=mock(DatabaseAuditService.class);
    SshLoginSessions logins=mock(SshLoginSessions.class);
    DatabaseSessions sessions;
    LoginUser login;
    ConnectRequest request=new ConnectRequest("endpoint","ip","account",null);
    @BeforeEach void setup() throws Exception {
        login=login("login-1",1L);
        var target=new AuthorizedConnectionTarget();target.setFortressEndpointId("endpoint");target.setFortressAssetIpId("ip");target.setIpAddress("127.0.0.1");target.setPort(3306);target.setProtocol("mysql");
        when(access.authorize(1L,"endpoint","ip","account")).thenReturn(new Grant(1L,"account","operator",target,"version",0));
        when(access.checkCommand(any(),anyString())).thenReturn(CommandRuleDecision.allow());
        var credential=mock(ResolvedCredential.class);when(credential.username()).thenReturn("operator");when(credential.password()).thenReturn("synthetic-target-secret");when(credential.params()).thenReturn(AccountParams.empty());
        when(credentials.resolve(any(),isNull())).thenReturn(credential);
        doReturn(connection).when(connector).open(anyString(),anyString(),anyInt(),anyString(),anyString(),any());
        when(connection.execute(anyString())).thenReturn(new DatabaseConnection.Reply(List.of("value"),List.of(List.of("1")),-1,false,"1 row"));
        when(audit.attempt(anyString(),anyString(),anyString())).thenReturn(71L);
        sessions=new DatabaseSessions(access,credentials,connector,audit,logins);
    }
    @AfterEach void stop(){sessions.shutdown();}
    static LoginUser login(String token,Long user){var result=new LoginUser();result.setUserId(user);result.setToken(token);return result;}
    @Test void auditAttemptPrecedesTargetAndResultPrecedesReturn() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();sessions.execute(login,id,"select 1");
        var order=inOrder(audit,connection);order.verify(audit).create(eq(id),any(),eq("127.0.0.1"));order.verify(audit).activate(id);
        order.verify(audit).attempt(id,"mysql","select 1");order.verify(connection).execute("select 1");order.verify(audit).result(eq(id),eq("mysql"),eq("select 1"),eq(71L),eq("SUCCEEDED"),anyString(),eq(false));
    }
    @Test void failedAttemptAuditPreventsTargetExecution() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();doThrow(new IllegalStateException("synthetic audit outage")).when(audit).attempt(id,"mysql","select 1");
        assertEquals(503,assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1")).status());
        verify(connection,never()).execute(anyString());verify(connection).close();
    }
    @Test void failedResultAuditWithholdsResultAndClosesConnection() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();doThrow(new IllegalStateException()).when(audit).result(eq(id),anyString(),anyString(),anyLong(),anyString(),anyString(),anyBoolean());
        assertEquals(503,assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1")).status());verify(connection).execute("select 1");verify(connection).close();
    }
    @Test void targetErrorsAreSanitizedAndNeverRetried() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();
        when(connection.execute(anyString())).thenThrow(new java.sql.SQLException("synthetic-target-secret jdbc:mysql://internal"));
        var error=assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1"));assertEquals(502,error.status());
        assertFalse(error.getMessage().contains("synthetic-target-secret"));verify(connection,times(1)).execute("select 1");verify(connection).close();
        verify(audit).result(eq(id),eq("mysql"),eq("select 1"),eq(71L),eq("UNKNOWN"),argThat(text->!text.contains("synthetic-target-secret")),eq(false));
    }
    @Test void failedSessionFinalizationIsRetriedAfterTransportCloses() {
        String id=sessions.open(login,request,"127.0.0.1").id();
        doThrow(new IllegalStateException("synthetic outage")).doNothing().when(audit).finish(id,false,"USER_CLOSED");
        sessions.terminate(id,1L,false);verify(connection).close();sessions.revalidate();verify(audit,times(2)).finish(id,false,"USER_CLOSED");
    }
    @Test void sessionsAreBoundToBothUserAndOriginalLogin() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();
        assertThrows(FortressException.class,()->sessions.execute(login("other",2L),id,"select 1"));
        assertThrows(FortressException.class,()->sessions.execute(login("another-login",1L),id,"select 1"));
        verify(connection,never()).execute(anyString());
    }
    @Test void revocationAndLogoutCloseSessionsBeforeNextCommand() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();doThrow(FortressException.denied()).when(logins).require("login-1",1L);
        assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1"));verify(connection).close();verify(connection,never()).execute(anyString());
    }
    @Test void policyAndFramingDenialsAreAuditedAndNeverSent() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();
        assertEquals(400,assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1; drop table x")).status());
        verify(audit).blocked(eq(id),eq("mysql"),eq("select 1; drop table x"),anyString());
        when(access.checkCommand(any(),anyString())).thenReturn(CommandRuleDecision.deny("blocked","test"));
        assertEquals(403,assertThrows(FortressException.class,()->sessions.execute(login,id,"select 1")).status());verify(connection,never()).execute(anyString());
    }
    @Test void userAndGlobalSessionLimitsIncludePendingConnections(){
        for(int i=0;i<5;i++)sessions.open(login,request,"127.0.0.1");
        assertEquals(429,assertThrows(FortressException.class,()->sessions.open(login,request,"127.0.0.1")).status());
    }
    @Test void concurrentCommandsCannotOvertakeEachOther() throws Exception {
        String id=sessions.open(login,request,"127.0.0.1").id();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(connection.execute(anyString())).thenAnswer(call->{entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return new DatabaseConnection.Reply(List.of(),List.of(),0,false,"done");});
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var pending=pool.submit(()->sessions.execute(login,id,"select 1"));assertTrue(entered.await(5,TimeUnit.SECONDS));
            try{assertEquals(409,assertThrows(FortressException.class,()->sessions.execute(login,id,"select 2")).status());}finally{release.countDown();}
            assertNotNull(pending.get(5,TimeUnit.SECONDS));
        }verify(connection,never()).execute("select 2");
    }
}
