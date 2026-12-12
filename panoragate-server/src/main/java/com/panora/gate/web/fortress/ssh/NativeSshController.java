package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.ssh.SshModels.ConnectRequest;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.utils.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/ssh/native")
public class NativeSshController {
    private final NativeSshGateway gateway;
    public NativeSshController(NativeSshGateway gateway) {this.gateway=gateway;}
    /** No operation-log annotation: responses contain a one-use native login credential. */
    @PostMapping("/credentials") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> issue(@Valid @RequestBody ConnectRequest request,HttpServletRequest http) {
        var issued=gateway.issue(SecurityUtils.getLoginUser(),request,http.getHeader("Origin"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(issued));
    }
}
