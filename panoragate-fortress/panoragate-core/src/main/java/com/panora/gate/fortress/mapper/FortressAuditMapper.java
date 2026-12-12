package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.service.FortressAuditEvent;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface FortressAuditMapper {
    @Insert("""
            <script>
            INSERT INTO pg_fortress_audit_event(source,session_id,user_id,attempt_id,phase,protocol,
                command_text,reply_text,outcome,command_source,content_type,content_truncated,time_offset)
            SELECT #{source},id,user_id,#{event.attemptId},#{event.phase},#{event.protocol},
                #{event.commandText},#{event.replyText},#{event.outcome},#{event.commandSource},
                #{event.contentType},#{event.contentTruncated},#{event.timeOffset}
            FROM
            <choose>
                <when test="source == 'SSH'">pg_ssh_session</when>
                <when test="source == 'DATABASE'">pg_database_session</when>
                <when test="source == 'DESKTOP'">pg_desktop_session</when>
            </choose>
            WHERE id=#{event.sessionId}
            <if test="owner != null">AND user_id=#{owner}</if>
            </script>
            """)
    @Options(useGeneratedKeys=true,keyProperty="event.id",keyColumn="id")
    int insertEvent(@Param("source") String source,@Param("owner") Long owner,@Param("event") FortressAuditEvent event);

    @Select("""
            SELECT id,session_id,attempt_id,phase,protocol,command_text,reply_text,outcome,
                command_source,content_type,content_truncated,time_offset,created_at
            FROM pg_fortress_audit_event
            WHERE source=#{source} AND session_id=#{sessionId} AND id > #{afterId}
            ORDER BY id LIMIT 200
            """)
    List<FortressAuditEvent> events(@Param("source") String source,@Param("sessionId") String sessionId,@Param("afterId") long afterId);

    @Select("""
            SELECT id,session_id,phase,protocol,command_text,reply_text,outcome,
                command_source,content_type,content_truncated,time_offset,created_at
            FROM pg_fortress_audit_event
            WHERE source=#{source} AND session_id=#{sessionId} AND id > #{afterId}
              AND phase IN ('ATTEMPT','BLOCKED')
            ORDER BY id LIMIT #{limit}
            """)
    List<FortressAuditEvent> commandHeads(@Param("source") String source,@Param("sessionId") String sessionId,
                                         @Param("afterId") long afterId,@Param("limit") int limit);

    @Select("""
            SELECT id,session_id,attempt_id,phase,protocol,command_text,reply_text,outcome,
                command_source,content_type,content_truncated,time_offset,created_at
            FROM pg_fortress_audit_event
            WHERE source=#{source} AND session_id=#{sessionId} AND attempt_id=#{commandId} AND id > #{commandId}
              AND phase IN ('RECORDED','RESULT') AND (phase='RESULT' OR TRIM(command_text) <> '')
            ORDER BY CASE WHEN phase='RESULT' THEN 0 ELSE 1 END,id LIMIT #{limit}
            """)
    List<FortressAuditEvent> commandEvents(@Param("source") String source,@Param("sessionId") String sessionId,
                                          @Param("commandId") long commandId,@Param("limit") int limit);
}
