package com.panora.gate.fortress.desktop;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import com.panora.gate.fortress.account.ManualLogin;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Data;

public final class DesktopModels {
    private DesktopModels() { }
    public record ConnectRequest(@NotBlank @Size(max=36) String endpointId,
            @NotBlank @Size(max=36) String ipId,@Size(max=36) String accountId,
            @Size(max=36) String approvalId, @Min(640) @Max(3840) int width, @Min(480) @Max(2160) int height,ManualLogin manualLogin,
            @JsonProperty(access=JsonProperty.Access.WRITE_ONLY) @Size(max=8192) String accountPassword) {
        public ConnectRequest(String endpointId,String ipId,String accountId,String approvalId,int width,int height) {
            this(endpointId,ipId,accountId,approvalId,width,height,null,null);
        }
        public ConnectRequest(String endpointId,String ipId,String accountId,String approvalId,int width,int height,ManualLogin manualLogin) {
            this(endpointId,ipId,accountId,approvalId,width,height,manualLogin,null);
        }
        @Override public String toString() { return "DesktopConnectRequest[redacted]"; }
    }
    public record PolicyWrite(@NotBlank String zoneId,@NotBlank String weekdays,@NotBlank String timeStart,@NotBlank String timeEnd,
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
    public record Exchange(boolean clipboardUpload,boolean clipboardDownload,boolean rdpDrive) {
        public static final Exchange NONE=new Exchange(false,false,false);
    }
    /** Server-created execution snapshot. No password, token or client-supplied identity. */
    public record Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,
                        String credentialVersion,long policyRevision,boolean approvedWindow,Exchange exchange) {
        public Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,String credentialVersion,long policyRevision,boolean approvedWindow) {
            this(userId,accountId,accountName,target,credentialVersion,policyRevision,approvedWindow,Exchange.NONE);
        }
        public Grant(Long userId,String accountId,String accountName,AuthorizedConnectionTarget target,String credentialVersion,long policyRevision) {
            this(userId,accountId,accountName,target,credentialVersion,policyRevision,false);
        }
    }
    @Data public static class Policy {
        private String endpointId,zoneId,weekdays,timeStart,timeEnd,dateFrom,dateTo,updatedBy;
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
        private String id,endpointId,assetIpId,accountId,assetName,hostAddress,accountName,protocol,clientIp,state,closeReason,recordingState;
        private long recordingBytes;
        private Long userId;
        private int port;
        private LocalDateTime startedAt,endedAt;
    }
}
