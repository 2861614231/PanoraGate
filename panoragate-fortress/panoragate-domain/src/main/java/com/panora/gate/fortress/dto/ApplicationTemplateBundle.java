package com.panora.gate.fortress.dto;

import tools.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import java.util.List;

/** 可移植文件契约：刻意不复用数据库实体，任何层级均不导入/导出数据库 ID。 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ApplicationTemplateBundle {
    private Integer schemaVersion;
    private List<Template> templates;
    private List<Group> groups;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Template {
        private String name;
        private String captchaType;
        private JsonNode loginConfig;
        private String remark;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Group {
        private String name;
        private String remark;
        private List<String> templateNames;
    }
}
