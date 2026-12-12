package com.panora.gate.web.fortress.ssh;

import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.enums.BusinessType;
import com.panora.gate.common.utils.SecurityUtils;
import com.panora.gate.fortress.mapper.*;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/ssh")
@PreAuthorize("@ss.hasPermi('fortress:target:list')")
public class SftpController {
    private static final String BASE="/sessions/{id}/sftp";
    private final SshSessions sessions;
    private final SftpOperations files;
    private final SshAuditService audit;
    private final SftpAuditMapper events;
    private final FortressAccessMapper grants;
    public SftpController(SshSessions sessions,SftpOperations files,SshAuditService audit,SftpAuditMapper events,FortressAccessMapper grants) {
        this.sessions=sessions; this.files=files; this.audit=audit; this.events=events; this.grants=grants;
    }
    private SshSessions.FileSession session(String id,HttpServletRequest http) {
        var login=SecurityUtils.getLoginUser();
        return sessions.files(id,login.getUserId(),login.getToken(),http.getRemoteAddr());
    }
    @PutMapping("/roles/{role}/grants/{grant}/sftp") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="SFTP 文件授权",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult policy(@PathVariable long role,@PathVariable long grant,@RequestBody SftpPolicy.Write body) {
        if(grants.saveSftp(SftpPolicy.update(role,grant,body))!=1) throw FortressException.missing();
        return AjaxResult.success();
    }
    @GetMapping(BASE+"/events") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:audit')")
    public AjaxResult events(@PathVariable String id,@RequestParam(defaultValue="9223372036854775807") long before) {
        audit.requireSession(id,SecurityUtils.getUserId(),SecurityUtils.hasPermi("fortress:ssh:audit"));
        return AjaxResult.success(events.events(id,before));
    }
    @GetMapping(BASE+"/capabilities")
    public AjaxResult capabilities(@PathVariable String id,HttpServletRequest http) {
        var s=session(id,http);
        return AjaxResult.success(Map.of("policies",files.policies(s),"maxBytes",files.maxBytes,
                "verified",!SshModels.UNVERIFIED_HOST_FINGERPRINT.equals(s.grant().fingerprint())));
    }
    @PostMapping(BASE+"/actions")
    public AjaxResult action(@PathVariable String id,@RequestBody SftpOperations.Request body,HttpServletRequest http) {
        return AjaxResult.success(files.action(id,session(id,http),body));
    }
    @PostMapping(BASE+"/transfers")
    public AjaxResult prepare(@PathVariable String id,@RequestBody SftpOperations.Request body,HttpServletRequest http) {
        return AjaxResult.success(files.prepare(id,session(id,http),body));
    }
    @PutMapping(value=BASE+"/transfers/{ticket}/upload",consumes="application/octet-stream")
    public AjaxResult upload(@PathVariable String id,@PathVariable String ticket,HttpServletRequest http) throws IOException {
        session(id,http);
        files.stream(id,ticket,http.getInputStream(),null);
        return AjaxResult.success();
    }
    @GetMapping(BASE+"/transfers/{ticket}/download")
    public void download(@PathVariable String id,@PathVariable String ticket,HttpServletRequest http,HttpServletResponse response) {
        session(id,http);
        files.stream(id,ticket,null,response);
    }
    @DeleteMapping(BASE+"/transfers/{ticket}")
    public AjaxResult cancel(@PathVariable String id,@PathVariable String ticket,HttpServletRequest http) {
        session(id,http);
        files.cancel(id,ticket);
        return AjaxResult.success();
    }
}
