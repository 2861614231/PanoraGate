package com.panora.gate.fortress.service;

import com.panora.gate.fortress.domain.*;
import com.panora.gate.fortress.dto.FortressAccountView;
import com.panora.gate.fortress.mapper.*;
import com.panora.gate.fortress.model.*;
import com.panora.gate.fortress.model.FortressRequests.*;
import com.panora.gate.fortress.spi.ConnectionTargetResolver;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FortressAccessService implements ConnectionTargetResolver {
    private final FortressAccessMapper mapper;
    private final FortressAccountMapper accounts;
    private final FortressAssetService assets;
    public FortressAccessService(FortressAccessMapper mapper, FortressAccountMapper accounts, FortressAssetService assets) {
        this.mapper=mapper; this.accounts=accounts; this.assets=assets;
    }
    public List<BusFortressRole> roles() { return mapper.roles(); }
    public BusFortressRole requireRole(Long id) { var role=mapper.role(id); if (role==null) throw FortressException.missing(); return role; }
    @Transactional public BusFortressRole createRole(RoleWrite request) {
        var role=new BusFortressRole(); apply(role, request); mapper.insertRole(role); return requireRole(role.getRoleId());
    }
    @Transactional public void updateRole(Long id, RoleWrite request) { var role=requireRole(id); apply(role,request); mapper.updateRole(role); }
    @Transactional public void deleteRole(Long id) { requireRole(id); mapper.deleteRole(id); }
    public List<RoleMember> members(Long id) { requireRole(id); return mapper.members(id); }
    /** Restricted to fortress role editors, so user selection does not require platform user administration. */
    public List<RoleMember> candidates(String keyword) { return mapper.candidates(keyword); }
    public record MemberPage(List<RoleMember> items, long total) { }
    @Transactional(readOnly=true)
    public MemberPage auditorCandidates(String keyword, int pageNum, int pageSize) {
        var query = new FortressListService.Query(pageNum, pageSize, null, null, keyword);
        long total = mapper.auditorCandidateCount(query.keyword());
        return new MemberPage(query.offset() >= total ? List.of() : mapper.auditorCandidatePage(query.keyword(), query.pageSize(), query.offset()), total);
    }
    public List<RoleMember> auditorsById(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1))
            throw FortressException.invalid("请选择 1 至 100 个有效的用户 ID 查询");
        return mapper.auditorsById(ids.stream().distinct().toList());
    }
    @Transactional(readOnly=true)
    public MemberPage candidatePage(Long id, String keyword, int pageNum, int pageSize) {
        requireRole(id);
        var query = new FortressListService.Query(pageNum, pageSize, null, null, keyword);
        return new MemberPage(mapper.candidatePage(id, query.keyword(), query.pageSize(), query.offset()),
                mapper.candidateCount(id, query.keyword()));
    }
    @Transactional public void addMembers(Long id, MemberBatch request) {
        requireRole(id);
        for (Long userId : new LinkedHashSet<>(request.userIds())) {
            if (!mapper.activeUser(userId)) throw FortressException.invalid("请选择启用的有效用户");
            mapper.addMember(id, userId);
        }
    }
    @Transactional public void removeMembers(Long id, MemberBatch request) {
        requireRole(id);
        for (Long userId : new LinkedHashSet<>(request.userIds())) mapper.removeMember(id, userId);
    }
    @Transactional public void addMember(Long id, Long userId) {
        requireRole(id); if (!mapper.activeUser(userId)) throw FortressException.invalid("请选择启用的有效用户"); mapper.addMember(id,userId);
    }
    @Transactional public void removeMember(Long id, Long userId) { requireRole(id); mapper.removeMember(id,userId); }
    public List<ResourceGrant> grants(Long id) { requireRole(id); return mapper.grants(id); }
    @Transactional public void addGrants(Long id, GrantWrite request) {
        if (mapper.lockRole(id) == null) throw FortressException.missing();
        var endpoint = assets.requireEndpoint(request.endpointId());
        boolean shared = request.assetIpId() == null;
        if (!shared) assets.requireIp(endpoint.getFortressAssetId(), request.assetIpId());
        addAccountGrants(id, endpoint, request.assetIpId(), request.accountIds());
    }
    @Transactional public List<ResourceGrant> updateGrants(Long id, String endpointId, GrantUpdate request) {
        if (mapper.lockRole(id) == null) throw FortressException.missing();
        var endpoint = assets.requireEndpoint(endpointId);
        if (!Collections.disjoint(request.addAccountIds(), request.removeAccountIds()))
            throw FortressException.invalid("不能同时授权和撤销同一账号");
        addAccountGrants(id, endpoint, null, request.addAccountIds());
        for (String accountId : new LinkedHashSet<>(request.removeAccountIds()))
            mapper.removeEndpointGrant(id, endpointId, accountId);
        if (Boolean.TRUE.equals(request.manualLogin())) mapper.addManualGrant(id, endpointId);
        if (Boolean.FALSE.equals(request.manualLogin())) mapper.removeEndpointGrant(id, endpointId, null);
        return mapper.grants(id).stream().filter(grant -> endpointId.equals(grant.getEndpointId())).toList();
    }
    private void addAccountGrants(Long id, BusFortressEndpoint endpoint, String ipId, List<String> accountIds) {
        boolean shared = ipId == null;
        for (String accountId : new LinkedHashSet<>(accountIds)) {
            var account = accounts.stored(accountId);
            if (account == null || !endpoint.getId().equals(account.getFortressEndpointId()))
                throw FortressException.invalid("授权账号必须属于所选入口");
            var grant = new ResourceGrant();
            grant.setRoleId(id);
            grant.setEndpointId(endpoint.getId());
            grant.setAssetIpId(ipId);
            grant.setAccountId(accountId);
            grant.setSharedIps(shared ? Boolean.TRUE : null);
            mapper.addGrant(grant);
            if (shared) mapper.removeIpGrants(grant);
        }
    }
    @Transactional public void removeGrant(Long id, Long grantId) {
        if (mapper.lockRole(id) == null || mapper.removeGrant(id, grantId) != 1) throw FortressException.missing();
    }
    @Override public AuthorizedConnectionTarget resolve(Long userId, String endpointId, String ipId) {
        if (userId==null || endpointId==null || endpointId.isBlank()) throw FortressException.denied();
        if (ipId==null || ipId.isBlank()) {
            var endpoint=assets.requireEndpoint(endpointId); ipId=endpoint.getDefaultIpId();
        }
        var targets=mapper.targets(userId,endpointId,ipId);
        if (targets.size()!=1) throw FortressException.denied(); return targets.getFirst();
    }
    @Override public List<AuthorizedConnectionTarget> listAuthorizedEndpoints(Long userId) {
        if (userId==null) throw FortressException.denied(); return mapper.targets(userId,null,null);
    }
    public List<HostGroup> authorizedTargetGroups(List<AuthorizedConnectionTarget> targets) {
        if (targets.stream().noneMatch(target -> target.getAssetGroupId() != null)) return List.of();
        var allGroups = assets.hostGroups();
        var byId = new HashMap<String, HostGroup>();
        for (var group : allGroups) byId.put(group.id(), group);
        var visible = new HashSet<String>();
        for (var target : targets) {
            var group = byId.get(target.getAssetGroupId());
            while (group != null && visible.add(group.id())) group = byId.get(group.parentId());
        }
        return allGroups.stream().filter(group -> visible.contains(group.id())).toList();
    }
    @Override public List<BusFortressAssetIp> listAuthorizedIps(Long userId, String endpointId) {
        if (userId==null || endpointId==null) throw FortressException.denied();
        return mapper.targets(userId,endpointId,null).stream().map(t -> assets.requireIp(t.getFortressAssetId(),t.getFortressAssetIpId())).toList();
    }
    public List<FortressAccountView> authorizedAccounts(Long userId,String endpointId,String ipId) {
        var target=resolve(userId,endpointId,ipId);
        return mapper.authorizedAccounts(userId,target.getFortressEndpointId(),target.getFortressAssetIpId());
    }
    private void apply(BusFortressRole role,RoleWrite request) {
        role.setRoleName(request.roleName().trim()); role.setStatus(request.enabled()?"0":"1"); role.setRemark(request.remark());
    }
}
