package com.panora.gate.fortress.mapper;

import java.time.LocalDateTime;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.*;

public interface SftpAuditMapper {
    @Data class Event {
        private Long id, grantId, transferredBytes;
        private String sessionId, operation, sourcePath, targetPath, status, sha256;
        private LocalDateTime startedAt, endedAt;
    }
    @Insert("INSERT INTO pg_sftp_event(session_id,grant_id,operation,source_path,target_path,status) VALUES(#{sessionId},#{grantId},#{operation},#{sourcePath},#{targetPath},'RUNNING')")
    @Options(useGeneratedKeys=true,keyProperty="id")
    int start(Event event);
    @Update("UPDATE pg_sftp_event SET status=#{status},transferred_bytes=#{transferredBytes},sha256=#{sha256},ended_at=CURRENT_TIMESTAMP(6) WHERE id=#{id} AND status='RUNNING'")
    int finish(Event event);
    @Update("UPDATE pg_sftp_event SET status='INTERRUPTED',ended_at=CURRENT_TIMESTAMP(6) WHERE status='RUNNING'")
    int recover();
    @Select("SELECT * FROM pg_sftp_event WHERE session_id=#{sessionId} AND id < #{before} ORDER BY id DESC LIMIT 100")
    List<Event> events(@Param("sessionId") String sessionId,@Param("before") long before);
}
