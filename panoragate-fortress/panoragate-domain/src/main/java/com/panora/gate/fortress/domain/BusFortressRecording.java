package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BusFortressRecording extends BaseEntity {
    private String recordingId; // 录像UUID
    private String sessionId;   // 关联的会话ID
    private Long userId;        // 用户ID
    private String recordingData;// .cast 录像文件内容(JSON文本)
    private String fileName;    // 原始文件名
    private Long size;          // 文件大小
    private String startTime; // 录像开始时间
    private String endTime; // 录像结束时间
}
