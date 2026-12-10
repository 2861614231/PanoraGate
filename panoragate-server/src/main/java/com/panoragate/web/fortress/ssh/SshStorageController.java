package com.panoragate.web.fortress.ssh;

import com.panoragate.fortress.ssh.SshStorageMaintenance;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fortress/ssh/storage")
public class SshStorageController {
    private final SshStorageMaintenance maintenance;
    public SshStorageController(SshStorageMaintenance maintenance) {this.maintenance=maintenance;}
    @GetMapping @PreAuthorize("@ss.hasPermi('fortress:ssh:storage')")
    public ResponseEntity<AjaxResult> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AjaxResult.success(maintenance.status()));
    }
}
