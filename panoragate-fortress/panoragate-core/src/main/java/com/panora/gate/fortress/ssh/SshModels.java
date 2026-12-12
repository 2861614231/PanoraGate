package com.panora.gate.fortress.ssh;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import com.panora.gate.fortress.account.ManualLogin;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Data;

public final class SshModels {
    private SshModels() { }
    public static final String UNVERIFIED_HOST_FINGERPRINT = "UNVERIFIED";
    public record ConnectRequest(@NotBlank @Size(max=36) String endpointId,
            @NotBlank @Size(max=36) String ipId,@Size(max=36) String accountId,
            @Size(max=36) String approvalId,@Min(2) @Max(500) int columns,@Min(2) @Max(200) int rows,ManualLogin manualLogin,
            @JsonProperty(access=JsonProperty.Access.WRITE_ONLY) @Size(max=8192) String accountPassword, Boolean filesOnly) {
        public ConnectRequest(String endpointId,String ipId,String accountId,String approvalId,int columns,int rows,ManualLogin manualLogin,String accountPassword) {
            this(endpointId,ipId,accountId,approvalId,columns,rows,manualLogin,accountPassword,false);
        }
        public ConnectRequest(String endpointId,String ipId,String accountId,String approvalId,int columns,int rows) {
            this(endpointId,ipId,accountId,approvalId,columns,rows,null,null);
        }
        public ConnectRequest(String endpointId,String ipId,String accountId,String approvalId,int columns,int rows,ManualLogin manualLogin) {
            this(endpointId,ipId,accountId,approvalId,columns,rows,manualLogin,null);
        }
        @Override public String toString() { return "SshConnectRequest[redacted]"; }
    }
    public record HostKeyWrite(@NotBlank @Size(max=36) String ipId,@NotBlank @Size(max=64) String fingerprint) { }
    public record PolicyWrite(@NotBlank String mode,@NotNull @Size(max=200) List<@NotBlank @Size(max=2048) String> commands,
            @NotBlank String zoneId,@NotBlank String weekdays,@NotBlank String timeStart,@NotBlank String timeEnd,
            String dateFrom,String dateTo,boolean approvalRequired) { }
    public record ApprovalRequest(@NotBlank @Size(max=36) String endpointId,@NotBlank @Size(max=36) String ipId,
            @Size(max=36) String accountId,@Size(max=500) String reason,@Size(max=128) String manualUsername,
            String usageMode,java.time.Instant windowStart,java.time.Instant windowEnd) {
        public ApprovalRequest(String endpointId,String ipId,String accountId,String reason) {
            this(endpointId,ipId,accountId,reason,null,null,null,null);
        }
        public ApprovalRequest(String endpointId,String ipId,String accountId,String reason,String manualUsername) {
            this(endpointId,ipId,accountId,reason,manualUsername,null,null,null);
        }
    }
    public record ApprovalDecision(@NotNull Boolean approved,@Size(max=500) String reason) { }
    /** Server-created execution snapshot. No password, token or client-supplied identity. */
    public record Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,
                        String fingerprint,long policyRevision,String credentialVersion,boolean approvedWindow) {
        public Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,String fingerprint,long policyRevision,String credentialVersion) {
            this(userId,accountId,accountName,target,fingerprint,policyRevision,credentialVersion,false);
        }
        public Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,String fingerprint,long policyRevision) {
            this(userId,accountId,accountName,target,fingerprint,policyRevision,"");
        }
    }
    @Data public static class HostKey {
        private String endpointId,assetIpId,hostAddress,fingerprint,updatedBy;
        private int port;
        private LocalDateTime updatedAt;
    }
    @Data public static class Policy {
        private String endpointId,mode,commandsJson,zoneId,weekdays,timeStart,timeEnd,dateFrom,dateTo,updatedBy;
        private long revision;
        private boolean approvalRequired;
        private LocalDateTime updatedAt;
    }
    @Data public static class Approval {
        private String id,endpointId,assetIpId,accountId,assetName,hostAddress,accountName,reason,status,targetVersion,reviewerIds;
        private Long userId,reviewerId;
        private long policyRevision;
        private LocalDateTime requestedAt,decidedAt;
        private java.time.Instant expiresAt,windowStart,windowEnd;
        private String usageMode;
        private int usedCount;
        private LocalDateTime cancelledAt;
        private String decisionReason;
    }
    @Data public static class Session {
        private String entryType;
        private String id,endpointId,assetIpId,accountId,assetName,hostAddress,accountName,fingerprint,clientIp,state,closeReason,recordingState;
        private Long userId;
        private int port;
        private LocalDateTime startedAt,endedAt;
    }
}
