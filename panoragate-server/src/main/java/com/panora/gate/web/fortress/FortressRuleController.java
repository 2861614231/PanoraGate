package com.panora.gate.web.fortress;

import com.panora.gate.fortress.rules.CommandApprovalService;
import com.panora.gate.fortress.rules.FortressRuleService;
import com.panora.gate.fortress.rules.RuleModels.*;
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
public class FortressRuleController {
    private final FortressRuleService rules;
    private final CommandApprovalService approvals;
    public FortressRuleController(FortressRuleService rules,CommandApprovalService approvals){this.rules=rules;this.approvals=approvals;}

    @GetMapping("/rules/groups") @PreAuthorize("@ss.hasPermi('fortress:rule:list')")
    public AjaxResult groups(){return AjaxResult.success(rules.groups());}
    @PostMapping("/rules/groups") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则组",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createGroup(@Valid @RequestBody GroupWrite request){return AjaxResult.success(rules.createGroup(request,SecurityUtils.getUsername()));}
    @PutMapping("/rules/groups/{id}") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则组",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateGroup(@PathVariable String id,@Valid @RequestBody GroupWrite request){rules.updateGroup(id,request,SecurityUtils.getUsername());return AjaxResult.success();}
    @DeleteMapping("/rules/groups/{id}") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则组",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteGroup(@PathVariable String id){rules.deleteGroup(id);return AjaxResult.success();}
    @GetMapping("/rules/groups/{id}/rules") @PreAuthorize("@ss.hasPermi('fortress:rule:list')")
    public AjaxResult rules(@PathVariable String id){return AjaxResult.success(rules.rules(id));}
    @PostMapping("/rules/groups/{id}/rules") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createRule(@PathVariable String id,@Valid @RequestBody RuleWrite request){return AjaxResult.success(rules.createRule(id,request));}
    @PutMapping("/rules/groups/{id}/rules/{ruleId}") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateRule(@PathVariable String id,@PathVariable String ruleId,@Valid @RequestBody RuleWrite request){rules.updateRule(id,ruleId,request);return AjaxResult.success();}
    @DeleteMapping("/rules/groups/{id}/rules/{ruleId}") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机规则",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteRule(@PathVariable String id,@PathVariable String ruleId){rules.deleteRule(id,ruleId);return AjaxResult.success();}
    @GetMapping("/rules/global") @PreAuthorize("@ss.hasPermi('fortress:rule:list')")
    public AjaxResult global(){return AjaxResult.success(rules.globalRules());}
    @PutMapping("/rules/global") @PreAuthorize("@ss.hasPermi('fortress:rule:edit')")
    @Log(title="堡垒机全局规则",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult replaceGlobal(@Valid @RequestBody List<@Valid GlobalRuleWrite> request){rules.replaceGlobalRules(request,SecurityUtils.getUsername());return AjaxResult.success();}
    @GetMapping("/roles/{id}/rule-groups") @PreAuthorize("@ss.hasPermi('fortress:role:list')")
    public AjaxResult bindings(@PathVariable Long id){return AjaxResult.success(rules.bindings(id));}
    @PutMapping("/roles/{id}/rule-groups") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色规则绑定",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult replaceBindings(@PathVariable Long id,@Valid @RequestBody BindingWrite request){rules.replaceBindings(id,request.groupIds());return AjaxResult.success();}
    @PostMapping("/roles/{id}/rule-groups") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色规则绑定",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult addBindings(@PathVariable Long id, @Valid @RequestBody BindingWrite request) {
        rules.addBindings(id, request.groupIds());
        return AjaxResult.success();
    }
    @DeleteMapping("/roles/{id}/rule-groups/{groupId}") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="堡垒机角色规则绑定",businessType=BusinessType.GRANT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult removeBinding(@PathVariable Long id, @PathVariable String groupId) {
        rules.removeBinding(id, groupId);
        return AjaxResult.success();
    }

    @GetMapping("/commands/my-approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult myCommandApprovals(){return AjaxResult.success(approvals.forApplicant(SecurityUtils.getUserId()));}
    @GetMapping("/commands/approvals") @PreAuthorize("@ss.hasPermi('fortress:command:approve')")
    public AjaxResult commandApprovals(){return AjaxResult.success(approvals.forReviewer(SecurityUtils.getUserId(),SecurityUtils.isAdmin()));}
    @PostMapping("/commands/approvals/{id}/decision") @PreAuthorize("@ss.hasPermi('fortress:command:approve')")
    @Log(title="堡垒机敏感命令审批",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult decideCommand(@PathVariable String id,@Valid @RequestBody CommandDecisionWrite request){approvals.decide(id,SecurityUtils.getUserId(),request.approved(),SecurityUtils.isAdmin());return AjaxResult.success();}
}
