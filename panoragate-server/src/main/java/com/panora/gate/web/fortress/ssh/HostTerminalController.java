package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.model.HostTerminalModels.SnippetWrite;
import com.panora.gate.fortress.service.HostTerminalService;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.enums.BusinessType;
import com.panora.gate.common.utils.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/fortress/ssh/workspace")
@PreAuthorize("@ss.hasPermi('fortress:target:list')")
public class HostTerminalController {
    private final HostTerminalService terminal;

    public HostTerminalController(HostTerminalService terminal) { this.terminal = terminal; }

    @GetMapping("/preferences")
    public AjaxResult preferences() { return AjaxResult.success(terminal.preferences(SecurityUtils.getUserId())); }

    @PutMapping("/preferences/{item}")
    public AjaxResult savePreference(@PathVariable String item, @RequestBody JsonNode value) {
        terminal.savePreference(SecurityUtils.getUserId(), item, value);
        return AjaxResult.success();
    }

    @GetMapping("/snippets")
    public AjaxResult snippets() { return AjaxResult.success(terminal.snippets(SecurityUtils.getUserId())); }

    @PostMapping("/snippets")
    @Log(title="终端命令片段",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult createSnippet(@Valid @RequestBody SnippetWrite form) {
        return AjaxResult.success(terminal.createSnippet(SecurityUtils.getUserId(), form));
    }

    @PutMapping("/snippets/{id}")
    @Log(title="终端命令片段",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult updateSnippet(@PathVariable @Size(max=36) String id, @Valid @RequestBody SnippetWrite form) {
        return AjaxResult.success(terminal.updateSnippet(SecurityUtils.getUserId(), id, form));
    }

    @DeleteMapping("/snippets/{id}")
    @Log(title="终端命令片段",businessType=BusinessType.DELETE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult deleteSnippet(@PathVariable @Size(max=36) String id) {
        terminal.deleteSnippet(SecurityUtils.getUserId(), id);
        return AjaxResult.success();
    }

    @GetMapping("/favorites")
    public AjaxResult favorites() { return AjaxResult.success(terminal.favorites(SecurityUtils.getUserId())); }

    @PutMapping("/favorites/{endpointId}/{ipId}")
    public AjaxResult addFavorite(@PathVariable @NotBlank @Size(max=36) String endpointId, @PathVariable @NotBlank @Size(max=36) String ipId) {
        terminal.addFavorite(SecurityUtils.getUserId(), endpointId, ipId);
        return AjaxResult.success();
    }

    @DeleteMapping("/favorites/{endpointId}/{ipId}")
    public AjaxResult deleteFavorite(@PathVariable @NotBlank @Size(max=36) String endpointId, @PathVariable @NotBlank @Size(max=36) String ipId) {
        terminal.deleteFavorite(SecurityUtils.getUserId(), endpointId, ipId);
        return AjaxResult.success();
    }

    @GetMapping("/recent")
    public AjaxResult recent() { return AjaxResult.success(terminal.recent(SecurityUtils.getUserId())); }
}
