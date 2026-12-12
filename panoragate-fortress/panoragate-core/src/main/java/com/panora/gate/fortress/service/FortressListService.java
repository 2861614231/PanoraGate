package com.panora.gate.fortress.service;

import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.database.DatabaseAccessService;
import com.panora.gate.fortress.desktop.DesktopAccessService;
import com.panora.gate.fortress.spi.FortressProtocol.Family;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Unified read models. Each protocol retains its own authorization and decision service. */
@Service
public class FortressListService {
    private final NamedParameterJdbcTemplate jdbc;
    private final SshAccessService ssh;
    private final DatabaseAccessService database;
    private final DesktopAccessService desktop;
    private final com.panora.gate.fortress.rules.FortressRuleService rules;
    private final ProtocolRegistry protocols;
    private final Clock clock;
    @Autowired public FortressListService(NamedParameterJdbcTemplate jdbc,SshAccessService ssh,DatabaseAccessService database,DesktopAccessService desktop,com.panora.gate.fortress.rules.FortressRuleService rules,ProtocolRegistry protocols) {
        this(jdbc,ssh,database,desktop,rules,protocols,Clock.systemUTC());
    }
    FortressListService(NamedParameterJdbcTemplate jdbc,SshAccessService ssh,DatabaseAccessService database,DesktopAccessService desktop,com.panora.gate.fortress.rules.FortressRuleService rules,ProtocolRegistry protocols,Clock clock) {
        this.jdbc=jdbc;this.ssh=ssh;this.database=database;this.desktop=desktop;this.rules=rules;this.protocols=protocols;this.clock=clock;
    }
    public record Query(int pageNum,int pageSize,String protocol,String status,String keyword) {
        public Query {
            if(pageNum<1 || pageNum>1_000_000 || pageSize<1 || pageSize>100)throw new FortressException(400,"分页参数不合法");
            protocol=protocol==null?"":protocol.trim().toLowerCase(Locale.ROOT);
            status=status==null?"":status.trim().toUpperCase(Locale.ROOT);
            keyword=keyword==null?"":keyword.trim();
            if(keyword.length()>100 || !protocol.isEmpty() && !ProtocolRegistry.validName(protocol))throw new FortressException(400,"查询参数不合法");
        }
        long offset(){return (long)(pageNum-1)*pageSize;}
    }
    public record Page(List<Map<String,Object>> items,long total,int pageNum,int pageSize) { }
    public record ApprovalTarget(String endpointId,String ipId) {
        public ApprovalTarget {
            if(endpointId==null || endpointId.isBlank() || endpointId.length()>36 || ipId==null || ipId.isBlank() || ipId.length()>36)
                throw FortressException.invalid("请同时指定有效的资产入口和 IP");
        }
    }
    private Page page(Query q,List<Map<String,Object>> items,long total){return new Page(items,total,q.pageNum(),q.pageSize());}

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page sessions(Query q,Long userId,Map<String,Boolean> scopes) {
        var parts=new ArrayList<String>();var params=new MapSqlParameterSource("userId",userId);
        for(String source:List.of("ssh","database","desktop")) {
            if(!scopes.containsKey(source))continue;
            String protocol=source.equals("ssh")?"'ssh'":"s.protocol";
            String recording=source.equals("database")?"'NONE'":"s.recording_state";
            String entry=source.equals("ssh")?"s.entry_type":"'WEB'";
            parts.add("SELECT '"+source+"' AS source,s.id,s.user_id,audit_user.user_name,s.asset_name,s.host_address,s.account_name,"+protocol+" AS protocol,s.state,"+recording+" AS recording_state,"+entry+" AS entry_type,s.started_at,UNIX_TIMESTAMP(s.started_at) AS started_epoch,UNIX_TIMESTAMP(s.ended_at) AS ended_epoch,s.close_reason FROM pg_"+source+"_session s LEFT JOIN sys_user audit_user ON audit_user.user_id=s.user_id"+(scopes.get(source)?"":" WHERE s.user_id=:userId"));
        }
        if(parts.isEmpty())return page(q,List.of(),0);
        String sql=" FROM ("+String.join(" UNION ALL ",parts)+") q WHERE 1=1"+filters(q,params,false);
        long total=Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*)"+sql,params,Long.class));
        params.addValue("limit",q.pageSize()).addValue("offset",q.offset());
        // Check the indexed audit history only for rows on the requested page.
        String recordingState=scopes.containsKey("database") ? """
                CASE WHEN p.source='database' AND p.state IN ('CLOSED','FAILED') AND EXISTS (
                    SELECT 1 FROM pg_fortress_audit_event e WHERE e.source='DATABASE' AND e.session_id=p.id
                    AND e.phase IN ('ATTEMPT','RESULT','BLOCKED')
                ) THEN 'AUDIT_REPLAY' ELSE p.recording_state END
                """ : "p.recording_state";
        String order=" ORDER BY started_at DESC,source,id";
        var items=jdbc.query("SELECT p.*,"+recordingState+" AS replay_state FROM (SELECT *"+sql+order+" LIMIT :limit OFFSET :offset) p"+order,params,(rs,n)-> {
            var row=base(rs);row.put("userName",rs.getString("user_name"));row.put("state",rs.getString("state"));row.put("recordingState",rs.getString("replay_state"));row.put("entryType",rs.getString("entry_type"));
            row.put("startedAt",instant(rs,"started_epoch"));row.put("endedAt",instant(rs,"ended_epoch"));row.put("closeReason",rs.getString("close_reason"));return row;
        });
        return page(q,items,total);
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page approvals(Query q,Long reviewer,boolean admin,Set<String> sources) {
        return approvals(q,reviewer,admin,sources,"pending");
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page approvals(Query q,Long reviewer,boolean admin,Set<String> sources,String scope) {
        return approvals(q,reviewer,admin,sources,scope,null);
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page approvals(Query q,Long reviewer,boolean admin,Set<String> sources,String scope,ApprovalTarget target) {
        boolean mine="mine".equals(scope), log="log".equals(scope) && admin;
        if(target!=null && !mine) throw FortressException.denied();
        var parts=new ArrayList<String>();var params=new MapSqlParameterSource("reviewer",reviewer)
                .addValue("approvalNow",Timestamp.from(clock.instant()),Types.TIMESTAMP);
        if(target!=null) params.addValue("endpointId",target.endpointId()).addValue("ipId",target.ipId());
        for(String source:List.of("ssh","database","desktop")) {
            if(!sources.contains(source))continue;
            String protocol=source.equals("ssh")?"'ssh'":"COALESCE(e.protocol,'"+source+"')";
            String scopeFilter=mine?" WHERE a.user_id=:reviewer":log?"":" WHERE CONCAT(',',a.reviewer_ids,',') LIKE :assignedReviewer";
            if(target!=null) scopeFilter+=" AND a.endpoint_id=:endpointId AND a.asset_ip_id=:ipId";
            parts.add("SELECT '"+source+"' AS source,a.id,a.user_id,a.asset_name,a.host_address,a.account_name,a.endpoint_id,a.asset_ip_id,a.account_id,a.reviewer_ids,"
                    +"a.reason,a.status,a.expires_at,a.requested_at,a.window_start,a.window_end,a.usage_mode,a.used_count,a.reviewer_id,a.decided_at,a.decision_reason,"
                    +"UNIX_TIMESTAMP(a.requested_at) AS requested_epoch,UNIX_TIMESTAMP(a.decided_at) AS decided_epoch,"
                    +protocol+" AS protocol,CASE "
                    +"WHEN a.cancelled_at IS NOT NULL THEN 'CANCELLED' "
                    +"WHEN a.status='PENDING' AND (a.expires_at<=:approvalNow OR a.window_end<=:approvalNow) THEN 'TIMED_OUT' "
                    +"WHEN a.status='APPROVED' AND COALESCE(a.window_end,a.expires_at)<=:approvalNow THEN 'EXPIRED' "
                    +"WHEN a.status='APPROVED' AND a.window_start>:approvalNow THEN 'SCHEDULED' ELSE a.status END AS effective_status FROM pg_"
                    +source+"_approval a LEFT JOIN bus_fortress_endpoint e ON e.id=a.endpoint_id"+scopeFilter);
        }
        if(parts.isEmpty())return page(q,List.of(),0);
        params.addValue("assignedReviewer","%,"+reviewer+",%");
        String sql="SELECT * FROM ("+String.join(" UNION ALL ",parts)+") q WHERE 1=1"+filters(q,params,true)+" ORDER BY requested_at DESC,source,id LIMIT 500 OFFSET :offset";
        var items=new ArrayList<Map<String,Object>>();long total=0,offset=0;
        // Visibility depends on current resource grants and rule reviewers, so apply it before
        // counting and paging. Scan bounded batches rather than retaining every candidate.
        while(true) {
            params.addValue("offset",offset);
            var batch=jdbc.query(sql,params,(rs,n)-> {
                var row=base(rs);row.put("reason",rs.getString("reason"));row.put("status",rs.getString("status"));row.put("effectiveStatus",rs.getString("effective_status"));
                row.put("expiresAt",rs.getTimestamp("expires_at").toInstant().toString());row.put("requestedAt",instant(rs,"requested_epoch"));
                var start=rs.getTimestamp("window_start");var end=rs.getTimestamp("window_end");
                row.put("windowStart",start==null?null:start.toInstant().toString());row.put("windowEnd",end==null?null:end.toInstant().toString());
                row.put("usageMode",rs.getString("usage_mode"));row.put("usedCount",rs.getInt("used_count"));
                row.put("reviewerId",rs.getObject("reviewer_id"));row.put("decidedAt",instant(rs,"decided_epoch"));row.put("decisionReason",rs.getString("decision_reason"));
                if(mine) row.put("accountId",rs.getString("account_id"));
                return new Candidate(row,rs.getString("endpoint_id"),rs.getString("asset_ip_id"),rs.getString("account_id"),rs.getString("reviewer_ids"));
            });
            for(var candidate:batch)if(mine||log||visible(candidate,reviewer,false)) {
                if(total>=q.offset() && items.size()<q.pageSize())items.add(candidate.row());
                total++;
            }
            if(batch.size()<500)break;
            offset+=batch.size();
        }
        return page(q,items,total);
    }
    private record Candidate(Map<String,Object> row,String endpoint,String ip,String account,String reviewers) { }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page commands(Query q,Long reviewer,boolean admin) {
        var params=new MapSqlParameterSource("reviewer","%,"+reviewer+",%");
        String sql="SELECT * FROM (SELECT c.*,c.applicant_id AS user_id,CASE WHEN c.status IN ('PENDING','APPROVED') AND c.expires_at<=CURRENT_TIMESTAMP THEN 'EXPIRED' ELSE c.status END AS effective_status FROM pg_command_approval c"+(admin?"":" WHERE CONCAT(',',c.reviewer_ids,',') LIKE :reviewer")+") q WHERE 1=1"+filters(q,params,true)+" ORDER BY created_at DESC,id LIMIT 500 OFFSET :offset";
        long total=0,offset=0;var items=new ArrayList<Map<String,Object>>();
        while(true) {
            params.addValue("offset",offset);
            var batch=jdbc.query(sql,params,(rs,n)-> {
                var row=new LinkedHashMap<String,Object>();
                for(String field:List.of("id","applicant_name","asset_name","host_address","account_name","protocol","command_text","rule_name","reason","status","effective_status"))row.put(camel(field),rs.getString(field));
                row.put("applicantId",rs.getLong("applicant_id"));row.put("createdAt",time(rs,"created_at"));row.put("expiresAt",rs.getTimestamp("expires_at").toInstant().toString());
                return new Candidate(row,rs.getString("endpoint_id"),rs.getString("asset_ip_id"),rs.getString("account_id"),rs.getString("reviewer_ids"));
            });
            for(var c:batch) {
                var row=c.row();Long owner=((Number)row.get("applicantId")).longValue();
                if(!rules.authorizedTarget(owner,c.endpoint(),c.ip(),c.account()) || !admin&&!rules.isCurrentCommandReviewer(owner,(String)row.get("protocol"),(String)row.get("commandText"),(String)row.get("ruleName"),reviewer))continue;
                if(total>=q.offset() && items.size()<q.pageSize())items.add(row);total++;
            }
            if(batch.size()<500)break;offset+=batch.size();
        }
        return page(q,items,total);
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    private static String camel(String field) {var result=new StringBuilder();boolean upper=false;for(char c:field.toCharArray())if(c=='_')upper=true;else {result.append(upper?Character.toUpperCase(c):c);upper=false;}return result.toString();}
    private boolean visible(Candidate c,Long reviewer,boolean admin) {
        Long owner=((Number)c.row().get("userId")).longValue();
        switch((String)c.row().get("source")) {
            case "ssh": {
                var a=new com.panora.gate.fortress.ssh.SshModels.Approval();a.setUserId(owner);a.setEndpointId(c.endpoint());a.setAssetIpId(c.ip());a.setAccountId(c.account());a.setReviewerIds(c.reviewers());
                return ssh.visibleToReviewer(a,reviewer,admin);
            }
            case "database": {
                var a=new com.panora.gate.fortress.database.DatabaseModels.Approval();a.setUserId(owner);a.setEndpointId(c.endpoint());a.setAssetIpId(c.ip());a.setAccountId(c.account());a.setReviewerIds(c.reviewers());
                return database.visibleToReviewer(a,reviewer,admin);
            }
            case "desktop": {
                var a=new com.panora.gate.fortress.desktop.DesktopModels.Approval();a.setUserId(owner);a.setEndpointId(c.endpoint());a.setAssetIpId(c.ip());a.setAccountId(c.account());a.setReviewerIds(c.reviewers());
                return desktop.visibleToReviewer(a,reviewer,admin);
            }
            default:return false;
        }
    }
    private String filters(Query q,MapSqlParameterSource params,boolean approvals) {
        StringBuilder sql=new StringBuilder();
        if(!q.protocol().isEmpty()) {
            var selected=switch(q.protocol()) {
                case "database" -> protocols.protocols(Family.DATABASE);
                case "desktop" -> protocols.protocols(Family.DESKTOP);
                default -> List.of(protocols.require(q.protocol()).protocol());
            };
            if(selected.isEmpty())sql.append(" AND 1=0");
            else {sql.append(" AND protocol IN (:protocols)");params.addValue("protocols",selected);}
        }
        if(!q.status().isEmpty() && !q.status().equals("ALL")) {sql.append(approvals?" AND effective_status=:status":" AND state=:status");params.addValue("status",q.status());}
        if(!q.keyword().isEmpty()) {
            sql.append(" AND (LOCATE(:keyword,LOWER(asset_name))>0 OR LOCATE(:keyword,LOWER(host_address))>0 OR LOCATE(:keyword,LOWER(account_name))>0 OR LOCATE(:keyword,CAST(user_id AS CHAR))>0");
            sql.append(approvals?" OR LOCATE(:keyword,LOWER(reason))>0":" OR LOCATE(:keyword,LOWER(user_name))>0");
            sql.append(")");params.addValue("keyword",q.keyword().toLowerCase(Locale.ROOT));
        }
        return sql.toString();
    }
    private static Map<String,Object> base(ResultSet rs)throws SQLException {
        var row=new LinkedHashMap<String,Object>();
        row.put("id",rs.getString("id"));row.put("source",rs.getString("source"));row.put("userId",rs.getLong("user_id"));row.put("assetName",rs.getString("asset_name"));
        row.put("hostAddress",rs.getString("host_address"));row.put("accountName",rs.getString("account_name"));row.put("protocol",rs.getString("protocol"));return row;
    }
    private static String time(ResultSet rs,String column)throws SQLException {var t=rs.getTimestamp(column);return t==null?null:t.toLocalDateTime().toString();}
    private static String instant(ResultSet rs,String column)throws SQLException {
        long epochSeconds=rs.getLong(column);
        return rs.wasNull()?null:Instant.ofEpochSecond(epochSeconds).toString();
    }
}
