package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.ssh.SshModels.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

public interface SshMapper {
    @Select("SELECT * FROM pg_ssh_host_key WHERE endpoint_id=#{endpointId} AND asset_ip_id=#{ipId}")
    HostKey hostKey(@Param("endpointId") String endpointId,@Param("ipId") String ipId);
    @Select("SELECT * FROM pg_ssh_host_key WHERE endpoint_id=#{endpointId} ORDER BY asset_ip_id")
    List<HostKey> hostKeys(String endpointId);
    @Delete("DELETE FROM pg_ssh_host_key WHERE endpoint_id=#{endpointId} AND asset_ip_id=#{ipId}")
    int deleteHostKey(@Param("endpointId") String endpointId,@Param("ipId") String ipId);
    @Insert("INSERT INTO pg_ssh_host_key(endpoint_id,asset_ip_id,host_address,port,fingerprint,updated_by) VALUES(#{endpointId},#{assetIpId},#{hostAddress},#{port},#{fingerprint},#{updatedBy})")
    void insertHostKey(HostKey key);
    @Select("SELECT * FROM pg_ssh_policy WHERE endpoint_id=#{endpointId}") Policy policy(String endpointId);
    @Insert("INSERT INTO pg_ssh_policy(endpoint_id,revision,mode,commands_json,zone_id,weekdays,time_start,time_end,date_from,date_to,approval_required,updated_by) VALUES(#{endpointId},1,#{mode},#{commandsJson},#{zoneId},#{weekdays},#{timeStart},#{timeEnd},#{dateFrom},#{dateTo},#{approvalRequired},#{updatedBy})")
    void insertPolicy(Policy policy);
    @Update("UPDATE pg_ssh_policy SET revision=revision+1,mode=#{mode},commands_json=#{commandsJson},zone_id=#{zoneId},weekdays=#{weekdays},time_start=#{timeStart},time_end=#{timeEnd},date_from=#{dateFrom},date_to=#{dateTo},approval_required=#{approvalRequired},updated_by=#{updatedBy},updated_at=CURRENT_TIMESTAMP WHERE endpoint_id=#{endpointId}")
    int updatePolicy(Policy policy);
    @Insert("INSERT INTO pg_ssh_approval(id,user_id,endpoint_id,asset_ip_id,account_id,asset_name,host_address,account_name,policy_revision,reason,status,expires_at,target_version,usage_mode,window_start,window_end,used_count,reviewer_ids) VALUES(#{id},#{userId},#{endpointId},#{assetIpId},#{accountId},#{assetName},#{hostAddress},#{accountName},#{policyRevision},#{reason},'PENDING',#{expiresAt},#{targetVersion},#{usageMode},#{windowStart},#{windowEnd},#{usedCount},#{reviewerIds})")
    void insertApproval(Approval approval);
    @Select("SELECT user_id FROM sys_user WHERE user_id=#{userId} AND status='0' AND del_flag='0' FOR UPDATE")
    Long lockApprovalApplicant(@Param("userId") Long userId);
    @Select("""
        SELECT * FROM pg_ssh_approval WHERE user_id=#{request.userId} AND endpoint_id=#{request.endpointId}
          AND asset_ip_id=#{request.assetIpId} AND account_id=#{request.accountId} AND usage_mode=#{request.usageMode}
          AND window_start=#{request.windowStart} AND window_end=#{request.windowEnd} AND status='PENDING'
          AND cancelled_at IS NULL AND expires_at>#{now} AND policy_revision=#{request.policyRevision}
          AND target_version=#{request.targetVersion} AND COALESCE(reviewer_ids,'')=COALESCE(#{request.reviewerIds},'')
        ORDER BY requested_at DESC,id LIMIT 1 FOR UPDATE
        """)
    Approval matchingPending(@Param("request") Approval request,@Param("now") java.time.Instant now);
    @Select("SELECT * FROM pg_ssh_approval WHERE id=#{id}") Approval approval(String id);
    @Select("<script>SELECT * FROM pg_ssh_approval <where><if test='userId != null'>user_id=#{userId}</if><if test='reviewerId != null'>AND (reviewer_ids IS NULL OR CONCAT(',',reviewer_ids,',') LIKE CONCAT('%,',CAST(#{reviewerId} AS CHAR),',%'))</if></where> ORDER BY requested_at DESC,id LIMIT 200</script>")
    List<Approval> approvals(@Param("userId") Long userId,@Param("reviewerId") Long reviewerId);
    @Update("UPDATE pg_ssh_approval SET status=#{status},reviewer_id=#{reviewerId},decision_reason=#{reason},decided_at=CURRENT_TIMESTAMP WHERE id=#{id} AND status='PENDING' AND cancelled_at IS NULL AND expires_at > #{now} AND (window_end IS NULL OR window_end > #{now}) AND ((reviewer_ids IS NULL AND user_id != #{reviewerId}) OR CONCAT(',',reviewer_ids,',') LIKE CONCAT('%,',#{reviewerId},',%'))")
    int decideApproval(@Param("id") String id,@Param("reviewerId") Long reviewerId,@Param("status") String status,@Param("now") java.time.Instant now,@Param("reason") String reason);
    @Update("UPDATE pg_ssh_approval SET cancelled_at=#{now} WHERE id=#{id} AND user_id=#{userId} AND status='PENDING' AND cancelled_at IS NULL AND expires_at>#{now} AND (window_end IS NULL OR window_end>#{now})")
    int cancelApproval(@Param("id") String id,@Param("userId") Long userId,@Param("now") java.time.Instant now);
    @Update("UPDATE pg_ssh_approval SET status=CASE WHEN usage_mode='window' THEN 'APPROVED' ELSE 'USED' END,used_count=used_count+1 WHERE id=#{id} AND status='APPROVED' AND ((window_start <= #{now} AND window_end > #{now}) OR (window_start IS NULL AND window_end IS NULL AND expires_at > #{now}))")
    int consumeApproval(@Param("id") String id,@Param("now") java.time.Instant now);
    @Insert("INSERT INTO pg_ssh_session(id,user_id,endpoint_id,asset_ip_id,account_id,asset_name,host_address,port,account_name,fingerprint,client_ip,entry_type,state,recording_state) VALUES(#{id},#{userId},#{endpointId},#{assetIpId},#{accountId},#{assetName},#{hostAddress},#{port},#{accountName},#{fingerprint},#{clientIp},#{entryType},'CONNECTING','PENDING')")
    void insertSession(Session session);
    @Select("SELECT * FROM pg_ssh_session WHERE id=#{id}") Session session(String id);
    @Select("<script>SELECT * FROM pg_ssh_session <if test='userId != null'>WHERE user_id=#{userId}</if> ORDER BY started_at DESC,id LIMIT 200</script>")
    List<Session> sessions(@Param("userId") Long userId);
    @Update("UPDATE pg_ssh_session SET state='ACTIVE',recording_state=CASE WHEN entry_type='WEB_SFTP' THEN 'NONE' ELSE 'RECORDING' END,connected_at=CURRENT_TIMESTAMP(6) WHERE id=#{id} AND state='CONNECTING'") int activateSession(String id);
    @Update("UPDATE pg_ssh_session SET state=#{state},close_reason=#{reason},recording_state=CASE WHEN entry_type='WEB_SFTP' THEN 'NONE' ELSE #{recordingState} END,ended_at=CURRENT_TIMESTAMP WHERE id=#{id} AND state IN ('CONNECTING','ACTIVE')")
    int closeSession(@Param("id") String id,@Param("state") String state,@Param("reason") String reason,@Param("recordingState") String recordingState);
    @Update("UPDATE pg_ssh_session SET state='FAILED',close_reason='SERVER_RESTART',recording_state=CASE WHEN entry_type='WEB_SFTP' THEN 'NONE' ELSE 'INTERRUPTED' END,ended_at=CURRENT_TIMESTAMP WHERE state IN ('CONNECTING','ACTIVE')") int recoverSessions();

    @Select("SELECT id FROM pg_ssh_session WHERE state IN ('CLOSED','FAILED') AND ended_at < TIMESTAMPADD(DAY,-#{days},CURRENT_TIMESTAMP) AND recording_state IN ('READY','INTERRUPTED','FAILED','EXPIRE_PENDING') ORDER BY ended_at,id LIMIT #{limit}")
    List<String> expiredRecordings(@Param("days") int days,@Param("limit") int limit);
    @Update("UPDATE pg_ssh_session SET recording_state='EXPIRE_PENDING' WHERE id=#{id} AND state IN ('CLOSED','FAILED') AND ended_at < TIMESTAMPADD(DAY,-#{days},CURRENT_TIMESTAMP) AND recording_state IN ('READY','INTERRUPTED','FAILED','EXPIRE_PENDING')")
    int claimExpiredRecording(@Param("id") String id,@Param("days") int days);
    @Update("UPDATE pg_ssh_session SET recording_state='EXPIRED' WHERE id=#{id} AND state IN ('CLOSED','FAILED') AND recording_state='EXPIRE_PENDING'")
    int finishExpiredRecording(String id);
}
