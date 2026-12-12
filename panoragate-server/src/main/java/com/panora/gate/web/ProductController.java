package com.panora.gate.web;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import com.panora.gate.common.core.domain.AjaxResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/panoragate")
public class ProductController {
    private final String version;

    public ProductController(@Value("${ruoyi.version}") String version) {
        this.version = version;
    }

    @GetMapping("/info")
    public AjaxResult info() {
        return AjaxResult.success(Map.of("name", "PanoraGate", "displayName", "全景御维", "edition", "community", "version", version, "architecture", "modular-monolith"));
    }
}
