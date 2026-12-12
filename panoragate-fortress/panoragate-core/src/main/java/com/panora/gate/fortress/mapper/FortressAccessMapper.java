package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.domain.*;
import com.panora.gate.fortress.model.*;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import org.apache.ibatis.annotations.Param;
import java.util.List;

public interface FortressAccessMapper {
    List<BusFortressRole> roles();
    BusFortressRole role(Long roleId);
    int insertRole(BusFortressRole role);
    int updateRole(BusFortressRole role);
    int deleteRole(Long roleId);
    List<RoleMember> members(Long roleId);
    List<RoleMember> candidates(@Param("keyword") String keyword);
    List<RoleMember> auditorCandidatePage(@Param("keyword") String keyword, @Param("limit") int limit, @Param("offset") long offset);
    long auditorCandidateCount(@Param("keyword") String keyword);
    List<RoleMember> auditorsById(@Param("ids") List<Long> ids);
    List<RoleMember> candidatePage(@Param("roleId") Long roleId, @Param("keyword") String keyword,
            @Param("limit") int limit, @Param("offset") long offset);
    long candidateCount(@Param("roleId") Long roleId, @Param("keyword") String keyword);
    boolean activeUser(Long userId);
    int addMember(@Param("roleId") Long roleId, @Param("userId") Long userId);
    int removeMember(@Param("roleId") Long roleId, @Param("userId") Long userId);
    List<ResourceGrant> grants(Long roleId);
    int saveDesktopExchange(ResourceGrant grant);
    List<ResourceGrant> desktopExchange(@Param("userId") Long userId, @Param("endpointId") String endpointId,
            @Param("ipId") String ipId, @Param("accountId") String accountId);
    int saveSftp(ResourceGrant grant);
    List<ResourceGrant> sftpGrants(@Param("userId") Long userId, @Param("endpointId") String endpointId,
            @Param("ipId") String ipId, @Param("accountId") String accountId);
    Long lockRole(Long roleId);
    int addGrant(ResourceGrant grant);
    int addManualGrant(@Param("roleId") Long roleId, @Param("endpointId") String endpointId);
    int removeEndpointGrant(@Param("roleId") Long roleId, @Param("endpointId") String endpointId, @Param("accountId") String accountId);
    Long manualGrant(@Param("userId") Long userId, @Param("endpointId") String endpointId, @Param("ipId") String ipId);
    int removeIpGrants(ResourceGrant sharedGrant);
    int removeGrant(@Param("roleId") Long roleId, @Param("grantId") Long grantId);
    List<AuthorizedConnectionTarget> targets(@Param("userId") Long userId,
            @Param("endpointId") String endpointId, @Param("ipId") String ipId);
    List<com.panora.gate.fortress.dto.FortressAccountView> authorizedAccounts(@Param("userId") Long userId,
            @Param("endpointId") String endpointId, @Param("ipId") String ipId);
    BusFortressAccount credential(@Param("userId") Long userId, @Param("endpointId") String endpointId,
            @Param("ipId") String ipId, @Param("accountId") String accountId, @Param("protocol") String protocol);
}
