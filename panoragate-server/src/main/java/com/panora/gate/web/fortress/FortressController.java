package com.panora.gate.web.fortress;

import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.model.FortressRequests.*;
import com.panora.gate.fortress.service.*;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.enums.BusinessType;
import com.panora.gate.common.utils.SecurityUtils;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress")
public class FortressController {
    private final FortressAssetService assets;
    private final FortressAccountService accounts;
    private final FortressAccessService access;
    private final AccountParamSchemaRegistry schemas;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.panora.gate.fortress.ssh.SshAccessService sshAccess;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.panora.gate.fortress.database.DatabaseAccessService databaseAccess;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.panora.gate.fortress.desktop.DesktopAccessService desktopAccess;
    public FortressController(FortressAssetService assets,FortressAccountService accounts,FortressAccessService access,AccountParamSchemaRegistry schemas) {
        this.assets=assets; this.accounts=accounts; this.access=access; this.schemas=schemas;
    }
    @GetMapping("/assets")
    @PreAuthorize("@ss.hasAnyPermi('fortress:asset:list,fortress:account:list,fortress:role:edit')")
    public AjaxResult assets(@RequestParam(required=false) String keyword) { return AjaxResult.success(assets.list(keyword)); }
    @GetMapping("/account-assets") @PreAuthorize("@ss.hasPermi('fortress:account:list')")
    public AjaxResult accountAssets(@RequestParam(defaultValue="") String keyword, @RequestParam(defaultValue="") String group,
            @RequestParam(required=false) Boolean enabled, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="30") int pageSize) {
        return AjaxResult.success(assets.accountAssets(keyword, group, enabled, pageNum, pageSize));
    }
    @GetMapping("/role-asset-candidates") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    public AjaxResult grantCandidates(@RequestParam(defaultValue="") String keyword, @RequestParam(defaultValue="") String protocol,
            @RequestParam(defaultValue="") String group, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(assets.grantCandidates(keyword, protocol, group, pageNum, pageSize));
    }
    @GetMapping("/assets/{id}")
    @PreAuthorize("@ss.hasAnyPermi('fortress:asset:list,fortress:account:list,fortress:role:edit')")
    public AjaxResult asset(@PathVariable String id) { return AjaxResult.success(assets.detail(id)); }
    @PostMapping("/assets") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机资产",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createAsset(@Valid @RequestBody AssetCreate request) { return AjaxResult.success(assets.create(request,SecurityUtils.getUsername())); }
    @PutMapping("/assets/{id}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机资产",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateAsset(@PathVariable String id,@Valid @RequestBody AssetUpdate request) { assets.update(id,request,SecurityUtils.getUsername()); return AjaxResult.success(); }
    @GetMapping("/host-groups") @PreAuthorize("@ss.hasAnyPermi('fortress:asset:list,fortress:account:list')")
    public AjaxResult hostGroups() { return AjaxResult.success(assets.hostGroups()); }
    @PostMapping("/host-groups") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="主机分组",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createHostGroup(@Valid @RequestBody GroupCreate request) { return AjaxResult.success(assets.createHostGroup(request)); }
    @PutMapping("/host-groups/{id}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="主机分组",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult renameHostGroup(@PathVariable String id,@Valid @RequestBody GroupRename request) { assets.renameHostGroup(id,request); return AjaxResult.success(); }
    @DeleteMapping("/host-groups/{id}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="主机分组",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteHostGroup(@PathVariable String id) { assets.deleteHostGroup(id); return AjaxResult.success(); }
    @GetMapping("/assets/{id}/spec") @PreAuthorize("@ss.hasPermi('fortress:asset:list')")
    public AjaxResult hostSpec(@PathVariable String id) { return AjaxResult.success(assets.hostSpec(id)); }
    @PutMapping("/assets/{id}/spec") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="主机规格",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult saveHostSpec(@PathVariable String id,@Valid @RequestBody HostSpec request) { assets.saveHostSpec(id,request); return AjaxResult.success(); }
    @DeleteMapping("/assets/{id}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机资产",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteAsset(@PathVariable String id) { assets.delete(id); return AjaxResult.success(); }
    @PostMapping("/assets/{id}/ips") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机IP",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addIp(@PathVariable String id,@Valid @RequestBody IpCreate request) { return AjaxResult.success(assets.addIp(id,request)); }
    @PutMapping("/assets/{id}/ips/{ipId}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机IP",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult setIp(@PathVariable String id,@PathVariable String ipId,@Valid @RequestBody Enabled request) { assets.setIpEnabled(id,ipId,request.enabled()); return AjaxResult.success(); }
    @DeleteMapping("/assets/{id}/ips/{ipId}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机IP",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteIp(@PathVariable String id,@PathVariable String ipId) { assets.deleteIp(id,ipId); return AjaxResult.success(); }
    @PostMapping("/assets/{id}/endpoints") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机入口",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addEndpoint(@PathVariable String id,@Valid @RequestBody EndpointWrite request) { return AjaxResult.success(assets.addEndpoint(id,request)); }
    @PutMapping("/assets/{id}/endpoints/{endpointId}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机入口",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateEndpoint(@PathVariable String id,@PathVariable String endpointId,@Valid @RequestBody EndpointWrite request) { assets.updateEndpoint(id,endpointId,request); return AjaxResult.success(); }
    @DeleteMapping("/assets/{id}/endpoints/{endpointId}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="堡垒机入口",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteEndpoint(@PathVariable String id,@PathVariable String endpointId) { assets.deleteEndpoint(id,endpointId); return AjaxResult.success(); }
    @GetMapping("/accounts") @PreAuthorize("@ss.hasAnyPermi('fortress:account:list,fortress:role:edit')")
    public AjaxResult accounts(@RequestParam String endpointId) { return AjaxResult.success(accounts.list(endpointId)); }
    @GetMapping("/assets/{id}/accounts") @PreAuthorize("@ss.hasPermi('fortress:account:list')")
    public AjaxResult assetAccounts(@PathVariable String id) { return AjaxResult.success(accounts.listForAsset(id)); }
    @GetMapping("/account-schema/{protocol}") @PreAuthorize("@ss.hasPermi('fortress:account:list')")
    public AjaxResult schema(@PathVariable String protocol) { return AjaxResult.success(schemas.schemaFor(protocol)); }
    @PostMapping("/accounts") @PreAuthorize("@ss.hasPermi('fortress:account:edit')")
    @Log(title="托管账号",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createAccount(@Valid @RequestBody AccountWrite request) { return AjaxResult.success(accounts.create(request)); }
    @PutMapping("/accounts/{id}") @PreAuthorize("@ss.hasPermi('fortress:account:edit')")
    @Log(title="托管账号",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateAccount(@PathVariable String id,@Valid @RequestBody AccountWrite request) { return AjaxResult.success(accounts.update(id,request)); }
    @DeleteMapping("/accounts/{id}") @PreAuthorize("@ss.hasPermi('fortress:account:edit')")
    @Log(title="托管账号",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteAccount(@PathVariable String id,@RequestParam String endpointId) { accounts.delete(endpointId,id); return AjaxResult.success(); }
    @GetMapping("/roles") @PreAuthorize("@ss.hasPermi('fortress:role:list')")
    public AjaxResult roles() { return AjaxResult.success(access.roles()); }
    @PostMapping("/roles") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createRole(@Valid @RequestBody RoleWrite request) { return AjaxResult.success(access.createRole(request)); }
    @PutMapping("/roles/{id}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateRole(@PathVariable Long id,@Valid @RequestBody RoleWrite request) { access.updateRole(id,request); return AjaxResult.success(); }
    @DeleteMapping("/roles/{id}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteRole(@PathVariable Long id) { access.deleteRole(id); return AjaxResult.success(); }
    @GetMapping("/roles/{id}/members") @PreAuthorize("@ss.hasPermi('fortress:role:list')")
    public AjaxResult members(@PathVariable Long id) { return AjaxResult.success(access.members(id)); }
    @GetMapping("/role-user-candidates") @PreAuthorize("@ss.hasAnyPermi('fortress:role:edit,fortress:rule:edit')")
    public AjaxResult candidates(@RequestParam(required=false) String keyword) { return AjaxResult.success(access.candidates(keyword)); }
    @GetMapping("/rule-auditor-candidates") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    public AjaxResult auditorCandidates(@RequestParam(defaultValue="") String keyword, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(access.auditorCandidates(keyword, pageNum, pageSize));
    }
    @GetMapping("/rule-auditors") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    public AjaxResult ruleAuditors(@RequestParam List<Long> ids) { return AjaxResult.success(access.auditorsById(ids)); }
    @GetMapping("/roles/{id}/member-candidates") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    public AjaxResult memberCandidates(@PathVariable Long id, @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(access.candidatePage(id, keyword, pageNum, pageSize));
    }
    @PostMapping("/roles/{id}/members/batch") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色成员",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addMembers(@PathVariable Long id, @Valid @RequestBody MemberBatch request) {
        access.addMembers(id, request);
        return AjaxResult.success();
    }
    @DeleteMapping("/roles/{id}/members/batch") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色成员",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult removeMembers(@PathVariable Long id, @Valid @RequestBody MemberBatch request) {
        access.removeMembers(id, request);
        return AjaxResult.success();
    }
    @PostMapping("/roles/{id}/members/{userId}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色成员",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addMember(@PathVariable Long id,@PathVariable Long userId) { access.addMember(id,userId); return AjaxResult.success(); }
    @DeleteMapping("/roles/{id}/members/{userId}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色成员",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult removeMember(@PathVariable Long id,@PathVariable Long userId) { access.removeMember(id,userId); return AjaxResult.success(); }
    @GetMapping("/roles/{id}/grants") @PreAuthorize("@ss.hasPermi('fortress:role:list')")
    public AjaxResult grants(@PathVariable Long id) { return AjaxResult.success(access.grants(id)); }
    @PostMapping("/roles/{id}/grants") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机资源授权",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addGrants(@PathVariable Long id,@Valid @RequestBody GrantWrite request) { access.addGrants(id,request); return AjaxResult.success(); }
    @PutMapping("/roles/{id}/grants/{endpointId}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机资源授权",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateGrants(@PathVariable Long id,@PathVariable String endpointId,@Valid @RequestBody GrantUpdate request) {
        return AjaxResult.success(access.updateGrants(id,endpointId,request));
    }
    @DeleteMapping("/roles/{id}/grants/{grantId}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机资源授权",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult removeGrant(@PathVariable Long id,@PathVariable Long grantId) { access.removeGrant(id,grantId); return AjaxResult.success(); }
    @GetMapping("/my/targets") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult targets() {
        var userId=SecurityUtils.getUserId();
        var targets = access.listAuthorizedEndpoints(userId);
        for(var target:targets) target.setLoginApprovalRequired(requiresLoginApproval(userId,target));
        return AjaxResult.success(targets).put("hostGroups", access.authorizedTargetGroups(targets));
    }
    @GetMapping("/my/accounts") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult myAccounts(@RequestParam String endpointId,@RequestParam String ipId) {
        return AjaxResult.success(access.authorizedAccounts(SecurityUtils.getUserId(),endpointId,ipId));
    }
    @GetMapping("/my/login-approval-required") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult loginApprovalRequired(@RequestParam String endpointId,@RequestParam String ipId) {
        var userId=SecurityUtils.getUserId();
        return AjaxResult.success(requiresLoginApproval(userId,access.resolve(userId,endpointId,ipId)));
    }
    private boolean requiresLoginApproval(Long userId,com.panora.gate.fortress.vo.AuthorizedConnectionTarget target) {
        var endpointId=target.getFortressEndpointId();var ipId=target.getFortressAssetIpId();
        if("ssh".equals(target.getProtocol())) return sshAccess==null || sshAccess.loginApprovalRequired(userId,endpointId,ipId);
        if(assets.supportsProtocol(target.getProtocol(),com.panora.gate.fortress.spi.FortressProtocol.Family.DATABASE))
            return databaseAccess==null || databaseAccess.loginApprovalRequired(userId,endpointId,ipId);
        if(assets.supportsProtocol(target.getProtocol(),com.panora.gate.fortress.spi.FortressProtocol.Family.DESKTOP))
            return desktopAccess==null || desktopAccess.loginApprovalRequired(userId,endpointId,ipId);
        return true;
    }
}
