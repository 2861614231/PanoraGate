package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.domain.*;
import com.panora.gate.fortress.model.FortressRequests.HostGroup;
import com.panora.gate.fortress.model.FortressRequests.HostSpec;
import org.apache.ibatis.annotations.Param;
import java.util.List;
import java.util.Set;

public interface FortressAssetMapper {
    List<BusFortressAsset> list(@Param("keyword") String keyword);
    List<BusFortressAsset> accountAssetPage(@Param("keyword") String keyword, @Param("groupIds") Set<String> groupIds,
            @Param("ungrouped") boolean ungrouped, @Param("enabled") Boolean enabled, @Param("limit") int limit, @Param("offset") long offset);
    long accountAssetEnabledCount(@Param("keyword") String keyword, @Param("groupIds") Set<String> groupIds,
            @Param("ungrouped") boolean ungrouped, @Param("enabled") boolean enabled);
    List<BusFortressAssetIp> accountAssetIps(@Param("assetIds") List<String> assetIds);
    List<BusFortressAsset> grantCandidatePage(@Param("keyword") String keyword, @Param("protocol") String protocol,
            @Param("groupIds") Set<String> groupIds, @Param("ungrouped") boolean ungrouped,
            @Param("limit") int limit, @Param("offset") long offset);
    long grantCandidateCount(@Param("keyword") String keyword, @Param("protocol") String protocol,
            @Param("groupIds") Set<String> groupIds, @Param("ungrouped") boolean ungrouped);
    List<BusFortressAssetIp> grantCandidateIps(@Param("assetIds") List<String> assetIds);
    List<BusFortressEndpoint> grantCandidateProtocols(@Param("assetIds") List<String> assetIds);
    BusFortressAsset findAsset(String id);
    String lockAsset(String id);
    List<HostGroup> hostGroups();
    HostGroup hostGroup(String id);
    int insertHostGroup(HostGroup group);
    int renameHostGroup(@Param("id") String id, @Param("name") String name);
    int deleteHostGroup(String id);
    int countGroupContents(String id);
    HostSpec hostSpec(String assetId);
    int deleteHostSpec(String assetId);
    int insertHostSpec(@Param("assetId") String assetId, @Param("spec") HostSpec spec);
    List<BusFortressAssetIp> ips(String assetId);
    BusFortressAssetIp findIp(String id);
    List<BusFortressEndpoint> endpoints(String assetId);
    BusFortressEndpoint findEndpoint(String id);
    int insertAsset(BusFortressAsset asset);
    int updateAsset(BusFortressAsset asset);
    int insertIp(BusFortressAssetIp ip);
    int setIpEnabled(@Param("id") String id, @Param("enabled") boolean enabled);
    int insertEndpoint(BusFortressEndpoint endpoint);
    int updateEndpoint(BusFortressEndpoint endpoint);
    int updateEndpointPort(@Param("id") String id, @Param("port") int port);
    int replaceDefaultIp(@Param("assetId") String assetId, @Param("oldId") String oldId, @Param("newId") String newId);
    int deleteAsset(String id);
    int deleteAssetEndpoints(String assetId);
    int deleteIp(String id);
    int deleteEndpoint(String id);
    String lockEndpoint(String id);
    String lockFirstEndpointAccount(String endpointId);
    int countDefaultIpReferences(String ipId);
}
