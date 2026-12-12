package com.panora.gate.web.fortress;

import com.panora.gate.fortress.service.FortressListService;
import com.panora.gate.common.core.domain.AjaxResult;
import com.panora.gate.common.utils.SecurityUtils;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/lists")
public class FortressListController {
    private final FortressListService service;
    public FortressListController(FortressListService service){this.service=service;}

    @GetMapping("/sessions")
    @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:audit,fortress:database:audit,fortress:desktop:audit')")
    public ResponseEntity<AjaxResult> sessions(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
            @RequestParam(defaultValue="") String protocol,@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String keyword) {
        var scopes=new LinkedHashMap<String,Boolean>();boolean own=SecurityUtils.hasPermi("fortress:target:list");
        for(String source:List.of("ssh","database","desktop")) {
            boolean all=SecurityUtils.hasPermi("fortress:"+source+":audit");
            if(all || own)scopes.put(source,all);
        }
        return result(service.sessions(new FortressListService.Query(pageNum,pageSize,protocol,status,keyword),SecurityUtils.getUserId(),scopes));
    }
    @GetMapping("/approvals")
    @PreAuthorize("@ss.hasAnyPermi('fortress:target:list,fortress:ssh:approve,fortress:database:approve,fortress:desktop:approve')")
    public ResponseEntity<AjaxResult> approvals(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
            @RequestParam(defaultValue="") String protocol,@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="pending") String scope,@RequestParam(required=false) String endpointId,
            @RequestParam(required=false) String ipId) {
        boolean mine="mine".equals(scope);
        if(mine && !SecurityUtils.hasPermi("fortress:target:list") || "log".equals(scope) && !SecurityUtils.isAdmin())
            throw com.panora.gate.fortress.service.FortressException.denied();
        var sources=new HashSet<String>();
        for(String source:List.of("ssh","database","desktop"))if(mine||SecurityUtils.hasPermi("fortress:"+source+":approve"))sources.add(source);
        if(sources.isEmpty()) throw com.panora.gate.fortress.service.FortressException.denied();
        var query=new FortressListService.Query(pageNum,pageSize,protocol,status,keyword);
        if(endpointId==null && ipId==null) return result(service.approvals(query,SecurityUtils.getUserId(),SecurityUtils.isAdmin(),sources,scope));
        if(!mine) throw com.panora.gate.fortress.service.FortressException.denied();
        return result(service.approvals(query,SecurityUtils.getUserId(),SecurityUtils.isAdmin(),sources,scope,new FortressListService.ApprovalTarget(endpointId,ipId)));
    }
    @GetMapping("/commands")
    @PreAuthorize("@ss.hasPermi('fortress:command:approve')")
    public ResponseEntity<AjaxResult> commands(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
            @RequestParam(defaultValue="") String protocol,@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String keyword) {
        return result(service.commands(new FortressListService.Query(pageNum,pageSize,protocol,status,keyword),SecurityUtils.getUserId(),SecurityUtils.isAdmin()));
    }
    private static ResponseEntity<AjaxResult> result(Object data){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(data));}
}
