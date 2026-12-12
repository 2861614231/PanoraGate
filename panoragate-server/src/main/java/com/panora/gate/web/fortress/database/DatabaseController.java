package com.panora.gate.web.fortress.database;

import com.panora.gate.fortress.database.*;
import com.panora.gate.fortress.database.DatabaseModels.*;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.enums.BusinessType;
import com.panora.gate.common.utils.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/database")
public class DatabaseController {
    private final DatabaseAccessService access;
    private final DatabaseAuditService audit;
    private final DatabaseSessions sessions;
    public DatabaseController(DatabaseAccessService access,DatabaseAuditService audit,DatabaseSessions sessions){this.access=access;this.audit=audit;this.sessions=sessions;}
    @PostMapping("/sessions") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> open(@Valid @RequestBody ConnectRequest request,HttpServletRequest http){
        return result(sessions.open(SecurityUtils.getLoginUser(),request,http.getRemoteAddr()));
    }
    @PostMapping("/sessions/{id}/commands") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> execute(@PathVariable String id,@Valid @RequestBody ExecuteRequest request){
        return result(sessions.execute(SecurityUtils.getLoginUser(),id,request.command(),request.approvalId()));
    }
    @PostMapping("/sessions/{id}/close") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:database:close')")
    public ResponseEntity<AjaxResult> close(@PathVariable String id){sessions.terminate(id,SecurityUtils.getUserId(),SecurityUtils.hasPermi("fortress:database:close"));return result(null);}
    @GetMapping("/sessions") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:database:audit')")
    public ResponseEntity<AjaxResult> sessions(){return result(audit.sessions(all()?null:SecurityUtils.getUserId()));}
    @GetMapping("/sessions/{id}/events") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:database:audit')")
    public ResponseEntity<AjaxResult> events(@PathVariable String id,@RequestParam(defaultValue="0") long afterId,
                                              @RequestParam(defaultValue="false") boolean groupCommands) {
        Long userId=SecurityUtils.getUserId();boolean mayViewAll=all();
        return result(groupCommands?audit.commands(id,userId,mayViewAll,afterId):audit.events(id,userId,mayViewAll,afterId));
    }
    @GetMapping("/sessions/{id}/replay") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:database:audit')")
    public ResponseEntity<AjaxResult> replay(@PathVariable String id) {
        return result(audit.replay(id,SecurityUtils.getUserId(),all()));
    }
    @GetMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:list')")
    public ResponseEntity<AjaxResult> policy(@PathVariable String id){return result(access.getPolicy(id));}
    @PutMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="数据库运维策略",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public ResponseEntity<AjaxResult> savePolicy(@PathVariable String id,@Valid @RequestBody PolicyWrite request){access.savePolicy(id,request,SecurityUtils.getUsername());return result(null);}
    @PostMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> apply(@Valid @RequestBody ApprovalRequest request){return result(access.requestApproval(SecurityUtils.getUserId(),request));}
    @GetMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> myApprovals(){return result(access.approvals(SecurityUtils.getUserId()));}
    @GetMapping("/approvals") @PreAuthorize("@ss.hasPermi('fortress:database:approve')")
    public ResponseEntity<AjaxResult> approvals(){return result(access.approvalsForReviewer(SecurityUtils.getUserId(),SecurityUtils.isAdmin()));}
    @PostMapping("/approvals/{id}/decision") @PreAuthorize("@ss.hasPermi('fortress:database:approve')")
    @Log(title="数据库登录审批",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public ResponseEntity<AjaxResult> decide(@PathVariable String id,@Valid @RequestBody ApprovalDecision request){access.decideApproval(id,SecurityUtils.getUserId(),request.approved(),request.reason());return result(null);}
    @DeleteMapping("/my/approvals/{id}") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> cancelApproval(@PathVariable String id) {access.cancelApproval(id,SecurityUtils.getUserId());return result(null);}
    private static ResponseEntity<AjaxResult> result(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(value));}
    private static boolean all(){return SecurityUtils.hasPermi("fortress:database:audit");}
}
