package com.panora.gate.fortress.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;

/** API write models; persistence fields and credential keys are never bindable. */
public final class FortressRequests {
    private FortressRequests() { }
    public record AssetCreate(@NotBlank @Size(max=128) String assetName, @Size(max=64) String systemType,
            @NotBlank @Size(max=64) String address, String protocol, Integer port, @Size(max=500) String remark,
            @Size(max=36) String assetGroupId, @Size(min=1,max=24) List<@NotNull @Valid InitialEndpoint> endpoints,
            Boolean enabled) {
        public AssetCreate(String assetName, String systemType, String address, String protocol, int port, String remark) {
            this(assetName, systemType, address, protocol, port, remark, null, null, null);
        }
    }
    public record InitialEndpoint(@NotBlank String protocol, @Min(1) @Max(65535) int port) { }
    public record AssetUpdate(@NotBlank @Size(max=128) String assetName, @Size(max=64) String systemType,
            @NotNull Boolean enabled, @Size(max=500) String remark, @Size(max=36) String assetGroupId,
            @Size(max=64) String address, @Size(min=1,max=24) List<@NotNull @Valid InitialEndpoint> endpoints) {
        public AssetUpdate(String assetName, String systemType, Boolean enabled, String remark, String assetGroupId) {
            this(assetName, systemType, enabled, remark, assetGroupId, null, null);
        }
        public AssetUpdate(String assetName, String systemType, Boolean enabled, String remark) {
            this(assetName, systemType, enabled, remark, null);
        }
    }
    public record HostGroup(String id, String parentId, String groupName) { }
    public record GroupCreate(@NotBlank @Size(max=128) String groupName, @Size(max=36) String parentId) { }
    public record GroupRename(@NotBlank @Size(max=128) String groupName) { }
    public record HostSpec(@Size(max=128) String serialNumber, @Size(max=128) String manufacturer,
            @Size(max=128) String deviceModel, @Size(max=128) String systemName, @Size(max=128) String cpuModel,
            @Positive @Max(65535) Integer cpuCores, @Positive @Max(65535) Integer cpuThreads,
            @Size(max=64) String cpuSpeed, @Size(max=64) String memorySize, @Size(max=64) String diskSize,
            @Size(max=64) String uploadBandwidth, @Size(max=64) String downloadBandwidth,
            @Size(max=128) String publicAddress, @Size(max=128) String privateAddress,
            @Size(max=128) String ownerName, LocalDate provisionedOn, LocalDate expiresOn) { }
    public record IpCreate(@NotBlank @Size(max=64) String address) { }
    public record EndpointWrite(@NotBlank @Size(max=128) String name, @NotBlank String protocol,
            @Min(1) @Max(65535) int port, @NotBlank String defaultIpId, @NotNull Boolean enabled) { }
    public record Enabled(@NotNull Boolean enabled) { }
    public record AccountWrite(@NotBlank String endpointId, @NotBlank @Size(max=128) String account,
            @Size(max=8192) String password, @Size(max=32768) String paramJson) {
        @Override public String toString() { return "AccountWrite[redacted]"; }
    }
    public record RoleWrite(@NotBlank @Size(max=128) String roleName, @NotNull Boolean enabled,
            @Size(max=500) String remark) { }
    public record MemberBatch(@NotEmpty @Size(max=100) List<@NotNull @Positive Long> userIds) { }
    public record GrantWrite(@NotBlank String endpointId, @Size(min=1,max=36) String assetIpId,
            @NotEmpty @Size(max=100) List<@NotBlank String> accountIds) { }
    public record GrantUpdate(Boolean manualLogin,
            @NotNull @Size(max=100) List<@NotBlank @Size(max=36) String> addAccountIds,
            @NotNull @Size(max=100) List<@NotBlank @Size(max=36) String> removeAccountIds) { }
}
