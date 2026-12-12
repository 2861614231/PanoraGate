package com.panora.gate.fortress.rules;

import com.panora.gate.fortress.service.ProtocolRegistry;

import com.panora.gate.fortress.mapper.FortressRuleMapper;
import com.panora.gate.fortress.rules.RuleModels.*;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fortress rule groups and their live, fail-closed execution policy. */
@Service
public class FortressRuleService {
    private static final Set<String> TYPES=Set.of("COMMAND_BLACKLIST","COMMAND_WHITELIST","PASS","DATE","CYCLE","TIME","SESSION_APPROVAL","COMMAND_APPROVAL");
    private final ProtocolRegistry protocols;
    private static final Pattern COMPLEX_REGEX=Pattern.compile("\\([^)]*(?:[+*{]|\\|)[^)]*\\)[+*{?]|(?:\\+|\\*|\\{[^}]+})(?:\\+|\\*|\\{)");
    private final FortressRuleMapper mapper;
    private final JsonMapper json=JsonMapper.builder().build();
    public FortressRuleService(FortressRuleMapper mapper,ProtocolRegistry protocols){this.mapper=mapper;this.protocols=protocols;}

    public List<Group> groups(){return mapper.groups();}
    public Group group(String id){var g=mapper.group(id);if(g==null)throw FortressException.missing();return g;}
    @Transactional public Group createGroup(GroupWrite request,String actor){var group=new Group();group.setId(UUID.randomUUID().toString());group.setGroupName(request.groupName().trim());group.setEnabled(request.enabled());group.setPriority(request.priority());group.setRemark(request.remark());group.setCreatedBy(actor);group.setUpdatedBy(actor);mapper.insertGroup(group);return group(group.getId());}
    @Transactional public void updateGroup(String id,GroupWrite request,String actor){var group=group(id);group.setGroupName(request.groupName().trim());group.setEnabled(request.enabled());group.setPriority(request.priority());group.setRemark(request.remark());group.setUpdatedBy(actor);mapper.updateGroup(group);}
    @Transactional public void deleteGroup(String id){group(id);mapper.deleteGroup(id);}
    public List<Rule> rules(String groupId){group(groupId);return mapper.rules(groupId);}
    @Transactional public Rule createRule(String groupId,RuleWrite request){group(groupId);validateContent(request.ruleType(),request.ruleContent(),false);var rule=new Rule();rule.setId(UUID.randomUUID().toString());rule.setGroupId(groupId);rule.setRuleName(request.ruleName().trim());rule.setRuleType(request.ruleType());rule.setRuleContent(request.ruleContent());rule.setEnabled(request.enabled());rule.setPriority(request.priority());if(mapper.insertRule(rule)!=1)throw FortressException.missing();mapper.updateGroupRevision(groupId);return mapper.rule(rule.getId());}
    @Transactional public void updateRule(String groupId,String id,RuleWrite r){var old=mapper.rule(id);if(old==null||!groupId.equals(old.getGroupId()))throw FortressException.missing();if(!old.getRuleType().equals(r.ruleType()))throw FortressException.invalid("规则类型不可修改");validateContent(r.ruleType(),r.ruleContent(),false);var rule=new Rule();rule.setId(id);rule.setGroupId(groupId);rule.setRuleName(r.ruleName().trim());rule.setRuleContent(r.ruleContent());rule.setEnabled(r.enabled());rule.setPriority(r.priority());mapper.updateRule(rule);mapper.updateGroupRevision(groupId);}
    @Transactional public void deleteRule(String groupId,String id){var old=mapper.rule(id);if(old==null||!groupId.equals(old.getGroupId()))throw FortressException.missing();mapper.deleteRule(id,groupId);mapper.updateGroupRevision(groupId);}
    public List<GlobalRule> globalRules(){return mapper.globalRules();}
    @Transactional public void replaceGlobalRules(List<GlobalRuleWrite> values,String actor){if(values==null||values.size()>200)throw FortressException.invalid("全局规则最多 200 条");for(var v:values){validType(v.ruleType());validateContent(v.ruleType(),v.ruleContent(),true);}mapper.deleteAllGlobalRules();for(var v:values){var g=new GlobalRule();g.setId(UUID.randomUUID().toString());g.setRuleName(v.ruleName().trim());g.setRuleType(v.ruleType());g.setRuleContent(v.ruleContent());g.setEnabled(v.enabled());g.setPriority(v.priority());g.setUpdatedBy(actor);mapper.insertGlobalRule(g);}}
    public List<Binding> bindings(Long roleId){requireRole(roleId);return mapper.bindings(roleId);}
    @Transactional public void replaceBindings(Long roleId, List<String> ids) {
        lockRole(roleId);
        var groups = validateBindings(ids, Set.of());
        mapper.deleteBindings(roleId);
        insertBindings(roleId, groups);
    }
    @Transactional public void addBindings(Long roleId, List<String> ids) {
        lockRole(roleId);
        Set<String> existingIds = new HashSet<>();
        for (var binding : mapper.bindings(roleId)) existingIds.add(binding.getGroupId());
        insertBindings(roleId, validateBindings(ids, existingIds));
    }
    @Transactional public void removeBinding(Long roleId, String groupId) {
        lockRole(roleId);
        mapper.deleteBinding(roleId, groupId);
    }
    private void lockRole(Long roleId) {
        if (roleId == null || mapper.lockRole(roleId) == null) throw FortressException.invalid("堡垒机角色不存在");
    }
    private List<Group> validateBindings(List<String> ids, Set<String> existingIds) {
        if (ids == null) throw FortressException.invalid("规则组列表不能为空");
        List<Group> selected = new ArrayList<>();
        for (String id : new LinkedHashSet<>(ids)) {
            if (existingIds.contains(id)) continue;
            var group = group(id);
            if (!group.isEnabled() || mapper.rules(id).stream().noneMatch(Rule::isEnabled))
                throw FortressException.invalid("停用或空规则组不能绑定");
            selected.add(group);
        }
        return selected;
    }
    private void insertBindings(Long roleId, List<Group> groups) {
        for (var group : groups) {
            var binding = new Binding();
            binding.setRoleId(roleId);
            binding.setGroupId(group.getId());
            binding.setPriority(group.getPriority());
            mapper.insertBinding(binding);
        }
    }

    public void checkLoginWindow(Long userId,String protocol){for(var r:combined(userId,protocol,Set.of("DATE","CYCLE","TIME")))checkWindow(r);}
    public boolean requiresLoginApproval(Long userId,String protocol){return !combined(userId,protocol,Set.of("SESSION_APPROVAL")).isEmpty();}
    public boolean requiresLoginApproval(Long userId,String protocol,String endpointId,String ipId){return !combinedForTarget(userId,protocol,endpointId,ipId,Set.of("SESSION_APPROVAL")).isEmpty();}
    public List<Long> sessionAuditors(Long userId,String protocol){return sessionAuditors(userId,protocol,null,null);}
    public List<Long> sessionAuditors(Long userId,String protocol,String endpointId,String ipId){
        var rules=endpointId==null?rulesFor(userId,protocol,Set.of("SESSION_APPROVAL")):rulesForTarget(userId,protocol,endpointId,ipId,Set.of("SESSION_APPROVAL"));
        var result=new LinkedHashSet<Long>();
        for(var rule:rules) {
            var ids=content(rule).get("auditorIds");
            if(ids==null || !ids.isArray()) throw FortressException.invalid("登录审批规则审核人配置无效");
            for(var id:ids) {
                if(!id.isIntegralNumber() || id.longValue()<1) throw FortressException.invalid("登录审批规则审核人配置无效");
                if(mapper.activeUser(id.longValue())==1) result.add(id.longValue());
            }
        }
        return List.copyOf(result);
    }
    public int loginApprovalTimeout(Long userId,String protocol,String endpointId,String ipId) {
        return rulesForTarget(userId,protocol,endpointId,ipId,Set.of("SESSION_APPROVAL")).stream()
                .mapToInt(rule -> Math.clamp(integer(content(rule),"timeoutMinutes",10),1,1440)).min().orElse(10);
    }
    public String passwordViolation(Long userId,String password){if(password==null||password.isEmpty())return null;var rules=combined(userId,"",Set.of("PASS"));if(rules.isEmpty())return null;JsonNode n=content(rules.getFirst());int length=integer(n,"minLength",0),upper=integer(n,"minUpper",0),lower=integer(n,"minLower",0),digit=integer(n,"minDigit",0),special=integer(n,"minSpecial",0);if(password.length()<length)return "新密码长度未达到堡垒机密码策略要求";int u=0,l=0,d=0,s=0;String chars=text(n,"specialChars","");for(char c:password.toCharArray()){if(Character.isUpperCase(c))u++;else if(Character.isLowerCase(c))l++;else if(Character.isDigit(c))d++;if(!chars.isEmpty()&&chars.indexOf(c)>=0)s++;}if(u<upper||l<lower||d<digit||s<special)return "新密码不符合堡垒机密码组成要求";return null;}
    public boolean isCurrentSessionReviewer(Long applicant, String protocol, Long reviewer) {
        return isCurrentSessionReviewer(applicant,protocol,null,null,reviewer);
    }
    public boolean isCurrentSessionReviewer(Long applicant, String protocol,String endpointId,String ipId,Long reviewer) {
        return reviewer!=null && sessionAuditors(applicant,protocol,endpointId,ipId).contains(reviewer);
    }
    public boolean isCurrentCommandReviewer(Long applicant,String protocol,String command,String ruleName,Long reviewer) {
        if (reviewer==null || mapper.activeUser(reviewer)!=1) return false;
        var decision=checkCommand(applicant,protocol,command);
        if (!decision.isApprovalRequired() || !Objects.equals(ruleName,decision.getRuleName())) return false;
        try { return auditors(decision.getRuleContent()).contains(reviewer); }
        catch(RuntimeException ex) { return false; }
    }
    public boolean authorizedTarget(Long user,String endpoint,String ip,String account){return mapper.authorizedTarget(user,endpoint,ip,account)==1;}
    public List<Long> commandAuditors(Long applicant,String protocol,String command,String ruleName){var decision=checkCommand(applicant,protocol,command);if(!decision.isApprovalRequired()||!Objects.equals(ruleName,decision.getRuleName()))return List.of();try{return auditors(decision.getRuleContent());}catch(RuntimeException ex){return List.of();}}

    public CommandRuleDecision checkCommand(Long userId,String protocol,String command){try{if(userId==null||!protocols.supportsCommands(protocol))return CommandRuleDecision.errorDeny("命令策略上下文不可用，已拒绝操作");if(command==null||command.isBlank()||command.length()>16384)return CommandRuleDecision.deny("命令为空或超过策略检查上限","rules");var role=rulesFor(userId,protocol,Set.of("COMMAND_BLACKLIST","COMMAND_WHITELIST","COMMAND_APPROVAL"));var global=globalFor(protocol,Set.of("COMMAND_BLACKLIST","COMMAND_WHITELIST","COMMAND_APPROVAL"));
        for(var r:concat(global,role))if("COMMAND_BLACKLIST".equals(r.getRuleType())&&matches(r,protocol,command))return CommandRuleDecision.deny("命中堡垒机命令黑名单："+r.getRuleName(),r.getRuleName());
        for(List<Rule> scope:List.of(role,global)){var wl=scope.stream().filter(r->"COMMAND_WHITELIST".equals(r.getRuleType())&&applies(r,protocol)).toList();if(!wl.isEmpty()&&wl.stream().noneMatch(r->matches(r,protocol,command)))return CommandRuleDecision.deny("未命中堡垒机命令白名单",wl.getFirst().getRuleName());}
        for(var r:role)if("COMMAND_APPROVAL".equals(r.getRuleType())&&matches(r,protocol,command))return CommandRuleDecision.approvalRequired("命中敏感命令审批规则",r.getRuleName(),r.getRuleContent());
        for(var r:global)if("COMMAND_APPROVAL".equals(r.getRuleType())&&matches(r,protocol,command)){var approval=role.stream().filter(v->"COMMAND_APPROVAL".equals(v.getRuleType())&&hasAuditors(content(v))).findFirst().orElse(null);if(approval==null)return CommandRuleDecision.deny("全局规则要求审批，但角色未配置审核人，命令已拦截",r.getRuleName());return CommandRuleDecision.approvalRequired("命中全局敏感命令审批规则",r.getRuleName(),approval.getRuleContent());}
        return CommandRuleDecision.allow();}catch(RuntimeException ex){return CommandRuleDecision.errorDeny("堡垒机规则不可用，已拒绝操作");}}
    public CommandRuleDecision checkUnconfirmed(Long userId,String protocol) {
        if(userId==null || !protocols.supportsCommands(protocol))return CommandRuleDecision.errorDeny("命令策略上下文不可用");
        try {
            var rules=combined(userId,protocol,Set.of("COMMAND_BLACKLIST","COMMAND_WHITELIST","COMMAND_APPROVAL"));
            if(rules.isEmpty())return CommandRuleDecision.allow();
            var rule=rules.getFirst();
            return CommandRuleDecision.deny("当前会话配置了命令规则，需确认完整命令后才能提交",rule.getRuleName());
        } catch(RuntimeException ex){return CommandRuleDecision.errorDeny("堡垒机规则不可用，已拒绝操作");}
    }
    public CommandRuleDecision checkExec(Long userId,String protocol,String command){try{for(var r:combined(userId,protocol,Set.of("COMMAND_BLACKLIST")))if(matches(r,protocol,command))return CommandRuleDecision.deny("实际执行内容命中堡垒机命令黑名单",r.getRuleName());return CommandRuleDecision.allow();}catch(RuntimeException ex){return CommandRuleDecision.errorDeny("堡垒机规则不可用，已拒绝操作");}}

    public List<Long> auditors(String content){JsonNode n=parse(content);JsonNode a=n.get("auditorIds");if(a==null||!a.isArray()||a.isEmpty())throw FortressException.invalid("审批规则没有配置审核人");List<Long> ids=new ArrayList<>();for(var v:a){if(!v.isIntegralNumber()||v.longValue()<1||!ids.add(v.longValue()))throw FortressException.invalid("审批规则审核人配置无效");if(mapper.activeUser(v.longValue())!=1)throw FortressException.invalid("审批规则包含已停用或不存在的审核人");}return ids;}
    public String currentRuleRevision(Long userId,String protocol){return currentRuleRevision(userId,protocol,null,null);}
    public String currentRuleRevision(Long userId,String protocol,String endpointId,String ipId){try{var types=Set.of("COMMAND_BLACKLIST","COMMAND_WHITELIST","COMMAND_APPROVAL","SESSION_APPROVAL","DATE","CYCLE","TIME");var role=endpointId==null?rulesFor(userId,protocol,types):rulesForTarget(userId,protocol,endpointId,ipId,types);String s=role.stream().map(r->r.getId()+":"+r.getRuleContent()).reduce("",(a,b)->a+"|"+b)+globalFor(protocol,types).stream().map(r->r.getId()+":"+r.getRuleContent()).reduce("",(a,b)->a+"|"+b);return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private List<Rule> rulesFor(Long userId,String protocol,Set<String> types){if(userId==null)return List.of();List<Rule> found=mapper.rulesForUser(userId);if(found==null)return List.of();return found.stream().filter(r->types.contains(r.getRuleType())&&applies(r,protocol)).toList();}
    private List<Rule> rulesForTarget(Long userId,String protocol,String endpointId,String ipId,Set<String> types){if(userId==null||endpointId==null||ipId==null)return List.of();List<Rule> found=mapper.rulesForUserTarget(userId,endpointId,ipId);if(found==null)return List.of();return found.stream().filter(r->types.contains(r.getRuleType())&&applies(r,protocol)).toList();}
    private List<Rule> combined(Long userId,String protocol,Set<String> types){var result=new ArrayList<>(rulesFor(userId,protocol,types));result.addAll(globalFor(protocol,types));return result;}
    private List<Rule> combinedForTarget(Long userId,String protocol,String endpointId,String ipId,Set<String> types){var result=new ArrayList<>(rulesForTarget(userId,protocol,endpointId,ipId,types));result.addAll(globalFor(protocol,types));return result;}
    private List<Rule> globalFor(String protocol,Set<String> types){return mapper.enabledGlobalRules().stream().filter(r->types.contains(r.getRuleType())&&applies(r,protocol)).toList();}
    private boolean applies(Rule r,String protocol){JsonNode n=content(r);JsonNode p=n.get("protocols");if(p==null)return true;if(!p.isArray())throw new IllegalStateException("protocol rule invalid");for(var v:p)if(v.isString()&&protocol.equalsIgnoreCase(v.stringValue()))return true;return false;}
    private boolean matches(Rule r,String protocol,String command){if(!applies(r,protocol))return false;JsonNode n=content(r);String mode=text(n,"matchMode","");JsonNode patterns=n.get("patterns");if(patterns==null||!patterns.isArray())throw new IllegalStateException("command rule invalid");String normalized=command.toLowerCase(Locale.ROOT);for(var p:patterns){if(!p.isString())throw new IllegalStateException("command rule invalid");String pattern=p.stringValue();if("contains".equals(mode)&&normalized.contains(pattern.toLowerCase(Locale.ROOT))||"prefix".equals(mode)&&normalized.startsWith(pattern.toLowerCase(Locale.ROOT)))return true;if("regex".equals(mode)&&Pattern.compile(pattern,Pattern.CASE_INSENSITIVE).matcher(command).find())return true;}return false;}
    private void checkWindow(Rule r){JsonNode n=content(r);ZoneId zone=ZoneId.of(text(n,"zoneId","Asia/Shanghai"));ZonedDateTime now=ZonedDateTime.now(zone);switch(r.getRuleType()){case "DATE"->{String mode=text(n,"mode","");boolean hit=false;JsonNode dates=n.get("dates");for(var d:dates){LocalDate from=LocalDate.parse(text(d,"from","")),to=LocalDate.parse(text(d,"to",""));if(!now.toLocalDate().isBefore(from)&&!now.toLocalDate().isAfter(to))hit=true;}if("deny".equals(mode)&&hit||"allow".equals(mode)&&!hit)throw new FortressException(403,"堡垒机登录日期规则拒绝访问");}case "CYCLE"->{JsonNode days=n.get("weekDays");boolean hit=false;for(var d:days)if(d.intValue()==now.getDayOfWeek().getValue())hit=true;if(!hit)throw new FortressException(403,"堡垒机登录周期规则拒绝访问");}case "TIME"->{boolean hit=false;for(var range:n.get("ranges")){LocalTime a=LocalTime.parse(range.get(0).stringValue()),b=LocalTime.parse(range.get(1).stringValue()),t=now.toLocalTime();if(b.isAfter(a)?!t.isBefore(a)&&t.isBefore(b):!t.isBefore(a)||t.isBefore(b))hit=true;}if(!hit)throw new FortressException(403,"堡垒机登录时间规则拒绝访问");}default->throw new IllegalStateException("unknown login rule");}}
    private void validateContent(String type,String value,boolean global){validType(type);JsonNode n=parse(value);if(!n.isObject())throw FortressException.invalid("规则内容必须是 JSON 对象");try{switch(type){case "COMMAND_BLACKLIST","COMMAND_WHITELIST","COMMAND_APPROVAL"->{requireArrayStrings(n,"patterns",1,100);String mode=text(n,"matchMode","");if(!Set.of("contains","prefix","regex").contains(mode))throw new IllegalArgumentException();for(var p:n.get("patterns"))if("regex".equals(mode))safeRegex(p.stringValue());validateProtocols(n);if("COMMAND_APPROVAL".equals(type)&&!global)auditorsFromJson(n);}case "SESSION_APPROVAL"->{if(!global)auditorsFromJson(n);}case "PASS"->{if(integer(n,"minLength",1)<1)throw new IllegalArgumentException();for(String f:List.of("minUpper","minLower","minDigit","minSpecial"))integer(n,f,0);}case "DATE"->{if(!Set.of("allow","deny").contains(text(n,"mode","")))throw new IllegalArgumentException();var dates=n.get("dates");if(dates==null||!dates.isArray()||dates.isEmpty())throw new IllegalArgumentException();for(var d:dates){LocalDate a=LocalDate.parse(text(d,"from","")),b=LocalDate.parse(text(d,"to",""));if(a.isAfter(b))throw new IllegalArgumentException();}}case "CYCLE"->{var days=n.get("weekDays");if(days==null||!days.isArray()||days.isEmpty())throw new IllegalArgumentException();for(var d:days)if(!d.isIntegralNumber()||d.intValue()<1||d.intValue()>7)throw new IllegalArgumentException();}case "TIME"->{var ranges=n.get("ranges");if(ranges==null||!ranges.isArray()||ranges.isEmpty())throw new IllegalArgumentException();for(var range:ranges){if(!range.isArray()||range.size()!=2)throw new IllegalArgumentException();LocalTime.parse(range.get(0).stringValue());LocalTime.parse(range.get(1).stringValue());}ZoneId.of(text(n,"zoneId","Asia/Shanghai"));}}}catch(RuntimeException ex){throw FortressException.invalid("规则内容格式错误，请检查类型对应的 JSON 配置");}}
    private void safeRegex(String value){if(value.length()>128||COMPLEX_REGEX.matcher(value).find()||value.contains("(?")||Pattern.compile("\\\\[1-9]").matcher(value).find())throw FortressException.invalid("正则仅支持长度 128 内的简单表达式，禁止回溯型分组、前瞻和反向引用");try{Pattern.compile(value);}catch(RuntimeException ex){throw FortressException.invalid("正则表达式格式错误");}}
    private void validateProtocols(JsonNode n){var p=n.get("protocols");if(p==null)return;if(!p.isArray()||p.isEmpty())throw FortressException.invalid("协议范围必须选择至少一个协议");Set<String>s=new HashSet<>();for(var x:p)if(!x.isString()||!protocols.supportsCommands(x.stringValue())||!s.add(x.stringValue().toLowerCase(Locale.ROOT)))throw FortressException.invalid("命令规则包含不支持或重复的协议");}
    private void requireArrayStrings(JsonNode n,String field,int min,int max){JsonNode a=n.get(field);if(a==null||!a.isArray()||a.size()<min||a.size()>max)throw new IllegalArgumentException();for(var x:a)if(!x.isString()||x.stringValue().isBlank()||x.stringValue().length()>2048)throw new IllegalArgumentException();}
    private void auditorsFromJson(JsonNode n){JsonNode a=n.get("auditorIds");if(a==null||!a.isArray()||a.isEmpty()||integer(n,"timeoutMinutes",1)<1)throw new IllegalArgumentException();for(var x:a)if(!x.isIntegralNumber()||x.longValue()<1)throw new IllegalArgumentException();}
    private JsonNode parse(String raw){try{return json.readTree(raw);}catch(RuntimeException ex){throw FortressException.invalid("规则内容不是合法 JSON");}}
    private JsonNode content(Rule r){return parse(r.getRuleContent());}
    private String text(JsonNode n,String field,String fallback){JsonNode x=n.get(field);return x!=null&&x.isString()?x.stringValue():fallback;}
    private int integer(JsonNode n,String field,int fallback){JsonNode x=n.get(field);if(x==null)return fallback;if(!x.isIntegralNumber())throw new IllegalArgumentException();return x.intValue();}
    private boolean hasAuditors(JsonNode n){return n.get("auditorIds")!=null&&n.get("auditorIds").isArray()&&!n.get("auditorIds").isEmpty();}
    private void validType(String type){if(!TYPES.contains(type))throw FortressException.invalid("不支持的堡垒机规则类型");}
    private List<Rule> concat(List<Rule> a,List<Rule>b){var result=new ArrayList<>(a);result.addAll(b);return result;}
    private void requireRole(Long id){if(id==null||id<1||mapper.roleExists(id)!=1)throw FortressException.invalid("堡垒机角色不存在");}
}
