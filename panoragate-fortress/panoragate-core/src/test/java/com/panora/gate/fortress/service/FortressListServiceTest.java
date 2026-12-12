package com.panora.gate.fortress.service;

import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.database.DatabaseAccessService;
import com.panora.gate.fortress.desktop.DesktopAccessService;
import com.panora.gate.fortress.rules.FortressRuleService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FortressListServiceTest {
    private JdbcTemplate db;
    private FortressListService service;
    private SshAccessService ssh;
    private DatabaseAccessService database;
    private DesktopAccessService desktop;
    private FortressRuleService rules;
    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        db=new JdbcTemplate(ds);ssh=mock(SshAccessService.class);database=mock(DatabaseAccessService.class);desktop=mock(DesktopAccessService.class);rules=mock(FortressRuleService.class);
        service=new FortressListService(new NamedParameterJdbcTemplate(ds),ssh,database,desktop,rules,TestProtocols.registry());
        db.execute("CREATE TABLE sys_user(user_id BIGINT PRIMARY KEY,user_name VARCHAR(30))");
        db.execute("CREATE TABLE pg_fortress_audit_event(source VARCHAR(16),session_id VARCHAR(36),phase VARCHAR(16))");
        db.execute("CREATE TABLE bus_fortress_endpoint(id VARCHAR(36),protocol VARCHAR(32))");
        db.update("INSERT INTO bus_fortress_endpoint VALUES('db','mysql'),('desktop','rdp')");
        for(String source:List.of("ssh","database","desktop")) {
            db.execute("CREATE TABLE pg_"+source+"_session(id VARCHAR(36),user_id BIGINT,asset_name VARCHAR(128),host_address VARCHAR(64),account_name VARCHAR(128),protocol VARCHAR(32),state VARCHAR(16),recording_state VARCHAR(16),entry_type VARCHAR(16),started_at TIMESTAMP,ended_at TIMESTAMP,close_reason VARCHAR(128))");
            db.execute("CREATE TABLE pg_"+source+"_approval(id VARCHAR(36),user_id BIGINT,asset_name VARCHAR(128),host_address VARCHAR(64),account_name VARCHAR(128),endpoint_id VARCHAR(36),asset_ip_id VARCHAR(36),account_id VARCHAR(36),reviewer_ids VARCHAR(512),reason VARCHAR(128),status VARCHAR(16),expires_at TIMESTAMP,requested_at TIMESTAMP)");
            for(String column:List.of("window_start TIMESTAMP","window_end TIMESTAMP","usage_mode VARCHAR(16) DEFAULT 'once'","used_count INT DEFAULT 0",
                    "reviewer_id BIGINT","decided_at TIMESTAMP","decision_reason VARCHAR(500)","cancelled_at TIMESTAMP"))
                db.execute("ALTER TABLE pg_"+source+"_approval ADD COLUMN "+column);
        }
        db.execute("CREATE TABLE pg_command_approval(id VARCHAR(36),applicant_id BIGINT,applicant_name VARCHAR(64),asset_name VARCHAR(128),host_address VARCHAR(64),account_name VARCHAR(128),endpoint_id VARCHAR(36),asset_ip_id VARCHAR(36),account_id VARCHAR(36),reviewer_ids VARCHAR(512),protocol VARCHAR(32),command_text VARCHAR(128),rule_name VARCHAR(128),reason VARCHAR(128),status VARCHAR(16),expires_at TIMESTAMP,created_at TIMESTAMP)");
    }
    private FortressListService.Query q(int page,int size,String protocol,String status,String keyword){return new FortressListService.Query(page,size,protocol,status,keyword);}
    private void session(String source,String id,long user,String protocol,String asset) {
        db.update("INSERT INTO pg_"+source+"_session VALUES(?,?,?,?,?,?,?,?,?,TIMESTAMP '2026-11-16 01:00:00',NULL,NULL)",id,user,asset,"10.0.0.1","root",protocol,"CLOSED","READY","WEB");
    }
    private void approval(String source,String id,long user,String reviewers,String status,String expiry) {
        db.update("INSERT INTO pg_"+source+"_approval(id,user_id,asset_name,host_address,account_name,endpoint_id,asset_ip_id,account_id,reviewer_ids,reason,status,expires_at,requested_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,TIMESTAMP '2026-11-16 01:00:00')",id,user,"asset","10.0.0.1","root",source.equals("database")?"db":source,"ip","account",reviewers,"maintenance",status,java.sql.Timestamp.valueOf(expiry));
    }
    @Test void finishedDatabaseSessionsExposeReplayOnlyWhenDatabaseEventsExist() {
        session("database","replay",2,"mysql","recorded");
        session("database","active",2,"mysql","open");
        session("database","no-commands",2,"mysql","empty");
        session("database","others",3,"mysql","other owner");
        session("ssh","ssh-session",2,"ssh","ssh");
        db.update("UPDATE pg_database_session SET state='ACTIVE' WHERE id='active'");
        db.update("UPDATE pg_database_session SET state='FAILED' WHERE id='replay'");
        db.update("INSERT INTO pg_fortress_audit_event VALUES('DATABASE','replay','BLOCKED'),('DATABASE','active','ATTEMPT'),('SSH','no-commands','ATTEMPT'),('DATABASE','no-commands','LIFECYCLE'),('DATABASE','others','RESULT')");
        var page=service.sessions(q(1,20,"","",""),2L,Map.of("ssh",false,"database",false));
        Map<String,String> recordings=new HashMap<>();
        for(var item:page.items())recordings.put((String)item.get("id"),(String)item.get("recordingState"));
        assertEquals(Map.of("replay","AUDIT_REPLAY","active","NONE","no-commands","NONE","ssh-session","READY"),recordings);
    }
    @Test void sessionsPageAcrossProtocolsAndReachHistoryBeyondTwoHundred() {
        for(int i=0;i<250;i++)session("ssh",String.format("s%04d",i),2,"ssh","host");
        for(int i=0;i<30;i++)session("database","d"+i,3,"mysql","db");
        var scopes=Map.of("ssh",true,"database",true,"desktop",true);
        var first=service.sessions(q(1,20,"","",""),2L,scopes);var last=service.sessions(q(14,20,"","",""),2L,scopes);
        assertEquals(280,first.total());assertEquals(20,first.items().size());assertEquals(20,last.items().size());
        assertTrue(Collections.disjoint(first.items(),last.items()));
        assertEquals(first.items(),service.sessions(q(1,20,"","",""),2L,scopes).items());
    }
    @Test void permissionsAreScopedPerProtocolAndOwnSessionsStayPrivate() {
        session("ssh","s",99,"ssh","other");session("database","d1",2,"mysql","own");session("database","d2",99,"mysql","other");session("desktop","r",99,"rdp","other");
        var scopes=Map.of("ssh",true,"database",false);
        assertEquals(2,service.sessions(q(1,20,"","",""),2L,scopes).total());
        assertEquals(1,service.sessions(q(1,20,"mysql","",""),2L,scopes).total());
        assertEquals(0,service.sessions(q(1,20,"desktop","",""),2L,scopes).total());
        assertEquals(0,service.sessions(q(1,20,"mysql","","other"),2L,scopes).total());
    }
    @Test void sessionAuditReturnsExistingIdsAndAbsoluteTimesAcrossProtocols() {
        var scopes=Map.of("ssh",true,"database",true,"desktop",true);
        var ids=new HashMap<String,String>();
        for(String source:scopes.keySet()) {
            String id=UUID.randomUUID().toString();
            ids.put(source,id);
            String protocol=switch(source){case "database"->"mysql";case "desktop"->"rdp";default->"ssh";};
            session(source,id,2,protocol,"host");
            db.update("UPDATE pg_"+source+"_session SET started_at=CAST(TIMESTAMP WITH TIME ZONE '2026-12-02 16:10:38+08:00' AS TIMESTAMP),ended_at="
                    +(source.equals("ssh")?"NULL":"CAST(TIMESTAMP WITH TIME ZONE '2026-12-02 16:11:23+08:00' AS TIMESTAMP)")+" WHERE id=?",id);
        }
        var result=service.sessions(q(1,20,"","",""),2L,scopes);
        assertEquals(3,result.total());
        for(var row:result.items()) {
            var source=row.get("source");
            assertEquals(ids.get(source),row.get("id"));
            assertEquals("2026-12-02T08:10:38Z",row.get("startedAt"));
            assertEquals(source.equals("ssh")?null:"2026-12-02T08:11:23Z",row.get("endedAt"));
        }
    }
    @Test void sessionsShowAndFilterByLoginNameWithoutHidingOrphanedSessions() {
        db.update("INSERT INTO sys_user VALUES(2,'AuditOperator')");
        session("ssh","ssh-user",2,"ssh","host");
        session("database","db-user",2,"mysql","host");
        session("desktop","removed-user",99,"rdp","host");
        var scopes=Map.of("ssh",true,"database",true,"desktop",true);
        var matching=service.sessions(q(1,20,"","","auditoperator"),2L,scopes);
        assertEquals(2,matching.total());
        assertTrue(matching.items().stream().allMatch(row->"AuditOperator".equals(row.get("userName")) && Long.valueOf(2).equals(row.get("userId"))));
        var history=service.sessions(q(1,20,"rdp","",""),2L,scopes);
        assertEquals(1,history.total());
        assertNull(history.items().getFirst().get("userName"));
        assertEquals(0,service.sessions(q(1,20,"ssh","","auditoperator"),7L,Map.of("ssh",false)).total());
    }
    @Test void keywordTreatsPercentAsLiteralAndPagingIsBounded() {
        session("ssh","a",2,"ssh","100% production");session("ssh","b",2,"ssh","normal");
        assertEquals(1,service.sessions(q(1,20,"","","%"),2L,Map.of("ssh",true)).total());
        assertThrows(FortressException.class,()->q(0,20,"","",""));assertThrows(FortressException.class,()->q(1,101,"","",""));
        assertThrows(FortressException.class,()->q(1,20,"ssh') OR 1=1 --","",""));
    }
    @Test void approvalsCountAfterCurrentGrantChecksAcrossBatchesAndReviewers() {
        when(ssh.visibleToReviewer(any(),eq(7L),eq(false))).thenAnswer(a->((com.panora.gate.fortress.ssh.SshModels.Approval)a.getArgument(0)).getUserId()==2L);
        for(int i=0;i<520;i++)approval("ssh",String.format("s%04d",i),i%2==0?2:99,"7","PENDING","2031-01-01 00:00:00");
        approval("ssh","wrong-reviewer",2,"17,70","PENDING","2031-01-01 00:00:00");
        approval("ssh","expired",2,"7","APPROVED","2000-01-01 00:00:00");
        approval("database","db1",2,"7","PENDING","2031-01-01 00:00:00");
        var result=service.approvals(q(14,20,"ssh","PENDING",""),7L,false,Set.of("ssh"));
        assertEquals(260,result.total());assertTrue(result.items().isEmpty());
        var last=service.approvals(q(13,20,"ssh","PENDING",""),7L,false,Set.of("ssh"));assertEquals(20,last.items().size());
        assertEquals(1,service.approvals(q(1,20,"ssh","EXPIRED",""),7L,false,Set.of("ssh")).total());
        verifyNoInteractions(database,desktop);
    }
    @Test void databaseAndDesktopUseTheirExistingReviewerChecks() {
        approval("database","d1",2,"7","PENDING","2031-01-01 00:00:00");approval("desktop","r1",2,"7","PENDING","2031-01-01 00:00:00");
        when(database.visibleToReviewer(any(),eq(7L),eq(false))).thenReturn(true);when(desktop.visibleToReviewer(any(),eq(7L),eq(false))).thenReturn(false);
        var result=service.approvals(q(1,20,"","",""),7L,false,Set.of("database","desktop"));
        assertEquals(1,result.total());assertEquals("mysql",result.items().getFirst().get("protocol"));
        assertFalse(result.items().getFirst().containsKey("reviewerIds"));
    }
    @Test void assetAndApprovalCenterUseIdenticalStatusesAndTheApplicationClock() {
        var now=Instant.parse("2030-01-01T09:13:33Z");
        service=new FortressListService(new NamedParameterJdbcTemplate(db.getDataSource()),ssh,database,desktop,rules,
                TestProtocols.registry(),Clock.fixed(now,ZoneOffset.UTC));
        approval("ssh","at-deadline",2,"7","PENDING","2031-01-01 00:00:00");
        approval("ssh","before-deadline",2,"7","PENDING","2031-01-01 00:00:00");
        approval("ssh","future-window",2,"7","APPROVED","2031-01-01 00:00:00");
        approval("ssh","window-ended",2,"7","PENDING","2031-01-01 00:00:00");
        approval("ssh","other-owner",99,"7","PENDING","2031-01-01 00:00:00");
        approval("ssh","other-ip",2,"7","PENDING","2031-01-01 00:00:00");
        db.update("UPDATE pg_ssh_approval SET expires_at=? WHERE id='at-deadline'",Timestamp.from(now));
        db.update("UPDATE pg_ssh_approval SET expires_at=? WHERE id='before-deadline'",Timestamp.from(now.plusSeconds(1)));
        db.update("UPDATE pg_ssh_approval SET window_start=?,window_end=? WHERE id='future-window'",Timestamp.from(now.plusSeconds(60)),Timestamp.from(now.plusSeconds(120)));
        db.update("UPDATE pg_ssh_approval SET window_end=? WHERE id='window-ended'",Timestamp.from(now));
        db.update("UPDATE pg_ssh_approval SET asset_ip_id='ip-2' WHERE id='other-ip'");

        var query=q(1,20,"","", "");
        var sources=Set.of("ssh","database","desktop");
        var target=new FortressListService.ApprovalTarget("ssh","ip");
        var center=service.approvals(query,2L,false,sources,"mine");
        var dialog=service.approvals(query,2L,false,sources,"mine",target);
        assertEquals(5,center.total());
        assertEquals(4,dialog.total());
        assertEquals(center.items().stream().filter(row->!"other-ip".equals(row.get("id"))).toList(),dialog.items());
        var byId=new HashMap<String,Map<String,Object>>();
        dialog.items().forEach(row->byId.put((String)row.get("id"),row));
        assertEquals("TIMED_OUT",byId.get("at-deadline").get("effectiveStatus"));
        assertEquals(now.toString(),byId.get("at-deadline").get("expiresAt"));
        assertNotNull(Instant.parse((String)byId.get("at-deadline").get("requestedAt")));
        assertEquals("PENDING",byId.get("before-deadline").get("effectiveStatus"));
        assertEquals("SCHEDULED",byId.get("future-window").get("effectiveStatus"));
        assertEquals("TIMED_OUT",byId.get("window-ended").get("effectiveStatus"));
        assertEquals(2,service.approvals(q(1,20,"","TIMED_OUT",""),2L,false,sources,"mine",target).total());
        assertThrows(FortressException.class,()->service.approvals(query,7L,false,sources,"pending",target));
    }
    @Test void commandApprovalsPageOnlyIncludesAuthorizedApplicants() {
        when(rules.authorizedTarget(eq(2L),anyString(),anyString(),anyString())).thenReturn(true);
        when(rules.isCurrentCommandReviewer(eq(2L),eq("ssh"),eq("rm -rf"),eq("danger"),eq(7L))).thenReturn(true);
        for(int i=0;i<230;i++)db.update("INSERT INTO pg_command_approval VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,TIMESTAMP '2031-01-01 00:00:00',TIMESTAMP '2026-11-16 01:00:00')","c"+i,i%2==0?2:99,"user","asset","10.0.0.1","root","ssh","ip","account","7","ssh","rm -rf","danger","reason","PENDING");
        var page=service.commands(q(6,20,"ssh","PENDING",""),7L,false);assertEquals(115,page.total());assertEquals(15,page.items().size());
        assertTrue(page.items().stream().allMatch(row->row.get("applicantId").equals(2L)));
    }
}
