package com.panoragate.web;

import java.util.Map;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/panoragate")
public class ProductController {
    @GetMapping("/info")
    public AjaxResult info() {
        return AjaxResult.success(Map.of("name", "PanoraGate", "displayName", "全景御维", "edition", "community", "version", "0.1.0-SNAPSHOT", "architecture", "modular-monolith"));
    }
}
