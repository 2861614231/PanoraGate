package com.panora.gate.fortress.rules;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;
import lombok.Data;

public final class RuleModels {
    private RuleModels() { }
    public record GroupWrite(@NotBlank @Size(max=128) String groupName,
            boolean enabled,int priority,@Size(max=500) String remark) { }
    public record RuleWrite(@NotBlank @Size(max=128) String ruleName,@NotBlank String ruleType,
            @NotBlank @Size(max=8192) String ruleContent,boolean enabled,int priority) { }
    public record GlobalRuleWrite(@NotBlank @Size(max=128) String ruleName,@NotBlank String ruleType,
            @NotBlank @Size(max=8192) String ruleContent,boolean enabled,int priority) { }
    public record BindingWrite(@NotNull List<@NotBlank @Size(max=36) String> groupIds) { }
    public record CommandDecisionWrite(@NotNull Boolean approved) { }
    public record CommandResumeWrite(@NotBlank @Size(max=36) String approvalId) { }
    @Data public static class Group {
        private String id,groupName,remark,createdBy,updatedBy;
        private boolean enabled;
        private int priority;
        private long revision;
        private int ruleCount;
        private int enabledRuleCount;
        private LocalDateTime createdAt,updatedAt;
    }
    @Data public static class Rule {
        private String id,groupId,groupName,ruleName,ruleType,ruleContent;
        private boolean enabled;
        private int priority;
        private LocalDateTime createdAt,updatedAt;
    }
    @Data public static class Binding {
        private String groupId,groupName;
        private Long roleId;
        private int priority;
        private boolean groupEnabled;
        private int ruleCount;
    }
    @Data public static class GlobalRule {
        private String id,ruleName,ruleType,ruleContent,updatedBy;
        private boolean enabled;
        private int priority;
        private LocalDateTime createdAt,updatedAt;
    }
    @Data public static class CommandApproval {
        private String id,applicantName,reviewerIds,sessionId,endpointId,assetIpId,accountId,assetName,hostAddress,
                accountName,protocol,commandText,ruleName,ruleRevision,reason,status;
        private Long applicantId,reviewerId;
        private Instant expiresAt;
        private LocalDateTime createdAt,decidedAt;
    }
    public record PendingCommandApproval(String id,String status,Instant expiresAt,String ruleName) { }
}
