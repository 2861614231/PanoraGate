package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.desktop.*;
import com.panora.gate.fortress.desktop.DesktopModels.*;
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
@RequestMapping("/fortress/desktop")
public class DesktopController {
    private final DesktopAccessService access;
    private final DesktopAuditService audit;
    private final DesktopSessions sessions;
    private final DesktopTickets tickets;
    private final LocalDesktopRecordings recordings;
    public DesktopController(DesktopAccessService access,DesktopAuditService audit,DesktopSessions sessions,DesktopTickets tickets,LocalDesktopRecordings recordings){this.access=access;this.audit=audit;this.sessions=sessions;this.tickets=tickets;this.recordings=recordings;}
    @PutMapping("/roles/{role}/grants/{grant}/exchange") @PreAuthorize("@ss.hasPermi('fortress:role:edit')")
    @Log(title="桌面交换权限",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult exchange(@PathVariable long role,@PathVariable long grant,@RequestBody Exchange permissions) {
        access.saveExchange(role,grant,permissions); return AjaxResult.success();
    }
    @PostMapping("/tickets") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> ticket(@Valid @RequestBody ConnectRequest request,HttpServletRequest http){
        var manual=request.manualLogin();
        var grant=request.approvalId()==null
                ?access.authorizeLogin(SecurityUtils.getUserId(),request.endpointId(),request.ipId(),request.accountId(),manual==null?null:manual.username())
                :access.authorizeForConnection(SecurityUtils.getUserId(),request.endpointId(),request.ipId(),request.accountId(),manual==null?null:manual.username(),request.approvalId());
        sessions.requireRuntime(grant.target().getProtocol());
        return result(tickets.issue(SecurityUtils.getLoginUser(),request,http.getHeader("Origin"),http.getRemoteAddr()));
    }
    private DesktopSessions.DriveAccess drive(String id,HttpServletRequest http) {
        var user=SecurityUtils.getLoginUser();
        return sessions.drive(id,user.getUserId(),user.getToken(),http.getRemoteAddr());
    }
    @GetMapping("/sessions/{id}/files") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult listFiles(@PathVariable String id,HttpServletRequest http) throws java.io.IOException {
        return AjaxResult.success(drive(id,http).drive().list());
    }
    @PutMapping(value="/sessions/{id}/files/upload",consumes="application/octet-stream") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public AjaxResult upload(@PathVariable String id,@RequestHeader("X-File-Name") String name,
            @RequestHeader("X-File-Size") long size,HttpServletRequest http) throws java.io.IOException {
        var s=drive(id,http);
        if(http.getContentLengthLong()>=0 && size!=http.getContentLengthLong())
            throw com.panora.gate.fortress.service.FortressException.invalid("文件大小与请求长度不一致");
        String decoded;
        try {decoded=java.net.URLDecoder.decode(name,java.nio.charset.StandardCharsets.UTF_8);}
        catch(IllegalArgumentException error){throw com.panora.gate.fortress.service.FortressException.invalid("文件名编码无效");}
        s.drive().upload(decoded,size,http.getInputStream(),s.recheck());
        return AjaxResult.success();
    }
    public record FileName(String name) { }
    @PostMapping("/sessions/{id}/files/download") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public void download(@PathVariable String id,@RequestBody FileName file,HttpServletRequest http,
                         jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        var s=drive(id,http);
        try {
            s.drive().download(file.name(),entry->{
                response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
                response.setContentLengthLong(entry.size());
                response.setHeader("Cache-Control","no-store");response.setHeader("X-Content-Type-Options","nosniff");
                response.setHeader(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(entry.name(),java.nio.charset.StandardCharsets.UTF_8).build().toString());
                return response.getOutputStream();
            },s.recheck());
        } catch(java.io.IOException | RuntimeException ex) {
            if(response.isCommitted())return;
            response.reset(); throw ex;
        }
    }
    @GetMapping("/capabilities") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> capabilities(){return result(sessions.capabilities());}
    @PostMapping("/sessions/{id}/close") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:desktop:close')")
    public ResponseEntity<AjaxResult> close(@PathVariable String id){sessions.terminate(id,SecurityUtils.getUserId(),SecurityUtils.hasPermi("fortress:desktop:close"));return result(null);}
    @GetMapping("/sessions") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:desktop:audit')")
    public ResponseEntity<AjaxResult> sessions(){return result(audit.sessions(all()?null:SecurityUtils.getUserId()));}
    @GetMapping("/sessions/{id}/events") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:desktop:audit')")
    public ResponseEntity<AjaxResult> events(@PathVariable String id,@RequestParam(defaultValue="0") long afterId){return result(audit.events(id,SecurityUtils.getUserId(),all(),afterId));}
    @GetMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:list')")
    public ResponseEntity<AjaxResult> policy(@PathVariable String id){return result(access.getPolicy(id));}
    @PutMapping("/endpoints/{id}/policy") @PreAuthorize("@ss.hasPermi('fortress:asset:edit')")
    @Log(title="桌面运维策略",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public ResponseEntity<AjaxResult> savePolicy(@PathVariable String id,@Valid @RequestBody PolicyWrite request){access.savePolicy(id,request,SecurityUtils.getUsername());return result(null);}
    @PostMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> apply(@Valid @RequestBody ApprovalRequest request){return result(access.requestApproval(SecurityUtils.getUserId(),request));}
    @GetMapping("/my/approvals") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> myApprovals(){return result(access.approvals(SecurityUtils.getUserId()));}
    @GetMapping("/approvals") @PreAuthorize("@ss.hasPermi('fortress:desktop:approve')")
    public ResponseEntity<AjaxResult> approvals(){return result(access.approvalsForReviewer(SecurityUtils.getUserId(),SecurityUtils.isAdmin()));}
    @PostMapping("/approvals/{id}/decision") @PreAuthorize("@ss.hasPermi('fortress:desktop:approve')")
    @Log(title="桌面登录审批",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public ResponseEntity<AjaxResult> decide(@PathVariable String id,@Valid @RequestBody ApprovalDecision request){access.decideApproval(id,SecurityUtils.getUserId(),request.approved(),request.reason());return result(null);}
    @DeleteMapping("/my/approvals/{id}") @PreAuthorize("@ss.hasPermi('fortress:target:list')")
    public ResponseEntity<AjaxResult> cancelApproval(@PathVariable String id) {access.cancelApproval(id,SecurityUtils.getUserId());return result(null);}
    @GetMapping("/sessions/{id}/recording") @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:desktop:audit')")
    public void recording(@PathVariable String id,HttpServletRequest request,jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        var session=audit.requireSession(id,SecurityUtils.getUserId(),all());
        if(!java.util.Set.of("READY","RECOVERED").contains(session.getRecordingState()))throw new com.panora.gate.fortress.service.FortressException(409,"录像尚未完成或不完整");
        try(var channel=recordings.openRead(id,session.getProtocol())) {
        long length=channel.size(),start=0,end=length-1;
        String range=request.getHeader("Range");
        if(range!=null) {
            try {
                if(!range.matches("bytes=[0-9]+-[0-9]*"))throw new IllegalArgumentException();
                var parts=range.substring(6).split("-",-1);start=Long.parseLong(parts[0]);if(!parts[1].isEmpty())end=Math.min(end,Long.parseLong(parts[1]));
                if(start>=length || end<start)throw new IllegalArgumentException();
            }catch(IllegalArgumentException ex){response.setStatus(416);response.setHeader("Content-Range","bytes */"+length);response.setHeader("Cache-Control","no-store");return;}
        }
        long from=start,count=end-start+1;
        response.setStatus(range==null?200:206);
        response.setHeader("Cache-Control","no-store");
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Accept-Ranges","bytes");
        var signature=java.nio.ByteBuffer.allocate(8);channel.position(0);channel.read(signature);
        boolean mp4="vnc".equals(session.getProtocol()) || signature.position()==8 && signature.getInt(4)==0x66747970;
        response.setContentType(mp4?"video/mp4":"application/octet-stream");
        response.setContentLengthLong(count);
        if(range!=null)response.setHeader("Content-Range","bytes "+start+"-"+end+"/"+length);
        var output=response.getOutputStream();
            channel.position(from);var buffer=java.nio.ByteBuffer.allocate(65536);long remaining=count;
            while(remaining>0){buffer.clear();buffer.limit((int)Math.min(buffer.capacity(),remaining));int read=channel.read(buffer);if(read<0)throw new java.io.EOFException();output.write(buffer.array(),0,read);remaining-=read;}
        }
    }
    private static ResponseEntity<AjaxResult> result(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(value));}
    private static boolean all(){return SecurityUtils.hasPermi("fortress:desktop:audit");}
}
