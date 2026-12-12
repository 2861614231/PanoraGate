package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.SshModels.*;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.enums.BusinessType;
import com.panora.gate.common.utils.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/ssh")
public class SshController {
    private final SshAccessService access;
    private final SshAuditService audit;
    private final SshTickets tickets;
    private final SshSessions sessions;
    public SshController(SshAccessService access,SshAuditService audit,SshTickets tickets,SshSessions sessions) {
        this.access=access; this.audit=audit; this.tickets=tickets; this.sessions=sessions;
    }
    @PostMapping("/tickets") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> ticket(@Valid @RequestBody ConnectRequest request,HttpServletRequest http) {
        var issued=tickets.issue(SecurityUtils.getLoginUser(),request,http.getHeader("Origin"),http.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(issued));
    }
    @GetMapping("/endpoints/{id}/host-keys") @PreAuthorize("@ss.hasPermi('fortress:asset:list')")
    public AjaxResult hostKeys(@PathVariable String id) { return AjaxResult.success(access.hostKeys(id)); }
    @PutMapping("/endpoints/{id}/host-keys") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="SSH主机指纹",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult saveHostKey(@PathVariable String id,@Valid @RequestBody HostKeyWrite request) {
        access.saveHostKey(id,request,SecurityUtils.getUsername());return AjaxResult.success();
    }
    @DeleteMapping("/endpoints/{id}/host-keys/{ipId}") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="SSH主机指纹",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteHostKey(@PathVariable String id,@PathVariable String ipId) {access.deleteHostKey(id,ipId);return AjaxResult.success();}
    @GetMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:list')")
    public AjaxResult policy(@PathVariable String id) {return AjaxResult.success(access.getPolicy(id));}
    @PutMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="SSH运维策略",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult savePolicy(@PathVariable String id,@Valid @RequestBody PolicyWrite request) {
        access.savePolicy(id,request,SecurityUtils.getUsername());return AjaxResult.success();
    }
    @PostMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    @Log(title="SSH登录申请",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult requestApproval(@Valid @RequestBody ApprovalRequest request) {return AjaxResult.success(access.requestApproval(SecurityUtils.getUserId(),request));}
    @GetMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult myApprovals() {return AjaxResult.success(access.approvals(SecurityUtils.getUserId()));}
    @GetMapping("/approvals") @PreAuthorize("@ss.hasPermi('fortress:ssh:approve')")
    public AjaxResult approvals() {return AjaxResult.success(access.approvalsForReviewer(SecurityUtils.getUserId(),SecurityUtils.isAdmin()));}
    @PostMapping("/approvals/{id}/decision") @PreAuthorize("@ss.hasPermi('fortress:ssh:approve')")
    @Log(title="SSH登录审批",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult decide(@PathVariable String id,@Valid @RequestBody ApprovalDecision request) {access.decideApproval(id,SecurityUtils.getUserId(),request.approved(),request.reason());return AjaxResult.success();}
    @DeleteMapping("/my/approvals/{id}") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    @Log(title="撤销SSH登录申请",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult cancelApproval(@PathVariable String id) {access.cancelApproval(id,SecurityUtils.getUserId());return AjaxResult.success();}
    @GetMapping("/sessions") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:audit')")
    public ResponseEntity<AjaxResult> sessions() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(audit.sessions(all()?null:SecurityUtils.getUserId())));}
    @GetMapping("/sessions/{id}/events") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:audit')")
    public ResponseEntity<AjaxResult> events(@PathVariable String id,@RequestParam(defaultValue="0") long afterId,
                                              @RequestParam(defaultValue="false") boolean groupCommands) {
        Long userId=SecurityUtils.getUserId();boolean mayViewAll=all();
        var data=groupCommands?audit.commands(id,userId,mayViewAll,afterId):audit.events(id,userId,mayViewAll,afterId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(data));
    }
    @GetMapping("/sessions/{id}/recording") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:audit')")
    public ResponseEntity<Resource> recording(@PathVariable String id) {
        Long userId=SecurityUtils.getUserId();boolean mayViewAll=all();
        audit.recording(id,userId,mayViewAll);
        Resource resource=new AbstractResource() {
            @Override public java.io.InputStream getInputStream() {return audit.openRecording(id,userId,mayViewAll);}
            @Override public String getDescription() {return "Authorized SSH recording";}
            @Override public long contentLength() {return -1;}
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(id+".cast").build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(resource);
    }
    @PostMapping("/sessions/{id}/close") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:close')")
    @Log(title="SSH会话关闭",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult close(@PathVariable String id) {sessions.terminate(id,SecurityUtils.getUserId(),SecurityUtils.hasPermi("fortress:ssh:close"));return AjaxResult.success();}
    private boolean all() {return SecurityUtils.hasPermi("fortress:ssh:audit");}
}
